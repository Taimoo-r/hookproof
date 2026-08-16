package io.hookproof.suite.checks;

import io.hookproof.receiver.Scenarios;
import io.hookproof.suite.Check;
import io.hookproof.suite.CheckResult;
import io.hookproof.suite.ProbeContext;
import io.hookproof.suite.ProbeRun;

/**
 * Does delivery stop against an endpoint that never recovers, and after how long.
 *
 * <p>Both answers are defects at the extremes. Retrying forever fills the queue with deliveries
 * that will never succeed. Giving up in under a minute means a routine receiver restart loses
 * events. The published engines sit a long way apart on this, from roughly a day to three days, so
 * the number matters more than the pass or fail.
 */
public final class GivesUpCheck implements Check {

    @Override
    public String id() {
        return "gives-up-eventually";
    }

    @Override
    public String question() {
        return "Against a permanently failing receiver, does delivery stop, and after how many attempts?";
    }

    @Override
    public String rationale() {
        return "A queue that never drains and an engine that quits in seconds are both operational problems.";
    }

    @Override
    public CheckResult run(ProbeContext ctx) throws Exception {
        ProbeRun run = ctx.probe(Scenarios.alwaysReject(500));
        var result = CheckResult.of(this)
                .evidence("receiver answered 500 to every attempt")
                .evidence("attempts observed: %d", run.attempts())
                .evidence("gaps: %s", run.gapSummary())
                .evidence("observation window: %.1fs", run.wallClockMillis() / 1000.0);

        if (run.attempts() == 0) {
            return result.inconclusive("nothing arrived at all");
        }
        if (run.attempts() == 1) {
            return result.fail("gave up after a single attempt, so no retry policy is in effect");
        }

        long totalRetryMillis = run.gapsMillis().stream().mapToLong(Long::longValue).sum();
        boolean stoppedWithinWindow = run.wallClockMillis() < ctx.config().maxWait().toMillis();

        if (!stoppedWithinWindow) {
            return result.inconclusive(
                    "still retrying after %.0fs, the ceiling is beyond this observation window. "
                            .formatted(run.wallClockMillis() / 1000.0)
                            + "Rerun with a longer --max-wait to find it");
        }

        result.evidence("total time spent retrying: %.1fs", totalRetryMillis / 1000.0);

        if (run.attempts() < 3) {
            return result.warn("stopped after only %d attempts over %.1fs, "
                    .formatted(run.attempts(), totalRetryMillis / 1000.0)
                    + "which a routine receiver restart would outlast");
        }

        return result.pass("stopped after %d attempts spanning %.1fs"
                .formatted(run.attempts(), totalRetryMillis / 1000.0));
    }
}
