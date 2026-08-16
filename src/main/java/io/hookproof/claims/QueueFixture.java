package io.hookproof.claims;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Creates and seeds the delivery queue table for one dialect. */
public final class QueueFixture implements AutoCloseable {

    /** Where to connect and which dialect it speaks. */
    public record DataSourceSpec(Dialect dialect, String url, String username, String password) {

        public static DataSourceSpec h2() {
            // LOCK_TIMEOUT matters here. Several workers deliberately contend for the same rows,
            // and H2's one second default turns ordinary contention into a thrown exception.
            return new DataSourceSpec(
                    Dialect.H2,
                    "jdbc:h2:mem:hookproof;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE;LOCK_TIMEOUT=10000",
                    "sa",
                    "");
        }

        public Connection open() throws SQLException {
            return DriverManager.getConnection(url, username, password);
        }
    }

    private final DataSourceSpec spec;
    private final Connection admin;

    public QueueFixture(DataSourceSpec spec) throws SQLException {
        this.spec = spec;
        this.admin = spec.open();
    }

    public Dialect dialect() {
        return spec.dialect();
    }

    public DataSourceSpec spec() {
        return spec;
    }

    /** Drops and recreates the table, then inserts {@code rows} deliveries all due immediately. */
    public void reseed(int rows) throws SQLException {
        try (Statement statement = admin.createStatement()) {
            statement.execute(spec.dialect().dropTableSql());
            statement.execute(spec.dialect().createTableSql());
            statement.execute(spec.dialect().createIndexSql());
        }

        boolean previousAutoCommit = admin.getAutoCommit();
        admin.setAutoCommit(false);
        try (PreparedStatement insert = admin.prepareStatement(spec.dialect().insertSql())) {
            long dueAt = System.currentTimeMillis() - 1_000;
            for (int i = 0; i < rows; i++) {
                insert.setString(1, UUID.randomUUID().toString());
                insert.setLong(2, dueAt);
                insert.addBatch();
                if (i % 1_000 == 0) {
                    insert.executeBatch();
                }
            }
            insert.executeBatch();
            admin.commit();
        } catch (SQLException e) {
            admin.rollback();
            throw e;
        } finally {
            admin.setAutoCommit(previousAutoCommit);
        }
    }

    public Map<String, Integer> countByStatus() throws SQLException {
        Map<String, Integer> counts = new LinkedHashMap<>();
        try (Statement statement = admin.createStatement();
             ResultSet rows = statement.executeQuery(spec.dialect().countByStatusSql())) {
            while (rows.next()) {
                counts.put(rows.getString(1), rows.getInt(2));
            }
        }
        return counts;
    }

    public int countWithStatus(String status) throws SQLException {
        return countByStatus().getOrDefault(status, 0);
    }

    @Override
    public void close() throws SQLException {
        try (Statement statement = admin.createStatement()) {
            statement.execute(spec.dialect().dropTableSql());
        } catch (SQLException ignored) {
            // the container is about to go away anyway
        }
        admin.close();
    }
}
