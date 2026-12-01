package dev.agentsmaster.persistence;

import java.util.*;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * V10 must extend both a V3 and a V9 database without touching existing identity,
 * without adding V8, and without changing V1..V7/V9 checksums.
 */
class WorkspaceDeliverySchemaIT {
    static String url, user, password;
    static JdbcTemplate admin;
    static final List<String> schemas = new ArrayList<>();
    @BeforeAll static void database() {
        url = Objects.requireNonNull(System.getenv("AGENTSMASTER_TEST_JDBC_URL"));
        user = Objects.requireNonNull(System.getenv("AGENTSMASTER_TEST_JDBC_USER"));
        password = Objects.requireNonNull(System.getenv("AGENTSMASTER_TEST_JDBC_PASSWORD"));
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        assertEquals("180006", admin.queryForObject("show server_version_num", String.class));
    }
    @AfterAll static void cleanup() { for (var s : schemas) admin.execute("drop schema " + s + " cascade"); }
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
    private static Set<String> versions(JdbcTemplate jdbc) {
        return new LinkedHashSet<>(jdbc.queryForList("select version from flyway_schema_history where version is not null order by installed_rank", String.class));
    }
    private static Map<String, Integer> checksums(JdbcTemplate jdbc) {
        var result = new LinkedHashMap<String, Integer>();
        jdbc.query("select version, checksum from flyway_schema_history where version is not null order by installed_rank", rs -> {
            result.put(rs.getString(1), rs.getObject(2) == null ? 0 : rs.getInt(2));
        });
        return result;
    }
    private static Map<String, Integer> subset(Map<String, Integer> source, Collection<String> keys) {
        var result = new LinkedHashMap<String, Integer>();
        for (var key : keys) result.put(key, source.get(key));
        return result;
    }
    private static void seedIdentity(JdbcTemplate jdbc) {
        jdbc.execute("""
            insert into workspaces(workspace_id,actor_id,name) values ('11111111-1111-1111-1111-111111111111','22222222-2222-2222-2222-222222222222','legacy');
            insert into workspace_copies(workspace_copy_id,workspace_id,actor_id,registered_path) values ('33333333-3333-3333-3333-333333333333','11111111-1111-1111-1111-111111111111','22222222-2222-2222-2222-222222222222','/srv/legacy');
            insert into state_namespaces(state_namespace_id,actor_id) values ('44444444-4444-4444-4444-444444444444','22222222-2222-2222-2222-222222222222');
            insert into agents(agent_id,actor_id,state_namespace_id,template_id) values ('55555555-5555-5555-5555-555555555555','22222222-2222-2222-2222-222222222222','44444444-4444-4444-4444-444444444444','legacy');
            insert into sessions(session_id,actor_id,agent_id,workspace_copy_id,state_namespace_id,native_session_id) values ('66666666-6666-6666-6666-666666666666','22222222-2222-2222-2222-222222222222','55555555-5555-5555-5555-555555555555','33333333-3333-3333-3333-333333333333','44444444-4444-4444-4444-444444444444','native-session-legacy');
            insert into tasks(task_id,actor_id,session_id,workspace_copy_id,state_namespace_id,text,state,runtime_epoch) values ('77777777-7777-7777-7777-777777777777','22222222-2222-2222-2222-222222222222','66666666-6666-6666-6666-666666666666','33333333-3333-3333-3333-333333333333','44444444-4444-4444-4444-444444444444','legacy task','running',7);
            insert into commands(command_id,actor_id,operation,idempotency_key,payload_hash,payload,task_id) values ('88888888-8888-8888-8888-888888888888','22222222-2222-2222-2222-222222222222','submit','legacy-key',repeat('a',64),'{}'::jsonb,'77777777-7777-7777-7777-777777777777');
            insert into artifacts(artifact_id,actor_id,session_id,storage_key,mime,size_bytes) values ('99999999-9999-9999-9999-999999999999','22222222-2222-2222-2222-222222222222','66666666-6666-6666-6666-666666666666','pg:legacy','text/plain',3);
            insert into events(seq,event_id,actor_id,session_id,task_id,type,occurred_at,schema_version,source_type,payload) values (1,'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa','22222222-2222-2222-2222-222222222222','66666666-6666-6666-6666-666666666666','77777777-7777-7777-7777-777777777777','task.queued',now(),1,'domain','{}'::jsonb);
            update event_clock set last_seq=1 where singleton=true;
            """);
    }
    private static Map<String, Object> identity(JdbcTemplate jdbc) {
        var result = new LinkedHashMap<String, Object>();
        result.put("sessionId", jdbc.queryForObject("select session_id::text from sessions where session_id='66666666-6666-6666-6666-666666666666'", String.class));
        result.put("actorId", jdbc.queryForObject("select actor_id::text from sessions where session_id='66666666-6666-6666-6666-666666666666'", String.class));
        result.put("nativeSessionId", jdbc.queryForObject("select native_session_id from sessions where session_id='66666666-6666-6666-6666-666666666666'", String.class));
        result.put("taskState", jdbc.queryForObject("select state from tasks where task_id='77777777-7777-7777-7777-777777777777'", String.class));
        result.put("runtimeEpoch", jdbc.queryForObject("select runtime_epoch from tasks where task_id='77777777-7777-7777-7777-777777777777'", Long.class));
        result.put("events", jdbc.queryForObject("select count(*) from events", Integer.class));
        return result;
    }
    private static void assertSchemaExtended(JdbcTemplate jdbc) {
        assertTrue(versions(jdbc).contains("10"), "V10 must be applied");
        assertFalse(versions(jdbc).contains("8"), "V8 must remain absent");
        assertEquals(6, jdbc.queryForObject("select count(*) from information_schema.tables where table_schema=current_schema() and table_name in ('workspace_inspections','inspection_capacity','artifact_chunks','artifact_capacity','artifact_upload_receipts','workspace_availability')", Integer.class));
        assertEquals(1, jdbc.queryForObject("select count(*) from information_schema.columns where table_schema=current_schema() and table_name='workspace_inspections' and column_name='artifact_id'", Integer.class), "inspection results must persist their artifact id without a blocking FK");
        assertEquals(0, jdbc.queryForObject("select count(*) from information_schema.table_constraints where table_schema=current_schema() and table_name='workspace_inspections' and constraint_type='FOREIGN KEY' and constraint_name like '%artifact%'", Integer.class), "artifact id must not add a blocking FK");
        assertEquals("EXPIRED", jdbc.queryForObject("select status from artifacts where artifact_id='99999999-9999-9999-9999-999999999999'", String.class));
        assertNotNull(jdbc.queryForObject("select expires_at from artifacts where artifact_id='99999999-9999-9999-9999-999999999999'", java.sql.Timestamp.class));
        assertNull(jdbc.queryForObject("select sha256 from artifacts where artifact_id='99999999-9999-9999-9999-999999999999'", String.class));
        assertEquals(1L, jdbc.queryForObject("select metadata_count from artifact_capacity where singleton=true", Long.class));
        assertEquals(0L, jdbc.queryForObject("select reserved_bytes from artifact_capacity where singleton=true", Long.class));
        assertEquals(0, jdbc.queryForObject("select count(*) from artifact_upload_receipts", Integer.class));
        assertEquals("[]", jdbc.queryForObject("select attachment_manifest::text from tasks where task_id='77777777-7777-7777-7777-777777777777'", String.class));
        assertEquals(0L, jdbc.queryForObject("select metadata_count from inspection_capacity where singleton=true", Long.class));
    }
    @Test void migratesV3AndV9WithoutChangingExistingIdentity() {
        String v3 = createSchema("task10_v3"), v9 = createSchema("task10_v9");
        var fromV3 = connect(v3);
        var fromV9 = connect(v9);
        flyway(fromV3, v3, "3").migrate();
        seedIdentity(fromV3);
        var identityBefore = identity(fromV3);
        var checksumsBefore = checksums(fromV3);
        flyway(fromV3, v3, null).migrate();
        assertEquals(identityBefore, identity(fromV3), "V3 identity must survive the V10 upgrade");
        assertEquals(checksumsBefore, subset(checksums(fromV3), checksumsBefore.keySet()), "V1..V3 checksums must not change");
        assertSchemaExtended(fromV3);

        flyway(fromV9, v9, "9").migrate();
        seedIdentity(fromV9);
        var identityFromV9 = identity(fromV9);
        flyway(fromV9, v9, null).migrate();
        assertEquals(identityFromV9, identity(fromV9), "V9 identity must survive the V10 upgrade");
        var upgraded = List.of("1", "2", "3", "4", "5", "6", "7", "9");
        assertEquals(subset(checksums(fromV3), upgraded), subset(checksums(fromV9), upgraded), "V1..V7/V9 checksums must stay identical across both paths");
        assertSchemaExtended(fromV9);
    }
}
