package io.hookproof.suite;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.hookproof.claims.BenchmarkReport;
import io.hookproof.claims.BenchmarkResult;
import io.hookproof.claims.Dialect;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Rendering is where a correct measurement turns into a wrong claim, so it gets its own tests. */
class ReportRenderingTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static ConformanceReport report(String producer, CheckResult... results) {
        return new ConformanceReport(
                producer,
                "a test producer",
                Instant.parse("2026-08-16T10:00:00Z"),
                Duration.ofSeconds(12),
                SuiteConfig.defaults(),
                List.of(results));
    }

    private static CheckResult result(String id, CheckResult.Outcome outcome, String finding) {
        return new CheckResult(id, "does it behave?", outcome, finding, List.of("observed something"));
    }

    @Test
    @DisplayName("the JSON carries the verdict, the evidence and a machine readable failure flag")
    void jsonCarriesWhatAConsumerNeeds() throws Exception {
        ConformanceReport report = report("engine-a",
                result("replay-protection", CheckResult.Outcome.FAIL, "replays indefinitely"),
                result("retries-on-5xx", CheckResult.Outcome.PASS, "succeeded on attempt 4"));

        JsonNode root = MAPPER.readTree(report.toJson());

        assertEquals("engine-a", root.path("producer").path("name").asText());
        assertEquals(12_000, root.path("durationMillis").asLong());
        assertTrue(root.path("hasFailures").asBoolean(), "a FAIL must be visible without reading findings");
        assertEquals(1, root.path("summary").path("fail").asInt());
        assertEquals(1, root.path("summary").path("pass").asInt());

        JsonNode first = root.path("results").get(0);
        assertEquals("replay-protection", first.path("checkId").asText());
        assertEquals("FAIL", first.path("outcome").asText());
        assertEquals("observed something", first.path("evidence").get(0).asText());
    }

    @Test
    @DisplayName("a clean run is not reported as having failures")
    void cleanRunHasNoFailureFlag() throws Exception {
        ConformanceReport report = report("engine-b",
                result("retries-on-5xx", CheckResult.Outcome.PASS, "fine"),
                result("backoff-jitter", CheckResult.Outcome.WARN, "deterministic"));

        JsonNode root = MAPPER.readTree(report.toJson());

        assertFalse(root.path("hasFailures").asBoolean(), "a warning is not a failure");
        assertEquals(1, root.path("summary").path("warn").asInt());
    }

    @Test
    @DisplayName("a finding containing a pipe cannot break the markdown table")
    void markdownEscapesPipes() {
        ConformanceReport report = report("engine-c",
                result("backoff-shape", CheckResult.Outcome.WARN, "gaps were 1s | 2s | 4s"));

        String markdown = report.toMarkdown();

        assertTrue(markdown.contains("1s \\| 2s \\| 4s"), "pipes in a finding must be escaped");
    }

    @Test
    @DisplayName("the comparison JSON lists only the checks whose verdict actually changed")
    void comparisonJsonListsOnlyRealDifferences() throws Exception {
        ConformanceReport before = report("before",
                result("replay-protection", CheckResult.Outcome.FAIL, "replays"),
                result("retries-on-5xx", CheckResult.Outcome.PASS, "fine"));
        ConformanceReport after = report("after",
                result("replay-protection", CheckResult.Outcome.PASS, "timestamp is signed"),
                result("retries-on-5xx", CheckResult.Outcome.PASS, "fine"));

        JsonNode root = MAPPER.readTree(new ComparisonReport(before, after).toJson());
        JsonNode differences = root.path("differences");

        assertEquals(1, differences.size(), "retries-on-5xx did not change and should not be listed");
        assertEquals("replay-protection", differences.get(0).path("checkId").asText());
        assertEquals("FAIL", differences.get(0).path("leftOutcome").asText());
        assertEquals("PASS", differences.get(0).path("rightOutcome").asText());
        assertEquals("before", root.path("left").path("producer").path("name").asText());
    }

    @Test
    @DisplayName("benchmark JSON exposes correctness beside throughput, not buried in prose")
    void benchmarkJsonSeparatesCorrectnessFromSpeed() throws Exception {
        BenchmarkResult good = new BenchmarkResult(Dialect.H2, "cas", 1_000, 4, 10, 1_000, 1_000, 0, 0);
        BenchmarkResult broken = new BenchmarkResult(Dialect.H2, "bogus", 1_000, 4, 10, 500, 1_020, 20, 0);

        JsonNode root = MAPPER.readTree(
                new BenchmarkReport(Instant.parse("2026-08-16T10:00:00Z"), "test box", List.of(good, broken))
                        .toJson());

        assertFalse(root.path("allStrategiesCorrect").asBoolean());

        JsonNode first = root.path("results").get(0);
        assertEquals("cas", first.path("strategy").asText());
        assertEquals(1_000, first.path("claimsPerSecond").asLong());
        assertTrue(first.path("correct").asBoolean());
        assertEquals(1.0, first.path("relativeToCas").asDouble(), 0.001);

        JsonNode second = root.path("results").get(1);
        assertFalse(second.path("correct").asBoolean(), "a duplicating strategy must be flagged");
        assertEquals(20, second.path("duplicateClaims").asInt());
        // Faster on paper, and still wrong. The flag has to be readable without parsing the note.
        assertTrue(second.path("claimsPerSecond").asLong() > first.path("claimsPerSecond").asLong());
    }

    @Test
    @DisplayName("the dialect support table names H2 as the one without a fast path")
    void benchmarkMarkdownNamesTheDialectConstraint() {
        String markdown = new BenchmarkReport(Instant.now(), "test box", List.of(
                new BenchmarkResult(Dialect.H2, "cas", 100, 2, 10, 100, 100, 0, 0))).toMarkdown();

        assertTrue(markdown.contains("| h2 | none |"), "H2 should be shown as having no fast path");
        assertTrue(markdown.contains("FOR UPDATE SKIP LOCKED"));
        assertTrue(markdown.contains("WITH (UPDLOCK, READPAST)"));
    }
}
