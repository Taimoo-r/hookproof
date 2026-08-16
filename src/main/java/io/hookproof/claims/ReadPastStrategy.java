package io.hookproof.claims;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * SQL Server's equivalent of skip locked, as a single statement.
 *
 * <p>{@code UPDATE TOP (n) ... WITH (UPDLOCK, READPAST) ... OUTPUT inserted.delivery_id} takes the
 * update locks, walks past rows another worker holds, and returns the rows it took, all in one
 * round trip. It is the tightest of the three strategies, which is a useful counterweight to the
 * habit of treating SKIP LOCKED as the only fast path worth having.
 */
public final class ReadPastStrategy implements ClaimStrategy {

    @Override
    public String id() {
        return "readpast";
    }

    @Override
    public String description() {
        return "single statement UPDATE TOP (n) WITH (UPDLOCK, READPAST) ... OUTPUT, SQL Server only";
    }

    @Override
    public boolean supports(Dialect dialect) {
        return dialect.supportsReadPast();
    }

    @Override
    public List<String> claim(Connection connection, Dialect dialect, int batchSize, String worker, long now)
            throws SQLException {
        List<String> claimed = new ArrayList<>(batchSize);
        try (PreparedStatement statement = connection.prepareStatement(dialect.readPastClaimSql())) {
            statement.setInt(1, batchSize);
            statement.setString(2, worker);
            statement.setLong(3, now);
            statement.setLong(4, now);

            boolean hasResultSet = statement.execute();
            if (hasResultSet) {
                try (ResultSet rows = statement.getResultSet()) {
                    while (rows.next()) {
                        claimed.add(rows.getString(1));
                    }
                }
            }
        }
        return claimed;
    }
}
