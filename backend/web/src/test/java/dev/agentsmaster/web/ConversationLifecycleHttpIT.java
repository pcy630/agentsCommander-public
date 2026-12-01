package dev.agentsmaster.web;

import dev.agentsmaster.persistence.OrdinarySourceRepository;
import dev.agentsmaster.persistence.testkit.OrdinaryRunFixture;
import dev.agentsmaster.web.session.ServerSessionRef;
import dev.agentsmaster.persistence.AttachmentRepository;
import dev.agentsmaster.persistence.AttachmentUploadRepository;
import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.DecisionRepository;
import dev.agentsmaster.persistence.MessageRepository;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.RepositoryException;
import dev.agentsmaster.persistence.RunEventRepository;
import dev.agentsmaster.persistence.RunJournal;
import dev.agentsmaster.persistence.TaskRunRepository;
import dev.agentsmaster.domain.RunEndReason;
import dev.agentsmaster.runtime.provider.Provider;
import dev.agentsmaster.runtime.provider.ProviderDescriptor;
import dev.agentsmaster.runtime.provider.ProviderRegistry;
import dev.agentsmaster.runner.decision.LiveDrivers;
import dev.agentsmaster.runner.run.RunCleanupService;
import dev.agentsmaster.runner.run.RunControlGate;
import dev.agentsmaster.runner.run.RunStopService;
import dev.agentsmaster.web.api.ConversationController;
import dev.agentsmaster.web.api.ConversationEventController;
import dev.agentsmaster.web.api.ConversationLifecycleService;
import dev.agentsmaster.web.api.ConversationSnapshotReader;
import dev.agentsmaster.web.api.HistoryController;
import dev.agentsmaster.web.api.MessageController;
import dev.agentsmaster.web.api.RunController;
import dev.agentsmaster.web.files.ConversationFilesController;
import dev.agentsmaster.web.files.ProjectFilesService;
import dev.agentsmaster.web.git.ConversationDirectories;
import dev.agentsmaster.runner.decision.DecisionService;
import dev.agentsmaster.runner.decision.JdbcDecisions;
import dev.agentsmaster.adapter_api.driver.DeliveryEvidence;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The conversation lifecycle against the real schema and the HTTP layer.
 *
 * <p>What only this suite can show: ordering is driven by the three user operations, a move to the recycle
 * bin preserves every row and refuses a live run, restore brings the conversation back without changing its
 * old order time, and the review aggregate is the same answerable fact in the list and in the detail.
 */
class ConversationLifecycleHttpIT {

    private JdbcTemplate admin;
    private JdbcTemplate jdbc;
    private String schema;
    private DataSource source;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private MockMvc mvc;
    private UUID actor;
    private ServerSessionRef session;
    private ProjectRepository projects;
    private ConversationRepository conversations;
    private TaskRunRepository runs;
    private DecisionRepository decisions;
    private RunJournal journal;
    private ConversationLifecycleService lifecycle;
    private MessageRepository messages;
    private ConversationSnapshotReader snapshots;
    private ConversationEventController events;

    private void database() {
        String url = required("AGENTSMASTER_TEST_JDBC_URL");
        String user = required("AGENTSMASTER_TEST_JDBC_USER");
        String password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        int version = Integer.parseInt(admin.queryForObject("show server_version_num", String.class));
        assertTrue(version >= 180000 && version < 190000, "PostgreSQL 18.x required");
        schema = "conversation_lifecycle_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + schema);
        source = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema,
            user, password);
        jdbc = new JdbcTemplate(source);
        Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
    }

    @AfterEach
    void cleanup() {
        if (events != null) events.close();
        if (schema != null) admin.execute("drop schema " + schema + " cascade");
    }

    @BeforeEach
    void fixture() {
        database();
        actor = UUID.randomUUID();
        session = ImportAuthorityFixture.consoleSession(jdbc, actor);
        var transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
        projects = new ProjectRepository(jdbc);
        conversations = new ConversationRepository(jdbc);
        runs = new TaskRunRepository(jdbc);
        decisions = new DecisionRepository(jdbc);
        journal = new RunJournal(jdbc, transactions);
        lifecycle = new ConversationLifecycleService(jdbc, transactions, conversations);
        var providers = new ProviderRegistry(List.of(new StubProvider("codex")));
        var gate = new RunControlGate();
        var cleanup = new RunCleanupService(RunCleanupService.Store.of(runs, journal), new NoSupervisor(), gate);
        var stops = new RunStopService(runs, new LiveDrivers(), gate, cleanup);
        messages = new MessageRepository(jdbc);
        snapshots = new ConversationSnapshotReader(conversations, projects, runs, messages, decisions,
            new AttachmentRepository(jdbc), new AttachmentUploadRepository(jdbc), new RunEventRepository(jdbc),
            new DataSourceTransactionManager(source));
        events = new ConversationEventController(conversations, projects, runs, snapshots,
            new RunEventRepository(jdbc));
        var decisionService = new DecisionService(new JdbcDecisions(decisions),
            (runId, nativeRef, value) -> java.util.concurrent.CompletableFuture.completedFuture(
                DeliveryEvidence.written("conversation-lifecycle-it")));
        mvc = MockMvcBuilders.standaloneSetup(
                new ConversationController(projects, conversations, providers,
                    new dev.agentsmaster.persistence.ProviderCatalogRepository(jdbc), lifecycle,
                    new OrdinarySourceRepository(jdbc), ImportAuthorityFixture.verifier(jdbc), transactions, source),
                new MessageController(conversations, projects, journal, providers, new OrdinarySourceRepository(jdbc),
                    ImportAuthorityFixture.verifier(jdbc), transactions, source, jdbc),
                new RunController(runs, conversations, stops),
                new HistoryController(conversations, messages, new AttachmentRepository(jdbc),
                    new AttachmentUploadRepository(jdbc), new RunEventRepository(jdbc)),
                new ConversationFilesController(new ProjectFilesService(
                    new ConversationDirectories(conversations, projects))),
                events,
                new DecisionController(decisionService))
            .setControllerAdvice(new ContractErrorAdvice())
            .setMessageConverters(new JacksonJsonHttpMessageConverter(JsonMapper.builder().build()))
            .build();
    }


    // ---------------------------------------------------------------- ordering

    @Test
    void listIsOrderedByTheLastUserOperationNotByCreation() throws Exception {
        UUID projectId = project();
        String first = conversation(projectId);
        Thread.sleep(5);
        String second = conversation(projectId);

        submit(first, "hello", "order-key");

        JsonNode rows = list(projectId, false);
        assertEquals(first, rows.get(0).path("conversationId").asString(),
            "the conversation a user just sent to must be the first row, not the newest created");
        assertEquals(second, rows.get(1).path("conversationId").asString());
    }

    @Test
    void legacyTouchReturnsTheConversationWithoutMovingTheOrderTime() throws Exception {
        UUID projectId = project();
        String first = conversation(projectId);
        Thread.sleep(5);
        String second = conversation(projectId);
        assertEquals(second, list(projectId, false).get(0).path("conversationId").asString());
        Instant before = Instant.parse(detail(first).path("lastUsedAt").asString());

        String touched = mvc.perform(post("/api/conversations/" + first + "/touch")
                .requestAttr("agentsmaster.actorId", actor)
                .header("X-CSRF-Token", "token"))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        JsonNode row = JSON.readTree(touched);
        assertEquals(first, row.path("conversationId").asString());
        assertEquals(before, Instant.parse(row.path("lastUsedAt").asString()),
            "the compatibility route must not turn a click into a new user operation");
        assertEquals(second, list(projectId, false).get(0).path("conversationId").asString(),
            "a click does not reorder the rail");

        String again = mvc.perform(post("/api/conversations/" + first + "/touch")
                .requestAttr("agentsmaster.actorId", actor)
                .header("X-CSRF-Token", "token"))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        assertEquals(before, Instant.parse(JSON.readTree(again).path("lastUsedAt").asString()),
            "repeating the compatibility route still writes no order time");
    }

    @Test
    void replayAndRefusedAdmissionDoNotMoveTheOrderTime() throws Exception {
        UUID projectId = project();
        String conversationId = conversation(projectId);
        submit(conversationId, "first", "replay-key");
        Instant admitted = Instant.parse(detail(conversationId).path("lastUsedAt").asString());

        Thread.sleep(5);
        submit(conversationId, "first", "replay-key");
        assertEquals(admitted, Instant.parse(detail(conversationId).path("lastUsedAt").asString()),
            "a replayed idempotency key is the same message, not a new user operation");

        Thread.sleep(5);
        mvc.perform(post("/api/conversations/" + conversationId + "/messages")
                .with(ImportAuthorityFixture.authenticatedAdministrator(session))
                .header("X-CSRF-Token", "token")
                .header("Idempotency-Key", "refused-key")
                .contentType("application/json")
                .content(JSON.writeValueAsString(Map.of("text", ""))))
            .andExpect(status().isBadRequest());
        assertEquals(admitted, Instant.parse(detail(conversationId).path("lastUsedAt").asString()),
            "a refused admission rolls its timestamp back with the rest of the transaction");
    }

    @Test
    void everyNewMessageMovesTheOrderTimeButDecisionAcceptanceDoesNot() throws Exception {
        UUID projectId = project();
        String conversationId = conversation(projectId);

        submit(conversationId, "first", "message-one");
        Instant firstMessage = Instant.parse(detail(conversationId).path("lastUsedAt").asString());
        Thread.sleep(5);
        // A second, different message is a new user operation, not only the conversation's first ever send.
        submit(conversationId, "second", "message-two");
        Instant secondMessage = Instant.parse(detail(conversationId).path("lastUsedAt").asString());
        assertTrue(secondMessage.isAfter(firstMessage),
            "every accepted new message moves the conversation, not only the first one");

        Thread.sleep(5);
        submit(conversationId, "second", "message-two");
        assertEquals(secondMessage, Instant.parse(detail(conversationId).path("lastUsedAt").asString()),
            "a replay of the same key is not a new operation");
        Thread.sleep(5);
        mvc.perform(post("/api/conversations/" + conversationId + "/messages")
                .with(ImportAuthorityFixture.authenticatedAdministrator(session))
                .header("X-CSRF-Token", "token")
                .header("Idempotency-Key", "message-two")
                .contentType("application/json")
                .content(JSON.writeValueAsString(Map.of("text", "different body"))))
            .andExpect(status().isConflict());
        assertEquals(secondMessage, Instant.parse(detail(conversationId).path("lastUsedAt").asString()),
            "a conflicting body under a used key is refused and does not move the time");

        // Claim the existing first turn so the measured interval contains no third user message.
        UUID runId = jdbc.queryForObject("select run_id from task_run where conversation_id=? and idempotency_key=?",
            UUID.class, UUID.fromString(conversationId), "message-one");
        assertTrue(runs.markStarted(runId));
        UUID one = UUID.randomUUID();
        UUID two = UUID.randomUUID();
        decisions.insert(one, runId, JSON.readTree("{\"id\":1}"), "permission",
            "One?", JSON.readTree("[]"), JSON.readTree("[]"));
        decisions.insert(two, runId, JSON.readTree("{\"id\":2}"), "permission",
            "Two?", JSON.readTree("[]"), JSON.readTree("[]"));
        Thread.sleep(5);
        assertEquals(DecisionRepository.Claim.CLAIMED, decisions.claimForAnswer(runId, one));
        assertEquals(secondMessage, Instant.parse(detail(conversationId).path("lastUsedAt").asString()),
            "the first acceptance of a decision does not move the order time");
        Thread.sleep(5);
        assertEquals(DecisionRepository.Claim.CLAIMED, decisions.claimForAnswer(runId, two));
        assertEquals(secondMessage, Instant.parse(detail(conversationId).path("lastUsedAt").asString()),
            "a second first acceptance also does not move the order time");
        Thread.sleep(5);
        assertEquals(DecisionRepository.Claim.NOT_QUEUED, decisions.claimForAnswer(runId, one));
        assertEquals(secondMessage, Instant.parse(detail(conversationId).path("lastUsedAt").asString()),
            "a SENDING repeat is not a second acceptance");
    }

    @Test
    void backgroundRunChangesDoNotMoveTheOrderTime() throws Exception {
        UUID projectId = project();
        String conversationId = conversation(projectId);
        submit(conversationId, "hello", "background-key");
        Instant admitted = Instant.parse(detail(conversationId).path("lastUsedAt").asString());
        Thread.sleep(5);

        jdbc.update("update task_run set state='RUNNING', started_at=now() where conversation_id=?",
            UUID.fromString(conversationId));
        jdbc.update("update conversation set updated_at=now() where conversation_id=?",
            UUID.fromString(conversationId));

        assertEquals(admitted, Instant.parse(detail(conversationId).path("lastUsedAt").asString()),
            "updated_at and run state are not user operations");
    }

    // ---------------------------------------------------------------- recycle bin

    @Test
    void deletingAConversationMovesItToTheRecycleBinAndKeepsItsHistory() throws Exception {
        UUID projectId = project();
        String conversationId = conversation(projectId);
        submit(conversationId, "please keep this", "trash-key");
        finishRuns(conversationId);
        UUID runId = jdbc.queryForObject("select run_id from task_run where conversation_id=?",
            UUID.class, UUID.fromString(conversationId));
        decisions.insert(UUID.randomUUID(), runId, JSON.readTree("{\"id\":1}"), "permission",
            "Allow?", JSON.readTree("[]"), JSON.readTree("[]"));

        mvc.perform(delete("/api/conversations/" + conversationId)
                .requestAttr("agentsmaster.actorId", actor)
                .header("X-CSRF-Token", "token"))
            .andExpect(status().isNoContent());

        assertEquals(0, list(projectId, false).size(), "a trashed conversation is not in the active list");
        JsonNode trashed = list(projectId, true);
        assertEquals(conversationId, trashed.get(0).path("conversationId").asString());
        assertFalse(trashed.get(0).get("deletedAt").isNull(),
            "a trashed conversation serializes the moment it was moved");
        assertFalse(trashed.get(0).path("awaitingReview").asBoolean(),
            "a trashed conversation cannot ask for a review");

        mvc.perform(get("/api/conversations/" + conversationId).requestAttr("agentsmaster.actorId", actor))
            .andExpect(status().isNotFound());
        assertEquals(1, count("select count(*) from message where conversation_id=?", UUID.fromString(conversationId)),
            "trashing keeps the history; it is not a hard delete");
        assertEquals(1, count("select count(*) from task_run where conversation_id=?", UUID.fromString(conversationId)));
        assertEquals(1, count("select count(*) from decision where run_id=?", runId));

        // Repeating the move is the same intent and does not rewrite the deletion time.
        String deletion = detailIncludingDeleted(conversationId).path("deletedAt").asString();
        Thread.sleep(5);
        mvc.perform(delete("/api/conversations/" + conversationId)
                .requestAttr("agentsmaster.actorId", actor)
                .header("X-CSRF-Token", "token"))
            .andExpect(status().isNoContent());
        assertEquals(deletion, detailIncludingDeleted(conversationId).path("deletedAt").asString());

        mvc.perform(post("/api/conversations/" + conversationId + "/restore")
                .requestAttr("agentsmaster.actorId", actor)
                .header("X-CSRF-Token", "token"))
            .andExpect(status().isOk());
        mvc.perform(get("/api/conversations/" + conversationId).requestAttr("agentsmaster.actorId", actor))
            .andExpect(status().isOk());
        assertEquals(1, list(projectId, false).size());
        assertTrue(list(projectId, true).isEmpty());
    }

    @Test
    void aLiveRunRefusesTheMoveAndTheMoveLeavesEveryRowAlone() throws Exception {
        UUID projectId = project();
        String conversationId = conversation(projectId);
        submit(conversationId, "still running", "live-key");

        mvc.perform(delete("/api/conversations/" + conversationId)
                .requestAttr("agentsmaster.actorId", actor)
                .header("X-CSRF-Token", "token"))
            .andExpect(status().isConflict());

        assertTrue(detail(conversationId).get("deletedAt").isNull(), "the refused move changed no row");
        assertEquals(1, count("select count(*) from task_run where conversation_id=?", UUID.fromString(conversationId)));
        assertEquals(1, count("select count(*) from message where conversation_id=?", UUID.fromString(conversationId)));
    }

    @Test
    void aTrashedConversationRefusesEveryContentAndWriteEntryUntilRestored() throws Exception {
        UUID projectId = project();
        String conversationId = conversation(projectId);
        submit(conversationId, "hello", "guarded-key");
        finishRuns(conversationId);
        trash(conversationId);

        mvc.perform(post("/api/conversations/" + conversationId + "/touch")
                .requestAttr("agentsmaster.actorId", actor)
                .header("X-CSRF-Token", "token"))
            .andExpect(status().isNotFound());
        mvc.perform(post("/api/conversations/" + conversationId + "/messages")
                .with(ImportAuthorityFixture.authenticatedAdministrator(session))
                .header("X-CSRF-Token", "token")
                .header("Idempotency-Key", "after-trash")
                .contentType("application/json")
                .content(JSON.writeValueAsString(Map.of("text", "should not start"))))
            .andExpect(status().isNotFound());
        // A successful message of the same conversation cannot be replayed through a trashed row either:
        // the replay path checks the parent before returning the original receipt.
        mvc.perform(post("/api/conversations/" + conversationId + "/messages")
                .with(ImportAuthorityFixture.authenticatedAdministrator(session))
                .header("X-CSRF-Token", "token")
                .header("Idempotency-Key", "guarded-key")
                .contentType("application/json")
                .content(JSON.writeValueAsString(Map.of("text", "hello"))))
            .andExpect(status().isNotFound());
        mvc.perform(put("/api/conversations/" + conversationId + "/execution")
                .requestAttr("agentsmaster.actorId", actor)
                .header("X-CSRF-Token", "token")
                .contentType("application/json")
                .content(JSON.writeValueAsString(Map.of("modelId", "x"))))
            .andExpect(status().isNotFound());
        assertEquals(1, count("select count(*) from task_run where conversation_id=?", UUID.fromString(conversationId)),
            "no run was admitted into the bin");

        String restored = mvc.perform(post("/api/conversations/" + conversationId + "/restore")
                .requestAttr("agentsmaster.actorId", actor)
                .header("X-CSRF-Token", "token"))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        assertTrue(JSON.readTree(restored).get("deletedAt").isNull(),
            "restore returns an explicit null deletedAt, not an omitted field");
        String before = detail(conversationId).path("lastUsedAt").asString();
        assertEquals(before, JSON.readTree(restored).path("lastUsedAt").asString(),
            "restore is not an explicit open and keeps the old order time");

        // Restoring an active conversation is idempotent and still does not move the time.
        mvc.perform(post("/api/conversations/" + conversationId + "/restore")
                .requestAttr("agentsmaster.actorId", actor)
                .header("X-CSRF-Token", "token"))
            .andExpect(status().isOk());
        assertEquals(before, detail(conversationId).path("lastUsedAt").asString());
    }

    @Test
    void everyReadEntryOfATrashedConversationIs404IncludingTheSnapshotAndTheFiles() throws Exception {
        UUID projectId = project();
        String conversationId = conversation(projectId);
        UUID runId = openRun(projectId, UUID.fromString(conversationId));
        finishRuns(conversationId);
        trash(conversationId);

        mvc.perform(get("/api/conversations/" + conversationId + "/history")
                .requestAttr("agentsmaster.actorId", actor))
            .andExpect(status().isNotFound());
        mvc.perform(get("/api/conversations/" + conversationId + "/files")
                .requestAttr("agentsmaster.actorId", actor))
            .andExpect(status().isNotFound());
        mvc.perform(post("/api/conversations/" + conversationId + "/files/download")
                .requestAttr("agentsmaster.actorId", actor)
                .header("X-CSRF-Token", "token")
                .contentType("application/json")
                .content("{\"paths\":[\"notes.txt\"]}"))
            .andExpect(status().isNotFound());
        mvc.perform(get("/api/conversations/" + conversationId + "/events")
                .requestAttr("agentsmaster.actorId", actor))
            .andExpect(status().isNotFound());
        // A trashed conversation is invisible to the SSE route too, and the refusal keeps the JSON
        // contract even though the client asks for text/event-stream.
        mvc.perform(get("/api/conversations/" + conversationId + "/events")
                .param("runId", runId.toString())
                .accept(org.springframework.http.MediaType.TEXT_EVENT_STREAM)
                .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor)
                .requestAttr(TrustedActor.STREAM_SESSION_ATTRIBUTE,
                    new TrustedActor.StreamSession(actor, () -> true)))
            .andExpect(status().isNotFound())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                .contentTypeCompatibleWith(org.springframework.http.MediaType.APPLICATION_JSON))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath(
                "$.code").value("NOT_FOUND"));
        // The direct call still proves the repository-level guard behind the HTTP route; the HTTP 404/JSON
        // behavior for this trashed SSE request is asserted immediately above.
        var streamRequest = new org.springframework.mock.web.MockHttpServletRequest();
        streamRequest.setAttribute(TrustedActor.ACTOR_ATTRIBUTE, actor);
        streamRequest.setAttribute(TrustedActor.STREAM_SESSION_ATTRIBUTE,
            new TrustedActor.StreamSession(actor, () -> true));
        var streamRefused = org.junit.jupiter.api.Assertions.assertThrows(RepositoryException.class,
            () -> events.stream(streamRequest, UUID.fromString(conversationId), runId, 0));
        assertEquals(dev.agentsmaster.adapter_api.ErrorCode.NOT_FOUND, streamRefused.code());
        // The repository reader and the HTTP route cannot disagree: both refuse the trashed conversation.
        var refused = org.junit.jupiter.api.Assertions.assertThrows(RepositoryException.class,
            () -> snapshots.read(UUID.fromString(conversationId), 50));
        assertEquals(dev.agentsmaster.adapter_api.ErrorCode.NOT_FOUND, refused.code());
    }

    @Test
    void aDeliveredAnswerReplayCannotReopenATrashedConversation() throws Exception {
        UUID projectId = project();
        String conversationId = conversation(projectId);
        UUID runId = openRun(projectId, UUID.fromString(conversationId));
        UUID decisionId = UUID.randomUUID();
        decisions.insert(decisionId, runId, JSON.readTree("{\"id\":1}"), "permission",
            "Allow once?", JSON.readTree("[{\"id\":\"allow\",\"label\":\"Allow once\"}]"),
            JSON.readTree("[]"));
        jdbc.update("update decision set delivery_state='DELIVERED', "
                + "answer='{\"kind\":\"permission\",\"optionId\":\"allow\"}'::jsonb, answered_at=now() "
                + "where decision_id=?", decisionId);
        finishRuns(conversationId);

        // On an active conversation the same answer replays; the trashed one must not expose that path.
        mvc.perform(post("/api/decisions/" + decisionId + "/answer")
                .requestAttr("agentsmaster.actorId", actor)
                .contentType("application/json")
                .content("{\"answer\":{\"optionId\":\"allow\"}}"))
            .andExpect(status().isAccepted());

        trash(conversationId);
        mvc.perform(post("/api/decisions/" + decisionId + "/answer")
                .requestAttr("agentsmaster.actorId", actor)
                .contentType("application/json")
                .content("{\"answer\":{\"optionId\":\"allow\"}}"))
            .andExpect(status().isNotFound());
    }

    @Test
    void aTrashedConversationHidesItsRunAndRefusesStop() throws Exception {
        UUID projectId = project();
        String conversationId = conversation(projectId);
        UUID runId = openRun(projectId, UUID.fromString(conversationId));
        finishRuns(conversationId);
        trash(conversationId);

        mvc.perform(get("/api/runs/" + runId).requestAttr("agentsmaster.actorId", actor))
            .andExpect(status().isNotFound());
        mvc.perform(post("/api/runs/" + runId + "/stop")
                .requestAttr("agentsmaster.actorId", actor)
                .header("X-CSRF-Token", "token"))
            .andExpect(status().isNotFound());
    }

    @Test
    void theWriteAndHeaderGuardsArePartOfTheContract() throws Exception {
        UUID projectId = project();
        String conversationId = conversation(projectId);

        mvc.perform(delete("/api/conversations/" + conversationId)
                .requestAttr("agentsmaster.actorId", actor))
            .andExpect(status().isBadRequest());
        mvc.perform(post("/api/conversations/" + conversationId + "/touch")
                .requestAttr("agentsmaster.actorId", actor))
            .andExpect(status().isBadRequest());
        mvc.perform(post("/api/conversations/" + UUID.randomUUID() + "/restore")
                .requestAttr("agentsmaster.actorId", actor)
                .header("X-CSRF-Token", "token"))
            .andExpect(status().isNotFound());
        mvc.perform(delete("/api/conversations/" + UUID.randomUUID())
                .requestAttr("agentsmaster.actorId", actor)
                .header("X-CSRF-Token", "token"))
            .andExpect(status().isNotFound());
    }

    // ---------------------------------------------------------------- review dot

    @Test
    void listDetailAndSnapshotSerializeDeletedAtAsAnExplicitNull() throws Exception {
        UUID projectId = project();
        String conversationId = conversation(projectId);
        var snapshot = new dev.agentsmaster.web.api.ConversationSnapshotReader(conversations, projects, runs,
            new dev.agentsmaster.persistence.MessageRepository(jdbc), decisions,
            new dev.agentsmaster.persistence.AttachmentRepository(jdbc),
            new dev.agentsmaster.persistence.AttachmentUploadRepository(jdbc), new RunEventRepository(jdbc),
            new DataSourceTransactionManager(source)).read(UUID.fromString(conversationId), 50);
        String serialized = JSON.writeValueAsString(snapshot);
        assertTrue(serialized.contains("\"deletedAt\":null"),
            "the snapshot projection must not omit a null trash marker: " + serialized);
        assertTrue(JSON.readTree(serialized).path("conversation").path("deletedAt").isNull());
        assertEquals("null", list(projectId, false).get(0).get("deletedAt").toString());
        assertEquals("null", detail(conversationId).get("deletedAt").toString());
    }

    @Test
    void listAndDetailCarryTheSameAnswerableReviewFact() throws Exception {
        UUID projectId = project();
        String conversationId = conversation(projectId);
        UUID runId = openRun(projectId, UUID.fromString(conversationId));
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        decisions.insert(first, runId, JSON.readTree("{\"id\":1}"), "permission",
            "Allow the command?", JSON.readTree("[{\"optionId\":\"allow\",\"label\":\"Allow\"}]"),
            JSON.readTree("[]"));
        decisions.insert(second, runId, JSON.readTree("{\"id\":2}"), "permission",
            "Allow the next command?", JSON.readTree("[]"), JSON.readTree("[]"));

        JsonNode listed = list(projectId, false).get(0);
        assertTrue(listed.path("awaitingReview").asBoolean(),
            "an answerable QUEUED decision is a pending review for the list");
        assertNotNull(listed.get("lastUsedAt"));
        assertNotNull(listed.get("deletedAt"));
        assertTrue(listed.get("deletedAt").isNull(),
            "an active conversation serializes deletedAt as an explicit null");
        JsonNode detail = detail(conversationId);
        assertTrue(detail.path("awaitingReview").asBoolean(),
            "detail and list use the same pending-review fact");
        assertTrue(detail.get("deletedAt").isNull(),
            "the detail carries the same explicit null");

        // SENDING means the answer was accepted: the dot clears even before delivery is recorded.
        jdbc.update("update decision set delivery_state='SENDING' where decision_id=?", first);
        assertTrue(list(projectId, false).get(0).path("awaitingReview").asBoolean(),
            "one question is still answerable");

        jdbc.update("update decision set delivery_state='SENDING' where decision_id=?", second);
        assertFalse(list(projectId, false).get(0).path("awaitingReview").asBoolean(),
            "no QUEUED question is left; the user owes nothing even while delivery is in flight");

        // A late failure that returns a question to QUEUED must light the dot again.
        jdbc.update("update decision set delivery_state='QUEUED' where decision_id=?", first);
        assertTrue(list(projectId, false).get(0).path("awaitingReview").asBoolean());

        // A delivered answer and a run that ended are both no longer answerable.
        jdbc.update("update decision set delivery_state='DELIVERED', answer='{\"optionId\":\"allow\"}'::jsonb, "
            + "answered_at=now() where decision_id=?", first);
        assertFalse(list(projectId, false).get(0).path("awaitingReview").asBoolean());
        assertEquals(false, detail(conversationId).path("awaitingReview").asBoolean());
    }

    @Test
    void aQueuedDecisionOfAnEndedRunIsNotAReviewRequest() throws Exception {
        UUID projectId = project();
        String conversationId = conversation(projectId);
        UUID runId = openRun(projectId, UUID.fromString(conversationId));
        decisions.insert(UUID.randomUUID(), runId, JSON.readTree("{\"id\":1}"), "permission",
            "Allow?", JSON.readTree("[]"), JSON.readTree("[]"));
        assertEquals(true, list(projectId, false).get(0).path("awaitingReview").asBoolean());

        finishRuns(conversationId);
        assertEquals(false, list(projectId, false).get(0).path("awaitingReview").asBoolean(),
            "a question of a run that ended is history, not something the user can answer");
    }

    @Test
    void aStoppingRunAndAnOldRunOutsideTheRecentPageDoNotLieAboutTheReviewFact() throws Exception {
        UUID projectId = project();
        String conversationId = conversation(projectId);
        UUID stopped = openRun(projectId, UUID.fromString(conversationId));
        jdbc.update("update task_run set state='STOPPING' where run_id=?", stopped);
        decisions.insert(UUID.randomUUID(), stopped, JSON.readTree("{\"id\":1}"), "permission",
            "Allow?", JSON.readTree("[]"), JSON.readTree("[]"));
        assertEquals(false, list(projectId, false).get(0).path("awaitingReview").asBoolean(),
            "a stopping process is not answerable even when its row still says QUEUED");

        UUID older = openRun(projectId, UUID.fromString(conversationId));
        decisions.insert(UUID.randomUUID(), older, JSON.readTree("{\"id\":2}"), "permission",
            "Allow the old one?", JSON.readTree("[]"), JSON.readTree("[]"));
        // Push the live run outside the snapshot's recent-20 page: the review aggregate is a real EXISTS,
        // not a derivation from the page of run rows.
        var signed = new OrdinaryRunFixture(jdbc);
        for (int index = 0; index < 20; index++) {
            UUID ended = UUID.randomUUID();
            signed.reserve(journal, ended, projectId, UUID.fromString(conversationId), "old",
                JSON.readTree("{}"), "ended-" + ended, "ended-unit-" + ended);
            // Cancel the younger queued turn while the older live turn retains the conversation.
            assertTrue(runs.requestStop(ended).isPresent());
            assertTrue(journal.settle(ended, dev.agentsmaster.domain.RunEndReason.CANCELLED, null).isPresent());
        }
        assertEquals(true, list(projectId, false).get(0).path("awaitingReview").asBoolean(),
            "an answerable question of an older run still counts");
    }

    @Test
    void aMoveCannotDeadlockWithASettlementOrANativeSessionWrite() throws Exception {
        // Trash locks the conversation and reads task_run without locking a run row; settle and
        // recordNativeSession lock the run and then reach the conversation. That asymmetry is intentional:
        // the reader never waits on a run row, so the run -> conversation writers cannot form a cycle.
        var pool = Executors.newFixedThreadPool(2);
        try {
            UUID projectId = project();
            String conversationId = conversation(projectId);
            UUID runId = openRun(projectId, UUID.fromString(conversationId));
            var start = new CountDownLatch(1);
            var settle = pool.submit(() -> {
                start.await();
                return journal.settle(runId, RunEndReason.COMPLETED, "ok").isPresent();
            });
            var move = pool.submit(() -> {
                start.await();
                try { lifecycle.trash(UUID.fromString(conversationId)); return "trashed"; }
                catch (RepositoryException refused) { return refused.code().name(); }
            });
            start.countDown();
            boolean settled = settle.get(15, java.util.concurrent.TimeUnit.SECONDS);
            String moved = move.get(15, java.util.concurrent.TimeUnit.SECONDS);
            assertTrue(settled, "the settlement completed instead of deadlocking");
            if ("trashed".equals(moved)) {
                assertEquals(0, count("select count(*) from task_run where conversation_id=? and state <> 'ENDED'",
                    UUID.fromString(conversationId)), "after the move there is no live run");
            } else {
                assertEquals("STATE_CONFLICT", moved, "trash lost to the still-running row");
            }

            String second = conversation(projectId);
            UUID nativeRun = openRun(projectId, UUID.fromString(second));
            var startNative = new CountDownLatch(1);
            var nativeWrite = pool.submit(() -> {
                startNative.await();
                return journal.recordNativeSession(nativeRun, "native-session-1");
            });
            var nativeMove = pool.submit(() -> {
                startNative.await();
                try { lifecycle.trash(UUID.fromString(second)); return "trashed"; }
                catch (RepositoryException refused) { return refused.code().name(); }
            });
            startNative.countDown();
            assertTrue(nativeWrite.get(15, java.util.concurrent.TimeUnit.SECONDS),
                "the native session write completed instead of deadlocking");
            assertEquals("STATE_CONFLICT", nativeMove.get(15, java.util.concurrent.TimeUnit.SECONDS),
                "a live run still refuses the move");
        } finally {
            pool.shutdownNow();
        }
    }

    // ---------------------------------------------------------------- concurrency

    @Test
    void aMoveAndAnAdmissionCannotBothWin() throws Exception {
        UUID projectId = project();
        String conversationId = conversation(projectId);
        UUID conversationUuid = UUID.fromString(conversationId);
        var start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<String> move = pool.submit(() -> {
                start.await();
                try { lifecycle.trash(conversationUuid); return "trashed"; }
                catch (RepositoryException refused) { return refused.code().name(); }
            });
            Future<String> admit = pool.submit(() -> {
                start.await();
                try {
                    new OrdinaryRunFixture(jdbc).reserve(journal, projectId, conversationUuid, "racing message",
                        JSON.readTree("{}"), "race-" + UUID.randomUUID(), "unit-" + UUID.randomUUID());
                    return "admitted";
                } catch (RepositoryException refused) { return refused.code().name(); }
            });
            start.countDown();
            String moved = move.get();
            String admitted = admit.get();

            if ("trashed".equals(moved)) {
                assertEquals("NOT_FOUND", admitted,
                    "an admission that lost to the move must be refused, not admitted into the bin");
                assertEquals(0, count("select count(*) from task_run where conversation_id=? and state <> 'ENDED'",
                    conversationUuid), "the bin holds no live run");
            } else {
                assertEquals("STATE_CONFLICT", moved,
                    "a move that lost to an admission must see the new live run");
                assertTrue(detail(conversationId).get("deletedAt").isNull());
                assertEquals(1, count("select count(*) from task_run where conversation_id=?", conversationUuid));
            }
        } finally {
            pool.shutdownNow();
        }
    }

    // ---------------------------------------------------------------- helpers

    private JsonNode list(UUID projectId, boolean deleted) throws Exception {
        var request = get("/api/projects/" + projectId + "/conversations")
            .requestAttr("agentsmaster.actorId", actor);
        if (deleted) request.param("deleted", "true");
        String body = mvc.perform(request).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        return JSON.readTree(body);
    }

    private JsonNode detail(String conversationId) throws Exception {
        String body = mvc.perform(get("/api/conversations/" + conversationId)
                .requestAttr("agentsmaster.actorId", actor))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        return JSON.readTree(body);
    }

    private JsonNode detailIncludingDeleted(String conversationId) {
        return JSON.valueToTree(conversations.findIncludingDeleted(UUID.fromString(conversationId)).orElseThrow());
    }

    private void trash(String conversationId) throws Exception {
        mvc.perform(delete("/api/conversations/" + conversationId)
                .requestAttr("agentsmaster.actorId", actor)
                .header("X-CSRF-Token", "token"))
            .andExpect(status().isNoContent());
    }

    private UUID project() {
        UUID id = UUID.randomUUID();
        projects.insert(id, "p-" + id, "target/lifecycle-" + id, null, "codex", null);
        return id;
    }

    private String conversation(UUID projectId) throws Exception {
        var created = mvc.perform(post("/api/conversations")
                .with(ImportAuthorityFixture.authenticatedAdministrator(session))
                .header("X-CSRF-Token", "token")
                .contentType("application/json")
                .content(JSON.writeValueAsString(Map.of("projectId", projectId, "providerId", "codex"))))
            .andExpect(status().isCreated())
            .andReturn();
        String id = JSON.readTree(created.getResponse().getContentAsString()).path("conversationId").asString();
        jdbc.update("update conversation set execution_state='LEGACY' where conversation_id=?",
            UUID.fromString(id));
        return id;
    }

    private void submit(String conversationId, String text, String key) throws Exception {
        mvc.perform(post("/api/conversations/" + conversationId + "/messages")
                .with(ImportAuthorityFixture.authenticatedAdministrator(session))
                .header("X-CSRF-Token", "token")
                .header("Idempotency-Key", key)
                .contentType("application/json")
                .content(JSON.writeValueAsString(Map.of("text", text,
                    "execution", Map.of("approvalMode", "on-request")))))
            .andExpect(status().isAccepted());
    }

    private void finishRuns(String conversationId) {
        jdbc.update("update task_run set state='ENDED', end_reason='COMPLETED', ended_at=now() "
            + "where conversation_id=?", UUID.fromString(conversationId));
    }

    private UUID openRun(UUID projectId, UUID conversationId) {
        UUID runId = UUID.randomUUID();
        new OrdinaryRunFixture(jdbc).reserve(journal, runId, projectId, conversationId, "question",
            JSON.readTree("{\"providerId\":\"codex\"}"), "run-" + runId, "unit-" + runId);
        assertTrue(runs.markStarted(runId));
        return runId;
    }

    private int count(String sql, Object... arguments) {
        Integer value = jdbc.queryForObject(sql, Integer.class, arguments);
        return value == null ? 0 : value;
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException(name + " is required");
        return value;
    }

    private record StubProvider(String providerId) implements Provider {
        @Override public ProviderDescriptor descriptor() {
            return new ProviderDescriptor(providerId, providerId, "test", "true", List.of("on-request"), dev.agentsmaster.adapter_api.ExecutionPolicyMappings.CODEX_TEMPLATE, java.util.Map.of(), null);
        }
        @Override public dev.agentsmaster.runtime.process.LaunchSpec launchSpec(
                dev.agentsmaster.runtime.provider.LaunchRequest request) {
            throw new UnsupportedOperationException("no provider is launched in this IT");
        }
        @Override public dev.agentsmaster.adapter_api.driver.AgentDriver createDriver(
                dev.agentsmaster.runtime.RuntimeIo io,
                dev.agentsmaster.adapter_api.driver.AgentSignalSink sink) {
            throw new UnsupportedOperationException("no provider is launched in this IT");
        }
    }

    private static final class NoSupervisor implements dev.agentsmaster.runtime.process.ProcessSupervisor {
        @Override public dev.agentsmaster.runtime.process.RunHandle launch(
                String runId, dev.agentsmaster.runtime.process.LaunchSpec spec) {
            throw new UnsupportedOperationException("no supervisor in this IT");
        }
        @Override public dev.agentsmaster.runtime.process.StopOutcome stop(String runId) {
            throw new UnsupportedOperationException("no supervisor in this IT");
        }
        @Override public dev.agentsmaster.runtime.process.EndFacts endFacts(String runId) {
            return dev.agentsmaster.runtime.process.EndFacts.unknown();
        }
    }
}
