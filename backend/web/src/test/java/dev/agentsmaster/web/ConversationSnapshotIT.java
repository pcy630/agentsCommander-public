package dev.agentsmaster.web;

import dev.agentsmaster.persistence.RunJournal;
import dev.agentsmaster.persistence.testkit.OrdinaryRunFixture;
import org.springframework.transaction.support.TransactionTemplate;
import dev.agentsmaster.persistence.AttachmentRepository;
import dev.agentsmaster.persistence.AttachmentUploadRepository;
import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.DecisionRepository;
import dev.agentsmaster.persistence.MessageRepository;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.RunEventRepository;
import dev.agentsmaster.persistence.TaskRunRepository;
import dev.agentsmaster.web.api.ConversationEventController;
import dev.agentsmaster.web.api.ConversationSnapshotReader;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The conversation snapshot against the real schema (design 搂6.4).
 *
 * <p>What only this suite can show: the page's run list is not "the newest 20 rows". A conversation with
 * more than twenty queued successors would otherwise drop the run that is producing output, which is the
 * one run the page exists to tail. The snapshot merges the recent page with every started run that has
 * not ended, and it reads runs, timeline and open questions inside one repeatable-read transaction.
 */
class ConversationSnapshotIT {

    private JdbcTemplate admin;
    private JdbcTemplate jdbc;
    private String schema;
    private javax.sql.DataSource source;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private MockMvc mvc;
    private UUID actor;
    private ProjectRepository projects;
    private ConversationRepository conversations;
    private TaskRunRepository runs;
    private MessageRepository messages;
    private DecisionRepository decisions;

    private void database() {
        String url = required("AGENTSMASTER_TEST_JDBC_URL");
        String user = required("AGENTSMASTER_TEST_JDBC_USER");
        String password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        schema = "conversation_snapshot_" + UUID.randomUUID().toString().replace("-", "");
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
        actor = UUID.randomUUID();
        projects = new ProjectRepository(jdbc);
        conversations = new ConversationRepository(jdbc);
        runs = new TaskRunRepository(jdbc);
        messages = new MessageRepository(jdbc);
        decisions = new DecisionRepository(jdbc);
        var snapshots = new ConversationSnapshotReader(conversations, projects, runs, messages, decisions,
            new AttachmentRepository(jdbc), new AttachmentUploadRepository(jdbc), new RunEventRepository(jdbc),
            new DataSourceTransactionManager(source));
        mvc = MockMvcBuilders.standaloneSetup(
                new ConversationEventController(conversations, projects, runs, snapshots,
                    new RunEventRepository(jdbc)))
            .setControllerAdvice(new ContractErrorAdvice())
            .setMessageConverters(new JacksonJsonHttpMessageConverter(JSON))
            .build();
    }

    @Test
    void moreThanTwentyQueuedRunsStillIncludesCurrentRun() throws Exception {
        String conversationId = conversation("snapshot");
        UUID conversation = UUID.fromString(conversationId);

        // The run that is producing output was admitted first; twenty-five successors were queued after it.
        UUID running = run(conversation, 1L, "hello");
        assertTrue(runs.markStarted(running));
        for (int index = 2; index <= 26; index++) run(conversation, index, "queued " + index);

        // The timeline and one open question belong to the run the page is about to tail.
        decisions.insert(UUID.randomUUID(), running, JSON.readTree("{\"id\":\"native-1\"}"), "permission",
            "may I run this?", JSON.readTree("[]"), JSON.readTree("[]"));

        mvc.perform(get("/api/conversations/{id}/events", conversationId).param("limit", "50"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.runs.length()").value(21))
            // Newest first: the twenty-five queued successors lead, and the run that is producing output
            // is still in the page instead of being pushed out by them.
            .andExpect(jsonPath("$.runs[0].state").value("QUEUED"))
            .andExpect(jsonPath("$.runs[20].runId").value(running.toString()))
            .andExpect(jsonPath("$.runs[20].state").value("RUNNING"))
            .andExpect(jsonPath("$.messages.length()").value(26))
            .andExpect(jsonPath("$.messages[?(@.body == 'hello')]").value(org.hamcrest.Matchers.hasSize(1)))
            .andExpect(jsonPath("$.decisions.length()").value(1))
            // A cursor is published for every run in the page, in the same order as the runs.
            .andExpect(jsonPath("$.cursors.length()").value(21))
            .andExpect(jsonPath("$.cursors[20].runId").value(running.toString()))
            .andExpect(jsonPath("$.cursors[20].revision").value(0));

        // Reading the projection directly agrees with the wire: the merged page is newest-first and the
        // two sets share no duplicate row.
        var snapshot = new ConversationSnapshotReader(conversations, projects, runs, messages, decisions,
            new AttachmentRepository(jdbc), new AttachmentUploadRepository(jdbc), new RunEventRepository(jdbc),
            new DataSourceTransactionManager(source)).read(conversation, 50);
        assertEquals(21, snapshot.runs().size());
        assertEquals(21, snapshot.runs().stream().map(run -> run.runId()).distinct().count());
        assertEquals(running, snapshot.runs().getLast().runId());
    }

    /**
     * A question that is already closed is history the page can still show 鈥?what was answered, and what
     * the run's end expired 鈥?but only as a bounded window: the fifty newest, newest first. The open
     * questions the user can still act on stay in {@code decisions}; a closed one never appears there and
     * an open one never appears here.
     */
    @Test
    void snapshotIncludesBoundedClosedDecisions() throws Exception {
        String conversationId = conversation("closed");
        UUID conversation = UUID.fromString(conversationId);
        UUID run = run(conversation, 1L, "the run that asked");
        assertTrue(runs.markStarted(run));

        Instant base = Instant.parse("2026-01-01T00:00:00Z");
        List<UUID> delivered = new ArrayList<>();
        for (int index = 0; index < 55; index++) {
            Instant at = base.plusSeconds(index);
            delivered.add(decision(run, "delivered " + index, at, at, "DELIVERED"));
        }
        List<UUID> expired = new ArrayList<>();
        for (int index = 0; index < 5; index++) {
            Instant at = base.plusSeconds(1000 + index);
            expired.add(decision(run, "expired " + index, at, at, "EXPIRED"));
        }
        // Never answerable, so it is not part of the history the page reads back.
        UUID unsupported = decision(run, "unsupported", base.plusSeconds(2000), base.plusSeconds(2000),
            "UNSUPPORTED");
        // And a question still waiting is open, not history.
        UUID open = decision(run, "still waiting", base.plusSeconds(3000), null, "QUEUED");

        var response = mvc.perform(get("/api/conversations/{id}/events", conversationId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.decisions.length()").value(1))
            .andExpect(jsonPath("$.decisions[0].decisionId").value(open.toString()))
            // The window holds the fifty newest: five expired, then the newest forty-five delivered.
            .andExpect(jsonPath("$.closedDecisions.length()").value(50))
            .andExpect(jsonPath("$.closedDecisions[0].decisionId").value(expired.get(4).toString()))
            .andExpect(jsonPath("$.closedDecisions[4].decisionId").value(expired.get(0).toString()))
            .andExpect(jsonPath("$.closedDecisions[5].decisionId").value(delivered.get(54).toString()))
            .andExpect(jsonPath("$.closedDecisions[49].decisionId").value(delivered.get(10).toString()))
            // The projection reuses the decision view: a closed row is read exactly like an open one.
            .andExpect(jsonPath("$.closedDecisions[0].deliveryState").value("EXPIRED"))
            .andExpect(jsonPath("$.closedDecisions[0].question").value("expired 4"))
            .andExpect(jsonPath("$.closedDecisions[5].deliveryState").value("DELIVERED"))
            .andReturn();

        var closed = JSON.readTree(response.getResponse().getContentAsString()).path("closedDecisions");
        List<String> states = new ArrayList<>();
        List<UUID> ids = new ArrayList<>();
        closed.forEach(node -> {
            states.add(node.path("deliveryState").asString());
            ids.add(UUID.fromString(node.path("decisionId").asString()));
        });
        assertEquals(50, states.size());
        assertTrue(states.stream().allMatch(state -> state.equals("DELIVERED") || state.equals("EXPIRED")),
            states.toString());
        assertEquals(50, ids.stream().distinct().count(), "the window holds no row twice");
        assertTrue(ids.contains(delivered.get(10)) && !ids.contains(delivered.get(9)),
            "the window stops after fifty rows instead of reading the whole history");
        assertFalse(ids.contains(unsupported), "an unsupported question was never answerable");
        assertFalse(ids.contains(open), "an open question is not history");

        // Reading the projection directly agrees with the wire, and two reads agree with each other.
        var snapshot = new ConversationSnapshotReader(conversations, projects, runs, messages, decisions,
            new AttachmentRepository(jdbc), new AttachmentUploadRepository(jdbc), new RunEventRepository(jdbc),
            new DataSourceTransactionManager(source)).read(conversation, 50);
        assertEquals(ids, snapshot.closedDecisions().stream().map(view -> view.decisionId()).toList());
        assertEquals(ids, new ConversationSnapshotReader(conversations, projects, runs, messages, decisions,
            new AttachmentRepository(jdbc), new AttachmentUploadRepository(jdbc), new RunEventRepository(jdbc),
            new DataSourceTransactionManager(source)).read(conversation, 50).closedDecisions().stream()
            .map(view -> view.decisionId()).toList());
    }

    @Test
    void aConversationUnderTheRecentWindowIsUnaffected() throws Exception {
        String conversationId = conversation("small");
        UUID conversation = UUID.fromString(conversationId);
        UUID ended = run(conversation, 1L, "first");
        assertTrue(runs.markStarted(ended));
        jdbc.update("update task_run set state='ENDED',end_reason='COMPLETED',stopped_at=now(),ended_at=now()"
            + " where run_id=?", ended);
        UUID queued = run(conversation, 2L, "second");

        mvc.perform(get("/api/conversations/{id}/events", conversationId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.runs.length()").value(2))
            .andExpect(jsonPath("$.runs[0].runId").value(queued.toString()))
            .andExpect(jsonPath("$.runs[0].state").value("QUEUED"))
            .andExpect(jsonPath("$.runs[1].runId").value(ended.toString()))
            .andExpect(jsonPath("$.runs[1].state").value("ENDED"));
    }

    private String conversation(String name) throws Exception {
        UUID project = UUID.randomUUID();
        projects.insert(project, name, "D:/tmp/" + name, "registered", null, null);
        UUID conversation = UUID.randomUUID();
        new OrdinaryRunFixture(jdbc).conversation(conversation, project, "codex", name, JSON.readTree("{}"));
        jdbc.update("update conversation set execution_state='LEGACY' where conversation_id=?", conversation);
        return conversation.toString();
    }

    private UUID run(UUID conversation, long admissionSeq, String text) {
        UUID id = UUID.randomUUID();
        UUID project = conversations.find(conversation).orElseThrow().projectId();
        var transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
        var admission = new OrdinaryRunFixture(jdbc).reserve(new RunJournal(jdbc, transactions), id,
            project, conversation, text, JSON.readTree("{}"), "key-" + id, "unit-" + id);
        org.junit.jupiter.api.Assertions.assertEquals(admissionSeq, admission.admissionSeq());
        return id;
    }

    /** One stored question walked to the state a finished run leaves behind. */
    private UUID decision(UUID run, String question, Instant requestedAt, Instant answeredAt, String state) {
        UUID id = UUID.randomUUID();
        decisions.insert(id, run, JSON.readTree("{\"id\":\"" + id + "\"}"), "permission", question,
            JSON.readTree("[]"), JSON.readTree("[]"));
        // The schema ties the answer and its timestamp together: an answered row carries both, an expired
        // one carries neither.
        String answer = answeredAt == null ? null : "{\"kind\":\"permission\",\"optionId\":\"allow-once\"}";
        jdbc.update("""
            update decision set delivery_state=?,requested_at=?,answered_at=?,answer=cast(? as jsonb)
            where decision_id=?""", state, Timestamp.from(requestedAt),
            answeredAt == null ? null : Timestamp.from(answeredAt), answer, id);
        return id;
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException(name + " is required");
        return value;
    }
}
