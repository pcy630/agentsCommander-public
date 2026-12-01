package dev.agentsmaster.web;

import dev.agentsmaster.persistence.RunJournal;
import dev.agentsmaster.persistence.testkit.OrdinaryRunFixture;
import org.springframework.transaction.support.TransactionTemplate;
import dev.agentsmaster.domain.RunEndReason;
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
import dev.agentsmaster.web.api.HistoryController;
import java.time.Instant;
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
 * The saved answer as segments, and the bounded page a history entry reads it with (real PostgreSQL).
 *
 * <p>Three things only this suite can show. A run's visible text is one fold, used for both the stored body
 * and the segments — so a body that the events no longer reproduce publishes no segments instead of a
 * shorter answer. Reasoning that arrived as {@code stream=thought} never reaches either. And an old run is
 * still readable after the snapshot's recent page has moved on.
 */
class ConversationRunEventsIT {

    private JdbcTemplate admin;
    private JdbcTemplate jdbc;
    private String schema;
    private javax.sql.DataSource source;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private MockMvc mvc;
    private ProjectRepository projects;
    private ConversationRepository conversations;
    private TaskRunRepository runs;
    private MessageRepository messages;
    private RunEventRepository events;
    private ConversationSnapshotReader snapshots;

    private void database() {
        String url = required("AGENTSMASTER_TEST_JDBC_URL");
        String user = required("AGENTSMASTER_TEST_JDBC_USER");
        String password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        schema = "conversation_run_events_" + UUID.randomUUID().toString().replace("-", "");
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
        projects = new ProjectRepository(jdbc);
        conversations = new ConversationRepository(jdbc);
        runs = new TaskRunRepository(jdbc);
        messages = new MessageRepository(jdbc);
        events = new RunEventRepository(jdbc);
        snapshots = new ConversationSnapshotReader(conversations, projects, runs, messages,
            new DecisionRepository(jdbc), new AttachmentRepository(jdbc), new AttachmentUploadRepository(jdbc),
            events, new DataSourceTransactionManager(source));
        mvc = MockMvcBuilders.standaloneSetup(
                new ConversationEventController(conversations, projects, runs, snapshots, events),
                new HistoryController(conversations, messages, new AttachmentRepository(jdbc),
                    new AttachmentUploadRepository(jdbc), events))
            .setControllerAdvice(new ContractErrorAdvice())
            .setMessageConverters(new JacksonJsonHttpMessageConverter(JSON))
            .build();
    }

    /** Text events are appended the way the journal appends them: consecutive revisions, ascending. */
    private void appendText(UUID run, long revision, String payload) {
        jdbc.update("insert into event(event_id,run_id,revision,type,occurred_at,payload) "
            + "values (?,?,?,'run.text.delta',now(),cast(? as jsonb))",
            UUID.randomUUID(), run, revision, payload);
    }

    private void appendEvent(UUID run, long revision, String type, String payload) {
        jdbc.update("insert into event(event_id,run_id,revision,type,occurred_at,payload) "
            + "values (?,?,?,?,now(),cast(? as jsonb))", UUID.randomUUID(), run, revision, type, payload);
    }

    private static String text(String value, String messageId, String phase, String stream) {
        var payload = new java.util.LinkedHashMap<String, Object>();
        payload.put("text", value);
        payload.put("stream", stream == null ? "stdout" : stream);
        if (messageId != null) payload.put("messageId", messageId);
        if (phase != null) payload.put("phase", phase);
        return JSON.writeValueAsString(payload);
    }

    private static String metadata(String messageId, String phase) {
        return "{\"text\":\"\",\"stream\":\"stdout\",\"messageId\":\"" + messageId
            + "\",\"phase\":\"" + phase + "\",\"mode\":\"metadata\"}";
    }

    private UUID project(String name) {
        UUID project = UUID.randomUUID();
        projects.insert(project, name, "D:/tmp/" + name, "registered", null, null);
        return project;
    }

    private UUID conversation(UUID project, String name) {
        UUID conversation = UUID.randomUUID();
        new OrdinaryRunFixture(jdbc).conversation(conversation, project, "codex", name, JSON.readTree("{}"));
        jdbc.update("update conversation set execution_state='LEGACY' where conversation_id=?", conversation);
        return conversation;
    }

    private UUID run(UUID conversation, long admissionSeq, String text) {
        UUID id = UUID.randomUUID();
        UUID project = conversations.find(conversation).orElseThrow().projectId();
        var transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
        var admission = new OrdinaryRunFixture(jdbc).reserve(new RunJournal(jdbc, transactions), id,
            project, conversation, text, JSON.readTree("{}"), "key-" + id, "unit-" + id);
        org.junit.jupiter.api.Assertions.assertEquals(admissionSeq, admission.admissionSeq());
        if (admissionSeq == 1) org.junit.jupiter.api.Assertions.assertTrue(runs.markStarted(id));
        return id;
    }

    /**
     * The body is one fold of the visible text: two native messages become two segments, reasoning is not
     * text, and a phase stated after the deltas still classifies its message.
     */
    @Test
    void theReplyIsSplitAtNativeMessageBoundariesAndReasoningIsNotPartOfIt() throws Exception {
        UUID conversation = conversation(project("segments"), "segments");
        UUID run = run(conversation, 1L, "explain");
        appendText(run, 1, text("Looking at the build.", "native-1", "commentary", "stdout"));
        // DSH projects agent_thought_chunk as stream=thought; it must never become visible answer text.
        appendText(run, 2, text("PRIVATE-REASONING", "native-1", null, "thought"));
        appendText(run, 3, text("Done: the parser was fixed.", "native-2", null, "stdout"));
        // The phase arrives only at the completed boundary, after every delta of that message.
        appendText(run, 4, metadata("native-2", "final_answer"));
        runs.settle(run, RunEndReason.COMPLETED, "end_turn", TaskRunRepository.OutputIntegrity.CLEAN);

        String visible = "Looking at the build.Done: the parser was fixed.";
        assertEquals(visible, events.concatenatedText(run), "reasoning is never the assistant's answer");

        var segments = events.segments(run);
        assertEquals(2, segments.size());
        assertEquals("native-1", segments.get(0).nativeMessageId());
        assertEquals("commentary", segments.get(0).phase());
        assertEquals("Looking at the build.", segments.get(0).text());
        assertEquals("native-2", segments.get(1).nativeMessageId());
        assertEquals("final_answer", segments.get(1).phase(), "a late boundary still classifies its message");
        assertEquals(4, segments.get(1).lastRevision(), "the metadata revision is inside the covered range");
        assertTrue(segments.stream().noneMatch(segment -> segment.text().contains("PRIVATE-REASONING")));

        // The metadata event is a stored event like any other: the history page returns it with its exact
        // shape, so a reader that walks the run instead of replaying SSE sees the same phase statement.
        mvc.perform(get("/api/conversations/{c}/runs/{r}/events", conversation.toString(), run.toString()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.events.length()").value(4))
            .andExpect(jsonPath("$.events[3].type").value("run.text.delta"))
            .andExpect(jsonPath("$.events[3].payload.mode").value("metadata"))
            .andExpect(jsonPath("$.events[3].payload.text").value(""))
            .andExpect(jsonPath("$.events[3].payload.messageId").value("native-2"))
            .andExpect(jsonPath("$.events[3].payload.phase").value("final_answer"));
    }

    /**
     * A phase stated before the message's first delta still classifies it, and a statement that adds no text
     * never creates an empty segment.
     */
    @Test
    void aPhaseThatArrivesBeforeItsTextStillClassifiesTheSegment() {
        UUID conversation = conversation(project("early"), "early");
        UUID run = run(conversation, 1L, "early phase");
        appendText(run, 1, metadata("native-1", "commentary"));
        appendText(run, 2, text("Looking at it.", "native-1", null, "stdout"));
        appendText(run, 3, metadata("native-2", "final_answer"));

        var segments = events.segments(run);
        assertEquals(1, segments.size(), "a text-free phase update is not a segment of its own");
        assertEquals("commentary", segments.getFirst().phase());
        assertEquals("Looking at it.", segments.getFirst().text());
        assertEquals("Looking at it.", events.concatenatedText(run));
    }

    @Test
    void theStoredBodyAndItsSegmentsAgreeExactly() throws Exception {        UUID conversation = conversation(project("agree"), "agree");
        UUID run = run(conversation, 1L, "explain");
        appendText(run, 1, text("First part.", "native-1", "commentary", null));
        appendText(run, 2, text("Second part.", "native-2", "final_answer", null));
        runs.settle(run, RunEndReason.COMPLETED, "end_turn", TaskRunRepository.OutputIntegrity.CLEAN);
        messages.append(UUID.randomUUID(), conversation, run, "agent", "First part.Second part.", 2L, 2L);

        String conversationId = conversation.toString();
        mvc.perform(get("/api/conversations/{id}/history", conversationId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.messages[0].segments.length()").value(2))
            .andExpect(jsonPath("$.messages[0].segments[0].messageId").value("native-1"))
            .andExpect(jsonPath("$.messages[0].segments[0].phase").value("commentary"))
            .andExpect(jsonPath("$.messages[0].segments[1].phase").value("final_answer"))
            .andExpect(jsonPath("$.messages[0].segments[1].text").value("Second part."))
            .andExpect(jsonPath("$.messages[0].segments[1].firstRevision").value(2));

        // A body the events do not reproduce keeps no segments: the page falls back instead of showing a
        // shorter answer built from today's events.
        jdbc.update("update message set body='something else' where run_id=?", run);
        mvc.perform(get("/api/conversations/{id}/history", conversationId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.messages[0].segments.length()").value(0))
            .andExpect(jsonPath("$.messages[0].body").value("something else"));
    }

    /**
     * The segment key a client renders by must be unique even when a provider's identity spells the key's own
     * shape: the anonymous stretch and a message literally named {@code rev:1} are two stretches, not one key.
     */
    @Test
    void theApiPublishesUniqueSegmentKeysForACollidingNativeIdentity() throws Exception {
        UUID conversation = conversation(project("collide"), "collide");
        UUID run = run(conversation, 1L, "collide");
        appendText(run, 1, text("A", null, null, "stdout"));
        appendText(run, 2, text("B", "rev:1", "final_answer", "stdout"));
        runs.settle(run, RunEndReason.COMPLETED, "end_turn", TaskRunRepository.OutputIntegrity.CLEAN);
        messages.append(UUID.randomUUID(), conversation, run, "agent", "AB", 2L, 1L);

        mvc.perform(get("/api/conversations/{id}/history", conversation.toString()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.messages[0].body").value("AB"))
            .andExpect(jsonPath("$.messages[0].segments.length()").value(2))
            .andExpect(jsonPath("$.messages[0].segments[0].segmentId").value("rev:1"))
            .andExpect(jsonPath("$.messages[0].segments[0].messageId").doesNotExist())
            .andExpect(jsonPath("$.messages[0].segments[1].segmentId").value("rev:2"))
            .andExpect(jsonPath("$.messages[0].segments[1].messageId").value("rev:1"))
            .andExpect(jsonPath("$.messages[0].segments[1].phase").value("final_answer"));
    }

    @Test
    void aHistoryPageWalksOneRunAndReportsCompleteness() throws Exception {
        UUID conversation = conversation(project("page"), "page");
        UUID run = run(conversation, 1L, "long run");
        for (int revision = 1; revision <= 5; revision++) {
            appendEvent(run, revision, "run.progress", "{\"phase\":\"step-" + revision + "\"}");
        }
        String conversationId = conversation.toString();
        String runId = run.toString();

        mvc.perform(get("/api/conversations/{c}/runs/{r}/events", conversationId, runId).param("limit", "2"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.after").value(0))
            .andExpect(jsonPath("$.nextAfter").value(2))
            .andExpect(jsonPath("$.hasMore").value(true))
            // The run has not ended, so the stored events are not the whole story yet.
            .andExpect(jsonPath("$.complete").value(false))
            .andExpect(jsonPath("$.run.state").value("RUNNING"))
            .andExpect(jsonPath("$.events.length()").value(2))
            .andExpect(jsonPath("$.events[0].revision").value(1));

        mvc.perform(get("/api/conversations/{c}/runs/{r}/events", conversationId, runId)
                .param("limit", "100").param("after", "2"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.nextAfter").value(5))
            .andExpect(jsonPath("$.hasMore").value(false))
            .andExpect(jsonPath("$.complete").value(false))
            .andExpect(jsonPath("$.events.length()").value(3));

        runs.settle(run, RunEndReason.COMPLETED, "end_turn", TaskRunRepository.OutputIntegrity.CLEAN);
        mvc.perform(get("/api/conversations/{c}/runs/{r}/events", conversationId, runId).param("after", "5"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.hasMore").value(false))
            .andExpect(jsonPath("$.complete").value(true))
            .andExpect(jsonPath("$.run.state").value("ENDED"))
            .andExpect(jsonPath("$.run.endReason").value("COMPLETED"));
    }

    /** The snapshot shows the newest twenty runs; history still has to explain the ones before that. */
    @Test
    void aRunOlderThanTheSnapshotPageIsStillReadable() throws Exception {
        UUID project = project("window");
        UUID conversation = conversation(project, "window");
        UUID oldest = run(conversation, 1L, "the first one");
        appendEvent(oldest, 1, "run.progress", "{\"phase\":\"started\"}");
        runs.settle(oldest, RunEndReason.COMPLETED, "end_turn", TaskRunRepository.OutputIntegrity.CLEAN);
        for (long seq = 2; seq <= 26; seq++) run(conversation, seq, "queued " + seq);

        String conversationId = conversation.toString();
        var snapshot = snapshots.read(conversation, 50);
        assertTrue(snapshot.runs().stream().noneMatch(view -> view.runId().equals(oldest)),
            "the oldest run is outside the snapshot's recent page");

        mvc.perform(get("/api/conversations/{c}/runs/{r}/events", conversationId, oldest.toString()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.run.runId").value(oldest.toString()))
            .andExpect(jsonPath("$.run.state").value("ENDED"))
            .andExpect(jsonPath("$.complete").value(true))
            .andExpect(jsonPath("$.events.length()").value(1));
    }

    @Test
    void aRunOfAnotherConversationOrAnInvalidLimitIsRefused() throws Exception {
        UUID conversation = conversation(project("refuse"), "refuse");
        UUID other = conversation(project("other"), "elsewhere");
        UUID run = run(other, 1L, "not here");

        mvc.perform(get("/api/conversations/{c}/runs/{r}/events", conversation.toString(), run.toString()))
            .andExpect(status().isNotFound());
        mvc.perform(get("/api/conversations/{c}/runs/{r}/events", other.toString(), run.toString())
                .param("limit", "101"))
            .andExpect(status().isBadRequest());
        mvc.perform(get("/api/conversations/{c}/runs/{r}/events", other.toString(), run.toString())
                .param("after", "-1"))
            .andExpect(status().isBadRequest());
    }

    /** An empty run answers an empty page rather than a 404, and stays resumable from its own cursor. */
    @Test
    void anEmptyPageKeepsTheCursorItWasGiven() throws Exception {
        UUID conversation = conversation(project("empty"), "empty");
        UUID run = run(conversation, 1L, "nothing yet");
        mvc.perform(get("/api/conversations/{c}/runs/{r}/events", conversation.toString(), run.toString())
                .param("after", "7"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.after").value(7))
            .andExpect(jsonPath("$.nextAfter").value(7))
            .andExpect(jsonPath("$.hasMore").value(false))
            .andExpect(jsonPath("$.complete").value(false))
            .andExpect(jsonPath("$.events.length()").value(0));
    }

    /** Reasoning written before this rule existed is left alone; only the fold that builds new text ignores it. */
    @Test
    void storedReasoningIsNotRewrittenOnlyIgnoredByTheReply() {
        UUID conversation = conversation(project("legacy"), "legacy");
        UUID run = run(conversation, 1L, "legacy");
        appendText(run, 1, text("visible", null, null, null));
        appendText(run, 2, text("thought", null, null, "thought"));
        assertEquals("visible", events.concatenatedText(run));
        assertEquals(2, jdbc.queryForObject("select count(*) from event where run_id=?", Integer.class, run),
            "both stored events are still there: the rule ignores reasoning, it does not delete it");
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException(name + " is required");
        return value;
    }
}
