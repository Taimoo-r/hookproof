package io.hookproof.suite;

import java.util.List;

/**
 * Classifies an observed retry schedule from the gaps between attempts.
 *
 * <p>The point of measuring rather than reading the configuration is that the two disagree more
 * often than people expect. A ceiling applied in the wrong place turns exponential into constant
 * after two steps, and a scheduler that polls on a fixed tick quantises every gap to that tick, so
 * a configured 1, 2, 4, 8 can arrive as 5, 5, 5, 5 without anyone noticing.
 */
public record BackoffAnalysis(
        Shape shape,
        double estimatedBase,
        long firstGapMillis,
        long largestGapMillis,
        String summary) {

    public enum Shape {
        /** Only one attempt, so there is nothing to classify. */
        NONE,
        /** Two attempts, enough to see a delay but not its shape. */
        INSUFFICIENT,
        /** Gaps stay the same. Often a polling tick rather than a deliberate policy. */
        CONSTANT,
        /** Gaps grow by a fixed amount. */
        LINEAR,
        /** Gaps grow by a fixed multiple. */
        EXPONENTIAL,
        /** Gaps grow, then flatten. Usually a maximum backoff being applied. */
        EXPONENTIAL_CAPPED,
        /**
         * Gaps trend upward but fit no clean curve, which is what a randomised schedule looks like
         * from a single run. This is a good shape, not a defect.
         */
        EXPONENTIAL_JITTERED,
        /** No consistent pattern. */
        IRREGULAR
    }

    private static final double RATIO_TOLERANCE = 0.25;
    private static final double CONSTANT_TOLERANCE = 0.20;
    private static final int MINIMUM_FLAT_RUN = 3;

    public static BackoffAnalysis of(List<Long> gapsMillis) {
        if (gapsMillis.isEmpty()) {
            return new BackoffAnalysis(Shape.NONE, 0, 0, 0, "no retries observed");
        }
        long first = gapsMillis.get(0);
        long largest = gapsMillis.stream().mapToLong(Long::longValue).max().orElse(0);

        if (gapsMillis.size() == 1) {
            return new BackoffAnalysis(Shape.INSUFFICIENT, 0, first, largest,
                    "one retry only, delay %.1fs, shape not determinable".formatted(first / 1000.0));
        }

        if (allWithin(gapsMillis, CONSTANT_TOLERANCE)) {
            return new BackoffAnalysis(Shape.CONSTANT, 1.0, first, largest,
                    "constant delay of about %.1fs".formatted(mean(gapsMillis) / 1000.0));
        }

        List<Double> ratios = ratios(gapsMillis);
        double meanRatio = meanOf(ratios);

        if (withinTolerance(ratios, meanRatio, RATIO_TOLERANCE) && meanRatio > 1.3) {
            return new BackoffAnalysis(Shape.EXPONENTIAL, meanRatio, first, largest,
                    "exponential, base about %.2f, first delay %.1fs".formatted(meanRatio, first / 1000.0));
        }

        // Linear is tested before a ceiling, because a steady increment is the simpler explanation
        // and the tail of any linear sequence looks flat once the relative steps get small enough.
        List<Long> diffs = differences(gapsMillis);
        if (allWithin(diffs, CONSTANT_TOLERANCE) && mean(diffs) > 0) {
            return new BackoffAnalysis(Shape.LINEAR, 0, first, largest,
                    "linear, step of about %.1fs".formatted(mean(diffs) / 1000.0));
        }

        // A cap shows up as clean growth followed by a flat tail.
        int flatFrom = flatTailStart(gapsMillis);
        if (flatFrom > 1) {
            List<Double> growingRatios = ratios(gapsMillis.subList(0, flatFrom));
            double growingMean = growingRatios.isEmpty() ? 0 : meanOf(growingRatios);
            return new BackoffAnalysis(Shape.EXPONENTIAL_CAPPED, growingMean, first, largest,
                    "exponential to a ceiling of about %.1fs, base about %.2f"
                            .formatted(largest / 1000.0, growingMean));
        }

        // Jitter deliberately destroys the ratio test, so an engine doing the recommended thing
        // would otherwise be reported as having no pattern at all. If the gaps still clearly trend
        // upward, that is a randomised exponential and worth saying so.
        if (meanRatio > 1.15 && trendsUpward(gapsMillis)) {
            return new BackoffAnalysis(Shape.EXPONENTIAL_JITTERED, meanRatio, first, largest,
                    "growing but not to a fixed curve, mean step ratio about %.2f, consistent with jitter"
                            .formatted(meanRatio));
        }

        return new BackoffAnalysis(Shape.IRREGULAR, 0, first, largest,
                "no consistent shape across %d gaps".formatted(gapsMillis.size()));
    }

    /** Growth that survives noise: the sequence ends clearly higher and mostly rises along the way. */
    private static boolean trendsUpward(List<Long> gaps) {
        long first = gaps.get(0);
        long last = gaps.get(gaps.size() - 1);
        if (last <= first * 1.3) {
            return false;
        }
        long rises = java.util.stream.IntStream.range(1, gaps.size())
                .filter(i -> gaps.get(i) > gaps.get(i - 1))
                .count();
        return rises * 2 > gaps.size() - 1;
    }

    /** True if the schedule never pauses, which risks hammering a struggling receiver. */
    public boolean isAggressive() {
        return shape == Shape.CONSTANT && largestGapMillis < 1000;
    }

    private static boolean allWithin(List<Long> values, double tolerance) {
        double mean = mean(values);
        if (mean == 0) {
            return values.stream().allMatch(v -> v == 0);
        }
        return values.stream().allMatch(v -> Math.abs(v - mean) / mean <= tolerance);
    }

    private static boolean withinTolerance(List<Double> values, double target, double tolerance) {
        if (target == 0) {
            return false;
        }
        return values.stream().allMatch(v -> Math.abs(v - target) / target <= tolerance);
    }

    private static List<Double> ratios(List<Long> gaps) {
        return java.util.stream.IntStream.range(1, gaps.size())
                .mapToObj(i -> gaps.get(i - 1) == 0 ? 0.0 : (double) gaps.get(i) / gaps.get(i - 1))
                .toList();
    }

    private static List<Long> differences(List<Long> gaps) {
        return java.util.stream.IntStream.range(1, gaps.size())
                .mapToObj(i -> gaps.get(i) - gaps.get(i - 1))
                .toList();
    }

    /**
     * Index from which the remaining gaps are all within tolerance of each other.
     *
     * <p>The tail has to be at least {@code MINIMUM_FLAT_RUN} gaps long. Two similar gaps at the end
     * of a sequence prove nothing: the last two steps of almost any growth curve look flat once the
     * relative difference between them falls below the tolerance.
     */
    private static int flatTailStart(List<Long> gaps) {
        for (int start = 1; start <= gaps.size() - MINIMUM_FLAT_RUN; start++) {
            if (allWithin(gaps.subList(start, gaps.size()), CONSTANT_TOLERANCE)) {
                return start;
            }
        }
        return -1;
    }

    private static double mean(List<Long> values) {
        return values.stream().mapToLong(Long::longValue).average().orElse(0);
    }

    private static double meanOf(List<Double> values) {
        return values.stream().mapToDouble(Double::doubleValue).average().orElse(0);
    }
}
