package dev.agentsmaster.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.agentsmaster.adapter_api.driver.AgentDriver;
import dev.agentsmaster.adapter_api.driver.AgentSignalSink;
import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.DecisionRepository;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.ProviderCatalogRepository;
import dev.agentsmaster.persistence.RunJournal;
import dev.agentsmaster.persistence.TaskRunRepository;
import dev.agentsmaster.runner.decision.LiveDrivers;
import dev.agentsmaster.runner.run.RunCleanupService;
import dev.agentsmaster.runner.run.RunControlGate;
import dev.agentsmaster.runner.run.RunStopService;
import dev.agentsmaster.runtime.RuntimeIo;
import dev.agentsmaster.runtime.provider.LaunchRequest;
import dev.agentsmaster.runtime.provider.Provider;
import dev.agentsmaster.runtime.provider.ProviderDescriptor;
import dev.agentsmaster.runtime.provider.ProviderRegistry;
import dev.agentsmaster.web.api.ConversationController;
import dev.agentsmaster.web.api.ConversationLifecycleService;
import dev.agentsmaster.web.api.MessageController;
import dev.agentsmaster.web.api.RunController;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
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
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The first accepted message freezes a new conversation's execution (production issue 2).
 *
 * <p>These cases are the whole rule: the lock happens in the admitting transaction, a refused admission
 * leaves the conversation editable, the ending of the run does not unlock it, two tabs cannot freeze two
 * different pairs, a lost receipt replays the original frozen request, and later turns cannot change the
 * model. LEGACY conversations keep their old behaviour and are never retrofitted.
 *
 * <p>The database is real because the claims are about one transaction: a mocked repository would not show
 * that the run, the message, the lock and the revision commit or roll back together.
 */
class ConversationExecutionLockIT {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String CSRF = "execution-lock-it-token";

    private JdbcTemplate admin;
    private JdbcTemplate jdbc;
    private String schema;

    private MockMvc mvc;
    private ConversationRepository conversations;
    private TaskRunRepository runs;
    private UUID actor;
    private UUID projectId;
    private UUID conversationId;
    private AtomicBoolean catalogProbeBlocked;

    private void database() {
        String url = required("AGENTSMASTER_TEST_JDBC_URL");
        String user = required("AGENTSMASTER_TEST_JDBC_USER");
        String password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        schema = "execution_lock_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + schema);
        var source = new DriverManagerDataSource(
            url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema, user, password);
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
        var transactions = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
        var projects = new ProjectRepository(jdbc);
        conversations = new ConversationRepository(jdbc);
        runs = new TaskRunRepository(jdbc);
        catalogProbeBlocked = new AtomicBoolean(false);
        var journal = new RunJournal(jdbc, transactions, () -> {
            org.junit.jupiter.api.Assertions.assertFalse(
                org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive(),
                "diagnostic must not hold the admission transaction while reading the gate");
            return catalogProbeBlocked.get();
        });
        var providers = new ProviderRegistry(List.of(new StubProvider("codex")));
        var gate = new RunControlGate();
        var cleanup = new RunCleanupService(RunCleanupService.Store.of(runs, journal), new NoSupervisor(), gate);
        var stops = new RunStopService(runs, new LiveDrivers(), gate, cleanup);

        projectId = UUID.randomUUID();
        projects.insert(projectId, "lock-project", Path.of("target", "lock-project").toAbsolutePath().toString(),
            null, "codex", null);
        conversationId = UUID.randomUUID();
        conversations.insert(conversationId, projectId, "codex", "lock chat", null);
        new ProviderCatalogRepository(jdbc).upsert("codex", projectId.toString(), "test", "model-list",
            JSON.readTree("""
                {"models":[
                  {"id":"gpt-5-codex","default":true,"thoughtLevels":[{"id":"high","default":true}]},
                  {"id":"gpt-5-mini","thoughtLevels":[{"id":"low","default":true}]},
                  {"id":"plain-model","thoughtLevels":[]},
                  {"id":"unobserved-model"}
                ],"thoughtLevels":[{"id":"high","default":true}]}
                """));

        mvc = MockMvcBuilders.standaloneSetup(
                new ConversationController(projects, conversations, providers, new ProviderCatalogRepository(jdbc),
                    new ConversationLifecycleService(jdbc, transactions, conversations)),
                new MessageController(conversations, projects, journal),
                new RunController(runs, conversations, stops))
            .setControllerAdvice(new ContractErrorAdvice())
            .setMessageConverters(new JacksonJsonHttpMessageConverter(JsonMapper.builder().build()))
            .build();
    }

    @Test
    void absentCatalogAndKnownBlockedGateReturnDiagnosticWithoutWrites() throws Exception {
        jdbc.update("delete from provider_model_catalog where context_key=?", projectId.toString());
        catalogProbeBlocked.set(true);
        var response = submit("blocked", "hello", "explicit-model", null, 0L, 409);
        assertEquals("EXECUTION_ADMISSION_BLOCKED", response.path("code").asString());
        assertRefusedWithoutWrites();
    }

    @Test
    void absentCatalogWithAnUnconfirmedGateKeepsInvalidRequest() throws Exception {
        jdbc.update("delete from provider_model_catalog where context_key=?", projectId.toString());
        var response = submit("unconfirmed-gate", "hello", "explicit-model", null, 0L, 400);
        assertEquals("INVALID_REQUEST", response.path("code").asString());
        assertRefusedWithoutWrites();
    }

    @Test
    void absentCatalogWithoutKnownBlockKeepsInvalidRequest() throws Exception {
        jdbc.update("delete from provider_model_catalog where context_key=?", projectId.toString());
        var response = submit("unobserved", "hello", null, null, 0L, 400);
        assertEquals("INVALID_REQUEST", response.path("code").asString());
        assertRefusedWithoutWrites();
    }

    @Test
    void catalogObservationAndInvalidFieldsKeepExistingSemanticsWhenGateBlocked() throws Exception {
        catalogProbeBlocked.set(true);
        assertEquals("INVALID_REQUEST", submit("unknown", "hello", "invented", "high", 0L, 400).path("code").asString());
        jdbc.update("delete from provider_model_catalog where context_key=?", projectId.toString());
        assertEquals("INVALID_REQUEST", submit("no-model", "hello", null, null, 0L, 400).path("code").asString());
        assertEquals("INVALID_REQUEST", submit("native-default", "hello", "native-default", null, 0L, 400).path("code").asString());
        assertEquals("INVALID_REQUEST", submit("empty", "", null, null, 0L, 400).path("code").asString());
        assertRefusedWithoutWrites();
    }

    @Test
    void existingCatalogAllowsQueuingEvenWhenGateIsBlocked() throws Exception {
        catalogProbeBlocked.set(true);
        submit("existing-catalog", "hello", "gpt-5-codex", "high", 0L, 202);
        assertEquals(1, count("select count(*) from task_run"));
    }

    @Test
    void blockedGateDoesNotChangeReplayOrLaterQueuedTurn() throws Exception {
        var first = submit("saved", "hello", "gpt-5-codex", "high", 0L, 202);
        jdbc.update("delete from provider_model_catalog where context_key=?", projectId.toString());
        catalogProbeBlocked.set(true);
        var replay = submit("saved", "hello", "gpt-5-codex", "high", 0L, 202);
        assertTrue(replay.path("replay").asBoolean());
        assertEquals(first.path("runId").asString(), replay.path("runId").asString());
        submit("later", "again", "gpt-5-codex", "high", 1L, 202);
        assertEquals(2, count("select count(*) from task_run"));
    }

    @Test
    void firstAdmissionLocksSelectionInTheSameTransaction() throws Exception {
        JsonNode admitted = submit("first", "hello", "gpt-5-codex", "high", 0L, 202);

        var row = conversationRow();
        assertEquals("LOCKED", row.get("execution_state"));
        assertEquals("gpt-5-codex", row.get("model_id"));
        assertEquals("high", row.get("thought_level"));
        assertEquals(1L, ((Number) row.get("execution_revision")).longValue(),
            "the lock is a revision of the conversation, not a silent change");
        assertEquals(UUID.fromString(admitted.path("runId").asString()), row.get("execution_locked_by_run_id"));
        assertNotNull(row.get("execution_locked_at"));
        assertEquals(1, count("select count(*) from task_run"));
        assertEquals(1, count("select count(*) from message"));

        String frozen = jdbc.queryForObject("select frozen_selection::text from task_run where run_id=?",
            String.class, UUID.fromString(admitted.path("runId").asString()));
        assertEquals("gpt-5-codex", JSON.readTree(frozen).path("model").asString());
    }

    @Test
    void aNullDefaultCannotBeFrozenEvenWhenTheCatalogKnowsItsConcreteValue() throws Exception {
        submit("null-default", "hello", null, null, 0L, 400);
        assertRefusedWithoutWrites();
    }

    @Test
    void anUnknownModelCannotLockTheConversation() throws Exception {
        submit("unknown-model", "hello", "invented-model", "high", 0L, 400);
        assertRefusedWithoutWrites();
    }

    @Test
    void anotherModelsEffortCannotLockTheConversation() throws Exception {
        submit("wrong-pair", "hello", "gpt-5-mini", "high", 0L, 400);
        assertRefusedWithoutWrites();
    }

    @Test
    void aModelWithEffortCannotFreezeAnUnconfirmedNullEffort() throws Exception {
        submit("null-effort", "hello", "gpt-5-codex", null, 0L, 400);
        assertRefusedWithoutWrites();
    }

    @Test
    void anUnobservedModelsEffortCannotBorrowTheProjectDefaults() throws Exception {
        submit("unobserved-pair", "hello", "unobserved-model", "high", 0L, 400);
        assertRefusedWithoutWrites();
    }

    @Test
    void anotherProjectsCatalogCannotAuthorizeTheFirstTurn() throws Exception {
        jdbc.update("update provider_model_catalog set context_key=? where context_key=?",
            UUID.randomUUID().toString(), projectId.toString());
        submit("wrong-context", "hello", "gpt-5-codex", "high", 0L, 400);
        assertRefusedWithoutWrites();
    }

    @Test
    void aConfirmedModelWithoutEffortCanFreezeNullEffort() throws Exception {
        submit("no-effort", "hello", "plain-model", null, 0L, 202);
        assertEquals("plain-model", conversationRow().get("model_id"));
        assertNull(conversationRow().get("thought_level"));
    }

    @Test
    void aModelSpecificReceiptAuthorizesOnlyItsOwnEffort() throws Exception {
        new ProviderCatalogRepository(jdbc).upsert("codex", projectId + "|unobserved-model", "test", "session",
            JSON.readTree("""
                {"models":[{"id":"unobserved-model","default":true}],"thoughtLevels":[{"id":"exact"}]}
                """));
        submit("exact-context", "hello", "unobserved-model", "exact", 0L, 202);
        assertEquals("exact", conversationRow().get("thought_level"));
    }

    @Test
    void anEmptyTopLevelListDoesNotProveAnUnobservedModelSupportsNoEffort() throws Exception {
        new ProviderCatalogRepository(jdbc).upsert("codex", projectId + "|unobserved-model", "test", "session",
            JSON.readTree("""
                {"models":[{"id":"unobserved-model","default":true}],"thoughtLevels":[]}
                """));
        submit("unknown-empty", "hello", "unobserved-model", null, 0L, 400);
        assertRefusedWithoutWrites();
    }

    @Test
    void aRequestedModelContextDoesNotProveTheCliActuallySwitchedModels() throws Exception {
        new ProviderCatalogRepository(jdbc).upsert("codex", projectId + "|unobserved-model", "test", "session",
            JSON.readTree("""
                {"models":[{"id":"unobserved-model"},{"id":"actual-model","default":true}],
                 "thoughtLevels":[{"id":"actual-effort"}]}
                """));
        submit("refused-native-switch", "hello", "unobserved-model", "actual-effort", 0L, 400);
        assertRefusedWithoutWrites();
    }

    @Test
    void aLockedTurnAndItsReplayDoNotDependOnTheCurrentCatalog() throws Exception {
        JsonNode first = submit("catalog-replay", "hello", "gpt-5-codex", "high", 0L, 202);
        jdbc.update("delete from provider_model_catalog where context_key=?", projectId.toString());
        JsonNode replay = submit("catalog-replay", "hello", "gpt-5-codex", "high", 0L, 202);
        assertEquals(first.path("runId").asString(), replay.path("runId").asString());
        assertTrue(replay.path("replay").asBoolean());
        submit("locked-without-catalog", "again", "gpt-5-codex", "high", 1L, 202);
        assertEquals(2, count("select count(*) from task_run"));
    }

    @Test
    void failedAdmissionLeavesTheConversationEditable() throws Exception {
        submit("stale", "hello", "gpt-5-codex", null, 7L, 409);

        var row = conversationRow();
        assertEquals("EDITABLE", row.get("execution_state"), "a refused admission changes nothing");
        assertEquals(0L, ((Number) row.get("execution_revision")).longValue());
        assertNull(row.get("execution_locked_at"));
        assertEquals(0, count("select count(*) from task_run"));
        assertEquals(0, count("select count(*) from message"));
    }

    @Test
    void aCancelledFirstRunStaysLocked() throws Exception {
        JsonNode admitted = submit("cancel", "hello", "gpt-5-codex", "high", 0L, 202);
        UUID runId = UUID.fromString(admitted.path("runId").asString());

        mvc.perform(post("/api/runs/" + runId + "/stop").requestAttr("agentsmaster.actorId", actor)
                .header("X-CSRF-Token", CSRF))
            .andExpect(status().isAccepted());

        assertEquals("LOCKED", conversationRow().get("execution_state"),
            "cancelling the first turn does not make the conversation editable again");
    }

    @Test
    void aSecondTabWithAnotherSelectionIsRefused() throws Exception {
        submit("tab-a", "hello", "gpt-5-codex", "high", 0L, 202);

        submit("tab-b", "hello", "gpt-5-mini", null, 0L, 409);

        assertEquals(1, count("select count(*) from task_run"), "the losing tab writes no run");
        assertEquals("gpt-5-codex", conversationRow().get("model_id"));
    }

    @Test
    void aLostReceiptReplaysTheFrozenSelectionAndWritesNothing() throws Exception {
        JsonNode first = submit("lost", "hello", "gpt-5-codex", "high", 0L, 202);

        // The page never saw the answer, so it still holds revision 0; the replay must not be re-judged.
        JsonNode replay = submit("lost", "hello", "gpt-5-codex", "high", 0L, 202);

        assertEquals(first.path("runId").asString(), replay.path("runId").asString());
        assertTrue(replay.path("replay").asBoolean());
        assertEquals(1, count("select count(*) from task_run"));
        assertEquals(1, count("select count(*) from message"));
    }

    @Test
    void aLaterTurnCannotOverrideTheFrozenPair() throws Exception {
        JsonNode first = submit("turn-1", "hello", "gpt-5-codex", "high", 0L, 202);

        submit("turn-2", "again", "gpt-5-mini", "low", 1L, 409);
        JsonNode accepted = submit("turn-3", "again", "gpt-5-codex", "high", 1L, 202);

        assertEquals(first.path("runId").asString(), jdbc.queryForObject(
            "select run_id::text from task_run where idempotency_key='turn-1'", String.class));
        assertNotNull(accepted.path("runId").asString());
        assertEquals(2, count("select count(*) from task_run"), "a matching later turn is a new run");
        assertEquals("gpt-5-codex", conversationRow().get("model_id"));
        assertEquals("high", conversationRow().get("thought_level"));
    }

    @Test
    void theLockedConversationRefusesPutAndLegacyKeepsTheOldRule() throws Exception {
        submit("locked-put", "hello", "gpt-5-codex", "high", 0L, 202);

        mvc.perform(put("/api/conversations/" + conversationId + "/execution")
                .requestAttr("agentsmaster.actorId", actor)
                .header("X-CSRF-Token", CSRF).contentType("application/json")
                .content("{\"modelId\":\"gpt-5-mini\",\"thoughtLevel\":null}"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("CONVERSATION_EXECUTION_LOCKED"));

        jdbc.update("update conversation set execution_state='LEGACY' where conversation_id=?", conversationId);
        mvc.perform(put("/api/conversations/" + conversationId + "/execution")
                .requestAttr("agentsmaster.actorId", actor)
                .header("X-CSRF-Token", CSRF).contentType("application/json")
                .content("{\"modelId\":\"gpt-5-mini\",\"thoughtLevel\":null}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.executionState").value("LEGACY"));
        assertEquals("gpt-5-mini", conversationRow().get("model_id"),
            "LEGACY keeps the pre-lock 'applies to the next turn' rule instead of being retrofitted");
    }

    private JsonNode submit(String key, String text, String model, String effort, Long revision, int expected)
            throws Exception {
        var execution = new LinkedHashMap<String, Object>();
        if (model != null) execution.put("requestedModelId", model);
        if (effort != null) execution.put("thoughtLevel", effort);
        if (revision != null) execution.put("selectionRevision", revision);
        var answer = mvc.perform(post("/api/conversations/" + conversationId + "/messages")
                .requestAttr("agentsmaster.actorId", actor)
                .header("Idempotency-Key", key).header("X-CSRF-Token", CSRF)
                .contentType("application/json")
                .content(JSON.writeValueAsString(Map.of("text", text, "execution", execution))))
            .andExpect(status().is(expected))
            .andReturn();
        return JSON.readTree(answer.getResponse().getContentAsString());
    }

    private Map<String, Object> conversationRow() {
        return jdbc.queryForMap("select execution_state, execution_revision, execution_locked_at, "
            + "execution_locked_by_run_id, model_id, thought_level from conversation where conversation_id=?",
            conversationId);
    }

    private void assertRefusedWithoutWrites() {
        assertEquals("EDITABLE", conversationRow().get("execution_state"));
        assertEquals(0L, ((Number) conversationRow().get("execution_revision")).longValue());
        assertEquals(0, count("select count(*) from task_run"));
        assertEquals(0, count("select count(*) from message"));
    }

    private int count(String sql) {
        Integer total = jdbc.queryForObject(sql, Integer.class);
        return total == null ? 0 : total;
    }

    private static String required(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank())
            throw new IllegalStateException("Required integration configuration missing: " + key);
        return value;
    }

    /** The controller only needs a descriptor; this suite never dispatches a run. */
    private record StubProvider(String providerId) implements Provider {
        @Override public ProviderDescriptor descriptor() {
            return new ProviderDescriptor(providerId, providerId, "test", "true", List.of("on-request"), dev.agentsmaster.adapter_api.ExecutionPolicyMappings.CODEX_TEMPLATE, java.util.Map.of(), null);
        }

        @Override public dev.agentsmaster.runtime.process.LaunchSpec launchSpec(LaunchRequest request) {
            throw new UnsupportedOperationException("this suite never launches");
        }

        @Override public AgentDriver createDriver(RuntimeIo io, AgentSignalSink sink) {
            throw new UnsupportedOperationException("this suite never launches");
        }
    }

    private static final class NoSupervisor implements dev.agentsmaster.runtime.process.ProcessSupervisor {
        @Override public dev.agentsmaster.runtime.process.RunHandle launch(
                String runId, dev.agentsmaster.runtime.process.LaunchSpec spec) {
            throw new UnsupportedOperationException("this suite never launches");
        }

        @Override public dev.agentsmaster.runtime.process.StopOutcome stop(String runId) {
            return dev.agentsmaster.runtime.process.StopOutcome.stopped(
                dev.agentsmaster.runtime.process.StopOutcome.Method.ALREADY_EXITED);
        }

        @Override public dev.agentsmaster.runtime.process.EndFacts endFacts(String runId) {
            return dev.agentsmaster.runtime.process.EndFacts.unknown();
        }
    }
}
