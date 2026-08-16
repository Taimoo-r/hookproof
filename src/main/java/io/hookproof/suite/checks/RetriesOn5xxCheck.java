package io.hookproof.suite.checks;

import io.hookproof.receiver.Scenarios;
import io.hookproof.suite.Check;
import io.hookproof.suite.CheckResult;
import io.hookproof.suite.ProbeContext;
import io.hookproof.suite.ProbeRun;

/** The baseline retry behaviour: a 500 has to be retried or at-least-once means nothing. */
public final class RetriesOn5xxCheck implements Check {

    private static final int REJECTIONS = 3;

    @Override
    public String id() {
        return "retries-on-5xx";
    }

    @Override
    public String question() {
        return "Are server errors retried until they succeed?";
    }

    @Override
    public String rationale() {
        return "A receiver restart is the most ordinary failure there is. Not retrying it loses the event.";
    }

    @Override
    public CheckResult run(ProbeContext ctx) throws Exception {
        ProbeRun run = ctx.probe(Scenarios.rejectThenAccept(REJECTIONS, 500), REJECTIONS + 1);
        var result = CheckResult.of(this)
                .evidence("receiver rejected the first %d attempts with 500", REJECTIONS)
                .evidence("attempts observed: %d", run.attempts())
                .evidence("gaps: %s", run.gapSummary());

        if (run.attempts() == 0) {
            return result.inconclusive("nothing arrived at all");
        }
        if (run.attempts() == 1) {
            return result.fail("a single 500 ended delivery, the event was lost");
        }
        if (run.attempts() <= REJECTIONS) {
            return result.fail("gave up after %d attempts, before the receiver recovered".formatted(run.attempts()));
        }
        return result.pass("retried and succeeded on attempt %d".formatted(run.attempts()));
    }
}
