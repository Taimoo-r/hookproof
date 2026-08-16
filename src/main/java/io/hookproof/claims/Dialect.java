package io.hookproof.claims;

/**
 * The four SQL dialects Apicurio Registry supports, and what each one offers a queue.
 *
 * <p>The portability story is more nuanced than "PostgreSQL has SKIP LOCKED and nothing else does".
 * PostgreSQL 9.5, MySQL 8.0 and Oracle all support {@code FOR UPDATE SKIP LOCKED}, and SQL Server
 * reaches the same behaviour with {@code WITH (UPDLOCK, READPAST)}. The dialect that has neither is
 * H2, which happens to be the one most tests run on. That is the real constraint: a compare and
 * swap fallback has to exist regardless, so the question is only whether the faster path is worth
 * maintaining alongside it.
 */
public enum Dialect {

    H2("h2", false, false),
    POSTGRESQL("postgresql", true, false),
    MYSQL("mysql", true, false),
    SQLSERVER("sqlserver", false, true);

    public static final String TABLE = "hookproof_deliveries";

    private final String id;
    private final boolean skipLocked;
    private final boolean readPast;

    Dialect(String id, boolean skipLocked, boolean readPast) {
        this.id = id;
        this.skipLocked = skipLocked;
        this.readPast = readPast;
    }

    public String id() {
        return id;
    }

    public boolean supportsSkipLocked() {
        return skipLocked;
    }

    public boolean supportsReadPast() {
        return readPast;
    }

    /** The name of the fast path this dialect offers, for report headings. */
    public String fastPathName() {
        if (skipLocked) {
            return "FOR UPDATE SKIP LOCKED";
        }
        if (readPast) {
            return "WITH (UPDLOCK, READPAST)";
        }
        return "none";
    }

    public static Dialect fromId(String value) {
        for (Dialect dialect : values()) {
            if (dialect.id.equalsIgnoreCase(value)) {
                return dialect;
            }
        }
        throw new IllegalArgumentException("unknown dialect " + value
                + ", expected one of h2, postgresql, mysql, sqlserver");
    }

    public String createTableSql() {
        String idType = this == SQLSERVER ? "NVARCHAR(64)" : "VARCHAR(64)";
        String statusType = this == SQLSERVER ? "NVARCHAR(16)" : "VARCHAR(16)";
        return """
                CREATE TABLE %s (
                  delivery_id %s NOT NULL PRIMARY KEY,
                  status %s NOT NULL,
                  attempt_count INT NOT NULL,
                  next_retry_at BIGINT NOT NULL,
                  claimed_by %s NULL,
                  claimed_at BIGINT NULL
                )""".formatted(TABLE, idType, statusType, idType);
    }

    public String createIndexSql() {
        return "CREATE INDEX idx_%s_due ON %s (status, next_retry_at)".formatted(TABLE, TABLE);
    }

    public String dropTableSql() {
        return this == SQLSERVER
                ? "DROP TABLE IF EXISTS " + TABLE
                : "DROP TABLE IF EXISTS " + TABLE;
    }

    public String insertSql() {
        return "INSERT INTO %s (delivery_id, status, attempt_count, next_retry_at, claimed_by, claimed_at) "
                .formatted(TABLE) + "VALUES (?, 'PENDING', 0, ?, NULL, NULL)";
    }

    /** Select due deliveries, optionally taking row locks and skipping any already held. */
    public String selectDueSql(boolean lockAndSkip) {
        if (this == SQLSERVER) {
            // SQL Server puts the row count before the column list and the hint after the table.
            String hint = lockAndSkip ? " WITH (UPDLOCK, READPAST)" : "";
            return """
                    SELECT TOP (?) delivery_id FROM %s%s
                     WHERE status = 'PENDING' AND next_retry_at <= ?
                     ORDER BY next_retry_at""".formatted(TABLE, hint);
        }
        String suffix = lockAndSkip ? " FOR UPDATE SKIP LOCKED" : "";
        return """
                SELECT delivery_id FROM %s
                 WHERE status = 'PENDING' AND next_retry_at <= ?
                 ORDER BY next_retry_at
                 LIMIT ?%s""".formatted(TABLE, suffix);
    }

    /** True when the row limit is the first bind parameter rather than the last. */
    public boolean limitComesFirst() {
        return this == SQLSERVER;
    }

    /** The compare and swap claim. Exactly one caller can see a row count of 1. */
    public String casClaimSql() {
        return """
                UPDATE %s SET status = 'IN_FLIGHT', claimed_by = ?, claimed_at = ?
                 WHERE delivery_id = ? AND status = 'PENDING'""".formatted(TABLE);
    }

    /** Marks rows already selected under a lock. No status guard needed, the lock did that job. */
    public String markClaimedSql() {
        return """
                UPDATE %s SET status = 'IN_FLIGHT', claimed_by = ?, claimed_at = ?
                 WHERE delivery_id = ?""".formatted(TABLE);
    }

    /** Single statement claim for SQL Server, returning the rows it took. */
    public String readPastClaimSql() {
        return """
                UPDATE TOP (?) %s WITH (UPDLOCK, READPAST)
                   SET status = 'IN_FLIGHT', claimed_by = ?, claimed_at = ?
                OUTPUT inserted.delivery_id
                 WHERE status = 'PENDING' AND next_retry_at <= ?""".formatted(TABLE);
    }

    public String countByStatusSql() {
        return "SELECT status, COUNT(*) FROM %s GROUP BY status".formatted(TABLE);
    }
}
