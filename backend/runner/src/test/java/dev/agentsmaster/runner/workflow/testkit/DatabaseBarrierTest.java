package dev.agentsmaster.runner.workflow.testkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class DatabaseBarrierTest {

    @Test
    void beginRejectsAnExistingManualTransactionWithoutTouchingIt() {
        FakeDb db = new FakeDb();
        db.autoCommit = false;

        IllegalStateException refusal = assertThrows(IllegalStateException.class,
            () -> DatabaseBarrier.begin(db.connection(), Set.of("task_run")));

        assertTrue(refusal.getMessage().contains("auto-commit"));
        assertEquals(0, db.commitCalls);
        assertEquals(0, db.rollbackCalls);
        assertEquals(0, db.setAutoCommitCalls);
    }

    @Test
    void beginRejectsAClosedConnection() {
        FakeDb db = new FakeDb();
        db.closed = true;
        assertThrows(IllegalStateException.class,
            () -> DatabaseBarrier.begin(db.connection(), Set.of("task_run")));
    }

    @Test
    void zeroRowForUpdateNeverCountsDownTheBarrier() throws Exception {
        FakeDb db = new FakeDb();
        db.zeroRows = true;
        try (DatabaseBarrier barrier = DatabaseBarrier.begin(db.connection(), Set.of("task_run"))) {
            assertThrows(DatabaseBarrier.NoMatchingRowException.class,
                () -> barrier.lockRow(new DatabaseBarrier.RowLock("task_run", "run_id"), "run-1"));
            assertFalse(barrier.isLocked());
            assertFalse(barrier.awaitLocked(Duration.ofMillis(20)));
        }
        assertEquals(1, db.rollbackCalls);
        assertTrue(db.autoCommit);
        assertTrue(db.statements.stream().anyMatch(sql -> sql.endsWith("for update")));
    }

    @Test
    void rowLockIsConstructedAsForUpdateAndChecksTheMatch() throws Exception {
        FakeDb db = new FakeDb();
        try (DatabaseBarrier barrier = DatabaseBarrier.begin(db.connection(), Set.of("task_run"))) {
            barrier.lockRow(new DatabaseBarrier.RowLock("task_run", "run_id"), "run-1");
            assertTrue(barrier.awaitLocked(Duration.ofSeconds(1)));
            assertEquals("select 1 from task_run where run_id = ? for update", db.statements.get(0));
            assertEquals(List.of("run-1"), db.binds);
            barrier.release();
        }
        assertEquals(1, db.commitCalls);
        assertEquals(0, db.rollbackCalls);
        assertTrue(db.autoCommit);
    }

    @Test
    void unsafeOrNonKeyRowTargetsAreRejectedBeforeSql() throws Exception {
        FakeDb db = new FakeDb();
        try (DatabaseBarrier barrier = DatabaseBarrier.begin(db.connection(), Set.of("task_run"))) {
            assertThrows(IllegalArgumentException.class,
                () -> new DatabaseBarrier.RowLock("task_run", "status"));
            assertThrows(IllegalArgumentException.class,
                () -> new DatabaseBarrier.RowLock("task_run", "run_id; drop table task_run"));
            assertTrue(db.statements.isEmpty());
        }
    }

    @Test
    void tableNotInAllowlistIsRejectedBeforeSql() throws Exception {
        FakeDb db = new FakeDb();
        try (DatabaseBarrier barrier = DatabaseBarrier.begin(db.connection(), Set.of("task_run"))) {
            assertThrows(DatabaseBarrier.TableNotAllowedException.class,
                () -> barrier.lockRow(new DatabaseBarrier.RowLock("reservation", "reservation_id"), "r-1"));
            assertThrows(DatabaseBarrier.TableNotAllowedException.class,
                () -> barrier.lockTable("reservation"));
            assertThrows(IllegalArgumentException.class,
                () -> barrier.lockTable("task_run; drop table task_run"));
            assertTrue(db.statements.isEmpty());
        }
    }

    @Test
    void commitFailureRollsBackAndCloseRetriesWhenTheFirstRollbackFails() throws Exception {
        FakeDb db = new FakeDb();
        db.commitFailure = true;
        db.rollbackFailure = true;
        DatabaseBarrier barrier = DatabaseBarrier.begin(db.connection(), Set.of("task_run"));
        barrier.lockTable("task_run");

        SQLException commitFailure = assertThrows(SQLException.class, barrier::release);
        assertEquals("commit failed", commitFailure.getMessage());
        assertEquals(1, commitFailure.getSuppressed().length);
        assertFalse(barrier.isFinished());

        db.rollbackFailure = false;
        barrier.close();

        assertTrue(barrier.isFinished());
        assertTrue(db.rollbackCalls >= 2);
        assertTrue(db.autoCommit);
    }

    @Test
    void commitFailureWithSuccessfulRollbackKeepsOriginalAsPrimary() throws Exception {
        FakeDb db = new FakeDb();
        db.commitFailure = true;
        DatabaseBarrier barrier = DatabaseBarrier.begin(db.connection(), Set.of("task_run"));
        barrier.lockTable("task_run");

        SQLException failure = assertThrows(SQLException.class, barrier::release);
        assertEquals("commit failed", failure.getMessage());
        assertEquals(0, failure.getSuppressed().length);
        assertEquals(1, db.rollbackCalls);
        assertTrue(barrier.isFinished());
        barrier.close();
        assertEquals(1, db.commitCalls, "close must not retry a commit");
    }

    @Test
    void commitSucceededButRestoreFailedIsRecordedAndCloseRetries() throws Exception {
        FakeDb db = new FakeDb();
        db.autoCommitRestoreFailures = 1;
        DatabaseBarrier barrier = DatabaseBarrier.begin(db.connection(), Set.of("task_run"));
        barrier.lockTable("task_run");

        DatabaseBarrier.AutoCommitRecoveryIncompleteException failure = assertThrows(
            DatabaseBarrier.AutoCommitRecoveryIncompleteException.class, barrier::release);

        assertTrue(barrier.isFinished());
        assertFalse(barrier.isAutoCommitRestored());
        assertNotNull(barrier.autoCommitRestoreFailure());
        assertEquals(1, db.commitCalls);
        assertFalse(db.autoCommit);

        barrier.close();

        assertTrue(barrier.isAutoCommitRestored());
        assertTrue(db.autoCommit);
        assertEquals(1, db.commitCalls, "close must not commit again");
        assertEquals(0, db.rollbackCalls, "close must not roll back a completed commit");
        assertEquals(3, db.setAutoCommitCalls, "begin + failed restore + retry restore");
    }

    @Test
    void rollbackSucceededButRestoreFailedIsSuppressedAndCloseRetries() throws Exception {
        FakeDb db = new FakeDb();
        db.commitFailure = true;
        db.autoCommitRestoreFailures = 1;
        DatabaseBarrier barrier = DatabaseBarrier.begin(db.connection(), Set.of("task_run"));
        barrier.lockTable("task_run");

        SQLException commitFailure = assertThrows(SQLException.class, barrier::release);
        assertEquals("commit failed", commitFailure.getMessage());
        assertEquals(1, commitFailure.getSuppressed().length, "restore failure is suppressed under commit failure");
        assertTrue(barrier.isFinished());
        assertFalse(barrier.isAutoCommitRestored());

        barrier.close();

        assertTrue(barrier.isAutoCommitRestored());
        assertTrue(db.autoCommit);
        assertEquals(1, db.commitCalls);
        assertEquals(1, db.rollbackCalls);
    }

    @Test
    void rollbackFailureNeverRestoresAutoCommitBeforeResolutionAndCloseCanRetry() throws Exception {
        FakeDb db = new FakeDb();
        db.commitFailure = true;
        db.rollbackFailure = true;
        DatabaseBarrier barrier = DatabaseBarrier.begin(db.connection(), Set.of("task_run"));
        barrier.lockTable("task_run");

        SQLException commitFailure = assertThrows(SQLException.class, barrier::release);
        assertFalse(barrier.isFinished(), "rollback failure leaves the transaction unresolved");
        assertFalse(barrier.isAutoCommitRestored());
        assertFalse(db.autoCommit, "auto-commit must stay false while the transaction is unresolved");
        assertEquals(1, db.setAutoCommitCalls, "only begin(false) may have run");
        assertEquals(1, commitFailure.getSuppressed().length, "rollback failure is suppressed");

        db.rollbackFailure = false;
        db.autoCommitRestoreFailures = 1;
        assertThrows(DatabaseBarrier.AutoCommitRecoveryIncompleteException.class, barrier::close);
        assertTrue(barrier.isFinished(), "rollback completed before the restore retry failed");
        assertFalse(barrier.isAutoCommitRestored());
        assertFalse(db.autoCommit);
        assertEquals(2, db.rollbackCalls, "release rollback + close retry");

        db.autoCommitRestoreFailures = 0;
        barrier.close();
        assertTrue(barrier.isAutoCommitRestored());
        assertTrue(db.autoCommit);
        assertEquals(1, db.commitCalls, "a failed commit must never be retried");
    }

    @Test
    void closeOnOpenBarrierRollsBackAndRestoresAutoCommit() throws Exception {
        FakeDb db = new FakeDb();
        DatabaseBarrier barrier = DatabaseBarrier.begin(db.connection(), Set.of("task_run"));
        barrier.lockTable("task_run");
        barrier.close();

        assertEquals(1, db.rollbackCalls);
        assertTrue(barrier.isFinished());
        assertTrue(barrier.isAutoCommitRestored());
        assertTrue(db.autoCommit);
        assertEquals(0, db.commitCalls);
    }

    @Test
    void releaseWithoutLockAndReleaseAfterCloseAreRejected() throws Exception {
        FakeDb db = new FakeDb();
        DatabaseBarrier barrier = DatabaseBarrier.begin(db.connection(), Set.of("task_run"));
        assertThrows(IllegalStateException.class, barrier::release);
        barrier.close();
        assertThrows(IllegalStateException.class, barrier::release);
    }

    @Test
    void aSecondLockOnTheSameBarrierIsRejected() throws Exception {
        FakeDb db = new FakeDb();
        try (DatabaseBarrier barrier = DatabaseBarrier.begin(db.connection(), Set.of("task_run"))) {
            barrier.lockTable("task_run");
            assertThrows(IllegalStateException.class,
                () -> barrier.lockRow(new DatabaseBarrier.RowLock("task_run", "run_id"), "run-1"));
        }
    }

    /** Minimal JDBC proxy: records only the methods DatabaseBarrier is allowed to use. */
    private static final class FakeDb {
        boolean autoCommit = true;
        boolean closed;
        boolean commitFailure;
        boolean rollbackFailure;
        boolean zeroRows;
        int commitCalls;
        int rollbackCalls;
        int setAutoCommitCalls;
        int autoCommitRestoreFailures;
        final List<String> statements = new ArrayList<>();
        final List<Object> binds = new ArrayList<>();

        Connection connection() {
            return proxy(Connection.class, (proxy, method, args) -> switch (method.getName()) {
                case "getAutoCommit" -> autoCommit;
                case "setAutoCommit" -> {
                    setAutoCommitCalls++;
                    boolean target = (Boolean) args[0];
                    if (target && autoCommitRestoreFailures > 0) {
                        autoCommitRestoreFailures--;
                        throw new SQLException("restore failed");
                    }
                    autoCommit = target;
                    yield null;
                }
                case "isClosed" -> closed;
                case "commit" -> {
                    commitCalls++;
                    if (commitFailure) throw new SQLException("commit failed");
                    yield null;
                }
                case "rollback" -> {
                    rollbackCalls++;
                    if (rollbackFailure) throw new SQLException("rollback failed");
                    yield null;
                }
                case "createStatement" -> statement();
                case "prepareStatement" -> {
                    statements.add((String) args[0]);
                    yield prepared();
                }
                case "close" -> {
                    closed = true;
                    yield null;
                }
                default -> defaultValue(method.getReturnType());
            });
        }

        private Statement statement() {
            return proxy(Statement.class, (proxy, method, args) -> switch (method.getName()) {
                case "execute" -> {
                    statements.add((String) args[0]);
                    yield false;
                }
                case "close" -> null;
                default -> defaultValue(method.getReturnType());
            });
        }

        private PreparedStatement prepared() {
            return proxy(PreparedStatement.class, (proxy, method, args) -> switch (method.getName()) {
                case "setObject" -> {
                    binds.add(args[1]);
                    yield null;
                }
                case "executeQuery" -> resultSet();
                case "close" -> null;
                default -> defaultValue(method.getReturnType());
            });
        }

        private ResultSet resultSet() {
            AtomicBoolean consumed = new AtomicBoolean();
            return proxy(ResultSet.class, (proxy, method, args) -> switch (method.getName()) {
                case "next" -> !zeroRows && !consumed.getAndSet(true);
                case "close" -> null;
                default -> defaultValue(method.getReturnType());
            });
        }

        @SuppressWarnings("unchecked")
        private static <T> T proxy(Class<T> type, InvocationHandler handler) {
            return (T) Proxy.newProxyInstance(FakeDb.class.getClassLoader(), new Class<?>[]{type}, handler);
        }

        private static Object defaultValue(Class<?> type) {
            if (type == boolean.class) return false;
            if (type == int.class) return 0;
            if (type == long.class) return 0L;
            if (type == double.class) return 0D;
            if (type == float.class) return 0F;
            if (type == short.class) return (short) 0;
            if (type == byte.class) return (byte) 0;
            if (type == char.class) return (char) 0;
            return null;
        }
    }
}
