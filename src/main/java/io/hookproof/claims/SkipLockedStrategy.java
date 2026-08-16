package io.hookproof.claims;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Select the due rows under a row lock, skipping anything another worker already holds.
 *
 * <p>The database does the arbitration, so no worker ever reads a row it cannot have and there is
 * no wasted update. The whole claim runs in one transaction: if the process dies partway through,
 * the locks go with it and the rows return to the pool with no reclaim logic needed.
 *
 * <p>Available on PostgreSQL 9.5 and later and MySQL 8.0 and later. Not available on H2.
 *
 * <p><strong>It is not a free upgrade on MySQL.</strong> Measured against a real container, six
 * workers draining three thousand rows, this deadlocked while the same workload on PostgreSQL and
 * the portable compare-and-swap on both engines did not. The cause is lock ordering rather than
 * anything exotic: the select takes its locks through the {@code (status, next_retry_at)} index,
 * and the update that follows has to rewrite that same index entry because {@code status} is part
 * of it, so two transactions can end up wanting the same locks in opposite orders. All the rows
 * being due at the same instant, which is exactly what happens when an endpoint recovers, packs
 * them adjacently in that index and makes the overlap far more likely.
 *
 * <p>InnoDB regards this as normal and expects the application to reissue the transaction, which is
 * what the retry below does. Worth knowing before treating skip locked as a drop-in optimisation:
 * it buys throughput and costs you a deadlock path that compare-and-swap never has.
 */
public final class SkipLockedStrategy implements ClaimStrategy {

    @Override
    public String id() {
        return "skip-locked";
    }

    @Override
    public String description() {
        return "SELECT ... FOR UPDATE SKIP LOCKED inside a transaction, PostgreSQL and MySQL only";
    }

    @Override
    public boolean supports(Dialect dialect) {
        return dialect.supportsSkipLocked();
    }

    /**
     * Deadlock retries. InnoDB treats deadlock as an ordinary outcome and rolls one transaction
     * back, expecting the application to reissue it.
     */
    private static final int MAX_DEADLOCK_RETRIES = 10;

    @Override
    public List<String> claim(Connection connection, Dialect dialect, int batchSize, String worker, long now)
            throws SQLException {
        SQLException lastDeadlock = null;
        for (int attempt = 0; attempt <= MAX_DEADLOCK_RETRIES; attempt++) {
            try {
                return claimOnce(connection, dialect, batchSize, worker, now);
            } catch (SQLException e) {
                if (!isDeadlock(e)) {
                    throw e;
                }
                lastDeadlock = e;
                backOff(attempt);
            }
        }
        throw lastDeadlock;
    }

    /**
     * True for a deadlock or serialisation failure, by SQLState rather than by message.
     *
     * <p>40001 is the standard serialisation failure that MySQL raises here. PostgreSQL uses the
     * non standard 40P01 for a detected deadlock. Matching on the message text would break the
     * moment a driver is localised or reworded.
     */
    private static boolean isDeadlock(SQLException e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql) {
                String state = sql.getSQLState();
                if ("40001".equals(state) || "40P01".equals(state)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void backOff(int attempt) {
        try {
            // Jittered, because two workers that back off for the same interval simply deadlock
            // again on the retry. The ceiling is deliberately generous: a first attempt at this
            // topped out near 90ms in total and one worker in six still exhausted its budget under
            // real contention, which is a retry budget problem rather than an unworkable strategy.
            long ceiling = 1L << Math.min(attempt, 7);
            long millis = (long) (ceiling * (1 + java.util.concurrent.ThreadLocalRandom.current().nextDouble()));
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private List<String> claimOnce(Connection connection, Dialect dialect, int batchSize, String worker, long now)
            throws SQLException {
        boolean previousAutoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            List<String> locked = new ArrayList<>(batchSize);
            try (PreparedStatement select = connection.prepareStatement(dialect.selectDueSql(true))) {
                bindDueSelect(select, dialect, batchSize, now);
                try (ResultSet rows = select.executeQuery()) {
                    while (rows.next()) {
                        locked.add(rows.getString(1));
                    }
                }
            }

            if (locked.isEmpty()) {
                connection.commit();
                return List.of();
            }

            // Update in a stable order. Skip locked hands out disjoint row sets, so the primary key
            // locks cannot collide, but the update also rewrites the (status, next_retry_at) index
            // entry for every row it touches. Taking those in a consistent order across workers
            // removes one of the two directions a deadlock needs.
            locked.sort(java.util.Comparator.naturalOrder());

            // No status guard here. The lock taken above already excludes every other worker.
            try (PreparedStatement update = connection.prepareStatement(dialect.markClaimedSql())) {
                for (String deliveryId : locked) {
                    update.setString(1, worker);
                    update.setLong(2, now);
                    update.setString(3, deliveryId);
                    update.addBatch();
                }
                update.executeBatch();
            }

            connection.commit();
            return locked;
        } catch (SQLException e) {
            connection.rollback();
            throw e;
        } finally {
            connection.setAutoCommit(previousAutoCommit);
        }
    }
}
