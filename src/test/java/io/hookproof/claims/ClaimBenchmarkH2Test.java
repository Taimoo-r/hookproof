package io.hookproof.claims;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Correctness of the claim path, on the one dialect that needs no container.
 *
 * <p>Throughput is not asserted, because a number from a laptop is not a fact worth defending. What
 * is asserted is the property the whole design rests on: several dispatchers hammering the same
 * queue must between them claim every delivery exactly once.
 */
class ClaimBenchmarkH2Test {

    @Test
    @DisplayName("compare and swap claims every row exactly once under contention")
    void compareAndSwapIsCorrectUnderContention() throws Exception {
        ClaimBenchmark.Settings settings = ClaimBenchmark.Settings.defaults()
                .withRows(2_000)
                .withWorkers(6)
                .withBatchSize(10);

        try (ManagedDialect managed = ManagedDialect.start(Dialect.H2);
             QueueFixture fixture = managed.openFixture()) {

            BenchmarkResult result = new ClaimBenchmark().run(fixture, new CompareAndSwapStrategy(), settings);

            assertEquals(0, result.duplicateClaims(),
                    "two workers claimed the same delivery, which breaks at-most-once dispatch");
            assertEquals(0, result.unclaimed(), "some deliveries were never claimed");
            assertEquals(2_000, result.totalClaimed());
            assertTrue(result.isCorrect());
            assertEquals(2_000, fixture.countWithStatus("IN_FLIGHT"));
        }
    }

    @Test
    @DisplayName("H2 offers no skip locked path, so the strategy declines rather than producing nonsense")
    void skipLockedDeclinesOnH2() {
        assertTrue(new CompareAndSwapStrategy().supports(Dialect.H2));
        assertEquals(false, new SkipLockedStrategy().supports(Dialect.H2));
        assertEquals(false, new ReadPastStrategy().supports(Dialect.H2));
        assertEquals("none", Dialect.H2.fastPathName());
    }

    @Test
    @DisplayName("the dialects that do have a fast path name it correctly")
    void fastPathsAreNamedPerDialect() {
        assertEquals("FOR UPDATE SKIP LOCKED", Dialect.POSTGRESQL.fastPathName());
        assertEquals("FOR UPDATE SKIP LOCKED", Dialect.MYSQL.fastPathName());
        assertEquals("WITH (UPDLOCK, READPAST)", Dialect.SQLSERVER.fastPathName());
    }
}
