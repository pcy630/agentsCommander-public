package dev.agentsmaster.persistence;

import dev.agentsmaster.persistence.testkit.OrdinaryRunFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The V25 decision row against the real schema: the form survives a round trip intact, the typed native
 * reference keeps {@code 0} and {@code "0"} apart, and the claim refuses a run that is stopping.
 *
 * <p>These are the facts no in-memory fake can prove: a jsonb default, a unique hash over canonical JSON,
 * and a row lock that decides whether a stop or an answer came first.
 */
class DecisionRepositoryIT {

    private JdbcTemplate admin;
    private JdbcTemplate jdbc;
    private String schema;
    private DriverManagerDataSource source;
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Instant WHEN = Instant.parse("2026-10-22T02:00:00Z");

    private DecisionRepository decisions;
    private TaskRunRepository runs;
    private UUID projectId;
    private UUID conversationId;
    private UUID runId;

    private void database() {
        String url = required("AGENTSMASTER_TEST_JDBC_URL");
        String user = required("AGENTSMASTER_TEST_JDBC_USER");
        String password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        schema = "decision_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + schema);
        source = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema,
            user, password);
        jdbc = new JdbcTemplate(source);
        Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
    }

    @AfterEach
    void cleanup() {
        if (schema != null) admin.execute("drop schema " + schema + " cascade");
    }

    @BeforeEach
    void fixture() {
        database();
        decisions = new DecisionRepository(jdbc);
        runs = new TaskRunRepository(jdbc);
        var projects = new ProjectRepository(jdbc);
        projectId = UUID.randomUUID();
        projects.insert(projectId, "alpha", "/srv/alpha", null, "codex", null);
        conversationId = UUID.randomUUID();
        new OrdinaryRunFixture(jdbc).conversation(conversationId, projectId, "codex", "alpha chat", null);
        jdbc.update("update conversation set execution_state='LEGACY' where conversation_id=?", conversationId);
        runId = running();
    }

    private UUID running() {
        var journal = new RunJournal(jdbc, new TransactionTemplate(new DataSourceTransactionManager(source)));
        var reservation = new OrdinaryRunFixture(jdbc).reserve(journal, projectId, conversationId, "do the thing", JSON.createObjectNode(),
            "idem-" + UUID.randomUUID(), "agentsmaster-run-" + UUID.randomUUID());
        assertTrue(runs.markStarted(reservation.runId()));
        assertTrue(journal.beginSend(reservation.runId()));
        return reservation.runId();
    }

    /** The complete form a mixed Codex request publishes (design §5.1). */
    private static final String QUESTIONS = """
        [{"id":"scope","header":"Scope","question":"Which part?",
          "options":[{"id":"0","label":"backend","description":"server side"},
                     {"id":"1","label":"frontend"}],"allowText":false,"isSecret":false},
         {"id":"token","question":"Paste the token","options":[],"allowText":true,"isSecret":true}]""";

    @Test
    void questionsRoundTripKeepsEveryField() {
        UUID id = UUID.randomUUID();
        decisions.insert(id, runId, JSON.createObjectNode().put("id", 7), "question", "Two questions",
            JSON.createArrayNode(), JSON.readTree(QUESTIONS));

        var stored = decisions.find(id).orElseThrow();
        JsonNode form = stored.questions();
        assertEquals(2, form.size());
        assertEquals("scope", form.get(0).path("id").asString());
        assertEquals("Scope", form.get(0).path("header").asString());
        assertEquals("backend", form.get(0).path("options").get(0).path("label").asString());
        assertEquals("server side", form.get(0).path("options").get(0).path("description").asString());
        assertFalse(form.get(0).path("allowText").asBoolean());
        assertTrue(form.get(1).path("isSecret").asBoolean());
        assertTrue(form.get(1).path("allowText").asBoolean());

        assertEquals(1, decisions.listOpen(runId).size(), "the same row is visible to the console query");
        assertEquals(form, decisions.listOpenByConversation(conversationId).getFirst().questions(),
            "a conversation read must not lose the form");
    }

    @Test
    void aRowWithoutAFormKeepsAnEmptyQuestionList() {
        UUID id = UUID.randomUUID();
        decisions.insert(id, runId, JSON.createObjectNode().put("id", 1), "permission", "Allow?",
            JSON.readTree("[{\"id\":\"allow-once\",\"label\":\"Allow\"}]"), null);
        var stored = decisions.find(id).orElseThrow();
        assertTrue(stored.questions().isArray());
        assertEquals(0, stored.questions().size(), "a permission request has no form, not a guessed one");
    }

    @Test
    void numericAndStringZeroRemainDistinct() {
        UUID numeric = UUID.randomUUID();
        UUID textual = UUID.randomUUID();
        decisions.insert(numeric, runId, JSON.readTree("0"), "question", "Zero number",
            JSON.createArrayNode(), null);
        decisions.insert(textual, runId, JSON.readTree("\"0\""), "question", "Zero string",
            JSON.createArrayNode(), null);

        String numericHash = decisions.find(numeric).orElseThrow().nativeRefHash();
        String textualHash = decisions.find(textual).orElseThrow().nativeRefHash();
        assertNotEquals(numericHash, textualHash, "0 and \"0\" are two different native requests");
        assertTrue(decisions.find(numeric).orElseThrow().nativeRef().isIntegralNumber());
        assertTrue(decisions.find(textual).orElseThrow().nativeRef().isString());
        assertEquals(2, decisions.listOpen(runId).size());
    }

    @Test
    void claimRefusesAStoppingRunAndLeavesTheQuestionQueued() {
        UUID id = UUID.randomUUID();
        decisions.insert(id, runId, JSON.createObjectNode().put("id", 3), "permission", "Allow?",
            JSON.createArrayNode(), null);
        assertTrue(runs.requestStop(runId).isPresent());

        assertEquals(DecisionRepository.Claim.RUN_NOT_ANSWERABLE, decisions.claimForAnswer(runId, id));
        assertEquals(DecisionRepository.QUEUED, decisions.find(id).orElseThrow().deliveryState(),
            "a refused claim must not move the row");
    }

    @Test
    void claimHasExactlyOneWinner() {
        UUID id = UUID.randomUUID();
        decisions.insert(id, runId, JSON.createObjectNode().put("id", 4), "permission", "Allow?",
            JSON.createArrayNode(), null);
        assertEquals(DecisionRepository.Claim.CLAIMED, decisions.claimForAnswer(runId, id));
        assertEquals(DecisionRepository.Claim.NOT_QUEUED, decisions.claimForAnswer(runId, id));
        assertEquals(DecisionRepository.SENDING, decisions.find(id).orElseThrow().deliveryState());
    }

    @Test
    void claimingAnAnswerDoesNotMoveTheConversationOrderTime() {
        UUID id = UUID.randomUUID();
        decisions.insert(id, runId, JSON.createObjectNode().put("id", 41), "permission", "Allow?",
            JSON.createArrayNode(), null);
        var before = jdbc.queryForObject(
            "select last_used_at from conversation where conversation_id=?", Timestamp.class, conversationId)
            .toInstant();
        assertEquals(DecisionRepository.Claim.CLAIMED, decisions.claimForAnswer(runId, id));
        var after = jdbc.queryForObject(
            "select last_used_at from conversation where conversation_id=?", Timestamp.class, conversationId)
            .toInstant();
        assertEquals(before, after, "answering a decision is not a new user message");
    }

    @Test
    void anEndedRunIsNotAnswerable() {
        UUID id = UUID.randomUUID();
        decisions.insert(id, runId, JSON.createObjectNode().put("id", 5), "permission", "Allow?",
            JSON.createArrayNode(), null);
        jdbc.update("update task_run set state='ENDED', end_reason='COMPLETED', ended_at=? where run_id=?",
            Timestamp.from(WHEN), runId);
        assertEquals(DecisionRepository.Claim.RUN_NOT_ANSWERABLE, decisions.claimForAnswer(runId, id));
    }

    @Test
    void expireOpenTouchesOnlyUnansweredRows() {
        UUID open = UUID.randomUUID();
        UUID delivered = UUID.randomUUID();
        decisions.insert(open, runId, JSON.createObjectNode().put("id", 6), "permission", "Allow?",
            JSON.createArrayNode(), null);
        decisions.insert(delivered, runId, JSON.createObjectNode().put("id", 7), "permission", "Allow?",
            JSON.createArrayNode(), null);
        assertEquals(DecisionRepository.Claim.CLAIMED, decisions.claimForAnswer(runId, delivered));
        assertTrue(decisions.markDelivered(delivered, JSON.readTree("{\"optionId\":\"allow-once\"}")));

        assertEquals(1, decisions.expireOpen(runId));
        assertEquals(DecisionRepository.EXPIRED, decisions.find(open).orElseThrow().deliveryState());
        assertEquals(DecisionRepository.DELIVERED, decisions.find(delivered).orElseThrow().deliveryState());
        assertEquals(0, decisions.listOpen(runId).size());
    }

    @Test
    void aDuplicateNativeReferenceIsRefusedByTheUniqueIndex() {
        UUID first = UUID.randomUUID();
        decisions.insert(first, runId, JSON.createObjectNode().put("id", 8), "permission", "Allow?",
            JSON.createArrayNode(), null);
        assertThrows(org.springframework.dao.DuplicateKeyException.class, () -> decisions.insert(UUID.randomUUID(),
            runId, JSON.createObjectNode().put("id", 8), "permission", "Again?", JSON.createArrayNode(), null),
            "the same native request asked twice is one answerable row");
    }

    @Test
    void listOpenKeepsTheNativeOrderOfArrival() {
        UUID second = UUID.randomUUID();
        UUID first = UUID.randomUUID();
        decisions.insert(second, runId, JSON.createObjectNode().put("id", 9), "permission", "Second",
            JSON.createArrayNode(), null);
        decisions.insert(first, runId, JSON.createObjectNode().put("id", 10), "permission", "First",
            JSON.createArrayNode(), null);
        jdbc.update("update decision set requested_at=? where decision_id=?", Timestamp.from(WHEN), second);
        jdbc.update("update decision set requested_at=? where decision_id=?", Timestamp.from(WHEN.plusSeconds(1)), first);
        List<DecisionRepository.Decision> open = decisions.listOpen(runId);
        assertEquals(List.of(second, first), open.stream().map(DecisionRepository.Decision::decisionId).toList());
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException(name + " is required");
        return value;
    }
}
