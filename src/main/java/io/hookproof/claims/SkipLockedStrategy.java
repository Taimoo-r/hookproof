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

    @Override
    public List<String> claim(Connection connection, Dialect dialect, int batchSize, String worker, long now)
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
