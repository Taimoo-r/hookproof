package io.hookproof.claims;

import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.containers.MSSQLServerContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * Brings up whatever a dialect needs, so the benchmark can ask for "postgresql" and not care.
 *
 * <p>H2 runs in process. The other three come up as containers, which is why the container backed
 * runs are opt in: pulling SQL Server alone is well over a gigabyte, and on Docker Desktop it takes
 * long enough that nobody wants it in a default build.
 */
public final class ManagedDialect implements AutoCloseable {

    private static final String POSTGRES_IMAGE = "postgres:16-alpine";
    private static final String MYSQL_IMAGE = "mysql:8.4";
    private static final String SQLSERVER_IMAGE = "mcr.microsoft.com/mssql/server:2022-latest";

    private final Dialect dialect;
    private final JdbcDatabaseContainer<?> container;
    private final QueueFixture.DataSourceSpec spec;

    private ManagedDialect(Dialect dialect, JdbcDatabaseContainer<?> container, QueueFixture.DataSourceSpec spec) {
        this.dialect = dialect;
        this.container = container;
        this.spec = spec;
    }

    public static ManagedDialect start(Dialect dialect) {
        return switch (dialect) {
            case H2 -> new ManagedDialect(dialect, null, QueueFixture.DataSourceSpec.h2());
            case POSTGRESQL -> fromContainer(dialect, new PostgreSQLContainer<>(POSTGRES_IMAGE));
            case MYSQL -> fromContainer(dialect, new MySQLContainer<>(MYSQL_IMAGE));
            case SQLSERVER -> fromContainer(dialect,
                    new MSSQLServerContainer<>(SQLSERVER_IMAGE).acceptLicense());
        };
    }

    private static ManagedDialect fromContainer(Dialect dialect, JdbcDatabaseContainer<?> container) {
        container.start();
        return new ManagedDialect(dialect, container, new QueueFixture.DataSourceSpec(
                dialect, container.getJdbcUrl(), container.getUsername(), container.getPassword()));
    }

    public Dialect dialect() {
        return dialect;
    }

    public QueueFixture.DataSourceSpec spec() {
        return spec;
    }

    public QueueFixture openFixture() throws java.sql.SQLException {
        return new QueueFixture(spec);
    }

    /** A one line description of what was actually measured, for the report header. */
    public String describe() {
        if (container == null) {
            return "H2 in process";
        }
        return "%s container %s".formatted(dialect.id(), container.getDockerImageName());
    }

    @Override
    public void close() {
        if (container != null) {
            container.stop();
        }
    }
}
