package dev.agentsmaster.runner.exec;

import dev.agentsmaster.persistence.testkit.OrdinaryRunFixture;
import dev.agentsmaster.adapter_api.AgentSignal;
import dev.agentsmaster.adapter_api.RawAgentEvent;
import dev.agentsmaster.adapter_api.driver.DriverSignal;
import dev.agentsmaster.adapter_dsh.DshProfile;
import dev.agentsmaster.domain.RunEndReason;
import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.RunJournal;
import dev.agentsmaster.persistence.TaskRunRepository;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Real DSH projection and PostgreSQL persistence; no native CLI or process-stop claim. */
class DshTerminalPersistenceIT {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static JdbcTemplate admin;
    private static JdbcTemplate jdbc;
    private static DriverManagerDataSource source;
    private static String schema;
    private final DshProfile profile = new DshProfile();

    @BeforeAll static void database() {
        String url = required("AGENTSMASTER_TEST_JDBC_URL");
        String user = required("AGENTSMASTER_TEST_JDBC_USER");
        String password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        assertEquals("180006", admin.queryForObject("show server_version_num", String.class));
        schema = "dsh_terminal_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + schema);
        source = new DriverManagerDataSource(
            url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema, user, password);
        jdbc = new JdbcTemplate(source);
        Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
    }

    @AfterAll static void cleanup() {
        if (admin != null && schema != null) admin.execute("drop schema " + schema + " cascade");
    }

    @Test void completedReasonSurvivesEventAndRunPersistence() {
        check(profile.turnTerminal("end_turn", "dsh-pg-turn"),
            "end_turn", RunEndReason.COMPLETED);
    }

    @Test void cancelledReasonSurvivesEventAndRunPersistence() {
        check(profile.turnTerminal("cancelled", "dsh-pg-turn"),
            "cancelled", RunEndReason.INTERRUPTED);
    }

    @Test void rpcCodeSurvivesEventAndRunPersistence() {
        check(profile.turnFailed("dsh-pg-turn", "native_rpc_error:-32603"),
            "native_rpc_error:-32603", RunEndReason.FAILED);
    }

    private void check(AgentSignal original, String expected, RunEndReason expectedReason) {
        var journal = new RunJournal(jdbc,
            new TransactionTemplate(new DataSourceTransactionManager(source)));
        var runs = new TaskRunRepository(jdbc);
        UUID projectId = UUID.randomUUID();
        UUID conversationId = UUID.randomUUID();
        new ProjectRepository(jdbc).insert(projectId, "dsh-terminal-" + projectId,
            "/synthetic/dsh-terminal/" + projectId, null, "dsh", null);
        new OrdinaryRunFixture(jdbc).conversation(conversationId, projectId, "dsh",
            "dsh terminal persistence", null);
        // This fixture isolates event/settlement persistence; catalog admission has separate tests.
        jdbc.update("update conversation set execution_state='LEGACY' where conversation_id=?",
            conversationId);
        var reservation = new OrdinaryRunFixture(jdbc).reserve(journal, projectId, conversationId, "synthetic terminal test",
            JSON.createObjectNode(), "dsh-" + UUID.randomUUID(),
            "agentsmaster-run-" + UUID.randomUUID());
        UUID runId = reservation.runId();
        assertTrue(runs.markStarted(runId));
        assertTrue(journal.beginSend(runId));

        ObjectNode payload = (ObjectNode) original.payload().deepCopy();
        payload.put("undeclaredSyntheticField", "MUST_NOT_PERSIST");
        var signal = new AgentSignal(original.type(), original.owner(), original.occurredAt(), payload);
        var frames = new ArrayList<RawAgentEvent>();
        new DriverFrames(runId, Clock.systemUTC(), frames::add).accept(DriverSignal.of(signal));
        assertEquals(1, frames.size());
        RawAgentEvent frame = frames.getFirst();
        var policy = new SignalPolicy();
        var event = policy.normalize(frame).orElseThrow();
        assertEquals(1, journal.append(runId, List.of(event)));
        assertTrue(journal.settle(runId, policy.endReason(frame).orElseThrow(),
            policy.nativeOutcome(frame)).isPresent());

        var stored = runs.find(runId).orElseThrow();
        assertEquals("ENDED", stored.state());
        assertEquals(expectedReason, stored.endReason());
        assertEquals(expected, stored.nativeOutcome());
        String persisted = jdbc.queryForObject(
            "select payload::text from event where event_id=? and run_id=?",
            String.class, event.eventId(), runId);
        var parsed = JSON.readTree(persisted);
        assertEquals(expected, parsed.path("detail").asString());
        assertEquals("dsh-pg-turn", parsed.path("correlationId").asString());
        assertFalse(parsed.has("undeclaredSyntheticField"));
    }

    private static String required(String name) {
        String value = System.getenv(name);
        assertNotNull(value, name + " must be configured for this integration test");
        assertFalse(value.isBlank(), name + " must not be empty");
        return value;
    }
}
