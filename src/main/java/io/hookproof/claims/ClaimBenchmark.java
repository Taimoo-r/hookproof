package io.hookproof.claims;

import java.sql.Connection;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Drains a seeded queue with several workers at once and measures what happened.
 *
 * <p>Correctness is checked before speed. Every id every worker claimed is collected and compared,
 * so a strategy that hands the same delivery to two workers is caught rather than rewarded for
 * being quick about it.
 *
 * <p>What this is not: a benchmark in the publishable sense. Everything runs on one machine, the
 * database is usually a container on that same machine, and no attempt is made to model network
 * latency between a dispatcher and its database. The ratio between two strategies measured in the
 * same run is meaningful. The absolute numbers are not, and the report says so.
 */
public final class ClaimBenchmark {

    public record Settings(int rows, int workers, int batchSize, int warmupRows, Duration maxDuration) {

        public static Settings defaults() {
            return new Settings(10_000, 8, 20, 500, Duration.ofMinutes(3));
        }

        public Settings withRows(int value) {
            return new Settings(value, workers, batchSize, warmupRows, maxDuration);
        }

        public Settings withWorkers(int value) {
            return new Settings(rows, value, batchSize, warmupRows, maxDuration);
        }

        public Settings withBatchSize(int value) {
            return new Settings(rows, workers, value, warmupRows, maxDuration);
        }
    }

    public BenchmarkResult run(QueueFixture fixture, ClaimStrategy strategy, Settings settings) throws Exception {
        if (!strategy.supports(fixture.dialect())) {
            throw new IllegalArgumentException(
                    "%s does not support %s".formatted(strategy.id(), fixture.dialect().id()));
        }

        // Warm up the JIT, the connection pool inside the driver and the database's own caches, so
        // the measured run is not paying for one off costs.
        if (settings.warmupRows() > 0) {
            fixture.reseed(settings.warmupRows());
            drain(fixture, strategy, new Settings(
                    settings.warmupRows(), settings.workers(), settings.batchSize(), 0, Duration.ofMinutes(1)));
        }

        fixture.reseed(settings.rows());
        Drain drain = drain(fixture, strategy, settings);

        Set<String> distinct = new HashSet<>(drain.claimedIds);
        int duplicates = drain.claimedIds.size() - distinct.size();
        int unclaimed = settings.rows() - distinct.size();

        return new BenchmarkResult(
                fixture.dialect(),
                strategy.id(),
                settings.rows(),
                settings.workers(),
                settings.batchSize(),
                drain.elapsedMillis,
                drain.claimedIds.size(),
                duplicates,
                Math.max(0, unclaimed));
    }

    private record Drain(List<String> claimedIds, long elapsedMillis) {
    }

    private Drain drain(QueueFixture fixture, ClaimStrategy strategy, Settings settings) throws Exception {
        AtomicInteger totalClaimed = new AtomicInteger();
        List<String> allClaimed = Collections.synchronizedList(new ArrayList<>(settings.rows()));
        CountDownLatch ready = new CountDownLatch(settings.workers());
        CountDownLatch go = new CountDownLatch(1);
        List<Thread> workers = new ArrayList<>(settings.workers());
        List<Exception> failures = Collections.synchronizedList(new ArrayList<>());

        long deadline = System.nanoTime() + settings.maxDuration().toNanos();

        for (int i = 0; i < settings.workers(); i++) {
            String workerName = "worker-" + i;
            Thread thread = new Thread(() -> {
                List<String> mine = new ArrayList<>();
                try (Connection connection = fixture.spec().open()) {
                    ready.countDown();
                    go.await();

                    while (totalClaimed.get() < settings.rows() && System.nanoTime() < deadline) {
                        List<String> claimed = strategy.claim(
                                connection,
                                fixture.dialect(),
                                settings.batchSize(),
                                workerName,
                                System.currentTimeMillis());

                        if (claimed.isEmpty()) {
                            // Another worker may still be mid batch, so an empty round is not proof
                            // the queue is drained. Yield briefly rather than spinning on the database.
                            Thread.sleep(1);
                            continue;
                        }
                        mine.addAll(claimed);
                        totalClaimed.addAndGet(claimed.size());
                    }
                } catch (Exception e) {
                    failures.add(e);
                } finally {
                    allClaimed.addAll(mine);
                }
            }, workerName);
            thread.setDaemon(true);
            workers.add(thread);
            thread.start();
        }

        ready.await();
        long started = System.nanoTime();
        go.countDown();
        for (Thread worker : workers) {
            worker.join();
        }
        long elapsedMillis = (System.nanoTime() - started) / 1_000_000L;

        if (!failures.isEmpty()) {
            throw new IllegalStateException(
                    "%d worker(s) failed, first was: %s".formatted(failures.size(), failures.get(0)), failures.get(0));
        }
        return new Drain(new ArrayList<>(allClaimed), elapsedMillis);
    }
}
