package io.hookproof.suite;

import io.hookproof.receiver.FaultReceiver;
import io.hookproof.receiver.Scenarios;
import io.hookproof.suite.checks.BackoffShapeCheck;
import io.hookproof.suite.checks.CloudEventsStructureCheck;
import io.hookproof.suite.checks.GivesUpCheck;
import io.hookproof.suite.checks.HonoursRetryAfterCheck;
import io.hookproof.suite.checks.IdempotencyKeyCheck;
import io.hookproof.suite.checks.JitterCheck;
import io.hookproof.suite.checks.NoRetryOnPermanentFailureCheck;
import io.hookproof.suite.checks.PartialResponseCheck;
import io.hookproof.suite.checks.ReplayProtectionCheck;
import io.hookproof.suite.checks.RetriesOn429Check;
import io.hookproof.suite.checks.RetriesOn5xxCheck;
import io.hookproof.suite.checks.RetriesOnConnectionResetCheck;
import io.hookproof.suite.checks.RetriesOnTimeoutCheck;
import io.hookproof.suite.checks.SignaturePresentCheck;
import io.hookproof.suite.checks.SignatureVerifiesCheck;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Runs the checks against one producer and collects the results. */
public final class ConformanceRunner {

    /** Ordered cheapest first, so a run that is interrupted has still answered the useful questions. */
    public static List<Check> defaultChecks() {
        return List.of(
                new SignaturePresentCheck(),
                new SignatureVerifiesCheck(),
                new ReplayProtectionCheck(),
                new CloudEventsStructureCheck(),
                new IdempotencyKeyCheck(),
                new RetriesOn5xxCheck(),
                new RetriesOn429Check(),
                new NoRetryOnPermanentFailureCheck(),
                new RetriesOnConnectionResetCheck(),
                new PartialResponseCheck(),
                new BackoffShapeCheck(),
                new HonoursRetryAfterCheck(),
                new JitterCheck(),
                new GivesUpCheck(),
                new RetriesOnTimeoutCheck());
    }

    private final List<Check> checks;
    private final boolean verbose;

    public ConformanceRunner(List<Check> checks, boolean verbose) {
        this.checks = List.copyOf(checks);
        this.verbose = verbose;
    }

    public static ConformanceRunner withDefaults(boolean verbose) {
        return new ConformanceRunner(defaultChecks(), verbose);
    }

    public ConformanceReport run(ProducerDriver producer, SuiteConfig config) throws Exception {
        Instant started = Instant.now();
        List<CheckResult> results = new ArrayList<>();

        try (FaultReceiver receiver = FaultReceiver.start(Scenarios.alwaysAccept())) {
            ProbeContext ctx = new ProbeContext(receiver, producer, config);
            log("receiver listening on " + receiver.url());

            for (Check check : checks) {
                log("running " + check.id() + " ...");
                long started1 = System.nanoTime();
                CheckResult result;
                try {
                    result = check.run(ctx);
                } catch (Exception e) {
                    // A check that blows up is a tool problem, not a producer verdict. Say so.
                    result = new CheckResult(
                            check.id(),
                            check.question(),
                            CheckResult.Outcome.INCONCLUSIVE,
                            "the check itself failed: " + e,
                            List.of(stackHint(e)));
                }
                long tookMillis = (System.nanoTime() - started1) / 1_000_000L;
                log("  %s  %s (%.1fs)".formatted(result.outcome().symbol(), result.finding(), tookMillis / 1000.0));
                results.add(result);
            }
        }

        return new ConformanceReport(
                producer.name(),
                producer.description(),
                started,
                Duration.between(started, Instant.now()),
                config,
                results);
    }

    private static String stackHint(Exception e) {
        StackTraceElement[] trace = e.getStackTrace();
        return trace.length > 0 ? trace[0].toString() : "no stack trace";
    }

    private void log(String message) {
        if (verbose) {
            System.out.println("[hookproof] " + message);
        }
    }
}
