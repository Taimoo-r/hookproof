package io.hookproof.claims;

/**
 * One measured run of one strategy against one dialect.
 *
 * <p>{@code duplicateClaims} is the field that decides whether the rest of the row means anything.
 * A strategy that hands the same delivery to two workers is not a faster option, it is a broken
 * one, and its throughput should be read as a curiosity rather than a result.
 */
public record BenchmarkResult(
        Dialect dialect,
        String strategyId,
        int seededRows,
        int workers,
        int batchSize,
        long elapsedMillis,
        int totalClaimed,
        int duplicateClaims,
        int unclaimed) {

    public double throughputPerSecond() {
        return elapsedMillis == 0 ? 0 : totalClaimed / (elapsedMillis / 1000.0);
    }

    public boolean isCorrect() {
        return duplicateClaims == 0 && unclaimed == 0;
    }

    public String correctnessNote() {
        if (duplicateClaims > 0) {
            return "BROKEN, %d rows claimed more than once".formatted(duplicateClaims);
        }
        if (unclaimed > 0) {
            return "incomplete, %d rows never claimed".formatted(unclaimed);
        }
        return "correct";
    }
}
