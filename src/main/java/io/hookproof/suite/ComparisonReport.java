package io.hookproof.suite;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Two conformance runs side by side.
 *
 * <p>This is the shape worth quoting. A single report says a producer failed a check, which invites
 * the reply that the check is unreasonable. Two reports from the same suite, where one target
 * passes and the other does not, show the check is satisfiable and locate the difference.
 */
public record ComparisonReport(ConformanceReport left, ConformanceReport right) {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public String toMarkdown() {
        Map<String, CheckResult> leftById = index(left);
        Map<String, CheckResult> rightById = index(right);
        Set<String> allIds = new LinkedHashSet<>(leftById.keySet());
        allIds.addAll(rightById.keySet());

        StringBuilder md = new StringBuilder();
        md.append("# Webhook conformance, side by side\n\n");
        md.append("| | ").append(left.producerName()).append(" | ").append(right.producerName()).append(" |\n");
        md.append("|---|---|---|\n");
        md.append("| What it is | ").append(left.producerDescription())
                .append(" | ").append(right.producerDescription()).append(" |\n\n");

        md.append("| Check | ").append(left.producerName())
                .append(" | ").append(right.producerName()).append(" | Changed |\n");
        md.append("|---|---|---|---|\n");

        for (String id : allIds) {
            CheckResult a = leftById.get(id);
            CheckResult b = rightById.get(id);
            String leftOutcome = a == null ? "-" : a.outcome().symbol();
            String rightOutcome = b == null ? "-" : b.outcome().symbol();
            boolean changed = a != null && b != null && a.outcome() != b.outcome();
            md.append("| `").append(id).append("` | ").append(leftOutcome)
                    .append(" | ").append(rightOutcome)
                    .append(" | ").append(changed ? "yes" : "").append(" |\n");
        }

        md.append("\n## Where they differ\n\n");
        boolean anyDifference = false;
        for (String id : allIds) {
            CheckResult a = leftById.get(id);
            CheckResult b = rightById.get(id);
            if (a == null || b == null || a.outcome() == b.outcome()) {
                continue;
            }
            anyDifference = true;
            md.append("### ").append(id).append("\n\n");
            md.append("*").append(a.question()).append("*\n\n");
            md.append("- **").append(left.producerName()).append("** (")
                    .append(a.outcome().symbol()).append("): ").append(a.finding()).append('\n');
            md.append("- **").append(right.producerName()).append("** (")
                    .append(b.outcome().symbol()).append("): ").append(b.finding()).append("\n\n");
        }
        if (!anyDifference) {
            md.append("No check produced a different outcome across the two targets.\n\n");
        }

        md.append("---\n\n## Full report: ").append(left.producerName()).append("\n\n");
        md.append(left.toMarkdown());
        md.append("\n---\n\n## Full report: ").append(right.producerName()).append("\n\n");
        md.append(right.toMarkdown());
        return md.toString();
    }

    public String toConsole() {
        Map<String, CheckResult> leftById = index(left);
        Map<String, CheckResult> rightById = index(right);
        Set<String> allIds = new LinkedHashSet<>(leftById.keySet());
        allIds.addAll(rightById.keySet());

        StringBuilder out = new StringBuilder();
        out.append(String.format("%n%-32s %-22s %-22s%n", "check", left.producerName(), right.producerName()));
        out.append("-".repeat(80)).append('\n');
        for (String id : allIds) {
            CheckResult a = leftById.get(id);
            CheckResult b = rightById.get(id);
            out.append(String.format("%-32s %-22s %-22s%n",
                    id,
                    a == null ? "-" : a.outcome().symbol(),
                    b == null ? "-" : b.outcome().symbol()));
        }
        return out.toString();
    }

    /**
     * Both runs plus an explicit list of the checks whose verdict changed.
     *
     * <p>The differences are computed here rather than left to the reader, because that list is the
     * only part anyone acts on. Everything else is context for it.
     */
    public String toJson() {
        Map<String, CheckResult> leftById = index(left);
        Map<String, CheckResult> rightById = index(right);
        Set<String> allIds = new LinkedHashSet<>(leftById.keySet());
        allIds.addAll(rightById.keySet());

        ObjectNode root = MAPPER.createObjectNode();
        root.set("left", left.toJsonNode());
        root.set("right", right.toJsonNode());

        ArrayNode differences = root.putArray("differences");
        for (String id : allIds) {
            CheckResult a = leftById.get(id);
            CheckResult b = rightById.get(id);
            if (a == null || b == null || a.outcome() == b.outcome()) {
                continue;
            }
            ObjectNode node = differences.addObject();
            node.put("checkId", id);
            node.put("question", a.question());
            node.put("leftOutcome", a.outcome().name());
            node.put("leftFinding", a.finding());
            node.put("rightOutcome", b.outcome().name());
            node.put("rightFinding", b.finding());
        }

        return ConformanceReport.write(root);
    }

    private static Map<String, CheckResult> index(ConformanceReport report) {
        Map<String, CheckResult> byId = new LinkedHashMap<>();
        for (CheckResult result : report.results()) {
            byId.put(result.checkId(), result);
        }
        return byId;
    }

    public static ComparisonReport of(List<ConformanceReport> reports) {
        if (reports.size() != 2) {
            throw new IllegalArgumentException("expected exactly two reports, got " + reports.size());
        }
        return new ComparisonReport(reports.get(0), reports.get(1));
    }
}
