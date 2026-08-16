package io.hookproof.claims;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The same correctness property, on the dialects that need a container.
 *
 * <p>Excluded from the default build. Run with {@code -Dgroups=containers}, and expect it to be
 * slow the first time: the SQL Server image alone is well over a gigabyte.
 *
 * <p>These exist because a claim strategy that is correct on H2 tells you very little. Isolation
 * levels, lock escalation and the exact meaning of an affected row count all differ per engine, and
 * a guarded update that quietly claims a row twice under one of them is precisely the bug that
 * would never show up in a test suite running only on H2.
 */
@Tag("containers")
class ContainerClaimStrategyTest {

    private static final ClaimBenchmark.Settings SETTINGS = ClaimBenchmark.Settings.defaults()
            .withRows(3_000)
            .withWorkers(6)
            .withBatchSize(20);

    @ParameterizedTest(name = "compare and swap is correct on {0}")
    @EnumSource(value = Dialect.class, names = {"POSTGRESQL", "MYSQL"})
    @DisplayName("compare and swap claims every row exactly once")
    void compareAndSwapIsCorrect(Dialect dialect) throws Exception {
        assertCorrect(dialect, new CompareAndSwapStrategy());
    }

    @ParameterizedTest(name = "skip locked is correct on {0}")
    @EnumSource(value = Dialect.class, names = {"POSTGRESQL", "MYSQL"})
    @DisplayName("FOR UPDATE SKIP LOCKED claims every row exactly once where it is available")
    void skipLockedIsCorrect(Dialect dialect) throws Exception {
        assertCorrect(dialect, new SkipLockedStrategy());
    }

    /**
     * SQL Server is tagged separately because its image is well over a gigabyte. CI excludes this
     * tag by name rather than by naming the other test methods, so adding a test here cannot
     * silently drop out of the run.
     */
    @Tag("sqlserver")
    @ParameterizedTest(name = "compare and swap is correct on {0}")
    @EnumSource(value = Dialect.class, names = {"SQLSERVER"})
    @DisplayName("compare and swap claims every row exactly once on SQL Server")
    void compareAndSwapIsCorrectOnSqlServer(Dialect dialect) throws Exception {
        assertCorrect(dialect, new CompareAndSwapStrategy());
    }

    @Tag("sqlserver")
    @ParameterizedTest(name = "readpast is correct on {0}")
    @EnumSource(value = Dialect.class, names = {"SQLSERVER"})
    @DisplayName("UPDLOCK plus READPAST claims every row exactly once on SQL Server")
    void readPastIsCorrect(Dialect dialect) throws Exception {
        assertCorrect(dialect, new ReadPastStrategy());
    }

    private static void assertCorrect(Dialect dialect, ClaimStrategy strategy) throws Exception {
        try (ManagedDialect managed = ManagedDialect.start(dialect);
             QueueFixture fixture = managed.openFixture()) {

            BenchmarkResult result = new ClaimBenchmark().run(fixture, strategy, SETTINGS);

            assertEquals(0, result.duplicateClaims(),
                    "%s on %s handed the same delivery to two workers".formatted(strategy.id(), dialect.id()));
            assertEquals(0, result.unclaimed(),
                    "%s on %s left deliveries unclaimed".formatted(strategy.id(), dialect.id()));
            assertEquals(SETTINGS.rows(), result.totalClaimed());
            assertTrue(result.throughputPerSecond() > 0);
        }
    }
}
