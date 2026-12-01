package dev.agentsmaster.persistence;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.adapter_api.SubmitTaskRequest;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

/** Real PostgreSQL reverse paging for GET /api/event-history: bounded candidates, exact wire budget,
 * prompts counted once per task, and a cursor that never manufactures a false end-of-history. */
class TranscriptPagingIT {
    static JdbcTemplate admin, jdbc;
    static String schema;
    static DriverManagerDataSource source;
    static final int BUDGET = 1_048_576;
    TransactionTemplate tx;
    TranscriptRepository transcripts;
    WorkspaceRepository workspaces;
    SessionRepository sessions;
    CommandRepository commands;
    UUID actor, session;
    @BeforeAll static void database() {
        String url = Objects.requireNonNull(System.getenv("AGENTSMASTER_TEST_JDBC_URL"));
        String user = Objects.requireNonNull(System.getenv("AGENTSMASTER_TEST_JDBC_USER")), password = Objects.requireNonNull(System.getenv("AGENTSMASTER_TEST_JDBC_PASSWORD"));
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        assertEquals("180006", admin.queryForObject("show server_version_num", String.class));
        schema = "transcript_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + schema);
        source = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema, user, password);
        jdbc = new JdbcTemplate(source);
        Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
    }
    @AfterAll static void cleanup() { if (schema != null) admin.execute("drop schema " + schema + " cascade"); }
    @BeforeEach void fixture() {
        jdbc.update("delete from event_receipts");
        jdbc.update("delete from events");
        jdbc.update("update event_clock set last_seq=0,retained_after=0,receipt_count=0 where singleton=true");
        tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        transcripts = new TranscriptRepository(jdbc, tx.getTransactionManager());
        workspaces = new WorkspaceRepository(jdbc, tx);
        sessions = new SessionRepository(jdbc, tx);
        commands = new CommandRepository(jdbc, tx);
        actor = UUID.randomUUID();
        var copy = workspaces.register(actor, "workspace", "Test", "/srv/" + actor);
        var agent = sessions.registerAgent(actor, "codex-0.162.1");
        session = sessions.create(actor, agent.agentId(), copy.workspaceCopyId(), null).sessionId();
        ExecutionFixtures.publishReady(jdbc, actor, session);
    }
    static SubmitTaskRequest req(String text, List<UUID> ids) { return new SubmitTaskRequest(text, ids, ExecutionFixtures.ON_REQUEST); }
    UUID submitTask(String text) {
        return commands.submit(actor, session, "key-" + UUID.randomUUID(), req(text, List.of())).taskId();
    }
    /** Drop the submit-side task.queued event so a fixture is exactly the delta rows it seeds. */
    void resetEventStream() {
        jdbc.update("delete from events");
        jdbc.update("delete from event_receipts");
        jdbc.update("update event_clock set last_seq=0,retained_after=0,receipt_count=0 where singleton=true");
    }
    void insertDelta(long seq, UUID task, String messageId, int part) {
        jdbc.update("""
            insert into events(seq,event_id,actor_id,session_id,task_id,type,occurred_at,schema_version,source_type,payload)
            values (?,?,?,?,?,'output.delta',now(),1,'runtime',cast(? as jsonb))
            """, seq, UUID.randomUUID(), actor, session, task,
            "{\"text\":\"part" + part + "\",\"messageId\":\"" + messageId + "\",\"stream\":\"stdout\"}");
    }
    UUID insertTaskRaw(String prompt) {
        UUID task = UUID.randomUUID();
        jdbc.update("""
            insert into tasks(task_id,actor_id,session_id,workspace_copy_id,state_namespace_id,text,may_write)
            select ?,?,?,s.workspace_copy_id,s.state_namespace_id,?,true from sessions s where s.session_id=? and s.actor_id=?
            """, task, actor, session, prompt, session, actor);
        return task;
    }
    record Walk(List<Long> seqs, List<UUID> taskIds, int pages) {}
    Walk walk(Long before, int limit) {
        var seqs = new ArrayList<Long>();
        var taskIds = new ArrayList<UUID>();
        int pages = 0;
        while (true) {
            var page = transcripts.page(new EventScope(actor, session), before, limit);
            pages++;
            for (var e : page.events()) seqs.add(Long.parseLong(e.path("seq").asString()));
            for (var t : page.tasks()) taskIds.add(t.taskId());
            if (page.nextBefore() == null) return new Walk(seqs, taskIds, pages);
            before = Long.parseLong(page.nextBefore());
            assertTrue(pages < 200, "reverse pagination must terminate");
        }
    }
    static void assertCoversAll(Long[] seqs, int expected) {
        assertEquals(expected, seqs.length, "every event must be returned");
        assertEquals(expected, new HashSet<>(List.of(seqs)).size(), "no duplicates");
        var ordered = Arrays.stream(seqs).mapToLong(Long::longValue).sorted().toArray();
        for (int i = 0; i < expected; i++) assertEquals(i + 1, ordered[i], "no gaps: seq " + (i + 1));
    }

    @Test void eightyFiveDeltasOfOneMessagePageAcrossThreePagesWithoutGapsOrDuplicates() {
        UUID task = submitTask("hello");
        resetEventStream();
        for (int i = 1; i <= 85; i++) insertDelta(i, task, "m1", i);
        jdbc.update("update event_clock set last_seq=85 where singleton=true");
        var walk = walk(null, 40);
        assertEquals(3, walk.pages(), "85 deltas at limit 40 must be exactly three pages");
        assertCoversAll(walk.seqs().toArray(new Long[0]), 85);
        assertEquals(1, new HashSet<>(walk.taskIds()).size(), "the single task prompt must be deduplicated");
        assertEquals(task, walk.taskIds().getFirst());
        var first = transcripts.page(new EventScope(actor, session), null, 40);
        assertEquals(1, first.tasks().size());
        assertEquals("hello", first.tasks().getFirst().text());
    }

    @Test void longChinesePromptIsCountedOncePerTaskSoEightyFiveDeltasStillPageInThreePages() {
        String prompt = "中".repeat(50000);
        UUID task = submitTask(prompt);
        resetEventStream();
        for (int i = 1; i <= 85; i++) insertDelta(i, task, "m1", i);
        jdbc.update("update event_clock set last_seq=85 where singleton=true");
        var walk = walk(null, 40);
        assertEquals(3, walk.pages(), "a prompt counted once must not collapse the page to a single event");
        assertCoversAll(walk.seqs().toArray(new Long[0]), 85);
        var first = transcripts.page(new EventScope(actor, session), null, 40);
        assertEquals(1, first.tasks().size());
        assertEquals(prompt, first.tasks().getFirst().text(), "full prompt must round-trip");
    }

    @Test void legalMaximumLengthChinesePromptDoesNotYieldAnEmptyPageAndStillReportsOlderHistory() {
        String prompt = "中".repeat(100000);
        UUID messageTask = insertTaskRaw(prompt);
        var older = new ArrayList<UUID>();
        for (int i = 0; i < 4; i++) older.add(insertTaskRaw(prompt));
        for (int i = 0; i < 4; i++) insertDelta(i + 1, older.get(i), "older-" + (i + 1), i + 1);
        // The newest event is the max-length-prompt task's single delta; older events share the same size.
        insertDelta(5, messageTask, "m1", 1);
        jdbc.update("update event_clock set last_seq=5 where singleton=true");
        var page = transcripts.page(new EventScope(actor, session), null, 100);
        assertFalse(page.events().isEmpty(), "a legal prompt must never produce an empty page");
        assertNotNull(page.nextBefore(), "older readable history must still be reachable");
        assertTrue(JsonMapper.builder().build().writeValueAsBytes(page).length <= BUDGET);
        assertEquals(messageTask, page.tasks().getFirst().taskId());
        assertEquals(prompt, page.tasks().getFirst().text(), "the maximum legal prompt must round-trip in full");
        var walk = walk(null, 100);
        assertCoversAll(walk.seqs().toArray(new Long[0]), 5);
    }

    @Test void oversizedRetainedRecordRaisesExplicitDiagnosticInsteadOfAnEmptyPageOrInfiniteRetry() {
        UUID task = insertTaskRaw("中".repeat(400000));
        insertDelta(1, task, "m1", 1);
        jdbc.update("update event_clock set last_seq=1 where singleton=true");
        var error = assertThrows(IllegalStateException.class,
            () -> transcripts.page(new EventScope(actor, session), null, 40));
        assertTrue(error.getMessage().contains("seq=1"), error.getMessage());
        assertTrue(error.getMessage().contains("promptChars=400000"), error.getMessage());
        assertTrue(error.getMessage().contains("budget=" + BUDGET), error.getMessage());
    }

    @Test void retentionFloorAdvancesCursorWithoutReportingReadableEventsAsEndOfHistory() {
        UUID task = submitTask("hello");
        resetEventStream();
        for (int i = 1; i <= 10; i++) insertDelta(i, task, "m1", i);
        jdbc.update("update event_clock set last_seq=10 where singleton=true");
        jdbc.update("delete from events where seq<=3");
        jdbc.update("update event_clock set retained_after=3 where singleton=true");
        var first = transcripts.page(new EventScope(actor, session), null, 5);
        assertEquals("3", first.retainedAfter());
        assertEquals("10", first.snapshotSeq());
        assertFalse(first.events().isEmpty());
        assertNotNull(first.nextBefore(), "an older readable event must not be reported as end of history");
        var second = transcripts.page(new EventScope(actor, session), Long.parseLong(first.nextBefore()), 5);
        assertEquals("3", second.retainedAfter());
        assertNull(second.nextBefore(), "no readable event remains below the retention floor");
        var seqs = new ArrayList<Long>();
        first.events().forEach(e -> seqs.add(Long.parseLong(e.path("seq").asString())));
        second.events().forEach(e -> seqs.add(Long.parseLong(e.path("seq").asString())));
        assertEquals(List.of(4L, 5L, 6L, 7L, 8L, 9L, 10L), seqs.stream().sorted().toList());
    }

    @Test void foreignActorOrUnknownSessionIsIndistinguishableNotFound() {
        submitTask("hello");
        var other = UUID.randomUUID();
        var copy = workspaces.register(other, "foreign", "F", "/srv/" + other);
        var agent = sessions.registerAgent(other, "codex-0.162.1");
        var foreign = sessions.create(other, agent.agentId(), copy.workspaceCopyId(), null).sessionId();
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(RepositoryException.class,
            () -> transcripts.page(new EventScope(other, session), null, 40)).code());
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(RepositoryException.class,
            () -> transcripts.page(new EventScope(actor, foreign), null, 40)).code());
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(RepositoryException.class,
            () -> transcripts.page(new EventScope(actor, UUID.randomUUID()), null, 40)).code());
    }
}
