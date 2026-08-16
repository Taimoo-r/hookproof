package io.hookproof.suite.checks;

import io.hookproof.receiver.Scenarios;
import io.hookproof.suite.Check;
import io.hookproof.suite.CheckResult;
import io.hookproof.suite.ProbeContext;
import io.hookproof.suite.ProbeRun;

/**
 * Is a truncated success treated as a failure.
 *
 * <p>The receiver writes {@code HTTP/1.1 200 OK}, its headers and part of the body, then aborts. An
 * engine that resolves the delivery as soon as it has the response head will record this as
 * delivered, and the event is gone with nothing in the log to show for it. An engine that waits for
 * the complete body sees a truncated read and retries.
 *
 * <p>This is worth checking specifically against clients that expose a response head callback,
 * which includes Vert.x. The blocking JDK client makes the mistake hard to make, since its
 * {@code send} does not return until the body has been read.
 */
public final class PartialResponseCheck implements Check {

    private static final int TRUNCATED_ATTEMPTS = 1;
    private static final int BYTES_BEFORE_RESET = 16;

    @Override
    public String id() {
        return "no-false-success-on-partial";
    }

    @Override
    public String question() {
        return "Is a 200 whose body is truncated by a reset treated as a failure?";
    }

    @Override
    public String rationale() {
        return "Recording a truncated 200 as delivered loses the event with no trace in the log.";
    }

    @Override
    public CheckResult run(ProbeContext ctx) throws Exception {
        ProbeRun run = ctx.probe(
                Scenarios.resetMidBodyThenAccept(TRUNCATED_ATTEMPTS, BYTES_BEFORE_RESET),
                TRUNCATED_ATTEMPTS + 1);
        var result = CheckResult.of(this)
                .evidence("receiver sent 200 OK plus %d body bytes, then RST, on attempt 1", BYTES_BEFORE_RESET)
                .evidence("attempts observed: %d", run.attempts())
                .evidence("gaps: %s", run.gapSummary());

        if (run.attempts() == 0) {
            return result.inconclusive("nothing arrived at all");
        }
        if (run.attempts() == 1) {
            return result.fail("the truncated 200 was accepted as a successful delivery, the event was lost");
        }
        return result.pass("the truncated 200 was rejected and the delivery was retried");
    }
}
