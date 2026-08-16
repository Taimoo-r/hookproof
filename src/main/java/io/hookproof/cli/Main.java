package io.hookproof.cli;

import io.hookproof.claims.ClaimBenchmark;
import io.hookproof.claims.ClaimStrategy;
import io.hookproof.claims.CompareAndSwapStrategy;
import io.hookproof.claims.Dialect;
import io.hookproof.claims.BenchmarkReport;
import io.hookproof.claims.BenchmarkResult;
import io.hookproof.claims.ManagedDialect;
import io.hookproof.claims.QueueFixture;
import io.hookproof.claims.ReadPastStrategy;
import io.hookproof.claims.SkipLockedStrategy;
import io.hookproof.drivers.ApicurioRegistryDriver;
import io.hookproof.drivers.ReferenceProducerDriver;
import io.hookproof.suite.Check;
import io.hookproof.suite.ComparisonReport;
import io.hookproof.suite.ConformanceReport;
import io.hookproof.suite.ConformanceRunner;
import io.hookproof.suite.ProducerDriver;
import io.hookproof.suite.SuiteConfig;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Command line entry point. */
public final class Main {

    public static void main(String[] args) throws Exception {
        if (args.length == 0 || isHelp(args[0])) {
            printUsage();
            System.exit(args.length == 0 ? 2 : 0);
        }

        String command = args[0];
        Map<String, String> options = parseOptions(Arrays.copyOfRange(args, 1, args.length));

        int exitCode = switch (command) {
            case "conform" -> conform(options);
            case "compare" -> compare(options);
            case "claims" -> claims(options);
            default -> {
                System.err.println("unknown command: " + command);
                printUsage();
                yield 2;
            }
        };
        System.exit(exitCode);
    }

    // ------------------------------------------------------------------ conform

    private static int conform(Map<String, String> options) throws Exception {
        String target = options.getOrDefault("target", "reference");
        SuiteConfig config = suiteConfig(options);

        try (ProducerDriver driver = driverFor(target, options)) {
            ConformanceReport report = new ConformanceRunner(checksFrom(options), !options.containsKey("quiet"))
                    .run(driver, config);

            System.out.println(report.toConsole());
            writeIfRequested(options, "out", report.toMarkdown());
            writeIfRequested(options, "json", report.toJson());
            return report.hasFailures() ? 1 : 0;
        }
    }

    /**
     * The default checks, optionally narrowed by {@code --checks}. Selecting an id that does not
     * exist is an error rather than an empty run, because silently doing nothing looks like success.
     */
    private static List<Check> checksFrom(Map<String, String> options) {
        List<Check> all = ConformanceRunner.defaultChecks();
        String requested = options.get("checks");
        if (requested == null) {
            return all;
        }

        Set<String> wanted = Arrays.stream(requested.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toCollection(LinkedHashSet::new));

        List<Check> selected = all.stream().filter(check -> wanted.contains(check.id())).toList();
        Set<String> known = all.stream().map(Check::id).collect(Collectors.toSet());
        List<String> unknown = wanted.stream().filter(id -> !known.contains(id)).toList();

        if (!unknown.isEmpty()) {
            throw new IllegalArgumentException("unknown check id(s): %s%nAvailable: %s"
                    .formatted(String.join(", ", unknown), String.join(", ", known)));
        }
        return selected;
    }

    // ------------------------------------------------------------------ compare

    private static int compare(Map<String, String> options) throws Exception {
        SuiteConfig config = suiteConfig(options);
        ConformanceRunner runner = new ConformanceRunner(checksFrom(options), !options.containsKey("quiet"));

        List<ConformanceReport> reports = new ArrayList<>();
        for (ProducerDriver driver : List.of(
                ReferenceProducerDriver.sliceMimic(), ReferenceProducerDriver.recommended())) {
            try (driver) {
                System.out.println("\n=== " + driver.name() + " ===");
                reports.add(runner.run(driver, config));
            }
        }

        ComparisonReport comparison = ComparisonReport.of(reports);
        System.out.println(comparison.toConsole());
        writeIfRequested(options, "out", comparison.toMarkdown());
        writeIfRequested(options, "json", comparison.toJson());
        return 0;
    }

    // ------------------------------------------------------------------ claims

    private static int claims(Map<String, String> options) throws Exception {
        List<Dialect> dialects = Arrays.stream(options.getOrDefault("dialects", "h2").split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(Dialect::fromId)
                .toList();

        ClaimBenchmark.Settings settings = ClaimBenchmark.Settings.defaults()
                .withRows(intOption(options, "rows", 10_000))
                .withWorkers(intOption(options, "workers", 8))
                .withBatchSize(intOption(options, "batch", 20));

        ClaimBenchmark benchmark = new ClaimBenchmark();
        List<BenchmarkResult> results = new ArrayList<>();
        List<String> environments = new ArrayList<>();

        for (Dialect dialect : dialects) {
            System.out.printf("[hookproof] starting %s ...%n", dialect.id());
            try (ManagedDialect managed = ManagedDialect.start(dialect)) {
                environments.add(managed.describe());
                for (ClaimStrategy strategy : strategiesFor(dialect)) {
                    System.out.printf("[hookproof]   %s / %s ...%n", dialect.id(), strategy.id());
                    try (QueueFixture fixture = managed.openFixture()) {
                        BenchmarkResult result = benchmark.run(fixture, strategy, settings);
                        System.out.printf("[hookproof]     %.2fs, %.0f claims/s, %s%n",
                                result.elapsedMillis() / 1000.0,
                                result.throughputPerSecond(),
                                result.correctnessNote());
                        results.add(result);
                    }
                }
            }
        }

        BenchmarkReport report = new BenchmarkReport(
                Instant.now(),
                describeEnvironment(environments),
                results);
        System.out.println(report.toConsole());
        writeIfRequested(options, "out", report.toMarkdown());
        writeIfRequested(options, "json", report.toJson());
        return results.stream().allMatch(BenchmarkResult::isCorrect) ? 0 : 1;
    }

    private static List<ClaimStrategy> strategiesFor(Dialect dialect) {
        List<ClaimStrategy> strategies = new ArrayList<>();
        strategies.add(new CompareAndSwapStrategy());
        if (dialect.supportsSkipLocked()) {
            strategies.add(new SkipLockedStrategy());
        }
        if (dialect.supportsReadPast()) {
            strategies.add(new ReadPastStrategy());
        }
        return strategies;
    }

    private static String describeEnvironment(List<String> dialectDescriptions) {
        return "%s, JDK %s, %d cores. Targets: %s".formatted(
                System.getProperty("os.name"),
                System.getProperty("java.version"),
                Runtime.getRuntime().availableProcessors(),
                String.join("; ", dialectDescriptions));
    }

    // ------------------------------------------------------------------ shared

    private static ProducerDriver driverFor(String target, Map<String, String> options) {
        return switch (target) {
            case "reference", "reference-slice-mimic" -> ReferenceProducerDriver.sliceMimic();
            case "reference-recommended" -> ReferenceProducerDriver.recommended();
            case "apicurio" -> new ApicurioRegistryDriver(
                    options.getOrDefault("registry-url", "http://localhost:8080"),
                    options.getOrDefault("group", "default"));
            default -> throw new IllegalArgumentException("unknown target: " + target
                    + ", expected reference, reference-recommended or apicurio");
        };
    }

    private static SuiteConfig suiteConfig(Map<String, String> options) {
        SuiteConfig config = SuiteConfig.defaults();
        if (options.containsKey("secret")) {
            config = config.withSecret(options.get("secret"));
        }
        if (options.containsKey("signature-header")) {
            config = config.withCustomSignatureHeader(options.get("signature-header"));
        }
        if (options.containsKey("quiet-period")) {
            config = config.withQuietPeriod(Duration.ofMillis(Long.parseLong(options.get("quiet-period"))));
        }
        if (options.containsKey("max-wait")) {
            config = config.withMaxWait(Duration.ofMillis(Long.parseLong(options.get("max-wait"))));
        }
        return config;
    }

    private static void writeIfRequested(Map<String, String> options, String optionName, String content)
            throws Exception {
        String out = options.get(optionName);
        if (out == null) {
            return;
        }
        Path path = Path.of(out);
        if (path.getParent() != null) {
            Files.createDirectories(path.getParent());
        }
        Files.writeString(path, content);
        System.out.println("report written to " + path.toAbsolutePath());
    }

    private static int intOption(Map<String, String> options, String name, int fallback) {
        String raw = options.get(name);
        return raw == null ? fallback : Integer.parseInt(raw);
    }

    private static Map<String, String> parseOptions(String[] args) {
        Map<String, String> options = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (!arg.startsWith("--")) {
                throw new IllegalArgumentException("unexpected argument: " + arg);
            }
            String name = arg.substring(2);
            boolean hasValue = i + 1 < args.length && !args[i + 1].startsWith("--");
            options.put(name, hasValue ? args[++i] : "true");
        }
        return options;
    }

    private static boolean isHelp(String arg) {
        return "-h".equals(arg) || "--help".equals(arg) || "help".equals(arg);
    }

    private static void printUsage() {
        System.out.println("""
                hookproof, a conformance and claim strategy harness for webhook delivery engines

                  conform   run the conformance suite against one target
                    --target reference | reference-recommended | apicurio   (default reference)
                    --registry-url URL        apicurio only, default http://localhost:8080
                    --group GROUP             apicurio only, default "default"
                    --secret VALUE            subscription secret the suite verifies against
                    --signature-header NAME   try an extra bespoke signature header
                    --checks LIST             comma separated check ids, default all
                    --quiet-period MILLIS     floor for the silence that ends a retry sequence
                    --max-wait MILLIS         longest a single scenario may run
                    --out FILE                write a markdown report
                    --json FILE               write a JSON report
                    --quiet                   less progress output

                  compare   run the suite against both reference policies and diff them
                    --checks LIST             comma separated check ids, default all
                    --out FILE                write a markdown comparison
                    --json FILE               write a JSON comparison, including a differences array

                  claims    benchmark claim strategies across dialects
                    --dialects LIST           comma separated: h2,postgresql,mysql,sqlserver
                    --rows N                  queued deliveries to drain, default 10000
                    --workers N               concurrent dispatchers, default 8
                    --batch N                 rows claimed per round, default 20
                    --out FILE                write a markdown report
                    --json FILE               write a JSON report

                Exit code is 1 if any check failed or any strategy proved incorrect.
                Container backed dialects need Docker. H2 does not.
                """);
    }

    private Main() {
    }
}
