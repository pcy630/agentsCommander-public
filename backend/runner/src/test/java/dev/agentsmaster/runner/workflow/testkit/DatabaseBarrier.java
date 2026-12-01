package dev.agentsmaster.runner.workflow.testkit;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Test-only database barrier for claim/stop/delete races.
 *
 * <p>A sleep is not a lock-order proof. This helper owns one auto-commit connection, starts a
 * transaction, takes one explicitly named table lock or one constructed primary-key row lock, and only
 * then lets the test start the competing operation. The test can observe the waiter through
 * PostgreSQL's own lock views and release the barrier by committing.
 *
 * <p>There is deliberately no caller-supplied SQL. A row lock is built from a validated
 * {@link RowLock} target as {@code SELECT 1 FROM <table> WHERE <key> = ? FOR UPDATE}; the result set
 * must contain exactly the row. A plain SELECT, a zero-row match, or an unsafe identifier cannot count
 * down the latch. This is the difference between "the test ran a query" and "the test proved it held a
 * row lock".
 *
 * <p>Ownership is explicit: {@link #begin(Connection, Set)} rejects a connection that is already in a
 * manual transaction ({@code autoCommit=false}) before changing anything. The barrier therefore never
 * commits or rolls back a caller's existing business transaction. After commit/rollback it restores
 * auto-commit when cleanup succeeded; if cleanup fails, the original SQLException is preserved and the
 * close path still attempts cleanup.
 *
 * <p>This is an E2 tool only. It requires a dedicated test database and is not exercised by the
 * offline unit tests beyond controlled JDBC stubs.
 */
public final class DatabaseBarrier implements AutoCloseable {

    private static final Pattern IDENTIFIER = Pattern.compile("[a-z_][a-z0-9_]*");
    private static final Pattern PRIMARY_KEY = Pattern.compile("(id|[a-z_][a-z0-9_]*_id)");

    /** The only row-lock shape this helper will construct. */
    public record RowLock(String table, String keyColumn) {
        public RowLock {
            requireIdentifier(table, "table");
            requireIdentifier(keyColumn, "key column");
            if (!PRIMARY_KEY.matcher(keyColumn).matches())
                throw new IllegalArgumentException("row lock key must be an id column: " + keyColumn);
        }
    }

    /** The target table was not in the caller-provided allowlist. */
    public static final class TableNotAllowedException extends IllegalArgumentException {
        public TableNotAllowedException(String table) {
            super("table is not in the barrier allowlist: " + table);
        }
    }

    /** The constructed FOR UPDATE query matched no row, so no row lock was proven. */
    public static final class NoMatchingRowException extends SQLException {
        public NoMatchingRowException(RowLock target) {
            super("FOR UPDATE matched no row for " + target.table() + "." + target.keyColumn());
        }
    }

    /**
     * The transaction completed, but the connection's auto-commit mode was not restored.
     *
     * <p>This is a separate recovery fact, not a commit/rollback failure. The transaction is already
     * resolved; callers must not commit or roll it back again. {@link #close()} retries only the
     * auto-commit restoration.
     */
    public static final class AutoCommitRecoveryIncompleteException extends SQLException {
        public AutoCommitRecoveryIncompleteException(String message, SQLException cause) {
            super(message, cause);
        }
    }

    private enum State { OPEN, COMMITTED, ROLLED_BACK, COMMIT_FAILED }

    private final Connection connection;
    private final Set<String> allowedTables;
    private final CountDownLatch locked = new CountDownLatch(1);
    private volatile State state = State.OPEN;
    private volatile boolean lockAcquired;
    private volatile boolean rollbackCompleted;
    private volatile boolean autoCommitRestored;
    private volatile SQLException autoCommitRestoreFailure;

    private DatabaseBarrier(Connection connection, Set<String> allowedTables) {
        this.connection = connection;
        this.allowedTables = allowedTables;
    }

    /**
     * Starts a barrier transaction.
     *
     * <p>The connection must be open and in auto-commit mode. That is the explicit ownership boundary:
     * a connection with an active manual transaction is rejected before any state is changed, so this
     * helper can never roll back a caller's business transaction.
     *
     * @param allowedTables the exact tables this barrier may lock; empty is rejected
     */
    public static DatabaseBarrier begin(Connection connection, Set<String> allowedTables) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(allowedTables, "allowedTables");
        if (allowedTables.isEmpty())
            throw new IllegalArgumentException("at least one allowed table is required");
        var validated = new LinkedHashSet<String>();
        for (String table : allowedTables) {
            requireIdentifier(table, "allowed table");
            validated.add(table);
        }
        if (connection.isClosed()) throw new IllegalStateException("barrier connection is closed");
        if (!connection.getAutoCommit())
            throw new IllegalStateException(
                "barrier requires an auto-commit connection; an existing transaction is not owned by this test");
        DatabaseBarrier barrier = new DatabaseBarrier(connection, Set.copyOf(validated));
        connection.setAutoCommit(false);
        return barrier;
    }

    /** Takes {@code LOCK TABLE ... IN EXCLUSIVE MODE} on the owned connection. */
    public DatabaseBarrier lockTable(String table) throws SQLException {
        requireAllowed(table);
        requireOpen();
        requireNotLocked();
        try (Statement statement = connection.createStatement()) {
            statement.execute("lock table " + table + " in exclusive mode");
        } catch (SQLException failure) {
            throw cleanupAfterFailure(failure);
        }
        markLocked();
        return this;
    }

    /**
     * Takes a row lock with a constructed {@code SELECT 1 ... FOR UPDATE} and verifies a row matched.
     *
     * <p>Zero rows means "no lock proven": the method rolls back, restores ownership state when
     * possible, and throws {@link NoMatchingRowException}. It never counts down {@link #awaitLocked}.
     */
    public DatabaseBarrier lockRow(RowLock target, Object key) throws SQLException {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(key, "key");
        requireAllowed(target.table());
        requireOpen();
        requireNotLocked();
        String sql = "select 1 from " + target.table() + " where " + target.keyColumn() + " = ? for update";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setObject(1, key);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) throw new NoMatchingRowException(target);
            }
        } catch (SQLException failure) {
            throw cleanupAfterFailure(failure);
        }
        markLocked();
        return this;
    }

    /** Waits until a table or row lock has been proven; false means no lock was acquired. */
    public boolean awaitLocked(Duration timeout) {
        try {
            return locked.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** True only after a successful table or row lock; never set by a plain SELECT or zero rows. */
    public boolean isLocked() { return lockAcquired; }

    /** True after a successful commit or a completed rollback. */
    public boolean isFinished() {
        State current = state;
        return current == State.COMMITTED || current == State.ROLLED_BACK;
    }

    /** True only when the original auto-commit mode was restored after a completed transaction. */
    public boolean isAutoCommitRestored() { return autoCommitRestored; }

    /** The last auto-commit restoration failure, or null when restoration succeeded. */
    public SQLException autoCommitRestoreFailure() { return autoCommitRestoreFailure; }

    /**
     * Commits the barrier transaction. If commit fails, the original failure is preserved, a rollback
     * is attempted immediately, and {@link #close()} can retry cleanup if that rollback also failed.
     */
    public void release() throws SQLException {
        if (state != State.OPEN)
            throw new IllegalStateException("barrier is not open: " + state);
        if (!lockAcquired)
            throw new IllegalStateException("barrier has not proven a lock");
        try {
            connection.commit();
            state = State.COMMITTED;
        } catch (SQLException commitFailure) {
            state = State.COMMIT_FAILED;
            rollbackAfterCommitFailure(commitFailure);
            throw commitFailure;
        }
        SQLException restoreFailure = restoreAutoCommitOnce();
        if (restoreFailure != null) throw restorationIncomplete("commit", restoreFailure);
    }

    /**
     * Cleans up an uncommitted barrier. Idempotent for a completed commit/rollback. If a previous commit
     * failed but its rollback did not complete, close retries the rollback and preserves the original
     * commit failure as the primary exception when called from try-with-resources.
     */
    @Override public void close() throws SQLException {
        State current = state;
        if (current == State.COMMITTED || current == State.ROLLED_BACK) {
            // The transaction is already resolved. Only a pending auto-commit restoration is retried;
            // this must never commit or roll back again.
            retryAutoCommitRestoration();
            return;
        }
        if (current == State.COMMIT_FAILED && rollbackCompleted) {
            retryAutoCommitRestoration();
            return;
        }
        try {
            connection.rollback();
            rollbackCompleted = true;
            state = State.ROLLED_BACK;
        } catch (SQLException rollbackFailure) {
            // Do not set autoCommit=true here: the transaction outcome is unresolved.
            throw rollbackFailure;
        }
        retryAutoCommitRestoration();
    }

    private void rollbackAfterCommitFailure(SQLException commitFailure) {
        try {
            connection.rollback();
            rollbackCompleted = true;
            state = State.ROLLED_BACK;
            SQLException restoreFailure = restoreAutoCommitOnce();
            if (restoreFailure != null) commitFailure.addSuppressed(restoreFailure);
        } catch (SQLException rollbackFailure) {
            commitFailure.addSuppressed(rollbackFailure);
            // Leave the connection in manual mode: setting autoCommit=true could commit an unknown
            // partial transaction after a failed rollback. close() will retry the rollback first.
        }
    }

    private SQLException cleanupAfterFailure(SQLException failure) {
        state = State.COMMIT_FAILED;
        try {
            connection.rollback();
            rollbackCompleted = true;
            state = State.ROLLED_BACK;
            SQLException restoreFailure = restoreAutoCommitOnce();
            if (restoreFailure != null) failure.addSuppressed(restoreFailure);
        } catch (SQLException rollbackFailure) {
            failure.addSuppressed(rollbackFailure);
        }
        return failure;
    }

    /**
     * Restores auto-commit exactly once per call, recording a failure instead of throwing it.
     *
     * <p>Callers decide whether the failure is a primary exception (after a successful commit) or a
     * suppressed cleanup failure (after a rollback). The transaction is never retried here.
     */
    private SQLException restoreAutoCommitOnce() {
        if (autoCommitRestored) return null;
        try {
            connection.setAutoCommit(true);
            autoCommitRestored = true;
            autoCommitRestoreFailure = null;
            return null;
        } catch (SQLException failure) {
            autoCommitRestoreFailure = failure;
            return failure;
        }
    }

    private void retryAutoCommitRestoration() throws SQLException {
        SQLException failure = restoreAutoCommitOnce();
        if (failure != null) throw restorationIncomplete("transaction cleanup", failure);
    }

    private static AutoCommitRecoveryIncompleteException restorationIncomplete(String when, SQLException cause) {
        return new AutoCommitRecoveryIncompleteException(
            "auto-commit restoration incomplete after " + when + "; transaction must not be re-run", cause);
    }

    private void markLocked() {
        if (!lockAcquired) {
            lockAcquired = true;
            locked.countDown();
        }
    }

    private void requireOpen() {
        if (state != State.OPEN) throw new IllegalStateException("barrier is not open: " + state);
    }

    private void requireNotLocked() {
        if (lockAcquired) throw new IllegalStateException("barrier already holds a lock");
    }

    private void requireAllowed(String table) {
        requireIdentifier(table, "table");
        if (!allowedTables.contains(table)) throw new TableNotAllowedException(table);
    }

    private static void requireIdentifier(String value, String label) {
        if (value == null || !IDENTIFIER.matcher(value).matches())
            throw new IllegalArgumentException(label + " must be a simple lower-case identifier: " + value);
    }
}
