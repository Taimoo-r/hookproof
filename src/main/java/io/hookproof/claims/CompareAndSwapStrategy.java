package io.hookproof.claims;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Read the due rows, then try to flip each one from PENDING with a guarded update.
 *
 * <p>Only the caller whose update reports one affected row owns the delivery. Everyone else sees
 * zero and moves on. This needs nothing beyond ordinary SQL, so it is the one strategy that works
 * on all four dialects, and it is the fallback the faster paths degrade to.
 *
 * <p>The cost is one round trip per candidate row rather than per batch, which is what the
 * benchmark is there to quantify.
 */
public final class CompareAndSwapStrategy implements ClaimStrategy {

    @Override
    public String id() {
        return "cas";
    }

    @Override
    public String description() {
        return "guarded UPDATE ... WHERE id = ? AND status = 'PENDING', portable to every dialect";
    }

    @Override
    public boolean supports(Dialect dialect) {
        return true;
    }

    @Override
    public List<String> claim(Connection connection, Dialect dialect, int batchSize, String worker, long now)
            throws SQLException {
        List<String> candidates = new ArrayList<>(batchSize);
        try (PreparedStatement select = connection.prepareStatement(dialect.selectDueSql(false))) {
            bindDueSelect(select, dialect, batchSize, now);
            try (ResultSet rows = select.executeQuery()) {
                while (rows.next()) {
                    candidates.add(rows.getString(1));
                }
            }
        }

        if (candidates.isEmpty()) {
            return List.of();
        }

        List<String> claimed = new ArrayList<>(candidates.size());
        try (PreparedStatement update = connection.prepareStatement(dialect.casClaimSql())) {
            for (String deliveryId : candidates) {
                update.setString(1, worker);
                update.setLong(2, now);
                update.setString(3, deliveryId);
                if (update.executeUpdate() == 1) {
                    claimed.add(deliveryId);
                }
            }
        }
        return claimed;
    }
}
