package dev.agentsmaster.adapter_codex;

import static org.junit.jupiter.api.Assertions.*;

import dev.agentsmaster.adapter_api.AgentSignal;
import dev.agentsmaster.adapter_api.AgentSignalType;
import dev.agentsmaster.adapter_api.driver.DeliveryEvidence;
import dev.agentsmaster.adapter_api.driver.DriverSignal;
import dev.agentsmaster.adapter_api.driver.InterruptResult;
import dev.agentsmaster.adapter_api.driver.SessionRequest;
import dev.agentsmaster.adapter_api.driver.TurnIntent;
import dev.agentsmaster.adapter_api.EofState;
import dev.agentsmaster.runtime.RuntimeIo;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The driver against a controllable stdio peer: no CLI, no process, no network.
 *
 * <p>The peer answers only the requests a driver legitimately sends and writes everything else as the
 * fixture says it, so what these tests observe is exactly what the driver understood from the wire.
 */
class CodexDriverTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String THREAD = "thread-parity";
    private static final String TURN = "turn-parity";
    private static final Path FIXTURES = fixtureRoot();

    private static Path fixtureRoot() {
        Path nested = Path.of("../../protocols/public/fixtures/parity");
        return Files.exists(nested) ? nested : Path.of("protocols/public/fixtures/parity");
    }

    @TempDir Path workspace;

    /** A stdio peer that answers outbound requests and lets the test push inbound frames. */
    private static final class Peer implements AutoCloseable {

        private final BlockingQueue<JsonNode> sent = new LinkedBlockingQueue<>();
        private final List<DriverSignal> signals = new CopyOnWriteArrayList<>();
        private final PipedInputStream stdout = new PipedInputStream(1 << 20);
        private final PipedOutputStream nativeOut;
        private final CodexDriver driver;

        /** What the next thread/start or thread/resume receipt names. */
        private volatile String threadReply = THREAD;
        /** What the next turn/start receipt names; null means "answer without a turn id". */
        private volatile String turnReply = TURN;
        /** When set, the next turn/start is answered with a native error instead of a result. */
        private volatile boolean refuseTurnStart;
        /** When set, every write to the child's stdin fails, as a closed pipe would. */
        private volatile boolean failWrites;
        /** Extra fields the next thread receipt carries, standing in for what a real CLI reports. */
        private volatile ObjectNode threadExtra;
        /** When set, {@code model/list} answers from these pages, chaining them with a real cursor. */
        private volatile List<JsonNode> modelListPages;

        private final OutputStream stdin = new ByteArrayOutputStream() {
            @Override public synchronized void write(byte[] bytes, int offset, int length) {
                if (failWrites) throw new java.io.UncheckedIOException(new java.io.IOException("stdin is closed"));
                super.write(bytes, offset, length);
            }

            @Override public synchronized void flush() {
                String frame = toString(StandardCharsets.UTF_8).trim();
                reset();
                if (frame.isEmpty()) return;
                JsonNode request = JSON.readTree(frame);
                sent.add(request);
                if (request.path("method").isString() && request.has("id")) answer(request);
            }
        };

        Peer(Path workspace) throws IOException {
            nativeOut = new PipedOutputStream(stdout);
            var io = new RuntimeIo() {
                @Override public OutputStream stdin() { return stdin; }
                @Override public InputStream stdout() { return stdout; }
                @Override public InputStream stderr() { return new ByteArrayInputStream(new byte[0]); }
            };
            driver = new CodexDriver(io, signals::add);
        }

        private void answer(JsonNode request) {
            String method = request.path("method").asString();
            String cwd = request.path("params").path("cwd").asString("");
            ObjectNode response = JSON.createObjectNode().set("id", request.get("id").deepCopy());
            switch (method) {
                case "turn/start" -> {
                    if (refuseTurnStart) {
                        response.set("error", JSON.createObjectNode().put("code", -32000).put("message", "refused"));
                    } else {
                        ObjectNode turn = JSON.createObjectNode().put("status", "inProgress");
                        if (turnReply != null) turn.put("id", turnReply);
                        response.set("result", JSON.createObjectNode().set("turn", turn));
                    }
                }
                case "thread/start", "thread/resume" -> {
                    ObjectNode result = JSON.createObjectNode()
                        .set("thread", JSON.createObjectNode().put("id", threadReply)).put("cwd", cwd);
                    ObjectNode extra = threadExtra;
                    if (extra != null) for (var property : extra.properties()) result.set(property.getKey(), property.getValue());
                    response.set("result", result);
                }
                case "initialize" -> response.set("result",
                    JSON.createObjectNode().put("userAgent", "codex/0.162.1 (Linux 6.8.0; x86_64)"));
                case "model/list" -> {
                    List<JsonNode> pages = modelListPages;
                    if (pages == null) {
                        response.set("result", JSON.createObjectNode());
                    } else {
                        String cursor = request.path("params").path("cursor").asString(null);
                        int index = cursor == null ? 0 : Integer.parseInt(cursor);
                        ObjectNode page = (ObjectNode) pages.get(index).deepCopy();
                        // The real response names the next page on every page but the last.
                        if (index + 1 < pages.size()) page.put("nextCursor", Integer.toString(index + 1));
                        response.set("result", page);
                    }
                }
                default -> response.set("result", JSON.createObjectNode());
            }
            write(response);
        }

        void write(JsonNode frame) {
            try {
                nativeOut.write((frame.toString() + "\n").getBytes(StandardCharsets.UTF_8));
                nativeOut.flush();
            } catch (IOException closed) {
                throw new IllegalStateException("The peer is already closed", closed);
            }
        }

        /** Ends the child's stdout exactly as exiting would. */
        void endStream() throws IOException { nativeOut.close(); }

        List<AgentSignal> agentSignals() {
            List<AgentSignal> signals = new ArrayList<>();
            for (DriverSignal signal : this.signals) if (signal instanceof DriverSignal.Signal emitted) signals.add(emitted.signal());
            return signals;
        }

        List<String> signalTypes() {
            List<String> types = new ArrayList<>();
            for (DriverSignal signal : signals) if (signal instanceof DriverSignal.Signal emitted) types.add(emitted.signal().type().name());
            return types;
        }

        JsonNode take() throws InterruptedException {
            JsonNode frame = sent.poll(5, TimeUnit.SECONDS);
            assertNotNull(frame, "the driver produced no outbound frame");
            return frame;
        }

        /** The next outbound frame, or null when the driver wrote nothing within the window. */
        JsonNode poll(long millis) throws InterruptedException { return sent.poll(millis, TimeUnit.MILLISECONDS); }

        @Override public void close() throws IOException {
            driver.close();
            nativeOut.close();
            stdout.close();
        }
    }

    private static <T> T await(CompletionStage<T> stage) throws Exception {
        return stage.toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    private static JsonNode fixture(String name) throws IOException {
        Path file = FIXTURES.resolve(name);
        assertTrue(Files.exists(file), "parity fixture is required: " + file);
        return JSON.readTree(Files.readString(file, StandardCharsets.UTF_8));
    }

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

    /** The end state the driver reported, once it did. */
    private static EofState peerClosedEof(Peer peer) {
        for (DriverSignal signal : peer.signals)
            if (signal instanceof DriverSignal.Closed closed) return closed.eof();
        fail("the driver never reported an end state");
        return null;
    }

    private static void awaitClosed(Peer peer) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            for (DriverSignal signal : peer.signals) if (signal instanceof DriverSignal.Closed) return;
            Thread.sleep(5);
        }
        fail("the driver never reported the end of stdout");
    }

    private static SessionRequest session(Path workspace) {
        return SessionRequest.fresh(workspace.toAbsolutePath().toString());
    }

    /** Consumes the three frames a handshake and a fresh session always produce, in order. */
    private static void drainHandshake(Peer peer) throws InterruptedException {
        assertEquals("initialize", peer.take().path("method").asString());
        assertEquals("initialized", peer.take().path("method").asString());
        assertEquals("thread/start", peer.take().path("method").asString());
    }

    @Test void aTurnIsAdmittedOnceAndTheReplayedFramesProduceTheSharedSignalSequence() throws Exception {
        JsonNode fixture = fixture("codex-turn.json");
        JsonNode expected = fixture("expected-sequence.json");
        try (var peer = new Peer(workspace)) {
            var handshake = await(peer.driver.initialize());
            assertEquals("codex", handshake.providerId());
            assertEquals("0.162.1", handshake.cliVersion(), "the version is the one the CLI reported");
            assertFalse(handshake.enumeratesModels(), "the app-server handshake names no models, so none are invented");
            var opened = await(peer.driver.openSession(session(workspace)));
            assertEquals(THREAD, opened.nativeSessionId());

            DeliveryEvidence evidence = await(peer.driver.submit(new TurnIntent(THREAD, "hello")));
            assertEquals(DeliveryEvidence.Kind.NATIVE_ACK, evidence.kind());
            assertEquals(TURN, evidence.reference());

            for (JsonNode frame : fixture.path("frames")) peer.write(frame);
            peer.endStream();
            awaitClosed(peer);

            assertEquals(strings(expected.path("signals")), peer.signalTypes(),
                "Codex must normalize into the same signal sequence as every other provider");
            assertEquals(1, peer.signalTypes().stream().filter("TURN_STARTED"::equals).count(),
                "the driver, not the CLI's own turn/started notification, announces the turn once");

            AgentSignal decision = peer.agentSignals().stream()
                .filter(signal -> signal.type() == AgentSignalType.DECISION_REQUEST).findFirst().orElseThrow();
            assertTrue(decision.payload().path("nativeRef").isIntegralNumber(),
                "the numeric native request id must keep its JSON type");
            assertEquals(101, decision.payload().path("nativeRef").asInt());
            assertEquals(CodexProfile.KIND_PERMISSION, decision.payload().path("kind").asString());
            assertEquals(List.of("accept", "acceptForSession", "decline", "cancel"),
                strings(decision.payload().path("options").findValues("id")));

            DriverSignal last = peer.signals.getLast();
            assertInstanceOf(DriverSignal.Closed.class, last);
            assertEquals(EofState.parse(expected.path("eofState").asString(null)), ((DriverSignal.Closed) last).eof());
        }
    }

    @Test void aSecondTurnOnTheSameRunIsRefusedWithoutASecondFrame() throws Exception {
        try (var peer = new Peer(workspace)) {
            await(peer.driver.initialize());
            await(peer.driver.openSession(session(workspace)));
            await(peer.driver.submit(new TurnIntent(THREAD, "first")));
            drainHandshake(peer);

            assertThrows(IllegalStateException.class, () -> peer.driver.submit(new TurnIntent(THREAD, "second")));
            assertEquals(List.of("TURN_STARTED"), peer.signalTypes());
        }
    }

    @Test void interruptingWithoutATurnIsUnsupportedAndWithOneIsRequested() throws Exception {
        try (var peer = new Peer(workspace)) {
            await(peer.driver.initialize());
            await(peer.driver.openSession(session(workspace)));

            InterruptResult idle = await(peer.driver.interrupt());
            assertFalse(idle.requested());
            assertTrue(idle.reason().contains("no turn"));

            await(peer.driver.submit(new TurnIntent(THREAD, "hello")));
            drainHandshake(peer);
            peer.take(); // turn/start

            InterruptResult requested = await(peer.driver.interrupt());
            assertTrue(requested.requested());
            assertEquals(TURN, requested.nativeReference());
            JsonNode frame = peer.take();
            assertEquals("turn/interrupt", frame.path("method").asString());
            assertEquals(THREAD, frame.path("params").path("threadId").asString());
            assertEquals(TURN, frame.path("params").path("turnId").asString());
        }
    }

    @Test void anAnswerIsWrittenAgainstTheTypedNativeReferenceAndOnlyOnce() throws Exception {
        try (var peer = new Peer(workspace)) {
            await(peer.driver.initialize());
            await(peer.driver.openSession(session(workspace)));
            drainHandshake(peer);
            peer.write(JSON.readTree("{\"id\":101,\"method\":\"item/commandExecution/requestApproval\","
                + "\"params\":{\"itemId\":\"call-1\",\"reason\":\"needs network\"}}"));
            AgentSignal decision = awaitDecision(peer);
            JsonNode nativeRef = decision.payload().path("nativeRef");

            DeliveryEvidence written = await(peer.driver.answer(nativeRef, JSON.readTree("{\"optionId\":\"accept\"}")));
            assertEquals(DeliveryEvidence.Kind.WRITTEN, written.kind());
            JsonNode reply = peer.take();
            assertEquals(101, reply.path("id").asInt());
            assertEquals("accept", reply.path("result").path("decision").asString());

            assertThrows(IllegalArgumentException.class,
                () -> peer.driver.answer(nativeRef, JSON.readTree("{\"decision\":\"decline\"}")),
                "a consumed native request must never be answered twice");
        }
    }

    @Test void singleFreeTextUsesNestedNativeAnswers() throws Exception {
        try (var peer = new Peer(workspace)) {
            await(peer.driver.initialize());
            await(peer.driver.openSession(session(workspace)));
            drainHandshake(peer);
            peer.write(JSON.readTree("""
                {"id":202,"method":"item/tool/requestUserInput","params":{"itemId":"call-2","isBlocking":true,
                 "questions":[{"id":"q1","header":"Notes","question":"Anything to add?"}]}}
                """.trim()));
            AgentSignal decision = awaitDecision(peer);
            JsonNode form = decision.payload().path("questions");
            assertEquals(1, form.size());
            assertEquals("q1", form.get(0).path("id").asString());
            assertTrue(form.get(0).path("allowText").asBoolean(), "a question without options is free text");
            assertEquals(0, form.get(0).path("options").size());
            assertEquals(0, decision.payload().path("options").size(), "no flattened option list is published");

            await(peer.driver.answer(decision.payload().path("nativeRef"),
                JSON.readTree("{\"kind\":\"questions\",\"answers\":{\"q1\":[\"keep the login flow\"]}}")));
            JsonNode reply = peer.take();
            assertEquals(202, reply.path("id").asInt());
            assertEquals("keep the login flow",
                reply.path("result").path("answers").path("q1").path("answers").get(0).asString(),
                "the pinned response nests one answer list per question id");
        }
    }

    @Test void mixedFormProducesOneNativeReply() throws Exception {
        try (var peer = new Peer(workspace)) {
            await(peer.driver.initialize());
            await(peer.driver.openSession(session(workspace)));
            drainHandshake(peer);
            peer.write(JSON.readTree("""
                {"id":"req-9","method":"item/tool/requestUserInput","params":{"itemId":"call-9","isBlocking":true,
                 "questions":[
                   {"id":"scope","header":"Scope","question":"Which part?",
                    "options":[{"label":"backend","description":"server side"},{"label":"frontend"}]},
                   {"id":"notes","header":"Notes","question":"Anything else?","isOther":true,
                    "options":[{"label":"none"}]}]}}
                """.trim()));
            AgentSignal decision = awaitDecision(peer);
            JsonNode form = decision.payload().path("questions");
            assertEquals(2, form.size());
            assertEquals("0", form.get(0).path("options").get(0).path("id").asString(),
                "the option id is the decimal index inside its own question");
            assertEquals("backend", form.get(0).path("options").get(0).path("label").asString());
            assertEquals("server side", form.get(0).path("options").get(0).path("description").asString());
            assertFalse(form.get(0).path("allowText").asBoolean());
            assertTrue(form.get(1).path("allowText").asBoolean(), "isOther makes text an offered answer");

            await(peer.driver.answer(decision.payload().path("nativeRef"), JSON.readTree("""
                {"kind":"questions","answers":{"scope":["backend"],"notes":["keep the login flow"]}}""")));
            JsonNode reply = peer.take();
            assertEquals("req-9", reply.path("id").asString(), "the native id keeps its string type");
            assertEquals("backend", reply.path("result").path("answers").path("scope").path("answers").get(0).asString());
            assertEquals("keep the login flow",
                reply.path("result").path("answers").path("notes").path("answers").get(0).asString());
        }
    }

    @Test void aRejectionIsAnExplicitErrorResponse() throws Exception {
        try (var peer = new Peer(workspace)) {
            await(peer.driver.initialize());
            await(peer.driver.openSession(session(workspace)));
            drainHandshake(peer);
            peer.write(JSON.readTree("{\"id\":\"req-7\",\"method\":\"item/tool/requestUserInput\","
                + "\"params\":{\"questions\":[{\"id\":\"q1\",\"header\":\"H\",\"question\":\"Q?\","
                + "\"options\":[{\"label\":\"yes\"}]}]}}"));
            AgentSignal decision = awaitDecision(peer);

            await(peer.driver.reject(decision.payload().path("nativeRef"), "-32601", "unsupported here"));
            JsonNode frame = peer.take();
            assertEquals("req-7", frame.path("id").asString());
            assertFalse(frame.has("result"));
            assertEquals(-32601, frame.path("error").path("code").asInt());
            assertEquals("unsupported here", frame.path("error").path("message").asString());
            assertThrows(IllegalArgumentException.class,
                () -> peer.driver.reject(decision.payload().path("nativeRef"), "1", "twice"));
        }
    }

    @Test void aRefusedTurnIsReportedAsRefusedAndPublishesNoTurnStarted() throws Exception {
        try (var peer = new Peer(workspace)) {
            await(peer.driver.initialize());
            await(peer.driver.openSession(session(workspace)));
            peer.refuseTurnStart = true;

            DeliveryEvidence evidence = await(peer.driver.submit(new TurnIntent(THREAD, "hello")));
            assertEquals(DeliveryEvidence.Kind.REFUSED, evidence.kind());
            assertTrue(peer.signalTypes().isEmpty(), "a refused turn never opened");
        }
    }

    @Test void aReceiptWithoutATurnIdIsAnUnknownOutcome() throws Exception {
        try (var peer = new Peer(workspace)) {
            await(peer.driver.initialize());
            await(peer.driver.openSession(session(workspace)));
            peer.turnReply = null;

            DeliveryEvidence evidence = await(peer.driver.submit(new TurnIntent(THREAD, "hello")));
            assertEquals(DeliveryEvidence.Kind.UNKNOWN, evidence.kind());
            assertTrue(peer.signalTypes().isEmpty());
        }
    }

    @Test void aResumeMustComeBackAsTheSameThread() throws Exception {
        Path project = workspace.toAbsolutePath();
        try (var peer = new Peer(workspace)) {
            await(peer.driver.initialize());
            peer.threadReply = "other-thread";
            var failed = assertThrows(ExecutionException.class,
                () -> await(peer.driver.openSession(new SessionRequest(THREAD, null, null, null, project.toString(), null))));
            assertInstanceOf(IllegalStateException.class, failed.getCause());
            assertTrue(failed.getCause().getMessage().contains("resume"));
        }
    }

    @Test void aResumeSendsTheRequestedThreadAndExcludesReplayedTurns() throws Exception {
        Path project = workspace.toAbsolutePath();
        try (var peer = new Peer(workspace)) {
            await(peer.driver.initialize());
            var opened = await(peer.driver.openSession(
                new SessionRequest(THREAD, null, null, null, project.toString(), null)));
            assertEquals(THREAD, opened.nativeSessionId());
            peer.take(); // initialize
            peer.take(); // initialized
            JsonNode frame = peer.take();            assertEquals("thread/resume", frame.path("method").asString());
            assertEquals(THREAD, frame.path("params").path("threadId").asString());
            assertTrue(frame.path("params").path("excludeTurns").asBoolean());
        }
    }

    /**
     * {@code model/list} pages its answer, and every page ends up in the catalogue with its own levels.
     *
     * <p>A driver that stopped after the first page would report a menu shorter than the CLI's, and the
     * second page's models would never be selectable. The cursor is followed until the response stops naming
     * one, and each page's efforts stay under the models that declared them.
     */
    @Test void theModelCatalogueReadsEveryPage() throws Exception {
        try (var peer = new Peer(workspace)) {
            peer.modelListPages = List.of(
                JSON.readTree("""
                    {"data":[{"id":"gpt-5","displayName":"GPT-5","isDefault":true,"defaultReasoningEffort":"high",
                      "supportedReasoningEfforts":[{"reasoningEffort":"high"}]}]}"""),
                JSON.readTree("""
                    {"data":[{"id":"gpt-5-mini","displayName":"GPT-5 mini","isDefault":false,
                      "supportedReasoningEfforts":[{"reasoningEffort":"low"}]}]}"""));
            await(peer.driver.initialize());

            var catalog = await(peer.driver.catalog());

            assertNotNull(catalog);
            JsonNode models = catalog.body().path("models");
            assertEquals(2, models.size(), "both pages are the menu");
            assertEquals("gpt-5", models.get(0).path("id").asString());
            assertEquals("gpt-5-mini", models.get(1).path("id").asString());
            assertEquals("low", models.get(1).path("thoughtLevels").get(0).path("id").asString(),
                "the second page's model keeps its own level");
            assertEquals(1, models.get(0).path("thoughtLevels").size(),
                "the first page's model is not given the second page's levels");
        }
    }

    /**
     * The effort is applied on the thread call and only ever confirmed by the receipt.
     *
     * <p>Three facts are separate and are asserted separately: what was sent, what came back, and what may be
     * claimed. A receipt that says nothing about the effort leaves it null — back-filling it from the request
     * would make an unobserved setting look verified, which is exactly the confusion the frozen selection
     * exists to prevent.
     */
    @Test void theEffortIsAppliedOnTheThreadAndReadBackFromTheReceipt() throws Exception {
        Path project = workspace.toAbsolutePath();
        var request = new SessionRequest(null, "gpt-5-codex", null, null, "high", project.toString(), null);
        try (var peer = new Peer(workspace)) {
            peer.threadExtra = JSON.createObjectNode().put("model", "gpt-5-codex").put("reasoningEffort", "high");
            var opened = peer.driver.openSession(request).toCompletableFuture();
            assertEquals("initialize", peer.take().path("method").asString());
            assertEquals("initialized", peer.take().path("method").asString());
            JsonNode thread = peer.take();
            assertEquals("thread/start", thread.path("method").asString());
            assertEquals("high", thread.path("params").path("config").path("model_reasoning_effort").asString());

            var applied = opened.get(5, TimeUnit.SECONDS).applied();
            assertEquals("high", applied.thoughtLevel(), "the receipt confirmed the effort");
            assertTrue(applied.verified());
        }
        try (var peer = new Peer(workspace)) {
            // A receipt that names no effort says only that much: the value stays unknown.
            var unobserved = appliedOf(peer, request);
            assertNull(unobserved.thoughtLevel(), "an absent effort is never back-filled from the request");
            assertFalse(unobserved.verified(), "an unconfirmed effort cannot be reported as verified");
        }
        try (var peer = new Peer(workspace)) {
            peer.threadExtra = JSON.createObjectNode()
                .set("config", JSON.createObjectNode().put("model_reasoning_effort", "low"));
            var contradicting = appliedOf(peer, request);
            assertEquals("low", contradicting.thoughtLevel(), "the nested config echo is read when it is present");
            assertFalse(contradicting.verified(), "a contradicting receipt must not be claimed verified");
        }
    }

    /** Opens one session and answers what its receipt reported. */
    private static dev.agentsmaster.adapter_api.driver.DriverSession.Applied appliedOf(Peer peer, SessionRequest request)
            throws Exception {
        return await(peer.driver.openSession(request)).applied();
    }

    @Test void appliedReportsOnlyWhatTheReceiptCarried() throws Exception {
        Path project = workspace.toAbsolutePath();
        var request = new SessionRequest(null, "gpt-5-codex", "on-request", "workspace-write",
            project.toString(), null);
        try (var peer = new Peer(workspace)) {
            peer.threadExtra = JSON.createObjectNode().put("model", "gpt-5-codex")
                .put("approvalPolicy", "on-request")
                .set("sandbox", JSON.createObjectNode().put("type", "workspaceWrite"));
            await(peer.driver.initialize());
            var verified = await(peer.driver.openSession(request)).applied();
            assertEquals("gpt-5-codex", verified.model());
            assertEquals("on-request", verified.approvalPolicy());
            assertEquals("workspaceWrite", verified.sandbox(), "the receipt's policy type is reported as-is");
            assertTrue(verified.verified());
        }
        try (var peer = new Peer(workspace)) {
            await(peer.driver.initialize());
            var unobserved = await(peer.driver.openSession(request)).applied();
            assertNull(unobserved.model(), "an absent field is never back-filled from the request");
            assertNull(unobserved.approvalPolicy());
            assertNull(unobserved.sandbox());
            assertFalse(unobserved.verified(), "a receipt that answered nothing cannot be verified");
        }
        try (var peer = new Peer(workspace)) {
            peer.threadExtra = JSON.createObjectNode().put("model", "other-model")
                .put("approvalPolicy", "never")
                .set("sandbox", JSON.createObjectNode().put("type", "dangerFullAccess"));
            await(peer.driver.initialize());
            var contradicting = await(peer.driver.openSession(request)).applied();
            assertEquals("other-model", contradicting.model());
            assertFalse(contradicting.verified(), "a contradicting receipt must not be claimed verified");
        }
    }

    private static AgentSignal awaitDecision(Peer peer) throws InterruptedException {        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            for (AgentSignal signal : peer.agentSignals())
                if (signal.type() == AgentSignalType.DECISION_REQUEST) return signal;
            Thread.sleep(5);
        }
        fail("the driver never published a decision request");
        return null;
    }

    /** The {@code nth} (1-based) decision, so two requests to the same driver can be told apart. */
    private static AgentSignal awaitNthDecision(Peer peer, int nth) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            List<AgentSignal> decisions = new ArrayList<>();
            for (AgentSignal signal : peer.agentSignals())
                if (signal.type() == AgentSignalType.DECISION_REQUEST) decisions.add(signal);
            if (decisions.size() >= nth) return decisions.get(nth - 1);
            Thread.sleep(5);
        }
        fail("the driver never published decision " + nth);
        return null;
    }
    @Test void unknownRequestRepliesMethodNotFound() throws Exception {
        try (var peer = new Peer(workspace)) {
            await(peer.driver.initialize());
            await(peer.driver.openSession(session(workspace)));
            drainHandshake(peer);
            peer.write(JSON.readTree("{\"id\":0,\"method\":\"account/refresh\",\"params\":{}}"));
            JsonNode reply = peer.take();
            assertEquals(0, reply.path("id").asInt(), "the numeric id stays a number");
            assertEquals(-32601, reply.path("error").path("code").asInt());
            assertFalse(reply.has("result"));
            assertNull(peer.poll(300), "one unsupported request is answered exactly once");
            assertEquals(List.of(), peer.agentSignals(), "an unsupported request publishes no decision");
        }
    }

    @Test void knownMalformedRequestRepliesInvalidParams() throws Exception {
        try (var peer = new Peer(workspace)) {
            await(peer.driver.initialize());
            await(peer.driver.openSession(session(workspace)));
            drainHandshake(peer);
            // A user-input request with duplicate question ids cannot be shown as one complete form.
            peer.write(JSON.readTree("""
                {"id":"0","method":"item/tool/requestUserInput","params":{"itemId":"call-1","isBlocking":true,
                 "questions":[{"id":"q","header":"H","question":"Q?","options":[{"label":"a"}]},
                              {"id":"q","header":"H","question":"Q2?","options":[{"label":"b"}]}]}}
                """.trim()));
            JsonNode reply = peer.take();
            assertEquals("0", reply.path("id").asString(), "the string id stays a string");
            assertEquals(-32602, reply.path("error").path("code").asInt());
            assertNull(peer.poll(300), "a malformed request is answered exactly once");
            assertEquals(List.of(), peer.agentSignals());
        }
    }

    @Test void unknownNotificationDoesNotReply() throws Exception {
        try (var peer = new Peer(workspace)) {
            await(peer.driver.initialize());
            await(peer.driver.openSession(session(workspace)));
            drainHandshake(peer);
            peer.write(JSON.readTree("{\"method\":\"thread/tokenUsage/updated\",\"params\":{\"total\":3}}"));
            assertNull(peer.poll(500), "a notification has no caller waiting, so it is never answered");
            assertTrue(peer.agentSignals().isEmpty());
        }
    }

    @Test void numericAndStringZeroRemainDistinctRequests() throws Exception {
        try (var peer = new Peer(workspace)) {
            await(peer.driver.initialize());
            await(peer.driver.openSession(session(workspace)));
            drainHandshake(peer);
            String approval = "{\"method\":\"item/commandExecution/requestApproval\",\"params\":"
                + "{\"itemId\":\"call-1\",\"reason\":\"needs network\"}}";
            peer.write(JSON.readTree("{\"id\":0," + approval.substring(1)));
            AgentSignal numeric = awaitNthDecision(peer, 1);
            peer.write(JSON.readTree("{\"id\":\"0\"," + approval.substring(1)));
            AgentSignal textual = awaitNthDecision(peer, 2);

            assertTrue(numeric.payload().path("nativeRef").isIntegralNumber());
            assertTrue(textual.payload().path("nativeRef").isString());
            assertNotEquals(numeric.payload().path("nativeRef"), textual.payload().path("nativeRef"));

            await(peer.driver.answer(numeric.payload().path("nativeRef"),
                JSON.readTree("{\"kind\":\"permission\",\"optionId\":\"accept\"}")));
            JsonNode firstReply = peer.take();
            assertEquals(0, firstReply.path("id").asInt());

            await(peer.driver.answer(textual.payload().path("nativeRef"),
                JSON.readTree("{\"kind\":\"permission\",\"optionId\":\"decline\"}")));
            JsonNode secondReply = peer.take();
            assertEquals("0", secondReply.path("id").asString(),
                "answering the number 0 must not consume the string \"0\"");
            assertEquals("decline", secondReply.path("result").path("decision").asString());
        }
    }
    @Test void anUnwritableErrorReplyEndsTheStreamInsteadOfLeavingTheTurnWaiting() throws Exception {
        try (var peer = new Peer(workspace)) {
            await(peer.driver.initialize());
            await(peer.driver.openSession(session(workspace)));
            drainHandshake(peer);
            peer.failWrites = true;
            peer.write(JSON.readTree("{\"id\":\"req-x\",\"method\":\"account/refresh\",\"params\":{}}"));
            awaitClosed(peer);
            assertEquals(EofState.TRUNCATED, peerClosedEof(peer),
                "an error reply that could not be written must be reported as a broken stream");
            assertNull(peer.poll(200), "nothing may reach a transport that cannot be written");
        }
    }

}
