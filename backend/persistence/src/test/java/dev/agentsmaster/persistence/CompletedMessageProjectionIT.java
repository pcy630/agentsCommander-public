package dev.agentsmaster.persistence;

import dev.agentsmaster.adapter_api.SubmitTaskRequest;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

/** Real PostgreSQL projection semantics: bounded completed-message admission, replay and retention. */
class CompletedMessageProjectionIT {
    static final JsonMapper JSON = JsonMapper.builder().build();
    static JdbcTemplate admin, jdbc;
    static String schema;
    static DriverManagerDataSource source;
    TransactionTemplate tx;
    CompletedMessageProjection projection;
    UUID actor, session, task, runtime;
    final long epoch = 3;

    @BeforeAll static void database() {
        String url = Objects.requireNonNull(System.getenv("AGENTSMASTER_TEST_JDBC_URL"));
        String user = Objects.requireNonNull(System.getenv("AGENTSMASTER_TEST_JDBC_USER")), password = Objects.requireNonNull(System.getenv("AGENTSMASTER_TEST_JDBC_PASSWORD"));
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        assertEquals("180006", admin.queryForObject("show server_version_num", String.class));
        schema = "task9_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + schema);
        source = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema, user, password);
        jdbc = new JdbcTemplate(source);
        Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
    }
    @AfterAll static void cleanup() { if (schema != null) admin.execute("drop schema " + schema + " cascade"); }
    @BeforeEach void fixture() {
        jdbc.update("delete from completed_messages");
        jdbc.update("update projection_clock set message_count=0,text_bytes=0 where singleton=true");
        tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        projection = new CompletedMessageProjection(jdbc);
        actor = UUID.randomUUID();
        var copy = new WorkspaceRepository(jdbc, tx).register(actor, "workspace", "Test", "/srv/" + actor);
        var sessions = new SessionRepository(jdbc, tx);
        var agent = sessions.registerAgent(actor, "codex-0.162.1");
        session = sessions.create(actor, agent.agentId(), copy.workspaceCopyId(), null).sessionId();
        ExecutionFixtures.publishReady(jdbc, actor, session);
        task = new CommandRepository(jdbc, tx).submit(actor, session, "projection-task", req("hello", List.of())).taskId();
        runtime = UUID.randomUUID();
    }
    static SubmitTaskRequest req(String text, List<UUID> ids) { return new SubmitTaskRequest(text, ids, ExecutionFixtures.ON_REQUEST); }
    StoredEvent event(long seq, String type, String messageId, String text, UUID runtimeId) {
        var payload = JSON.createObjectNode().put("messageId", messageId).put("stream", "stdout");
        if (text != null) payload.put("text", text);
        return new StoredEvent(seq, new EventDraft(UUID.randomUUID(), runtimeId, epoch, session, task, type, Instant.now(), 1, "adapter", payload));
    }
    StoredEvent event(long seq, String type, String messageId, String text) { return event(seq, type, messageId, text, runtime); }
    Map<String, Object> row(String messageId) {
        return jdbc.queryForMap("select status,text,text_bytes,first_seq,last_seq,completed_seq from completed_messages where message_id=?", messageId);
    }
    long clock(String field) { return ((Number) jdbc.queryForMap("select message_count,text_bytes from projection_clock where singleton=true").get(field)).longValue(); }

    @Test void unboundSessionDeltaRemainsDurableWithoutInventedProjectionIdentity() {
        var writer = new JdbcEventWriter(jdbc);
        long before = jdbc.queryForObject("select count(*) from events", Long.class);
        tx.execute(s -> writer.append(new EventDraft(UUID.randomUUID(), null, null, session, null,
            "output.delta", Instant.now(), 1, "adapter", JSON.createObjectNode().put("text", "valid session output"))));
        assertEquals(before + 1, jdbc.queryForObject("select count(*) from events", Long.class));
        assertEquals(0, clock("message_count"));
    }
    @Test void anonymousDeltaInvalidatesStartedMessageContinuity() {
        tx.executeWithoutResult(s -> {
            projection.lockCapacity();
            projection.accept(event(1,"output.message.started","m",null));
            projection.accept(event(2,"output.delta","m","A"));
            projection.accept(event(3,"output.delta",null,"B"));
            projection.accept(event(4,"output.message.completed","m",null));
            projection.finalizeTask(task,runtime,epoch,true,true);
        });
        assertEquals("GAP", row("m").get("status"));
        assertEquals(1, clock("message_count"), "Anonymous output cannot invent a message");
        assertTrue(jdbc.queryForObject("select search_gap from tasks where task_id=?",Boolean.class,task));
    }
    @Test void completeChineseMessageAcrossManyDeltasBecomesSearchableExactlyAsReceived() {
        String part = "中文消息片段";
        tx.executeWithoutResult(s -> {
            projection.lockCapacity();
            projection.accept(event(1, "output.message.started", "m-1", null));
            for (int i = 0; i < 120; i++) projection.accept(event(2 + i, "output.delta", "m-1", part));
            projection.accept(event(122, "output.message.completed", "m-1", null));
            projection.finalizeTask(task, runtime, epoch, true, true);
        });
        var row = row("m-1");
        String expected = part.repeat(120);
        assertEquals("COMPLETE", row.get("status"));
        assertEquals(expected, row.get("text"));
        assertEquals(expected.getBytes(StandardCharsets.UTF_8).length, ((Number) row.get("text_bytes")).longValue());
        assertEquals(1, clock("message_count"));
        assertEquals(expected.getBytes(StandardCharsets.UTF_8).length, clock("text_bytes"));
    }
    @Test void sameMessageIdAcrossRuntimesStaysTwoDistinctRows() {
        UUID otherRuntime = UUID.randomUUID();
        tx.executeWithoutResult(s -> {
            projection.lockCapacity();
            projection.accept(event(1, "output.message.started", "shared", null));
            projection.accept(event(2, "output.delta", "shared", "one body"));
            projection.accept(event(3, "output.message.completed", "shared", null));
            projection.accept(event(4, "output.message.started", "shared", null, otherRuntime));
            projection.accept(event(5, "output.delta", "shared", "two body", otherRuntime));
            projection.accept(event(6, "output.message.completed", "shared", null, otherRuntime));
            projection.finalizeTask(task, runtime, epoch, true, true);
            projection.finalizeTask(task, otherRuntime, epoch, true, true);
        });
        assertEquals(2, jdbc.queryForObject("select count(*) from completed_messages where message_id='shared'", Integer.class));
        assertEquals("one body", jdbc.queryForObject("select text from completed_messages where message_id=? and runtime_id=?", String.class, "shared", runtime));
        assertEquals("two body", jdbc.queryForObject("select text from completed_messages where message_id=? and runtime_id=?", String.class, "shared", otherRuntime));
        assertEquals(2, clock("message_count"));
    }
    @Test void missingStartedOrCompletedOrGapEvidenceNeverCompletes() {
        tx.executeWithoutResult(s -> {
            projection.lockCapacity();
            // Deltas without a started marker stay gap evidence.
            projection.accept(event(1, "output.delta", "no-start", "orphan"));
            projection.accept(event(2, "output.message.completed", "no-start", null));
            // A reported output gap breaks every unsettled message of the generation.
            projection.accept(event(3, "output.message.started", "gapped", "hello "));
            projection.accept(event(4, "output.delta", "gapped", "world"));
            projection.accept(event(5, "output.gap", "gapped", null));
            projection.accept(event(6, "output.message.completed", "gapped", null));
            // Started and deltas without a completion marker stay unfinished.
            projection.accept(event(7, "output.message.started", "unfinished", "partial"));
            projection.accept(event(8, "output.delta", "unfinished", " text"));
            projection.finalizeTask(task, runtime, epoch, true, true);
        });
        assertEquals("GAP", row("no-start").get("status"));
        assertEquals("GAP", row("gapped").get("status"));
        assertEquals("INCOMPLETE", row("unfinished").get("status"));
        assertTrue(jdbc.queryForObject("select count(*) from completed_messages where status='COMPLETE'", Integer.class) == 0);
    }
    @Test void lostOutputSettlementGapsAwaitingCandidates() {
        tx.executeWithoutResult(s -> {
            projection.lockCapacity();
            projection.accept(event(1, "output.message.started", "lost", "hello "));
            projection.accept(event(2, "output.delta", "lost", "world"));
            projection.accept(event(3, "output.message.completed", "lost", null));
            projection.finalizeTask(task, runtime, epoch, false, false);
        });
        assertEquals("GAP", row("lost").get("status"));
    }
    @Test void oversizeMessageStopsAccumulatingAndNeverCompletes() {
        String chunk = "x".repeat(100 * 1024);
        tx.executeWithoutResult(s -> {
            projection.lockCapacity();
            projection.accept(event(1, "output.message.started", "large", null));
            for (int i = 0; i < 11; i++) projection.accept(event(2 + i, "output.delta", "large", chunk));
            projection.accept(event(13, "output.message.completed", "large", null));
            projection.finalizeTask(task, runtime, epoch, true, true);
        });
        var row = row("large");
        assertEquals("TOO_LARGE", row.get("status"));
        assertTrue(((Number) row.get("text_bytes")).longValue() <= 1024 * 1024);
        assertTrue(jdbc.queryForObject("select count(*) from completed_messages where status='COMPLETE'", Integer.class) == 0);
    }
    @Test void exhaustedCapacityMarksTaskGapWithoutBlockingCoreEvents() {
        jdbc.update("update projection_clock set message_count=10000 where singleton=true");
        tx.executeWithoutResult(s -> {
            projection.lockCapacity();
            projection.accept(event(1, "output.message.started", "overflow", null));
            projection.accept(event(2, "output.delta", "overflow", "hidden"));
        });
        assertTrue(jdbc.queryForObject("select search_gap from tasks where task_id=?", Boolean.class, task));
        assertEquals(0, jdbc.queryForObject("select count(*) from completed_messages", Integer.class));
        var writer = new JdbcEventWriter(jdbc);
        long eventsBefore = jdbc.queryForObject("select count(*) from events where session_id=?", Long.class, session);
        tx.execute(s -> writer.append(new EventDraft(UUID.randomUUID(), null, null, session, null, "output.delta", Instant.now(), 1, "adapter", JSON.createObjectNode().put("text", "core event still durable"))));
        assertEquals(eventsBefore + 1, jdbc.queryForObject("select count(*) from events where session_id=?", Long.class, session));
    }
    @Test void retentionPrefixExpiresWholeMessagesAndReleasesCountedCapacity() {
        tx.executeWithoutResult(s -> {
            projection.lockCapacity();
            projection.accept(event(1, "output.message.started", "old", "first "));
            projection.accept(event(2, "output.delta", "old", "message"));
            projection.accept(event(3, "output.message.completed", "old", null));
            projection.accept(event(4, "output.message.started", "kept", "second "));
            projection.accept(event(5, "output.delta", "kept", "message"));
            projection.accept(event(6, "output.message.completed", "kept", null));
            projection.finalizeTask(task, runtime, epoch, true, true);
        });
        assertEquals(2, clock("message_count"));
        long beforeBytes = clock("text_bytes");
        tx.executeWithoutResult(s -> { projection.lockCapacity(); projection.expireThrough(3); });
        assertEquals(1, jdbc.queryForObject("select count(*) from completed_messages", Integer.class));
        assertEquals("kept", jdbc.queryForObject("select message_id from completed_messages", String.class));
        assertEquals(1, clock("message_count"));
        assertEquals(beforeBytes - "message".getBytes(StandardCharsets.UTF_8).length, clock("text_bytes"));
        assertTrue(jdbc.queryForObject("select count(*) from completed_messages where status='COMPLETE' and message_id='kept'", Integer.class) == 1);
    }
}
