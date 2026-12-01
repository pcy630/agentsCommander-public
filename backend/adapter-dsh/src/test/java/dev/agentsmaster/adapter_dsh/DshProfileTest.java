package dev.agentsmaster.adapter_dsh;

import static org.junit.jupiter.api.Assertions.*;

import dev.agentsmaster.adapter_api.AgentSignalType;
import dev.agentsmaster.adapter_api.Capability;
import dev.agentsmaster.adapter_api.CapabilitySupport;
import dev.agentsmaster.adapter_api.driver.DriverHandshake;
import dev.agentsmaster.adapter_api.driver.DriverSession;
import dev.agentsmaster.adapter_api.driver.SessionRequest;
import dev.agentsmaster.runtime.process.LaunchSpec;
import dev.agentsmaster.runtime.provider.LaunchRequest;
import dev.agentsmaster.runtime.provider.ProviderDescriptor;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The pinned rc.5 dialect, asserted from the samples recorded in the B1 baseline.
 *
 * <p>Every fixture below is a de-identified fragment of a real receipt or a real error; nothing here
 * launches a process, so these tests pin the wire interpretation without claiming a model task.
 */
class DshProfileTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String ROUTE = "[\"deepseek-official\",\"deepseek-v4-flash\"]";

    private final DshProfile profile = new DshProfile();

    /**
     * M6: a large committed chunk is split, never silently dropped.
     *
     * <p>The reviewer's case was a 40 000-character assistant text that exceeded the persisted payload
     * budget and was discarded before the turn reported completion. The pieces must keep the native
     * message id, their order and every code point, and each piece must still fit the signal budget.
     */
    @Test void aLargeTextChunkIsSplitWithoutLossOrReordering() {
        assertChunksRoundTrip("a".repeat(40_000));
        assertChunksRoundTrip("中文🙂".repeat(8_000));
        assertChunksRoundTrip("{\"k\":\"v\"}\\n\t".repeat(3_000));
        assertChunksRoundTrip("x".repeat(dev.agentsmaster.adapter_api.AgentSignal.MAX_PAYLOAD_BYTES));
        assertChunksRoundTrip("中".repeat(dev.agentsmaster.adapter_api.AgentSignal.MAX_PAYLOAD_BYTES));
    }

    /** One chunk's projection survives the budget, keeps its id, and concatenates back to the input. */
    private void assertChunksRoundTrip(String text) { assertChunksRoundTrip(text, "m-1", "agent_message_chunk"); }

    /**
     * The budget belongs to the whole payload: a maximal legal messageId plus a high-escape text must still
     * fit, in both the assistant and the thought stream, without losing the id or a character.
     */
    @Test void aMaximalMessageIdAndEscapedTextStillFitThePayloadBudget() {
        String id = ("\"\\中🙂".repeat(40)).substring(0, 200);
        String text = "\\\"\n\t中🙂x".repeat(12_000);
        assertChunksRoundTrip(text, id, "agent_message_chunk");
        assertChunksRoundTrip(text, id, "agent_thought_chunk");
    }

    private void assertChunksRoundTrip(String text, String messageId, String kind) {
        var update = JSON.createObjectNode()
            .put("sessionUpdate", kind)
            .put("messageId", messageId);
        update.set("content", JSON.createObjectNode().put("type", "text").put("text", text));

        List<dev.agentsmaster.adapter_api.AgentSignal> signals = profile.update(update);
        StringBuilder joined = new StringBuilder();
        for (var signal : signals) {
            int bytes = signal.payload().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            assertTrue(bytes <= dev.agentsmaster.adapter_api.AgentSignal.MAX_PAYLOAD_BYTES,
                "one piece must fit the persisted payload budget, was " + bytes);
            assertEquals(messageId, signal.payload().path("messageId").asString());
            assertEquals("agent_thought_chunk".equals(kind) ? "thought" : "stdout",
                signal.payload().path("stream").asString());
            joined.append(signal.payload().path("text").asString());
        }
        assertEquals(text, joined.toString(), "concatenating the pieces must reproduce the native text");
    }

    private static JsonNode json(String value) { return JSON.readTree(value); }

    /** The measured {@code session/new} receipt: one provider group, one leaf, an effort selector. */
    private static JsonNode sessionReceipt() {
        return json("""
            {"sessionId":"cb68ae27-43b9-4b36-9811-3081d1558b09",
             "configOptions":[
               {"id":"model","name":"Model","category":"model","type":"select",
                "currentValue":"[\\"deepseek-official\\",\\"deepseek-v4-flash\\"]",
                "options":[{"group":"deepseek-official","name":"DeepSeek","options":[
                  {"value":"[\\"deepseek-official\\",\\"deepseek-v4-flash\\"]","name":"deepseek-v4-flash"},
                  {"value":"[\\"deepseek-official\\",\\"deepseek-v4-pro\\"]","name":"deepseek-v4-pro"}]}]},
               {"id":"reasoning_effort","name":"Reasoning effort","category":"thought_level","type":"select",
                "currentValue":"high","options":[{"value":"low","name":"Low"},{"value":"high","name":"High"}]}]}
            """);
    }

    @Test void theLaunchIsAnArgvArrayWithTheAutomationProfile() {
        LaunchSpec spec = profile.launchSpec(new LaunchRequest(Path.of(".").toAbsolutePath(), null, null, null, Map.of()));
        assertEquals(List.of("--profile", "acp"), spec.arguments(),
            "the launcher flags stay separate arguments so a path with spaces or a Chinese name is never split");
        assertEquals(DshProfile.DEFAULT_EXECUTABLE, spec.executable());
        assertTrue(spec.workingDirectory().isAbsolute());
    }

    @Test void theExecutableIsOverridableWithoutTouchingPath() {
        String key = DshProfile.EXECUTABLE_KEY;
        String previous = System.getProperty(key);
        try {
            System.setProperty(key, "D:/tmp/dsh.exe");
            assertEquals("D:/tmp/dsh.exe", DshProfile.executable());
        } finally {
            if (previous == null) System.clearProperty(key); else System.setProperty(key, previous);
        }
    }

    @Test void theDescriptorDeclaresNoProductModeAndNoTemplate() {
        ProviderDescriptor descriptor = profile.descriptor();
        assertEquals("dsh", descriptor.providerId());
        assertEquals("DeepSeek Harness", descriptor.displayName());
        assertEquals("acp-1.4", descriptor.protocol());
        assertTrue(descriptor.supportedApprovalModes().isEmpty(),
            "this dialect has no approval surface, so no product mode may be declared");
        assertNull(descriptor.nativeTemplateId(), "no native approval pair means no template");
        assertEquals("0.2.1-rc.5", descriptor.capabilityBaselineVersion());
    }

    @Test void capabilitiesDeclareOnlyWhatTheBaselineEstablished() {
        Map<Capability, CapabilitySupport> declared = DshProfile.capabilities();
        assertEquals(CapabilitySupport.Support.SUPPORTED, declared.get(Capability.RESUME).support());
        assertEquals(CapabilitySupport.Support.UNSUPPORTED, declared.get(Capability.USER_INPUT).support());
        assertEquals(CapabilitySupport.Support.UNSUPPORTED, declared.get(Capability.HISTORY_REPLAY).support());
        assertEquals(CapabilitySupport.Support.UNSUPPORTED, declared.get(Capability.ATTACHMENTS).support());
        assertEquals(CapabilitySupport.Support.UNVERIFIED, declared.get(Capability.MESSAGE_STREAM).support(),
            "no real model task was run, so published output is unverified rather than supported");
        assertEquals(CapabilitySupport.Support.UNVERIFIED, declared.get(Capability.APPROVAL).support());
        assertEquals(CapabilitySupport.Support.UNVERIFIED, declared.get(Capability.USAGE).support());
    }

    @Test void initializeDeclaresNeitherFilesystemNorTerminal() {
        JsonNode params = profile.initializeParams();
        assertEquals(1, params.path("protocolVersion").asInt());
        assertFalse(params.path("clientCapabilities").path("fs").path("readTextFile").asBoolean());
        assertFalse(params.path("clientCapabilities").path("fs").path("writeTextFile").asBoolean());
        assertFalse(params.path("clientCapabilities").path("terminal").asBoolean());
    }

    @Test void aFreshSessionUsesSessionNewWhileAResumeUsesSessionResume() {
        var fresh = SessionRequest.fresh("D:/p");
        assertEquals("session/new", profile.sessionMethod(fresh));
        assertFalse(profile.sessionParams(fresh).has("sessionId"));
        assertTrue(profile.sessionParams(fresh).path("mcpServers").isArray());

        var resumed = new SessionRequest("s-1", null, null, null, "D:/p", Map.of());
        assertEquals("session/resume", profile.sessionMethod(resumed),
            "the pinned profile has no session/load; resume is the only continuation");
        assertEquals("s-1", profile.sessionParams(resumed).path("sessionId").asString());
    }

    @Test void aResumeBindsTheRequestedIdEvenThoughTheReceiptOmitsIt() {
        var resumed = new SessionRequest("s-1", null, null, null, "D:/p", Map.of());
        DriverSession session = profile.session(json("{\"configOptions\":[]}"), resumed);
        assertEquals("s-1", session.nativeSessionId(),
            "for a resume the call itself is the proof for exactly the requested id");
        assertNull(session.catalog(), "a receipt with no model option observed nothing");
    }

    @Test void aResumeThatAnswersWithAnotherIdIsRefused() {
        var resumed = new SessionRequest("s-1", null, null, null, "D:/p", Map.of());
        assertThrows(IllegalStateException.class,
            () -> profile.session(json("{\"sessionId\":\"other\"}"), resumed));
    }

    @Test void aFreshSessionWithoutAnIdIsRefused() {
        assertThrows(IllegalStateException.class,
            () -> profile.session(json("{\"configOptions\":[]}"), SessionRequest.fresh("D:/p")));
    }

    @Test void theAppliedValuesComeFromTheReceiptAndTheApprovalPairStaysUnknown() {
        var applied = profile.applied(sessionReceipt());
        assertEquals(ROUTE, applied.model(), "the complete route token is kept verbatim");
        assertEquals("high", applied.thoughtLevel());
        assertNull(applied.approvalPolicy(), "this dialect reports no approval mode, so none may be claimed");
        assertNull(applied.sandbox());
        assertFalse(applied.verified(), "verification is decided from the request, not the receipt alone");
    }

    /** M2: the empty effort token is a real value and must survive the projection unchanged. */
    @Test void anEmptyEffortTokenIsNotFoldedIntoNull() {
        JsonNode receipt = json("""
            {"configOptions":[
              {"id":"model","category":"model","currentValue":"[\\"p\\",\\"m\\"]","options":[
                {"group":"p","name":"P","options":[{"value":"[\\"p\\",\\"m\\"]","name":"m"}]}]},
              {"id":"reasoning_effort","category":"thought_level","currentValue":"",
               "options":[{"value":"","name":"Provider default"},{"value":"high","name":"High"}]}]}
            """);
        assertEquals("", profile.applied(receipt).thoughtLevel());
        JsonNode levels = profile.catalog(receipt).body().path("thoughtLevels");
        assertEquals("", levels.get(0).path("id").asString());
        assertEquals("Provider default", levels.get(0).path("label").asString());
        assertTrue(levels.get(0).path("default").asBoolean());
    }

    @Test void verificationRequiresEveryPinnedFieldToMatch() {
        var receipt = sessionReceipt();
        var both = new SessionRequest("s", ROUTE, null, null, "high", "D:/p", Map.of());
        var applied = profile.applied(receipt);
        assertTrue(profile.verified(applied, both).verified());
        var wrongEffort = new SessionRequest("s", ROUTE, null, null, "max", "D:/p", Map.of());
        assertFalse(profile.verified(applied, wrongEffort).verified(),
            "one matching field does not verify the one that contradicts the request");
    }

    @Test void theCatalogExpandsProviderGroupsAndKeepsWholeRouteTokens() {
        DriverSession.Catalog catalog = profile.catalog(sessionReceipt());
        JsonNode models = catalog.body().path("models");
        assertEquals(2, models.size(), "each leaf is one selectable model; the group is only a label");
        assertEquals(ROUTE, models.get(0).path("id").asString());
        assertEquals("deepseek-v4-flash", models.get(0).path("label").asString());
        assertTrue(models.get(0).path("default").asBoolean());
        assertFalse(models.get(1).path("default").asBoolean(), "only the receipt's current route is the default");
        assertEquals(2, models.get(0).path("thoughtLevels").size(),
            "the effort list belongs to the model it was observed under");
        assertTrue(models.get(1).path("thoughtLevels").isMissingNode(),
            "another model must not inherit this model's effort list");
    }

    /**
     * A receipt without a model option observed nothing, while a model option with no leaves is a real,
     * empty observation: the console may still offer an unobserved catalog in the first case and must
     * report "offered nothing" in the second.
     */
    @Test void noModelOptionIsUnobservedWhileAnEmptyModelListIsAnEmptyObservation() {
        assertNull(profile.catalog(json("{\"configOptions\":[]}")), "no model option means nothing was observed");

        DriverSession.Catalog empty = profile.catalog(json("""
            {"configOptions":[{"id":"model","category":"model","currentValue":"",
              "options":[{"group":"deepseek-official","name":"DeepSeek","options":[]}]}]}
            """));
        assertNotNull(empty, "an empty model list is still an observation");
        assertEquals(0, empty.body().path("models").size());
    }

    @Test void aDecisionAnswerIsTheSelectedOutcomeAndTheRefusalUsesTheOfferedRejectKind() {
        JsonNode answer = profile.decisionAnswer(json("0"), json("{\"optionId\":\"allow-once\"}"));
        assertEquals("selected", answer.path("outcome").path("outcome").asString());
        assertEquals("allow-once", answer.path("outcome").path("optionId").asString());
        assertThrows(IllegalArgumentException.class, () -> profile.decisionAnswer(json("0"), json("{}")));

        JsonNode request = json("""
            {"id":"7","method":"session/request_permission","params":{"sessionId":"s",
             "toolCall":{"toolCallId":"c"},"options":[
               {"optionId":"allow-once","name":"Allow once","kind":"allow_once"},
               {"optionId":"reject-once","name":"Reject","kind":"reject_once"}]}}
            """);
        assertEquals("reject-once", profile.refusal(request).path("outcome").path("optionId").asString());
    }

    @Test void aPermissionRequestNamesTheToolItAlreadyObserved() {
        JsonNode request = json("""
            {"id":"7","method":"session/request_permission","params":{"sessionId":"s",
             "toolCall":{"toolCallId":"c"},"options":[{"optionId":"allow-once","kind":"allow_once"}]}}
            """);
        var projected = profile.permission(request, "fs_write: started").orElseThrow();
        assertEquals("fs_write: started", projected.payload().path("question").asString());
        assertEquals("7", projected.payload().path("nativeRef").asString(),
            "the profile keeps the agent's own reference spelling (here a string); the driver wraps it in a composite one");
    }

    @Test void onlyEndTurnIsACompletion() {
        assertEquals(AgentSignalType.TURN_COMPLETED, DshProfile.stopReasonToSignal("end_turn"));
        assertEquals(AgentSignalType.TURN_INTERRUPTED, DshProfile.stopReasonToSignal("cancelled"));
        assertEquals(AgentSignalType.TURN_FAILED, DshProfile.stopReasonToSignal("max_tokens"));
        assertEquals(AgentSignalType.TURN_FAILED, DshProfile.stopReasonToSignal(null));
        var failed = profile.turnTerminal("end_turn", "1");
        assertEquals("end_turn", failed.payload().path("nativeStopReason").asString(),
            "the native stop reason is kept beside the signal so a blocked ending is not read as success");
    }

    @Test void aHandshakeNeverPresentsTheBridgeVersionAsTheCliVersion() throws Exception {
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signal -> { })) {
            var handshake = driver.initialize();
            JsonNode request = io.awaitLastWritten();
            io.feed("{\"jsonrpc\":\"2.0\",\"id\":" + request.path("id").asLong()
                + ",\"result\":{\"protocolVersion\":1,\"agentInfo\":{\"name\":\"deepseek-harness-acp\","
                + "\"version\":\"0.0.1\"}}}");
            DriverHandshake result = handshake.toCompletableFuture().get();
            assertEquals("dsh", result.providerId());
            assertNull(result.cliVersion(), "0.0.1 is the bridge version, not the installed CLI's");
            assertTrue(result.models().isEmpty());
        }
    }

    @Test void anUnsupportedProtocolVersionFailsTheHandshake() throws Exception {
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signal -> { })) {
            var handshake = driver.initialize();
            io.feed("{\"jsonrpc\":\"2.0\",\"id\":" + io.awaitLastWritten().path("id").asLong()
                + ",\"result\":{\"protocolVersion\":2}}");
            var failure = assertThrows(Exception.class, () -> handshake.toCompletableFuture().get());
            assertTrue(failure.getCause().getMessage().contains("protocol_validation_failed"),
                "a rejected handshake reports a stable class, not the peer's own value");
            assertFalse(failure.getCause().getMessage().contains("\"2\""),
                "the peer's raw value is not echoed back into a public message");
        }
    }

    @Test void aSessionAppliesTheFrozenModelAndEffortThroughSetConfigOption() throws Exception {
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signal -> { })) {
            var request = new SessionRequest(null, ROUTE, null, null, "", "D:/project", Map.of());
            var opened = driver.openSession(request);

            JsonNode first = io.awaitLastWritten();
            assertEquals("session/new", first.path("method").asString());
            assertEquals("D:/project", first.path("params").path("cwd").asString());
            io.feed("{\"jsonrpc\":\"2.0\",\"id\":" + first.path("id").asLong() + ",\"result\":"
                + sessionReceipt().toString() + "}");

            JsonNode model = io.awaitWritten(2);
            assertEquals("session/set_config_option", model.path("method").asString());
            assertEquals("model", model.path("params").path("configId").asString());
            assertEquals(ROUTE, model.path("params").path("value").asString());
            io.feed("{\"jsonrpc\":\"2.0\",\"id\":" + model.path("id").asLong() + ",\"result\":"
                + sessionReceipt().toString() + "}");

            JsonNode effort = io.awaitWritten(3);
            assertEquals("reasoning_effort", effort.path("params").path("configId").asString());
            assertEquals("", effort.path("params").path("value").asString(),
                "the empty provider-default token is sent verbatim, never replaced by null");
            io.feed("{\"jsonrpc\":\"2.0\",\"id\":" + effort.path("id").asLong() + ",\"result\":"
                + sessionReceipt().toString() + "}");

            DriverSession session = opened.toCompletableFuture().get();
            assertEquals("cb68ae27-43b9-4b36-9811-3081d1558b09", session.nativeSessionId());
            assertFalse(session.applied().verified(), "the receipt reports high while the request pinned the empty token");
            assertEquals(ROUTE, session.applied().model());
        }
    }

    @Test void anAnswerForAnUnknownOrConsumedRequestIsNeverSent() throws Exception {
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signal -> { })) {
            int before = io.writeCount();
            var failure = assertThrows(Exception.class, () -> driver.answer(
                json("\"unknown\""), json("{\"optionId\":\"allow-once\"}")).toCompletableFuture().get());
            assertTrue(failure.getCause().getMessage().contains("No pending permission request"));
            assertEquals(before, io.writeCount(), "nothing was written for a request this connection never saw");
        }
    }

    @Test void aProviderWithAttachmentsIsRefusedBeforeAnythingIsWritten() throws Exception {
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signal -> { })) {
            int before = io.writeCount();
            var evidence = driver.submit(new dev.agentsmaster.adapter_api.driver.TurnIntent(
                "s-1", "look at this", List.of(new dev.agentsmaster.adapter_api.driver.TurnAttachment(
                    dev.agentsmaster.adapter_api.driver.TurnAttachment.Kind.IMAGE,
                    "D:/tmp/f.png", "f.png", "image/png", 3, null)))).toCompletableFuture().get();
            assertEquals(dev.agentsmaster.adapter_api.driver.DeliveryEvidence.Kind.REFUSED, evidence.kind());
            assertEquals(before, io.writeCount());
        }
    }

    @Test void aProviderWithoutNativeExecutionRefusesAnyNativePair() {
        var provider = new DshProvider();
        provider.validateExecution(null, null);
        assertThrows(IllegalArgumentException.class, () -> provider.validateExecution("ask", null));
        assertThrows(IllegalArgumentException.class, () -> provider.validateExecution(null, "read-only"));
    }
}
