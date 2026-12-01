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

/** Real PostgreSQL proof that availability is a curated tuple and its status decays after 30 seconds. */
class WorkspaceAvailabilityIT {
    static JdbcTemplate admin;
    static javax.sql.DataSource source;
    static String schema;
    JdbcTemplate jdbc;
    TransactionTemplate tx;
    WorkspaceAvailabilityRepository availability;
    WorkspaceRepository workspaces;
    UUID actor, agent, copyId, stateId;

    @BeforeAll static void database() {
        String url = required("AGENTSMASTER_TEST_JDBC_URL"), user = required("AGENTSMASTER_TEST_JDBC_USER"), password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        assertEquals("180006", admin.queryForObject("show server_version_num", String.class));
        schema = "task13avail_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + schema);
        source = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema, user, password);
        Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
    }
    @AfterAll static void clean() { if (schema != null) admin.execute("drop schema " + schema + " cascade"); }

    @BeforeEach void fixture() {
        jdbc = new JdbcTemplate(source);
        tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        availability = new WorkspaceAvailabilityRepository(jdbc, tx);
        workspaces = new WorkspaceRepository(jdbc, tx);
        jdbc.execute("delete from workspace_availability");
        actor = UUID.randomUUID();
        copyId = workspaces.register(actor, "copy", "Repo", "/srv/" + actor).workspaceCopyId();
        var sessions = new SessionRepository(jdbc, tx);
        var registered = sessions.registerAgent(actor, "codex");
        agent = registered.agentId();
        stateId = registered.stateNamespaceId();
    }

    private void publish(String status, Instant observedAt) {
        availability.publish(new WorkspaceAvailabilityRepository.Observation(actor, agent, copyId, stateId, status, observedAt, ""));
    }

    @Test void readDerivesStatusFromTheObservationWindow() {
        assertNull(availability.read(actor, copyId).observedAt());
        assertEquals("UNVERIFIED", availability.read(actor, copyId).physicalStatus(), "no observation is never presented as ready");

        publish("READY", Instant.now());
        assertEquals("AVAILABLE", availability.read(actor, copyId).physicalStatus());

        publish("READY", Instant.now().minusSeconds(31));
        var stale = availability.read(actor, copyId);
        assertEquals("STALE", stale.physicalStatus());
        assertNotNull(stale.observedAt());

        publish("UNAVAILABLE", Instant.now());
        assertEquals("UNAVAILABLE", availability.read(actor, copyId).physicalStatus());

        publish("STALE", Instant.now());
        assertEquals("UNVERIFIED", availability.read(actor, copyId).physicalStatus(), "an unknown runtime state is not a proven availability");
    }

    @Test void publishOverwritesTheExactTupleOnly() {
        publish("READY", Instant.now());
        var first = availability.read(actor, copyId);
        publish("UNAVAILABLE", Instant.now());
        assertEquals("UNAVAILABLE", availability.read(actor, copyId).physicalStatus());
        assertEquals(1, jdbc.queryForObject("select count(*) from workspace_availability where actor_id=?", Integer.class, actor));
        assertNotNull(first.observedAt());
    }

    @Test void workspaceRepositoryExposesTheLatestDerivedAvailability() {
        var before = workspaces.get(actor, copyId);
        assertEquals("UNVERIFIED", before.physicalStatus());
        assertNull(before.observedAt());
        assertEquals("ready", before.status(), "the logical registration status is preserved");

        publish("READY", Instant.now());
        var after = workspaces.get(actor, copyId);
        assertEquals("AVAILABLE", after.physicalStatus());
        assertNotNull(after.observedAt());
        assertEquals(copyId, workspaces.list(actor, null, 50).items().getFirst().workspaceCopyId());

        jdbc.update("update workspace_availability set observed_at=now()-interval '31 seconds'");
        assertEquals("STALE", workspaces.get(actor, copyId).physicalStatus());
    }

    @Test void availabilityTableStoresOnlyCuratedColumns() {
        var columns = new LinkedHashSet<>(jdbc.queryForList(
            "select column_name from information_schema.columns where table_schema=current_schema() and table_name='workspace_availability' order by ordinal_position", String.class));
        assertEquals(new LinkedHashSet<>(List.of("actor_id", "agent_id", "copy_id", "state_id", "physical_status", "observed_at", "error_code")), columns,
            "no host path, credential or native state column may exist");
        assertEquals(0, jdbc.queryForObject("select count(*) from information_schema.columns where table_schema=current_schema() and table_name='workspace_availability' and column_name like '%path%'", Integer.class));
    }

    static String required(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank()) throw new IllegalStateException("Required integration configuration missing: " + key);
        return value;
    }
}
