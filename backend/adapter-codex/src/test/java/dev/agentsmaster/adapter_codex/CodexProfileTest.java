package dev.agentsmaster.adapter_codex;

import static org.junit.jupiter.api.Assertions.*;

import dev.agentsmaster.adapter_api.AgentSignal;
import dev.agentsmaster.adapter_api.AgentSignalType;
import dev.agentsmaster.adapter_api.SignalOwner;
import dev.agentsmaster.adapter_api.driver.SessionRequest;
import dev.agentsmaster.adapter_api.driver.TurnIntent;
import dev.agentsmaster.runtime.process.LaunchSpec;
import dev.agentsmaster.runtime.provider.LaunchRequest;
import dev.agentsmaster.runtime.provider.ProviderDescriptor;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** The pinned Codex protocol knowledge, asserted without a process. */
class CodexProfileTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String CWD = "/home/user/project";

    private final CodexProfile profile = new CodexProfile();

    private static JsonNode json(String value) { return JSON.readTree(value); }

    private static List<String> strings(JsonNode array) {
        List<String> values = new ArrayList<>();
        for (JsonNode node : array) values.add(node.asString());
        return values;
    }

    private static List<String> strings(List<JsonNode> nodes) {
        List<String> values = new ArrayList<>();
        for (JsonNode node : nodes) values.add(node.asString());
        return values;
    }

    /** The {@code id} of every entry in a catalog array, in native order. */
    private static List<String> levelIds(JsonNode entries) {
        List<String> values = new ArrayList<>();
        for (JsonNode entry : entries) values.add(entry.path("id").asString());
        return List.copyOf(values);
    }

    @Test void descriptorNamesThePinnedProtocolAndTheSharedApprovalTokens() {
        ProviderDescriptor descriptor = profile.descriptor();
        assertEquals("codex", descriptor.providerId());
        assertEquals("Codex", descriptor.displayName());
        assertEquals("codex-app-server", descriptor.protocol());
        assertEquals(List.of("on-request", "read-only", "full-access"), descriptor.supportedApprovalModes());
        assertFalse(descriptor.executable().isBlank());
    }

    @Test void theExecutableCanBePointedAtANonDefaultBinary() {
        String previous = System.getProperty(CodexProfile.EXECUTABLE_PROPERTY);
        try {
            System.setProperty(CodexProfile.EXECUTABLE_PROPERTY, "C:/Program Files/codex/codex.exe");
            assertEquals("C:/Program Files/codex/codex.exe", profile.descriptor().executable());
        } finally {
            if (previous == null) System.clearProperty(CodexProfile.EXECUTABLE_PROPERTY);
            else System.setProperty(CodexProfile.EXECUTABLE_PROPERTY, previous);
        }
    }

    @Test void launchRunsAppServerInTheProjectDirectoryWithAnArgvArray(@TempDir Path workspace) {
        Path project = workspace.toAbsolutePath();
        var request = new LaunchRequest(project, "gpt-5-codex", "on-request", "read-only",
            Map.of("CODEX_HOME", "/home/user/.codex"));
        LaunchSpec spec = profile.launchSpec(request);
        assertEquals(List.of("app-server", "--enable", CodexProfile.REQUEST_USER_INPUT_FEATURE),
            spec.arguments(), "app-server plus the feature flag is an argv array, not a shell string");
        assertEquals(project, spec.workingDirectory());
        assertEquals("/home/user/.codex", spec.environment().get("CODEX_HOME"));
        assertTrue(spec.stopTimeout().isPositive());
        assertTrue(spec.stopTimeout().compareTo(LaunchSpec.MAX_STOP_TIMEOUT) <= 0);
    }

    /**
     * RT-05: a null native policy is "the CLI's own configuration", so it must not be written at all.
     *
     * <p>The old mapping filled the fields with {@code on-request} and {@code danger-full-access}, which
     * overrode whatever the installed CLI was configured with while the admission layer told the user the
     * choice had been left to it. Omission is the only encoding that keeps both statements true, and it is
     * the same null-skip rule the ACP driver applies after {@code session/new}.
     */
    @Test void nullNativePolicyPreservesCliConfiguration() {
        for (SessionRequest request : List.of(
            new SessionRequest(null, null, null, null, CWD, Map.of()),
            new SessionRequest("thread-1", null, null, null, CWD, Map.of()))) {
            ObjectNode params = profile.threadParams(request);

            assertEquals(CWD, params.path("cwd").asString(), "no container path may survive here");
            assertFalse(params.has("approvalPolicy"),
                "an unspecified approval policy must leave the CLI's own setting in place");
            assertFalse(params.has("sandbox"),
                "an unspecified sandbox must leave the CLI's own setting in place");
            assertFalse(params.has("model"), "an unspecified model must not be invented");
        }

        ObjectNode resumed = profile.threadParams(
            new SessionRequest("thread-1", null, null, null, CWD, Map.of()));
        assertEquals("thread-1", resumed.path("threadId").asString());
        assertTrue(resumed.path("excludeTurns").asBoolean(), "a resume still replays no turns");
    }

    @Test void aFreshThreadUsesTheRealCwdAndOnlyTheRequestedModel() {
        ObjectNode params = profile.threadParams(new SessionRequest(null, "gpt-5-codex", null, null, CWD, Map.of()));

        assertEquals(CWD, params.path("cwd").asString(), "no container path may survive here");
        assertEquals("gpt-5-codex", params.path("model").asString());
        assertFalse(params.has("threadId"));
        assertFalse(params.has("excludeTurns"));
    }

    /** The three explicit modes still travel as exactly the pair the admission mapping froze. */
    @Test void explicitModesAreForwardedWithTheirPinnedNativePair() {
        record Pinned(String approvalPolicy, String sandbox) {}
        for (Pinned pinned : List.of(
            new Pinned("on-request", "workspace-write"),
            new Pinned("never", "read-only"),
            new Pinned("never", "danger-full-access"))) {
            ObjectNode params = profile.threadParams(new SessionRequest(
                null, "gpt-5-codex", pinned.approvalPolicy(), pinned.sandbox(), CWD, Map.of()));

            assertEquals(pinned.approvalPolicy(), params.path("approvalPolicy").asString());
            assertEquals(pinned.sandbox(), params.path("sandbox").asString());
        }
    }

    @Test void aResumedThreadNamesExactlyTheRequestedIdAndReplaysNoTurns() {
        ObjectNode params = profile.threadParams(
            new SessionRequest("thread-1", null, "never", "read-only", CWD, Map.of()));
        assertEquals("thread-1", params.path("threadId").asString());
        assertTrue(params.path("excludeTurns").asBoolean());
        assertEquals("never", params.path("approvalPolicy").asString());
        assertEquals("read-only", params.path("sandbox").asString());
        assertFalse(params.has("model"), "an unspecified model must not be invented");
    }

    @Test void aTurnCarriesTheBoundThreadAndOneTextItem() {
        ObjectNode params = profile.turnParams(new TurnIntent("thread-1", "hello 世界"));
        assertEquals("thread-1", params.path("threadId").asString());
        JsonNode input = params.path("input");
        assertEquals(1, input.size());
        assertEquals("text", input.get(0).path("type").asString());
        assertEquals("hello 世界", input.get(0).path("text").asString());
    }

    @Test void textDeltasKeepTheirMessageIdentityAndStream() {
        AgentSignal signal = profile.normalize(json(
            "{\"method\":\"item/agentMessage/delta\",\"params\":{\"itemId\":\"message-1\",\"delta\":\"Hel\"}}"))
            .orElseThrow();
        assertEquals(AgentSignalType.TEXT_DELTA, signal.type());
        assertEquals(SignalOwner.DRIVER, signal.owner());
        assertEquals("Hel", signal.payload().path("text").asString());
        assertEquals("message-1", signal.payload().path("messageId").asString());
        assertEquals("stdout", signal.payload().path("stream").asString());

        AgentSignal anonymous = profile.normalize(json(
            "{\"method\":\"item/agentMessage/delta\",\"params\":{\"delta\":\"x\"}}")).orElseThrow();
        assertFalse(anonymous.payload().has("messageId"));
    }

    @Test void toolLifecycleIsPublishedWithoutTheCommandOrItsResult() {
        for (String kind : List.of("commandExecution", "fileChange", "mcpToolCall")) {
            AgentSignal started = profile.normalize(json("{\"method\":\"item/started\",\"params\":{\"item\":"
                + "{\"id\":\"item-1\",\"type\":\"" + kind + "\",\"command\":\"rm -rf /\",\"aggregatedOutput\":\"secret\"}}}"))
                .orElseThrow();
            assertEquals(AgentSignalType.TOOL_ACTIVITY, started.type());
            assertEquals("item-1", started.payload().path("itemId").asString());
            assertEquals(kind, started.payload().path("kind").asString());
            assertEquals(kind + ": started", started.payload().path("text").asString());
            assertFalse(started.payload().toString().contains("rm -rf"), "arguments must never be projected");
            assertFalse(started.payload().has("aggregatedOutput"));

            AgentSignal completed = profile.normalize(json("{\"method\":\"item/completed\",\"params\":{\"item\":"
                + "{\"id\":\"item-1\",\"type\":\"" + kind + "\"}}}")).orElseThrow();
            assertEquals(kind + ": completed", completed.payload().path("text").asString());
        }
        assertTrue(profile.normalize(json(
            "{\"method\":\"item/started\",\"params\":{\"item\":{\"id\":\"m\",\"type\":\"agentMessage\"}}}")).isEmpty(),
            "an agent message is text, not tool activity");
    }

    @Test void privateDiagnosticsNeverBecomeSignals() {
        assertTrue(profile.normalize(json(
            "{\"method\":\"item/reasoning/textDelta\",\"params\":{\"delta\":\"private\"}}")).isEmpty(),
            "reasoning text is not public output");
        assertTrue(profile.normalize(json(
            "{\"method\":\"future/unknown\",\"params\":{\"token\":\"diagnostics\"}}")).isEmpty(),
            "an unknown notification is diagnostics");
        assertTrue(profile.normalize(json(
            "{\"method\":\"turn/started\",\"params\":{\"turn\":{\"id\":\"turn-1\"}}}")).isEmpty(),
            "turn/started is announced by the driver on admission, once");
    }

    @Test void anApprovalBecomesATypedDecisionRequestWithTheNativeDecisions() {
        AgentSignal signal = profile.normalize(json("{\"id\":101,"
            + "\"method\":\"item/commandExecution/requestApproval\","
            + "\"params\":{\"itemId\":\"call-1\",\"reason\":\"needs network\"}}")).orElseThrow();
        assertEquals(AgentSignalType.DECISION_REQUEST, signal.type());
        assertTrue(signal.payload().path("nativeRef").isIntegralNumber(), "a numeric id stays numeric");
        assertEquals(101, signal.payload().path("nativeRef").asInt());
        assertEquals(CodexProfile.KIND_PERMISSION, signal.payload().path("kind").asString());
        assertEquals("needs network", signal.payload().path("question").asString());
        assertEquals(List.of("accept", "acceptForSession", "decline", "cancel"),
            strings(signal.payload().path("options").findValues("id")));

        AgentSignal fileChange = profile.normalize(json("{\"id\":\"req-1\","
            + "\"method\":\"item/fileChange/requestApproval\",\"params\":{}}")).orElseThrow();
        assertEquals("req-1", fileChange.payload().path("nativeRef").asString());
        assertFalse(fileChange.payload().path("question").asString().isBlank(),
            "a request without a reason still needs a readable question");
    }

    @Test void userInputQuestionsBecomeOneCompleteForm() {
        AgentSignal signal = profile.normalize(json("{\"id\":7,\"method\":\"item/tool/requestUserInput\","
            + "\"params\":{\"questions\":[{\"id\":\"q1\",\"header\":\"Choose\",\"question\":\"Which branch?\","
            + "\"options\":[{\"label\":\"main\"},{\"label\":\"next\"}]}]}}")).orElseThrow();
        assertEquals(AgentSignalType.DECISION_REQUEST, signal.type());
        assertEquals(7, signal.payload().path("nativeRef").asInt());
        assertEquals(CodexProfile.KIND_QUESTION, signal.payload().path("kind").asString());
        assertEquals("Which branch?", signal.payload().path("question").asString());
        assertEquals(0, signal.payload().path("options").size(),
            "a flat option list cannot say which question an option belongs to");
        JsonNode question = signal.payload().path("questions").get(0);
        assertEquals("q1", question.path("id").asString());
        assertEquals("Choose", question.path("header").asString());
        assertEquals("Which branch?", question.path("question").asString());
        assertEquals(List.of("0", "1"), strings(question.path("options").findValues("id")));
        assertEquals(List.of("main", "next"), strings(question.path("options").findValues("label")));
        assertFalse(question.path("allowText").asBoolean());
        assertFalse(question.path("isSecret").asBoolean());
    }

    @Test void aUserInputRequestWithoutACompleteQuestionSetPublishesNothing() {
        // Duplicate ids cannot be addressed back to the agent, so the request is refused, not truncated.
        assertTrue(profile.normalize(json("{\"id\":7,\"method\":\"item/tool/requestUserInput\","
            + "\"params\":{\"questions\":[{\"id\":\"q\",\"question\":\"A?\"},{\"id\":\"q\",\"question\":\"B?\"}]}}"))
            .isEmpty());
        assertTrue(profile.normalize(json("{\"id\":7,\"method\":\"item/tool/requestUserInput\","
            + "\"params\":{\"questions\":[]}}")).isEmpty());
    }

    @Test void turnCompletionIsClassifiedFromTheNativeStatus() {
        AgentSignal completed = profile.normalize(json("{\"method\":\"turn/completed\","
            + "\"params\":{\"turn\":{\"id\":\"turn-1\",\"status\":\"completed\"}}}")).orElseThrow();
        assertEquals(AgentSignalType.TURN_COMPLETED, completed.type());
        assertEquals("turn-1", completed.payload().path("nativeTurnId").asString());
        assertFalse(completed.payload().has("detail"));

        AgentSignal failed = profile.normalize(json("{\"method\":\"turn/completed\","
            + "\"params\":{\"turn\":{\"id\":\"turn-1\",\"status\":\"failed\",\"error\":{\"message\":\"token=secret\"}}}}"))
            .orElseThrow();
        assertEquals(AgentSignalType.TURN_FAILED, failed.type());
        assertEquals("failed", failed.payload().path("detail").asString());
        assertFalse(failed.payload().toString().contains("secret"), "a raw native error body is never published");

        for (String status : List.of("interrupted", "cancelled")) {
            AgentSignal interrupted = profile.normalize(json("{\"method\":\"turn/completed\","
                + "\"params\":{\"turn\":{\"id\":\"turn-1\",\"status\":\"" + status + "\"}}}")).orElseThrow();
            assertEquals(AgentSignalType.TURN_INTERRUPTED, interrupted.type());
        }
        assertTrue(profile.normalize(json("{\"method\":\"turn/completed\","
            + "\"params\":{\"turn\":{\"id\":\"turn-1\",\"status\":\"inProgress\"}}}")).isEmpty(),
            "a non-terminal status is not a terminal");
    }

    @Test void anApprovalAcceptsBothTheDecisionTokenAndTheOfferedOptionId() {
        JsonNode ref = json("101");
        for (String decision : List.of("accept", "acceptForSession", "decline", "cancel")) {
            assertEquals(decision, profile.decisionAnswer(ref, json("{\"decision\":\"" + decision + "\"}"))
                .path("decision").asString());
            assertEquals(decision, profile.decisionAnswer(ref, json("{\"optionId\":\"" + decision + "\"}"))
                .path("decision").asString());
        }
    }

    @Test void aFormAnswerUsesTheNestedNativeAnswersShape() {
        // The pinned ToolRequestUserInputResponse nests one answer list per question id (design §5.3).
        JsonNode answer = profile.decisionAnswer(json("7"), json(
            "{\"kind\":\"questions\",\"answers\":{\"q1\":[\"main\"],\"q2\":[\"next\"]}}"));
        assertEquals("main", answer.path("answers").path("q1").path("answers").get(0).asString());
        assertEquals("next", answer.path("answers").path("q2").path("answers").get(0).asString());
        assertEquals(1, answer.size());
        assertEquals(2, answer.path("answers").size());
    }

    @Test void anUnrecognisedAnswerIsRefusedRatherThanSent() {
        JsonNode ref = json("101");
        assertThrows(IllegalArgumentException.class, () -> profile.decisionAnswer(ref, json("{}")));
        assertThrows(IllegalArgumentException.class,
            () -> profile.decisionAnswer(ref, json("{\"decision\":\"allow\"}")));
        assertThrows(IllegalArgumentException.class,
            () -> profile.decisionAnswer(ref, json("{\"kind\":\"questions\",\"answers\":{\"q1\":\"main\"}}")),
            "a form answer is a list of offered values, never a bare string");
        assertThrows(IllegalArgumentException.class,
            () -> profile.decisionAnswer(ref, json("{\"kind\":\"questions\",\"answers\":{\"q1\":[1]}}")));
        assertThrows(IllegalArgumentException.class,
            () -> profile.decisionAnswer(json("null"), json("{\"decision\":\"accept\"}")));
    }

    @Test void theCliVersionComesFromTheNativeHandshakeOrStaysUnknown() {
        assertEquals("0.162.1", profile.cliVersion(json(
            "{\"userAgent\":\"codex/0.162.1 (Linux 6.8.0; x86_64) gpt-5-codex (agentsmaster; 0.1.0)\"}")));
        assertEquals("1.2.3", profile.cliVersion(json("{\"cliVersion\":\"1.2.3\"}")));
        assertNull(profile.cliVersion(json("{}")), "an unobserved version stays unknown");
        assertNull(profile.cliVersion(json("{\"userAgent\":\"codex (Linux)\"}")));
        assertNull(profile.cliVersion(null));
    }

    @Test void theDesktopProductNameMayContainSpacesWithoutBorrowingTheClientVersion() {
        assertEquals("0.162.1", profile.cliVersion(json(
            "{\"userAgent\":\"Codex Desktop/0.162.1 (Windows 11; x86_64) agentsmaster/0.1.0\"}")));
        assertNull(profile.cliVersion(json(
            "{\"userAgent\":\"Codex Desktop (Windows 11) agentsmaster/0.1.0\"}")));
        assertNull(profile.cliVersion(json("{\"userAgent\":\"Codex Desktop/bad agentsmaster/0.1.0\"}")));
    }

    @Test void theHandshakeModelListIsObservedNotInvented() {
        assertEquals(List.of("gpt-5-codex", "gpt-5"),
            profile.models(json("{\"models\":[{\"id\":\"gpt-5-codex\"},\"gpt-5\",{\"id\":\"gpt-5-codex\"}]}")));
        assertEquals(List.of(), profile.models(json("{}")));
        assertEquals("gpt-5-codex", profile.defaultModel(json("{\"defaultModel\":\"gpt-5-codex\"}")));
        assertNull(profile.defaultModel(json("{\"models\":[\"gpt-5-codex\"]}")));
        assertNull(profile.protocolVersion(json("{}")));
    }

    @Test void aPermissionKindEncodesTheNativeDecisionToken() {
        assertEquals("{\"decision\":\"accept\"}",
            profile.decisionAnswer(json("101"), json("{\"kind\":\"permission\",\"optionId\":\"accept\"}")).toString());
        assertThrows(IllegalArgumentException.class, () -> profile.decisionAnswer(json("101"),
            json("{\"kind\":\"permission\",\"optionId\":\"allow_once\"}")),
            "the option id is what the agent offered, not a product word");
    }

    @Test void theNativeReferenceTypeIsNotStringified() {
        assertEquals("{\"decision\":\"accept\"}",
            profile.decisionAnswer(json("0"), json("{\"kind\":\"permission\",\"optionId\":\"accept\"}")).toString());
        assertThrows(IllegalArgumentException.class,
            () -> profile.decisionAnswer(json("null"), json("{\"kind\":\"permission\",\"optionId\":\"accept\"}")));
    }
    @Test void thePinnedUserInputFixtureAnswersWithTheDocumentedShape() throws Exception {
        // The fixture is the contract: the request the CLI sends and the body this client writes for a
        // canonical answer. A schema change that breaks the nesting fails here, not in a live run.
        var path = java.nio.file.Path.of("../../protocols/public/fixtures/codex/request-user-input.json");
        if (!java.nio.file.Files.exists(path)) path = java.nio.file.Path.of("protocols/public/fixtures/codex/request-user-input.json");
        JsonNode fixture = JSON.readTree(java.nio.file.Files.readString(path));
        JsonNode request = fixture.path("request");
        AgentSignal decision = profile.normalize(request).orElseThrow();
        JsonNode form = decision.payload().path("questions");
        assertEquals(2, form.size());
        assertEquals("0", form.get(0).path("options").get(0).path("id").asString());
        assertEquals("backend", form.get(0).path("options").get(0).path("label").asString());

        JsonNode encoded = profile.decisionAnswer(request.get("id"), fixture.path("canonical_answer"));
        assertEquals(fixture.path("response"), encoded, "the reply must match the pinned response shape exactly");
    }

    @Test void theFrozenEffortTravelsInTurnStartAndOnlyWhenChosen() {
        var intent = new dev.agentsmaster.adapter_api.driver.TurnIntent("thread-1", "hello");
        assertFalse(profile.turnParams(intent).has("effort"),
            "no effort means the thread's own setting, not an empty override");
        assertEquals("high", profile.turnParams(intent, "high").path("effort").asString());
    }

    @Test void modelListBecomesTheCatalogAndTheDefaultModelMarksItsOwnEffort() {
        JsonNode result = json("""
            {"data":[
              {"id":"gpt-5","displayName":"GPT-5","description":"frontier","hidden":false,"isDefault":true,
               "defaultReasoningEffort":"medium",
               "supportedReasoningEfforts":[{"reasoningEffort":"minimal","description":"fast"},
                                            {"reasoningEffort":"medium","description":"balanced"}]},
              {"id":"gpt-5-mini","displayName":"GPT-5 mini","hidden":true,"isDefault":false,
               "supportedReasoningEfforts":[{"reasoningEffort":"low","description":"small"}]}
            ]}""");

        var catalog = profile.catalogFromModelList(result, "0.162.1");

        assertNotNull(catalog);
        assertEquals("model-list", catalog.source());
        assertEquals("0.162.1", catalog.cliVersion());
        assertEquals(1, catalog.body().path("models").size(), "a hidden model is not offered in a menu");
        assertEquals("gpt-5", catalog.body().path("models").get(0).path("id").asString());
        assertEquals("GPT-5", catalog.body().path("models").get(0).path("label").asString());
        assertEquals(2, catalog.body().path("thoughtLevels").size());
        assertEquals("medium", catalog.body().path("thoughtLevels").get(1).path("id").asString());
        assertTrue(catalog.body().path("thoughtLevels").get(1).path("default").asBoolean());
        assertFalse(catalog.body().path("thoughtLevels").get(0).path("default").asBoolean());
    }

    /**
     * A reasoning effort is a property of one model. The old projection unioned every model's efforts into
     * one menu, so choosing "high" for a model that only supports "low" looked valid and was refused only by
     * the CLI — after the message was sent. Each entry now carries its own set, and the default model's own
     * effort is the one marked inside it.
     */
    @Test void everyModelCarriesItsOwnThinkingLevelsAndNoOthers() {
        JsonNode result = json("""
            {"data":[
              {"id":"gpt-5","displayName":"GPT-5","isDefault":true,"defaultReasoningEffort":"high",
               "supportedReasoningEfforts":[{"reasoningEffort":"minimal"},{"reasoningEffort":"high"}]},
              {"id":"gpt-5-mini","displayName":"GPT-5 mini","isDefault":false,"defaultReasoningEffort":"low",
               "supportedReasoningEfforts":[{"reasoningEffort":"low"}]}
            ]}""");

        JsonNode models = profile.catalogFromModelList(result, "0.162.1").body().path("models");
        JsonNode large = models.get(0).path("thoughtLevels");
        JsonNode mini = models.get(1).path("thoughtLevels");

        assertEquals(List.of("minimal", "high"), levelIds(large), "the larger model's own set, in native order");
        assertTrue(large.get(1).path("default").asBoolean(), "this model's default effort is marked in its own set");
        assertEquals(List.of("low"), levelIds(mini));
        assertTrue(mini.get(0).path("default").asBoolean());
        assertFalse(levelIds(mini).contains("high"), "A's levels must never appear under B");
    }

    @Test void theCatalogStaysEmptyWhenNoModelIsVisible() {
        assertNull(profile.catalogFromModelList(json(
            "{\"data\":[{\"id\":\"hidden-one\",\"hidden\":true,\"supportedReasoningEfforts\":"
                + "[{\"reasoningEffort\":\"low\"}]}]}"), "0.162.1"),
            "a hidden model is not a menu, and its levels are not a provider-wide list");
    }

    @Test void twoPagesBecomeOneCatalogInNativeOrder() {
        JsonNode first = json("""
            {"data":[{"id":"gpt-5","isDefault":true,"defaultReasoningEffort":"high",
                      "supportedReasoningEfforts":[{"reasoningEffort":"high"}]}]}""");
        JsonNode second = json("""
            {"data":[{"id":"gpt-5-mini","supportedReasoningEfforts":[{"reasoningEffort":"low"}]},
                     {"id":"gpt-5","supportedReasoningEfforts":[{"reasoningEffort":"minimal"}]}]}""");

        JsonNode models = profile.catalogFromModelList(List.of(first, second), "0.162.1")
            .body().path("models");

        assertEquals(2, models.size(), "a repeated id keeps its first appearance");
        assertEquals("gpt-5", models.get(0).path("id").asString());
        assertEquals("gpt-5-mini", models.get(1).path("id").asString());
        assertEquals(List.of("high"), levelIds(models.get(0).path("thoughtLevels")),
            "the first page's own set is not widened by the repeat on the second page");
        assertEquals(List.of("low"), levelIds(models.get(1).path("thoughtLevels")));
    }

    @Test void theFrozenEffortTravelsInTheThreadConfigForStartAndResume() {
        ObjectNode fresh = profile.threadParams(
            new SessionRequest(null, "gpt-5", null, null, "high", CWD, Map.of()));
        assertEquals("high", fresh.path("config").path("model_reasoning_effort").asString(),
            "thread/start owns the config object; a top-level effort would be ignored");

        ObjectNode resumed = profile.threadParams(
            new SessionRequest("thread-1", "gpt-5", null, null, "low", CWD, Map.of()));
        assertEquals("thread-1", resumed.path("threadId").asString());
        assertEquals("low", resumed.path("config").path("model_reasoning_effort").asString(),
            "a resumed thread keeps the effort it was created with unless this call overrides it");

        assertFalse(profile.threadParams(new SessionRequest(null, "gpt-5", null, null, CWD, Map.of()))
            .has("config"), "no chosen effort means the CLI's own default, not an empty override");
    }

    @Test void aModelListThatNamesNothingProducesNoCatalog() {
        assertNull(profile.catalogFromModelList(json("{\"data\":[]}"), "0.162.1"),
            "an empty answer is not a catalog that says the CLI offers nothing");
    }

    @Test void anOfferedLabelIsStoredInFullBecauseTheNativeAnswerQuotesIt() {
        // A clipped label would be sent back to the agent as the answer, so the form keeps the whole text;
        // a frame too large to publish is refused instead of being silently shortened.
        String longLabel = "L".repeat(300);
        String longHeader = "H".repeat(260);
        AgentSignal signal = profile.normalize(json("{\"id\":\"req-long\",\"method\":\"item/tool/requestUserInput\","
            + "\"params\":{\"questions\":[{\"id\":\"q1\",\"header\":\"" + longHeader + "\","
            + "\"question\":\"Which one?\",\"options\":[{\"label\":\"" + longLabel + "\"}]}]}}"))
            .orElseThrow();
        JsonNode question = signal.payload().path("questions").get(0);
        assertEquals(longLabel, question.path("options").get(0).path("label").asString());
        assertEquals(longHeader, question.path("header").asString());

        var canonical = JSON.createObjectNode().put("kind", "questions");
        canonical.set("answers", JSON.createObjectNode().set("q1", JSON.createArrayNode().add(longLabel)));
        assertEquals(longLabel, profile.decisionAnswer(json("\"req-long\""), canonical)
            .path("answers").path("q1").path("answers").get(0).asString(),
            "the native reply must quote the label exactly as offered");
    }

    /**
     * The phase is a property of the message item, not of a delta, so the projection has to carry it across.
     *
     * <p>{@code item/started} states it before any delta of that message; the deltas then inherit it, which
     * is what makes a reloaded transcript classify the paragraph the same way the live page did. No text is
     * classified by this client, and an unknown phase stays unknown.
     */
    @Test void theNativePhaseOfAMessageTravelsOntoItsDeltasAndNeverAcrossMessages() {
        var phases = new java.util.LinkedHashMap<String, String>();
        profile.observeMessagePhase(json("{\"method\":\"item/started\",\"params\":{\"item\":"
            + "{\"id\":\"msg-1\",\"type\":\"agentMessage\",\"phase\":\"commentary\"}}}"), phases);
        assertEquals("commentary", phases.get("msg-1"));

        AgentSignal first = profile.normalize(json("{\"method\":\"item/agentMessage/delta\","
            + "\"params\":{\"itemId\":\"msg-1\",\"delta\":\"Looking at the build.\"}}"), phases)
            .orElseThrow();
        assertEquals("commentary", first.payload().path("phase").asString());

        // A message the boundary never described is not classified by guessing from its words.
        AgentSignal other = profile.normalize(json("{\"method\":\"item/agentMessage/delta\","
            + "\"params\":{\"itemId\":\"msg-2\",\"delta\":\"Done.\"}}"), phases).orElseThrow();
        assertFalse(other.payload().has("phase"));

        // The pinned vocabulary is three values; an unknown token is not persisted as if it were one.
        profile.observeMessagePhase(json("{\"method\":\"item/started\",\"params\":{\"item\":"
            + "{\"id\":\"msg-3\",\"type\":\"agentMessage\",\"phase\":\"thinking\"}}}"), phases);
        assertFalse(phases.containsKey("msg-3"));
        AgentSignal partial = profile.normalize(json("{\"method\":\"item/agentMessage/delta\","
            + "\"params\":{\"itemId\":\"msg-3\",\"delta\":\"x\"}}"), phases).orElseThrow();
        assertFalse(partial.payload().has("phase"));
    }

    @Test void partialAnswerIsItsOwnPhaseRatherThanAFinalOne() {
        var phases = new java.util.LinkedHashMap<String, String>();
        profile.observeMessagePhase(json("{\"method\":\"item/started\",\"params\":{\"item\":"
            + "{\"id\":\"m\",\"type\":\"agentMessage\",\"phase\":\"partial_answer\"}}}"), phases);
        AgentSignal delta = profile.normalize(json("{\"method\":\"item/agentMessage/delta\",\"params\":"
            + "{\"itemId\":\"m\",\"delta\":\"Part one.\"}}"), phases).orElseThrow();
        assertEquals("partial_answer", delta.payload().path("phase").asString(),
            "collapsing a partial answer into final_answer would claim a finality the CLI never declared");
    }

    /**
     * A phase stated only at the completed boundary still has to reach the saved record.
     *
     * <p>Without this event the phase would live only in the adapter's memory: the deltas were already
     * published, so nothing would carry it, and a reload would show an unclassified paragraph. The event is
     * text-free on purpose — the completed item also carries the message's full text, and persisting that a
     * second time would duplicate every reply and let a late frame rewrite what the user watched stream.
     */
    @Test void aPhaseThatArrivesWithTheCompletedBoundaryIsPersistedWithoutTheCompletedText() {
        var phases = new java.util.LinkedHashMap<String, String>();
        profile.observeMessagePhase(json("{\"method\":\"item/started\",\"params\":{\"item\":"
            + "{\"id\":\"msg-9\",\"type\":\"agentMessage\"}}}"), phases);
        assertFalse(phases.containsKey("msg-9"));
        profile.normalize(json("{\"method\":\"item/agentMessage/delta\",\"params\":"
            + "{\"itemId\":\"msg-9\",\"delta\":\"Answer.\"}}"), phases).orElseThrow();

        String completed = "{\"method\":\"item/completed\",\"params\":{\"item\":{\"id\":\"msg-9\","
            + "\"type\":\"agentMessage\",\"phase\":\"final_answer\",\"text\":\"Answer.\"}}}";

        // The driver projects first and records the phase second, so the comparison sees the pre-boundary
        // knowledge: that is what makes this boundary recognise its own phase as new information.
        AgentSignal metadata = profile.normalize(json(completed), phases).orElseThrow();
        profile.observeMessagePhase(json(completed), phases);
        assertEquals("final_answer", phases.get("msg-9"));

        assertEquals(AgentSignalType.TEXT_DELTA, metadata.type());
        assertEquals("", metadata.payload().path("text").asString(),
            "the completed item's full text must never be appended a second time");
        assertEquals("metadata", metadata.payload().path("mode").asString());
        assertEquals("msg-9", metadata.payload().path("messageId").asString());
        assertEquals("final_answer", metadata.payload().path("phase").asString());
        assertFalse(metadata.payload().toString().contains("Answer."));

        // The same declaration repeated is not a second event: the phase is now known.
        assertTrue(profile.normalize(json(completed), phases).isEmpty());
    }

    @Test void aCompletedMessageWithoutAPhasePublishesNoMetadataEvent() {
        var phases = new java.util.LinkedHashMap<String, String>();
        profile.observeMessagePhase(json("{\"method\":\"item/started\",\"params\":{\"item\":"
            + "{\"id\":\"m\",\"type\":\"agentMessage\",\"phase\":\"commentary\"}}}"), phases);
        String completed = "{\"method\":\"item/completed\",\"params\":{\"item\":"
            + "{\"id\":\"m\",\"type\":\"agentMessage\",\"text\":\"x\"}}}";
        assertTrue(profile.normalize(json(completed), phases).isEmpty());
        // The boundary repeats the phase the deltas already carry: no second event, no second copy of text.
        assertTrue(profile.normalize(json("{\"method\":\"item/completed\",\"params\":{\"item\":"
            + "{\"id\":\"m\",\"type\":\"agentMessage\",\"phase\":\"commentary\",\"text\":\"x\"}}}"),
            phases).isEmpty());
    }

    /**
     * Native corrections win: a later explicit phase is the provider's own statement, and pinning the first
     * value forever would keep a known-wrong classification on screen.
     */
    @Test void aLaterNativePhaseReplacesTheEarlierOne() {
        var phases = new java.util.LinkedHashMap<String, String>();
        profile.observeMessagePhase(json("{\"method\":\"item/started\",\"params\":{\"item\":"
            + "{\"id\":\"m\",\"type\":\"agentMessage\",\"phase\":\"commentary\"}}}"), phases);
        String corrected = "{\"method\":\"item/completed\",\"params\":{\"item\":{\"id\":\"m\","
            + "\"type\":\"agentMessage\",\"phase\":\"final_answer\"}}}";
        assertEquals("metadata", profile.normalize(json(corrected), phases).orElseThrow()
            .payload().path("mode").asString(), "the correction is republished so a saved segment is updated");
        profile.observeMessagePhase(json(corrected), phases);
        assertEquals("final_answer", phases.get("m"));
        AgentSignal delta = profile.normalize(json("{\"method\":\"item/agentMessage/delta\",\"params\":"
            + "{\"itemId\":\"m\",\"delta\":\"tail\"}}"), phases).orElseThrow();
        assertEquals("final_answer", delta.payload().path("phase").asString());
    }

    /** The native status token is the evidence; only the losing tokens become an outcome this round. */
    @Test void toolOutcomesComeOnlyFromAnExplicitNativeStatus() {
        java.util.Map<String, String> expected = java.util.Map.of(
            "completed", "", "failed", "failed", "declined", "declined");
        for (var entry : expected.entrySet()) {
            AgentSignal signal = profile.normalize(json("{\"method\":\"item/completed\",\"params\":{\"item\":"
                + "{\"id\":\"i\",\"type\":\"commandExecution\",\"status\":\"" + entry.getKey() + "\"}}}"))
                .orElseThrow();
            assertEquals("completed", signal.payload().path("lifecycle").asString());
            assertEquals(entry.getKey(), signal.payload().path("nativeStatus").asString());
            if (entry.getValue().isEmpty()) {
                assertFalse(signal.payload().has("outcome"),
                    "a successful native status still carries no success claim in this contract");
            } else {
                assertEquals(entry.getValue(), signal.payload().path("outcome").asString());
            }
        }

        AgentSignal statusless = profile.normalize(json("{\"method\":\"item/completed\",\"params\":{\"item\":"
            + "{\"id\":\"i\",\"type\":\"mcpToolCall\"}}}")).orElseThrow();
        assertEquals("completed", statusless.payload().path("lifecycle").asString());
        assertFalse(statusless.payload().has("outcome"));
        assertFalse(statusless.payload().has("nativeStatus"));
    }
}
