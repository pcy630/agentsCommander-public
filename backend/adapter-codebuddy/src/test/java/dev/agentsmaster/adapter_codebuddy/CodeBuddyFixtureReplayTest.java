package dev.agentsmaster.adapter_codebuddy;

import static org.junit.jupiter.api.Assertions.*;

import dev.agentsmaster.adapter_api.RawAgentEvent;
import dev.agentsmaster.persistence.EventDraft;
import dev.agentsmaster.persistence.EventPayloadPolicy;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * End-to-end replay of public first-party synthetic protocol examples through the real transport,
 * router, mapper and outcome classifier. Frame order, client-frame equality, output suppression and
 * terminal assertions are shared with the private regression scenarios. These are contract examples,
 * not evidence that a live CLI emitted the example bytes. Request IDs are restamped by the harness
 * because the client owns them; normalized permission params are wrapped in a JSON-RPC request.
 */
class CodeBuddyFixtureReplayTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Path FIXTURES = fixtureRoot();
    private static final UUID RUNTIME = UUID.fromString("11111111-2222-3333-4444-555555555555");
    private static final UUID SESSION = UUID.fromString("66666666-7777-8888-9999-aaaaaaaaaaaa");
    private static final UUID TASK = UUID.fromString("bbbbbbbb-cccc-dddd-eeee-ffffffffffff");

    private static Path fixtureRoot() {
        Path nested = Path.of("../../protocols/public/fixtures/codebuddy");
        return Files.exists(nested) ? nested : Path.of("protocols/public/fixtures/codebuddy");
    }

    // ---------------------------------------------------------------- fixtures

    private record Frame(String direction, JsonNode message) {}

    private static List<Frame> frames(String name) throws IOException {
        Path file = FIXTURES.resolve(name + ".json");
        assertTrue(Files.exists(file), "Public synthetic fixture is required: " + file);
        JsonNode root = JSON.readTree(Files.readString(file, StandardCharsets.UTF_8));
        List<Frame> frames = new ArrayList<>();
        for (JsonNode frame : root.path("frames"))
            frames.add(new Frame(frame.path("direction").asString(), frame.path("message")));
        assertFalse(frames.isEmpty(), "fixture carries no frames: " + name);
        return frames;
    }

    private static JsonNode clientFrame(List<Frame> frames, int index) {
        assertEquals("client->agent", frames.get(index).direction(), "fixture frame " + index + " is not a client frame");
        return frames.get(index).message();
    }

    private static JsonNode agentFrame(List<Frame> frames, int index) {
        assertEquals("agent->client", frames.get(index).direction(), "fixture frame " + index + " is not an agent frame");
        return frames.get(index).message();
    }

    private static List<String> strings(List<JsonNode> nodes) {
        List<String> values = new ArrayList<>();
        for (JsonNode node : nodes) values.add(node.asString());
        return values;
    }

    private static List<String> arrayStrings(JsonNode array) {
        List<String> values = new ArrayList<>();
        for (JsonNode node : array) values.add(node.asString());
        return values;
    }

    /** A recorded frame with its JSON-RPC id masked, because only the client chooses its own ids. */
    private static JsonNode normalized(JsonNode frame) {
        ObjectNode copy = (ObjectNode) frame.deepCopy();
        if (copy.has("id")) copy.put("id", "<ID>");
        return copy;
    }

    /** The recorded frame carrying the id this client actually used for the request. */
    private static JsonNode restamped(JsonNode recorded, JsonNode clientFrame) {
        ObjectNode copy = (ObjectNode) recorded.deepCopy();
        copy.set("id", clientFrame.get("id").deepCopy());
        return copy;
    }

    // ---------------------------------------------------------------- harness

    /** Publishes one line per flush, so the test only ever reads whole outbound frames. */
    private static final class LineSink extends ByteArrayOutputStream {
        private final BlockingQueue<String> lines = new LinkedBlockingQueue<>();
        @Override public synchronized void flush() { lines.add(toString(StandardCharsets.UTF_8)); reset(); }
    }

    private static final class Harness implements AutoCloseable {
        private final LineSink sink = new LineSink();
        private final List<JsonNode> notifications = new ArrayList<>();
        private final CodeBuddyRequestRouter router =
            new CodeBuddyRequestRouter(sink, notifications::add, Duration.ofSeconds(5));

        private JsonNode sent() throws Exception {
            String line = sink.lines.poll(5, TimeUnit.SECONDS);
            assertNotNull(line, "the client produced no outbound frame");
            return JSON.readTree(line);
        }

        private void feed(JsonNode agentFrame) { router.receive(JSON.writeValueAsString(agentFrame)); }

        /** Delivers a recorded response to the request this client actually made. */
        private void respond(JsonNode clientFrame, JsonNode recordedResponse) {
            feed(restamped(recordedResponse, clientFrame));
        }

        private void feedNotifications(List<Frame> frames, int... indexes) {
            for (int index : indexes) {
                JsonNode frame = agentFrame(frames, index);
                assertFalse(frame.has("id"), "frame " + index + " is a response, not a notification");
                feed(frame);
            }
        }

        @Override public void close() { router.close(); }
    }

    private static Optional<EventDraft> projection(JsonNode envelope) {
        var event = new RawAgentEvent(RUNTIME, 1L, null, null, envelope.path("method").asString(), Instant.now(), envelope);
        return new CodeBuddyEventMapper(SESSION, TASK).map(event, 4L);
    }

    private static EventDraft mapped(JsonNode envelope) { return projection(envelope).orElseThrow(); }

    /** Every notification that produced a projection, in arrival order. */
    private static List<EventDraft> projections(Harness harness) {
        List<EventDraft> drafts = new ArrayList<>();
        for (JsonNode notification : harness.notifications) projection(notification).ifPresent(drafts::add);
        return drafts;
    }

    private static String payloadText(EventDraft draft) { return JSON.writeValueAsString(draft.payload()); }

    /** The emitted projection must be accepted unchanged by the persistence allowlist. */
    private static void assertPolicyClean(EventDraft draft) {
        // Compared as nodes: the policy re-emits the allowlisted keys in its own (sorted) order, and its
        // 32KiB ceiling must not be exceeded either.
        assertEquals(draft.payload(), EventPayloadPolicy.sanitize(draft).payload(),
            "payload keys must all be allowlisted for " + draft.type());
        assertTrue(JSON.writeValueAsBytes(draft.payload()).length <= 32768,
            "payload must stay within the persistence ceiling for " + draft.type());
    }

    // ---------------------------------------------------------------- scenarios

    @Test void initializeHandshakeMatchesTheRecordedFrameAndReportsTheLocalSessionCapability() throws Exception {
        var fixture = frames("acp-initialize");
        try (var harness = new Harness()) {
            // The synthetic client identity keeps exact outbound frame comparison meaningful.
            var result = harness.router.initialize("agentsCommander-fixture", "0.0.0");
            JsonNode outbound = harness.sent();
            assertEquals(normalized(clientFrame(fixture, 0)), normalized(outbound));
            harness.respond(outbound, agentFrame(fixture, 1));
            JsonNode initialized = result.get(5, TimeUnit.SECONDS);
            assertEquals(1, initialized.path("protocolVersion").asInt());
            assertTrue(initialized.path("agentCapabilities").path("loadSession").asBoolean());
            // Opaque IDs survive verbatim; the enterprise suffix is deliberately fictitious.
            List<String> authMethods = strings(initialized.path("authMethods").findValues("id"));
            assertEquals(4, authMethods.size(), "the example carries four login methods");
            assertEquals(List.of("iOA", "external", "internal"), authMethods.subList(0, 3));
            assertTrue(authMethods.get(3).startsWith("selfhost"), "unexpected auth method: " + authMethods);
            // ACP never returns a token on initialize, unlike the rejected stream-json candidate.
            assertFalse(JSON.writeValueAsString(initialized).toLowerCase().contains("token"));
            assertTrue(harness.notifications.isEmpty(), "a handshake produces no output event");
        }
    }

    @Test void sessionNewMatchesTheRecordedFrameAndCarriesTheRealModelAndModeCatalogue() throws Exception {
        var fixture = frames("acp-session-new");
        String cwd = clientFrame(fixture, 0).path("params").path("cwd").asString();
        try (var harness = new Harness()) {
            var result = harness.router.sessionNew(cwd);
            JsonNode outbound = harness.sent();
            assertEquals(normalized(clientFrame(fixture, 0)), normalized(outbound));
            assertEquals(cwd, outbound.path("params").path("cwd").asString());
            assertEquals(0, outbound.path("params").path("mcpServers").size(), "the pinned run loads no MCP server");
            harness.feedNotifications(fixture, 1);
            harness.respond(outbound, agentFrame(fixture, 2));
            JsonNode session = result.get(5, TimeUnit.SECONDS);
            assertEquals("demo-model-a", session.path("models").path("currentModelId").asString());
            assertTrue(session.path("models").path("availableModels").size() >= 2,
                "the recorded catalogue carries more than one model");
            List<String> modeIds = strings(session.path("modes").path("availableModes").findValues("id"));
            assertTrue(modeIds.contains("default") && modeIds.contains("plan"),
                "the recorded permission modes must survive verbatim: " + modeIds);
            List<String> optionIds = strings(session.path("configOptions").findValues("id"));
            assertTrue(optionIds.containsAll(List.of("mode", "model", "sandbox")),
                "the recorded runtime switch points must survive verbatim: " + optionIds);
            assertFalse(session.path("multitaskOn").asBoolean());
            // The config_option_update notification was forwarded, not swallowed, and it carries no output.
            assertEquals(1, harness.notifications.size());
            assertEquals("session/update", harness.notifications.get(0).path("method").asString());
            assertEquals("config_option_update",
                harness.notifications.get(0).path("params").path("update").path("sessionUpdate").asString());
            assertTrue(projection(harness.notifications.get(0)).isEmpty());
        }
    }

    @Test void promptMatchesTheRecordedFrameAndStreamsOneBubbleWithAnEndTurnTerminal() throws Exception {
        var fixture = frames("acp-session-prompt");
        var request = clientFrame(fixture, 0);
        String sessionId = request.path("params").path("sessionId").asString();
        String text = request.path("params").path("prompt").get(0).path("text").asString();
        try (var harness = new Harness()) {
            var turn = harness.router.prompt(sessionId, text);
            JsonNode outbound = harness.sent();
            assertEquals(normalized(request), normalized(outbound));
            assertEquals("session/prompt", outbound.path("method").asString());
            assertEquals(List.of("text"), strings(outbound.path("params").path("prompt").findValues("type")));
            harness.feedNotifications(fixture, 1);
            harness.respond(outbound, agentFrame(fixture, 2));
            EventDraft delta = mapped(harness.notifications.get(0));
            assertEquals("output.delta", delta.type());
            assertEquals("PONG-p", delta.payload().path("text").asString());
            assertEquals("stdout", delta.payload().path("stream").asString());
            assertEquals("adapter", delta.sourceType());
            assertEquals(SESSION, delta.sessionId());
            assertEquals(TASK, delta.taskId());
            assertEquals(1, delta.schemaVersion());
            assertPolicyClean(delta);
            JsonNode result = turn.get(5, TimeUnit.SECONDS);
            var classified = CodeBuddyTurnOutcome.classify(result);
            assertEquals(CodeBuddyTurnOutcome.Outcome.SUCCEEDED, classified.outcome());
            assertEquals("succeeded", classified.taskState());
            assertNull(classified.detail());
        }
    }

    @Test void commandTurnPublishesOnlyToolLifecycleAndNeverTheCommandOrItsResult() throws Exception {
        var fixture = frames("acp-command");
        try (var harness = new Harness()) {
            harness.feedNotifications(fixture, 1, 2, 3, 4);
            List<EventDraft> drafts = projections(harness);
            assertEquals(List.of("tool.activity", "output.delta", "output.delta"),
                drafts.stream().map(EventDraft::type).toList());
            assertEquals("Bash: started", drafts.get(0).payload().path("text").asString());
            assertEquals("Bash", drafts.get(0).payload().path("kind").asString());
            assertEquals(3, drafts.get(0).payload().size());
            assertEquals("CMDPROOF-command",
                drafts.get(1).payload().path("text").asString() + drafts.get(2).payload().path("text").asString());
            // The argument frame without a terminal status is deliberately not published.
            assertEquals(3, drafts.size());
            assertEquals(4, harness.notifications.size());
            drafts.forEach(CodeBuddyFixtureReplayTest::assertPolicyClean);
            for (EventDraft draft : drafts)
                assertFalse(payloadText(draft).contains("echo "), "the raw command must never be projected");
            assertEquals(CodeBuddyTurnOutcome.Outcome.SUCCEEDED,
                CodeBuddyTurnOutcome.classify(agentFrame(fixture, 5).path("result")).outcome());
        }
    }

    @Test void fileWriteTurnProjectsOnlyToolLifecycleAndCuratedText() throws Exception {
        var fixture = frames("acp-tool-call");
        try (var harness = new Harness()) {
            harness.feedNotifications(fixture, 0, 1, 2, 3, 4);
            List<EventDraft> drafts = projections(harness);
            assertEquals(List.of("tool.activity", "output.delta"), drafts.stream().map(EventDraft::type).toList());
            assertEquals("Write: started", drafts.get(0).payload().path("text").asString());
            assertEquals("D", drafts.get(1).payload().path("text").asString());
            drafts.forEach(CodeBuddyFixtureReplayTest::assertPolicyClean);
            for (EventDraft draft : drafts) {
                String serialized = payloadText(draft);
                assertFalse(serialized.contains("file_path"), "the raw tool arguments must never be projected");
                assertFalse(serialized.contains("CX-file-"), "the written file body must never be projected");
                assertFalse(serialized.contains("proof"), "the host file path must never be projected");
            }
        }
    }

    @Test void permissionRequestOffersTheRealOptionIdsAndTheAllowReplyMatchesTheRecordedFrame() throws Exception {
        var fixture = frames("acp-permission-allow");
        try (var harness = new Harness()) {
            harness.feed(permissionEnvelope(fixture.get(0).message(), "p1"));
            var requests = harness.router.permissionRequests();
            assertEquals(1, requests.size());
            assertEquals(List.of("allow_always", "allow", "reject"), requests.get(0).optionIds());
            assertEquals("Bash", requests.get(0).toolName());
            harness.router.replyPermission(requests.get(0).requestId(), "allow");
            assertEquals(normalized(clientFrame(fixture, 1)), normalized(harness.sent()));
            assertEquals("selected", clientFrame(fixture, 1).path("result").path("outcome").path("outcome").asString());
            assertTrue(harness.notifications.isEmpty(), "a permission request is not an output notification");
            assertThrows(IllegalArgumentException.class,
                () -> harness.router.replyPermission(requests.get(0).requestId(), "allow"));
        }
    }

    @Test void rejectedPermissionEndsTheTurnAsAFailedPermissionDeniedState() throws Exception {
        var fixture = frames("acp-permission-reject");
        try (var harness = new Harness()) {
            harness.feed(permissionEnvelope(fixture.get(0).message(), "p1"));
            var request = harness.router.permissionRequests().get(0);
            // "reject" is one of the ids this very request offered; a spec name would be refused.
            harness.router.replyPermission(request.requestId(), "reject");
            assertEquals(normalized(clientFrame(fixture, 1)), normalized(harness.sent()));
            assertThrows(IllegalArgumentException.class,
                () -> harness.router.replyPermission(request.requestId(), "reject_once"));
            var classified = CodeBuddyTurnOutcome.classify(agentFrame(fixture, 2).path("result"));
            assertEquals(CodeBuddyTurnOutcome.Outcome.PERMISSION_DENIED, classified.outcome());
            assertEquals("failed", classified.taskState());
            assertEquals("permission_denied", classified.detail());
            assertEquals("cancelled", agentFrame(fixture, 2).path("result").path("stopReason").asString(),
                "a denied approval is a cancelled turn, not a JSON-RPC error");
        }
    }

    @Test void cancelIsANotificationAndTheTurnEndsCancelled() throws Exception {
        var fixture = frames("acp-cancel");
        var request = clientFrame(fixture, 0);
        String sessionId = request.path("params").path("sessionId").asString();
        try (var harness = new Harness()) {
            var turn = harness.router.prompt(sessionId, request.path("params").path("prompt").get(0).path("text").asString());
            JsonNode promptFrame = harness.sent();
            assertEquals(normalized(request), normalized(promptFrame));
            harness.router.cancel(sessionId);
            JsonNode cancelled = harness.sent();
            assertEquals(normalized(clientFrame(fixture, 1)), normalized(cancelled));
            assertFalse(cancelled.has("id"), "session/cancel is a notification and must carry no id");
            harness.respond(promptFrame, agentFrame(fixture, 2));
            JsonNode result = turn.get(5, TimeUnit.SECONDS);
            assertEquals("cancelled", result.path("stopReason").asString());
            assertEquals("CANCELLED", result.path("_meta").path("codebuddy.ai/outcome").asString());
            assertEquals(CodeBuddyTurnOutcome.Outcome.CANCELLED, CodeBuddyTurnOutcome.classify(result).outcome());
            assertEquals("cancelled", CodeBuddyTurnOutcome.classify(result).taskState());
        }
    }

    @Test void sessionLoadMatchesTheRecordedFrameAndReplayedHistoryIsNotPublishedAsOutput() throws Exception {
        var fixture = frames("acp-session-load");
        var request = clientFrame(fixture, 0);
        try (var harness = new Harness()) {
            var loaded = harness.router.sessionLoad(request.path("params").path("sessionId").asString(),
                request.path("params").path("cwd").asString());
            JsonNode outbound = harness.sent();
            assertEquals(normalized(request), normalized(outbound));
            harness.feedNotifications(fixture, 1);
            harness.respond(outbound, agentFrame(fixture, 2));
            JsonNode result = loaded.get(5, TimeUnit.SECONDS);
            assertEquals("demo-model-a", result.path("models").path("currentModelId").asString());
            assertEquals(1, harness.notifications.size());
            JsonNode replay = harness.notifications.get(0);
            assertEquals("user_message_chunk",
                replay.path("params").path("update").path("sessionUpdate").asString());
            assertEquals("history", replay.path("params").path("update").path("_meta")
                .path("codebuddy.ai").path("mode").asString());
            assertTrue(projection(replay).isEmpty(), "restored history is not published as model output");
        }
    }

    @Test void resumedSessionContinuesAcrossTwoTurnsOnTheSameNativeSession() throws Exception {
        var fixture = frames("acp-multiturn");
        try (var harness = new Harness()) {
            var first = clientFrame(fixture, 0);
            var firstTurn = harness.router.prompt(first.path("params").path("sessionId").asString(),
                first.path("params").path("prompt").get(0).path("text").asString());
            JsonNode firstSent = harness.sent();
            assertEquals(normalized(first), normalized(firstSent));
            harness.respond(firstSent, agentFrame(fixture, 1));
            assertEquals("end_turn", firstTurn.get(5, TimeUnit.SECONDS).path("stopReason").asString());

            var second = clientFrame(fixture, 2);
            var secondTurn = harness.router.prompt(second.path("params").path("sessionId").asString(),
                second.path("params").path("prompt").get(0).path("text").asString());
            JsonNode secondSent = harness.sent();
            assertEquals(normalized(second), normalized(secondSent));
            assertEquals(firstSent.path("params").path("sessionId").asString(),
                secondSent.path("params").path("sessionId").asString(), "the second turn must reuse the native session");
            harness.respond(secondSent, agentFrame(fixture, 3));
            assertEquals("end_turn", secondTurn.get(5, TimeUnit.SECONDS).path("stopReason").asString());
        }
    }

    @Test void containerAuthenticationFailureIsATransportFailureAndNeverTreatedAsSuccess() throws Exception {
        var fixture = frames("acp-container-auth-error");
        var request = clientFrame(fixture, 0);
        try (var harness = new Harness()) {
            var session = harness.router.sessionNew(request.path("params").path("cwd").asString());
            JsonNode outbound = harness.sent();
            assertEquals(normalized(request), normalized(outbound));
            harness.respond(outbound, agentFrame(fixture, 1));
            var failure = assertThrows(ExecutionException.class, () -> session.get(5, TimeUnit.SECONDS)).getCause();
            assertInstanceOf(CodeBuddyProtocolException.class, failure);
            var protocol = (CodeBuddyProtocolException) failure;
            assertEquals(-32000, protocol.code());
            assertEquals("Authentication required", protocol.rpcMessage());
            assertEquals("auth", protocol.category());
            assertTrue(session.isCompletedExceptionally(), "an authentication error must never yield a session result");
            assertTrue(harness.notifications.isEmpty(), "no output may be produced from a failed handshake");
        }
    }

    @Test void aRepeatedNotificationIsForwardedAndProjectedTwiceWithDistinctEventIdentities() throws Exception {
        var fixture = frames("acp-session-prompt");
        JsonNode chunk = agentFrame(fixture, 1);
        try (var harness = new Harness()) {
            harness.feed(chunk);
            harness.feed(chunk);
            assertEquals(2, harness.notifications.size(), "the transport must not silently de-duplicate a repeat");
            List<EventDraft> drafts = projections(harness);
            assertEquals(2, drafts.size());
            assertEquals(drafts.get(0).payload(), drafts.get(1).payload(), "the same frame yields the same projection");
            assertNotEquals(drafts.get(0).eventId(), drafts.get(1).eventId(),
                "each projection is its own event; de-duplication belongs to the event store, not the adapter");
        }
    }

    @Test void everyRecordedSingleShotClientFrameIsReproducedExceptTheIdTheClientOwns() throws Exception {
        record Scenario(String fixture, java.util.function.BiFunction<Harness, List<Frame>, Object> drive) {}
        List<Scenario> scenarios = List.of(
            new Scenario("acp-initialize", (h, f) -> h.router.initialize("agentsCommander-fixture", "0.0.0")),
            new Scenario("acp-session-new",
                (h, f) -> h.router.sessionNew(clientFrame(f, 0).path("params").path("cwd").asString())),
            new Scenario("acp-session-prompt", (h, f) -> h.router.prompt(
                clientFrame(f, 0).path("params").path("sessionId").asString(),
                clientFrame(f, 0).path("params").path("prompt").get(0).path("text").asString())),
            new Scenario("acp-session-load", (h, f) -> h.router.sessionLoad(
                clientFrame(f, 0).path("params").path("sessionId").asString(),
                clientFrame(f, 0).path("params").path("cwd").asString())));
        for (Scenario scenario : scenarios) {
            var fixture = frames(scenario.fixture());
            try (var harness = new Harness()) {
                scenario.drive().apply(harness, fixture);
                JsonNode outbound = harness.sent();
                assertEquals(normalized(clientFrame(fixture, 0)), normalized(outbound),
                    scenario.fixture() + " outbound frame drifted from the recording");
                assertEquals("2.0", outbound.path("jsonrpc").asString(),
                    "every recorded request is a JSON-RPC 2.0 frame");
            }
        }
    }

    /** The permission capture stores normalized params plus the observed option list, not an envelope. */
    private static JsonNode permissionEnvelope(JsonNode capture, String id) {
        JsonNode params = capture.path("params");
        assertTrue(params.isObject() && params.has("options"), "the permission capture must carry params.options");
        assertEquals(arrayStrings(capture.path("options")), strings(params.path("options").findValues("optionId")),
            "the recorded option list must equal the ids the request offered");
        return JSON.createObjectNode().put("jsonrpc", "2.0").put("id", id)
            .put("method", "session/request_permission").set("params", params);
    }
}
