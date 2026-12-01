package dev.agentsmaster.persistence;

import dev.agentsmaster.adapter_api.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

class CommittedCursorIT {
    static JdbcTemplate admin, jdbc;
    static String schema;
    static DriverManagerDataSource source;
    TransactionTemplate tx;
    JdbcEventWriter writer;
    JdbcEventReader reader;
    UUID actor, session;
    @BeforeAll static void database() {
        String url = required("AGENTSMASTER_TEST_JDBC_URL"), user = required("AGENTSMASTER_TEST_JDBC_USER"), password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        assertEquals("180006", admin.queryForObject("show server_version_num", String.class));
        schema = "task4_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + schema);
        source = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema, user, password);
        jdbc = new JdbcTemplate(source);
        Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
    }
    @AfterAll static void cleanup() { if (schema != null) admin.execute("drop schema " + schema + " cascade"); }
    @BeforeEach void fixture() {
        tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        actor = UUID.randomUUID();
        var copy = new WorkspaceRepository(jdbc, tx).register(actor, "workspace", "Test", "/srv/" + actor);
        var sessions = new SessionRepository(jdbc, tx);
        var agent = sessions.registerAgent(actor, "codex-0.162.1");
        session = sessions.create(actor, agent.agentId(), copy.workspaceCopyId(), null).sessionId();
        ExecutionFixtures.publishReady(jdbc, actor, session);
        writer = new JdbcEventWriter(jdbc);
        reader = new JdbcEventReader(jdbc, tx.getTransactionManager());
    }
    static SubmitTaskRequest req(String text, List<UUID> ids) { return new SubmitTaskRequest(text, ids, ExecutionFixtures.ON_REQUEST); }
    EventDraft draft() { return new EventDraft(UUID.randomUUID(), null, null, session, null, "output.delta", Instant.now(), 1, "adapter", JsonMapper.builder().build().createObjectNode().put("text", "safe")); }
    @Test void laterTransactionCannotAllocateOrCommitPastPausedEarlierTransaction() throws Exception {
        var allocated = new CountDownLatch(1); var release = new CountDownLatch(1); var started = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> tx.execute(s -> { var event = writer.append(draft()); allocated.countDown(); await(release); return event; }));
            assertTrue(allocated.await(10, TimeUnit.SECONDS));
            // Use a distinct business row so this specifically tests the global clock lock.
            UUID original = session;
            UUID secondSession = UUID.randomUUID();
            jdbc.update("insert into sessions(session_id,actor_id,agent_id,workspace_copy_id,state_namespace_id) select ?,actor_id,agent_id,workspace_copy_id,state_namespace_id from sessions where session_id=?", secondSession, original);
            var event = draft();
            var secondDraft = new EventDraft(event.eventId(), null, null, secondSession, null, event.type(), event.occurredAt(), 1, event.sourceType(), event.payload());
            var second = pool.submit(() -> tx.execute(s -> { started.countDown(); return writer.append(secondDraft); }));
            try {
                assertTrue(started.await(10, TimeUnit.SECONDS));
                assertThrows(TimeoutException.class, () -> second.get(300, TimeUnit.MILLISECONDS));
                assertTrue(reader.readAfter(0, 100, new EventScope(actor, null)).isEmpty());
            } finally { release.countDown(); }
            long a = first.get(10, TimeUnit.SECONDS).seq(), b = second.get(10, TimeUnit.SECONDS).seq();
            assertEquals(a + 1, b);
            assertEquals(List.of(a, b), reader.readAfter(0, 100, new EventScope(actor, null)).stream().map(StoredEvent::seq).toList());
        } finally { release.countDown(); }
    }
    @Test void rollbackHasNoVisibleEventAndDuplicateIdReplaysSameCursor() {
        var event = draft();
        tx.executeWithoutResult(s -> { writer.append(event); s.setRollbackOnly(); });
        assertTrue(reader.readAfter(0, 100, new EventScope(actor, session)).isEmpty());
        var stored = tx.execute(s -> writer.append(event));
        assertEquals(stored.seq(), tx.execute(s -> writer.append(event)).seq());
        assertEquals(1, reader.readAfter(0, 100, new EventScope(actor, session)).size());
        assertTrue(reader.readAfter(stored.seq(), 100, new EventScope(actor, session)).isEmpty());
    }
    @Test void ownerScopeUnknownRuntimeAndUnscopedPayloadFailClosed() {
        tx.execute(s -> writer.append(draft()));
        assertTrue(reader.readAfter(0, 100, new EventScope(UUID.randomUUID(), null)).isEmpty());
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(RepositoryException.class, () -> reader.readAfter(0, 100, new EventScope(UUID.randomUUID(), session))).code());
        var e = draft();
        assertThrows(IllegalArgumentException.class, () -> tx.execute(s -> writer.append(new EventDraft(e.eventId(), null, null, null, null, e.type(), e.occurredAt(), 1, e.sourceType(), e.payload()))));
        assertThrows(IllegalArgumentException.class, () -> tx.execute(s -> writer.append(new EventDraft(e.eventId(), UUID.randomUUID(), 1L, session, null, e.type(), e.occurredAt(), 1, e.sourceType(), e.payload()))));
        assertThrows(IllegalStateException.class, () -> writer.append(draft()));
    }
    @Test void retentionAndLargeCursorRemainLossless() {
        long previous = jdbc.queryForObject("select last_seq from event_clock where singleton=true", Long.class);
        try {
            jdbc.update("update event_clock set last_seq=9007199254740992 where singleton=true");
            var stored = tx.execute(s -> writer.append(draft()));
            assertEquals("9007199254740993", EventJsonCodec.toWire(stored).get("seq").asString());
            assertEquals("9007199254740993", new SnapshotRepository(jdbc, tx.getTransactionManager()).get(new EventScope(actor, session)).snapshotSeq());
            reader.pruneThrough(stored.seq());
            assertEquals(ErrorCode.CURSOR_EXPIRED, assertThrows(RepositoryException.class, () -> reader.readAfter(0, 100, new EventScope(actor, session))).code());
            assertTrue(reader.readAfter(stored.seq(), 100, new EventScope(actor, session)).isEmpty());
        } finally {
            jdbc.update("delete from events where seq> ?", previous);
            jdbc.update("delete from event_receipts where seq> ?", previous);
            jdbc.update("update event_clock set last_seq=?, retained_after=0 where singleton=true", previous);
        }
    }
    @Test void snapshotUsesOneCommittedViewDuringConcurrentTaskCommit() throws Exception {
        var command = new CommandRepository(jdbc, tx);
        var before = command.submit(actor, session, "before", req("before", List.of()));
        var locked = new CountDownLatch(1); var release = new CountDownLatch(1);
        try (var pool = Executors.newSingleThreadExecutor()) {
            var future = pool.submit(() -> tx.execute(s -> {
                jdbc.update("update tasks set state='running' where task_id=?", before.taskId());
                writer.append(new EventDraft(UUID.randomUUID(), null, null, session, before.taskId(), "task.state", Instant.now(), 1, "server", JsonMapper.builder().build().createObjectNode().put("state", "running")));
                locked.countDown(); await(release); return true;
            }));
            try {
                assertTrue(locked.await(10, TimeUnit.SECONDS));
                var snap = new SnapshotRepository(jdbc, tx.getTransactionManager()).get(new EventScope(actor, session));
                assertEquals("QUEUED", snap.tasks().getFirst().state().name());
                assertEquals(reader.readAfter(0, 100, new EventScope(actor, session)).getLast().seq(), Long.parseLong(snap.snapshotSeq()));
            } finally { release.countDown(); }
            future.get(10, TimeUnit.SECONDS);
            assertEquals("RUNNING", new SnapshotRepository(jdbc, tx.getTransactionManager()).get(new EventScope(actor, session)).tasks().getFirst().state().name());
        }
    }
    @Test void snapshotDoesNotMixStateCommittedAfterItsCursorRead() {
        var receipt = new CommandRepository(jdbc, tx).submit(actor, session, "snapshot-race", req("before", List.of()));
        long oldSeq = jdbc.queryForObject("select last_seq from event_clock", Long.class);
        var racingJdbc = new JdbcTemplate(source) {
            @Override public <T> T queryForObject(String sql, Class<T> type) {
                T result = super.queryForObject(sql, type);
                if (sql.startsWith("select last_seq")) {
                    var independent = new TransactionTemplate(tx.getTransactionManager());
                    independent.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
                    independent.executeWithoutResult(s -> {
                        jdbc.update("update tasks set state='running' where task_id=?", receipt.taskId());
                        writer.append(new EventDraft(UUID.randomUUID(), null, null, session, receipt.taskId(), "task.state", Instant.now(), 1, "server", JsonMapper.builder().build().createObjectNode().put("state", "running")));
                    });
                }
                return result;
            }
        };
        var snapshot = new SnapshotRepository(racingJdbc, tx.getTransactionManager()).get(new EventScope(actor, session));
        assertEquals(Long.toString(oldSeq), snapshot.snapshotSeq());
        assertEquals("QUEUED", snapshot.tasks().getFirst().state().name());
        assertEquals("running", jdbc.queryForObject("select state from tasks where task_id=?", String.class, receipt.taskId()));
    }
    static void await(CountDownLatch latch) { try { if (!latch.await(10, TimeUnit.SECONDS)) throw new AssertionError("latch timeout"); } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new AssertionError(e); } }
    static String required(String key) { return Objects.requireNonNull(System.getenv(key), key); }
}
