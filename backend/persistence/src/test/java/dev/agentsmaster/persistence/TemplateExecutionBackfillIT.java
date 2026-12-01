package dev.agentsmaster.persistence;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import javax.sql.DataSource;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

/**
 * V15's lossless backfill: a task frozen before the template columns existed (V12's six-column shape,
 * non-legacy) gains its codex-v1 native config rebuilt from exactly those frozen columns, the old
 * columns stay byte-identical, and legacy rows stay legacy/null. History is never back-filled from a
 * current directory default. Requires real PostgreSQL 18.
 */
class TemplateExecutionBackfillIT {
    static JdbcTemplate jdbc;
    static JdbcTemplate admin;
    static DataSource dataSource;
    static String schema;

    @BeforeAll static void database() {
        String url = required("AGENTSMASTER_TEST_JDBC_URL");
        var source = new DriverManagerDataSource(url, required("AGENTSMASTER_TEST_JDBC_USER"), required("AGENTSMASTER_TEST_JDBC_PASSWORD"));
        admin = new JdbcTemplate(source);
        int version = Integer.parseInt(admin.queryForObject("show server_version_num", String.class));
        assertTrue(version >= 180000 && version < 190000, "Integration tests require PostgreSQL 18.x");
        schema = "backfill_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + schema);
        String separator = url.contains("?") ? "&" : "?";
        dataSource = new DriverManagerDataSource(url + separator + "currentSchema=" + schema,
            required("AGENTSMASTER_TEST_JDBC_USER"), required("AGENTSMASTER_TEST_JDBC_PASSWORD"));
        jdbc = new JdbcTemplate(dataSource);
        migrateTo("14");
    }

    @AfterAll static void cleanOwnSchema() {
        if (schema != null) admin.execute("drop schema " + schema + " cascade");
    }

    private static void migrateTo(String target) {
        var configure = Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema);
        if (target == null) configure.load().migrate();
        else configure.target(target).load().migrate();
    }

    @Test void preV15NonLegacyRowsAreBackfilledLosslesslyAndLegacyRowsStayLegacy() {
        UUID actor = UUID.randomUUID(), workspace = UUID.randomUUID(), copy = UUID.randomUUID(),
            namespace = UUID.randomUUID(), agent = UUID.randomUUID(), session = UUID.randomUUID(),
            modernTask = UUID.randomUUID(), legacyTask = UUID.randomUUID();
        jdbc.update("insert into workspaces(workspace_id,actor_id,name) values (?,?,?)", workspace, actor, "Test");
        jdbc.update("insert into workspace_copies(workspace_copy_id,workspace_id,actor_id,registered_path) values (?,?,?,?)", copy, workspace, actor, "/test/" + copy);
        jdbc.update("insert into state_namespaces(state_namespace_id,actor_id) values (?,?)", namespace, actor);
        jdbc.update("insert into agents(agent_id,actor_id,state_namespace_id,template_id) values (?,?,?,'codex-0.162.1')", agent, actor, namespace);
        jdbc.update("insert into sessions(session_id,actor_id,agent_id,workspace_copy_id,state_namespace_id) values (?,?,?,?,?)", session, actor, agent, copy, namespace);
        // A V12-era non-legacy task: six frozen columns, no template attribution.
        jdbc.update("""
            insert into tasks(task_id,actor_id,session_id,workspace_copy_id,state_namespace_id,text,may_write,attachment_manifest,
                execution_requested_model_id,execution_resolved_model,execution_approval_mode,execution_native_approval_policy,
                execution_native_sandbox,execution_capability_revision,execution_legacy)
            values (?,?,?,?,?,?,true,'[]'::jsonb,'m2','gpt-5-mini','on-request','on-request','workspace-write','7',false)""",
            modernTask, actor, session, copy, namespace, "modern frozen");
        // A pre-V10 legacy task: no execution columns at all.
        jdbc.update("insert into tasks(task_id,actor_id,session_id,workspace_copy_id,state_namespace_id,text,may_write,attachment_manifest) values (?,?,?,?,?,?,true,'[]'::jsonb)",
            legacyTask, actor, session, copy, namespace, "legacy");

        migrateTo(null); // apply V15

        Map<String, Object> modern = jdbc.queryForMap("""
            select execution_template_id,execution_template_mapping_version,execution_native_config::text cfg,
                   execution_native_approval_policy,execution_native_sandbox,execution_legacy
            from tasks where task_id=?""", modernTask);
        assertEquals("codex-0.162.1", modern.get("execution_template_id"));
        assertEquals(1, ((Number) modern.get("execution_template_mapping_version")).intValue());
        assertFalse((Boolean) modern.get("execution_legacy"));
        assertEquals("on-request", modern.get("execution_native_approval_policy"), "old columns are preserved, not migrated away");
        assertEquals("workspace-write", modern.get("execution_native_sandbox"));
        var cfg = new tools.jackson.databind.json.JsonMapper().readTree((String) modern.get("cfg"));
        assertEquals("codex-0.162.1", cfg.path("templateId").asString());
        assertEquals(1, cfg.path("mappingVersion").asInt());
        assertEquals("gpt-5-mini", cfg.path("values").path("model").asString());
        assertEquals("on-request", cfg.path("values").path("approvalPolicy").asString());
        assertEquals("workspace-write", cfg.path("values").path("sandbox").asString());
        assertEquals("workspaceWrite", cfg.path("values").path("sandboxPolicy").path("type").asString());

        Map<String, Object> legacy = jdbc.queryForMap(
            "select execution_template_id,execution_native_config,execution_legacy from tasks where task_id=?", legacyTask);
        assertNull(legacy.get("execution_template_id"), "a legacy row is never back-filled");
        assertNull(legacy.get("execution_native_config"));
        assertTrue((Boolean) legacy.get("execution_legacy"));

        // The new completeness constraint holds for the backfilled row and refuses a non-legacy row
        // that lacks template attribution.
        var frozen = new TaskRepository(jdbc).frozenExecution(actor, modernTask);
        assertEquals("codex-0.162.1", frozen.templateId());
        assertNotNull(frozen.nativeConfig());
        assertEquals("gpt-5-mini", frozen.nativeConfig().values().get("model").asString());
        assertThrows(Exception.class, () -> jdbc.update("""
            insert into tasks(task_id,actor_id,session_id,workspace_copy_id,state_namespace_id,text,may_write,attachment_manifest,
                execution_requested_model_id,execution_resolved_model,execution_approval_mode,execution_native_approval_policy,
                execution_native_sandbox,execution_capability_revision,execution_legacy)
            values (?,?,?,?,?,?,true,'[]'::jsonb,'m1','gpt-5-codex','read-only','never','read-only','8',false)""",
            UUID.randomUUID(), actor, session, copy, namespace, "incomplete post-V15"));
    }

    static String required(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank()) throw new IllegalStateException("Required integration configuration missing: " + key);
        return value;
    }
}
