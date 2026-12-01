package dev.agentsmaster.runner.realcli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import dev.agentsmaster.adapter_api.ApprovalMode;
import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.adapter_codebuddy.AcpProfile;
import dev.agentsmaster.adapter_codebuddy.AcpProvider;
import dev.agentsmaster.adapter_codex.CodexProfile;
import dev.agentsmaster.adapter_codex.CodexProvider;
import dev.agentsmaster.domain.RunEndReason;
import dev.agentsmaster.persistence.AttachmentRepository;
import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.DecisionRepository;
import dev.agentsmaster.persistence.ProviderCatalogRepository;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.RepositoryException;
import dev.agentsmaster.persistence.RunJournal;
import dev.agentsmaster.persistence.TaskRunRepository;
import dev.agentsmaster.runner.catalog.ProcessCatalogProbe;
import dev.agentsmaster.runner.catalog.ProviderCatalogDiscoveryService;
import dev.agentsmaster.runner.catalog.ProviderCatalogDiscoveryService.State;
import dev.agentsmaster.runner.decision.LiveDrivers;
import dev.agentsmaster.runner.queue.JdbcRunQueue;
import dev.agentsmaster.runner.queue.QueueEntry;
import dev.agentsmaster.runner.run.RunCleanupService;
import dev.agentsmaster.runner.run.RunControlGate;
import dev.agentsmaster.runner.run.RunDispatcher;
import dev.agentsmaster.runner.run.RunStopService;
import dev.agentsmaster.runtime.RuntimeIo;
import dev.agentsmaster.runtime.process.EndFacts;
import dev.agentsmaster.runtime.process.LaunchSpec;
import dev.agentsmaster.runtime.process.LocalProcessSupervisor;
import dev.agentsmaster.runtime.process.ProcessSupervisor;
import dev.agentsmaster.runtime.process.RunHandle;
import dev.agentsmaster.runtime.process.StopOutcome;
import dev.agentsmaster.runtime.provider.ProviderRegistry;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The real-CLI acceptance the plan's T8 could not claim from fixtures (T1 discovery, T2 first-turn native
 * receipt and the lock that follows it).
 *
 * <p><b>Opt-in.</b> Every case is skipped unless {@code AM_REAL_CLI_ACCEPTANCE=1}, and it additionally
 * requires the acceptance database ({@code AGENTSMASTER_TEST_JDBC_URL} pointing at {@code am_native}). The
 * ordinary {@code mvnw verify} therefore never depends on an installed, logged-in CLI or on the network.
 *
 * <p><b>What only a real CLI can prove.</b> The fixture suites already prove the state machines. What they
 * cannot prove is that the installed binaries answer the way those fixtures assume:
 *
 * <ul>
 *   <li><b>A (discovery, prompt-free).</b> The product's own {@link ProviderCatalogDiscoveryService} and
 *       {@link ProcessCatalogProbe} drive the real {@code codex app-server} / {@code codebuddy --acp}
 *       process. The frames this test records are the bytes on the pipe, so "no prompt was sent" is proven
 *       at the protocol level: the only methods written are the handshake and the enumeration
 *       ({@code model/list} for Codex, {@code session/new} for CodeBuddy), and never {@code turn/start} or
 *       {@code session/prompt}. No message, run, event or conversation row is written.</li>
 *   <li><b>B (first turn).</b> A real admission ({@link RunJournal#admit}) freezes a model and an effort
 *       that were <em>observed</em>, then {@link RunDispatcher#run} opens the native session and records
 *       {@code task_run.applied_selection}. The chosen pair comes from A's observation in the same test —
 *       nothing here is a hard-coded model name or level. The native receipt frame itself is recorded
 *       beside the product's projection, so a difference between the two is visible instead of being
 *       asserted away.</li>
 * </ul>
 *
 * <p><b>What this test deliberately does not do.</b> It stops the run as soon as the receipt is durable
 * instead of waiting for a model answer: the claims are about the session receipt, not about a completion.
 * Stopping is itself part of the claim — a LOCKED conversation must not become editable because its first
 * run was cancelled. The HTTP status line of the execution {@code PUT} is not re-proven here: the runner
 * module has no controller. This test asserts the repository guard that controller calls
 * ({@code CONVERSATION_EXECUTION_LOCKED}), and the existing web IT covers the 409 mapping.
 *
 * <p>Raw evidence (argv, every outbound and inbound frame, catalog and row snapshots) is written under
 * {@code AM_REAL_CLI_EVIDENCE_DIR} (default {@code target/realcli-evidence}) so the runbook can quote the
 * bytes rather than this class's opinion of them.
 */
class RealCliT1T2AcceptanceIT {

    /** The gate the brief requires: nothing runs unless somebody asked for the real acceptance. */
    private static final String GATE = "AM_REAL_CLI_ACCEPTANCE";
    private static final String EVIDENCE_DIR = "AM_REAL_CLI_EVIDENCE_DIR";
    private static final String CODEX_EXECUTABLE = "AGENTSMASTER_CODEX_EXECUTABLE";
    private static final String CODEBUDDY_EXECUTABLE = "AGENTSMASTER_CODEBUDDY_EXECUTABLE";

    private static final String PROVIDER_CODEX = "codex";
    private static final String PROVIDER_CODEBUDDY = "codebuddy";

    /** Resolve from the operator's PATH unless an explicit executable override is supplied. */
    private static final String DEFAULT_CODEX = "codex";
    private static final String DEFAULT_CODEBUDDY = "codebuddy";

    /** The shortest message that is still a real turn; it is never sent in section A. */
    private static final String TURN_TEXT = "Reply with the single word: ready.";

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final DateTimeFormatter STAMP =
        DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);

    private static JdbcTemplate jdbc;
    private static Path evidenceDir;
    private static String codexExecutable;
    private static String codebuddyExecutable;

    @TempDir Path projectDirectory;
    @TempDir Path attachmentDirectory;

    private RunJournal journal;
    private TaskRunRepository runs;
    private ProjectRepository projects;
    private ConversationRepository conversations;
    private ProviderCatalogRepository catalogs;
    private JdbcRunQueue queue;
    private RunControlGate gate;
    private RunCleanupService cleanup;
    private UUID projectId;
    private UUID conversationId;
    private ProviderRegistry providers;

    @BeforeAll
    static void prepare() {
        Assumptions.assumeTrue("1".equals(System.getenv(GATE)),
            "real CLI acceptance is opt-in: set " + GATE + "=1 to run this suite");
        String url = required("AGENTSMASTER_TEST_JDBC_URL");
        String user = required("AGENTSMASTER_TEST_JDBC_USER");
        String password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        Assumptions.assumeTrue(url.contains("/am_native"),
            "the acceptance database must be am_native (brief: 用 am_native 库), got " + url);
        var source = new DriverManagerDataSource(url, user, password);
        jdbc = new JdbcTemplate(source);
        // Idempotent on the rehearsed database; it also proves the schema this suite needs is present.
        Flyway.configure().dataSource(source).load().migrate();
        evidenceDir = evidenceRoot();
        try {
            Files.createDirectories(evidenceDir);
        } catch (IOException unwritable) {
            throw new IllegalStateException("cannot create the evidence directory " + evidenceDir, unwritable);
        }
        codexExecutable = executable(CODEX_EXECUTABLE, DEFAULT_CODEX);
        codebuddyExecutable = executable(CODEBUDDY_EXECUTABLE, DEFAULT_CODEBUDDY);
        // The product's own documented operator override: the adapters read these per launch.
        System.setProperty(CodexProfile.EXECUTABLE_PROPERTY, codexExecutable);
        System.setProperty(AcpProfile.EXECUTABLE_KEY, codebuddyExecutable);
        writeEnvironment();
    }

    @BeforeEach
    void fixture() {
        jdbc.execute("truncate event, message, decision, task_run, conversation, project, "
            + "provider_model_catalog, attachment_upload, attachment cascade");
        var transactions = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
        journal = new RunJournal(jdbc, transactions);
        runs = new TaskRunRepository(jdbc);
        projects = new ProjectRepository(jdbc);
        conversations = new ConversationRepository(jdbc);
        catalogs = new ProviderCatalogRepository(jdbc);
        queue = new JdbcRunQueue(jdbc, runs, transactions);
        gate = new RunControlGate();
        providers = new ProviderRegistry(List.of(new CodexProvider(), new AcpProvider()));
        projectId = UUID.randomUUID();
        projects.insert(projectId, "real-cli", projectDirectory.toAbsolutePath().toString(), null, null, null);
    }

    // ------------------------------------------------------------------------------------------------
    // A. Prompt-free discovery through the product's own service and probe
    // ------------------------------------------------------------------------------------------------

    /**
     * Codex: one prompt-free observation enumerates the real model list through {@code model/list}.
     *
     * <p>The assertions are the ones only the installed binary can settle: the CLI version the handshake
     * reported, a non-empty menu, per-model thinking levels that are not a single global union, and the
     * absence of any turn frame on the wire.
     */
    @Test
    @Timeout(value = 4, unit = TimeUnit.MINUTES)
    void codexDiscoveryIsPromptFreeAndStoresPerModelEfforts() {
        var capture = new Capture();
        var reading = discover(PROVIDER_CODEX, null, capture);
        assertEquals(State.READY, reading.state(), "discovery failed: " + reading.error());
        assertFalse(reading.stale(), "a just-finished observation is not stale");
        assertNotNull(reading.catalog(), "a READY reading carries the observation");

        var stored = storedCatalog(PROVIDER_CODEX, projectId.toString());
        assertEquals(ProviderCatalogRepository.SOURCE_MODEL_LIST, stored.path("source").asString(),
            "Codex's menu comes from model/list, not from a session receipt");
        assertFalse(stored.path("cli_version").asString("").isBlank(),
            "the handshake must have reported a CLI version");

        JsonNode models = JSON.readTree(stored.path("catalog").asString()).path("models");
        assertTrue(models.size() > 1, "the real model/list must name more than one model: " + models.size());
        var levelSets = new LinkedHashMap<String, List<String>>();
        for (JsonNode model : models) {
            var levels = new ArrayList<String>();
            for (JsonNode level : model.path("thoughtLevels")) levels.add(level.path("id").asString());
            assertFalse(levels.isEmpty(),
                "every Codex model carries its own supportedReasoningEfforts: " + model.path("id").asString());
            levelSets.put(model.path("id").asString(), List.copyOf(levels));
        }
        assertTrue(levelSets.values().stream().distinct().count() > 1,
            "the levels are per model, not one provider-wide union: " + levelSets);

        assertOnlyHandshakeMethods(capture, List.of("initialize", "initialized", "model/list"));
        assertNoBusinessRows();
        assertProcessGone(capture);
        writeFrames("discovery-codex.frames.jsonl", capture);
        writeSummary("discovery-codex.json", summary(PROVIDER_CODEX, null, capture)
            .set("catalogRow", JSON.readTree(stored.toString()))
            .set("levelSets", JSON.valueToTree(levelSets)));
    }

    /**
     * CodeBuddy: one prompt-free observation opens a temporary ACP session and reads its receipt.
     *
     * <p>ACP has no model-list method, so the enumeration is the {@code session/new} receipt. The device the
     * design promises is per-model levels: only the model the receipt was observed for may carry them, and
     * a second observation naming that model must store the receipt's own set under {@code |modelId}.
     */
    @Test
    @Timeout(value = 4, unit = TimeUnit.MINUTES)
    void codebuddyDiscoveryIsPromptFreeAndObservesTheSessionReceipt() {
        var capture = new Capture();
        var reading = discover(PROVIDER_CODEBUDDY, null, capture);
        assertEquals(State.READY, reading.state(), "discovery failed: " + reading.error());
        assertFalse(reading.stale(), "a just-finished observation is not stale");
        assertNotNull(reading.catalog(), "a READY reading carries the observation");

        var stored = storedCatalog(PROVIDER_CODEBUDDY, projectId.toString());
        assertEquals(ProviderCatalogRepository.SOURCE_SESSION, stored.path("source").asString(),
            "ACP enumerates in the session receipt, not in a model-list call");
        JsonNode body = JSON.readTree(stored.path("catalog").asString());
        JsonNode models = body.path("models");
        assertTrue(models.size() > 1, "the real session receipt must offer several models: " + models.size());
        assertFalse(body.path("thoughtLevels").isEmpty(),
            "the receipt's thought_level option must name its levels");

        var withLevels = new ArrayList<String>();
        for (JsonNode model : models) {
            if (model.path("thoughtLevels").isArray() && !model.path("thoughtLevels").isEmpty())
                withLevels.add(model.path("id").asString());
        }
        assertEquals(1, withLevels.size(),
            "exactly the model the receipt was observed under may carry levels; others were never observed");

        assertOnlyHandshakeMethods(capture, List.of("initialize", "session/new"));
        assertNoBusinessRows();
        assertProcessGone(capture);

        // The per-model half: the CLI itself declares, per model, which efforts it accepts
        // (models.availableModels[]._meta.effortOptions). A model whose declaration is narrower than the
        // global option set is the honest choice, because only then can the receipt's own narrowing be
        // observed. The probe then sets that model and the receipt it returns is stored under |modelId.
        var global = new ArrayList<String>();
        for (JsonNode level : body.path("thoughtLevels")) global.add(level.path("id").asString());
        JsonNode menu = firstResultWith(capture, "models");
        assertNotNull(menu, "the session/new receipt must carry the per-model effort declarations");
        var offeredModels = new ArrayList<String>();
        for (JsonNode value : configOption(capture, "model").path("options"))
            offeredModels.add(value.path("value").asString());
        String narrowingModel = null;
        var declaredEfforts = new ArrayList<String>();
        for (JsonNode candidate : menu.path("models").path("availableModels")) {
            String id = candidate.path("modelId").asString();
            if (!offeredModels.contains(id)) continue;
            var efforts = new ArrayList<String>();
            for (JsonNode effort : candidate.path("_meta").path("effortOptions"))
                efforts.add(effort.path("value").asString());
            if (efforts.isEmpty() || !global.containsAll(efforts) || efforts.size() >= global.size()) continue;
            if (narrowingModel == null) {
                narrowingModel = id;
                declaredEfforts.addAll(efforts);
            }
        }
        String observedModel = narrowingModel != null ? narrowingModel : withLevels.getFirst();
        var narrowed = new Capture();
        var second = discover(PROVIDER_CODEBUDDY, observedModel, narrowed);
        assertEquals(State.READY, second.state(), "per-model discovery failed: " + second.error());
        var modelRow = storedCatalog(PROVIDER_CODEBUDDY, projectId + "|" + observedModel);
        JsonNode narrowedBody = JSON.readTree(modelRow.path("catalog").asString());
        var narrowedLevels = new ArrayList<String>();
        for (JsonNode level : narrowedBody.path("thoughtLevels")) narrowedLevels.add(level.path("id").asString());
        assertFalse(narrowedLevels.isEmpty(),
            "the receipt observed for " + observedModel + " must name that model's levels");
        assertOnlyHandshakeMethods(narrowed,
            List.of("initialize", "session/new", "session/set_config_option"));
        assertEquals(observedModel, configOption(narrowed, "model").path("currentValue").asString(),
            "the set_config_option receipt must confirm the model the observation was for");
        if (narrowingModel != null) {
            assertTrue(narrowedLevels.size() < global.size(),
                "the receipt must narrow the levels to the declared ones for " + observedModel
                    + ": global=" + global + " narrowed=" + narrowedLevels);
            assertTrue(narrowedLevels.containsAll(declaredEfforts),
                "the narrowed set must contain the model's own declared efforts " + declaredEfforts
                    + ", got " + narrowedLevels);
        }
        assertNoBusinessRows();

        writeFrames("discovery-codebuddy.frames.jsonl", capture);
        writeSummary("discovery-codebuddy.json", summary(PROVIDER_CODEBUDDY, null, capture)
            .set("catalogRow", JSON.readTree(stored.toString()))
            .set("modelsWithLevels", JSON.valueToTree(withLevels))
            .set("observedLevels", body.path("thoughtLevels")));
        writeFrames("discovery-codebuddy-model.frames.jsonl", narrowed);
        writeSummary("discovery-codebuddy-model.json", summary(PROVIDER_CODEBUDDY, observedModel, narrowed)
            .set("catalogRow", JSON.readTree(modelRow.toString()))
            .set("globalLevels", JSON.valueToTree(global))
            .put("narrowed", narrowingModel != null)
            .set("declaredEfforts", JSON.valueToTree(declaredEfforts))
            .set("levels", JSON.valueToTree(narrowedLevels)));
    }

    // ------------------------------------------------------------------------------------------------
    // B. First admitted turn: native receipt, applied evidence, and the lock that follows
    // ------------------------------------------------------------------------------------------------

    /**
     * Codex: the first admitted message carries an observed model and a non-default effort, and the
     * {@code thread/start} receipt reports both.
     *
     * <p>The effort is deliberately not the model's own default: a receipt that only echoed the default
     * would look like success, so the observation must report the value the request chose.
     */
    @Test
    @Timeout(value = 5, unit = TimeUnit.MINUTES)
    void codexFirstTurnReceiptProvesModelAndEffortAndLockHolds() {
        var observation = observeCodex();
        var applied = admitDispatchAndReadReceipt(observation);
        assertEquals(observation.model(), applied.path("model").asString());
        assertEquals(observation.level(), applied.path("thoughtLevel").asString(),
            "the receipt must report the effort the run chose, not the model default "
                + "(chosen " + observation.level() + ")");
        assertEquals(observation.approvalPolicy(), applied.path("approvalPolicy").asString());
        assertEquals(normalizedSandbox(observation.sandbox()),
            normalizedSandbox(applied.path("sandbox").asString()),
            "Codex echoes the sandbox policy type of the mode it applied (raw: "
                + applied.path("sandbox").asString() + ")");
    }

    /**
     * CodeBuddy: the same claim over ACP, where the model and the effort are applied by
     * {@code session/set_config_option} and confirmed by that call's own refreshed {@code configOptions}.
     */
    @Test
    @Timeout(value = 5, unit = TimeUnit.MINUTES)
    void codebuddyFirstTurnReceiptProvesModelAndEffortAndLockHolds() {
        var observation = observeCodebuddy();
        var applied = admitDispatchAndReadReceipt(observation);
        assertEquals(observation.model(), applied.path("model").asString());
        assertEquals(observation.level(), applied.path("thoughtLevel").asString(),
            "the set_config_option receipt must confirm the effort the run chose (chosen "
                + observation.level() + ")");
        assertEquals(observation.approvalPolicy(), applied.path("approvalPolicy").asString());
        assertTrue(applied.path("sandbox").isNull(),
            "ACP reports no sandbox, so the evidence must not invent one");
    }

    /**
     * The lock half, shared by both providers through the observation they produced.
     *
     * <p>Everything here happens on the production classes: the selection update the {@code PUT} controller
     * calls, admission freezing the pair in one transaction, a second message with another pair being
     * refused, the same guard refusing the update, the real dispatch recording the native receipt, and a
     * cancelled first run leaving the conversation LOCKED.
     */
    private JsonNode admitDispatchAndReadReceipt(Observation observation) {
        conversationId = UUID.randomUUID();
        conversations.insert(conversationId, projectId, observation.providerId(), "real cli", null);
        conversations.updateExecution(conversationId, observation.model(), observation.level());
        var admitted = journal.admit(new RunJournal.Admission(UUID.randomUUID(), projectId, conversationId,
            TURN_TEXT, observation.frozenSelection(), "real-cli-" + observation.providerId() + "-1",
            ProcessSupervisor.unitName("real-cli-" + observation.providerId()), 1L));
        UUID runId = admitted.runId();
        assertFalse(admitted.replay());

        var locked = conversations.find(conversationId).orElseThrow();
        assertEquals(ConversationRepository.ExecutionState.LOCKED, locked.executionState());
        assertEquals(observation.model(), locked.modelId());
        assertEquals(observation.level(), locked.thoughtLevel());
        assertEquals(2L, locked.executionRevision(),
            "the selection update is revision 1 and the lock is its own revision");
        assertEquals(runId, locked.executionLockedByRunId());
        assertNotNull(locked.executionLockedAt());

        // A second message that asks for another model must be refused, and must write nothing.
        var otherFrozen = observation.frozenSelection().deepCopy();
        otherFrozen.put("model", observation.otherModel());
        var refused = assertThrows(RepositoryException.class, () -> journal.admit(
            new RunJournal.Admission(UUID.randomUUID(), projectId, conversationId, TURN_TEXT, otherFrozen,
                "real-cli-" + observation.providerId() + "-2",
                ProcessSupervisor.unitName("real-cli-other"), 2L)));
        assertEquals(ErrorCode.CONVERSATION_EXECUTION_LOCKED, refused.code());
        assertEquals(1, count("select count(*) from task_run"), "the refused second message writes no run");
        assertEquals(1, count("select count(*) from message"), "the refused second message writes no message");

        // The same guard the execution PUT controller calls: a second tab cannot change the locked pair.
        var putRefused = assertThrows(RepositoryException.class,
            () -> conversations.updateExecution(conversationId, observation.otherModel(), null));
        assertEquals(ErrorCode.CONVERSATION_EXECUTION_LOCKED, putRefused.code());
        assertEquals(409, putRefused.code().httpStatus(),
            "the code the execution route's error advice renders is the documented 409");
        assertEquals(observation.model(), conversations.find(conversationId).orElseThrow().modelId(),
            "a refused update changes nothing");

        var capture = new Capture();
        var dispatcher = dispatcher(new CapturingSupervisor(capture));
        var entry = claim(runId);
        var dispatchFailure = new AtomicReference<Throwable>();
        var thread = new Thread(() -> {
            try {
                dispatcher.run(entry);
            } catch (Throwable failure) {
                dispatchFailure.set(failure);
            }
        }, "real-cli-dispatch");
        thread.setDaemon(true);
        thread.start();

        JsonNode applied = awaitApplied(runId, capture);
        assertTrue(applied.path("observed").asBoolean(),
            "the native receipt must have been observed, not assumed: " + applied);
        assertEquals("session-receipt", applied.path("source").asString());
        for (String field : List.of("model", "approvalPolicy", "sandbox", "thoughtLevel"))
            assertTrue(applied.has(field), "applied_selection must carry " + field + ": " + applied);
        assertEquals(observation.model(), nativeReceiptValue(capture, observation, "model"));
        assertEquals(observation.level(), nativeReceiptValue(capture, observation, "thoughtLevel"),
            "the raw native receipt must name the effort, not only the product's projection of it");

        // Stop rather than wait for an answer: the claim is the receipt, and a cancelled first run must
        // keep the lock. A run that already completed on its own is equally fine.
        var outcome = new RunStopService(runs, new LiveDrivers(), gate, cleanup).stop(runId);
        assertTrue(outcome == RunStopService.Outcome.STOPPED || outcome == RunStopService.Outcome.ALREADY_ENDED,
            "the first run must be stoppable or already ended, got " + outcome
                + "; stderr=" + capture.stderr.tail(20));
        join(thread, Duration.ofSeconds(90));

        var ended = runs.find(runId).orElseThrow();
        assertTrue(ended.terminal(), "the run must have ended, state=" + ended.state());
        if (ended.endReason() == RunEndReason.CANCELLED)
            assertNotNull(ended.stoppedAt(), "a cancelled run must carry its confirmed stop");
        var stillLocked = conversations.find(conversationId).orElseThrow();
        assertEquals(ConversationRepository.ExecutionState.LOCKED, stillLocked.executionState(),
            "a failed or cancelled first run does not make the conversation editable again");
        assertEquals(runId, stillLocked.executionLockedByRunId());

        writeFrames("run-" + observation.providerId() + ".frames.jsonl", capture);
        writeSummary("run-" + observation.providerId() + ".json",
            summary(observation.providerId(), observation.model(), capture)
                .set("observation", JSON.valueToTree(observation.describe()))
                .set("frozenSelection", JSON.readTree(rowText(
                    "select frozen_selection::text from task_run where run_id=?", runId)))
                .set("appliedSelection", applied)
                .set("conversation", JSON.readTree(rowText("select row_to_json(c)::text from "
                    + "(select execution_state, execution_revision, execution_locked_by_run_id, model_id, "
                    + "thought_level from conversation where conversation_id=?) c", conversationId))));
        writeSummary("run-" + observation.providerId() + "-end.json", JSON.createObjectNode()
            .put("providerId", observation.providerId())
            .put("runId", runId.toString())
            .put("state", ended.state())
            .put("endReason", String.valueOf(ended.endReason()))
            .put("nativeOutcome", String.valueOf(ended.nativeOutcome()))
            .put("stopOutcome", outcome.name())
            .put("stoppedAt", String.valueOf(ended.stoppedAt()))
            .put("conversationState", stillLocked.executionState())
            .put("appliedSelection", applied.toString()));
        return applied;
    }

    // ------------------------------------------------------------------------------------------------
    // Observations: the only source of the model/effort a run may use
    // ------------------------------------------------------------------------------------------------

    /** What section A observed, as the frozen document section B admits. */
    private record Observation(String providerId, String model, String level, String otherModel,
                               String approvalPolicy, String sandbox, ObjectNode frozenSelection) {

        Map<String, Object> describe() {
            var described = new LinkedHashMap<String, Object>();
            described.put("providerId", providerId);
            described.put("model", model);
            described.put("level", level);
            described.put("otherModel", otherModel);
            described.put("approvalPolicy", approvalPolicy);
            described.put("sandbox", sandbox);
            return described;
        }
    }

    /**
     * Codex's observation: the default model from {@code model/list}, and an effort that is <em>not</em> its
     * default, so the receipt can only report it if the requested value was actually applied.
     */
    private Observation observeCodex() {
        var capture = new Capture();
        var reading = discover(PROVIDER_CODEX, null, capture);
        assertEquals(State.READY, reading.state(), "codex discovery failed: " + reading.error());
        JsonNode models = storedBody(PROVIDER_CODEX, projectId.toString()).path("models");
        JsonNode chosen = null;
        for (JsonNode model : models) if (model.path("default").asBoolean(false)) chosen = model;
        if (chosen == null) chosen = models.size() > 0 ? models.get(0) : null;
        assertNotNull(chosen, "the real model/list named no model");
        var levels = new ArrayList<String>();
        String defaultLevel = null;
        for (JsonNode level : chosen.path("thoughtLevels")) {
            levels.add(level.path("id").asString());
            if (level.path("default").asBoolean(false)) defaultLevel = level.path("id").asString();
        }
        assertTrue(levels.size() > 1, "the chosen model must offer more than one effort: " + levels);
        String markedDefault = defaultLevel;
        String level = levels.stream().filter(candidate -> !candidate.equals(markedDefault))
            .reduce((first, second) -> second)
            .orElseThrow(() -> new AssertionError("no non-default effort to prove the receipt with: " + levels));
        String other = null;
        for (JsonNode model : models)
            if (!model.path("id").asString().equals(chosen.path("id").asString())) {
                other = model.path("id").asString();
                break;
            }
        assertNotNull(other, "a second model is needed for the locked-pair conflict");
        var frozen = JSON.createObjectNode()
            .put("providerId", PROVIDER_CODEX)
            .put("model", chosen.path("id").asString())
            .put("approvalPolicy", "on-request")
            .put("sandbox", "workspace-write")
            .put("thoughtLevel", level);
        writeSummary("observation-codex.json", JSON.createObjectNode()
            .put("model", chosen.path("id").asString())
            .put("level", level)
            .put("defaultLevel", String.valueOf(defaultLevel))
            .set("levels", JSON.valueToTree(levels))
            .put("otherModel", other));
        return new Observation(PROVIDER_CODEX, chosen.path("id").asString(), level, other,
            "on-request", "workspace-write", frozen);
    }

    /**
     * CodeBuddy's observation: a model the receipt offers and whose own effort list is part of that receipt.
     *
     * <p>The pair is read from the native receipt the discovery probe captured, not from a constant: the
     * product's catalog drops {@code _meta.effortOptions}, so those hints choose a candidate. The test
     * then discovers that model's actual configOptions, just as the model selector does, before admission.
     */
    private Observation observeCodebuddy() {
        var capture = new Capture();
        var reading = discover(PROVIDER_CODEBUDDY, null, capture);
        assertEquals(State.READY, reading.state(), "codebuddy discovery failed: " + reading.error());
        JsonNode receipt = firstResultWith(capture, "models");
        assertNotNull(receipt, "the session/new receipt must carry the model menu");
        var offered = new ArrayList<String>();
        for (JsonNode value : configOption(capture, "model").path("options"))
            offered.add(value.path("value").asString());
        String model = null;
        String level = null;
        String other = null;
        for (JsonNode candidate : receipt.path("models").path("availableModels")) {
            String id = candidate.path("modelId").asString();
            if (!offered.contains(id)) continue;
            var efforts = new ArrayList<String>();
            for (JsonNode effort : candidate.path("_meta").path("effortOptions"))
                efforts.add(effort.path("value").asString());
            if (efforts.isEmpty()) continue;
            if (model == null) {
                model = id;
                level = efforts.get(efforts.size() - 1);
            } else if (!id.equals(model)) {
                other = id;
            }
        }
        assertNotNull(model, "no offered model advertised an effort in its receipt");
        assertNotNull(other, "a second offered model is needed for the locked-pair conflict");
        var selectedCapture = new Capture();
        var selected = discover(PROVIDER_CODEBUDDY, model, selectedCapture);
        assertEquals(State.READY, selected.state(), "selected model discovery failed: " + selected.error());
        var confirmedLevels = new ArrayList<String>();
        for (JsonNode candidate : storedBody(PROVIDER_CODEBUDDY, projectId + "|" + model).path("models")) {
            if (!model.equals(candidate.path("id").asString())) continue;
            for (JsonNode effort : candidate.path("thoughtLevels"))
                confirmedLevels.add(effort.path("id").asString());
        }
        assertTrue(confirmedLevels.contains(level),
            "the selected model's own receipt must confirm " + level + ", got " + confirmedLevels);
        writeFrames("observation-codebuddy-model.frames.jsonl", selectedCapture);
        var frozen = JSON.createObjectNode()
            .put("providerId", PROVIDER_CODEBUDDY)
            .put("model", model)
            .put("approvalPolicy", "fullAccess")
            .putNull("sandbox")
            .put("thoughtLevel", level);
        writeSummary("observation-codebuddy.json", JSON.createObjectNode()
            .put("model", model)
            .put("level", level)
            .put("otherModel", other)
            .set("confirmedLevels", JSON.valueToTree(confirmedLevels))
            .set("offeredModels", JSON.valueToTree(offered)));
        return new Observation(PROVIDER_CODEBUDDY, model, level, other, "fullAccess", null, frozen);
    }

    // ------------------------------------------------------------------------------------------------
    // Discovery plumbing
    // ------------------------------------------------------------------------------------------------

    /**
     * Runs one prompt-free observation through the product's service and probe, over a real process.
     *
     * <p>The supervisor is the real {@link LocalProcessSupervisor}, wrapped only to record the argv and the
     * bytes of both pipes. That recording is what turns "no prompt was sent" from an inference into a
     * protocol fact.
     */
    private ProviderCatalogDiscoveryService.Reading discover(String providerId, String modelId, Capture capture) {
        var supervisor = new CapturingSupervisor(capture);
        var store = ProviderCatalogDiscoveryService.CatalogStore.jdbc(catalogs, projects, runs);
        var probe = new ProcessCatalogProbe(providers, supervisor);
        ProviderCatalogDiscoveryService.CatalogProbe traced = (provider, cwd, model, timeout) -> {
            System.out.println("[real-cli] probe start provider=" + provider + " model=" + model
                + " cwd=" + cwd + " timeout=" + timeout);
            long started = System.nanoTime();
            try {
                var observed = probe.probe(provider, cwd, model, timeout);
                System.out.println("[real-cli] probe returned in " + Duration.ofNanos(System.nanoTime() - started)
                    + " source=" + (observed == null ? "null" : observed.source()));
                return observed;
            } catch (RuntimeException | InterruptedException failed) {
                System.out.println("[real-cli] probe threw in " + Duration.ofNanos(System.nanoTime() - started)
                    + ": " + failed);
                throw failed;
            }
        };
        try (var service = new ProviderCatalogDiscoveryService(store, traced, Clock.systemUTC())) {
            var receipt = service.refresh(providerId, projectId, modelId);
            assertEquals(State.LOADING, receipt.state(),
                "a refresh must answer a receipt before the probe finishes");
            long budget = Long.parseLong(System.getProperty("AM_REAL_CLI_DISCOVERY_WAIT_SECONDS", "90"));
            long deadline = System.nanoTime() + Duration.ofSeconds(budget).toNanos();
            while (System.nanoTime() < deadline) {
                var reading = service.read(providerId, projectId, modelId);
                if (reading.state() == State.READY || reading.state() == State.FAILED) return reading;
                try {
                    Thread.sleep(100);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    fail("interrupted while waiting for the discovery");
                }
            }
            return fail("the discovery did not finish within " + budget + "s; methods=" + capture.methods()
                + "; inbound=" + capture.inbound.size() + "; stderr=" + capture.stderr.tail(20)
                + "; threads=" + threadDump(providerId) + "; lastInbound=" + lastInbound(capture));
        }
    }

    /** Every platform thread's stack, written to evidence so the stuck frame is inspectable. */
    private static String threadDump(String providerId) {
        var text = new StringBuilder();
        for (var entry : Thread.getAllStackTraces().entrySet()) {
            text.append("\n# ").append(entry.getKey().getName()).append(' ')
                .append(entry.getKey().getState());
            for (var frame : entry.getValue()) text.append("\n    at ").append(frame);
        }
        String name = "threads-" + providerId + "-" + System.nanoTime() + ".txt";
        write(name, text.toString());
        return "evidence/" + name;
    }

    private static String lastInbound(Capture capture) {
        synchronized (capture.inbound) {
            int from = Math.max(0, capture.inbound.size() - 2);
            var text = new StringBuilder();
            for (int index = from; index < capture.inbound.size(); index++)
                text.append(JSON.writeValueAsString(capture.inbound.get(index)));
            return text.length() == 0 ? "(none)" : text.toString();
        }
    }

    /** Every outbound method the pipe saw, in order: the protocol-level proof of what the CLI was asked. */
    private static void assertOnlyHandshakeMethods(Capture capture, List<String> expected) {
        var methods = capture.methods();
        assertEquals(expected, methods,
            "the CLI must be asked for the handshake and the enumeration only, got " + methods);
        for (String forbidden : List.of("turn/start", "session/prompt", "turn/interrupt"))
            assertFalse(methods.contains(forbidden), "no turn frame may be written by a discovery: " + forbidden);
    }

    /** A discovery is not a turn: no message, run, event, decision or conversation may be created. */
    private static void assertNoBusinessRows() {
        assertEquals(0, count("select count(*) from message"), "a discovery writes no user message");
        assertEquals(0, count("select count(*) from task_run"), "a discovery is not a business run");
        assertEquals(0, count("select count(*) from event"), "a discovery has no timeline");
        assertEquals(0, count("select count(*) from decision"), "a discovery asks nothing");
        assertEquals(0, count("select count(*) from conversation"), "a discovery opens no business conversation");
        assertEquals(0, count("select count(*) from task_run where unit_name like 'catalog-%'"),
            "the probe id must never be stored as a run");
    }

    /** The probe's process group must be gone once the observation returned. */
    private static void assertProcessGone(Capture capture) {
        assertTrue(capture.launchCount.get() >= 1, "the discovery must have launched the real CLI once");
        assertTrue(capture.releases.contains(capture.runIds.getFirst()),
            "the probe must release the run it launched: " + capture.releases);
        long pid = capture.pid;
        assertTrue(pid > 0, "the launch must report an OS pid");
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            if (ProcessHandle.of(pid).map(handle -> !handle.isAlive()).orElse(true)) return;
            try {
                Thread.sleep(50);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        fail("the discovery left process " + pid + " alive; methods=" + capture.methods());
    }

    private JsonNode storedCatalog(String providerId, String contextKey) {
        String text = rowText("select row_to_json(c)::text from (select provider_id, context_key, cli_version, "
            + "source, catalog::text, observed_at from provider_model_catalog where provider_id=? "
            + "and context_key=?) c", providerId, contextKey);
        assertNotNull(text, "no catalog row for " + providerId + " / " + contextKey);
        return JSON.readTree(text);
    }

    private JsonNode storedBody(String providerId, String contextKey) {
        return JSON.readTree(storedCatalog(providerId, contextKey).path("catalog").asString());
    }

    // ------------------------------------------------------------------------------------------------
    // Dispatch plumbing
    // ------------------------------------------------------------------------------------------------

    private RunDispatcher dispatcher(ProcessSupervisor supervisor) {
        cleanup = new RunCleanupService(RunCleanupService.Store.of(runs, journal), supervisor, gate);
        return new RunDispatcher(runs, projects, conversations, journal, new DecisionRepository(jdbc),
            providers, supervisor, new LiveDrivers(), Clock.systemUTC(), gate, cleanup,
            new AttachmentRepository(jdbc), attachmentDirectory);
    }

    /** The FIFO head has to be claimed before it can be dispatched: beginSend no longer promotes QUEUED. */
    private QueueEntry claim(UUID runId) {
        var run = runs.find(runId).orElseThrow();
        return queue.claimNext(run.projectId(), 1)
            .orElseThrow(() -> new AssertionError("run " + runId + " was not claimable"));
    }

    /** Waits for the durable receipt of the first turn, bounded; an early terminal is a named failure. */
    private JsonNode awaitApplied(UUID runId, Capture capture) {
        long deadline = System.nanoTime() + Duration.ofSeconds(120).toNanos();
        while (System.nanoTime() < deadline) {
            String applied = rowText("select applied_selection::text from task_run where run_id=?", runId);
            if (applied != null) return JSON.readTree(applied);
            String state = rowText("select state from task_run where run_id=?", runId);
            if ("ENDED".equals(state)) {
                String why = rowText("select concat(end_reason, '/', coalesce(native_outcome,'-')) "
                    + "from task_run where run_id=?", runId);
                fail("the run ended before a native receipt was recorded: " + why
                    + "; methods=" + capture.methods() + "; stderr=" + capture.stderr.tail(20));
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                fail("interrupted while waiting for the native receipt");
            }
        }
        return fail("no applied_selection within 120s; methods=" + capture.methods()
            + "; stderr=" + capture.stderr.tail(20));
    }

    /**
     * The same value read from the raw native receipt frame, not from the product's projection.
     *
     * <p>Codex answers {@code thread/start} with {@code model} and {@code reasoningEffort}; CodeBuddy
     * answers {@code session/set_config_option} with refreshed {@code configOptions}, whose last receipt is
     * the applied state. Reading the frame is what keeps the product's projection honest instead of
     * comparing the product with itself.
     */
    private static String nativeReceiptValue(Capture capture, Observation observation, String field) {
        synchronized (capture.inbound) {
            if (PROVIDER_CODEX.equals(observation.providerId())) {
                for (JsonNode inbound : capture.inbound) {
                    JsonNode result = inbound.path("result");
                    if (!result.has("thread")) continue;
                    return "model".equals(field) ? result.path("model").asString()
                        : result.path("reasoningEffort").asString();
                }
                return fail("no thread/start receipt was captured for codex");
            }
            for (int index = capture.inbound.size() - 1; index >= 0; index--) {
                JsonNode options = capture.inbound.get(index).path("result").path("configOptions");
                if (!options.isArray() || options.isEmpty()) continue;
                for (JsonNode option : options) {
                    String id = option.path("id").asString("");
                    if ("model".equals(field) && "model".equals(id))
                        return option.path("currentValue").asString();
                    if ("thoughtLevel".equals(field) && "thought_level".equals(id))
                        return option.path("currentValue").asString();
                }
            }
            return fail("no session receipt was captured for codebuddy");
        }
    }

    // ------------------------------------------------------------------------------------------------
    // Capture: the real pipes, recorded
    // ------------------------------------------------------------------------------------------------

    /** One observation's or run's argv and both pipes, exactly as they crossed the process boundary. */
    private static final class Capture {
        final List<String> runIds = new CopyOnWriteArrayList<>();
        final List<List<String>> argvs = new CopyOnWriteArrayList<>();
        final List<String> executables = new CopyOnWriteArrayList<>();
        final List<Path> workingDirectories = new CopyOnWriteArrayList<>();
        final List<String> releases = new CopyOnWriteArrayList<>();
        final List<JsonNode> outbound = Collections.synchronizedList(new ArrayList<>());
        final List<JsonNode> inbound = Collections.synchronizedList(new ArrayList<>());
        final List<String> unparsed = Collections.synchronizedList(new ArrayList<>());
        final Tail stderr = new Tail(200);
        final AtomicInteger launchCount = new AtomicInteger();
        volatile long pid = -1;

        List<String> methods() {
            var methods = new ArrayList<String>();
            synchronized (outbound) {
                for (JsonNode frame : outbound) {
                    String method = frame.path("method").asString("");
                    if (!method.isBlank()) methods.add(method);
                }
            }
            return methods;
        }
    }

    /** A bounded tail of the CLI's stderr, for a failure message that names the real cause. */
    private static final class Tail {
        private final List<String> lines = new CopyOnWriteArrayList<>();
        private final int limit;

        Tail(int limit) { this.limit = limit; }

        void add(String line) {
            lines.add(line);
            while (lines.size() > limit) lines.remove(0);
        }

        List<String> tail(int count) {
            int from = Math.max(0, lines.size() - count);
            return List.copyOf(lines.subList(from, lines.size()));
        }
    }

    /**
     * The real supervisor, wrapped to record what crossed the pipe.
     *
     * <p>It changes no behaviour: launch, stop, release and end-facts all go to the same
     * {@link LocalProcessSupervisor} the product uses on a host without systemd.
     */
    private static final class CapturingSupervisor implements ProcessSupervisor {
        private final LocalProcessSupervisor delegate = new LocalProcessSupervisor();
        private final Capture capture;
        private final Map<String, RuntimeIo> pipes = new java.util.concurrent.ConcurrentHashMap<>();

        CapturingSupervisor(Capture capture) { this.capture = capture; }

        @Override public RunHandle launch(String runId, LaunchSpec spec) {
            var handle = delegate.launch(runId, spec);
            capture.launchCount.incrementAndGet();
            capture.runIds.add(runId);
            capture.executables.add(spec.executable());
            capture.argvs.add(List.copyOf(spec.arguments()));
            capture.workingDirectories.add(spec.workingDirectory());
            capture.pid = handle.pid();
            return handle;
        }

        @Override public StopOutcome stop(String runId) { return delegate.stop(runId); }

        @Override public void release(String runId) {
            capture.releases.add(runId);
            delegate.release(runId);
        }

        @Override public EndFacts endFacts(String runId) { return delegate.endFacts(runId); }

        @Override public Optional<Boolean> present(String runId) { return delegate.present(runId); }

        @Override public RuntimeIo io(String runId) {
            return pipes.computeIfAbsent(runId, key -> {
                RuntimeIo real = delegate.io(key);
                return new RuntimeIo() {
                    @Override public OutputStream stdin() {
                        return new RecordingOutput(real.stdin(), capture);
                    }

                    @Override public InputStream stdout() {
                        return new RecordingInput(real.stdout(), capture.inbound, capture.unparsed, !runId.startsWith("catalog-"));
                    }

                    @Override public InputStream stderr() {
                        return new RecordingInput(real.stderr(), null, capture.unparsed, !runId.startsWith("catalog-")) {
                            @Override void line(String text) { capture.stderr.add(text); }
                        };
                    }
                };
            });
        }
    }

    /** Forwards writes unchanged and records each complete NDJSON frame the client sent. */
    private static final class RecordingOutput extends OutputStream {
        private final OutputStream delegate;
        private final Capture capture;
        private final ByteArrayOutputStream line = new ByteArrayOutputStream();

        RecordingOutput(OutputStream delegate, Capture capture) {
            this.delegate = delegate;
            this.capture = capture;
        }

        @Override public void write(int value) throws IOException {
            delegate.write(value);
            synchronized (line) {
                if (value == '\n') record();
                else line.write(value);
            }
        }

        @Override public void write(byte[] bytes, int offset, int length) throws IOException {
            delegate.write(bytes, offset, length);
            synchronized (line) {
                for (int index = 0; index < length; index++) {
                    int value = bytes[offset + index] & 0xff;
                    if (value == '\n') record();
                    else line.write(value);
                }
            }
        }

        @Override public void flush() throws IOException { delegate.flush(); }

        @Override public void close() throws IOException { delegate.close(); }

        private void record() {
            String text = line.toString(StandardCharsets.UTF_8).strip();
            line.reset();
            if (text.isEmpty()) return;
            try {
                capture.outbound.add(JSON.readTree(text));
            } catch (RuntimeException notJson) {
                capture.unparsed.add("out: " + text);
            }
        }
    }

    /** Forwards reads unchanged and records each complete NDJSON frame the CLI answered. */
    private static class RecordingInput extends InputStream {
        private final InputStream delegate;
        private final List<JsonNode> sink;
        private final List<String> unparsed;
        private final ByteArrayOutputStream line = new ByteArrayOutputStream();
        private final boolean asynchronousClose;
        private final java.util.concurrent.atomic.AtomicBoolean closing =
            new java.util.concurrent.atomic.AtomicBoolean();

        RecordingInput(InputStream delegate, List<JsonNode> sink, List<String> unparsed, boolean asynchronousClose) {
            this.delegate = delegate;
            this.sink = sink;
            this.unparsed = unparsed;
            this.asynchronousClose = asynchronousClose;
        }

        @Override public int read() throws IOException {
            int value = delegate.read();
            if (value >= 0) capture(value);
            return value;
        }

        @Override public int read(byte[] bytes, int offset, int length) throws IOException {
            int read = delegate.read(bytes, offset, length);
            for (int index = 0; index < read; index++) capture(bytes[offset + index] & 0xff);
            return read;
        }

        @Override public int available() throws IOException { return delegate.available(); }

        /**
         * Discovery closes the real stream synchronously, so this suite proves product cleanup.
         * Business-run recording retains its separate Windows close workaround; the discovery path
         * no longer uses that workaround and must stop the process before closing these pipes.
         */
        @Override public void close() throws IOException {
            if (!closing.compareAndSet(false, true)) return;
            if (!asynchronousClose) { delegate.close(); return; }
            Thread.ofVirtual().name("recording-close").start(() -> {
                try {
                    delegate.close();
                } catch (IOException ignored) {
                    // The process teardown closes it too; a second close is not an event.
                }
            });
        }

        private void capture(int value) {
            synchronized (line) {
                if (value == '\n') record();
                else line.write(value);
            }
        }

        /** Overridden by the stderr recorder, which keeps a tail instead of parsing frames. */
        void line(String text) {
            if (sink == null) {
                unparsed.add("err: " + text);
                return;
            }
            try {
                sink.add(JSON.readTree(text));
            } catch (RuntimeException notJson) {
                unparsed.add("in: " + text);
            }
        }

        private void record() {
            String text = line.toString(StandardCharsets.UTF_8).strip();
            line.reset();
            if (!text.isEmpty()) line(text);
        }
    }

    // ------------------------------------------------------------------------------------------------
    // Evidence and fixtures
    // ------------------------------------------------------------------------------------------------

    private static ObjectNode summary(String providerId, String modelId, Capture capture) {
        var summary = JSON.createObjectNode();
        summary.put("providerId", providerId);
        summary.put("modelId", modelId);
        summary.put("launchCount", capture.launchCount.get());
        summary.put("executable", capture.executables.isEmpty() ? null : capture.executables.getFirst());
        summary.set("arguments", JSON.valueToTree(capture.argvs.isEmpty() ? List.of() : capture.argvs.getFirst()));
        summary.put("workingDirectory",
            capture.workingDirectories.isEmpty() ? null : capture.workingDirectories.getFirst().toString());
        summary.put("pid", capture.pid);
        summary.set("methods", JSON.valueToTree(capture.methods()));
        summary.set("releases", JSON.valueToTree(capture.releases));
        summary.put("outboundFrames", capture.outbound.size());
        summary.put("inboundFrames", capture.inbound.size());
        summary.set("unparsed", JSON.valueToTree(capture.unparsed));
        summary.set("stderrTail", JSON.valueToTree(capture.stderr.tail(40)));
        return summary;
    }

    private static void writeFrames(String name, Capture capture) {
        var text = new StringBuilder();
        synchronized (capture.outbound) {
            for (JsonNode frame : capture.outbound)
                text.append("{\"dir\":\"out\",\"frame\":").append(JSON.writeValueAsString(frame)).append("}\n");
        }
        synchronized (capture.inbound) {
            for (JsonNode frame : capture.inbound)
                text.append("{\"dir\":\"in\",\"frame\":").append(JSON.writeValueAsString(frame)).append("}\n");
        }
        for (String unparsed : capture.unparsed)
            text.append("{\"dir\":\"raw\",\"line\":").append(JSON.writeValueAsString(unparsed)).append("}\n");
        write(name, text.toString());
    }

    private static void writeSummary(String name, JsonNode node) {
        write(name, JSON.writeValueAsString(node));
    }

    private static void write(String name, String text) {
        try {
            Path target = evidenceDir.resolve(name);
            Files.writeString(target, text, StandardCharsets.UTF_8);
            System.out.println("real-cli evidence: " + target.toAbsolutePath());
        } catch (IOException unwritable) {
            throw new IllegalStateException("cannot write evidence " + name, unwritable);
        }
    }

    /** The receipt of the CLI versions and the proxy the child processes inherited. */
    private static void writeEnvironment() {
        var environment = JSON.createObjectNode();
        environment.put("capturedAt", STAMP.format(Instant.now()));
        environment.put("os", System.getProperty("os.name") + " " + System.getProperty("os.version"));
        environment.put("java", System.getProperty("java.version"));
        environment.put("gate", GATE + "=" + System.getenv(GATE));
        environment.put("codexExecutable", codexExecutable);
        environment.put("codebuddyExecutable", codebuddyExecutable);
        environment.put("codexVersion", version(codexExecutable));
        environment.put("codebuddyVersion", version(codebuddyExecutable));
        for (String key : List.of("HTTP_PROXY", "HTTPS_PROXY", "http_proxy", "https_proxy", "NO_PROXY"))
            environment.put("inherited." + key, System.getenv(key) == null ? "" : System.getenv(key));
        writeSummary("environment.json", environment);
    }

    /** Runs {@code <cli> --version} and returns its first non-blank line, or the failure. */
    private static String version(String executable) {
        try {
            var process = new ProcessBuilder(executable, "--version").redirectErrorStream(true).start();
            process.getOutputStream().close();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            process.waitFor(30, TimeUnit.SECONDS);
            return output.strip().lines().findFirst().orElse("");
        } catch (IOException | InterruptedException failed) {
            if (failed instanceof InterruptedException) Thread.currentThread().interrupt();
            return "unavailable: " + failed;
        }
    }

    private static Path evidenceRoot() {
        String configured = System.getenv(EVIDENCE_DIR);
        if (configured != null && !configured.isBlank()) return Path.of(configured).toAbsolutePath();
        return Path.of(System.getProperty("basedir", "."), "target", "realcli-evidence",
            STAMP.format(Instant.now())).toAbsolutePath().normalize();
    }

    /** The operator override wins; the measured install path of this host is the fallback. */
    private static String executable(String property, String fallback) {
        String value = System.getenv(property);
        if (value == null || value.isBlank()) value = System.getProperty(property);
        return value == null || value.isBlank() ? fallback : value.strip();
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank())
            throw new IllegalStateException("Required integration configuration missing: " + name);
        return value;
    }

    /** The first captured receipt that carries the named object, or null. */
    private static JsonNode firstResultWith(Capture capture, String field) {
        synchronized (capture.inbound) {
            for (JsonNode inbound : capture.inbound) {
                JsonNode result = inbound.path("result");
                if (result.has(field)) return result;
            }
        }
        return null;
    }

    /**
     * The option object of the <em>last</em> receipt that carries it, or an empty node.
     *
     * <p>ACP's later receipts are the applied state: {@code session/set_config_option} answers with the
     * complete option set, so the session receipt's {@code currentValue} is the CLI's default rather than
     * the value the probe asked for. Reading the last one is what makes {@code currentValue} evidence.
     */
    private static JsonNode configOption(Capture capture, String id) {
        synchronized (capture.inbound) {
            for (int index = capture.inbound.size() - 1; index >= 0; index--) {
                JsonNode options = capture.inbound.get(index).path("result").path("configOptions");
                if (!options.isArray()) continue;
                for (JsonNode option : options)
                    if (id.equals(option.path("id").asString(""))) return option;
            }
        }
        return JSON.createObjectNode();
    }

    private static String rowText(String sql, Object... arguments) {
        try {
            return jdbc.queryForObject(sql, String.class, arguments);
        } catch (org.springframework.dao.EmptyResultDataAccessException missing) {
            return null;
        }
    }

    private static int count(String sql) {
        Integer total = jdbc.queryForObject(sql, Integer.class);
        return total == null ? 0 : total;
    }

    private static void join(Thread thread, Duration budget) {
        try {
            thread.join(budget.toMillis());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            fail("interrupted while waiting for the dispatch thread");
        }
        assertFalse(thread.isAlive(), "the dispatch thread did not finish within " + budget);
    }

    /** Named so the sandbox comparison is the product's own rule, not a string equality of two dialects. */
    private static String normalizedSandbox(String token) {
        return ApprovalMode.normalizeSandbox(token);
    }
}
