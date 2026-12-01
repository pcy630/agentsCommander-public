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

/** Identity boundaries through the real Driver and synthetic ACP frames. */
@Timeout(15)
class DshPermissionIdentityBoundaryTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String SESSION = "synthetic-session";
    private static final long LARGE_ID = 4294967297L;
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
        void open() throws Exception {
            var opened = driver.openSession(SessionRequest.fresh("/synthetic")); JsonNode request = sent();
            assertEquals("session/new", request.path("method").asString());
            ObjectNode response = JSON.createObjectNode().put("jsonrpc", "2.0");
            response.set("id", request.get("id").deepCopy()); response.putObject("result").put("sessionId", SESSION);
            feed(response); assertEquals(SESSION, await(opened).nativeSessionId());
        }
        JsonNode prompt() throws Exception {
            assertEquals(DeliveryEvidence.Kind.WRITTEN, await(driver.submit(new TurnIntent(SESSION, "synthetic"))).kind());
            JsonNode frame = sent(); assertEquals("session/prompt", frame.path("method").asString()); return frame;
        }
        JsonNode permission(JsonNode id) {
            long before = signals.stream().filter(x -> x instanceof DriverSignal.Signal s && s.signal().type() == AgentSignalType.DECISION_REQUEST).count();
            ObjectNode update = JSON.createObjectNode().put("jsonrpc", "2.0").put("method", "session/update");
            update.putObject("params").put("sessionId", SESSION).putObject("update")
                .put("sessionUpdate", "tool_call").put("toolCallId", "synthetic-tool").put("title", "synthetic");
            feed(update);
            ObjectNode request = JSON.createObjectNode().put("jsonrpc", "2.0").put("method", "session/request_permission");
            request.set("id", id.deepCopy()); var params = request.putObject("params").put("sessionId", SESSION);
            params.putObject("toolCall").put("toolCallId", "synthetic-tool");
            params.putArray("options").addObject().put("optionId", "allow-once").put("name", "Allow").put("kind", "allow_once");
            feed(request);
            List<AgentSignal> cards = signals.stream()
                .filter(x -> x instanceof DriverSignal.Signal s && s.signal().type() == AgentSignalType.DECISION_REQUEST)
                .map(x -> ((DriverSignal.Signal)x).signal()).toList();
            assertEquals(before + 1, cards.size(), "actual active prompt publishes one new card");
            JsonNode ref = cards.getLast().payload().path("nativeRef");
            assertEquals(4, ref.size()); assertTrue(ref.path("connection").isString());
            assertEquals(SESSION, ref.path("session").asString()); assertTrue(ref.path("instance").isIntegralNumber());
            assertEquals(id, ref.path("rpcId")); return ref;
        }
        JsonNode persisted(JsonNode ref) { return JSON.readTree(ref.toString()); }
        ObjectNode answer() { return JSON.createObjectNode().put("optionId", "allow-once"); }
        void notAnswerable(JsonNode ref) throws Exception {
            int before = out.count.get();
            var error = assertThrows(ExecutionException.class, () -> await(driver.answer(ref, answer())));
            assertInstanceOf(IllegalArgumentException.class, error.getCause());
            assertEquals(before, out.count.get()); assertTrue(out.lines.isEmpty());
        }
        void notRejectable(JsonNode ref) throws Exception {
            int before = out.count.get();
            var error = assertThrows(ExecutionException.class, () -> await(driver.reject(ref, "-32601", "synthetic")));
            assertInstanceOf(IllegalArgumentException.class, error.getCause());
            assertEquals(before, out.count.get()); assertTrue(out.lines.isEmpty());
        }
        void assertWireId(JsonNode wire, JsonNode expectedId) {
            assertEquals("2.0", wire.path("jsonrpc").asString());
            assertEquals(expectedId, wire.path("id"));
            assertEquals(expectedId.isString(), wire.path("id").isString());
            assertEquals(expectedId.isIntegralNumber(), wire.path("id").isIntegralNumber());
        }
        void answerOnce(JsonNode ref, JsonNode expectedId) throws Exception {
            int before = out.count.get(); assertEquals(DeliveryEvidence.Kind.WRITTEN, await(driver.answer(ref, answer())).kind());
            JsonNode wire = sent(); assertWireId(wire, expectedId); assertEquals("allow-once",wire.path("result").path("outcome").path("optionId").asString());
            assertEquals(before + 1, out.count.get()); assertTrue(out.lines.isEmpty());
            notAnswerable(ref); notRejectable(ref);
        }
        void rejectOnce(JsonNode ref, JsonNode expectedId) throws Exception {
            int before = out.count.get(); await(driver.reject(ref, "-32601", "synthetic rejection"));
            JsonNode wire = sent(); assertWireId(wire, expectedId); assertEquals(-32601, wire.path("error").path("code").asInt());
            assertEquals(before + 1, out.count.get()); assertTrue(out.lines.isEmpty());
            notAnswerable(ref); notRejectable(ref);
        }
        void finish(JsonNode prompt) {
            long before = signals.stream().filter(x -> x instanceof DriverSignal.Signal s && s.signal().type() == AgentSignalType.TURN_COMPLETED).count();
            ObjectNode response = JSON.createObjectNode().put("jsonrpc", "2.0");
            response.set("id", prompt.path("id").deepCopy()); response.putObject("result").put("stopReason", "end_turn");
            feed(response);
            assertEquals(before + 1, signals.stream().filter(x -> x instanceof DriverSignal.Signal s && s.signal().type() == AgentSignalType.TURN_COMPLETED).count());
        }
        public void close() { try { driver.close(); } finally { in.close(); } }
    }
    @Test void reorderAndCompletenessAreEnforcedWithoutConsumingCard() throws Exception {
        try (var h = new Harness()) {
            h.open(); h.prompt(); JsonNode ref = h.permission(JSON.readTree("0"));
            JsonNode persisted = h.persisted(ref);
            for (String field : List.of("connection", "session", "instance", "rpcId")) {
                ObjectNode missing = ((ObjectNode)persisted).deepCopy(); missing.remove(field); h.notAnswerable(missing);
            }
            ObjectNode extra = ((ObjectNode)persisted).deepCopy(); extra.put("syntheticExtra", true); h.notAnswerable(extra);
            ObjectNode reordered = JSON.createObjectNode();
            for (String field : List.of("rpcId", "instance", "session", "connection")) reordered.set(field, persisted.get(field).deepCopy());
            assertFalse(reordered.toString().equals(persisted.toString()), "verify actual field reordering");
            h.answerOnce(h.persisted(reordered), JSON.readTree("0"));
            System.out.println("COMPLETE missing=4 extra=1 rejected_no_wire=5 reordered_answer=WRITTEN wire=1 duplicate_rejected=true");
        }
    }
    @Test void numericStringAndFloatingMutationsCannotImpersonateIntegerIdentity() throws Exception {
        try (var h = new Harness()) {
            h.open(); h.prompt(); JsonNode original = h.persisted(h.permission(JSON.readTree("0")));
            for (JsonNode rpc : List.of(JSON.readTree("\"0\""), JSON.readTree("0.0"))) {
                ObjectNode altered = ((ObjectNode)original).deepCopy(); altered.set("rpcId", rpc); h.notAnswerable(altered);
            }
            long instance = original.path("instance").asLong();
            ObjectNode alteredNumber = ((ObjectNode)original).deepCopy(); alteredNumber.put("instance", instance + 1); h.notAnswerable(alteredNumber);
            ObjectNode alteredString = ((ObjectNode)original).deepCopy(); alteredString.put("instance", Long.toString(instance)); h.notAnswerable(alteredString);
            ObjectNode alteredFloat = ((ObjectNode)original).deepCopy(); alteredFloat.put("instance", (double)instance); h.notAnswerable(alteredFloat);
            h.answerOnce(original, JSON.readTree("0"));
            System.out.println("TYPES rpc_string_float=2 instance_number_string_float=3 rejected_no_wire=5 valid_answer=WRITTEN wire=1");
        }
    }
    @Test void largeIntegerSurvivesPersistenceForAnswerAndReject() throws Exception {
        JsonNode id = JSON.readTree(Long.toString(LARGE_ID)); assertTrue(id.isIntegralNumber());
        for (boolean reject : new boolean[]{false, true}) {
            try (var h = new Harness()) {
                h.open(); h.prompt(); JsonNode ref = h.permission(id); JsonNode persisted = h.persisted(ref);
                assertTrue(persisted.path("rpcId").isIntegralNumber()); assertEquals(LARGE_ID, persisted.path("rpcId").asLong());
                if (reject) h.rejectOnce(persisted, id); else h.answerOnce(persisted, id);
                System.out.println("LARGE_ID value="+LARGE_ID+" action="+(reject?"reject":"answer")+" wire=1 numeric=true");
            }
        }
    }
    @Test void oldReferenceCannotConsumeNewCardAfterActualTerminal() throws Exception {
        try (var h = new Harness()) {
            h.open(); JsonNode first = h.prompt(); JsonNode old = h.permission(JSON.readTree("0"));
            h.finish(first); h.prompt(); JsonNode current = h.permission(JSON.readTree("0"));
            assertNotEquals(old.path("instance").asLong(), current.path("instance").asLong());
            h.notAnswerable(h.persisted(old)); h.notRejectable(h.persisted(old));
            h.answerOnce(h.persisted(current), JSON.readTree("0"));
            System.out.println("TURN actual_terminal=true new_prompt=true old_answer_reject=blocked_zero_wire current_answer=WRITTEN wire=1");
        }
    }
}
