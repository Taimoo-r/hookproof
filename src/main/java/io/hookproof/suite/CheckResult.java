package io.hookproof.suite;

import java.util.ArrayList;
import java.util.List;

/**
 * The outcome of one check.
 *
 * <p>{@link Outcome#INCONCLUSIVE} is deliberately distinct from {@link Outcome#FAIL}. A suite that
 * reported "failed" when it simply could not observe enough attempts would manufacture findings,
 * and a report full of manufactured findings is worth less than no report.
 */
public record CheckResult(
        String checkId,
        String question,
        Outcome outcome,
        String finding,
        List<String> evidence) {

    public enum Outcome {
        /** The producer does the right thing. */
        PASS,
        /** The producer does the wrong thing, and it will lose or duplicate events. */
        FAIL,
        /** Defensible, but weaker than what the published schemes do. */
        WARN,
        /** Not enough was observed to say either way. */
        INCONCLUSIVE,
        /** The producer does not claim to support this. */
        NOT_APPLICABLE;

        public String symbol() {
            return switch (this) {
                case PASS -> "pass";
                case FAIL -> "FAIL";
                case WARN -> "warn";
                case INCONCLUSIVE -> "?";
                case NOT_APPLICABLE -> "n/a";
            };
        }
    }

    public static Builder of(Check check) {
        return new Builder(check);
    }

    public boolean isProblem() {
        return outcome == Outcome.FAIL || outcome == Outcome.WARN;
    }

    /** Small builder so checks read as a narrative rather than a constructor call. */
    public static final class Builder {
        private final Check check;
        private final List<String> evidence = new ArrayList<>();

        private Builder(Check check) {
            this.check = check;
        }

        public Builder evidence(String line) {
            evidence.add(line);
            return this;
        }

        public Builder evidence(String format, Object... args) {
            evidence.add(format.formatted(args));
            return this;
        }

        public CheckResult pass(String finding) {
            return build(Outcome.PASS, finding);
        }

        public CheckResult fail(String finding) {
            return build(Outcome.FAIL, finding);
        }

        public CheckResult warn(String finding) {
            return build(Outcome.WARN, finding);
        }

        public CheckResult inconclusive(String finding) {
            return build(Outcome.INCONCLUSIVE, finding);
        }

        public CheckResult notApplicable(String finding) {
            return build(Outcome.NOT_APPLICABLE, finding);
        }

        private CheckResult build(Outcome outcome, String finding) {
            return new CheckResult(check.id(), check.question(), outcome, finding, List.copyOf(evidence));
        }
    }
}
