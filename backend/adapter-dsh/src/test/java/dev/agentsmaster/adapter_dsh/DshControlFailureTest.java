package dev.agentsmaster.adapter_dsh;

import static org.junit.jupiter.api.Assertions.*;

import dev.agentsmaster.adapter_api.driver.SessionRequest;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Actual control stages, including their public cause/suppressed graph; no real credential or CLI. */
class DshControlFailureTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String SESSION = "cb68ae27-43b9-4b36-9811-3081d1558b09";
    private static final String MARKER = "Bearer sk-SYNTHETIC-CONTROL-ONLY";

    @Test void initializeIoFailureDoesNotExposeItsExceptionGraph() throws Exception {
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, ignored -> {})) {
            io.armFailure(MARKER);
            var stage = driver.initialize();
            frame(io, 1, "initialize");
            safeFailure(stage, "local_io_error:");
            assertEquals(1, io.writeCount(), "a failed control write is not retried");
        }
    }

    @Test void newAndResumeIoFailuresDoNotExposeTheirExceptionGraph() throws Exception {
        for (boolean resume : new boolean[] {false, true}) {
            try (var io = FakeIo.empty(); var driver = new DshDriver(io, ignored -> {})) {
                io.armFailure(MARKER);
                var request = new SessionRequest(resume ? SESSION : null, null, null, null,
                    null, "D:/synthetic-control-test", Map.of());
                var stage = driver.openSession(request);
                frame(io, 1, resume ? "session/resume" : "session/new");
                safeFailure(stage, "local_io_error:");
                assertEquals(1, io.writeCount(), "resume failure must not fall back to new");
            }
        }
    }

    @Test void modelSelectionIoFailureAfterNewDoesNotExposeItsExceptionGraph() throws Exception {
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, ignored -> {})) {
            String route = "[\"synthetic-provider\",\"synthetic-model\"]";
            var stage = driver.openSession(new SessionRequest(null, route, null, null,
                null, "D:/synthetic-control-test", Map.of()));
            JsonNode opened = frame(io, 1, "session/new");
            // Only the next write fails: the driver must first consume a successful new-session receipt.
            io.armFailure(MARKER);
            var result = JSON.createObjectNode().put("sessionId", SESSION);
            result.set("configOptions", JSON.createArrayNode());
            reply(io, opened, result);
            JsonNode selection = frame(io, 2, "session/set_config_option");
            assertEquals("model", selection.path("params").path("configId").asString());
            assertEquals(route, selection.path("params").path("value").asString());
            safeFailure(stage, "local_io_error:");
            assertEquals(2, io.writeCount(), "selection failure must not resend new or selection");
        }
    }

    @Test void aControlRpcFailureKeepsOnlyTheNumericCode() throws Exception {
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, ignored -> {})) {
            var stage = driver.initialize();
            JsonNode request = frame(io, 1, "initialize");
            var error = JSON.createObjectNode().put("code", -32603).put("message", MARKER);
            error.set("data", JSON.createObjectNode().put("synthetic", MARKER));
            var response = JSON.createObjectNode().put("jsonrpc", "2.0");
            response.set("id", request.path("id"));
            response.set("error", error);
            io.feed(JSON.writeValueAsString(response));
            Throwable failure = safeFailure(stage, "native_rpc_error:-32603");
            assertInstanceOf(DshTransport.DshProtocolException.class, failure.getCause());
            assertEquals(-32603, ((DshTransport.DshProtocolException) failure.getCause()).code());
            assertEquals(1, io.writeCount());
        }
    }

    @Test void anInvalidProtocolVersionDoesNotEchoPeerData() throws Exception {
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, ignored -> {})) {
            var stage = driver.initialize();
            JsonNode request = frame(io, 1, "initialize");
            reply(io, request, JSON.createObjectNode().put("protocolVersion", MARKER));
            safeFailure(stage, "protocol_validation_failed");
            assertEquals(1, io.writeCount());
        }
    }

    private static JsonNode frame(FakeIo io, int index, String method) {
        JsonNode frame = io.awaitWritten(index);
        assertEquals(method, frame.path("method").asString(), "the actual targeted control frame must be reached");
        return frame;
    }

    private static void reply(FakeIo io, JsonNode request, JsonNode result) {
        var response = JSON.createObjectNode().put("jsonrpc", "2.0");
        response.set("id", request.path("id"));
        response.set("result", result);
        io.feed(JSON.writeValueAsString(response));
    }

    private static ExecutionException safeFailure(CompletionStage<?> stage, String classification) {
        ExecutionException failure = assertThrows(ExecutionException.class,
            () -> stage.toCompletableFuture().get(2, TimeUnit.SECONDS));
        var queue = new ArrayDeque<Throwable>();
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        queue.add(failure);
        boolean classified = false;
        while (!queue.isEmpty()) {
            Throwable current = queue.removeFirst();
            if (!seen.add(current)) continue;
            String text = String.valueOf(current.getMessage());
            assertFalse(text.contains(MARKER), "a public exception graph retained synthetic private text");
            classified |= text.contains(classification);
            if (current.getCause() != null) queue.add(current.getCause());
            for (Throwable suppressed : current.getSuppressed()) queue.add(suppressed);
        }
        assertTrue(classified, "the public failure must retain a stable safe classification");
        return failure;
    }
}
