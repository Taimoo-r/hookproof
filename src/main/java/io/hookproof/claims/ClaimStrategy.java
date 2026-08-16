package io.hookproof.claims;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;

/** How a dispatcher takes exclusive ownership of queued deliveries. */
public interface ClaimStrategy {

    String id();

    String description();

    boolean supports(Dialect dialect);

    /**
     * Claims up to {@code batchSize} due deliveries.
     *
     * @return the ids this caller now owns. A correct strategy never returns an id that another
     *         caller also returned, on any dialect, under any amount of contention.
     */
    List<String> claim(Connection connection, Dialect dialect, int batchSize, String worker, long now)
            throws SQLException;

    /** Binds the row limit and the due time, which swap places on SQL Server. */
    default void bindDueSelect(PreparedStatement statement, Dialect dialect, int batchSize, long now)
            throws SQLException {
        if (dialect.limitComesFirst()) {
            statement.setInt(1, batchSize);
            statement.setLong(2, now);
        } else {
            statement.setLong(1, now);
            statement.setInt(2, batchSize);
        }
    }
}
