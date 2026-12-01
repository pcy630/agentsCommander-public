package dev.agentsmaster.runner;

import dev.agentsmaster.persistence.release.ReleaseSchemaGate;
import dev.agentsmaster.persistence.release.SchemaReady;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

/**
 * F9.1 RED: a pre-V15 schema is refused by the read-only gate without any relation change; explicit
 * migration from V3 to the release head preserves existing identity; tampered checksums and rejected subcommands fail the CLI
 * contract; the normal startup path declares no Flyway auto-migration bean.
 */
class ReleaseMigrationIT {
    private static final int RELEASE_SCHEMA_HEAD = releaseSchemaHead();
    private static final String RELEASE_TARGET = Integer.toString(RELEASE_SCHEMA_HEAD);

    private static int releaseSchemaHead() {
        try (var contract = Objects.requireNonNull(
                ReleaseMigrationIT.class.getResourceAsStream("/contracts/release-contract.json"),
                "missing release-contract.json on the test classpath")) {
            var head = JsonMapper.builder().build().readTree(contract).required("expectedSchemaVersion");
            if (!head.isInt() || head.intValue() < 1) {
                throw new IllegalStateException("expectedSchemaVersion must be a positive integer");
            }
            return head.intValue();
        } catch (IOException failure) {
            throw new UncheckedIOException("could not read release-contract.json", failure);
        }
    }

    static String url, user, password;
    static JdbcTemplate admin;
    static final List<String> schemas = new ArrayList<>();
    @BeforeAll static void database() {
        url = required("AGENTSMASTER_TEST_JDBC_URL");
        user = required("AGENTSMASTER_TEST_JDBC_USER");
        password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        assertEquals("180006", admin.queryForObject("show server_version_num", String.class));
    }
    @AfterAll static void cleanup() { for (String schema : schemas) admin.execute("drop schema " + schema + " cascade"); }

    private static String createSchema(String prefix) {
        String name = prefix + "_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + name);
        schemas.add(name);
        return name;
    }
    private static JdbcTemplate connect(String schema) {
        return new JdbcTemplate(new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema, user, password));
    }
    private static Flyway flyway(JdbcTemplate jdbc, String schema, String target) {
        var configuration = Flyway.configure().dataSource(jdbc.getDataSource()).schemas(schema).defaultSchema(schema);
        if (target != null) configuration = configuration.target(MigrationVersion.fromVersion(target));
        return configuration.load();
    }
    private static int currentVersion(JdbcTemplate jdbc, String schema) {
        Integer version = jdbc.queryForObject("select max(cast(version as integer)) from \"" + schema + "\".flyway_schema_history where success and version is not null", Integer.class);
        return version == null ? 0 : version;
    }
    private static List<String> relations(JdbcTemplate jdbc, String schema) {
        return jdbc.queryForList("select relname from pg_class where relnamespace = ?::regnamespace order by 1", String.class, schema);
    }
    @org.junit.jupiter.api.io.TempDir Path configDirectory;

    private Path configFile(String schema) throws Exception {
        Path path = Files.createTempFile(configDirectory, "f9-db-", ".properties");
        Files.writeString(path, "url=" + url + "\nusername=" + user + "\npassword=" + password + "\nschema=" + schema + "\n", StandardCharsets.UTF_8);
        return path;
    }
    private record Cli(int exit, String stdout, String stderr) {}
    private static List<String> command(String... args) {
        boolean windows = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win");
        var command = new ArrayList<String>();
        command.add(Path.of(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java").toString());
        command.add("-cp");
        command.add(System.getProperty("java.class.path"));
        command.add("dev.agentsmaster.runner.RunnerApplication");
        command.addAll(List.of(args));
        return command;
    }
    private static Cli cli(String... args) throws Exception {
        var process = new ProcessBuilder(command(args)).start();
        process.getOutputStream().close();
        byte[] out = process.getInputStream().readAllBytes();
        byte[] err = process.getErrorStream().readAllBytes();
        int exit = process.waitFor();
        return new Cli(exit, new String(out, StandardCharsets.UTF_8), new String(err, StandardCharsets.UTF_8));
    }
    @Test void startupGateRefusesV9WithoutTouchingRelations() {
        String schema = createSchema("f9gate_v9");
        var jdbc = connect(schema);
        flyway(jdbc, schema, "9").migrate();
        var before = relations(jdbc, schema);
        var failure = assertThrows(IllegalStateException.class, () -> ReleaseSchemaGate.verify(jdbc.getDataSource(), 15));
        assertTrue(failure.getMessage().contains("schema_version_mismatch"), failure.getMessage());
        assertEquals(before, relations(jdbc, schema), "a refused gate must not change the relation set");
        assertEquals(9, currentVersion(jdbc, schema), "a refused gate must not migrate the schema");
    }

    @Test void explicitMigratePreservesNativeSessionTaskAndEventRows() throws Exception {
        String schema = createSchema("f9mig_v3");
        var jdbc = connect(schema);
        flyway(jdbc, schema, "3").migrate();
        seedIdentity(jdbc);
        var before = identity(jdbc);
        var process = cli("--migrate", "migrate", "--db-config", configFile(schema).toString(), "--expected-from", "3", "--expected-to", RELEASE_TARGET);
        assertEquals(0, process.exit(), process.stderr());
        assertTrue(process.stdout().contains("MIGRATION_MIGRATE_OK schema=" + schema + " from=3 to=" + RELEASE_TARGET), process.stdout());
        assertEquals(RELEASE_SCHEMA_HEAD, currentVersion(jdbc, schema), "explicit migrate must reach the release head");
        assertEquals(before, identity(jdbc), "existing native session, task and event rows must survive migration");
    }

    @Test void validateDryRunsTheForwardPathWithoutWritingAnything() throws Exception {
        String schema = createSchema("f9dryrun");
        var jdbc = connect(schema);
        flyway(jdbc, schema, "3").migrate();
        var before = relations(jdbc, schema);
        var process = cli("--migrate", "validate", "--db-config", configFile(schema).toString(), "--expected-from", "3", "--expected-to", RELEASE_TARGET);
        assertEquals(0, process.exit(), process.stderr());
        assertTrue(process.stdout().contains("MIGRATION_VALIDATE_OK schema=" + schema + " version=3"), process.stdout());
        assertEquals(3, currentVersion(jdbc, schema), "a forward-path dry run must not migrate");
        assertEquals(before, relations(jdbc, schema), "a forward-path dry run must not change the relation set");

        // A start version the schema is not at must be refused even though the target is reachable.
        var intermediate = cli("--migrate", "validate", "--db-config", configFile(schema).toString(), "--expected-from", "9", "--expected-to", RELEASE_TARGET);
        assertNotEquals(0, intermediate.exit(), "an intermediate --expected-from must be refused");
        assertTrue(intermediate.stderr().contains("schema_version_mismatch"), intermediate.stderr());
        assertEquals(3, currentVersion(jdbc, schema), "a refused dry run must not migrate");

        // The dry run still validates the applied checksums: a tampered history must refuse.
        jdbc.update("update \"" + schema + "\".flyway_schema_history set checksum = checksum + 1 where version = '1'");
        var tampered = cli("--migrate", "validate", "--db-config", configFile(schema).toString(), "--expected-from", "3", "--expected-to", RELEASE_TARGET);
        assertNotEquals(0, tampered.exit(), "a dry run must refuse a tampered checksum");
        assertTrue(tampered.stderr().toLowerCase(Locale.ROOT).contains("checksum"), tampered.stderr());
        assertEquals(3, currentVersion(jdbc, schema), "a refused dry run must never repair");
    }

    @Test void tamperedChecksumRefusesValidateAndMigrate() throws Exception {
        String schema = createSchema("f9checksum");
        var jdbc = connect(schema);
        flyway(jdbc, schema, null).migrate();
        jdbc.update("update \"" + schema + "\".flyway_schema_history set checksum = checksum + 1 where version = '1'");
        Path config = configFile(schema);
        var validate = cli("--migrate", "validate", "--db-config", config.toString(), "--expected-to", RELEASE_TARGET);
        assertNotEquals(0, validate.exit(), "validate must refuse a tampered checksum");
        assertTrue(validate.stderr().toLowerCase(Locale.ROOT).contains("checksum"), validate.stderr());
        var migrate = cli("--migrate", "migrate", "--db-config", config.toString(), "--expected-from", "3", "--expected-to", RELEASE_TARGET);
        assertNotEquals(0, migrate.exit(), "migrate must refuse a tampered checksum");
        assertTrue(migrate.stderr().toLowerCase(Locale.ROOT).contains("checksum"), migrate.stderr());
        assertEquals(RELEASE_SCHEMA_HEAD, currentVersion(jdbc, schema), "a refused checksum must never repair or migrate");
    }

    @Test void repairAndCleanSubcommandsAreRejected() throws Exception {
        String schema = createSchema("f9reject");
        Path config = configFile(schema);
        for (String rejected : List.of("repair", "clean")) {
            var process = cli("--migrate", rejected, "--db-config", config.toString(), "--expected-from", "3", "--expected-to", RELEASE_TARGET);
            assertNotEquals(0, process.exit(), rejected + " must be rejected");
            assertTrue(process.stderr().contains(rejected), process.stderr());
        }
    }
    /**
     * T1.1 retired the second application: the runner entry must declare no beans at all, so no
     * startup path here can own a schema gate or a Flyway migration. The gate and the "no Flyway bean"
     * assertion moved to the single application's {@code SingleApplicationAssemblyTest}.
     */
    @Test void runnerEntryDeclaresNoBeansAndNoMigration() {
        var methods = Arrays.stream(RunnerApplication.class.getDeclaredMethods()).toList();
        assertTrue(methods.stream().noneMatch(method -> method.isAnnotationPresent(Bean.class)), "the runner is a maintenance CLI, not an application");
        assertTrue(methods.stream().noneMatch(method -> method.getReturnType().equals(Flyway.class) || method.getReturnType().equals(SchemaReady.class)));
    }

    /**
     * A14/D06-A: the two operator commands the console rewrite replaced are gone, not aliased.
     *
     * <p>The jar is the reviewed maintenance entry, so an unknown option is refused before any database is
     * opened: exit 2, no registration output, and the classes that used to implement those commands are no
     * longer on the classpath. Keeping them reachable would keep an old write path alive behind a flag.
     */
    @Test void retiredMaintenanceEntrypointsAreUnavailable() throws Exception {
        for (String retired : List.of("--operator-login", "--register-agent")) {
            var process = cli(retired, "00000000-0000-0000-0000-000000000000");
            assertEquals(2, process.exit(), retired + " must be refused as an unknown option: " + process.stderr());
            assertTrue(process.stderr().contains("expected --migrate or --import-archive"), process.stderr());
            assertFalse(process.stderr().contains("AGENT_REGISTRATION_OK"), process.stderr());
        }
        assertThrows(ClassNotFoundException.class,
            () -> Class.forName("dev.agentsmaster.runner.AgentRegistrationMaintenance"));
        assertThrows(ClassNotFoundException.class,
            () -> Class.forName("dev.agentsmaster.runner.CodexLoginMaintenance"));
    }

    /**
     * A pre-V12 Codex deployment upgrades in place: the historical identity and runtime state are
     * preserved exactly, and its tasks stay honestly legacy (V15 never back-fills history).
     */
    @Test void explicitMigrateFromSchema10PreservesLegacyCodexIdentityAndState() throws Exception {
        String schema = createSchema("f9mig_v10");
        var jdbc = connect(schema);
        flyway(jdbc, schema, "10").migrate();
        seedIdentity(jdbc, "codex-0.162.1");
        var before = identity(jdbc);
        var process = cli("--migrate", "migrate", "--db-config", configFile(schema).toString(), "--expected-from", "10", "--expected-to", RELEASE_TARGET);
        assertEquals(0, process.exit(), process.stderr());
        assertTrue(process.stdout().contains("MIGRATION_MIGRATE_OK schema=" + schema + " from=10 to=" + RELEASE_TARGET), process.stdout());
        assertEquals(RELEASE_SCHEMA_HEAD, currentVersion(jdbc, schema), "explicit migrate must reach the release head");
        assertEquals("codex-0.162.1", jdbc.queryForObject("select template_id from agents where agent_id='55555555-5555-5555-5555-555555555555'", String.class),
            "the existing production Codex identity must survive");
        assertEquals(before, identity(jdbc), "existing native session, task and event rows must survive 10->15");
        assertEquals(Boolean.TRUE, jdbc.queryForObject("select execution_legacy from tasks where task_id='77777777-7777-7777-7777-777777777777'", Boolean.class),
            "history must stay legacy: V15 never back-fills it");
        assertNull(jdbc.queryForObject("select execution_template_id from tasks where task_id='77777777-7777-7777-7777-777777777777'", String.class),
            "a legacy task keeps a null execution_template_id");
    }

    /**
     * A V13 Codex task frozen through V12's six columns is re-attributed by V15 through the lossless
     * mapping, and the V14/V15 objects (probe leases table, turn-identity columns) appear exactly once.
     */
    @Test void explicitMigrateFromSchema13BackfillsCodexFrozenConfig() throws Exception {
        String schema = createSchema("f9mig_v13");
        var jdbc = connect(schema);
        flyway(jdbc, schema, "13").migrate();
        seedIdentity(jdbc, "codex-0.162.1");
        jdbc.execute("""
            update tasks set
                execution_requested_model_id = 'gpt-5.2-codex',
                execution_resolved_model = 'gpt-5.2-codex',
                execution_approval_mode = 'on-request',
                execution_native_approval_policy = 'on-request',
                execution_native_sandbox = 'workspace-write',
                execution_capability_revision = 'rev-1',
                execution_legacy = false
            where task_id = '77777777-7777-7777-7777-777777777777'
            """);
        var before = identity(jdbc);
        var process = cli("--migrate", "migrate", "--db-config", configFile(schema).toString(), "--expected-from", "13", "--expected-to", RELEASE_TARGET);
        assertEquals(0, process.exit(), process.stderr());
        assertTrue(process.stdout().contains("MIGRATION_MIGRATE_OK schema=" + schema + " from=13 to=" + RELEASE_TARGET), process.stdout());
        assertEquals(RELEASE_SCHEMA_HEAD, currentVersion(jdbc, schema), "explicit migrate must reach the release head");
        assertEquals(before, identity(jdbc), "existing native session, task and event rows must survive 13->15");

        Map<String, Object> task = jdbc.queryForMap("select execution_template_id, execution_template_mapping_version, execution_legacy from tasks where task_id='77777777-7777-7777-7777-777777777777'");
        assertEquals("codex-0.162.1", task.get("execution_template_id"), "V15 re-attributes pre-V15 non-legacy tasks to codex-0.162.1");
        assertEquals(1, ((Number) task.get("execution_template_mapping_version")).intValue());
        assertEquals(Boolean.FALSE, task.get("execution_legacy"));

        String values = "execution_native_config->'values'";
        assertEquals("gpt-5.2-codex", jdbc.queryForObject("select " + values + "->>'model' from tasks where task_id='77777777-7777-7777-7777-777777777777'", String.class));
        assertEquals("on-request", jdbc.queryForObject("select " + values + "->>'approvalPolicy' from tasks where task_id='77777777-7777-7777-7777-777777777777'", String.class));
        assertEquals("workspace-write", jdbc.queryForObject("select " + values + "->>'sandbox' from tasks where task_id='77777777-7777-7777-7777-777777777777'", String.class));
        assertEquals("workspaceWrite", jdbc.queryForObject("select " + values + "->'sandboxPolicy'->>'type' from tasks where task_id='77777777-7777-7777-7777-777777777777'", String.class));

        assertNotNull(jdbc.queryForObject("select to_regclass(format('%I.agent_probe_runtime_leases', ?))", String.class, schema),
            "V14 must create the probe runtime lease table");
        assertEquals(1, jdbc.queryForObject("select count(*) from information_schema.columns where table_schema=? and table_name='pending_requests' and column_name='turn_correlation_id'", Integer.class, schema),
            "V15 must add pending_requests.turn_correlation_id");
        assertEquals(1, jdbc.queryForObject("select count(*) from information_schema.columns where table_schema=? and table_name='dispatch_attempts' and column_name='turn_identity_origin'", Integer.class, schema),
            "V15 must add dispatch_attempts.turn_identity_origin");
        assertEquals(1, jdbc.queryForObject("select count(*) from information_schema.columns where table_schema=? and table_name='agent_capabilities' and column_name='verified_models'", Integer.class, schema),
            "V17 must add agent_capabilities.verified_models");
        assertEquals(1, jdbc.queryForObject("select count(*) from information_schema.columns where table_schema=? and table_name='agent_operations' and column_name='requested_model_id'", Integer.class, schema),
            "V17 must add agent_operations.requested_model_id");
        assertNotNull(jdbc.queryForObject("select to_regclass(format('%I.runtime_configuration_sources', ?))", String.class, schema),
            "V17 must reserve the T4 controlled configuration source registry");
        assertNotNull(jdbc.queryForObject("select to_regclass(format('%I.runtime_catalog_revisions', ?))", String.class, schema),
            "V17 must reserve the T4 configuration catalog revision table");
        assertNotNull(jdbc.queryForObject("select to_regclass(format('%I.runtime_catalog_availability', ?))", String.class, schema),
            "V17 must reserve the T4 runtime/epoch availability table");
    }

    /**
     * V17's conservative legacy backfill: a pre-V17 READY row keeps its measured catalog facts but is
     * demoted to "insufficient evidence, re-verify" — no legacy row may be promoted to VERIFIED, and a
     * per-model proof list is never invented.
     */
    @Test void v17BackfillsLegacyCapabilityEvidenceConservatively() throws Exception {
        String schema = createSchema("f9mig_cap15");
        var jdbc = connect(schema);
        flyway(jdbc, schema, "15").migrate();
        seedIdentity(jdbc, "codex-0.162.1");
        jdbc.execute("""
            insert into agent_capabilities(actor_id,agent_id,workspace_copy_id,state_namespace_id,template_id,revision,status,observed_at,
                installation_status,authentication_status,adapter_status,models,default_model_id,approval_modes,supports_tools,supports_attachments,supports_resume,updated_at)
            values ('22222222-2222-2222-2222-222222222222','55555555-5555-5555-5555-555555555555',
                '33333333-3333-3333-3333-333333333333','44444444-4444-4444-4444-444444444444','codex-0.162.1',3,'READY',now(),
                'READY','READY','READY','[{"id":"gpt-6.1-sol","nativeModel":"gpt-6.1-sol","name":"GPT-6.1 Sol"}]'::jsonb,
                'gpt-6.1-sol','["on-request","read-only","full-access"]'::jsonb,true,true,true,now())
            """);
        var process = cli("--migrate", "migrate", "--db-config", configFile(schema).toString(), "--expected-from", "15", "--expected-to", RELEASE_TARGET);
        assertEquals(0, process.exit(), process.stderr());
        assertTrue(process.stdout().contains("from=15 to=" + RELEASE_TARGET), process.stdout());

        var row = jdbc.queryForMap("""
            select status,catalog_status,default_resolution,connection_status,reason_code,verified_models::text as verified_models
            from agent_capabilities""");
        assertEquals("UNKNOWN", row.get("status"), "legacy READY evidence must not stay sendable without a per-model proof");
        assertEquals("READY", row.get("catalog_status"), "the measured catalog facts are kept instead of discarded");
        assertEquals("RESOLVED", row.get("default_resolution"));
        assertEquals("UNKNOWN", row.get("connection_status"), "no legacy row may be promoted to VERIFIED");
        assertEquals("reverify_required", row.get("reason_code"));
        assertEquals("[]", row.get("verified_models"), "V17 never invents a per-model connection proof");
    }

    /**
     * A production-shaped upgrade: a database already at V32 gets V33 lifecycle and V34 order repair,
     * with no conversation rewritten or lost.
     */
    @Test void schema32BackfillsConversationLifecycleToV34() throws Exception {
        String schema = createSchema("f9mig_v32_lifecycle");
        var jdbc = connect(schema);
        flyway(jdbc, schema, "32").migrate();
        jdbc.execute("""
            insert into project(project_id,name,canonical_directory,default_provider_id)
            values ('aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa','before-v33','/srv/before-v33','codex');
            insert into conversation(conversation_id,project_id,provider_id,title,created_at,updated_at)
            values ('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb','aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa','codex',
                'kept chat','2026-10-01T01:02:03Z','2026-10-02T04:05:06Z');
            """);

        var process = cli("--migrate", "migrate", "--db-config", configFile(schema).toString(),
            "--expected-from", "32", "--expected-to", RELEASE_TARGET);
        assertEquals(0, process.exit(), process.stderr());
        assertTrue(process.stdout().contains("MIGRATION_MIGRATE_OK schema=" + schema + " from=32 to=" + RELEASE_TARGET),
            process.stdout());
        assertEquals(RELEASE_SCHEMA_HEAD, currentVersion(jdbc, schema), "V32 must forward-migrate to the release head");
        for (String version : List.of("33", "34"))
            assertEquals(1, jdbc.queryForObject("select count(*) from \"" + schema
                + "\".flyway_schema_history where version='" + version + "'", Integer.class),
                "V" + version + " must appear exactly once");
        assertEquals(1, jdbc.queryForObject("select count(*) from conversation", Integer.class),
            "the existing conversation must survive");
        assertEquals(0, jdbc.queryForObject("select count(*) from conversation where last_used_at is null",
            Integer.class), "every historical row gets a last_used_at");
        assertEquals(Boolean.TRUE, jdbc.queryForObject(
            "select last_used_at = created_at from conversation where conversation_id="
                + "'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb'", Boolean.class),
            "a conversation with no accepted message falls back to its creation time");
        assertEquals(0, jdbc.queryForObject("select count(*) from conversation where deleted_at is not null",
            Integer.class), "the upgrade does not trash existing conversations");
        assertEquals(2, jdbc.queryForObject("select count(*) from pg_indexes where schemaname=? "
            + "and indexname in ('conversation_project_recent','conversation_project_trash')",
            Integer.class, schema), "both lifecycle indexes exist");
    }

    /**
     * The historical ordering repair: a click-polluted last_used_at is replaced by the latest accepted
     * user message, while a conversation with no message keeps its creation time.
     */
    @Test void schema33RepairsConversationOrderToV34() throws Exception {
        String schema = createSchema("f9mig_v33_order");
        var jdbc = connect(schema);
        flyway(jdbc, schema, "33").migrate();
        jdbc.execute("""
            insert into project(project_id,name,canonical_directory,default_provider_id)
            values ('cccccccc-cccc-4ccc-8ccc-cccccccccccc','order-project','/srv/order','codex');
            insert into conversation(conversation_id,project_id,provider_id,title,created_at,updated_at,last_used_at)
            values
              ('dddddddd-dddd-4ddd-8ddd-dddddddddddd','cccccccc-cccc-4ccc-8ccc-cccccccccccc','codex','has run',
               '2026-10-01T01:00:00Z','2026-10-01T01:00:00Z','2026-10-20T00:00:00Z'),
              ('eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee','cccccccc-cccc-4ccc-8ccc-cccccccccccc','codex','no run',
               '2026-10-02T02:00:00Z','2026-10-02T02:00:00Z','2026-10-20T00:00:00Z'),
              ('abababab-abab-4bab-8bab-abababababab','cccccccc-cccc-4ccc-8ccc-cccccccccccc','codex','message only',
               '2026-10-04T04:00:00Z','2026-10-04T04:00:00Z','2026-10-20T00:00:00Z');
            insert into message(message_id,conversation_id,run_id,role,body,ordinal,created_at)
            values ('ffffffff-ffff-4fff-8fff-ffffffffffff','dddddddd-dddd-4ddd-8ddd-dddddddddddd',null,'user',
                    'accepted message',1,'2026-10-03T03:00:00Z'),
                   ('acacacac-acac-4cac-8cac-acacacacacac','abababab-abab-4bab-8bab-abababababab',null,'user',
                    'legacy imported message',1,'2026-10-06T06:00:00Z');
            insert into task_run(run_id,project_id,conversation_id,admission_seq,idempotency_key,user_text,
                                 frozen_selection,state,unit_name,created_at)
            values ('adadadad-adad-4dad-8dad-adadadadadad','cccccccc-cccc-4ccc-8ccc-cccccccccccc',
                    'dddddddd-dddd-4ddd-8ddd-dddddddddddd',1,'v33-accepted','accepted message','{}'::jsonb,
                    'QUEUED','v33-accepted','2026-10-03T03:00:00Z');
            """);

        var process = cli("--migrate", "migrate", "--db-config", configFile(schema).toString(),
            "--expected-from", "33", "--expected-to", RELEASE_TARGET);
        assertEquals(0, process.exit(), process.stderr());
        assertTrue(process.stdout().contains("MIGRATION_MIGRATE_OK schema=" + schema + " from=33 to=" + RELEASE_TARGET),
            process.stdout());
        assertEquals(RELEASE_SCHEMA_HEAD, currentVersion(jdbc, schema));
        assertEquals(1, jdbc.queryForObject("select count(*) from \"" + schema
            + "\".flyway_schema_history where version='34'", Integer.class));
        assertEquals("2026-10-03T03:00:00Z", jdbc.queryForObject(
            "select to_char(last_used_at at time zone 'UTC','YYYY-MM-DD\"T\"HH24:MI:SS\"Z\"') "
                + "from conversation where conversation_id='dddddddd-dddd-4ddd-8ddd-dddddddddddd'",
            String.class), "the accepted task_run time replaces the click time");
        assertEquals("2026-10-02T02:00:00Z", jdbc.queryForObject(
            "select to_char(last_used_at at time zone 'UTC','YYYY-MM-DD\"T\"HH24:MI:SS\"Z\"') "
                + "from conversation where conversation_id='eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee'",
            String.class), "an empty conversation keeps its creation time");
        assertEquals("2026-10-04T04:00:00Z", jdbc.queryForObject(
            "select to_char(last_used_at at time zone 'UTC','YYYY-MM-DD\"T\"HH24:MI:SS\"Z\"') "
                + "from conversation where conversation_id='abababab-abab-4bab-8bab-abababababab'",
            String.class), "a legacy message without an admission receipt is not used as the order source");
    }

    /** Once at the release head the maintenance verbs are repeatable no-ops: no version change, no relation change. */
    @Test void validateAndMigrateAtReleaseHeadAreRepeatableNoops() throws Exception {
        String schema = createSchema("f9noop_v27");
        var jdbc = connect(schema);
        flyway(jdbc, schema, null).migrate();
        Path config = configFile(schema);
        var before = relations(jdbc, schema);

        var validate = cli("--migrate", "validate", "--db-config", config.toString(), "--expected-from", RELEASE_TARGET, "--expected-to", RELEASE_TARGET);
        assertEquals(0, validate.exit(), validate.stderr());
        assertTrue(validate.stdout().contains("MIGRATION_VALIDATE_OK schema=" + schema + " version=" + RELEASE_TARGET), validate.stdout());

        var migrate = cli("--migrate", "migrate", "--db-config", config.toString(), "--expected-from", RELEASE_TARGET, "--expected-to", RELEASE_TARGET);
        assertEquals(0, migrate.exit(), migrate.stderr());
        assertTrue(migrate.stdout().contains("MIGRATION_MIGRATE_OK schema=" + schema + " from=" + RELEASE_TARGET + " to=" + RELEASE_TARGET), migrate.stdout());

        assertEquals(RELEASE_SCHEMA_HEAD, currentVersion(jdbc, schema), "a repeatable maintenance run must not change the version");
        assertEquals(before, relations(jdbc, schema), "a repeatable maintenance run must not change the relation set");
    }

    private static void seedIdentity(JdbcTemplate jdbc) { seedIdentity(jdbc, "legacy"); }
    private static void seedIdentity(JdbcTemplate jdbc, String templateId) {
        jdbc.execute(("""
            insert into workspaces(workspace_id,actor_id,name) values ('11111111-1111-1111-1111-111111111111','22222222-2222-2222-2222-222222222222','legacy');
            insert into workspace_copies(workspace_copy_id,workspace_id,actor_id,registered_path) values ('33333333-3333-3333-3333-333333333333','11111111-1111-1111-1111-111111111111','22222222-2222-2222-2222-222222222222','/srv/legacy');
            insert into state_namespaces(state_namespace_id,actor_id) values ('44444444-4444-4444-4444-444444444444','22222222-2222-2222-2222-222222222222');
            insert into agents(agent_id,actor_id,state_namespace_id,template_id) values ('55555555-5555-5555-5555-555555555555','22222222-2222-2222-2222-222222222222','44444444-4444-4444-4444-444444444444','%s');
            insert into sessions(session_id,actor_id,agent_id,workspace_copy_id,state_namespace_id,native_session_id) values ('66666666-6666-6666-6666-666666666666','22222222-2222-2222-2222-222222222222','55555555-5555-5555-5555-555555555555','33333333-3333-3333-3333-333333333333','44444444-4444-4444-4444-444444444444','native-session-legacy');
            insert into tasks(task_id,actor_id,session_id,workspace_copy_id,state_namespace_id,text,state,runtime_epoch) values ('77777777-7777-7777-7777-777777777777','22222222-2222-2222-2222-222222222222','66666666-6666-6666-6666-666666666666','33333333-3333-3333-3333-333333333333','44444444-4444-4444-4444-444444444444','legacy task','running',7);
            insert into commands(command_id,actor_id,operation,idempotency_key,payload_hash,payload,task_id) values ('88888888-8888-8888-8888-888888888888','22222222-2222-2222-2222-222222222222','submit','legacy-key',repeat('a',64),'{}'::jsonb,'77777777-7777-7777-7777-777777777777');
            insert into events(seq,event_id,actor_id,session_id,task_id,type,occurred_at,schema_version,source_type,payload) values (1,'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa','22222222-2222-2222-2222-222222222222','66666666-6666-6666-6666-666666666666','77777777-7777-7777-7777-777777777777','task.queued',now(),1,'domain','{}'::jsonb);
            update event_clock set last_seq=1 where singleton=true;
            """).formatted(templateId));
    }
    private static Map<String, Object> identity(JdbcTemplate jdbc) {
        var result = new LinkedHashMap<String, Object>();
        result.put("sessionId", jdbc.queryForObject("select session_id::text from sessions where session_id='66666666-6666-6666-6666-666666666666'", String.class));
        result.put("nativeSessionId", jdbc.queryForObject("select native_session_id from sessions where session_id='66666666-6666-6666-6666-666666666666'", String.class));
        result.put("taskState", jdbc.queryForObject("select state from tasks where task_id='77777777-7777-7777-7777-777777777777'", String.class));
        result.put("runtimeEpoch", jdbc.queryForObject("select runtime_epoch from tasks where task_id='77777777-7777-7777-7777-777777777777'", Long.class));
        result.put("events", jdbc.queryForObject("select count(*) from events", Integer.class));
        return result;
    }
    private static String required(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank()) throw new IllegalStateException("Required integration configuration missing: " + key);
        return value;
    }
}
