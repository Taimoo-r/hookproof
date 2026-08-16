package io.hookproof.suite.checks;

import io.hookproof.receiver.Scenarios;
import io.hookproof.suite.Check;
import io.hookproof.suite.CheckResult;
import io.hookproof.suite.ProbeContext;
import io.hookproof.suite.ProbeRun;

/**
 * Is a permanently failing endpoint left alone.
 *
 * <p>410 Gone is the least ambiguous signal a receiver can send. Retrying it burns the queue, the
 * connection pool and the log for an endpoint that has explicitly said it no longer exists.
 */
public final class NoRetryOnPermanentFailureCheck implements Check {

    private static final int PERMANENT_STATUS = 410;

    @Override
    public String id() {
        return "no-retry-on-permanent";
    }

    @Override
    public String question() {
        return "Is a permanent 410 Gone left alone rather than retried?";
    }

    @Override
    public String rationale() {
        return "Retrying a permanent failure wastes the queue and the delivery log on a dead endpoint.";
    }

    @Override
    public CheckResult run(ProbeContext ctx) throws Exception {
        ProbeRun run = ctx.probe(Scenarios.permanentFailure(PERMANENT_STATUS));
        var result = CheckResult.of(this)
                .evidence("receiver answered %d Gone to every attempt", PERMANENT_STATUS)
                .evidence("attempts observed: %d", run.attempts())
                .evidence("gaps: %s", run.gapSummary());

        if (run.attempts() == 0) {
            return result.inconclusive("nothing arrived at all");
        }
        if (run.attempts() == 1) {
            return result.pass("stopped after the first 410, as it should");
        }
        return result.warn("retried a 410 Gone %d times, which can never succeed".formatted(run.attempts()));
    }
}
