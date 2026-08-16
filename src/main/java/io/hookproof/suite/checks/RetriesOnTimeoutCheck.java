package io.hookproof.suite.checks;

import io.hookproof.receiver.Scenarios;
import io.hookproof.suite.Check;
import io.hookproof.suite.CheckResult;
import io.hookproof.suite.ProbeContext;
import io.hookproof.suite.ProbeRun;

/**
 * Is a request that never gets a response retried, and does the engine give up waiting at all.
 *
 * <p>The hold is deliberately longer than the ten second timeout that Apicurio Registry's existing
 * {@code HttpClientService} configures, so an engine reusing that client should abandon the attempt
 * partway through and retry. An engine with no timeout will sit on the connection for the whole
 * hold, which shows up here as a single very slow attempt.
 */
public final class RetriesOnTimeoutCheck implements Check {

    private static final long HOLD_MILLIS = 14_000;
    private static final int TIMEOUTS = 1;

    @Override
    public String id() {
        return "retries-on-timeout";
    }

    @Override
    public String question() {
        return "Is an unanswered request abandoned and retried?";
    }

    @Override
    public String rationale() {
        return "Without a timeout, one unresponsive endpoint can hold a dispatcher thread indefinitely.";
    }

    @Override
    public CheckResult run(ProbeContext ctx) throws Exception {
        // This scenario stalls the first attempt, so there is no gap history for the adaptive
        // settle to widen from. The floor has to cover the hold explicitly or the probe stops
        // before the retry it induced can arrive, and reports a retry that never happened.
        long minQuiet = HOLD_MILLIS + 8_000;
        long maxWait = Math.max(ctx.config().maxWait().toMillis(), HOLD_MILLIS * 3 + 20_000);

        ProbeRun run = ctx.probe(
                Scenarios.timeoutThenAccept(TIMEOUTS, HOLD_MILLIS), TIMEOUTS + 1, minQuiet, maxWait);
        var result = CheckResult.of(this)
                .evidence("receiver held attempt 1 open for %.0fs without responding", HOLD_MILLIS / 1000.0)
                .evidence("attempts observed: %d", run.attempts())
                .evidence("gaps: %s", run.gapSummary());

        if (run.attempts() == 0) {
            return result.inconclusive("nothing arrived at all");
        }
        if (run.attempts() == 1) {
            return result.fail("the unanswered attempt was never retried");
        }

        long firstGap = run.gapsMillis().get(0);
        if (firstGap >= HOLD_MILLIS) {
            result.evidence("the retry came only after the receiver gave up, so no client timeout fired");
            return result.warn(("retried, but only after waiting the full %.0fs, "
                    + "which suggests there is no request timeout").formatted(HOLD_MILLIS / 1000.0));
        }

        return result.pass("abandoned the attempt after about %.1fs and retried".formatted(firstGap / 1000.0));
    }
}
