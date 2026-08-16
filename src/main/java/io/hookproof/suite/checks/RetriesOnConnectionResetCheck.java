package io.hookproof.suite.checks;

import io.hookproof.receiver.Scenarios;
import io.hookproof.suite.Check;
import io.hookproof.suite.CheckResult;
import io.hookproof.suite.ProbeContext;
import io.hookproof.suite.ProbeRun;

/**
 * Is a connection abort retried.
 *
 * <p>A reset carries no status code, so an engine that keys its retry decision purely off the HTTP
 * response has nothing to work with and may fall through to a default. Whether that default is
 * "retry" or "give up" is rarely written down anywhere, which is why it is worth measuring.
 */
public final class RetriesOnConnectionResetCheck implements Check {

    private static final int RESETS = 2;

    @Override
    public String id() {
        return "retries-on-reset";
    }

    @Override
    public String question() {
        return "Is a TCP connection reset retried?";
    }

    @Override
    public String rationale() {
        return "A receiver crash or a load balancer draining a node looks exactly like this.";
    }

    @Override
    public CheckResult run(ProbeContext ctx) throws Exception {
        ProbeRun run = ctx.probe(Scenarios.resetThenAccept(RESETS), RESETS + 1);
        var result = CheckResult.of(this)
                .evidence("receiver aborted the first %d connections with RST", RESETS)
                .evidence("attempts observed: %d", run.attempts())
                .evidence("gaps: %s", run.gapSummary());

        if (run.attempts() == 0) {
            return result.inconclusive("nothing arrived at all");
        }
        if (run.attempts() == 1) {
            return result.fail("a connection reset ended delivery after one attempt");
        }
        if (run.attempts() <= RESETS) {
            return result.fail("gave up after %d attempts, before the receiver recovered".formatted(run.attempts()));
        }
        return result.pass("retried through the resets and succeeded on attempt %d".formatted(run.attempts()));
    }
}
