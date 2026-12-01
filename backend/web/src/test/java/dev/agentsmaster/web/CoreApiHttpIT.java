package dev.agentsmaster.web;

import dev.agentsmaster.persistence.OrdinarySourceRepository;
import dev.agentsmaster.web.session.ServerSessionRef;
import dev.agentsmaster.adapter_api.driver.DeliveryEvidence;
import dev.agentsmaster.persistence.*;
import dev.agentsmaster.runner.decision.DecisionService;
import dev.agentsmaster.runner.decision.JdbcDecisions;
import dev.agentsmaster.runner.decision.LiveDrivers;
import dev.agentsmaster.runner.run.RunStopService;
import dev.agentsmaster.runtime.process.EndFacts;
import dev.agentsmaster.runtime.process.LaunchSpec;
import dev.agentsmaster.runtime.process.ProcessSupervisor;
import dev.agentsmaster.runtime.process.RunHandle;
import dev.agentsmaster.runtime.process.StopOutcome;
import dev.agentsmaster.runtime.provider.Provider;
import dev.agentsmaster.runtime.provider.ProviderRegistry;
import dev.agentsmaster.web.api.*;
import dev.agentsmaster.web.imports.ProjectImportService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * The converged core API against the real schema (card T2.1).
 *
 * <p>What only this suite can show: the eight route groups speak the new model end to end — a directory
 * becomes a project, a project owns conversations, a message admits exactly one queued run with its
 * frozen selection, the snapshot and the history read that run back, and a stop answers what it achieved.
 */
class CoreApiHttpIT {

    private JdbcTemplate admin;
    private JdbcTemplate jdbc;
    private String schema;
    private javax.sql.DataSource source;
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final List<Path> directories = new ArrayList<>();

    private MockMvc mvc;
    private UUID actor;
    private ServerSessionRef session;
    private Path directory;
    private ProjectRepository projects;
    private ConversationRepository conversations;
    private TaskRunRepository runs;
    private RunJournal journal;
    private MessageRepository messages;
    private DecisionRepository decisions;

    private void database() {
        String url = required("AGENTSMASTER_TEST_JDBC_URL");
        String user = required("AGENTSMASTER_TEST_JDBC_USER");
        String password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        int version = Integer.parseInt(admin.queryForObject("show server_version_num", String.class));
        assertTrue(version >= 180000 && version < 190000, "PostgreSQL 18.x required");
        schema = "core_api_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + schema);
        source = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema,
            user, password);
        jdbc = new JdbcTemplate(source);
        Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
    }

    @AfterEach
    void cleanup() throws Exception {
        if (schema != null) admin.execute("drop schema " + schema + " cascade");
        for (Path directory : directories) Files.deleteIfExists(directory);
    }

    @BeforeEach
    void fixture() throws Exception {
        database();
        actor = UUID.randomUUID();
        session = ImportAuthorityFixture.consoleSession(jdbc, actor);
        directory = Path.of("target", "core-api-it", UUID.randomUUID().toString()).toAbsolutePath().normalize();
        Files.createDirectories(directory);
        directories.add(directory);

        var transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
        projects = new ProjectRepository(jdbc);
        conversations = new ConversationRepository(jdbc);
        runs = new TaskRunRepository(jdbc);
        journal = new RunJournal(jdbc, transactions);
        messages = new MessageRepository(jdbc);

        var gate = new dev.agentsmaster.runner.run.RunControlGate();
        var cleanup = new dev.agentsmaster.runner.run.RunCleanupService(
            dev.agentsmaster.runner.run.RunCleanupService.Store.of(runs, journal), new NoSupervisor(), gate);
        var stops = new RunStopService(runs, new LiveDrivers(), gate, cleanup);
        var providers = new ProviderRegistry(List.of(new StubProvider("acp"), new StubProvider("codex")));
        // No projects directory configured: importing must refuse rather than guess where a clone lives.
        var imports = new ProjectImportService(jdbc, source, new ImportOperationRepository(jdbc), projects,
            conversations, providers, null, "git", new dev.agentsmaster.persistence.workflow.authority.JdbcSessionHostSessionAuthority(jdbc));
        var decisions = new DecisionRepository(jdbc);
        this.decisions = decisions;
        var snapshots = new ConversationSnapshotReader(conversations, projects, runs, messages, decisions,
            new AttachmentRepository(jdbc), new AttachmentUploadRepository(jdbc), new RunEventRepository(jdbc),
            new DataSourceTransactionManager(source));
        // The delivery really happens in production; here it is proven without a process, which is all the
        // HTTP layer is allowed to assume about it.
        var decisionService = new DecisionService(new JdbcDecisions(decisions),
            (runId, nativeRef, value) -> CompletableFuture.completedFuture(DeliveryEvidence.written("core-api-it")));
        mvc = MockMvcBuilders.standaloneSetup(
                new ProjectController(projects, imports, providers, ProjectDirectoryService.withoutRoot(),
                    new ProjectDeletionService(jdbc, new TransactionTemplate(new DataSourceTransactionManager(source)),
                        new dev.agentsmaster.web.attachments.AttachmentStorage(""))),
                new ConversationController(projects, conversations, providers, new ProviderCatalogRepository(jdbc),
                    new ConversationLifecycleService(jdbc, transactions, conversations), new OrdinarySourceRepository(jdbc),
                    ImportAuthorityFixture.verifier(jdbc), transactions, source),
                new MessageController(conversations, projects, journal, providers, new OrdinarySourceRepository(jdbc),
                    ImportAuthorityFixture.verifier(jdbc), transactions, source, jdbc),
                new RunController(runs, conversations, stops),
                new HistoryController(conversations, messages, new AttachmentRepository(jdbc),
                    new AttachmentUploadRepository(jdbc), new RunEventRepository(jdbc)),
                new ProviderController(providers, projects,
                    new dev.agentsmaster.runner.catalog.ProviderCatalogDiscoveryService(
                        dev.agentsmaster.runner.catalog.ProviderCatalogDiscoveryService.CatalogStore.jdbc(
                            new ProviderCatalogRepository(jdbc), projects, runs),
                        (providerId, cwd, modelId, timeout) -> {
                            throw new UnsupportedOperationException("no probe in this IT");
                        }, java.time.Clock.systemUTC())),
                new DiagnosticsController(new ServerStatusRepository(jdbc, new TransactionTemplate(
                    new DataSourceTransactionManager(source)))),
                new ConversationEventController(conversations, projects, runs, snapshots,
                    new RunEventRepository(jdbc)),
                new DecisionController(decisionService),
                new dev.agentsmaster.web.legacy.LegacyApiController())
            .setControllerAdvice(new ContractErrorAdvice())
            .setMessageConverters(new JacksonJsonHttpMessageConverter(JsonMapper.builder().build()))
            .build();
    }

    @Test
    void theDiagnosticsReadSaysNotSampledAndThenPublishesNoHostPath() throws Exception {
        mvc.perform(get("/api/diagnostics/server").requestAttr("agentsmaster.actorId", actor))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.stale").value(true))
            .andExpect(jsonPath("$.sampledAt").value(org.hamcrest.Matchers.nullValue()))
            .andExpect(jsonPath("$.storage").isEmpty());

        var status = new ServerStatusRepository(jdbc);
        status.write(new ServerStatusRepository.Snapshot(Instant.now(), "host", 8, 12.4,
            List.of(0.4, 0.3, 0.2), "host", 1000, 410, 590, 41.0,
            List.of(new ServerStatusRepository.StorageEntry("workspace", "/srv/agentsmaster", 100L, 42L, 58L, 42.0, null)),
            Instant.now()));

        var body = mvc.perform(get("/api/diagnostics/server").requestAttr("agentsmaster.actorId", actor))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.stale").value(false))
            .andExpect(jsonPath("$.cpu.cores").value(8))
            .andExpect(jsonPath("$.memory.usagePercent").value(41.0))
            .andExpect(jsonPath("$.storage[0].name").value("workspace"))
            .andExpect(jsonPath("$.storage[0].usagePercent").value(42.0))
            .andReturn().getResponse().getContentAsString();
        assertFalse(body.contains("/srv/agentsmaster"), "the gateway publishes no host path");
    }

    @Test
    void registeringADirectoryTwiceYieldsOneProjectAndOneIdentity() throws Exception {
        String first = register();
        String second = register();

        assertEquals(first, second, "the canonical directory is the project's identity");
        assertEquals(1, count("select count(*) from project"));
        mvc.perform(get("/api/projects").requestAttr("agentsmaster.actorId", actor))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].canonicalDirectory").value(directory.toString()));
    }

    @Test
    void aMissingDirectoryIsAClientErrorAndNotAProject() throws Exception {
        mvc.perform(post("/api/projects/register").requestAttr("agentsmaster.actorId", actor)
                .header("X-CSRF-Token", "token").contentType("application/json")
                .content(JSON.writeValueAsString(Map.of("directory", directory.resolve("absent").toString()))))
            .andExpect(status().isBadRequest())
            // Defect 5a split one INVALID_REQUEST into named directory answers: a directory that is not
            // there is DIRECTORY_NOT_FOUND, which is what the form can act on.
            .andExpect(jsonPath("$.code").value("DIRECTORY_NOT_FOUND"))
            .andExpect(jsonPath("$.retryable").value(false));
        assertEquals(0, count("select count(*) from project"));
    }

    @Test
    void aConversationInheritsTheProjectProvider() throws Exception {
        String projectId = register();

        var created = mvc.perform(post("/api/conversations").with(ImportAuthorityFixture.authenticatedAdministrator(session))
                .header("X-CSRF-Token", "token").contentType("application/json")
                .content(JSON.writeValueAsString(Map.of("projectId", projectId, "title", "first"))))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.providerId").value("codex"))
            .andExpect(jsonPath("$.title").value("first"))
            .andReturn();
        String conversationId = JSON.readTree(created.getResponse().getContentAsString())
            .path("conversationId").asString();

        mvc.perform(get("/api/projects/" + projectId + "/conversations")
                .requestAttr("agentsmaster.actorId", actor))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].conversationId").value(conversationId));
        mvc.perform(get("/api/conversations/" + conversationId).requestAttr("agentsmaster.actorId", actor))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.projectId").value(projectId));
    }

    /**
     * The whole first-session path the acceptance report could not walk (F02): the directory is registered
     * with the provider the form selected, the conversation is created on that provider, and the first
     * message is admitted.
     */
    @Test
    void registerThenCreateConversationWithExplicitProvider() throws Exception {
        String projectId = register();

        var created = mvc.perform(post("/api/conversations").with(ImportAuthorityFixture.authenticatedAdministrator(session))
                .header("X-CSRF-Token", "token").contentType("application/json")
                .content(JSON.writeValueAsString(Map.of("projectId", projectId, "providerId", "codex"))))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.providerId").value("codex"))
            .andReturn();
        String conversationId = JSON.readTree(created.getResponse().getContentAsString())
            .path("conversationId").asString();

        new ProviderCatalogRepository(jdbc).upsert("codex", projectId, "test", "model-list",
            JSON.readTree("""
                {"models":[{"id":"observed-model","default":true,"thoughtLevels":[]}],"thoughtLevels":[]}
                """));
        String runId = submit(conversationId, "first-session", "hello", "observed-model", null);
        assertEquals("codex", jdbc.queryForObject(
            "select frozen_selection->>'providerId' from task_run where run_id=?", String.class,
            UUID.fromString(runId)));
    }

    /**
     * A project registered before the fix has no default. Creating a conversation must ask the caller
     * which provider to use instead of inheriting null and failing later.
     */
    @Test
    void nullDefaultProjectRequiresExplicitChoice() throws Exception {
        UUID projectId = UUID.randomUUID();
        projects.insert(projectId, "legacy", directory.toString(), null, null, null);

        mvc.perform(post("/api/conversations").with(ImportAuthorityFixture.authenticatedAdministrator(session))
                .header("X-CSRF-Token", "token").contentType("application/json")
                .content(JSON.writeValueAsString(Map.of("projectId", projectId.toString()))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        assertEquals(0, count("select count(*) from conversation"));

        mvc.perform(post("/api/conversations").with(ImportAuthorityFixture.authenticatedAdministrator(session))
                .header("X-CSRF-Token", "token").contentType("application/json")
                .content(JSON.writeValueAsString(Map.of("projectId", projectId.toString(), "providerId", "codex"))))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.providerId").value("codex"));
    }

    /** A provider id is not free text: the registry decides, and a rejected id creates no conversation. */
    @Test
    void unknownProviderRejected() throws Exception {
        String projectId = register();

        mvc.perform(post("/api/conversations").with(ImportAuthorityFixture.authenticatedAdministrator(session))
                .header("X-CSRF-Token", "token").contentType("application/json")
                .content(JSON.writeValueAsString(Map.of("projectId", projectId, "providerId", "ghost"))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        assertEquals(0, count("select count(*) from conversation"));
    }

    /** Registering the same directory again returns the original project and never rewrites its default. */
    @Test
    void reRegisteringADirectoryDoesNotChangeItsDefault() throws Exception {
        String first = register();

        var again = mvc.perform(post("/api/projects/register").requestAttr("agentsmaster.actorId", actor)
                .header("X-CSRF-Token", "token").contentType("application/json")
                .content(JSON.writeValueAsString(Map.of("directory", directory.toString(), "providerId", "acp"))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.projectId").value(first))
            .andExpect(jsonPath("$.defaultProviderId").value("codex"))
            .andReturn();
        assertEquals(JSON.readTree(again.getResponse().getContentAsString()).path("projectId").asString(), first);
    }

    @Test
    void aMessageAdmitsOneQueuedRunAndAReplayWritesNothing() throws Exception {
        String projectId = register();
        String conversationId = conversation(projectId, "codex");

        String first = submit(conversationId, "same-key", "write a file", "gpt-5-codex", "read-only");
        String second = submit(conversationId, "same-key", "write a file", "gpt-5-codex", "read-only");

        assertEquals(first, second);
        assertEquals(1, count("select count(*) from task_run"));
        assertEquals(1, count("select count(*) from message"));
        var row = jdbc.queryForMap("""
            select t.state, t.admission_seq, t.frozen_selection->>'providerId' as provider,
                t.frozen_selection->>'model' as model, t.frozen_selection->>'approvalMode' as approval_mode,
                t.frozen_selection->>'approvalPolicy' as approval_policy, t.frozen_selection->>'sandbox' as sandbox
            from task_run t where t.run_id=?""", UUID.fromString(first));
        assertEquals("QUEUED", row.get("state"));
        assertEquals("codex", row.get("provider"));
        assertEquals("gpt-5-codex", row.get("model"));
        assertEquals("read-only", row.get("approval_mode"));
        assertEquals("never", row.get("approval_policy"));
        assertEquals("read-only", row.get("sandbox"));
    }

    /**
     * A key names one submitted message. Everything the client carried with it must match on a retry: a
     * different text, conversation or explicit execution choice is a conflict, not a second run and not a
     * silent redirect of the old key.
     */
    @Test
    void theSameKeyWithADifferentRequestIsAConflict() throws Exception {
        String projectId = register();
        String conversationId = conversation(projectId, "codex");
        submit(conversationId, "one-key", "write a file", "gpt-5-codex", "read-only");

        mvc.perform(post("/api/conversations/" + conversationId + "/messages")
                .with(ImportAuthorityFixture.authenticatedAdministrator(session))
                .header("Idempotency-Key", "one-key").header("X-CSRF-Token", "token")
                .contentType("application/json")
                .content("{\"text\":\"a different message\",\"execution\":{\"requestedModelId\":\"gpt-5-codex\",\"approvalMode\":\"read-only\"}}"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("STATE_CONFLICT"));

        // A different explicit execution choice is a different intent too.
        mvc.perform(post("/api/conversations/" + conversationId + "/messages")
                .with(ImportAuthorityFixture.authenticatedAdministrator(session))
                .header("Idempotency-Key", "one-key").header("X-CSRF-Token", "token")
                .contentType("application/json")
                .content("{\"text\":\"write a file\",\"execution\":{\"requestedModelId\":\"gpt-5-codex\",\"approvalMode\":\"full-access\"}}"))
            .andExpect(status().isConflict());

        assertEquals(1, count("select count(*) from task_run"), "a refused conflict writes no run");
        assertEquals(1, count("select count(*) from message"), "and no second user message");

        // The original request still replays after those refusals.
        String replay = submit(conversationId, "one-key", "write a file", "gpt-5-codex", "read-only");
        assertEquals(1, count("select count(*) from task_run"));
        assertEquals(1, count("select count(*) from message"));
        assertNotNull(replay);
    }

    /**
     * The native default is the absence of a model key, not a model named null: the CLI keeps its own
     * configured model and the row must not back-fill one.
     */
    @Test
    void anUnchosenModelFreezesTheNativeDefaultAsAnAbsentKey() throws Exception {
        String projectId = register();
        String conversationId = conversation(projectId, "codex");
        String runId = submit(conversationId, "native", "hello", "native-default", null);

        var selection = jdbc.queryForMap("select frozen_selection from task_run where run_id=?",
            UUID.fromString(runId)).get("frozen_selection").toString();
        assertTrue(selection.contains("\"providerId\": \"codex\""), selection);
        assertFalse(selection.contains("\"model\": \"native-default\""), selection);
        assertTrue(JSON.readTree(selection).path("model").isNull(), selection);
    }

    @Test
    void theSnapshotCarriesTheRunsTheTimelineAndTheOpenQuestion() throws Exception {
        String projectId = register();
        String conversationId = conversation(projectId, "codex");
        UUID runId = UUID.fromString(submit(conversationId, "snapshot", "do the thing", "gpt-5-codex", "on-request"));
        journal.append(runId, List.of(new RunJournal.EventDraft(UUID.randomUUID(), "TEXT_DELTA",
            Instant.now(), JSON.createObjectNode().put("text", "working"))));
        messages.append(UUID.randomUUID(), UUID.fromString(conversationId), runId, MessageRepository.AGENT,
            "working", conversations.allocateMessageOrdinal(UUID.fromString(conversationId)), null);
        new DecisionRepository(jdbc).insert(UUID.randomUUID(), runId,
            JSON.createObjectNode().put("requestId", "q1"), "user-input", "Which file?", JSON.createArrayNode(), null);

        mvc.perform(get("/api/conversations/" + conversationId + "/events")
                .requestAttr("agentsmaster.actorId", actor))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.conversation.conversationId").value(conversationId))
            .andExpect(jsonPath("$.project.projectId").value(projectId))
            .andExpect(jsonPath("$.runs.length()").value(1))
            .andExpect(jsonPath("$.runs[0].state").value("QUEUED"))
            .andExpect(jsonPath("$.messages.length()").value(2))
            .andExpect(jsonPath("$.messages[0].role").value("user"))
            .andExpect(jsonPath("$.messages[1].role").value("agent"))
            .andExpect(jsonPath("$.decisions.length()").value(1))
            .andExpect(jsonPath("$.decisions[0].question").value("Which file?"))
            .andExpect(jsonPath("$.cursors[0].runId").value(runId.toString()));
    }

    @Test
    void historyPagesBackwardsAndStopsAtTheBeginning() throws Exception {
        String projectId = register();
        String conversationId = conversation(projectId, "codex");
        for (int index = 0; index < 3; index++) submit(conversationId, "h" + index, "prompt " + index, null, null);

        var firstPage = mvc.perform(get("/api/conversations/" + conversationId + "/history")
                .requestAttr("agentsmaster.actorId", actor).param("limit", "2"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.messages.length()").value(2))
            .andExpect(jsonPath("$.messages[0].body").value("prompt 2"))
            .andReturn();
        long nextBefore = JSON.readTree(firstPage.getResponse().getContentAsString()).path("nextBefore").asLong();

        mvc.perform(get("/api/conversations/" + conversationId + "/history")
                .requestAttr("agentsmaster.actorId", actor).param("limit", "2").param("before", Long.toString(nextBefore)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.messages.length()").value(1))
            .andExpect(jsonPath("$.messages[0].body").value("prompt 0"))
            .andExpect(jsonPath("$.nextBefore").doesNotExist());
    }

    @Test
    void theRunDetailAndTheStopAnswerWhatActuallyHappened() throws Exception {
        String projectId = register();
        String conversationId = conversation(projectId, "codex");
        String runId = submit(conversationId, "detail", "go", null, null);
        jdbc.update("update task_run set state='ENDED',end_reason='COMPLETED',ended_at=now(),revision=revision+1 where run_id=?",
            UUID.fromString(runId));

        mvc.perform(get("/api/runs/" + runId).requestAttr("agentsmaster.actorId", actor))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.state").value("ENDED"))
            .andExpect(jsonPath("$.endReason").value("COMPLETED"))
            .andExpect(jsonPath("$.revision").value(1))
            .andExpect(jsonPath("$.outputComplete").value(true));

        mvc.perform(post("/api/runs/" + runId + "/stop").requestAttr("agentsmaster.actorId", actor)
                .header("X-CSRF-Token", "token"))
            .andExpect(status().isAccepted())
            .andExpect(jsonPath("$.status").value("already-ended"));

        mvc.perform(post("/api/runs/" + UUID.randomUUID() + "/stop").requestAttr("agentsmaster.actorId", actor)
                .header("X-CSRF-Token", "token"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @Test
    void aQueuedRunIsStoppedWithoutAProcessToAskAbout() throws Exception {
        String projectId = register();
        String conversationId = conversation(projectId, "codex");
        String runId = submit(conversationId, "cancel", "go", null, null);

        mvc.perform(post("/api/runs/" + runId + "/stop").requestAttr("agentsmaster.actorId", actor)
                .header("X-CSRF-Token", "token"))
            .andExpect(status().isAccepted())
            .andExpect(jsonPath("$.status").value("stopped"));
        var row = jdbc.queryForMap("select state, end_reason from task_run where run_id=?", UUID.fromString(runId));
        assertEquals("ENDED", row.get("state"));
        assertEquals("CANCELLED", row.get("end_reason"));
    }

    @Test
    void anUnknownConversationIsNotFoundOnEveryConversationRoute() throws Exception {
        UUID unknown = UUID.randomUUID();
        mvc.perform(get("/api/conversations/" + unknown).requestAttr("agentsmaster.actorId", actor))
            .andExpect(status().isNotFound());
        mvc.perform(get("/api/conversations/" + unknown + "/events").requestAttr("agentsmaster.actorId", actor))
            .andExpect(status().isNotFound());
        mvc.perform(get("/api/conversations/" + unknown + "/history").requestAttr("agentsmaster.actorId", actor))
            .andExpect(status().isNotFound());
        mvc.perform(post("/api/conversations/" + unknown + "/messages").with(ImportAuthorityFixture.authenticatedAdministrator(session))
                .header("Idempotency-Key", "unknown").header("X-CSRF-Token", "token")
                .contentType("application/json").content("{\"text\":\"hello\"}"))
            .andExpect(status().isNotFound());
    }

    /**
     * The tail replays what is already stored before it starts polling.
     *
     * <p>Only the replay half is asserted: a live socket needs a running container, so the test proves the
     * frames the client would have missed are sent with their revision as the SSE id — the part a
     * reconnecting client depends on.
     */
    @Test
    void theEventStreamReplaysStoredFramesFromTheGivenCursor() throws Exception {
        String projectId = register();
        String conversationId = conversation(projectId, "codex");
        UUID runId = UUID.fromString(submit(conversationId, "stream", "go", null, null));
        journal.append(runId, List.of(
            new RunJournal.EventDraft(UUID.randomUUID(), "TURN_STARTED", Instant.now(), JSON.createObjectNode()),
            new RunJournal.EventDraft(UUID.randomUUID(), "TEXT_DELTA", Instant.now(),
                JSON.createObjectNode().put("text", "hello"))));

        var result = mvc.perform(get("/api/conversations/" + conversationId + "/events")
                .param("runId", runId.toString()).param("after", "0")
                .accept(org.springframework.http.MediaType.TEXT_EVENT_STREAM)
                // The security filter installs both attributes in production; a standalone MockMvc has no
                // filter, so the test supplies the same live-session handle the filter would.
                .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor)
                .requestAttr(TrustedActor.STREAM_SESSION_ATTRIBUTE,
                    new TrustedActor.StreamSession(actor, () -> true)))
            .andExpect(request().asyncStarted())
            .andReturn();
        String frames = result.getResponse().getContentAsString();
        assertTrue(frames.contains("id:1"), frames);
        assertTrue(frames.contains("TURN_STARTED"), frames);
        assertTrue(frames.contains("id:2"), frames);
        assertTrue(frames.contains("hello"), frames);
    }

    @Test
    void invalidSsePairsAnswerTheJsonContractWith404InsteadOfASecond500() throws Exception {
        String projectId = register();
        String first = conversation(projectId, "codex");
        String second = conversation(projectId, "codex");
        UUID runId = UUID.fromString(submit(first, "sse-pair-run", "go", null, null));
        var stream = get("/api/conversations/" + second + "/events")
            .param("runId", runId.toString())
            .accept(org.springframework.http.MediaType.TEXT_EVENT_STREAM)
            .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor)
            .requestAttr(TrustedActor.STREAM_SESSION_ATTRIBUTE,
                new TrustedActor.StreamSession(actor, () -> true));
        mvc.perform(stream)
            .andExpect(status().isNotFound())
            .andExpect(content().contentTypeCompatibleWith(org.springframework.http.MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.code").value("NOT_FOUND"));

        mvc.perform(get("/api/conversations/" + first + "/events")
                .param("runId", UUID.randomUUID().toString())
                .accept(org.springframework.http.MediaType.TEXT_EVENT_STREAM)
                .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor)
                .requestAttr(TrustedActor.STREAM_SESSION_ATTRIBUTE,
                    new TrustedActor.StreamSession(actor, () -> true)))
            .andExpect(status().isNotFound())
            .andExpect(content().contentTypeCompatibleWith(org.springframework.http.MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.code").value("NOT_FOUND"));

        mvc.perform(get("/api/conversations/" + UUID.randomUUID() + "/events")
                .param("runId", runId.toString())
                .accept(org.springframework.http.MediaType.TEXT_EVENT_STREAM)
                .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor)
                .requestAttr(TrustedActor.STREAM_SESSION_ATTRIBUTE,
                    new TrustedActor.StreamSession(actor, () -> true)))
            .andExpect(status().isNotFound())
            .andExpect(content().contentTypeCompatibleWith(org.springframework.http.MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @Test
    void anUnconfiguredImportAnswersUnavailableInsteadOfGuessingADirectory() throws Exception {
        mvc.perform(post("/api/projects").requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor)
                .requestAttr(TrustedActor.ADMIN_ATTRIBUTE, true)
                .requestAttr(TrustedActor.CREDENTIAL_GENERATION_ATTRIBUTE, 0L)
                .requestAttr(TrustedActor.AUTH_SESSION_ATTRIBUTE, "fixture-session")
                .requestAttr(TrustedActor.AUTH_EXPIRY_ATTRIBUTE, System.currentTimeMillis() + 3_600_000L)
                .header("X-CSRF-Token", "token").header("Idempotency-Key", "import")
                .contentType("application/json").content("{\"url\":\"https://example.invalid/repo.git\"}"))
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.code").value("RUNTIME_UNAVAILABLE"))
            .andExpect(jsonPath("$.retryable").value(true));
    }

    @Test
    void theProviderListIsTheStaticRegistry() throws Exception {
        mvc.perform(get("/api/providers").requestAttr("agentsmaster.actorId", actor))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.providers.length()").value(2))
            .andExpect(jsonPath("$.providers[0].providerId").value("acp"))
            .andExpect(jsonPath("$.providers[1].providerId").value("codex"));
    }

    /**
     * The catalogue read answers an empty context, and a refresh is a receipt rather than a wait.
     *
     * <p>Before any observation the answer is NOT_OBSERVED with no models — never an invented list — and the
     * unknown-provider 404 is unchanged. The refresh returns 202 immediately: this IT registers no probe, so
     * the observation fails in the background and the read reports that, which is exactly the split the API
     * promises.
     */
    @Test
    void theCatalogReadIsScopedAndTheRefreshAnswersAReceipt() throws Exception {
        mvc.perform(get("/api/providers/codex/catalog").requestAttr("agentsmaster.actorId", actor))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.providerId").value("codex"))
            .andExpect(jsonPath("$.state").value("NOT_OBSERVED"))
            .andExpect(jsonPath("$.models.length()").value(0))
            .andExpect(jsonPath("$.thoughtLevels.length()").value(0));

        mvc.perform(get("/api/providers/ghost/catalog").requestAttr("agentsmaster.actorId", actor))
            .andExpect(status().isNotFound());

        String projectId = register();
        mvc.perform(post("/api/providers/codex/catalog/refresh").requestAttr("agentsmaster.actorId", actor)
                .header("X-CSRF-Token", "token").contentType("application/json")
                .content(JSON.writeValueAsString(Map.of("projectId", projectId))))
            .andExpect(status().isAccepted())
            .andExpect(jsonPath("$.providerId").value("codex"))
            .andExpect(jsonPath("$.state").value("LOADING"))
            .andExpect(jsonPath("$.discoveryId").isNotEmpty());

        mvc.perform(post("/api/providers/ghost/catalog/refresh").requestAttr("agentsmaster.actorId", actor)
                .header("X-CSRF-Token", "token").contentType("application/json")
                .content(JSON.writeValueAsString(Map.of("projectId", projectId))))
            .andExpect(status().isNotFound());
    }

    /**
     * One answer, two documented shapes, and nothing else (C01/C02).
     *
     * <p>The wrapper `{answer: ...}` is what the contract publishes; the naked answer object is kept for
     * older clients and is declared as the deprecated-compat branch instead of being an undocumented
     * accident. Everything that is not exactly one complete answer — a null answer, a missing one, a bare
     * string, an option the row never offered — is one 400.
     */
    @Test
    void anAnswerIsAcceptedWrappedOrNakedAndNothingElseIsAnAnswer() throws Exception {
        String projectId = register();
        String conversationId = conversation(projectId, "codex");

        answer(openPermission(conversationId), "{\"answer\":{\"optionId\":\"allow-once\"}}")
            .andExpect(status().isAccepted())
            .andExpect(jsonPath("$.state").value("DELIVERED"))
            .andExpect(jsonPath("$.deliveredNow").value(true))
            // The stored answer is the canonical shape the server wrote, not the request shape echoed back.
            .andExpect(jsonPath("$.answer.kind").value("permission"))
            .andExpect(jsonPath("$.answer.optionId").value("allow-once"));

        answer(openPermission(conversationId), "{\"optionId\":\"allow-once\"}")
            .andExpect(status().isAccepted())
            .andExpect(jsonPath("$.state").value("DELIVERED"));

        answer(openForm(conversationId),
            "{\"answer\":{\"answers\":{\"scope\":{\"optionId\":\"0\"},\"notes\":{\"text\":\"keep it\"}}}}")
            .andExpect(status().isAccepted())
            .andExpect(jsonPath("$.state").value("DELIVERED"))
            .andExpect(jsonPath("$.answer.answers.scope[0]").value("backend"))
            .andExpect(jsonPath("$.answer.answers.notes[0]").value("keep it"));

        answer(openForm(conversationId), "{\"answers\":{\"scope\":{\"optionId\":\"0\"},\"notes\":{\"text\":\"keep it\"}}}")
            .andExpect(status().isAccepted());

        for (String refused : List.of(
            // A null answer is not an empty one, and a missing answer is not a form.
            "{\"answer\":null}", "{}",
            // A bare string is never an answer.
            "{\"answer\":\"allow-once\"}",
            // Nor is an option the agent never offered.
            "{\"answer\":{\"optionId\":\"delete-everything\"}}")) {
            answer(openPermission(conversationId), refused)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
    }

    /**
     * The read boundaries the contract states are the ones the server enforces (C03): the timeline page
     * defaults to 50 and accepts 1..100, so a caller cannot ask for an unbounded page.
     */
    @Test
    void theSnapshotPageIsBoundedAndDefaultsToFifty() throws Exception {
        String projectId = register();
        String conversationId = conversation(projectId, "codex");
        UUID conversation = UUID.fromString(conversationId);
        UUID runId = UUID.fromString(submit(conversationId, "pages", "go", null, null));
        for (int index = 1; index <= 60; index++) {
            messages.append(UUID.randomUUID(), conversation, runId, MessageRepository.USER, "m" + index,
                conversations.allocateMessageOrdinal(conversation), null);
        }

        mvc.perform(get("/api/conversations/" + conversationId + "/events")
                .requestAttr("agentsmaster.actorId", actor))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.messages.length()").value(50));

        mvc.perform(get("/api/conversations/" + conversationId + "/events").param("limit", "100")
                .requestAttr("agentsmaster.actorId", actor))
            .andExpect(status().isOk())
            // Sixty appended rows plus the message the submit itself wrote.
            .andExpect(jsonPath("$.messages.length()").value(61));

        for (String limit : List.of("0", "101", "1000")) {
            mvc.perform(get("/api/conversations/" + conversationId + "/events").param("limit", limit)
                    .requestAttr("agentsmaster.actorId", actor))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
    }

    /**
     * The stream cursor is the larger of `after` and `Last-Event-ID` (C04), never the smaller and never a
     * guess: a browser reconnect that carries both resumes from the further one, a header that cannot be
     * read changes nothing, and a negative or out-of-range cursor is refused instead of being clamped.
     */
    @Test
    void theStreamCursorIsTheLargerOfAfterAndLastEventId() throws Exception {
        String projectId = register();
        String conversationId = conversation(projectId, "codex");
        UUID runId = UUID.fromString(submit(conversationId, "cursor", "go", null, null));
        journal.append(runId, List.of(
            new RunJournal.EventDraft(UUID.randomUUID(), "TURN_STARTED", Instant.now(), JSON.createObjectNode()),
            new RunJournal.EventDraft(UUID.randomUUID(), "TEXT_DELTA", Instant.now(),
                JSON.createObjectNode().put("text", "hello")),
            new RunJournal.EventDraft(UUID.randomUUID(), "TURN_COMPLETED", Instant.now(), JSON.createObjectNode())));

        String afterOnly = stream(conversationId, runId, "2", null);
        assertTrue(afterOnly.contains("id:3"), afterOnly);
        assertFalse(afterOnly.contains("id:2") || afterOnly.contains("id:1"), afterOnly);

        // Both cursors: the larger one wins, so revision 2 is not replayed for a client that already has it.
        String both = stream(conversationId, runId, "1", "2");
        assertTrue(both.contains("id:3"), both);
        assertFalse(both.contains("id:2") || both.contains("id:1"), both);

        // The header alone moves the cursor further than `after`.
        String headerFurther = stream(conversationId, runId, "1", "3");
        assertFalse(headerFurther.contains("id:1") || headerFurther.contains("id:2")
            || headerFurther.contains("id:3"), headerFurther);

        // An unreadable header is ignored rather than treated as a cursor.
        String brokenHeader = stream(conversationId, runId, "1", "not-a-cursor");
        assertTrue(brokenHeader.contains("id:2") && brokenHeader.contains("id:3"), brokenHeader);
        assertFalse(brokenHeader.contains("id:1"), brokenHeader);
    }

    @Test
    void aCursorOutsideTheStatedRangeIsRefused() throws Exception {
        String projectId = register();
        String conversationId = conversation(projectId, "codex");
        UUID runId = UUID.fromString(submit(conversationId, "range", "go", null, null));

        mvc.perform(get("/api/conversations/" + conversationId + "/events")
                .param("runId", runId.toString()).param("after", "-1")
                // Both accepted so the refusal can still be read as the usual JSON error body.
                .accept(org.springframework.http.MediaType.TEXT_EVENT_STREAM,
                    org.springframework.http.MediaType.APPLICATION_JSON)
                .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor)
                .requestAttr(TrustedActor.STREAM_SESSION_ATTRIBUTE, new TrustedActor.StreamSession(actor, () -> true)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        // One past the signed 64-bit ceiling is not a revision any row can hold.
        mvc.perform(get("/api/conversations/" + conversationId + "/events")
                .param("runId", runId.toString()).param("after", "9223372036854775808")
                .accept(org.springframework.http.MediaType.TEXT_EVENT_STREAM,
                    org.springframework.http.MediaType.APPLICATION_JSON)
                .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor)
                .requestAttr(TrustedActor.STREAM_SESSION_ATTRIBUTE, new TrustedActor.StreamSession(actor, () -> true)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        // The ceiling itself is a cursor, not an error: nothing is above it.
        assertEquals("", stream(conversationId, runId, Long.toString(Long.MAX_VALUE), null));
    }

    /**
     * The published schema says what the controller does (C01—C04).
     *
     * <p>These are the parts the wire alone cannot show. The answer is a closed union of two shapes and the
     * naked body is written down as a deprecated-compat branch instead of being tolerated silently; the
     * stored answer is its own shape rather than a second copy of the request; the timeline page states its
     * default and ceiling; and the stream cursor states that two inputs are combined by taking the larger.
     * A schema that drifts from any of that is worse than no schema, because clients generate from it.
     */
    @Test
    @SuppressWarnings("unchecked")
    void thePublishedSchemaDeclaresTheShapesAndBoundsTheControllerEnforces() throws Exception {
        var contract = (Map<String, Object>) new org.yaml.snakeyaml.Yaml().load(Files.readString(contractFile()));
        var schemas = (Map<String, Object>) ((Map<String, Object>) contract.get("components")).get("schemas");

        // The answer is one of two shapes, and the naked body is a declared branch rather than a habit.
        var request = (Map<String, Object>) schemas.get("DecisionAnswerRequest");
        var branches = (List<Object>) request.get("oneOf");
        assertNotNull(branches, "DecisionAnswerRequest must declare the answer shapes, not leave answer free-form");
        assertEquals(List.of("#/components/schemas/WrappedDecisionAnswer", "#/components/schemas/DecisionAnswerValue"),
            refs(branches));
        assertTrue(String.valueOf(request.get("description")).contains("deprecated-compat"));

        assertEquals(List.of("#/components/schemas/PermissionAnswer", "#/components/schemas/FormAnswer"),
            refs(((Map<String, Object>) schemas.get("DecisionAnswerValue")).get("oneOf")));
        assertEquals(List.of("#/components/schemas/PermissionAnswer", "#/components/schemas/TextAnswer"),
            refs(((Map<String, Object>) schemas.get("QuestionAnswer")).get("oneOf")));
        // A stored answer is not the request shape: it carries the canonical kind and its own encodings.
        assertEquals(List.of("#/components/schemas/StoredPermissionAnswer",
                "#/components/schemas/StoredFormAnswer", "#/components/schemas/PermissionAnswer",
                "#/components/schemas/TextAnswer", "null"),
            refs(((Map<String, Object>) schemas.get("StoredDecisionAnswer")).get("oneOf")));

        // The view states the column's own bounds, so a generated client cannot describe a value the
        // repository would have refused.
        var view = (Map<String, Object>) ((Map<String, Object>) schemas.get("DecisionView")).get("properties");
        assertEquals(40, ((Map<String, Object>) view.get("kind")).get("maxLength"));
        assertEquals(65536, ((Map<String, Object>) view.get("question")).get("maxLength"));
        assertEquals("#/components/schemas/StoredDecisionAnswer", ((Map<String, Object>) view.get("answer")).get("$ref"));
        assertEquals("array", ((Map<String, Object>) view.get("options")).get("type"));

        var snapshot = (Map<String, Object>) schemas.get("ConversationSnapshot");
        assertTrue(((List<Object>) snapshot.get("required")).contains("closedDecisions"));
        assertEquals(50, ((Map<String, Object>) ((Map<String, Object>) snapshot.get("properties"))
            .get("closedDecisions")).get("maxItems"));

        // The stream: two cursors, one rule (the larger wins), a default and the stated ceiling.
        var events = (Map<String, Object>) ((Map<String, Object>) ((Map<String, Object>) contract.get("paths"))
            .get("/api/conversations/{conversationId}/events")).get("get");
        var parameters = (List<Map<String, Object>>) events.get("parameters");
        assertEquals(0, ((Map<String, Object>) parameter(parameters, "query", "after").get("schema")).get("default"));
        assertEquals("int64", ((Map<String, Object>) parameter(parameters, "query", "after").get("schema")).get("format"));
        assertTrue(String.valueOf(parameter(parameters, "query", "after").get("description")).contains("larger"));
        assertEquals("int64", ((Map<String, Object>) parameter(parameters, "header", "Last-Event-ID")
            .get("schema")).get("format"));
        assertEquals(50, ((Map<String, Object>) parameter(parameters, "query", "limit").get("schema")).get("default"));
        assertEquals(100, ((Map<String, Object>) parameter(parameters, "query", "limit").get("schema")).get("maximum"));
    }

    private static List<String> refs(Object oneOf) {
        return ((List<?>) oneOf).stream()
            .map(branch -> {
                Object ref = ((Map<?, ?>) branch).get("$ref");
                return ref == null ? "null" : String.valueOf(ref);
            })
            .toList();
    }

    private static Map<String, Object> parameter(List<Map<String, Object>> parameters, String in, String name) {
        return parameters.stream()
            .filter(entry -> in.equals(entry.get("in")) && name.equals(entry.get("name")))
            .findFirst().orElseThrow(() -> new AssertionError("no " + in + " parameter " + name));
    }

    /** The contract lives above the module, whichever directory Maven was started from. */
    private static Path contractFile() {
        Path directory = Path.of("").toAbsolutePath();
        while (directory != null) {
            Path candidate = directory.resolve("contracts").resolve("openapi.yaml");
            if (Files.isRegularFile(candidate)) return candidate;
            directory = directory.getParent();
        }
        throw new IllegalStateException("contracts/openapi.yaml not found above " + Path.of("").toAbsolutePath());
    }

    private String register() throws Exception {
        var created = mvc.perform(post("/api/projects/register").requestAttr("agentsmaster.actorId", actor)
                .header("X-CSRF-Token", "token").contentType("application/json")
                .content(JSON.writeValueAsString(Map.of("directory", directory.toString(), "providerId", "codex"))))
            .andReturn();
        int status = created.getResponse().getStatus();
        assertTrue(status == 200 || status == 201, "register answers 201 for a new directory and 200 for a known one: " + status);
        return JSON.readTree(created.getResponse().getContentAsString()).path("projectId").asString();
    }

    private String conversation(String projectId, String providerId) throws Exception {
        var created = mvc.perform(post("/api/conversations").with(ImportAuthorityFixture.authenticatedAdministrator(session))
                .header("X-CSRF-Token", "token").contentType("application/json")
                .content(JSON.writeValueAsString(Map.of("projectId", projectId, "providerId", providerId))))
            .andExpect(status().isCreated())
            .andReturn();
        String id = JSON.readTree(created.getResponse().getContentAsString()).path("conversationId").asString();
        // This suite retains the original nullable/default execution and journal contracts. New-rule
        // first-turn discovery and validation are exercised by ConversationExecutionLockIT.
        jdbc.update("update conversation set execution_state='LEGACY' where conversation_id=?", UUID.fromString(id));
        return id;
    }

    /** One answer POST exactly as the page sends it. */
    private org.springframework.test.web.servlet.ResultActions answer(String decisionId, String body)
        throws Exception {
        return mvc.perform(post("/api/decisions/" + decisionId + "/answer")
            .requestAttr("agentsmaster.actorId", actor).header("X-CSRF-Token", "token")
            .contentType("application/json").content(body));
    }

    /** An open permission question on a run that can still be answered. */
    private String openPermission(String conversationId) throws Exception {
        return open(conversationId, "permission", "Allow?",
            JSON.readTree("[{\"id\":\"allow-once\",\"label\":\"Allow\"}]"), JSON.createArrayNode());
    }

    /** An open two-question form: one choice with an offered option, one free-text question. */
    private String openForm(String conversationId) throws Exception {
        return open(conversationId, "question", "Two questions", JSON.createArrayNode(), JSON.readTree("""
            [{"id":"scope","question":"Which part?","options":[{"id":"0","label":"backend"}]},
             {"id":"notes","question":"Anything else?","options":[],"allowText":true}]"""));
    }

    private String open(String conversationId, String kind, String question, tools.jackson.databind.JsonNode options,
                        tools.jackson.databind.JsonNode questions) throws Exception {
        UUID runId = UUID.fromString(submit(conversationId, "ask-" + UUID.randomUUID(), "ask", null, null));
        assertTrue(runs.markStarted(runId));
        UUID decisionId = UUID.randomUUID();
        assertTrue(decisions.insertIfAnswerable(decisionId, runId,
            JSON.createObjectNode().put("requestId", decisionId.toString()), kind, question, options, questions));
        return decisionId.toString();
    }

    /** The SSE replay half of one stream request: what a reconnecting client would receive. */
    private String stream(String conversationId, UUID runId, String after, String lastEventId) throws Exception {
        var request = get("/api/conversations/" + conversationId + "/events")
            .param("runId", runId.toString()).param("after", after)
            .accept(org.springframework.http.MediaType.TEXT_EVENT_STREAM)
            // The security filter installs both attributes in production; this standalone MockMvc has no
            // filter, so the test supplies the same live-session handle the filter would.
            .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor)
            .requestAttr(TrustedActor.STREAM_SESSION_ATTRIBUTE, new TrustedActor.StreamSession(actor, () -> true));
        if (lastEventId != null) request.header("Last-Event-ID", lastEventId);
        return mvc.perform(request).andExpect(request().asyncStarted()).andReturn()
            .getResponse().getContentAsString();
    }

    private String submit(String conversationId, String key, String text, String model, String approval) throws Exception {
        var body = new LinkedHashMap<String, Object>();
        body.put("text", text);
        // A new-rule conversation freezes its execution at this submit, so the request carries the revision
        // it edited against — the same field the console sends.
        var execution = new LinkedHashMap<String, Object>();
        if (model != null) execution.put("requestedModelId", model);
        if (approval != null) execution.put("approvalMode", approval);
        execution.put("selectionRevision", jdbc.queryForObject(
            "select execution_revision from conversation where conversation_id=?", Long.class,
            UUID.fromString(conversationId)));
        body.put("execution", execution);
        var accepted = mvc.perform(post("/api/conversations/" + conversationId + "/messages")
                .with(ImportAuthorityFixture.authenticatedAdministrator(session))
                .header("Idempotency-Key", key).header("X-CSRF-Token", "token")
                .contentType("application/json").content(JSON.writeValueAsString(body)))
            .andExpect(status().isAccepted())
            .andReturn();
        return JSON.readTree(accepted.getResponse().getContentAsString()).path("runId").asString();
    }

    private int count(String sql, Object... arguments) {
        Integer total = jdbc.queryForObject(sql, Integer.class, arguments);
        return total == null ? 0 : total;
    }

    static String required(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank())
            throw new IllegalStateException("Required integration configuration missing: " + key);
        return value;
    }

    /** Only the descriptor is read: this suite chooses providers but never starts one. */
    private record StubProvider(String providerId) implements Provider {
        @Override public dev.agentsmaster.runtime.provider.ProviderDescriptor descriptor() {
            return new dev.agentsmaster.runtime.provider.ProviderDescriptor(providerId, providerId, "test",
                "true", List.of("on-request", "read-only", "full-access"), dev.agentsmaster.adapter_api.ExecutionPolicyMappings.CODEX_TEMPLATE, java.util.Map.of(), null);
        }
        @Override public LaunchSpec launchSpec(dev.agentsmaster.runtime.provider.LaunchRequest request) {
            throw new UnsupportedOperationException("no provider is launched in this IT");
        }
        @Override public dev.agentsmaster.adapter_api.driver.AgentDriver createDriver(
                dev.agentsmaster.runtime.RuntimeIo io,
                dev.agentsmaster.adapter_api.driver.AgentSignalSink sink) {
            throw new UnsupportedOperationException("no provider is launched in this IT");
        }
    }

    /** Nothing in this suite launches, so a supervisor that refuses keeps the stop path honest. */
    private static final class NoSupervisor implements ProcessSupervisor {
        @Override public RunHandle launch(String runId, LaunchSpec spec) {
            throw new UnsupportedOperationException("no supervisor in this IT");
        }
        @Override public StopOutcome stop(String runId) {
            throw new UnsupportedOperationException("no supervisor in this IT");
        }
        @Override public EndFacts endFacts(String runId) {
            throw new UnsupportedOperationException("no supervisor in this IT");
        }
    }
}
