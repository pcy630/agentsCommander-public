package dev.agentsmaster.persistence;

import dev.agentsmaster.adapter_api.ErrorCode;
import java.time.Duration;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Real PostgreSQL proof of V13: the project-operation queue is durable, idempotent on
 * (actor, Idempotency-Key), reuses the exact pre-generated resource identity on retry, and the
 * partial unique index admits at most one fencing agent verb. A prepared operation creates exactly
 * one session; a replay never creates a second row. Reconciliation only ever returns claimable work
 * to REQUESTED and never fabricates a terminal state.
 */
class ProjectOperationIT {
    static final UUID ACTOR = UUID.fromString("22222222-2222-2222-2222-222222222222");
    static final UUID OTHER_ACTOR = UUID.fromString("99999999-9999-9999-9999-999999999999");
    static final UUID WORKSPACE = UUID.fromString("11111111-1111-1111-1111-111111111111");
    static final UUID OTHER_WORKSPACE = UUID.fromString("11111111-1111-1111-1111-111111111199");
    static final UUID COPY_A = UUID.fromString("33333333-3333-3333-3333-333333333333");
    static final UUID COPY_B = UUID.fromString("33333333-3333-3333-3333-333333333344");
    static final UUID OTHER_COPY = UUID.fromString("33333333-3333-3333-3333-333333333399");
    static final UUID STATE = UUID.fromString("44444444-4444-4444-4444-444444444444");
    static final UUID OTHER_STATE = UUID.fromString("44444444-4444-4444-4444-444444444499");
    static final UUID AGENT = UUID.fromString("55555555-5555-5555-5555-555555555555");
    static final UUID OTHER_AGENT = UUID.fromString("55555555-5555-5555-5555-555555555599");
    static final Duration TTL = Duration.ofSeconds(60);

    static JdbcTemplate admin;
    static javax.sql.DataSource source;
    static String schema;
    JdbcTemplate jdbc;
    ProjectOperationRepository operations;

    @BeforeAll static void database() {
        String url = required("AGENTSMASTER_TEST_JDBC_URL"), user = required("AGENTSMASTER_TEST_JDBC_USER"), password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        assertEquals("180006", admin.queryForObject("show server_version_num", String.class));
        schema = "task13projects_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + schema);
        source = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema, user, password);
        Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
    }
    @AfterAll static void clean() { if (schema != null) admin.execute("drop schema " + schema + " cascade"); }

    @BeforeEach void fixture() {
        jdbc = new JdbcTemplate(source);
        operations = new ProjectOperationRepository(jdbc, new TransactionTemplate(new DataSourceTransactionManager(source)));
        jdbc.update("delete from agent_probe_runtime_leases");
        jdbc.update("delete from agent_operations");
        jdbc.update("delete from project_operations");
        jdbc.update("delete from commands");
        jdbc.update("delete from sessions");
        jdbc.update("delete from agents");
        jdbc.update("delete from state_namespaces");
        jdbc.update("delete from workspace_copies");
        jdbc.update("delete from workspaces");
        jdbc.update("insert into workspaces(workspace_id,actor_id,name) values (?,?,?)", WORKSPACE, ACTOR, "工作台");
        jdbc.update("insert into workspace_copies(workspace_copy_id,workspace_id,actor_id,registered_path) values (?,?,?,?)", COPY_A, WORKSPACE, ACTOR, "/srv/a");
        jdbc.update("insert into workspace_copies(workspace_copy_id,workspace_id,actor_id,registered_path) values (?,?,?,?)", COPY_B, WORKSPACE, ACTOR, "/srv/b");
        jdbc.update("insert into state_namespaces(state_namespace_id,actor_id) values (?,?)", STATE, ACTOR);
        jdbc.update("insert into agents(agent_id,actor_id,state_namespace_id,template_id) values (?,?,?,?)", AGENT, ACTOR, STATE, "codex-0.162.1");
        jdbc.update("insert into workspaces(workspace_id,actor_id,name) values (?,?,?)", OTHER_WORKSPACE, OTHER_ACTOR, "外部");
        jdbc.update("insert into workspace_copies(workspace_copy_id,workspace_id,actor_id,registered_path) values (?,?,?,?)", OTHER_COPY, OTHER_WORKSPACE, OTHER_ACTOR, "/srv/other");
        jdbc.update("insert into state_namespaces(state_namespace_id,actor_id) values (?,?)", OTHER_STATE, OTHER_ACTOR);
        jdbc.update("insert into agents(agent_id,actor_id,state_namespace_id,template_id) values (?,?,?,?)", OTHER_AGENT, OTHER_ACTOR, OTHER_STATE, "codex-0.162.1");
    }

    private String status(UUID operationId) {
        return operations.find(ACTOR, operationId).orElseThrow(() -> new AssertionError("operation must exist: " + operationId)).status();
    }
    private UUID provision(String key) { return operations.acceptProvision(ACTOR, key, AGENT, "sources", "demo", "演示项目").operationId(); }
    private int rows(String table) { return jdbc.queryForObject("select count(*) from " + table, Integer.class); }

    @Test void aProjectWaitsUntilAnUnknownProbeIsProvablyReleased() {
        // The legacy probe operation/lease rows are written directly: the probe chain itself is gone
        // (T1.7), but the shared preparation admission still refuses a copy whose durable lease is UNKNOWN.
        var operation = UUID.randomUUID();
        jdbc.update("""
            insert into agent_operations(operation_id,actor_id,agent_id,workspace_copy_id,state_namespace_id,template_id,
                operation,idempotency_key,payload_hash,status,result)
            values (?,?,?,?,?,?,'CONNECTION_CHECK','probe-fence',?,'REQUESTED','{}'::jsonb)""",
            operation, ACTOR, AGENT, COPY_A, STATE, "codex-0.162.1", "0".repeat(64));
        var runtime = UUID.randomUUID();
        jdbc.update("""
            insert into agent_probe_runtime_leases(runtime_id,operation_id,claim_token,actor_id,agent_id,workspace_copy_id,
                state_namespace_id,resource_profile_id,template_id,epoch,status)
            values (?,?,?,?,?,?,?,?,?,1,'UNKNOWN')""",
            runtime, operation, UUID.randomUUID(), ACTOR, AGENT, COPY_A, STATE, "standard", "codex-0.162.1");
        var project = provision("wait-for-probe");

        assertFalse(operations.beginWaiting(project), "UNKNOWN still owns the shared preparation runtime");
        assertTrue(operations.startRunning(project, UUID.randomUUID(), TTL).isEmpty(),
            "a direct claim cannot bypass the shared preparation admission");
        assertEquals("REQUESTED", status(project));
        assertFalse(operations.hasActiveFence());
        jdbc.update("update agent_probe_runtime_leases set status='STOPPED',release_proven=true where runtime_id=?", runtime);
        assertTrue(operations.beginWaiting(project), "the same request acquires its fence after a real release");
    }

    @Test void twoRequestedOperationsCoexistWithoutFencing() {
        var browse = operations.acceptBrowse(ACTOR, "key-browse", "sources", "", null);
        var mkdir = operations.acceptMkdir(ACTOR, "key-mkdir", "sources", "", "newdir");

        assertEquals("REQUESTED", browse.status());
        assertEquals("REQUESTED", mkdir.status());
        assertEquals(2, rows("project_operations"), "the accepted requests are durable");
        assertFalse(operations.hasActiveFence(), "an accepted request does not fence on its own");
    }

    @Test void theFenceHasASingleSlotAndIsReacquirableAfterTheHolderFinishes() {
        var first = provision("key-fence-first");
        var second = provision("key-fence-second");

        assertTrue(operations.beginWaiting(first), "the first agent verb takes the fence");
        assertTrue(operations.hasActiveFence());
        assertFalse(operations.beginWaiting(second), "a second agent verb must not share the fence");

        var claimToken = UUID.randomUUID();
        assertTrue(operations.startRunning(first, claimToken, TTL).isPresent());
        operations.fail(first, claimToken, "PROVISION_FAILED", "helper failed");

        assertEquals("FAILED", status(first));
        assertFalse(operations.hasActiveFence(), "a terminal operation releases the fence");
        assertTrue(operations.beginWaiting(second), "the freed slot is reacquirable");
        assertTrue(operations.hasActiveFence());
    }

    @Test void claimingSetsTheRunningShapeAndClearsItOnTerminalTransitions() {
        var operationId = provision("key-claim-shape");
        assertNull(jdbc.queryForObject("select claim_token from project_operations where operation_id=?", UUID.class, operationId));

        assertTrue(operations.beginWaiting(operationId));
        var claimToken = UUID.randomUUID();
        var queued = operations.startRunning(operationId, claimToken, TTL).orElseThrow();
        assertEquals(operationId, queued.operationId());
        assertEquals("PROVISION", queued.kind());
        assertEquals(AGENT, queued.agentId());
        assertEquals(STATE, queued.stateNamespaceId());
        assertEquals("codex-0.162.1", queued.templateId());
        assertEquals("sources", queued.rootId());

        var row = jdbc.queryForMap("select status,claim_token,claimed_at,deadline_at from project_operations where operation_id=?", operationId);
        assertEquals("RUNNING", row.get("status"));
        assertEquals(claimToken, row.get("claim_token"));
        assertNotNull(row.get("claimed_at"));
        assertNotNull(row.get("deadline_at"));

        assertTrue(operations.keepAlive(operationId, claimToken, TTL));
        assertFalse(operations.keepAlive(operationId, UUID.randomUUID(), TTL), "a foreign token does not extend the lease");
    }

    @Test void theSameActorAndKeyReplayToTheSameOperationAndAChangedPayloadIsRefused() {
        var first = operations.acceptBrowse(ACTOR, "same-key", "sources", "", null);
        var replay = operations.acceptBrowse(ACTOR, "same-key", "sources", "", null);

        assertEquals(first.operationId(), replay.operationId(), "a replay must return the original operation id");
        assertEquals("REQUESTED", replay.status());
        assertEquals(1, rows("project_operations"), "exactly one operation row is created");

        var changedPayload = assertThrows(RepositoryException.class,
            () -> operations.acceptBrowse(ACTOR, "same-key", "sources", "other/path", null));
        assertEquals(ErrorCode.IDEMPOTENCY_CONFLICT, changedPayload.code());

        var changedKind = assertThrows(RepositoryException.class,
            () -> operations.acceptMkdir(ACTOR, "same-key", "sources", "", "newdir"));
        assertEquals(ErrorCode.IDEMPOTENCY_CONFLICT, changedKind.code());
        assertEquals(1, rows("project_operations"), "a refused replay must not create a second row");
    }

    @Test void aForeignOrUnknownAgentOrCopyIsNeverAccepted() {
        var foreignAgent = assertThrows(RepositoryException.class,
            () -> operations.acceptProvision(ACTOR, "key-foreign-agent", OTHER_AGENT, "sources", "demo", "演示项目"));
        assertEquals(ErrorCode.NOT_FOUND, foreignAgent.code());

        var unknownAgent = assertThrows(RepositoryException.class,
            () -> operations.acceptProvision(ACTOR, "key-unknown-agent", UUID.randomUUID(), "sources", "demo", "演示项目"));
        assertEquals(ErrorCode.NOT_FOUND, unknownAgent.code());

        var foreignCopy = assertThrows(RepositoryException.class,
            () -> operations.acceptBinding(ACTOR, "key-foreign-copy", AGENT, OTHER_COPY));
        assertEquals(ErrorCode.NOT_FOUND, foreignCopy.code());

        var foreignAgentForCopy = assertThrows(RepositoryException.class,
            () -> operations.acceptBinding(ACTOR, "key-foreign-agent-copy", OTHER_AGENT, COPY_A));
        assertEquals(ErrorCode.NOT_FOUND, foreignAgentForCopy.code());
        assertEquals(0, rows("project_operations"), "a refused accept writes nothing");
    }

    @Test void anOperationReadIsScopedToItsActorAndReturnsTheAcceptedIdentity() {
        var operationId = provision("key-scope");
        operations.beginWaiting(operationId);

        var mine = operations.find(ACTOR, operationId).orElseThrow();
        assertEquals(operationId, mine.operationId());
        assertEquals("PROVISION", mine.kind());
        assertEquals("sources", mine.rootId());
        assertEquals("演示项目", mine.projectName());
        assertEquals(AGENT, mine.agentId());
        assertNotNull(mine.workspaceCopyId());
        assertNull(mine.sessionId());
        assertTrue(operations.find(OTHER_ACTOR, operationId).isEmpty(), "another actor never reads this operation");
    }

    @Test void provisioningCreatesExactlyOneWorkspaceCopyAndSessionAndIsReplaySafe() {
        assertTrue(operations.nextQueued().isEmpty(), "an empty queue yields no work");
        var accepted = operations.acceptProvision(ACTOR, "key-provision", AGENT, "sources", "demo", "演示项目");
        var queue = operations.nextQueued().orElseThrow();
        var operationId = queue.operationId();
        assertEquals(accepted.operationId(), operationId, "nextQueued returns the accepted operation");
        assertNotNull(queue.workspaceId(), "the workspace identity is pre-generated at accept time");
        assertNotNull(queue.workspaceCopyId(), "the copy identity is pre-generated at accept time");
        var copyId = queue.workspaceCopyId();

        assertTrue(operations.beginWaiting(operationId));
        var claimToken = UUID.randomUUID();
        assertTrue(operations.startRunning(operationId, claimToken, TTL).isPresent());
        assertTrue(operations.markVerifying(operationId, claimToken, "availability"));

        var sessionId = operations.succeed(operationId, claimToken);
        assertNotNull(sessionId);

        assertEquals(1, rows("sessions"), "preparing a project creates exactly one session");
        assertEquals(1, jdbc.queryForObject("select count(*) from workspace_copies where workspace_copy_id=?", Integer.class, copyId));
        assertEquals("provisioned/" + copyId, jdbc.queryForObject("select registered_path from workspace_copies where workspace_copy_id=?", String.class, copyId));
        var session = jdbc.queryForMap("select actor_id,agent_id,workspace_copy_id,state_namespace_id,model from sessions where session_id=?", sessionId);
        assertEquals(ACTOR, session.get("actor_id"));
        assertEquals(AGENT, session.get("agent_id"));
        assertEquals(copyId, session.get("workspace_copy_id"));
        assertEquals(STATE, session.get("state_namespace_id"));
        assertNull(session.get("model"), "a prepared session starts with no model");

        var stored = operations.find(ACTOR, operationId).orElseThrow();
        assertEquals("SUCCEEDED", stored.status());
        assertEquals(sessionId, stored.sessionId());

        assertEquals(sessionId, operations.succeed(operationId, claimToken), "a replayed succeed returns the original session");
        assertEquals(1, rows("sessions"), "a replayed succeed never creates a second row");
    }

    @Test void bindingAnExistingCopyReusesItAndCreatesOnlyTheSession() {
        int copiesBefore = rows("workspace_copies");
        int workspacesBefore = rows("workspaces");
        var operationId = operations.acceptBinding(ACTOR, "key-bind", AGENT, COPY_A).operationId();

        assertTrue(operations.beginWaiting(operationId));
        var claimToken = UUID.randomUUID();
        assertTrue(operations.startRunning(operationId, claimToken, TTL).isPresent());
        assertTrue(operations.markVerifying(operationId, claimToken, "availability"));
        var sessionId = operations.succeed(operationId, claimToken);

        assertEquals(copiesBefore, rows("workspace_copies"), "binding must never copy");
        assertEquals(workspacesBefore, rows("workspaces"));
        assertEquals(COPY_A, jdbc.queryForObject("select workspace_copy_id from sessions where session_id=?", UUID.class, sessionId));
        assertEquals("SUCCEEDED", status(operationId));
    }

    @Test void aReadOnlyOperationCompletesWithItsKindResult() {
        var browseId = operations.acceptBrowse(ACTOR, "key-result-browse", "sources", "", null).operationId();
        var token = UUID.randomUUID();
        assertTrue(operations.startRunning(browseId, token, TTL).isPresent());
        operations.recordResult(browseId, token, "{\"folders\":[{\"name\":\"app\",\"kind\":\"dir\",\"hasChildren\":true}]}");

        var browsed = operations.find(ACTOR, browseId).orElseThrow();
        assertEquals("SUCCEEDED", browsed.status());
        assertNotNull(browsed.foldersJson(), "the stored listing is projected for the browse operation");
        assertTrue(browsed.foldersJson().contains("app"));
        assertNull(browsed.folderJson());

        var mkdirId = operations.acceptMkdir(ACTOR, "key-result-mkdir", "sources", "", "newdir").operationId();
        assertTrue(operations.beginWaiting(mkdirId));
        var mkdirToken = UUID.randomUUID();
        assertTrue(operations.startRunning(mkdirId, mkdirToken, TTL).isPresent());
        operations.recordResult(mkdirId, mkdirToken, "{\"folder\":\"newdir\"}");

        var created = operations.find(ACTOR, mkdirId).orElseThrow();
        assertEquals("SUCCEEDED", created.status());
        assertEquals("newdir", created.folderJson());
        assertNull(created.foldersJson());
        assertFalse(operations.hasActiveFence(), "read-only verbs never fence");
    }

    @Test void aBrowseCursorAcceptsTheLongestRealFileNameSoPagingNeverStalls() {
        // The cursor is the last emitted entry name, a POSIX filename of at most 255 characters. Accepting
        // that full length is what keeps the 201st entry reachable instead of refusing a real cursor.
        String longest = "n".repeat(255);
        var accepted = operations.acceptBrowse(ACTOR, "key-long-cursor", "sources", "", longest);
        assertEquals("REQUESTED", accepted.status(), "a real 255-character cursor is accepted");

        var oversized = assertThrows(RepositoryException.class,
            () -> operations.acceptBrowse(ACTOR, "key-oversized-cursor", "sources", "", "o".repeat(256)));
        assertEquals(ErrorCode.INVALID_REQUEST, oversized.code(), "a value longer than any real name is refused");
    }

    @Test void retryReusesTheExactIdentityAndRefusesForeignScopes() {
        var operationId = provision("key-retry");
        var before = operations.find(ACTOR, operationId).orElseThrow();
        assertTrue(operations.beginWaiting(operationId));
        var token = UUID.randomUUID();
        assertTrue(operations.startRunning(operationId, token, TTL).isPresent());
        operations.fail(operationId, token, "COPY_MISSING", "copy volume absent");
        assertEquals("FAILED", status(operationId));

        var retried = operations.retry(ACTOR, operationId);
        assertEquals(operationId, retried.operationId(), "a retry keeps the same operation id");
        assertEquals("REQUESTED", retried.status());
        assertEquals(before.agentId(), retried.agentId());
        assertEquals(before.workspaceCopyId(), retried.workspaceCopyId(), "a retry reuses the same pre-generated copy identity");
        assertNull(retried.errorCode());

        var foreign = assertThrows(RepositoryException.class, () -> operations.retry(OTHER_ACTOR, operationId));
        assertEquals(ErrorCode.NOT_FOUND, foreign.code());
    }

    @Test void reconcileReturnsOnlyClaimableWorkToRequested() {
        var running = operations.acceptMkdir(ACTOR, "key-reconcile-running", "sources", "", "r").operationId();
        var runningToken = UUID.randomUUID();
        assertTrue(operations.startRunning(running, runningToken, TTL).isPresent());

        var verifying = operations.acceptMkdir(ACTOR, "key-reconcile-verifying", "sources", "", "v").operationId();
        var verifyingToken = UUID.randomUUID();
        assertTrue(operations.startRunning(verifying, verifyingToken, TTL).isPresent());
        assertTrue(operations.markVerifying(verifying, verifyingToken, "availability"));

        var requested = operations.acceptBrowse(ACTOR, "key-reconcile-requested", "sources", "", null).operationId();
        var succeeded = operations.acceptMkdir(ACTOR, "key-reconcile-succeeded", "sources", "", "s").operationId();
        var succeededToken = UUID.randomUUID();
        assertTrue(operations.startRunning(succeeded, succeededToken, TTL).isPresent());
        operations.recordResult(succeeded, succeededToken, "{\"folder\":\"s\"}");

        var failed = provision("key-reconcile-failed");
        operations.beginWaiting(failed);
        var failedToken = UUID.randomUUID();
        assertTrue(operations.startRunning(failed, failedToken, TTL).isPresent());
        operations.fail(failed, failedToken, "COPY_MISSING", "copy volume absent");

        // Only one agent verb may hold the fence, so the waiting verb is established last.
        var waiting = provision("key-reconcile-waiting");
        assertTrue(operations.beginWaiting(waiting));

        assertTrue(operations.hasActiveFence(), "the waiting agent verb holds the fence before restart");

        assertEquals(3, operations.reconcileAfterStartup(), "waiting, running and verifying all return to the queue");

        assertEquals("REQUESTED", status(waiting));
        assertEquals("REQUESTED", status(running));
        assertEquals("REQUESTED", status(verifying));
        assertEquals("REQUESTED", status(requested), "an already queued operation is left alone");
        assertEquals("SUCCEEDED", status(succeeded), "a terminal success is never demoted");
        assertEquals("FAILED", status(failed), "a terminal failure is never demoted");
        assertEquals("COPY_MISSING", operations.find(ACTOR, failed).orElseThrow().errorCode(), "a failure keeps its recorded reason");
        assertEquals(0, jdbc.queryForObject("select count(*) from project_operations where claim_token is not null", Integer.class),
            "reconciliation clears every claim token");
        assertFalse(operations.hasActiveFence(), "the stale fence is released after reconciliation");
    }

    @Test void onlyFencedSafeStatusesCarryTheFence() {
        assertFalse(operations.hasActiveFence());
        var browse = operations.acceptBrowse(ACTOR, "key-fence-browse", "sources", "", null).operationId();
        var token = UUID.randomUUID();
        assertTrue(operations.startRunning(browse, token, TTL).isPresent());
        assertFalse(operations.hasActiveFence(), "a running read-only verb is never fenced");

        var provision = provision("key-fence-provision");
        assertFalse(operations.hasActiveFence(), "an accepted agent verb does not fence until it waits");
        assertTrue(operations.beginWaiting(provision));
        assertTrue(operations.hasActiveFence());
    }

    @Test void aProvisionAtTheSourceRootIsRefusedBeforeAnythingIsQueued() {
        // The root is for browsing only: the helper refuses an empty source path, so the durable queue
        // must refuse it before enqueueing rather than storing an operation that can only fail.
        var refused = assertThrows(RepositoryException.class,
            () -> operations.acceptProvision(ACTOR, "key-root-provision", AGENT, "sources", "", "演示项目"));
        assertEquals(ErrorCode.INVALID_REQUEST, refused.code());
        assertEquals(0, rows("project_operations"), "a refused root provision writes no operation");
    }

    @Test void aFolderProjectIsAcceptedAtTheRootAndHoldsTheSameFenceAsAProvision() {
        var accepted = operations.acceptCreateFolderProject(ACTOR, "key-folder-project", AGENT, "sources", "", "demo-app", "演示项目");
        assertEquals("REQUESTED", accepted.status());

        var stored = operations.find(ACTOR, accepted.operationId()).orElseThrow();
        assertEquals("CREATE_FOLDER_PROJECT", stored.kind());
        assertEquals("sources", stored.rootId());
        assertEquals("", stored.relativePath(), "the pinned parent path stays the browsed directory");
        assertEquals("demo-app", stored.newFolderName());
        assertEquals("演示项目", stored.projectName());
        assertEquals(AGENT, stored.agentId());
        assertNotNull(stored.workspaceCopyId(), "the copy identity is pinned at accept time");
        assertNull(stored.sessionId());
        assertFalse(operations.hasActiveFence(), "an accepted request does not fence until the Runner waits");

        assertTrue(operations.beginWaiting(accepted.operationId()), "the composite takes the single preparation fence");
        assertTrue(operations.hasActiveFence());
        assertTrue(Boolean.TRUE.equals(jdbc.queryForObject(
            "select fenced from project_operations where operation_id=?", Boolean.class, accepted.operationId())),
            "V18 extends the fence flag to the composite kind");
    }

    @Test void aFolderProjectRecordsItsReceiptsAndCreatesExactlyOneFolderCopyAndSession() {
        var accepted = operations.acceptCreateFolderProject(ACTOR, "key-folder-run", AGENT, "sources", "", "demo-app", "演示项目");
        var operationId = accepted.operationId();
        assertTrue(operations.beginWaiting(operationId));
        var claim = UUID.randomUUID();
        var queued = operations.startRunning(operationId, claim, TTL).orElseThrow();
        var copyId = queued.workspaceCopyId();

        assertTrue(operations.recordReceipt(operationId, claim, "mkdir",
            "{\"rootId\":\"sources\",\"relativePath\":\"demo-app\",\"created\":true}"));
        assertTrue(operations.recordReceipt(operationId, claim, "provision",
            "{\"copyPath\":\"/mnt/copy\",\"statePath\":\"/mnt/state\",\"entries\":4}"));
        assertTrue(operations.markVerifying(operationId, claim, "PROVISIONING"));

        var sessionId = operations.succeed(operationId, claim);
        assertNotNull(sessionId);
        assertEquals(1, rows("sessions"), "one composite preparation creates exactly one session");
        assertEquals(1, jdbc.queryForObject("select count(*) from workspace_copies where workspace_copy_id=?", Integer.class, copyId));

        var stored = operations.find(ACTOR, operationId).orElseThrow();
        assertEquals("SUCCEEDED", stored.status());
        assertEquals(sessionId, stored.sessionId());
        assertEquals(copyId, stored.workspaceCopyId());
        assertNotNull(stored.folderJson(), "the created directory is the composite's result");
        assertTrue(stored.folderJson().contains("demo-app"), stored.folderJson());
        var receipts = jdbc.queryForObject("select receipts::text from project_operations where operation_id=?", String.class, operationId);
        assertTrue(receipts.contains("\"mkdir\""), receipts);
        assertTrue(receipts.contains("\"provision\""), receipts);

        assertEquals(sessionId, operations.succeed(operationId, claim), "a replayed succeed returns the original session");
        assertEquals(1, rows("sessions"), "a replayed succeed never creates a second row");
    }

    @Test void aFailedFolderProjectKeepsItsMkdirReceiptAndRetryReusesIt() {
        var operationId = operations.acceptCreateFolderProject(ACTOR, "key-folder-retry", AGENT, "sources", "team", "demo-app", "演示项目").operationId();
        assertTrue(operations.beginWaiting(operationId));
        var claim = UUID.randomUUID();
        assertTrue(operations.startRunning(operationId, claim, TTL).isPresent());
        assertTrue(operations.recordReceipt(operationId, claim, "mkdir",
            "{\"rootId\":\"sources\",\"relativePath\":\"team/demo-app\",\"created\":true}"));
        operations.fail(operationId, claim, "REGISTRATION_CAPACITY", "too many registered copies");
        assertEquals("FAILED", status(operationId));

        var retried = operations.retry(ACTOR, operationId);
        assertEquals("REQUESTED", retried.status());
        var queue = operations.nextQueued().orElseThrow();
        assertEquals(operationId, queue.operationId());
        assertTrue(queue.receiptsJson().contains("mkdir"), queue.receiptsJson());
        assertTrue(queue.receiptsJson().contains("team/demo-app"), "the successful mkdir receipt survives the retry");
        assertEquals("team", queue.relativePath());
    }

    @Test void aFolderProjectRefusesANameThatIsNotOneBoundedSegment() {
        for (String name : List.of("", " ", "a/b", "a\\b", ".", "..", "x".repeat(81))) {
            var refused = assertThrows(RepositoryException.class,
                () -> operations.acceptCreateFolderProject(ACTOR, "bad-folder-" + name.hashCode(), AGENT, "sources", "", name, "演示项目"));
            assertEquals(ErrorCode.INVALID_REQUEST, refused.code(), name);
        }
        // MKDIR and the composite share one folder-name rule: one bounded segment, never a separator.
        var mkdirRefused = assertThrows(RepositoryException.class,
            () -> operations.acceptMkdir(ACTOR, "bad-mkdir-segment", "sources", "", "a/b"));
        assertEquals(ErrorCode.INVALID_REQUEST, mkdirRefused.code());
        var foreign = assertThrows(RepositoryException.class,
            () -> operations.acceptCreateFolderProject(ACTOR, "foreign-folder-project", OTHER_AGENT, "sources", "", "demo", "演示项目"));
        assertEquals(ErrorCode.NOT_FOUND, foreign.code());
        assertEquals(0, rows("project_operations"), "a refused composite writes nothing");
    }

    @Test void migrationAppliesV13AndStillSkipsV8() {
        var versions = new LinkedHashSet<>(jdbc.queryForList(
            "select version from flyway_schema_history where version is not null order by installed_rank", String.class));
        assertTrue(versions.contains("13"), "V13 must be applied: " + versions);
        assertTrue(versions.contains("18"), "V18 must be applied: " + versions);
        assertFalse(versions.contains("8"), "V8 must remain absent: " + versions);
        assertEquals(1, jdbc.queryForObject("select count(*) from information_schema.tables where table_schema=current_schema() and table_name='project_operations'", Integer.class));
    }

    static String required(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank()) throw new IllegalStateException("Required integration configuration missing: " + key);
        return value;
    }
}

/** Non-DB repository flow coverage; SQL transport state is deterministic, not PostgreSQL proof. */
class ProjectBusinessAdmissionTest {
    final UUID operationId=UUID.randomUUID();
    final ProjectOperationRepository.Queued queued=new ProjectOperationRepository.Queued(operationId,UUID.randomUUID(),"PROVISION","sources","demo","project",
        UUID.randomUUID(),UUID.randomUUID(),"codex-0.162.1",UUID.randomUUID(),UUID.randomUUID(),"{}","{}");
    String storedStatus="REQUESTED";
    boolean businessBusy,agentVerb=true,inTransaction,admissionLocked;

    ProjectOperationRepository repository(){
        var jdbc=new JdbcTemplate(){
            @Override public void execute(String sql){assertTrue(inTransaction);admissionLocked=true;}
            @Override @SuppressWarnings("unchecked") public <T>T queryForObject(String sql,Class<T> type,Object... args){
                assertTrue(inTransaction);assertTrue(admissionLocked,"admission must be rechecked under the shared transaction lock");
                return (T)Boolean.valueOf(sql.contains("runtime_bindings")&&businessBusy&&agentVerb);
            }
            @Override public int update(String sql,Object... args){
                assertTrue(inTransaction);assertTrue(admissionLocked);
                if(sql.contains("status='WAITING_FOR_IDLE'"))storedStatus="WAITING_FOR_IDLE";
                else if(sql.contains("status='RUNNING'"))storedStatus="RUNNING";
                else throw new AssertionError("Unexpected project write: "+sql);
                return 1;
            }
            @Override @SuppressWarnings("unchecked") public <T>List<T> query(String sql,org.springframework.jdbc.core.RowMapper<T> mapper,Object... args){
                return List.of((T)queued);
            }
        };
        var tx=new TransactionTemplate(){
            @Override public <T>T execute(org.springframework.transaction.support.TransactionCallback<T> action){
                inTransaction=true;admissionLocked=false;
                try{return action.doInTransaction(new org.springframework.transaction.support.SimpleTransactionStatus());}
                finally{inTransaction=false;admissionLocked=false;}
            }
        };
        return new ProjectOperationRepository(jdbc,tx);
    }

    @Test void aBusinessReservationAfterAnIdleHintPreventsTheWaitingProjectFromRunning(){
        var operations=repository();
        boolean capturedIdle=!businessBusy;
        businessBusy=true;
        assertTrue(capturedIdle);assertTrue(operations.beginWaiting(operationId));

        assertThrows(org.springframework.dao.CannotAcquireLockException.class,
            ()->operations.startRunning(operationId,UUID.randomUUID(),Duration.ofSeconds(60)));
        assertEquals("WAITING_FOR_IDLE",storedStatus,"the refused transition must preserve its waiting fence");
        businessBusy=false;
        assertTrue(operations.startRunning(operationId,UUID.randomUUID(),Duration.ofSeconds(60)).isPresent());
        assertEquals("RUNNING",storedStatus);
    }

    @Test void aDirectRequestedClaimCannotBypassBusinessOwnership(){
        var operations=repository();businessBusy=true;
        assertThrows(org.springframework.dao.CannotAcquireLockException.class,
            ()->operations.startRunning(operationId,UUID.randomUUID(),Duration.ofSeconds(60)));
        assertEquals("REQUESTED",storedStatus);
    }

    @Test void readOnlyProjectWorkCanStillRunWhileBusinessIsBusy(){
        var operations=repository();businessBusy=true;agentVerb=false;
        assertTrue(operations.startRunning(operationId,UUID.randomUUID(),Duration.ofSeconds(60)).isPresent());
        assertEquals("RUNNING",storedStatus);
    }
}
