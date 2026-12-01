package dev.agentsmaster.persistence;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import javax.sql.DataSource;
import java.util.UUID;
import java.util.List;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.concurrent.*;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import dev.agentsmaster.adapter_api.SubmitTaskRequest;
import dev.agentsmaster.adapter_api.SubmitReceipt;
import dev.agentsmaster.adapter_api.ErrorCode;
import org.springframework.dao.DataIntegrityViolationException;
import static org.junit.jupiter.api.Assertions.*;

/** Requires a real PostgreSQL 18 server; missing configuration is a failure, never a skip. */
class IdempotentSubmitIT {
    static JdbcTemplate jdbc;
    static JdbcTemplate admin;
    static DataSource dataSource;
    static String schema;
    CommandRepository commands;
    ArtifactRepository artifacts;
    UUID actor;
    UUID session;
    UUID copy;

    @BeforeEach void fixture() {
        actor = UUID.randomUUID();
        session = UUID.randomUUID();
        UUID workspace = UUID.randomUUID(), namespace = UUID.randomUUID(), agent = UUID.randomUUID();
        copy = UUID.randomUUID();
        jdbc.update("insert into workspaces(workspace_id,actor_id,name) values (?,?,?)", workspace, actor, "Test");
        jdbc.update("insert into workspace_copies(workspace_copy_id,workspace_id,actor_id,registered_path) values (?,?,?,?)", copy, workspace, actor, "/test/" + copy);
        jdbc.update("insert into state_namespaces(state_namespace_id,actor_id) values (?,?)", namespace, actor);
        jdbc.update("insert into agents(agent_id,actor_id,state_namespace_id,template_id) values (?,?,?,?)", agent, actor, namespace, "codex-0.162.1");
        jdbc.update("insert into sessions(session_id,actor_id,agent_id,workspace_copy_id,state_namespace_id) values (?,?,?,?,?)", session, actor, agent, copy, namespace);
        commands = new CommandRepository(jdbc, new TransactionTemplate(new DataSourceTransactionManager(dataSource)));
        artifacts = new ArtifactRepository(jdbc, new TransactionTemplate(new DataSourceTransactionManager(dataSource)));
        // A frozen execution choice is mandatory for a new request; publish the matching snapshot.
        ExecutionFixtures.publishReady(jdbc, actor, session);
    }

    /** New-style submission: carries the required execution choice; behaviour asserted by each test. */
    static SubmitTaskRequest req(String text, List<UUID> ids) { return new SubmitTaskRequest(text, ids, ExecutionFixtures.ON_REQUEST); }

    /** A real READY artifact with actual chunk bytes and hash, owned by the fixture session. */
    UUID readyAttachment(String name, String content) {
        return readyAttachment(session, name, content);
    }
    UUID readyAttachment(UUID ownerSession, String name, String content) {
        byte[] bytes = content.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var view = artifacts.upload(new ArtifactRepository.ArtifactOwner(actor, ownerSession, copy), name, name,
            "text/plain; charset=utf-8", bytes, hex(bytes));
        return view.artifactId();
    }
    static String hex(byte[] bytes) {
        try { return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    UUID newSession() {
        UUID other = UUID.randomUUID();
        jdbc.update("insert into sessions(session_id,actor_id,agent_id,workspace_copy_id,state_namespace_id) select ?,actor_id,agent_id,workspace_copy_id,state_namespace_id from sessions where session_id=?", other, session);
        return other;
    }

    @BeforeAll static void database() {
        String url = required("AGENTSMASTER_TEST_JDBC_URL");
        var source = new DriverManagerDataSource(url, required("AGENTSMASTER_TEST_JDBC_USER"), required("AGENTSMASTER_TEST_JDBC_PASSWORD"));
        admin = new JdbcTemplate(source);
        int version = Integer.parseInt(admin.queryForObject("show server_version_num", String.class));
        assertTrue(version >= 180000 && version < 190000, "Integration tests require PostgreSQL 18.x");
        schema = "task3_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + schema);
        String separator = url.contains("?") ? "&" : "?";
        dataSource = new DriverManagerDataSource(url + separator + "currentSchema=" + schema,
                required("AGENTSMASTER_TEST_JDBC_USER"), required("AGENTSMASTER_TEST_JDBC_PASSWORD"));
        jdbc = new JdbcTemplate(dataSource);
        Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema).load().migrate();
    }

    @AfterAll static void cleanOwnSchema() {
        if (schema != null) admin.execute("drop schema " + schema + " cascade");
    }

    @Test void migrationCreatesDurableCommandAndTaskStore() {
        assertEquals("commands", jdbc.queryForObject("select to_regclass('commands')::text", String.class));
        assertEquals("tasks", jdbc.queryForObject("select to_regclass('tasks')::text", String.class));
    }

    @Test void commandEventsAreAtomicAndReplayDoesNotDuplicate() {
        var request = req("never put prompt in events", List.of());
        var receipt = commands.submit(actor, session, "event-submit", request);
        assertEquals(receipt, commands.submit(actor, session, "event-submit", request));
        assertEquals(1, count("events"));
        assertEquals("task.queued", jdbc.queryForObject("select type from events where actor_id=?", String.class, actor));
        var cancel = commands.cancel(actor, receipt.taskId(), "event-cancel");
        assertEquals(cancel, commands.cancel(actor, receipt.taskId(), "event-cancel"));
        assertEquals(2, count("events"));
        assertEquals("queued", jdbc.queryForObject("select state from tasks where task_id=?", String.class, receipt.taskId()));
        assertFalse(jdbc.queryForObject("select string_agg(payload::text, '') from events where actor_id=?", String.class, actor).contains(request.text()));
    }

    @Test void eventInsertionFailureRollsBackTaskAndCommand() {
        jdbc.execute("create function reject_task4_event() returns trigger language plpgsql as $$ begin raise exception 'forced event failure'; end $$");
        jdbc.execute("create trigger reject_task4_event before insert on events for each row execute function reject_task4_event()");
        try {
            assertThrows(org.springframework.dao.DataAccessException.class, () -> commands.submit(actor, session, "event-rollback", req("rollback", List.of())));
            assertEquals(0, count("tasks"));
            assertEquals(0, count("commands"));
            assertEquals(0, count("event_receipts"));
        } finally {
            jdbc.execute("drop trigger reject_task4_event on events");
            jdbc.execute("drop function reject_task4_event()");
        }
    }

    @Test void twentyConcurrentSameKeysCreateOneTaskAndCommand() throws Exception {
        try (var executor = Executors.newFixedThreadPool(20)) {
            var ready = new CountDownLatch(20);
            var start = new CountDownLatch(1);
            var futures = new ArrayList<Future<SubmitReceipt>>();
            for (int i = 0; i < 20; i++) futures.add(executor.submit(() -> {
                ready.countDown();
                assertTrue(start.await(30, TimeUnit.SECONDS));
                return commands.submit(actor, session, "same-key", req("Write file", List.of()));
            }));
            assertTrue(ready.await(30, TimeUnit.SECONDS));
            start.countDown();
            var receipts = new HashSet<SubmitReceipt>();
            for (var future : futures) receipts.add(assertDoesNotThrow(() -> future.get(60, TimeUnit.SECONDS)));
            assertEquals(1, receipts.size());
            assertEquals(1, count("tasks"));
            assertEquals(1, count("commands"));
            assertEquals(Boolean.TRUE, jdbc.queryForObject("select may_write from tasks where actor_id=?", Boolean.class, actor));
            // A new repository after the transaction replays the durable receipt.
            var reopened = new CommandRepository(jdbc, new TransactionTemplate(new DataSourceTransactionManager(dataSource)));
            assertEquals(receipts.iterator().next(), reopened.submit(actor, session, "same-key", req("Write file", List.of())));
        }
    }

    @Test void sameKeyDifferentBodyAndDifferentSessionConflict() {
        commands.submit(actor, session, "conflict", req("one", List.of()));
        RuntimeException body = assertThrows(RuntimeException.class, () -> commands.submit(actor, session, "conflict", req("two", List.of())));
        assertEquals("IDEMPOTENCY_CONFLICT", body.getMessage());
        UUID otherSession = UUID.randomUUID();
        jdbc.update("insert into sessions(session_id,actor_id,agent_id,workspace_copy_id,state_namespace_id) select ?,actor_id,agent_id,workspace_copy_id,state_namespace_id from sessions where session_id=?", otherSession, session);
        RuntimeException other = assertThrows(RuntimeException.class, () -> commands.submit(actor, otherSession, "conflict", req("one", List.of())));
        assertEquals("IDEMPOTENCY_CONFLICT", other.getMessage());
        assertEquals(1, count("tasks"));
        assertEquals(1, count("commands"));
    }

    @Test void commandInsertionFailureRollsBackTaskManifestPinAndCommand() {
        jdbc.execute("create function reject_task3_command() returns trigger language plpgsql as $$ begin if NEW.idempotency_key = 'force-rollback' then raise exception 'forced command insertion failure'; end if; return NEW; end $$");
        jdbc.execute("create trigger reject_task3_command before insert on commands for each row execute function reject_task3_command()");
        try {
            // A real READY artifact with chunk bytes and hash, so the failure happens at command insert
            // rather than being rejected earlier by attachment validation.
            UUID artifact = readyAttachment("rollback.txt", "rollback body");
            assertThrows(org.springframework.dao.DataAccessException.class, () -> commands.submit(actor, session, "force-rollback", req("rollback", List.of(artifact))));
            assertEquals(0, count("tasks"));
            assertEquals(0, count("commands"));
            assertEquals(0, count("task_attachments"));
            // The unsubmitted artifact stays READY and unpinned; nothing durable was pinned to a missing task.
            assertEquals("READY", jdbc.queryForObject("select status from artifacts where artifact_id=?", String.class, artifact));
            assertEquals(0, jdbc.queryForObject("select count(*) from tasks where actor_id=? and attachment_manifest <> '[]'::jsonb", Integer.class, actor));
        } finally {
            jdbc.execute("drop trigger reject_task3_command on commands");
            jdbc.execute("drop function reject_task3_command()");
        }
    }

    @Test void submissionAtomicallyPinsExactContent() {
        UUID second = readyAttachment("b.md", "second body");
        UUID first = readyAttachment("a.txt", "first body");
        var receipt = commands.submit(actor, session, "pin-exact", req("attach", List.of(second, first)));
        var manifest = jdbc.queryForObject("select attachment_manifest::text from tasks where task_id=?", String.class, receipt.taskId());
        var parsed = tools.jackson.databind.json.JsonMapper.builder().build().readTree(manifest);
        assertEquals(2, parsed.size());
        // Manifest preserves the client's original order, not the UUID lock order.
        assertEquals(second.toString(), parsed.get(0).path("artifactId").asString());
        assertEquals(first.toString(), parsed.get(1).path("artifactId").asString());
        assertEquals("b.md", parsed.get(0).path("displayName").asString());
        assertEquals("second body".getBytes(java.nio.charset.StandardCharsets.UTF_8).length, parsed.get(0).path("sizeBytes").asLong());
        assertEquals(hex("second body".getBytes(java.nio.charset.StandardCharsets.UTF_8)), parsed.get(0).path("sha256").asString());
        assertEquals("text/plain; charset=utf-8", parsed.get(0).path("mime").asString());
        // Content pins carry the same order as ordinals 0..n-1.
        assertEquals(second, jdbc.queryForObject("select artifact_id from task_attachments where task_id=? and ordinal=0", UUID.class, receipt.taskId()));
        assertEquals(first, jdbc.queryForObject("select artifact_id from task_attachments where task_id=? and ordinal=1", UUID.class, receipt.taskId()));
        assertEquals(2, jdbc.queryForObject("select count(*) from task_attachments where task_id=?", Integer.class, receipt.taskId()));
    }

    @Test void acceptedReplaySurvivesTtlExpiryAndCapacityChanges() {
        UUID artifact = readyAttachment("expiring.txt", "expiring body");
        var request = req("keep", List.of(artifact));
        var receipt = commands.submit(actor, session, "ttl-replay", request);
        // Simulate 24h TTL expiry, janitor reclaim and unrelated runtime mutations.
        jdbc.update("update artifacts set expires_at=now()-interval '1 hour' where artifact_id=?", artifact);
        jdbc.update("update tasks set state='running',version=1,runtime_epoch=7 where task_id=?", receipt.taskId());
        jdbc.update("update commands set status='completed' where command_id=?", receipt.commandId());
        assertEquals(receipt, commands.submit(actor, session, "ttl-replay", request));
        // The pin survives the TTL change: replay never re-validates the mutable artifact.
        assertEquals(1, jdbc.queryForObject("select count(*) from task_attachments where task_id=?", Integer.class, receipt.taskId()));
        assertEquals(1, count("tasks"));
        assertEquals(1, count("commands"));
    }

    @Test void tooManyAttachmentsAreRejectedWithoutRows() {
        var ids = new ArrayList<UUID>();
        for (int i = 0; i < 5; i++) ids.add(readyAttachment("file" + i + ".txt", "body " + i));
        assertEquals(ErrorCode.INVALID_REQUEST, assertThrows(RepositoryException.class, () -> commands.submit(actor, session, "five", req("too many", ids))).code());
        assertEquals(0, count("tasks"));
        assertEquals(0, count("commands"));
        assertEquals(0, count("task_attachments"));
    }

    @Test void foreignActorAndSessionAttachmentsAreRejectedWithoutRows() {
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(RepositoryException.class, () -> commands.submit(UUID.randomUUID(), session, "foreign", req("secret", List.of()))).code());
        UUID unknownAttachment = UUID.randomUUID();
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(RepositoryException.class, () -> commands.submit(actor, session, "attachment", req("secret", List.of(unknownAttachment)))).code());
        // A real READY artifact owned by the same actor but a different session is not this session's content.
        UUID otherSession = newSession();
        UUID foreign = readyAttachment(otherSession, "other.txt", "other body");
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(RepositoryException.class, () -> commands.submit(actor, session, "attachment", req("secret", List.of(foreign)))).code());
        assertEquals(0, count("tasks"));
        assertEquals(0, count("commands"));
    }

    @Test void cancellationIsDurableIdempotentAndActorScoped() {
        var task = commands.submit(actor, session, "submit", req("one", List.of()));
        var receipt = commands.cancel(actor, task.taskId(), "cancel");
        assertEquals(receipt, commands.cancel(actor, task.taskId(), "cancel"));
        assertEquals("queued", receipt.status());
        assertEquals(2, count("commands"));
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(RepositoryException.class, () -> commands.cancel(UUID.randomUUID(), task.taskId(), "cancel")).code());
    }

    @Test void workspaceRegistrationIsDurableNormalizedAndIdempotent() {
        var tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        var workspaces = new WorkspaceRepository(jdbc, tx);
        var copy = assertDoesNotThrow(() -> workspaces.register(actor, "register", "My repo", "/srv/repos/./example/../project"));
        assertEquals(copy, new WorkspaceRepository(jdbc, tx).register(actor, "register", "My repo", "/srv/repos/project"));
        assertEquals("/srv/repos/project", jdbc.queryForObject("select registered_path from workspace_copies where workspace_copy_id=?", String.class, copy.workspaceCopyId()));
        assertEquals(ErrorCode.IDEMPOTENCY_CONFLICT, assertThrows(RepositoryException.class, () -> workspaces.register(actor, "register", "Other", "/srv/repos/project")).code());
        assertEquals(ErrorCode.INVALID_REQUEST, assertThrows(RepositoryException.class, () -> workspaces.register(actor, "relative", "Other", "../repos")).code());
        assertEquals(ErrorCode.INVALID_REQUEST, assertThrows(RepositoryException.class, () -> workspaces.register(actor, "nul", "Other", "/repos\0x")).code());
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(RepositoryException.class, () -> workspaces.get(UUID.randomUUID(), copy.workspaceCopyId())).code());
        assertEquals(1, count("commands"));
    }

    @Test void sessionHelpersKeepActorResourcesAndNamespaceDistinct() {
        var tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        var workspaces = new WorkspaceRepository(jdbc, tx);
        var sessions = new SessionRepository(jdbc, tx);
        var copy = workspaces.register(actor, "workspace", "Repo", "/srv/" + actor);
        var agent = sessions.registerAgent(actor, "codex-0.162.1");
        var created = sessions.create(actor, agent.agentId(), copy.workspaceCopyId(), null);
        assertNotEquals(agent.agentId(), agent.stateNamespaceId());
        assertNotEquals(copy.workspaceCopyId(), agent.stateNamespaceId());
        assertEquals(created, sessions.get(actor, created.sessionId()));
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(RepositoryException.class, () -> sessions.create(UUID.randomUUID(), agent.agentId(), copy.workspaceCopyId(), null)).code());
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(RepositoryException.class, () -> sessions.get(UUID.randomUUID(), created.sessionId())).code());
        // The second agent/copy tuple needs its own capability snapshot for submit-time resolution.
        ExecutionFixtures.publishReady(jdbc, actor, created.sessionId());
        assertNotNull(commands.submit(actor, created.sessionId(), "new-session", req("run", List.of())).taskId());
    }

    @Test void keysetPaginationIsBoundedActorScopedAndHasNoDuplicates() {
        var tasks = new TaskRepository(jdbc);
        var ids = new HashSet<UUID>();
        for (int i=0; i<5; i++) ids.add(commands.submit(actor, session, "page-"+i, req("task-"+i, List.of())).taskId());
        String cursor = null;
        var seen = new HashSet<UUID>();
        do {
            var page = tasks.list(actor, session, cursor, 2);
            assertTrue(page.items().size() <= 2);
            for (var task : page.items()) assertTrue(seen.add(task.taskId()), "Duplicate task across pages");
            cursor = page.nextCursor();
        } while (cursor != null);
        assertEquals(ids, seen);
        String next = tasks.list(actor, session, null, 2).nextCursor();
        UUID otherSession = UUID.randomUUID();
        jdbc.update("insert into sessions(session_id,actor_id,agent_id,workspace_copy_id,state_namespace_id) select ?,actor_id,agent_id,workspace_copy_id,state_namespace_id from sessions where session_id=?", otherSession, session);
        assertEquals(ErrorCode.INVALID_REQUEST, assertThrows(RepositoryException.class, () -> tasks.list(actor, otherSession, next, 2)).code());
        assertEquals(ErrorCode.INVALID_REQUEST, assertThrows(RepositoryException.class, () -> tasks.list(actor, session, "bad cursor", 2)).code());
        assertEquals(ErrorCode.INVALID_REQUEST, assertThrows(RepositoryException.class, () -> tasks.list(actor, session, null, 101)).code());
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(RepositoryException.class, () -> tasks.get(UUID.randomUUID(), ids.iterator().next())).code());
    }

    @Test void uniqueConstraintRejectsDuplicateActorOperationKeysDirectly() {
        var task = commands.submit(actor, session, "constraint", req("unique", List.of()));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update("insert into commands(command_id,actor_id,operation,idempotency_key,payload_hash,payload,task_id) select ?,actor_id,operation,idempotency_key,payload_hash,payload,task_id from commands where command_id=?", UUID.randomUUID(), task.commandId()));
        assertEquals(1, count("commands"));
    }

    @Test void databaseRejectsTaskResourceDifferentFromBoundSession() {
        var tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        var extra = new WorkspaceRepository(jdbc, tx).register(actor, "extra-copy", "Extra", "/srv/extra/" + actor);
        UUID namespace = jdbc.queryForObject("select state_namespace_id from sessions where session_id=?", UUID.class, session);
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update("insert into tasks(task_id,actor_id,session_id,workspace_copy_id,state_namespace_id,text) values (?,?,?,?,?,?)", UUID.randomUUID(), actor, session, extra.workspaceCopyId(), namespace, "mismatch"));
        assertEquals(0, count("tasks"));
    }

    @Test void replayKeepsAcceptedReceiptAfterRuntimeChanges() {
        var request = req("stable", List.of());
        var receipt = commands.submit(actor, session, "stable", request);
        jdbc.update("update tasks set state='running',version=1,runtime_epoch=3 where task_id=?", receipt.taskId());
        jdbc.update("update commands set status='completed' where command_id=?", receipt.commandId());
        assertEquals(receipt, commands.submit(actor, session, "stable", request));
        var task = new TaskRepository(jdbc).get(actor, receipt.taskId());
        assertEquals(dev.agentsmaster.domain.TaskState.RUNNING, task.state());
        assertEquals(1, task.version());
        assertEquals(3, task.runtimeEpoch());
    }

    @Test void acceptedSubmitReplaysAfterOwnedWorkspaceBecomesUnavailable() {
        var request = req("accepted", List.of());
        var receipt = commands.submit(actor, session, "accepted-workspace", request);
        jdbc.update("update workspace_copies set status='unavailable' where workspace_copy_id=(select workspace_copy_id from sessions where session_id=?) and actor_id=?", session, actor);
        assertEquals(receipt, assertDoesNotThrow(() -> commands.submit(actor, session, "accepted-workspace", request)));
        assertEquals(ErrorCode.IDEMPOTENCY_CONFLICT, assertThrows(RepositoryException.class, () -> commands.submit(actor, session, "accepted-workspace", req("changed", List.of()))).code());
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(RepositoryException.class, () -> commands.submit(actor, session, "fresh-workspace", request)).code());
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(RepositoryException.class, () -> commands.submit(UUID.randomUUID(), session, "accepted-workspace", request)).code());
        assertEquals(1, count("tasks"));
        assertEquals(1, count("commands"));
    }

    @Test void registrationReplaysOriginalReceiptWhileLookupShowsCurrentResource() {
        var workspaces = new WorkspaceRepository(jdbc, new TransactionTemplate(new DataSourceTransactionManager(dataSource)));
        String path = "/srv/original/" + actor;
        var receipt = workspaces.register(actor, "original-workspace", "Original", path);
        jdbc.update("update workspaces set name='Changed' where workspace_id=(select workspace_id from workspace_copies where workspace_copy_id=?) and actor_id=?", receipt.workspaceCopyId(), actor);
        jdbc.update("update workspace_copies set status='unavailable' where workspace_copy_id=? and actor_id=?", receipt.workspaceCopyId(), actor);
        assertEquals(receipt, workspaces.register(actor, "original-workspace", "Original", path));
        assertEquals(new WorkspaceRepository.WorkspaceCopy(receipt.workspaceCopyId(), "Changed", "unavailable", "UNVERIFIED", null, null), workspaces.get(actor, receipt.workspaceCopyId()));
        assertEquals(ErrorCode.IDEMPOTENCY_CONFLICT, assertThrows(RepositoryException.class, () -> workspaces.register(actor, "original-workspace", "Changed", path)).code());
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(RepositoryException.class, () -> workspaces.get(UUID.randomUUID(), receipt.workspaceCopyId())).code());
        assertEquals(1, count("commands"));
        assertEquals(2, count("workspace_copies"));
    }

    @Test void limitsRejectInvalidCommandWithoutRows() {
        var request = req("valid", List.of());
        assertEquals(ErrorCode.INVALID_REQUEST, assertThrows(RepositoryException.class, () -> commands.submit(actor, session, " ", request)).code());
        assertEquals(ErrorCode.INVALID_REQUEST, assertThrows(RepositoryException.class, () -> commands.submit(actor, session, "x".repeat(201), request)).code());
        assertEquals(ErrorCode.INVALID_REQUEST, assertThrows(RepositoryException.class, () -> commands.submit(actor, session, "long", req("x".repeat(100_001), List.of()))).code());
        UUID id = UUID.randomUUID();
        assertEquals(ErrorCode.INVALID_REQUEST, assertThrows(RepositoryException.class, () -> commands.submit(actor, session, "dupes", req("valid", List.of(id,id)))).code());
        assertEquals(0, count("tasks"));
        assertEquals(0, count("commands"));
    }

    long count(String table) {
        return jdbc.queryForObject("select count(*) from " + table + " where actor_id=?", Long.class, actor);
    }

    static String required(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank()) throw new IllegalStateException("Required integration configuration missing: " + key);
        return value;
    }
}
