package dev.agentsmaster.adapter_dsh;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.agentsmaster.adapter_api.AgentSignalType;
import dev.agentsmaster.adapter_api.driver.DeliveryEvidence;
import dev.agentsmaster.adapter_api.driver.DriverSignal;
import dev.agentsmaster.adapter_api.driver.SessionRequest;
import dev.agentsmaster.adapter_api.driver.TurnIntent;
import dev.agentsmaster.runner.run.BoundedStage;
import dev.agentsmaster.runtime.RuntimeIo;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Real driver and bounded-stage consumers, with synthetic streams and no external process. */
@Timeout(10)
class DshControlRuntimeFailureTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String MARKER = "SYNTHETIC-PRIVATE-M3-CTRL-ONLY";
    private static final String WRITE_FAILURE = "ACP frame write failed: local_write_failed";

    @Test void anInitializeUncheckedFailureDoesNotExposeItsExceptionGraph() throws Exception {
        assertControlFailure("initialize");
    }

    @Test void aRealPermissionRejectDoesNotExposeItsUncheckedWriteFailure() throws Exception {
        assertControlFailure("reject");
    }

    @Test void aSharedPrepareCloseDoesNotExposeItsUncheckedWriteFailure() throws Exception {
        assertControlFailure("session/close");
    }

    @Test void anActualPrepareCloseFailureIsSafeInBoundedStageLogs() throws Exception {
        String label = "M3-control prepareClose";
        try (LogCapture logs = new LogCapture(); Harness h = new Harness()) {
            h.open();
            h.wire.failAt = "session/close";
            AtomicReference<CompletionStage<Void>> observed = new AtomicReference<>();
            assertTrue(BoundedStage.await(() -> {
                CompletionStage<Void> close = h.driver.prepareClose();
                observed.set(close);
                return close;
            }, 2_000, label).isEmpty());
            assertNotNull(observed.get(), "the actual prepareClose supplier must have run");
            // A successful Void stage is also empty; require the real failed stage and a failure log.
            Throwable error = failure(observed.get());
            assertEquals(1, h.wire.failedWrites.get(), "the failed close must never be retried");
            assertNotNull(h.wire.injected);
            assertSame(observed.get(), h.driver.prepareClose(), "all callers observe the same failed close");
            logs.assertSafeFailure(label, h.wire.injected);
            assertSafeGraph(error, h.wire.injected);
            assertTrue(graph(error).stream().anyMatch(t -> WRITE_FAILURE.equals(t.getMessage())));
        }
    }

    @Test void anUnknownSupplierFailureIsSafeInEveryLogRecordField() {
        String label = "M3-control supplier";
        RuntimeException injected = privateFailure();
        AtomicInteger calls = new AtomicInteger();
        try (LogCapture logs = new LogCapture()) {
            assertTrue(BoundedStage.<String>await(() -> {
                calls.incrementAndGet();
                throw injected;
            }, 2_000, label).isEmpty());
            assertEquals(1, calls.get(), "the supplier failure must not cause a retry");
            logs.assertSafeFailure(label, injected);
        }
    }

    @Test void anUnknownReturnedStageFailureIsSafeInEveryLogRecordField() {
        String label = "M3-control returned stage";
        RuntimeException injected = privateFailure();
        AtomicInteger calls = new AtomicInteger();
        CompletableFuture<String> failed = CompletableFuture.failedFuture(injected);
        try (LogCapture logs = new LogCapture()) {
            assertTrue(BoundedStage.await(() -> {
                calls.incrementAndGet();
                return failed;
            }, 2_000, label).isEmpty());
            assertEquals(1, calls.get());
            assertTrue(failed.isCompletedExceptionally());
            assertFalse(failed.isCancelled(), "logging must not cancel another caller's shared stage");
            logs.assertSafeFailure(label, injected);
        }
    }

    private static void assertControlFailure(String target) throws Exception {
        try (Harness h = new Harness()) {
            if (!target.equals("initialize")) h.open();
            JsonNode reference = target.equals("reject") ? h.permission() : null;
            int before = h.wire.frames.size();
            h.wire.failAt = target;
            CompletionStage<?> stage = switch (target) {
                case "initialize" -> h.driver.initialize();
                case "reject" -> h.driver.reject(reference, "-32601", "synthetic refusal");
                default -> h.driver.prepareClose();
            };
            Throwable error = failure(stage);
            assertEquals(1, h.wire.failedWrites.get(), "the actual target write must be attempted once");
            assertEquals(before + 1, h.wire.frames.size(), "there must be no retry or fallback frame");
            assertNotNull(h.wire.injected, "the synthetic stream must reach the requested fault");
            assertSafeGraph(error, h.wire.injected);
            assertTrue(graph(error).stream().anyMatch(t -> WRITE_FAILURE.equals(t.getMessage())),
                "an unchecked write failure must retain its fixed public category");
            if (target.equals("session/close"))
                assertSame(stage, h.driver.prepareClose(), "close failure remains shared and exceptional");
            if (target.equals("reject")) {
                JsonNode wireId = h.wire.frames.getLast().path("id");
                assertTrue(wireId.isIntegralNumber(), "the wire id remains numeric despite the composite ref");
                assertEquals(0, wireId.intValue());
            }
        }
    }

    private static RuntimeException privateFailure() {
        var failure = new IllegalStateException(MARKER + " message", new IOException(MARKER + " cause"));
        failure.addSuppressed(new IllegalArgumentException(MARKER + " suppressed"));
        return failure;
    }

    private static <T> T await(CompletionStage<T> stage) throws Exception {
        return stage.toCompletableFuture().get(2, TimeUnit.SECONDS);
    }

    private static Throwable failure(CompletionStage<?> stage) {
        return assertThrows(ExecutionException.class, () -> await(stage),
            "the public stage must fail, not report a successful close or rejection");
    }

    private static List<Throwable> graph(Throwable root) {
        var queue = new ArrayDeque<Throwable>();
        var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
        var result = new ArrayList<Throwable>();
        queue.add(root);
        while (!queue.isEmpty()) {
            Throwable value = queue.removeFirst();
            if (!seen.add(value)) continue;
            result.add(value);
            if (value.getCause() != null) queue.add(value.getCause());
            Collections.addAll(queue, value.getSuppressed());
        }
        return result;
    }

    private static void assertSafeGraph(Throwable root, Throwable injected) {
        var privateGraph = graph(injected);
        for (Throwable value : graph(root)) {
            assertFalse(String.valueOf(value.getMessage()).contains(MARKER), "public exception text leaked");
            assertFalse(privateGraph.stream().anyMatch(original -> original == value),
                "the public graph must not retain any original exception object");
        }
    }

    /** Capture the real JUL bridge used by System.Logger; restore all changed logger settings. */
    private static final class LogCapture implements AutoCloseable {
        private final Logger logger = Logger.getLogger(BoundedStage.class.getName());
        private final boolean parents = logger.getUseParentHandlers();
        private final Level level = logger.getLevel();
        private final List<LogRecord> records = new CopyOnWriteArrayList<>();
        private final Handler handler = new Handler() {
            @Override public void publish(LogRecord record) { records.add(record); }
            @Override public void flush() {}
            @Override public void close() {}
        };

        LogCapture() {
            handler.setLevel(Level.ALL);
            logger.setUseParentHandlers(false);
            logger.setLevel(Level.ALL);
            logger.addHandler(handler);
        }

        void assertSafeFailure(String label, Throwable injected) {
            assertFalse(records.isEmpty(), "the actual BoundedStage logging consumer must run");
            for (LogRecord record : records) {
                assertFalse(String.valueOf(record.getMessage()).contains(MARKER), "log message leaked");
                if (record.getThrown() != null) assertSafeGraph(record.getThrown(), injected);
                if (record.getParameters() != null) {
                    for (Object parameter : record.getParameters()) {
                        assertFalse(String.valueOf(parameter).contains(MARKER), "log parameter leaked");
                        if (parameter instanceof Throwable error) assertSafeGraph(error, injected);
                    }
                }
                assertTrue(record.getParameters() == null || record.getParameters().length == 0,
                    "failure logs must not carry an original object graph in parameters");
            }
            assertTrue(records.stream().anyMatch(r -> (label + " failed: stage_failed").equals(r.getMessage())),
                "a fixed failure record must keep the caller's operation label");
            assertTrue(records.stream().allMatch(r -> r.getThrown() == null),
                "the logger must not receive the unknown Throwable graph");
        }

        @Override public void close() {
            logger.removeHandler(handler);
            logger.setUseParentHandlers(parents);
            logger.setLevel(level);
            handler.close();
        }
    }

    private static final class QuietInput extends InputStream {
        private final CountDownLatch closed = new CountDownLatch(1);
        @Override public int read() {
            try { closed.await(); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            return -1;
        }
        @Override public void close() { closed.countDown(); }
    }

    /** A write attempt is recorded before injection; this is not an OS/zero-byte delivery claim. */
    private static final class Wire extends OutputStream {
        private final List<JsonNode> frames = new CopyOnWriteArrayList<>();
        private final AtomicInteger failedWrites = new AtomicInteger();
        private volatile String failAt;
        private volatile RuntimeException injected;
        private DshDriver driver;

        @Override public void write(int value) throws IOException { write(new byte[]{(byte) value}); }
        @Override public void write(byte[] bytes, int offset, int length) {
            JsonNode frame = JSON.readTree(new String(bytes, offset, length, StandardCharsets.UTF_8));
            frames.add(frame);
            String method = frame.path("method").asString(null);
            String target = frame.has("error") ? "reject" : method;
            if (Objects.equals(failAt, target)) {
                failedWrites.incrementAndGet();
                injected = privateFailure();
                throw injected;
            }
            if ("initialize".equals(method)) reply(frame, JSON.createObjectNode().put("protocolVersion", 1));
            else if ("session/new".equals(method)) reply(frame, JSON.createObjectNode()
                .put("sessionId", "synthetic-session").set("configOptions", JSON.createArrayNode()));
            else if ("session/close".equals(method)) reply(frame, JSON.createObjectNode());
            // A prompt deliberately remains active, so permission tests use the real admission rules.
        }

        private void reply(JsonNode request, JsonNode result) {
            driver.receive(JSON.createObjectNode().put("jsonrpc", "2.0")
                .set("id", request.path("id")).set("result", result).toString());
        }
    }

    private static final class Harness implements AutoCloseable {
        private final QuietInput input = new QuietInput();
        private final Wire wire = new Wire();
        private final List<DriverSignal> signals = new CopyOnWriteArrayList<>();
        private final DshDriver driver;

        Harness() {
            driver = new DshDriver(new RuntimeIo() {
                @Override public InputStream stdout() { return input; }
                @Override public InputStream stderr() { return InputStream.nullInputStream(); }
                @Override public OutputStream stdin() { return wire; }
            }, signals::add);
            wire.driver = driver;
        }

        void open() throws Exception {
            assertEquals("synthetic-session", await(driver.openSession(SessionRequest.fresh("/synthetic-m3")))
                .nativeSessionId());
        }

        JsonNode permission() throws Exception {
            assertEquals(DeliveryEvidence.Kind.WRITTEN,
                await(driver.submit(new TurnIntent("synthetic-session", "synthetic prompt"))).kind());
            driver.receive("""
                {"jsonrpc":"2.0","id":0,"method":"session/request_permission","params":{
                  "sessionId":"synthetic-session","toolCall":{"toolCallId":"synthetic-tool"},
                  "options":[{"optionId":"allow-once","name":"Allow","kind":"allow_once"}]}}
                """);
            JsonNode reference = signals.stream()
                .filter(s -> s instanceof DriverSignal.Signal value
                    && value.signal().type() == AgentSignalType.DECISION_REQUEST)
                .map(s -> ((DriverSignal.Signal) s).signal().payload().path("nativeRef"))
                .reduce((a, b) -> b).orElseThrow();
            assertTrue(reference.isObject(), "use the actual emitted composite permission reference");
            return reference;
        }

        @Override public void close() {
            try { driver.close(); }
            finally { input.close(); }
        }
    }
}
