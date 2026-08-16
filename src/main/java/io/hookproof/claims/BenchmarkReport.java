package io.hookproof.claims;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Renders benchmark results, with the caveats attached rather than left to the reader. */
public record BenchmarkReport(Instant runAt, String environment, List<BenchmarkResult> results) {

    // Its own writer rather than sharing one with the conformance report. The two report types are
    // independent, and a dependency between their packages purely to format JSON would not earn it.
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public String toMarkdown() {
        StringBuilder md = new StringBuilder();
        md.append("# Claim strategy comparison\n\n");
        md.append("**Run at:** ").append(runAt).append("  \n");
        md.append("**Environment:** ").append(environment).append("\n\n");

        md.append("""
                Read the ratios, not the absolute numbers. Every database here runs on the same
                machine as the workers, in process for H2 and as a container otherwise, so there is
                no realistic network latency between a dispatcher and its database and a deployment
                with any distance between the two will see different figures. What survives that
                caveat is the comparison between two strategies measured against each other in the
                same run.

                """);

        md.append("| Dialect | Strategy | Rows | Workers | Time | Claims/s | Relative | Correctness |\n");
        md.append("|---|---|---|---|---|---|---|---|\n");

        Map<Dialect, Double> casBaseline = baselineByDialect();
        for (BenchmarkResult r : results) {
            Optional<Double> baseline = Optional.ofNullable(casBaseline.get(r.dialect()));
            String relative = baseline
                    .filter(value -> value > 0)
                    .map(value -> "%.2fx".formatted(r.throughputPerSecond() / value))
                    .orElse("n/a");

            md.append("| ").append(r.dialect().id())
                    .append(" | `").append(r.strategyId()).append("`")
                    .append(" | ").append(r.seededRows())
                    .append(" | ").append(r.workers())
                    .append(" | ").append("%.2fs".formatted(r.elapsedMillis() / 1000.0))
                    .append(" | ").append("%,.0f".formatted(r.throughputPerSecond()))
                    .append(" | ").append(relative)
                    .append(" | ").append(r.correctnessNote())
                    .append(" |\n");
        }

        md.append("\nRelative is against the compare and swap result for the same dialect, "
                + "which is the strategy that works everywhere.\n");

        List<BenchmarkResult> broken = results.stream().filter(r -> !r.isCorrect()).toList();
        if (!broken.isEmpty()) {
            md.append("\n## Correctness problems\n\n");
            for (BenchmarkResult r : broken) {
                md.append("- **").append(r.dialect().id()).append(" / ").append(r.strategyId())
                        .append("**: ").append(r.correctnessNote()).append('\n');
            }
            md.append("\nA strategy that duplicates or drops rows is not a faster option. "
                    + "Its throughput is listed only so the failure is not hidden.\n");
        }

        md.append("\n## Dialect support\n\n");
        md.append("| Dialect | Fast path available |\n|---|---|\n");
        for (Dialect dialect : Dialect.values()) {
            md.append("| ").append(dialect.id()).append(" | ").append(dialect.fastPathName()).append(" |\n");
        }
        md.append("\nCompare and swap works on all four, which is why it is the floor rather than "
                + "a compromise. H2 is the only one with no faster path, so the fallback has to exist "
                + "whatever else is built on top of it.\n");

        return md.toString();
    }

    public String toConsole() {
        StringBuilder out = new StringBuilder();
        out.append(String.format("%n%-12s %-14s %10s %10s %12s  %s%n",
                "dialect", "strategy", "time", "claims/s", "duplicates", "correctness"));
        out.append("-".repeat(80)).append('\n');
        for (BenchmarkResult r : results) {
            out.append(String.format("%-12s %-14s %9.2fs %10.0f %12d  %s%n",
                    r.dialect().id(), r.strategyId(), r.elapsedMillis() / 1000.0,
                    r.throughputPerSecond(), r.duplicateClaims(), r.correctnessNote()));
        }
        return out.toString();
    }

    /**
     * The measurements as JSON.
     *
     * <p>{@code correct} is deliberately a sibling of the throughput rather than a footnote on it.
     * Anything consuming this should be able to discard an incorrect strategy without parsing prose.
     */
    public String toJson() {
        ObjectNode root = MAPPER.createObjectNode();
        root.put("runAt", runAt.toString());
        root.put("environment", environment);
        root.put("allStrategiesCorrect", results.stream().allMatch(BenchmarkResult::isCorrect));

        Map<Dialect, Double> casBaseline = baselineByDialect();
        ArrayNode resultsNode = root.putArray("results");
        for (BenchmarkResult r : results) {
            ObjectNode node = resultsNode.addObject();
            node.put("dialect", r.dialect().id());
            node.put("fastPathAvailable", r.dialect().fastPathName());
            node.put("strategy", r.strategyId());
            node.put("seededRows", r.seededRows());
            node.put("workers", r.workers());
            node.put("batchSize", r.batchSize());
            node.put("elapsedMillis", r.elapsedMillis());
            node.put("claimsPerSecond", Math.round(r.throughputPerSecond()));
            node.put("totalClaimed", r.totalClaimed());
            node.put("duplicateClaims", r.duplicateClaims());
            node.put("unclaimed", r.unclaimed());
            node.put("correct", r.isCorrect());
            node.put("correctnessNote", r.correctnessNote());

            Double baseline = casBaseline.get(r.dialect());
            if (baseline != null && baseline > 0) {
                node.put("relativeToCas", Math.round(r.throughputPerSecond() / baseline * 100) / 100.0);
            }
        }

        try {
            return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(root);
        } catch (Exception e) {
            throw new IllegalStateException("could not serialise the benchmark report", e);
        }
    }

    private Map<Dialect, Double> baselineByDialect() {
        Map<Dialect, Double> baseline = new LinkedHashMap<>();
        for (BenchmarkResult r : results) {
            if ("cas".equals(r.strategyId())) {
                baseline.put(r.dialect(), r.throughputPerSecond());
            }
        }
        return baseline;
    }
}
