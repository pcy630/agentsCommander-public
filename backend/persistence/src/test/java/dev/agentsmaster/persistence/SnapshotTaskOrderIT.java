package dev.agentsmaster.persistence;

import java.time.Instant;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The task list inside one snapshot is ordered by the moment the task was accepted, because the console
 * treats its last entry as "the task whose details are on screen". A UUID is a random identifier, so an
 * identifier-ordered list silently hands the workbench an older task once the identifier order and the
 * chronological order disagree. This IT pins the chronological order, the explicit tie-break for tasks
 * accepted in the same instant, and the per-actor/per-session isolation of the list.
 *
 * The identifiers below are deliberately chosen so that identifier order is the exact inverse of
 * chronological order: {@code OLDER} sorts last as a UUID while being the first task accepted.
 *
 * Requires a real PostgreSQL 18 server; missing configuration is a failure, never a skip.
 */
class SnapshotTaskOrderIT {
    /** Accepted one minute earlier, but its UUID sorts after every other identifier in this IT. */
    static final UUID OLDER = UUID.fromString("ffffffff-ffff-4fff-8fff-ffffffffffff");
    /** Accepted now, but its UUID sorts before every other identifier in this IT. */
    static final UUID NEWER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    /** A third task accepted in the very same instant as {@link #NEWER}. */
    static final UUID SAME_INSTANT = UUID.fromString("80000000-0000-4000-8000-000000000002");
    /** A task that belongs to a different actor entirely; it may never appear in an owned list. */
    static final UUID FOREIGN = UUID.fromString("40000000-0000-4000-8000-000000000003");

    static JdbcTemplate admin, jdbc;
    static String schema;
    static DriverManagerDataSource source;
    TransactionTemplate tx;
    UUID actor, session, copy, namespace, agent;

    @BeforeAll static void database() {
        String url = required("AGENTSMASTER_TEST_JDBC_URL");
        var plain = new DriverManagerDataSource(url, required("AGENTSMASTER_TEST_JDBC_USER"), required("AGENTSMASTER_TEST_JDBC_PASSWORD"));
        admin = new JdbcTemplate(plain);
        int version = Integer.parseInt(admin.queryForObject("show server_version_num", String.class));
        assertTrue(version >= 180000 && version < 190000, "Integration tests require PostgreSQL 18.x");
        schema = "snaporder_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + schema);
        String separator = url.contains("?") ? "&" : "?";
        source = new DriverManagerDataSource(url + separator + "currentSchema=" + schema,
                required("AGENTSMASTER_TEST_JDBC_USER"), required("AGENTSMASTER_TEST_JDBC_PASSWORD"));
        jdbc = new JdbcTemplate(source);
        Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
    }

    @AfterAll static void cleanOwnSchema() { if (schema != null) admin.execute("drop schema " + schema + " cascade"); }

    @BeforeEach void fixture() {
        // Every test starts from an empty task list: the identifiers below are fixed so that their order
        // is readable, which requires the previous test's rows to be gone, and it keeps the expected
        // lists exact instead of "all rows that happened to survive". Only this class's isolated schema
        // is touched, and truncating tasks cascades to the tables that reference a task.
        jdbc.execute("truncate tasks cascade");
        tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        actor = UUID.randomUUID();
        var workspace = new WorkspaceRepository(jdbc, tx).register(actor, "workspace", "Test", "/srv/" + actor);
        copy = workspace.workspaceCopyId();
        var sessions = new SessionRepository(jdbc, tx);
        var registered = sessions.registerAgent(actor, "test");
        agent = registered.agentId();
        namespace = registered.stateNamespaceId();
        session = sessions.create(actor, agent, copy, null).sessionId();
    }

    /** Inserts one already-terminal task with an explicit acceptance instant, bypassing the queue. */
    void accept(UUID actorId, UUID sessionId, UUID taskId, Instant acceptedAt, String text) {
        var owned = jdbc.queryForMap("select workspace_copy_id,state_namespace_id from sessions where session_id=? and actor_id=?", sessionId, actorId);
        jdbc.update("insert into tasks(task_id,actor_id,session_id,workspace_copy_id,state_namespace_id,text,state,created_at) values (?,?,?,?,?,?,'succeeded',?)",
                taskId, actorId, sessionId, owned.get("workspace_copy_id"), owned.get("state_namespace_id"), text, java.sql.Timestamp.from(acceptedAt));
    }

    List<UUID> listed(EventScope scope) {
        return new SnapshotRepository(jdbc, tx.getTransactionManager()).get(scope).tasks().stream().map(TaskRepository.Task::taskId).toList();
    }

    /**
     * The exact order the console depends on: the task accepted first is listed first, even though its
     * identifier sorts last. Ordering by the identifier alone returns the inverse list.
     */
    @Test void anOlderTaskWithTheHigherIdentifierIsListedFirst() {
        Instant now = Instant.now();
        accept(actor, session, OLDER, now.minusSeconds(60), "older prompt");
        accept(actor, session, NEWER, now, "newer prompt");

        assertEquals(List.of(OLDER, NEWER), listed(new EventScope(actor, session)),
                "a task accepted later must not be listed before a task accepted earlier");
    }

    /**
     * Tasks accepted in the same instant keep a deterministic order across repeated reads. The identifier
     * is only what makes the order stable; it says nothing about which of them really arrived first.
     */
    @Test void tasksAcceptedInTheSameInstantKeepAStableDeterministicOrder() {
        Instant now = Instant.now();
        // Inserted in a scrambled order so an accidental insertion-order dependency is visible.
        accept(actor, session, SAME_INSTANT, now, "same instant");
        accept(actor, session, OLDER, now, "same instant");
        accept(actor, session, NEWER, now, "same instant");

        var first = listed(new EventScope(actor, session));
        assertEquals(3, first.size(), "every task of the session must be listed");
        assertEquals(List.of(NEWER, SAME_INSTANT, OLDER), first,
                "tasks accepted in the same instant fall back to a deterministic identifier order");
        assertEquals(first, listed(new EventScope(actor, session)), "consecutive reads must agree");
    }

    /** Another session of the same actor and another actor's session never enter the ordered list. */
    @Test void anotherActorOrSessionNeverEntersTheOrderedList() {
        Instant now = Instant.now();
        accept(actor, session, OLDER, now.minusSeconds(60), "owned older");
        accept(actor, session, NEWER, now, "owned newer");
        UUID otherSession = new SessionRepository(jdbc, tx).create(actor, agent, copy, null).sessionId();
        accept(actor, otherSession, SAME_INSTANT, now.plusSeconds(60), "other session");

        UUID foreignActor = UUID.randomUUID();
        var foreignCopy = new WorkspaceRepository(jdbc, tx).register(foreignActor, "foreign", "Foreign", "/srv/" + foreignActor).workspaceCopyId();
        var foreign = new SessionRepository(jdbc, tx);
        var foreignAgent = foreign.registerAgent(foreignActor, "test");
        UUID foreignSession = foreign.create(foreignActor, foreignAgent.agentId(), foreignCopy, null).sessionId();
        accept(foreignActor, foreignSession, FOREIGN, now.plusSeconds(120), "foreign actor");

        assertEquals(List.of(OLDER, NEWER), listed(new EventScope(actor, session)),
                "only the tasks accepted in this session may be listed");
        assertEquals(List.of(OLDER, NEWER, SAME_INSTANT), listed(new EventScope(actor, null)),
                "an actor-wide read lists every owned session chronologically and never another actor's task");
    }

    static String required(String key) { return Objects.requireNonNull(System.getenv(key), key); }
}
