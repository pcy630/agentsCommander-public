package dev.agentsmaster.adapter_dsh;

import static org.junit.jupiter.api.Assertions.*;
import dev.agentsmaster.adapter_api.AgentSignal;
import dev.agentsmaster.adapter_api.AgentSignalType;
import dev.agentsmaster.adapter_api.driver.*;
import dev.agentsmaster.runtime.RuntimeIo;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Real DSH Driver with synthetic ACP stream; no real CLI, model, database or process. */
@Timeout(15)
class DshPermissionRoundTripTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String SESSION = "synthetic-session";
    private static <T> T await(CompletionStage<T> value) throws Exception {
        return value.toCompletableFuture().get(3, TimeUnit.SECONDS);
    }
    private static final class Hold extends InputStream {
        final CountDownLatch done = new CountDownLatch(1);
        public int read() { try { done.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } return -1; }
        public void close() { done.countDown(); }
    }
    private static final class Lines extends ByteArrayOutputStream {
        final BlockingQueue<String> lines = new LinkedBlockingQueue<>();
        final AtomicInteger count = new AtomicInteger();
        @Override public synchronized void flush() {
            String line = toString(StandardCharsets.UTF_8); reset();
            if (!line.isEmpty()) { count.incrementAndGet(); lines.add(line); }
        }
    }
    private static final class Harness implements AutoCloseable {
        final Hold in = new Hold(); final Lines out = new Lines();
        final List<DriverSignal> signals = new CopyOnWriteArrayList<>();
        final DshDriver driver = new DshDriver(new RuntimeIo() {
            public InputStream stdout() { return in; }
            public InputStream stderr() { return InputStream.nullInputStream(); }
            public OutputStream stdin() { return out; }
        }, signals::add);
        JsonNode sent() throws Exception {
            String line = out.lines.poll(3, TimeUnit.SECONDS); assertNotNull(line, "missing outbound frame");
            return JSON.readTree(line);
        }
        void feed(JsonNode value) { driver.receive(JSON.writeValueAsString(value)); }
        void start() throws Exception {
            var opened = driver.openSession(SessionRequest.fresh("/synthetic")); JsonNode request = sent();
            assertEquals("session/new", request.path("method").asString());
            ObjectNode response = JSON.createObjectNode().put("jsonrpc", "2.0");
            response.set("id", request.get("id").deepCopy()); response.putObject("result").put("sessionId", SESSION);
            feed(response); assertEquals(SESSION, await(opened).nativeSessionId());
            assertEquals(DeliveryEvidence.Kind.WRITTEN, await(driver.submit(new TurnIntent(SESSION, "synthetic"))).kind());
            assertEquals("session/prompt", sent().path("method").asString());
        }
        JsonNode permission(boolean stringId) {
            ObjectNode update = JSON.createObjectNode().put("jsonrpc", "2.0").put("method", "session/update");
            var u = update.putObject("params").put("sessionId", SESSION).putObject("update");
            u.put("sessionUpdate", "tool_call").put("toolCallId", "synthetic-tool").put("title", "synthetic");
            feed(update);
            ObjectNode request = JSON.createObjectNode().put("jsonrpc", "2.0").put("method", "session/request_permission");
            if (stringId) request.put("id", "0"); else request.put("id", 0);
            var params = request.putObject("params").put("sessionId", SESSION);
            params.putObject("toolCall").put("toolCallId", "synthetic-tool");
            params.putArray("options").addObject().put("optionId", "allow-once").put("name", "Allow").put("kind", "allow_once");
            feed(request);
            List<AgentSignal> cards = signals.stream()
                .filter(s -> s instanceof DriverSignal.Signal x && x.signal().type() == AgentSignalType.DECISION_REQUEST)
                .map(s -> ((DriverSignal.Signal)s).signal()).toList();
            assertEquals(1, cards.size(), "real active prompt must publish exactly one card");
            JsonNode ref = cards.getFirst().payload().path("nativeRef");
            assertTrue(ref.isObject()); assertEquals(4, ref.size());
            assertTrue(ref.path("connection").isString()); assertEquals(SESSION, ref.path("session").asString());
            assertTrue(ref.path("instance").isIntegralNumber());
            assertEquals(stringId, ref.path("rpcId").isString());
            if (stringId) assertEquals("0", ref.path("rpcId").asString()); else assertEquals(0, ref.path("rpcId").asInt());
            return ref;
        }
        ObjectNode answer() { return JSON.createObjectNode().put("optionId", "allow-once"); }
        JsonNode roundTrip(JsonNode ref) {
            JsonNode read = JSON.readTree(ref.toString());
            System.out.printf("REF instance_before=%s instance_after=%s rpc_before=%s rpc_after=%s node_equals=%s%n",
                ref.path("instance").getClass().getSimpleName(), read.path("instance").getClass().getSimpleName(),
                ref.path("rpcId").getClass().getSimpleName(), read.path("rpcId").getClass().getSimpleName(), ref.equals(read));
            assertEquals(ref.path("connection").asString(), read.path("connection").asString());
            assertEquals(ref.path("session").asString(), read.path("session").asString());
            assertEquals(ref.path("instance").asLong(), read.path("instance").asLong());
            assertEquals(ref.path("rpcId").isString(), read.path("rpcId").isString());
            return read;
        }
        <T> T checked(String label, CompletionStage<T> stage, int before) throws Exception {
            try { return await(stage); }
            catch (ExecutionException error) {
                Throwable cause = error.getCause();
                System.out.printf("STAGE %s exception=%s message=%s reply_wire_count=%d%n", label,
                    cause.getClass().getSimpleName(), cause.getMessage(), out.count.get()-before);
                throw error;
            }
        }
        void assertTypedReply(JsonNode wire, boolean stringId) {
            assertEquals("2.0", wire.path("jsonrpc").asString()); assertEquals(stringId, wire.path("id").isString());
            if (stringId) assertEquals("0", wire.path("id").asString());
            else { assertTrue(wire.path("id").isIntegralNumber()); assertEquals(0, wire.path("id").asInt()); }
        }
        void answerAndCheck(JsonNode ref, boolean stringId, String label) throws Exception {
            int before = out.count.get(); DeliveryEvidence evidence = checked(label, driver.answer(ref, answer()), before);
            assertEquals(DeliveryEvidence.Kind.WRITTEN, evidence.kind()); JsonNode wire = sent();
            assertTypedReply(wire, stringId); assertEquals("allow-once", wire.path("result").path("outcome").path("optionId").asString());
            assertEquals(before + 1, out.count.get()); assertTrue(out.lines.isEmpty());
            System.out.printf("STAGE %s kind=%s reply_wire_count=%d wire_id_type=%s%n",label,evidence.kind(),out.count.get()-before,wire.path("id").getClass().getSimpleName());
        }
        void rejectMutations(JsonNode ref) throws Exception {
            ObjectNode badConnection = ((ObjectNode)ref).deepCopy(); badConnection.put("connection", "foreign-synthetic");
            ObjectNode badSession = ((ObjectNode)ref).deepCopy(); badSession.put("session", "foreign-synthetic");
            ObjectNode badInstance = ((ObjectNode)ref).deepCopy(); badInstance.put("instance", ref.path("instance").asLong()+1L);
            ObjectNode badType = ((ObjectNode)ref).deepCopy();
            if (ref.path("rpcId").isString()) badType.put("rpcId", 0); else badType.put("rpcId", "0");
            for (JsonNode wrong : List.of(badConnection,badSession,badInstance,badType)) {
                int before = out.count.get(); ExecutionException failure = assertThrows(ExecutionException.class, () -> await(driver.answer(wrong, answer())));
                assertInstanceOf(IllegalArgumentException.class, failure.getCause()); assertEquals(before, out.count.get()); assertTrue(out.lines.isEmpty());
            }
            System.out.println("TAMPER connection/session/instance/rpcId_type rejected=4 reply_wire_count=0");
        }
        public void close() { try { driver.close(); } finally { in.close(); } }
    }
    @Test void numericZeroAnswerSurvivesPersistence() throws Exception {
        try (var h = new Harness()) { h.start(); JsonNode ref = h.permission(false); h.answerAndCheck(h.roundTrip(ref), false, "numeric-answer"); }
    }
    @Test void stringZeroAnswerSurvivesPersistence() throws Exception {
        try (var h = new Harness()) { h.start(); JsonNode ref = h.permission(true); h.answerAndCheck(h.roundTrip(ref), true, "string-answer"); }
    }
    @Test void rejectSurvivesPersistenceAndWritesTypedError() throws Exception {
        try (var h = new Harness()) { h.start(); JsonNode ref = h.roundTrip(h.permission(false)); int before = h.out.count.get();
            h.checked("numeric-reject", h.driver.reject(ref, "-32601", "synthetic refusal"), before);
            JsonNode wire = h.sent(); h.assertTypedReply(wire, false); assertEquals(-32601, wire.path("error").path("code").asInt());
            assertEquals("synthetic refusal", wire.path("error").path("message").asString());
            assertEquals(before + 1, h.out.count.get()); assertTrue(h.out.lines.isEmpty());
            System.out.println("STAGE numeric-reject success reply_wire_count=1 code=-32601"); }
    }
    @Test void tamperedReferencesDoNotConsumeAndPersistedValidReferenceAnswers() throws Exception {
        try (var h = new Harness()) { h.start(); JsonNode ref = h.permission(false); h.rejectMutations(ref);
            h.answerAndCheck(h.roundTrip(ref), false, "valid-after-tamper"); }
    }
    @Test void independentDirectReferenceControlProvesTamperingDidNotConsumeCard() throws Exception {
        for (boolean stringId : new boolean[]{false, true}) {
            try (var h = new Harness()) { h.start(); JsonNode ref = h.permission(stringId); h.rejectMutations(ref);
                h.answerAndCheck(ref, stringId, "direct-control-after-tamper-" + stringId); }
        }
    }
}
