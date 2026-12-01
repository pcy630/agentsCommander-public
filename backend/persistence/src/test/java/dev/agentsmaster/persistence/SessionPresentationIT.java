package dev.agentsmaster.persistence;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.adapter_api.ExecutionConfig;
import dev.agentsmaster.adapter_api.SubmitTaskRequest;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Session presentation is durable server state, not a rendering detail: the title comes from the first
 * accepted prompt, the last-use instant is written by the server when a session is opened or a prompt is
 * accepted, and the history is ordered by that instant. A random identifier is deliberately chosen here
 * so that identifier order is the exact inverse of usage order: an identifier sort would show the least
 * recently used session first.
 *
 * Requires a real PostgreSQL 18 server; missing configuration is a failure, never a skip.
 */
class SessionPresentationIT {
    /** Visited last, but its identifier sorts first. */
    static final UUID NEWEST = UUID.fromString("ffffffff-ffff-4fff-8fff-ffffffffffff");
    /** Visited first, but its identifier sorts last. */
    static final UUID OLDEST = UUID.fromString("00000000-0000-4000-8000-000000000001");
    static final UUID MIDDLE = UUID.fromString("80000000-0000-4000-8000-000000000002");
    static final String TEMPLATE = "codex-0.162.1";
    static final String MODELS = "[{\"id\":\"m1\",\"nativeModel\":\"gpt-5-codex\",\"name\":\"GPT-5 Codex\"}]";

    static JdbcTemplate admin, jdbc;
    static String schema, url, user, password;
    static DriverManagerDataSource source;
    TransactionTemplate tx;
    UUID actor, copy, namespace, agent;

    @BeforeAll static void database() {
        url = required("AGENTSMASTER_TEST_JDBC_URL");
        user = required("AGENTSMASTER_TEST_JDBC_USER");
        password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        int version = Integer.parseInt(admin.queryForObject("show server_version_num", String.class));
        assertTrue(version >= 180000 && version < 190000, "Integration tests require PostgreSQL 18.x");
        schema = "presentation_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + schema);
        source = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema, user, password);
        jdbc = new JdbcTemplate(source);
        Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
    }

    @AfterAll static void cleanOwnSchema() {
        if (schema != null) admin.execute("drop schema " + schema + " cascade");
    }

    @BeforeEach void fixture() {
        // The fixed identifiers below make the expected order readable, so every test starts from an
        // empty session table. Only this class's isolated schema is touched.
        jdbc.execute("truncate sessions cascade");
        actor = UUID.randomUUID();
        tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        var workspace = new WorkspaceRepository(jdbc, tx).register(actor, "presentation", "Test", "/srv/" + actor);
        copy = workspace.workspaceCopyId();
        var registered = new SessionRepository(jdbc, tx).registerAgent(actor, TEMPLATE);
        agent = registered.agentId();
        namespace = registered.stateNamespaceId();
    }

    SessionRepository sessions() { return new SessionRepository(jdbc, tx); }

    /** A READY snapshot for the exact tuple, with a fresh per-model proof, so submit can freeze a model. */
    void publishReady() {
        jdbc.update("""
            insert into agent_capabilities(actor_id,agent_id,workspace_copy_id,state_namespace_id,template_id,revision,status,observed_at,
                installation_status,authentication_status,adapter_status,models,default_model_id,approval_modes,supports_tools,supports_attachments,supports_resume,updated_at,
                catalog_status,default_resolution,connection_status,reason_code,verified_models)
            values (?,?,?,?,?,1,'READY',now(),'READY','READY','READY',cast(? as jsonb),'m1',
                '["on-request","read-only","full-access"]'::jsonb,true,true,true,now(),
                'READY','RESOLVED','VERIFIED',null,
                jsonb_build_array(jsonb_build_object('modelId','m1',
                    'observedAt',to_char(now() at time zone 'utc','YYYY-MM-DD"T"HH24:MI:SS.MS"Z"'))) )
            on conflict (actor_id,agent_id,workspace_copy_id,state_namespace_id,template_id) do nothing""",
            actor, agent, copy, namespace, TEMPLATE, MODELS);
    }

    SubmitTaskRequest prompt(String text) {
        return new SubmitTaskRequest(text, List.of(), new ExecutionConfig("m1", "on-request"));
    }

    /** Creates one session with an explicit creation instant, so usage order can be read deterministically. */
    UUID session(UUID id, Instant createdAt) {
        jdbc.update("insert into sessions(session_id,actor_id,agent_id,workspace_copy_id,state_namespace_id,created_at) values (?,?,?,?,?,?)",
            id, actor, agent, copy, namespace, java.sql.Timestamp.from(createdAt));
        return id;
    }

    void used(UUID sessionId, Instant at) {
        jdbc.update("update sessions set last_used_at=? where session_id=?", java.sql.Timestamp.from(at), sessionId);
    }

    @Test void aNewSessionHasNoTitleYetButAlwaysHasRealTimestamps() {
        var created = sessions().create(actor, agent, copy, null);
        var stored = sessions().get(actor, created.sessionId());
        assertNull(stored.title(), "an unasked session must not be given a fabricated title");
        assertNotNull(stored.createdAt(), "creation time is server authority, never an empty string");
        assertNotNull(stored.lastUsedAt(), "a new session has a real last-use instant");
        assertFalse(stored.lastUsedAt().isBefore(stored.createdAt()));
    }

    @Test void historyIsOrderedByRecentUseEvenWhenTheIdentifiersSayOtherwise() {
        Instant now = Instant.now();
        session(OLDEST, now.minusSeconds(3600));
        session(MIDDLE, now.minusSeconds(3600));
        session(NEWEST, now.minusSeconds(3600));
        used(OLDEST, now.minusSeconds(300));
        used(MIDDLE, now.minusSeconds(200));
        used(NEWEST, now.minusSeconds(100));

        assertEquals(List.of(NEWEST, MIDDLE, OLDEST), sessions().list(actor, 10).stream().map(SessionRepository.Session::sessionId).toList(),
            "the most recently used session is listed first, regardless of identifier order");
        assertEquals(List.of(NEWEST, MIDDLE, OLDEST),
            new SnapshotRepository(jdbc, tx.getTransactionManager()).get(new EventScope(actor, null)).sessions()
                .stream().map(SessionRepository.Session::sessionId).toList(),
            "the snapshot the console boots from uses the same order");
    }

    @Test void aSharedInstantFallsBackToCreationAndTheIdentifierOnlyLast() {
        Instant now = Instant.now();
        session(OLDEST, now.minusSeconds(60));
        session(MIDDLE, now.minusSeconds(120));
        session(NEWEST, now.minusSeconds(30));
        used(OLDEST, now);
        used(MIDDLE, now);
        used(NEWEST, now);

        assertEquals(List.of(NEWEST, OLDEST, MIDDLE), sessions().list(actor, 10).stream().map(SessionRepository.Session::sessionId).toList(),
            "equal usage falls back to the newer creation, then to a stable identifier tie-break");
    }

    @Test void touchMovesOnlyTheOwnedSessionForward() {
        Instant before = Instant.parse("2026-10-01T00:00:00Z");
        UUID owned = session(OLDEST, before);
        UUID foreignActor = UUID.randomUUID();
        var foreignCopy = new WorkspaceRepository(jdbc, tx).register(foreignActor, "foreign", "Foreign", "/srv/" + foreignActor).workspaceCopyId();
        var foreignSessions = new SessionRepository(jdbc, tx);
        var foreignAgent = foreignSessions.registerAgent(foreignActor, TEMPLATE);
        UUID foreign = foreignSessions.create(foreignActor, foreignAgent.agentId(), foreignCopy, null).sessionId();

        var touched = sessions().touch(actor, owned);
        assertTrue(touched.lastUsedAt().isAfter(before), "opening a session advances its last use");
        assertEquals(before, touched.createdAt(), "touch never rewrites creation time");
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(RepositoryException.class, () -> sessions().touch(actor, foreign)).code(),
            "another actor's session is not touchable");
    }

    @Test void theFirstAcceptedPromptTitlesTheSessionOnce() {
        publishReady();
        UUID id = sessions().create(actor, agent, copy, null).sessionId();
        var commands = new CommandRepository(jdbc, tx);
        commands.submit(actor, id, "first", prompt("  redesign\n the   sidebar   "));
        assertEquals("redesign the sidebar", sessions().get(actor, id).title());
        assertEquals("AUTO", jdbc.queryForObject("select title_source from sessions where session_id=?", String.class, id));
        commands.submit(actor, id, "second", prompt("a later prompt must not rename the session"));
        assertEquals("redesign the sidebar", sessions().get(actor, id).title(), "a later prompt never overwrites the first title");
    }

    @Test void theTitleIsTwentyTwoCharactersAndCountsEmojiAsOneCharacter() {
        publishReady();
        var commands = new CommandRepository(jdbc, tx);
        UUID long1 = sessions().create(actor, agent, copy, null).sessionId();
        commands.submit(actor, long1, "long", prompt("012345678901234567890123456789"));
        assertEquals("0123456789012345678901…", sessions().get(actor, long1).title(), "22 characters plus an ellipsis");

        UUID exact = sessions().create(actor, agent, copy, null).sessionId();
        commands.submit(actor, exact, "exact", prompt("0123456789012345678901"));
        assertEquals("0123456789012345678901", sessions().get(actor, exact).title(), "an exact-length title gets no ellipsis");

        UUID emoji = sessions().create(actor, agent, copy, null).sessionId();
        commands.submit(actor, emoji, "emoji", prompt("😀".repeat(23)));
        assertEquals("😀".repeat(22) + "…", sessions().get(actor, emoji).title(), "a surrogate pair is never split");
    }

    @Test void concurrentFirstPromptsStillProduceExactlyOneTitle() throws Exception {
        publishReady();
        UUID id = sessions().create(actor, agent, copy, null).sessionId();
        var start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> a = pool.submit(() -> { start.await(); new CommandRepository(jdbc, tx).submit(actor, id, "concurrent-a", prompt("alpha prompt")); return null; });
            Future<?> b = pool.submit(() -> { start.await(); new CommandRepository(jdbc, tx).submit(actor, id, "concurrent-b", prompt("beta prompt")); return null; });
            start.countDown();
            a.get();
            b.get();
        } finally {
            pool.shutdownNow();
        }
        String title = sessions().get(actor, id).title();
        assertTrue(List.of("alpha prompt", "beta prompt").contains(title),
            "exactly one accepted prompt titles the session, never a blend or an empty value");
        new CommandRepository(jdbc, tx).submit(actor, id, "concurrent-c", prompt("gamma prompt"));
        assertEquals(title, sessions().get(actor, id).title(),
            "a prompt accepted after the race never renames the session it lost");
        assertEquals(3, jdbc.queryForObject("select count(*) from tasks where session_id=?", Integer.class, id),
            "both concurrent prompts and the later one were accepted exactly once each");
    }

    @Test void legacySessionsAreBackfilledFromTheirEarliestAcceptedPrompt() {
        // A schema migrated only through V15 is exactly what production carries today: no presentation
        // columns, real sessions and real prompts. The upgrade must derive the title and the last use from
        // what was actually recorded, never invent an "opened" time.
        String legacy = "presentation_legacy_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + legacy);
        try {
            var legacySource = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + legacy, user, password);
            Flyway.configure().dataSource(legacySource).schemas(legacy).defaultSchema(legacy).target("15").load().migrate();
            var old = new JdbcTemplate(legacySource);
            UUID legacyActor = UUID.randomUUID(), legacySession = UUID.randomUUID(), chatty = UUID.randomUUID();
            UUID workspace = UUID.randomUUID(), legacyCopy = UUID.randomUUID(), legacyNamespace = UUID.randomUUID(), legacyAgent = UUID.randomUUID();
            old.update("insert into workspaces(workspace_id,actor_id,name) values (?,?,?)", workspace, legacyActor, "Legacy");
            old.update("insert into workspace_copies(workspace_copy_id,workspace_id,actor_id,registered_path) values (?,?,?,?)", legacyCopy, workspace, legacyActor, "/legacy");
            old.update("insert into state_namespaces(state_namespace_id,actor_id) values (?,?)", legacyNamespace, legacyActor);
            old.update("insert into agents(agent_id,actor_id,state_namespace_id,template_id) values (?,?,?,?)", legacyAgent, legacyActor, legacyNamespace, TEMPLATE);
            old.update("insert into sessions(session_id,actor_id,agent_id,workspace_copy_id,state_namespace_id,created_at) values (?,?,?,?,?,?)",
                legacySession, legacyActor, legacyAgent, legacyCopy, legacyNamespace, java.sql.Timestamp.from(Instant.parse("2026-01-01T00:00:00Z")));
            old.update("insert into sessions(session_id,actor_id,agent_id,workspace_copy_id,state_namespace_id,created_at) values (?,?,?,?,?,?)",
                chatty, legacyActor, legacyAgent, legacyCopy, legacyNamespace, java.sql.Timestamp.from(Instant.parse("2026-01-05T00:00:00Z")));
            String first = "  plan  the\nmigration   carefully with the whole team  ";
            old.update("insert into tasks(task_id,actor_id,session_id,workspace_copy_id,state_namespace_id,text,state,created_at) values (?,?,?,?,?,?,'succeeded',?)",
                UUID.randomUUID(), legacyActor, legacySession, legacyCopy, legacyNamespace, first, java.sql.Timestamp.from(Instant.parse("2026-01-02T00:00:00Z")));
            old.update("insert into tasks(task_id,actor_id,session_id,workspace_copy_id,state_namespace_id,text,state,created_at) values (?,?,?,?,?,?,'succeeded',?)",
                UUID.randomUUID(), legacyActor, legacySession, legacyCopy, legacyNamespace, "a later question", java.sql.Timestamp.from(Instant.parse("2026-01-04T00:00:00Z")));

            Flyway.configure().dataSource(legacySource).schemas(legacy).defaultSchema(legacy).load().migrate();

            assertEquals("plan the migration car…", old.queryForObject("select title from sessions where session_id=?", String.class, legacySession),
                "the earliest accepted prompt decides the title, with whitespace collapsed and 22 characters kept");
            assertEquals(Instant.parse("2026-01-04T00:00:00Z"),
                old.queryForObject("select last_used_at from sessions where session_id=?", java.sql.Timestamp.class, legacySession).toInstant(),
                "the newest accepted prompt is the recorded last use");
            assertNull(old.queryForObject("select title from sessions where session_id=?", String.class, chatty));
            assertEquals(Instant.parse("2026-01-05T00:00:00Z"),
                old.queryForObject("select last_used_at from sessions where session_id=?", java.sql.Timestamp.class, chatty).toInstant(),
                "a session with no prompt keeps its creation time and gets no fabricated title");
        } finally {
            admin.execute("drop schema " + legacy + " cascade");
        }
    }

    static String required(String key) { return java.util.Objects.requireNonNull(System.getenv(key), key); }
}
