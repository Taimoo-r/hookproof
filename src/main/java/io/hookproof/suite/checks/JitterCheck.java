package io.hookproof.suite.checks;

import io.hookproof.receiver.Scenarios;
import io.hookproof.suite.Check;
import io.hookproof.suite.CheckResult;
import io.hookproof.suite.ProbeContext;
import io.hookproof.suite.ProbeRun;

import java.util.List;

/**
 * Is there any randomness in the retry schedule.
 *
 * <p>Jitter cannot be seen in a single run, since one clean exponential sequence looks the same
 * whether or not the delay was randomised. So the same scenario is run twice and the two gap
 * sequences are compared. Identical gaps mean a deterministic schedule.
 *
 * <p>Why it matters: a registry that emits one event per artifact during a bulk import queues
 * thousands of deliveries at once. Without jitter every one of them retries in the same instant,
 * so a receiver that fell over under the first wave is hit by an identical second wave exactly one
 * backoff later. Jitter spreads that out. It is a robustness property rather than a correctness
 * one, so it is reported as a warning.
 */
public final class JitterCheck implements Check {

    private static final int REJECTIONS = 3;
    private static final double IDENTICAL_TOLERANCE = 0.08;

    @Override
    public String id() {
        return "backoff-jitter";
    }

    @Override
    public String question() {
        return "Is the retry schedule randomised, or identical on every run?";
    }

    @Override
    public String rationale() {
        return "Without jitter, a mass of deliveries queued together retries in lockstep forever.";
    }

    @Override
    public CheckResult run(ProbeContext ctx) throws Exception {
        ProbeRun first = ctx.probe(Scenarios.rejectThenAccept(REJECTIONS, 500), REJECTIONS + 1);
        ProbeRun second = ctx.probe(Scenarios.rejectThenAccept(REJECTIONS, 500), REJECTIONS + 1);

        var result = CheckResult.of(this)
                .evidence("run 1 gaps: %s", first.gapSummary())
                .evidence("run 2 gaps: %s", second.gapSummary());

        List<Long> a = first.gapsMillis();
        List<Long> b = second.gapsMillis();
        int comparable = Math.min(a.size(), b.size());

        if (comparable < 2) {
            return result.inconclusive("fewer than two comparable gaps across the runs");
        }

        double largestRelativeDifference = 0;
        for (int i = 0; i < comparable; i++) {
            double reference = Math.max(a.get(i), 1);
            largestRelativeDifference = Math.max(
                    largestRelativeDifference, Math.abs(a.get(i) - b.get(i)) / reference);
        }
        result.evidence("largest relative difference between runs: %.1f%%", largestRelativeDifference * 100);

        if (largestRelativeDifference <= IDENTICAL_TOLERANCE) {
            return result.warn("the schedule is deterministic, every delivery queued together will "
                    + "retry in the same instant");
        }
        return result.pass("the schedule varies between runs, so retries are spread out");
    }
}
