package io.hookproof.suite.checks;

import io.hookproof.receiver.Scenarios;
import io.hookproof.suite.Check;
import io.hookproof.suite.CheckResult;
import io.hookproof.suite.ProbeContext;
import io.hookproof.suite.ProbeRun;

/**
 * Is 429 retried.
 *
 * <p>This is the check that most often turns up a real defect. Engines commonly split status codes
 * into "5xx, retry" and "4xx, the request is wrong so retrying will not help", which is sound
 * reasoning that happens to be wrong for exactly one code. 429 means the request was fine and the
 * receiver wants it again later. Classifying it as permanent drops the event at the precise moment
 * the receiver asked for patience.
 */
public final class RetriesOn429Check implements Check {

    private static final int RATE_LIMITED_ATTEMPTS = 2;

    @Override
    public String id() {
        return "retries-on-429";
    }

    @Override
    public String question() {
        return "Is a 429 rate limit response retried rather than treated as permanent?";
    }

    @Override
    public String rationale() {
        return "429 is the one 4xx that must be retried. Dropping it loses events under load.";
    }

    @Override
    public CheckResult run(ProbeContext ctx) throws Exception {
        ProbeRun run = ctx.probe(
                Scenarios.rateLimitThenAccept(RATE_LIMITED_ATTEMPTS, 1), RATE_LIMITED_ATTEMPTS + 1);
        var result = CheckResult.of(this)
                .evidence("receiver answered 429 with Retry-After: 1 for the first %d attempts", RATE_LIMITED_ATTEMPTS)
                .evidence("attempts observed: %d", run.attempts())
                .evidence("gaps: %s", run.gapSummary());

        if (run.attempts() == 0) {
            return result.inconclusive("nothing arrived at all");
        }
        if (run.attempts() == 1) {
            return result.fail("429 ended delivery after one attempt, "
                    + "the event is dropped when the receiver asks to slow down");
        }
        if (run.attempts() <= RATE_LIMITED_ATTEMPTS) {
            return result.fail("gave up after %d attempts while still being rate limited"
                    .formatted(run.attempts()));
        }
        return result.pass("retried through rate limiting and succeeded on attempt %d".formatted(run.attempts()));
    }
}
