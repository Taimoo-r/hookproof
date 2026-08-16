package io.hookproof.suite.checks;

import io.hookproof.receiver.Scenarios;
import io.hookproof.suite.BackoffAnalysis;
import io.hookproof.suite.Check;
import io.hookproof.suite.CheckResult;
import io.hookproof.suite.ProbeContext;
import io.hookproof.suite.ProbeRun;

/**
 * What shape the retry schedule actually has on the wire.
 *
 * <p>Configuration and behaviour disagree here more often than people expect. A dispatcher that
 * polls on a fixed tick quantises every backoff to that tick, so a carefully configured 1, 2, 4, 8
 * can arrive as 5, 5, 5, 5 and nobody notices until a receiver complains.
 */
public final class BackoffShapeCheck implements Check {

    // Four rejections give four gaps, which is enough to tell exponential from linear from
    // constant, and is reachable by an engine that stops at five attempts.
    private static final int REJECTIONS = 4;

    @Override
    public String id() {
        return "backoff-shape";
    }

    @Override
    public String question() {
        return "What retry schedule is observed on the wire?";
    }

    @Override
    public String rationale() {
        return "The configured schedule and the delivered one are not always the same thing.";
    }

    @Override
    public CheckResult run(ProbeContext ctx) throws Exception {
        ProbeRun run = ctx.probe(Scenarios.rejectThenAccept(REJECTIONS, 503), REJECTIONS + 1);
        BackoffAnalysis analysis = BackoffAnalysis.of(run.gapsMillis());

        var result = CheckResult.of(this)
                .evidence("attempts observed: %d", run.attempts())
                .evidence("gaps: %s", run.gapSummary())
                .evidence("classification: %s", analysis.summary());

        return switch (analysis.shape()) {
            case NONE, INSUFFICIENT -> result.inconclusive(
                    "only %d attempt(s), not enough to classify a schedule".formatted(run.attempts()));
            case EXPONENTIAL -> result.pass(
                    "exponential backoff, base about %.2f, starting at %.1fs"
                            .formatted(analysis.estimatedBase(), analysis.firstGapMillis() / 1000.0));
            case EXPONENTIAL_CAPPED -> result.pass(
                    "exponential backoff to a ceiling of about %.1fs".formatted(analysis.largestGapMillis() / 1000.0));
            case EXPONENTIAL_JITTERED -> result.pass(
                    ("backoff grows with randomisation, mean step ratio about %.2f. "
                            + "A single run cannot recover the exact curve, which is what jitter is for")
                            .formatted(analysis.estimatedBase()));
            case LINEAR -> result.warn(
                    "linear backoff. It works, but a struggling receiver gets relief more slowly than "
                            + "under an exponential schedule");
            case CONSTANT -> analysis.isAggressive()
                    ? result.fail("a constant sub second retry interval, which hammers a failing receiver")
                    : result.warn(("a constant interval of about %.1fs with no growth, "
                            + "which often means a polling tick rather than a backoff policy")
                            .formatted(analysis.largestGapMillis() / 1000.0));
            case IRREGULAR -> result.inconclusive("no consistent schedule across " + run.gapsMillis().size() + " gaps");
        };
    }
}
