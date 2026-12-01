package dev.agentsmaster.persistence;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import javax.sql.DataSource;
import java.util.List;
import java.util.UUID;
import dev.agentsmaster.adapter_api.ApprovalMode;
import dev.agentsmaster.adapter_api.ExecutionConfig;
import dev.agentsmaster.adapter_api.SubmitTaskRequest;
import dev.agentsmaster.adapter_api.SubmitReceipt;
import dev.agentsmaster.adapter_api.ErrorCode;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Enqueue-time freezing of a task's execution preferences against the real capability snapshot.
 * Requires a real PostgreSQL 18 server; missing configuration is a failure, never a skip.
 */
class TaskExecutionConfigIT {
    static JdbcTemplate jdbc;
    static JdbcTemplate admin;
    static DataSource dataSource;
    static String schema;
    static final String TEMPLATE = "codex-0.162.1";
    static final String MODELS =
        "[{\"id\":\"m1\",\"nativeModel\":\"gpt-5-codex\",\"name\":\"GPT-5 Codex\"},"
        + "{\"id\":\"m2\",\"nativeModel\":\"gpt-5-mini\",\"name\":\"GPT-5 mini\"}]";

    CommandRepository commands;
    UUID actor, session, copy, namespace, agent;

    @BeforeEach void fixture() {
        actor = UUID.randomUUID();
        session = UUID.randomUUID();
        UUID workspace = UUID.randomUUID();
        namespace = UUID.randomUUID();
        agent = UUID.randomUUID();
        copy = UUID.randomUUID();
        jdbc.update("insert into workspaces(workspace_id,actor_id,name) values (?,?,?)", workspace, actor, "Test");
        jdbc.update("insert into workspace_copies(workspace_copy_id,workspace_id,actor_id,registered_path) values (?,?,?,?)", copy, workspace, actor, "/test/" + copy);
        jdbc.update("insert into state_namespaces(state_namespace_id,actor_id) values (?,?)", namespace, actor);
        jdbc.update("insert into agents(agent_id,actor_id,state_namespace_id,template_id) values (?,?,?,?)", agent, actor, namespace, TEMPLATE);
        jdbc.update("insert into sessions(session_id,actor_id,agent_id,workspace_copy_id,state_namespace_id) values (?,?,?,?,?)", session, actor, agent, copy, namespace);
        commands = new CommandRepository(jdbc, new TransactionTemplate(new DataSourceTransactionManager(dataSource)));
    }

    @BeforeAll static void database() {
        String url = required("AGENTSMASTER_TEST_JDBC_URL");
        var source = new DriverManagerDataSource(url, required("AGENTSMASTER_TEST_JDBC_USER"), required("AGENTSMASTER_TEST_JDBC_PASSWORD"));
        admin = new JdbcTemplate(source);
        int version = Integer.parseInt(admin.queryForObject("show server_version_num", String.class));
        assertTrue(version >= 180000 && version < 190000, "Integration tests require PostgreSQL 18.x");
        schema = "execcfg_" + UUID.randomUUID().toString().replace("-", "");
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

    /** Publishes (or refreshes) the single latest snapshot; a refresh bumps the revision. */
    void snapshot(String status, String defaultModelId, String modelsJson) {
        snapshot(status, defaultModelId, modelsJson, "[\"on-request\",\"read-only\",\"full-access\"]");
    }

    void snapshot(String status, String defaultModelId, String modelsJson, String approvalModesJson) {
        String connectionStatus = switch (status) {
            case "READY" -> "VERIFIED";
            case "UNAVAILABLE" -> "UNAVAILABLE";
            default -> "UNKNOWN";
        };
        jdbc.update("""
            insert into agent_capabilities(actor_id,agent_id,workspace_copy_id,state_namespace_id,template_id,revision,status,observed_at,
                installation_status,authentication_status,adapter_status,models,default_model_id,approval_modes,supports_tools,supports_attachments,supports_resume,updated_at,
                catalog_status,default_resolution,connection_status,reason_code,verified_models)
            values (?,?,?,?,?,1,?,now(),'READY','READY','READY',cast(? as jsonb),?,cast(? as jsonb),true,true,true,now(),
                'READY',?,?,'reverify_required',
                case when ? = 'READY' then (
                    select coalesce(jsonb_agg(jsonb_build_object('modelId', m->>'id',
                        'observedAt', to_char(now() at time zone 'utc','YYYY-MM-DD"T"HH24:MI:SS.MS"Z"'))), '[]'::jsonb)
                    from jsonb_array_elements(cast(? as jsonb)) m
                ) else '[]'::jsonb end)
            on conflict (actor_id,agent_id,workspace_copy_id,state_namespace_id,template_id) do update set
                revision=agent_capabilities.revision+1, status=excluded.status, observed_at=excluded.observed_at,
                models=excluded.models, default_model_id=excluded.default_model_id, approval_modes=excluded.approval_modes,
                catalog_status=excluded.catalog_status, default_resolution=excluded.default_resolution,
                connection_status=excluded.connection_status, reason_code=excluded.reason_code,
                verified_models=excluded.verified_models, updated_at=excluded.updated_at""",
            actor, agent, copy, namespace, TEMPLATE, status, modelsJson, defaultModelId, approvalModesJson,
            defaultModelId == null ? "UNSET" : "RESOLVED", connectionStatus, status, modelsJson);
    }

    ExecutionConfig choice(String modelId, String mode) { return new ExecutionConfig(modelId, mode); }

    /** The task row's frozen execution columns as a list, or null when the task is not present. */
    List<String> frozen(UUID task) {
        return jdbc.query("""
            select execution_requested_model_id,execution_resolved_model,execution_approval_mode,
                   execution_native_approval_policy,execution_native_sandbox,execution_capability_revision
            from tasks where task_id=?""",
            (rs, n) -> List.of(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6)),
            task).stream().findFirst().orElse(null);
    }

    boolean legacy(UUID task) { return Boolean.TRUE.equals(jdbc.queryForObject("select execution_legacy from tasks where task_id=?", Boolean.class, task)); }
    boolean mayWrite(UUID task) { return Boolean.TRUE.equals(jdbc.queryForObject("select may_write from tasks where task_id=?", Boolean.class, task)); }

    @Test void newRequestFreezesCompleteConfig() {
        snapshot("READY", "m1", MODELS);
        var receipt = commands.submit(actor, session, "freeze", new SubmitTaskRequest("hello", List.of(), choice("m2", "on-request")));
        // Since T1.7 the requested id is the native model; there is no catalog translation to do.
        assertEquals(List.of("m2", "m2", "on-request", "on-request", "workspace-write", "1"), frozen(receipt.taskId()));
        assertFalse(legacy(receipt.taskId()));
        var readBack = new TaskRepository(jdbc).frozenExecution(actor, receipt.taskId());
        assertEquals("m2", readBack.requestedModelId());
        assertEquals("on-request", readBack.nativeApprovalPolicy());
        assertEquals("workspace-write", readBack.nativeSandbox());
    }

    @Test void capabilityRefreshDoesNotChangeFrozenTask() {
        snapshot("READY", "m1", MODELS);
        var receipt = commands.submit(actor, session, "refresh", new SubmitTaskRequest("hello", List.of(), choice("native-default", "on-request")));
        assertEquals(List.of("native-default", "native-default", "on-request", "on-request", "workspace-write", "1"), frozen(receipt.taskId()));
        // Directory refresh: new revision, new default, different native name for the same id.
        snapshot("READY", "m2", "[{\"id\":\"m1\",\"nativeModel\":\"gpt-5-codex-2026\",\"name\":\"GPT-5 Codex\"},{\"id\":\"m2\",\"nativeModel\":\"gpt-5-mini\",\"name\":\"GPT-5 mini\"}]");
        assertEquals(List.of("native-default", "native-default", "on-request", "on-request", "workspace-write", "1"), frozen(receipt.taskId()));
    }

    @Test void sameKeySameBodyReplaysAndDifferentChoiceConflicts() {
        snapshot("READY", "m1", MODELS);
        var request = new SubmitTaskRequest("hello", List.of(), choice("m1", "on-request"));
        var receipt = commands.submit(actor, session, "replay", request);
        assertEquals(receipt, commands.submit(actor, session, "replay", request));
        assertEquals(ErrorCode.IDEMPOTENCY_CONFLICT, assertThrows(RepositoryException.class,
            () -> commands.submit(actor, session, "replay", new SubmitTaskRequest("hello", List.of(), choice("m1", "read-only")))).code());
        assertEquals(ErrorCode.IDEMPOTENCY_CONFLICT, assertThrows(RepositoryException.class,
            () -> commands.submit(actor, session, "replay", new SubmitTaskRequest("hello", List.of(), choice("m2", "on-request")))).code());
        assertEquals(1, jdbc.queryForObject("select count(*) from tasks where actor_id=?", Integer.class, actor));
    }

    @Test void legacyRequestWithoutAcceptedKeyIsRejected() {
        snapshot("READY", "m1", MODELS);
        assertEquals(ErrorCode.EXECUTION_CONFIG_REQUIRED, assertThrows(RepositoryException.class,
            () -> commands.submit(actor, session, "fresh-legacy", new SubmitTaskRequest("hello", List.of()))).code());
        assertEquals(0, jdbc.queryForObject("select count(*) from tasks where actor_id=?", Integer.class, actor));
        assertEquals(0, jdbc.queryForObject("select count(*) from commands where actor_id=?", Integer.class, actor));
    }

    @Test void acceptedLegacyCommandReplaysBeforeBeingRefused() {
        // Simulate a V10 accepted command that survived the migration: the task predates the frozen columns.
        UUID task = UUID.randomUUID(), command = UUID.randomUUID();
        jdbc.update("insert into tasks(task_id,actor_id,session_id,workspace_copy_id,state_namespace_id,text,may_write,attachment_manifest) values (?,?,?,?,?,?,true,'[]'::jsonb)",
            task, actor, session, copy, namespace, "legacy accepted");
        String canonical = CommandIdempotency.json(List.of("submit-v1", session.toString(), "legacy accepted", List.of()));
        jdbc.update("insert into commands(command_id,actor_id,operation,idempotency_key,payload_hash,payload,task_id) values (?,?,'submit',?,?,cast(? as jsonb),?)",
            command, actor, "legacy-accepted", CommandIdempotency.hash(canonical), canonical, task);
        var receipt = commands.submit(actor, session, "legacy-accepted", new SubmitTaskRequest("legacy accepted", List.of()));
        assertEquals(task, receipt.taskId());
        assertEquals(command, receipt.commandId());
        assertTrue(legacy(task));
        // A different body under the same key is still a conflict, not an execution-config error.
        assertEquals(ErrorCode.IDEMPOTENCY_CONFLICT, assertThrows(RepositoryException.class,
            () -> commands.submit(actor, session, "legacy-accepted", new SubmitTaskRequest("changed", List.of()))).code());
    }

    /**
     * T1.7: the choice is the user's, so nothing has to be proven available before it is frozen.
     *
     * <p>The old contract rejected a model no snapshot listed, which made an unreachable catalog look
     * like an unusable CLI. What still must hold is the other half: a rejected request writes no row.
     */
    @Test void anExplicitModelIsFrozenWithoutAnyAvailabilityProof() {
        var receipt = commands.submit(actor, session, "no-snapshot", new SubmitTaskRequest("hello", List.of(), choice("m1", "on-request")));
        assertEquals("m1", frozen(receipt.taskId()).get(1), "an explicit id is the native model, snapshot or not");
        assertEquals(1, jdbc.queryForObject("select count(*) from tasks where actor_id=?", Integer.class, actor));

        // A request the server really refuses still leaves nothing behind.
        assertThrows(IllegalArgumentException.class, () -> choice("m1", "whenever"));
        assertEquals(1, jdbc.queryForObject("select count(*) from tasks where actor_id=?", Integer.class, actor));
        assertEquals(1, jdbc.queryForObject("select count(*) from commands where actor_id=?", Integer.class, actor));
    }

    @Test void nativeDefaultFreezesNoNativeModel() {
        snapshot("READY", "m2", MODELS);
        var receipt = commands.submit(actor, session, "default", new SubmitTaskRequest("hello", List.of(), choice("native-default", "full-access")));
        assertEquals("native-default", frozen(receipt.taskId()).get(0));
        // The column is non-null because V15 requires it for a non-legacy row; the token says exactly
        // what happened, and the native config is where "no model" is expressed truthfully.
        assertEquals("native-default", frozen(receipt.taskId()).get(1));
        var frozen = new TaskRepository(jdbc).frozenExecution(actor, receipt.taskId());
        assertFalse(frozen.nativeConfig().values().has("model"),
            "native-default must let the CLI use its own configured model rather than invent one");
    }

    @Test void mayWriteFollowsApprovalMode() {
        snapshot("READY", "m1", MODELS);
        var onRequest = commands.submit(actor, session, "on-request", new SubmitTaskRequest("a", List.of(), choice("m1", "on-request")));
        var full = commands.submit(actor, session, "full-access", new SubmitTaskRequest("b", List.of(), choice("m1", "full-access")));
        var readOnly = commands.submit(actor, session, "read-only", new SubmitTaskRequest("c", List.of(), choice("m1", "read-only")));
        assertTrue(mayWrite(onRequest.taskId()));
        assertTrue(mayWrite(full.taskId()));
        assertFalse(mayWrite(readOnly.taskId()));
        assertEquals("read-only", frozen(readOnly.taskId()).get(4));
    }

    @Test void invalidApprovalModeIsRejected() {
        snapshot("READY", "m1", MODELS);
        assertThrows(IllegalArgumentException.class, () -> new ExecutionConfig("m1", "whenever"));
    }

    @Test void frozenExecutionReadsBackAndMissingTaskIsNotFound() {
        snapshot("READY", "m1", MODELS);
        var receipt = commands.submit(actor, session, "read-back", new SubmitTaskRequest("hello", List.of(), choice("m1", "read-only")));
        var frozen = new TaskRepository(jdbc).frozenExecution(actor, receipt.taskId());
        assertEquals("m1", frozen.requestedModelId());
        assertEquals("m1", frozen.resolvedModel());
        assertEquals("read-only", frozen.approvalMode());
        assertEquals("never", frozen.nativeApprovalPolicy());
        assertEquals("read-only", frozen.nativeSandbox());
        assertFalse(frozen.legacy());
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(RepositoryException.class,
            () -> new TaskRepository(jdbc).frozenExecution(actor, UUID.randomUUID())).code());
    }

    // ---- T05: template-frozen native execution configuration ----

    /**
     * T1.7 replaced "the directory declared this mode" with "the user chose this mode".
     *
     * <p>A stale declaration cannot veto a real choice: the template whitelist still has to express the
     * mode (or freezing fails), but the agent's last observation is no longer an admission gate.
     */
    @Test void anApprovalModeTheDirectoryNeverDeclaredIsStillFrozen() {
        snapshot("READY", "m1", MODELS, "[\"on-request\",\"full-access\"]");
        var receipt = commands.submit(actor, session, "undeclared", new SubmitTaskRequest("hello", List.of(), choice("m1", "read-only")));
        var frozen = new TaskRepository(jdbc).frozenExecution(actor, receipt.taskId());
        assertEquals("read-only", frozen.approvalMode());
        assertEquals("read-only", frozen.nativeSandbox(), "the template whitelist is the only mapping authority");
    }

    @Test void frozenNativeConfigComesFromTheTemplateWhitelist() {
        snapshot("READY", "m1", MODELS);
        var receipt = commands.submit(actor, session, "native-config", new SubmitTaskRequest("hello", List.of(), choice("m2", "on-request")));
        var frozen = new TaskRepository(jdbc).frozenExecution(actor, receipt.taskId());
        assertEquals("codex-0.162.1", frozen.templateId());
        assertEquals(1, frozen.templateMappingVersion());
        assertNotNull(frozen.nativeConfig(), "a non-legacy task must freeze its template's native config");
        assertEquals("codex-0.162.1", frozen.nativeConfig().templateId());
        assertEquals("m2", frozen.nativeConfig().values().get("model").asString(),
            "the frozen config carries the id the user chose, not a catalog-translated one");
        assertEquals("on-request", frozen.nativeConfig().values().get("approvalPolicy").asString());
        assertEquals("workspace-write", frozen.nativeConfig().values().get("sandbox").asString());
        assertEquals("workspaceWrite", frozen.nativeConfig().values().get("sandboxPolicy").get("type").asString());
    }

    @Test void capabilityRefreshDoesNotChangeFrozenNativeConfig() {
        snapshot("READY", "m1", MODELS);
        var receipt = commands.submit(actor, session, "cfg-refresh", new SubmitTaskRequest("hello", List.of(), choice("native-default", "on-request")));
        var before = new TaskRepository(jdbc).frozenExecution(actor, receipt.taskId());
        // Directory refresh: new revision, new default, different native name for the same id.
        snapshot("READY", "m2", "[{\"id\":\"m1\",\"nativeModel\":\"gpt-5-codex-2026\",\"name\":\"GPT-5 Codex\"},{\"id\":\"m2\",\"nativeModel\":\"gpt-5-mini\",\"name\":\"GPT-5 mini\"}]");
        var after = new TaskRepository(jdbc).frozenExecution(actor, receipt.taskId());
        assertEquals(before.templateId(), after.templateId());
        assertEquals(before.templateMappingVersion(), after.templateMappingVersion());
        assertEquals(before.nativeConfig().values(), after.nativeConfig().values(),
            "task A's frozen native config must not follow draft B's directory refresh");
        assertEquals("1", after.capabilityRevision());
    }

    @Test void sameKeyReplayReturnsTheOriginalFrozenNativeConfig() {
        snapshot("READY", "m1", MODELS);
        var request = new SubmitTaskRequest("hello", List.of(), choice("m1", "on-request"));
        var receipt = commands.submit(actor, session, "cfg-replay", request);
        var original = new TaskRepository(jdbc).frozenExecution(actor, receipt.taskId());
        var replayed = commands.submit(actor, session, "cfg-replay", request);
        assertEquals(receipt.taskId(), replayed.taskId());
        var again = new TaskRepository(jdbc).frozenExecution(actor, replayed.taskId());
        assertEquals(original.nativeConfig().values(), again.nativeConfig().values());
        assertEquals(1, jdbc.queryForObject("select count(*) from tasks where actor_id=?", Integer.class, actor));
    }

    static String required(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank()) throw new IllegalStateException("Required integration configuration missing: " + key);
        return value;
    }
}
