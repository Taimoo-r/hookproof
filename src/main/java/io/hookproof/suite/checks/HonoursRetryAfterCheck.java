package io.hookproof.suite.checks;

import io.hookproof.receiver.Scenarios;
import io.hookproof.suite.Check;
import io.hookproof.suite.CheckResult;
import io.hookproof.suite.ProbeContext;
import io.hookproof.suite.ProbeRun;

/**
 * Does {@code Retry-After} change the schedule.
 *
 * <p>Measured as a controlled comparison rather than a single reading. A producer whose ordinary
 * first backoff already exceeds the requested delay would appear to honour the header while
 * ignoring it completely, so the check first measures the natural backoff against a plain 500 and
 * then compares it with the delay taken after a 429 that asked for longer.
 */
public final class HonoursRetryAfterCheck implements Check {

    private static final int REQUESTED_SECONDS = 6;
    private static final double MATCH_TOLERANCE = 0.35;

    @Override
    public String id() {
        return "honours-retry-after";
    }

    @Override
    public String question() {
        return "Does a Retry-After header actually change when the next attempt is made?";
    }

    @Override
    public String rationale() {
        return "Ignoring Retry-After turns a receiver's polite request for room into a tighter loop.";
    }

    @Override
    public CheckResult run(ProbeContext ctx) throws Exception {
        var result = CheckResult.of(this);

        ProbeRun natural = ctx.probe(Scenarios.rejectThenAccept(1, 500), 2);
        if (natural.gapsMillis().isEmpty()) {
            return result.inconclusive("no retry observed against a plain 500, nothing to compare against");
        }
        long naturalGap = natural.gapsMillis().get(0);
        result.evidence("natural first backoff after 500: %.1fs", naturalGap / 1000.0);

        // The floor has to outlast both possible behaviours: honouring the six second request, and
        // ignoring it in favour of the producer's own backoff, which was just measured above.
        long minQuiet = REQUESTED_SECONDS * 1_000L + naturalGap + 3_000;
        ProbeRun rateLimited = ctx.probe(
                Scenarios.rateLimitThenAccept(1, REQUESTED_SECONDS), 2, minQuiet, ctx.config().maxWait().toMillis());
        if (rateLimited.gapsMillis().isEmpty()) {
            return result.notApplicable("429 was not retried at all, see retries-on-429");
        }
        long observedGap = rateLimited.gapsMillis().get(0);
        long requestedMillis = REQUESTED_SECONDS * 1000L;
        result.evidence("Retry-After asked for %ds, next attempt came after %.1fs",
                REQUESTED_SECONDS, observedGap / 1000.0);

        boolean matchesRequest = Math.abs(observedGap - requestedMillis) / (double) requestedMillis <= MATCH_TOLERANCE;
        boolean clearlyLongerThanNatural = observedGap > naturalGap * 1.5;

        if (matchesRequest && clearlyLongerThanNatural) {
            return result.pass("waited about the requested %ds, distinctly longer than its own backoff"
                    .formatted(REQUESTED_SECONDS));
        }
        if (matchesRequest) {
            return result.inconclusive(
                    "the delay matched the request, but its natural backoff is similar so this proves nothing");
        }
        if (observedGap < requestedMillis) {
            return result.warn("retried after %.1fs when the receiver asked for %ds, Retry-After is ignored"
                    .formatted(observedGap / 1000.0, REQUESTED_SECONDS));
        }
        return result.inconclusive("waited %.1fs against a requested %ds, no clear relationship"
                .formatted(observedGap / 1000.0, REQUESTED_SECONDS));
    }
}
