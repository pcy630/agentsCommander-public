package dev.agentsmaster.adapter_dsh;

import static org.junit.jupiter.api.Assertions.*;

import dev.agentsmaster.adapter_api.AgentSignal;
import dev.agentsmaster.adapter_api.AgentSignalType;
import dev.agentsmaster.adapter_api.driver.DeliveryEvidence;
import dev.agentsmaster.adapter_api.driver.DriverSignal;
import dev.agentsmaster.adapter_api.driver.SessionRequest;
import dev.agentsmaster.adapter_api.driver.TurnIntent;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Driver behaviour that only a pipe can prove: delivery evidence, signal order, permission identity and
 * the end of the transport.
 *
 * <p>Every case here drives the real {@link DshDriver} over {@link FakeIo}, so the assertions are about what
 * this driver writes, publishes and refuses — not about a profile method in isolation.
 */
class DshDriverTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String SESSION = "cb68ae27-43b9-4b36-9811-3081d1558b09";
    private static final String RECEIPT = """
        {"sessionId":"cb68ae27-43b9-4b36-9811-3081d1558b09",
         "configOptions":[
           {"id":"model","category":"model","currentValue":"[\\"p\\",\\"m\\"]","options":[
             {"group":"p","name":"P","options":[{"value":"[\\"p\\",\\"m\\"]","name":"m"}]}]},
           {"id":"reasoning_effort","category":"thought_level","currentValue":"high",
            "options":[{"value":"high","name":"High"}]}]}
        """;

    private static JsonNode json(String value) { return JSON.readTree(value); }

    /**
     * A one-line frame: the transport is newline-delimited, so a pretty-printed fixture would be splitted
     * into fragments the reader (rightly) drops.
     */
    private static String line(String json) { return json.replace("\n", " "); }

    /** The composite reference the driver published for the newest decision card. */
    private static JsonNode refOf(List<DriverSignal> signals) {
        JsonNode ref = null;
        for (AgentSignal signal : collect(signals)) {
            if (signal.type() == AgentSignalType.DECISION_REQUEST) ref = signal.payload().path("nativeRef");
        }
        assertNotNull(ref, "no decision card was published");
        return ref;
    }

    /** Establishes a real, still-open prompt: permissions are answerable only during an active turn. */
    private static void beginTurn(FakeIo io, DshDriver driver) throws Exception {
        driver.submit(new TurnIntent(SESSION, "go")).toCompletableFuture().get(2, TimeUnit.SECONDS);
        JsonNode prompt = io.awaitWritten(2);
        assertEquals("session/prompt", prompt.path("method").asString(),
            "a permission request belongs to a prompt that was actually submitted");
    }

    /** Opens a session so the driver has a bound native identity to publish against. */
    private static void open(FakeIo io, DshDriver driver) throws Exception {
        var opened = driver.openSession(SessionRequest.fresh("D:/p"));
        JsonNode request = io.awaitLastWritten();
        io.feed(line("{\"jsonrpc\":\"2.0\",\"id\":" + request.path("id").asLong() + ",\"result\":" + RECEIPT + "}"));
        assertEquals(SESSION, opened.toCompletableFuture().get(2, TimeUnit.SECONDS).nativeSessionId());
    }

    private static List<AgentSignal> collect(List<DriverSignal> signals) {
        return signals.stream().filter(s -> s instanceof DriverSignal.Signal)
            .map(s -> ((DriverSignal.Signal) s).signal()).toList();
    }

    /**
     * A failed write proves nothing about how many bytes left the process, so the turn must be reported as
     * unknown — never as written — and no start may be announced for it.
     */
    @Test void aFailedWriteIsUnknownAndNeverAnnouncesATurn() throws Exception {
        List<DriverSignal> signals = new CopyOnWriteArrayList<>();
        try (var io = FakeIo.withFailingStdin(); var driver = new DshDriver(io, signals::add)) {
            DeliveryEvidence evidence = driver.submit(new TurnIntent(SESSION, "hello")).toCompletableFuture().get();
            assertEquals(DeliveryEvidence.Kind.UNKNOWN, evidence.kind(),
                "a write that threw cannot be reported as written");
            assertTrue(collect(signals).isEmpty(), "no turn start may be published for an unwritten frame");
        }
    }

    /**
     * The start is published when the frame is written, so it precedes any terminal even if the answer is
     * already available; the call itself never waits for the turn's own result.
     */
    @Test void theTurnStartIsPublishedBeforeAnyTerminal() throws Exception {
        List<DriverSignal> signals = new CopyOnWriteArrayList<>();
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signals::add)) {
            open(io, driver);
            DeliveryEvidence evidence = driver.submit(new TurnIntent(SESSION, "hello")).toCompletableFuture().get();
            assertEquals(DeliveryEvidence.Kind.WRITTEN, evidence.kind());
            assertEquals(List.of(AgentSignalType.TURN_STARTED),
                collect(signals).stream().map(AgentSignal::type).toList(),
                "the start is visible before the agent answers");

            JsonNode prompt = io.awaitLastWritten();
            io.feed("{\"jsonrpc\":\"2.0\",\"id\":" + prompt.path("id").asLong()
                + ",\"result\":{\"stopReason\":\"end_turn\"}}");
            awaitType(signals, AgentSignalType.TURN_COMPLETED);
            assertEquals(List.of(AgentSignalType.TURN_STARTED, AgentSignalType.TURN_COMPLETED),
                collect(signals).stream().map(AgentSignal::type).toList(),
                "a fast answer never overtakes the start of the turn it ends");
        }
    }

    /** Asking to cancel drops every answerable permission at once: a late click cannot authorize a stop. */
    @Test void cancellingImmediatelyDropsPendingPermissions() throws Exception {
        List<DriverSignal> signals = new CopyOnWriteArrayList<>();
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signals::add)) {
            open(io, driver);
            beginTurn(io, driver);
            io.feed(line("""
                {"jsonrpc":"2.0","id":9,"method":"session/request_permission","params":{"sessionId":"%s",
                 "toolCall":{"toolCallId":"c1"},"options":[{"optionId":"allow-once","name":"Allow once","kind":"allow_once"}]}}
                """.formatted(SESSION)));
            awaitType(signals, AgentSignalType.DECISION_REQUEST);

            assertTrue(driver.interrupt().toCompletableFuture().get().requested());

            var refusal = assertThrows(Exception.class, () -> driver.answer(json("9"),
                json("{\"optionId\":\"allow-once\"}")).toCompletableFuture().get());
            assertTrue(refusal.getCause().getMessage().contains("No pending permission request"),
                "after a cancel the request is no longer answerable");
        }
    }

    /** A frame that names another session is not this connection's: it must not become answerable. */
    @Test void aFrameForAnotherSessionIsIgnored() throws Exception {
        List<DriverSignal> signals = new CopyOnWriteArrayList<>();
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signals::add)) {
            open(io, driver);
            io.feed(line("""
                {"jsonrpc":"2.0","id":11,"method":"session/request_permission","params":{"sessionId":"someone-else",
                 "toolCall":{"toolCallId":"c2"},"options":[{"optionId":"allow-once","kind":"allow_once"}]}}
                """.formatted(SESSION)));
            io.feed("{\"jsonrpc\":\"2.0\",\"method\":\"session/update\",\"params\":{\"sessionId\":\"someone-else\","
                + "\"update\":{\"sessionUpdate\":\"agent_message_chunk\",\"content\":{\"type\":\"text\",\"text\":\"x\"}}}}");

            assertTrue(collect(signals).stream().noneMatch(s -> s.type() == AgentSignalType.DECISION_REQUEST),
                "another session's facts are not published here");
            var refusal = assertThrows(Exception.class, () -> driver.answer(json("11"),
                json("{\"optionId\":\"allow-once\"}")).toCompletableFuture().get());
            assertTrue(refusal.getCause().getMessage().contains("No pending permission request"));
        }
    }

    /** The native reference keeps its JSON type: a numeric {@code 9} is not the string {@code "9"}. */
    @Test void aNativeReferenceKeepsItsJsonType() throws Exception {
        List<DriverSignal> signals = new CopyOnWriteArrayList<>();
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signals::add)) {
            open(io, driver);
            beginTurn(io, driver);
            io.feed(line("""
                {"jsonrpc":"2.0","id":9,"method":"session/request_permission","params":{"sessionId":"%s",
                 "toolCall":{"toolCallId":"c3"},"options":[{"optionId":"allow-once","kind":"allow_once"}]}}
                """.formatted(SESSION)));
            awaitType(signals, AgentSignalType.DECISION_REQUEST);
            JsonNode ref = refOf(signals);

            // A bare wire id is not a reference this connection published: neither its numeric nor its
            // string spelling may answer the request.
            assertThrows(Exception.class, () -> driver.answer(json("\"9\""),
                json("{\"optionId\":\"allow-once\"}")).toCompletableFuture().get());
            assertThrows(Exception.class, () -> driver.answer(json("9"),
                json("{\"optionId\":\"allow-once\"}")).toCompletableFuture().get());

            assertTrue(driver.answer(ref, json("{\"optionId\":\"allow-once\"}"))
                .toCompletableFuture().get().proven(), "the published reference answers it exactly once");
            JsonNode reply = io.awaitLastWritten();
            assertTrue(reply.path("id").isIntegralNumber(),
                "the wire answer carries the agent's own numeric id, never the composite object");
            assertEquals(9, reply.path("id").asInt());
        }
    }

    /** The end of the transport makes every pending request unanswerable and fails waiting control calls. */
    @Test void theEndOfTheStreamDropsPendingAndFailsWaitingRequests() throws Exception {
        List<DriverSignal> signals = new CopyOnWriteArrayList<>();
        var streamEnd = new CountDownLatch(1);
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signal -> {
            signals.add(signal);
            if (signal instanceof DriverSignal.Closed) streamEnd.countDown();
        })) {
            open(io, driver);
            beginTurn(io, driver);
            io.feed(line("""
                {"jsonrpc":"2.0","id":13,"method":"session/request_permission","params":{"sessionId":"%s",
                 "toolCall":{"toolCallId":"c4"},"options":[{"optionId":"allow-once","kind":"allow_once"}]}}
                """.formatted(SESSION)));
            awaitType(signals, AgentSignalType.DECISION_REQUEST);
            JsonNode permission = refOf(signals);

            var prepareClose = driver.prepareClose();
            io.endStdout();
            assertThrows(ExecutionException.class, () -> prepareClose.toCompletableFuture().get(2, TimeUnit.SECONDS),
                "a control request that can never be answered must not wait forever");

            var refusal = assertThrows(ExecutionException.class, () -> driver.answer(permission,
                json("{\"optionId\":\"allow-once\"}")).toCompletableFuture().get());
            assertTrue(refusal.getCause().getMessage().contains("No pending permission request"));
            assertTrue(streamEnd.await(2, TimeUnit.SECONDS),
                "the stream's end is published as its own fact");
        }
    }

    /** The native close is a request; the caller owns the bound and the process stop. */
    @Test void theNativeCloseIsSentWithoutClaimingTheProcessStopped() throws Exception {
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signal -> { })) {
            open(io, driver);
            var prepareClose = driver.prepareClose();
            JsonNode close = io.awaitWritten(2); // session/new is first; wait for this close frame.
            assertEquals("session/close", close.path("method").asString());
            assertEquals(SESSION, close.path("params").path("sessionId").asString());
            io.feed("{\"jsonrpc\":\"2.0\",\"id\":" + close.path("id").asLong() + ",\"result\":{}}");
            prepareClose.toCompletableFuture().get(2, TimeUnit.SECONDS);
        }
    }

    /**
     * A rejected answer must not consume a request that is still legitimate: the user can choose again.
     */
    @Test void anUnOfferedOptionLeavesTheRequestAnswerable() throws Exception {
        List<DriverSignal> signals = new CopyOnWriteArrayList<>();
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signals::add)) {
            open(io, driver);
            beginTurn(io, driver);
            io.feed(line("""
                {"jsonrpc":"2.0","id":21,"method":"session/request_permission","params":{"sessionId":"%s",
                 "toolCall":{"toolCallId":"c5"},"options":[{"optionId":"allow-once","name":"Allow once","kind":"allow_once"}]}}
                """.formatted(SESSION)));
            awaitType(signals, AgentSignalType.DECISION_REQUEST);
            JsonNode ref = refOf(signals);

            var refusal = assertThrows(Exception.class, () -> driver.answer(ref,
                json("{\"optionId\":\"reject-once\"}")).toCompletableFuture().get());
            assertTrue(refusal.getCause().getMessage().contains("did not offer"));

            assertTrue(driver.answer(ref, json("{\"optionId\":\"allow-once\"}"))
                .toCompletableFuture().get().proven(),
                "the request survived the refused answer and can still be answered with an offered option");
        }
    }

    /** A permission frame without a session id is not this connection's and cannot become answerable. */
    @Test void aPermissionWithoutASessionIsNotAnswerable() throws Exception {
        List<DriverSignal> signals = new CopyOnWriteArrayList<>();
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signals::add)) {
            open(io, driver);
            io.feed(line("""
                {"jsonrpc":"2.0","id":22,"method":"session/request_permission","params":{
                 "toolCall":{"toolCallId":"c6"},"options":[{"optionId":"allow-once","kind":"allow_once"}]}}
                """));

            var refusal = assertThrows(Exception.class, () -> driver.answer(json("22"),
                json("{\"optionId\":\"allow-once\"}")).toCompletableFuture().get());
            assertTrue(refusal.getCause().getMessage().contains("No pending permission request"));
            assertTrue(collect(signals).stream().noneMatch(s -> s.type() == AgentSignalType.DECISION_REQUEST),
                "an unowned request never becomes a decision card");
        }
    }

    /** A request that arrives after a cancel is refused instead of becoming a new answerable card. */
    @Test void aPermissionAfterCancelIsRefusedNotOffered() throws Exception {
        List<DriverSignal> signals = new CopyOnWriteArrayList<>();
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signals::add)) {
            open(io, driver);
            assertTrue(driver.interrupt().toCompletableFuture().get().requested());

            io.feed(line("""
                {"jsonrpc":"2.0","id":23,"method":"session/request_permission","params":{"sessionId":"%s",
                 "toolCall":{"toolCallId":"c7"},"options":[{"optionId":"allow-once","kind":"allow_once"}]}}
                """.formatted(SESSION)));
            awaitWrittenCount(io, 3);

            var refusal = assertThrows(Exception.class, () -> driver.answer(json("23"),
                json("{\"optionId\":\"allow-once\"}")).toCompletableFuture().get());
            assertTrue(refusal.getCause().getMessage().contains("No pending permission request"));
            assertTrue(collect(signals).stream().noneMatch(s -> s.type() == AgentSignalType.DECISION_REQUEST),
                "no decision card may be published for a cancelled turn");
            assertTrue(io.awaitLastWritten().has("error"), "the agent is told the request cannot be answered here");
        }
    }

    private static void awaitWrittenCount(FakeIo io, int expected) throws InterruptedException {
        for (int attempt = 0; attempt < 200; attempt++) {
            if (io.writeCount() >= expected) return;
            Thread.sleep(10);
        }
        fail("only " + io.writeCount() + " frames were written, wanted " + expected);
    }

    /**
     * Two callers observe one close: the second must wait for the in-flight request, never treat it as done.
     *
     * <p>With per-caller flags the second caller would return "already closed" and be free to stop the
     * process while the first {@code session/close} was still unanswered; this test pins the shared stage.
     */
    @Test void aSecondPrepareCloseObservesTheSameInFlightClose() throws Exception {
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signal -> { })) {
            open(io, driver);
            var first = driver.prepareClose();
            var second = driver.prepareClose();

            JsonNode close = io.awaitWritten(2);
            assertEquals("session/close", close.path("method").asString());
            assertFalse(first.toCompletableFuture().isDone(), "the first close is still unanswered");
            assertFalse(second.toCompletableFuture().isDone(),
                "the second caller must not be told the close already happened");

            io.feed(line("{\"jsonrpc\":\"2.0\",\"id\":" + close.path("id").asLong() + ",\"result\":{}}"));
            first.toCompletableFuture().get(2, TimeUnit.SECONDS);
            second.toCompletableFuture().get(2, TimeUnit.SECONDS);
            assertEquals(2, io.writeCount(), "exactly one session/close frame is written per connection");
        }
    }

    /** A failed close is observed by both callers, so neither treats it as a completed close. */
    @Test void aFailedCloseIsSeenByEveryCaller() throws Exception {
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signal -> { })) {
            open(io, driver);
            var first = driver.prepareClose();
            var second = driver.prepareClose();
            JsonNode close = io.awaitWritten(2);
            io.feed(line("{\"jsonrpc\":\"2.0\",\"id\":" + close.path("id").asLong()
                + ",\"error\":{\"code\":-32602,\"message\":\"unknown session\"}}"));
            assertThrows(Exception.class, () -> first.toCompletableFuture().get(2, TimeUnit.SECONDS));
            assertThrows(Exception.class, () -> second.toCompletableFuture().get(2, TimeUnit.SECONDS));
        }
    }

    /**
     * A peer that answers inside the write itself must still be seen after TURN_STARTED.
     *
     * <p>This is the deterministic form of the reviewer's finding: the response is delivered from the
     * flush() call, before the write returns, so any ordering that depends on callback registration order
     * would show Completed first.
     */
    @Test void aResponseDeliveredInsideTheWriteStillFollowsTheStart() throws Exception {
        List<DriverSignal> signals = new CopyOnWriteArrayList<>();
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signals::add)) {
            open(io, driver);
            io.answerInsideWrite(() -> {
                String last = io.lastRawLine();
                if (last == null || !last.contains("session/prompt")) return;
                long id = json(last).path("id").asLong();
                io.feed("{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":{\"stopReason\":\"end_turn\"}}");
            });
            assertEquals(DeliveryEvidence.Kind.WRITTEN,
                driver.submit(new TurnIntent(SESSION, "hello")).toCompletableFuture().get().kind());
            awaitType(signals, AgentSignalType.TURN_COMPLETED);
            assertEquals(List.of(AgentSignalType.TURN_STARTED, AgentSignalType.TURN_COMPLETED),
                collect(signals).stream().map(AgentSignal::type).toList(),
                "an answer that arrives during the write still follows the start it ends");
        }
    }

    /** A write that fails after some bytes proves nothing: no start, no completion, UNKNOWN delivery. */
    @Test void aPartiallyWrittenFrameNeverAnnouncesAStartedTurn() throws Exception {
        List<DriverSignal> signals = new CopyOnWriteArrayList<>();
        try (var io = FakeIo.withPartialWrite(); var driver = new DshDriver(io, signals::add)) {
            var evidence = driver.submit(new TurnIntent(SESSION, "hello")).toCompletableFuture().get();
            assertEquals(DeliveryEvidence.Kind.UNKNOWN, evidence.kind());
            assertTrue(collect(signals).isEmpty(), "a partial write cannot announce a start or a terminal");
        }
    }

    /** Two callers asking at once share one close: one frame, and the same in-flight outcome. */
    @Test void concurrentPrepareCloseWritesExactlyOneFrame() throws Exception {
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signal -> { })) {
            open(io, driver);
            var barrier = new java.util.concurrent.CyclicBarrier(2);
            var first = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                barrierAwait(barrier);
                return driver.prepareClose();
            });
            var second = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                barrierAwait(barrier);
                return driver.prepareClose();
            });
            JsonNode close = io.awaitWritten(2);
            assertEquals("session/close", close.path("method").asString());
            io.feed(line("{\"jsonrpc\":\"2.0\",\"id\":" + close.path("id").asLong()
                + ",\"error\":{\"code\":-32602,\"message\":\"unknown session\"}}"));
            var a = first.get(3, TimeUnit.SECONDS);
            var b = second.get(3, TimeUnit.SECONDS);
            assertThrows(Exception.class, () -> a.toCompletableFuture().get(2, TimeUnit.SECONDS));
            assertThrows(Exception.class, () -> b.toCompletableFuture().get(2, TimeUnit.SECONDS));
            assertEquals(2, io.writeCount(), "one session/new and exactly one session/close");
        }
    }

    private static void barrierAwait(java.util.concurrent.CyclicBarrier barrier) {
        try {
            barrier.await(3, TimeUnit.SECONDS);
        } catch (Exception broken) {
            throw new IllegalStateException("barrier", broken);
        }
    }

    /** A card registered before the end of its turn dies with that turn. */
    @Test void aCardRegisteredBeforeTheTerminalIsNoLongerAnswerable() throws Exception {
        List<DriverSignal> signals = new CopyOnWriteArrayList<>();
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signals::add)) {
            open(io, driver);
            beginTurn(io, driver);
            io.feed(line("""
                {"jsonrpc":"2.0","id":31,"method":"session/request_permission","params":{"sessionId":"%s",
                 "toolCall":{"toolCallId":"c8"},"options":[{"optionId":"allow-once","kind":"allow_once"}]}}
                """.formatted(SESSION)));
            awaitType(signals, AgentSignalType.DECISION_REQUEST);
            JsonNode ref = refOf(signals);

            JsonNode prompt = io.awaitWritten(2);
            io.feed(line("{\"jsonrpc\":\"2.0\",\"id\":" + prompt.path("id").asLong()
                + ",\"result\":{\"stopReason\":\"end_turn\"}}"));
            awaitType(signals, AgentSignalType.TURN_COMPLETED);

            int beforeAnswer = io.writeCount();
            var refusal = assertThrows(Exception.class,
                () -> driver.answer(ref, json("{\"optionId\":\"allow-once\"}")).toCompletableFuture().get());
            assertTrue(refusal.getCause().getMessage().contains("No pending permission request")
                    || refusal.getCause().getMessage().contains("no longer active"),
                "a card from a finished turn is not answerable after it");
            assertEquals(beforeAnswer, io.writeCount(),
                "a refused answer for a dead card writes nothing to the agent");
        }
    }

    /** A permission request that arrives after the terminal produces no card at all. */
    @Test void aPermissionAfterTheTerminalPublishesNoDecision() throws Exception {
        List<DriverSignal> signals = new CopyOnWriteArrayList<>();
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signals::add)) {
            open(io, driver);
            beginTurn(io, driver);
            JsonNode prompt = io.awaitWritten(2);
            io.feed(line("{\"jsonrpc\":\"2.0\",\"id\":" + prompt.path("id").asLong()
                + ",\"result\":{\"stopReason\":\"end_turn\"}}"));
            awaitType(signals, AgentSignalType.TURN_COMPLETED);

            io.feed(line("""
                {"jsonrpc":"2.0","id":32,"method":"session/request_permission","params":{"sessionId":"%s",
                 "toolCall":{"toolCallId":"c9"},"options":[{"optionId":"allow-once","kind":"allow_once"}]}}
                """.formatted(SESSION)));
            io.awaitWritten(3);

            assertTrue(collect(signals).stream().noneMatch(s -> s.type() == AgentSignalType.DECISION_REQUEST),
                "no card may be published for a turn that already ended");
            assertTrue(io.awaitLastWritten().has("error"), "the agent is told the request cannot be answered");
        }
    }

    /** A sink that throws on the stream-end fact must not keep control stages waiting. */
    @Test void aThrowingSinkOnCloseStillEndsWaitingRequests() throws Exception {
        try (var io = FakeIo.empty()) {
            var driver = new DshDriver(io, signal -> { throw new IllegalStateException("sink down"); });
            open(io, driver);
            beginTurn(io, driver);
            var prepareClose = driver.prepareClose();
            io.endStdout();
            assertThrows(Exception.class, () -> prepareClose.toCompletableFuture().get(2, TimeUnit.SECONDS),
                "the close stage ends even though the sink rejected the end fact");
            driver.close();
        }
    }

    /**
     * A completed request's wire id, reused by a new request, is a new instance: the old reference cannot
     * touch it, and the new one answers it.
     */
    @Test void aReusedWireIdBecomesANewInstanceThatTheOldReferenceCannotAnswer() throws Exception {
        List<DriverSignal> signals = new CopyOnWriteArrayList<>();
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signals::add)) {
            open(io, driver);
            beginTurn(io, driver);
            io.feed(permissionFrame(0, "c10"));
            awaitType(signals, AgentSignalType.DECISION_REQUEST);
            JsonNode first = refOf(signals);
            assertTrue(driver.answer(first, json("{\"optionId\":\"allow-once\"}"))
                .toCompletableFuture().get().proven());
            JsonNode reply = io.awaitLastWritten();
            assertTrue(reply.path("id").isIntegralNumber(), "the wire answer keeps the numeric id 0");
            assertEquals(0, reply.path("id").asInt());

            io.feed(permissionFrame(0, "c11"));
            awaitNewDecision(signals, 2);
            JsonNode second = refOf(signals);
            assertNotEquals(first, second, "a reused wire id must produce a different instance reference");

            assertThrows(Exception.class, () -> driver.answer(first,
                json("{\"optionId\":\"allow-once\"}")).toCompletableFuture().get(),
                "the old reference must not answer the new request");
            assertThrows(Exception.class, () -> driver.reject(first, "-32601", "no").toCompletableFuture().get(),
                "the old reference must not consume the new request");
            assertTrue(driver.answer(second, json("{\"optionId\":\"allow-once\"}"))
                .toCompletableFuture().get().proven(), "the new instance is still answerable");
        }
    }

    /** Two unfinished requests with one wire id: neither is answerable and no second card is published. */
    @Test void aDuplicateUnfinishedWireIdLeavesNothingAnswerable() throws Exception {
        List<DriverSignal> signals = new CopyOnWriteArrayList<>();
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signals::add)) {
            open(io, driver);
            beginTurn(io, driver);
            io.feed(permissionFrame(0, "c12"));
            awaitType(signals, AgentSignalType.DECISION_REQUEST);
            JsonNode first = refOf(signals);

            io.feed(permissionFrame(0, "c13"));
            io.awaitWritten(3);

            assertEquals(1, collect(signals).stream().filter(s -> s.type() == AgentSignalType.DECISION_REQUEST).count(),
                "a reused unfinished id must not add a second answerable card");
            assertThrows(Exception.class, () -> driver.answer(first,
                json("{\"optionId\":\"allow-once\"}")).toCompletableFuture().get());
        }
    }

    /** Two concurrent answers produce exactly one wire frame. */
    @Test void concurrentAnswersWriteOneFrame() throws Exception {
        List<DriverSignal> signals = new CopyOnWriteArrayList<>();
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signals::add)) {
            open(io, driver);
            beginTurn(io, driver);
            io.feed(permissionFrame(0, "c14"));
            awaitType(signals, AgentSignalType.DECISION_REQUEST);
            JsonNode ref = refOf(signals);
            int before = io.writeCount();

            var barrier = new java.util.concurrent.CyclicBarrier(2);
            var one = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                barrierAwait(barrier);
                return driver.answer(ref, json("{\"optionId\":\"allow-once\"}")).toCompletableFuture();
            });
            var two = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                barrierAwait(barrier);
                return driver.answer(ref, json("{\"optionId\":\"allow-once\"}")).toCompletableFuture();
            });
            int succeeded = 0;
            for (var future : List.of(one, two)) {
                try { future.get(3, TimeUnit.SECONDS).get(2, TimeUnit.SECONDS); succeeded++; }
                catch (Exception refused) { /* exactly one is expected to fail */ }
            }
            assertEquals(1, succeeded, "only one of two concurrent answers may be delivered");
            assertEquals(before + 1, io.writeCount(), "and it writes exactly one frame");
        }
    }

    /** A secret echoed by the agent in a JSON-RPC error never reaches a public signal. */
    @Test void aNativeErrorMessageNeverLeaksIntoPublicSignals() throws Exception {
        List<DriverSignal> signals = new CopyOnWriteArrayList<>();
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signals::add)) {
            open(io, driver);
            String secret = "Bearer sk-SYNTHETIC-NOT-A-REAL-KEY";
            driver.submit(new TurnIntent(SESSION, "go")).toCompletableFuture().get();
            JsonNode prompt = io.awaitWritten(2);
            io.feed(line("{\"jsonrpc\":\"2.0\",\"id\":" + prompt.path("id").asLong()
                + ",\"error\":{\"code\":-32000,\"message\":\"upstream rejected: " + secret + "\"}}"));
            awaitType(signals, AgentSignalType.TURN_FAILED);

            var failed = collect(signals).stream()
                .filter(s -> s.type() == AgentSignalType.TURN_FAILED).findFirst().orElseThrow();
            String publicPayload = failed.payload().toString();
            assertFalse(publicPayload.contains("sk-SYNTHETIC"), "the native message must not be published");
            assertTrue(failed.payload().path("detail").asString().startsWith("native_rpc_error:"),
                "a stable code stands in for the native wording");
        }
    }

    /** A failing prompt write reports UNKNOWN with a stable code, never the local error's own text. */
    @Test void aFailedPromptWriteNeverEchoesTheLocalIoMessage() throws Exception {
        String secret = "Bearer sk-SYNTHETIC-PROMPT-WRITE";
        List<DriverSignal> signals = new CopyOnWriteArrayList<>();
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signals::add)) {
            open(io, driver);
            io.armFailure("write failed while sending prompt: " + secret);

            var evidence = driver.submit(new TurnIntent(SESSION, "go")).toCompletableFuture().get();
            assertFalse(evidence.proven(),
                "a frame that may not have been written is never reported as delivered");
            assertEquals(DeliveryEvidence.Kind.UNKNOWN, evidence.kind(),
                "an unwritten prompt is unknown, not refused");
            assertFalse(evidence.detail().contains("sk-SYNTHETIC"), "the local io text must not be published");
            assertTrue(evidence.detail().contains("local_io_error:"), "a stable code stands in for it");
            assertTrue(collect(signals).stream().noneMatch(s -> s.type() == AgentSignalType.TURN_STARTED),
                "a prompt that failed to write never opened a turn");
        }
    }

    /** A failing answer write reports UNKNOWN with a stable code, from a real request context. */
    @Test void aFailedAnswerWriteNeverEchoesTheLocalIoMessage() throws Exception {
        String secret = "Bearer sk-SYNTHETIC-ANSWER-WRITE";
        List<DriverSignal> signals = new CopyOnWriteArrayList<>();
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signals::add)) {
            open(io, driver);
            beginTurn(io, driver);
            io.feed(permissionFrame(0, "c20"));
            awaitType(signals, AgentSignalType.DECISION_REQUEST);
            JsonNode ref = refOf(signals);
            int before = io.writeCount();
            io.armFailure("write failed while answering: " + secret);

            var evidence = driver.answer(ref, json("{\"optionId\":\"allow-once\"}"))
                .toCompletableFuture().get();
            assertEquals(DeliveryEvidence.Kind.UNKNOWN, evidence.kind(),
                "an answer that may not have been written is unknown, not delivered");
            assertFalse(evidence.detail().contains("sk-SYNTHETIC"), "the local io text must not be published");
            assertTrue(evidence.detail().contains("local_io_error:"), "a stable code stands in for it");
            assertTrue(io.writeCount() <= before + 1, "at most one answer frame is attempted");
        }
    }

    /** A failing cancel write leaves the interrupt unrequested and never echoes the local error text. */
    @Test void aFailedCancelWriteNeverEchoesTheLocalIoMessage() throws Exception {
        String secret = "Bearer sk-SYNTHETIC-CANCEL-WRITE";
        List<DriverSignal> signals = new CopyOnWriteArrayList<>();
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signals::add)) {
            open(io, driver);
            io.armFailure("write failed while cancelling: " + secret);

            var result = driver.interrupt().toCompletableFuture().get();
            assertFalse(result.requested(), "an unwritten cancel is not a requested interrupt");
            assertFalse(result.reason().contains("sk-SYNTHETIC"), "the local io text must not be published");
            assertTrue(result.reason().contains("local_io_error:"), "a stable code stands in for it");
        }
    }

    /** An overlapping prompt is refused before the pipe, and the first turn keeps its card. */
    @Test void anOverlappingPromptIsRefusedBeforeThePipe() throws Exception {
        List<DriverSignal> signals = new CopyOnWriteArrayList<>();
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signals::add)) {
            open(io, driver);
            beginTurn(io, driver);
            io.feed(permissionFrame(0, "c30"));
            awaitType(signals, AgentSignalType.DECISION_REQUEST);
            JsonNode first = refOf(signals);
            int before = io.writeCount();

            var second = driver.submit(new TurnIntent(SESSION, "again")).toCompletableFuture().get();
            assertEquals(DeliveryEvidence.Kind.REFUSED, second.kind(),
                "a second prompt while one is unanswered is refused, not accepted");
            assertEquals(before, io.writeCount(), "and nothing is written for it");
            assertTrue(driver.answer(first, json("{\"optionId\":\"allow-once\"}"))
                .toCompletableFuture().get().proven(), "the in-flight turn keeps its own card");
        }
    }

    /** A cancel that was written does not settle the prompt: a new submit is still refused. */
    @Test void aWrittenCancelDoesNotFreeTheSessionForAnotherPrompt() throws Exception {
        List<DriverSignal> signals = new CopyOnWriteArrayList<>();
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signals::add)) {
            open(io, driver);
            beginTurn(io, driver);
            assertTrue(driver.interrupt().toCompletableFuture().get().requested(),
                "the cancel frame is written");

            var second = driver.submit(new TurnIntent(SESSION, "again")).toCompletableFuture().get();
            assertEquals(DeliveryEvidence.Kind.REFUSED, second.kind(),
                "a cancel is a request, not the agent's terminal");
        }
    }

    /** A permission card names the file the tool update already showed, without the rest of rawInput. */
    @Test void aPermissionNamesItsObservedFileTargetWithoutRawInput() throws Exception {
        List<DriverSignal> signals = new CopyOnWriteArrayList<>();
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signals::add)) {
            open(io, driver);
            beginTurn(io, driver);
            io.feed(line("""
                {"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"%s",
                 "update":{"sessionUpdate":"tool_call","toolCallId":"m5-file","title":"fs_write",
                 "status":"in_progress","rawInput":{"path":"review-target.txt",
                 "content":"SYNTHETIC_PRIVATE_M5_CONTENT","env":{"TOKEN":"SYNTHETIC_PRIVATE_M5_ENV"}}}}}
                """.formatted(SESSION)));
            io.feed(permissionFrame(0, "m5-file"));
            awaitType(signals, AgentSignalType.DECISION_REQUEST);

            JsonNode ref = refOf(signals);
            var evidence = driver.answer(ref, json("{\"optionId\":\"allow-once\"}"))
                .toCompletableFuture().get(3, TimeUnit.SECONDS);
            JsonNode reply = io.awaitWritten(3);

            String question = collect(signals).stream()
                .filter(s -> s.type() == AgentSignalType.DECISION_REQUEST)
                .findFirst().orElseThrow().payload().path("question").asString("");
            StringBuilder payloads = new StringBuilder();
            for (AgentSignal signal : collect(signals)) payloads.append(signal.payload());
            String published = payloads.toString();
            assertAll(
                () -> assertTrue(question.contains("fs_write"),
                    "the card names the tool the update already showed: " + question),
                () -> assertTrue(question.contains("review-target.txt"),
                    "the card names the observed file target: " + question),
                () -> assertFalse(published.contains("SYNTHETIC_PRIVATE_M5_CONTENT"),
                    "rawInput.content is never published"),
                () -> assertFalse(published.contains("SYNTHETIC_PRIVATE_M5_ENV"),
                    "rawInput.env is never published"),
                () -> assertTrue(evidence.proven(), "the legal answer is still delivered"),
                () -> assertTrue(reply.path("id").isIntegralNumber(),
                    "the wire answer keeps the agent's numeric id"),
                () -> assertEquals(0, reply.path("id").asInt()));
        }
    }

    /** A tool update wrapped in an unknown method is not evidence about anything this turn observed. */
    @Test void aToolTargetFromAnUnknownMethodIsNotObserved() throws Exception {
        List<DriverSignal> signals = new CopyOnWriteArrayList<>();
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signals::add)) {
            open(io, driver);
            beginTurn(io, driver);
            io.feed(line("""
                {"jsonrpc":"2.0","method":"session/update_unannounced","params":{"sessionId":"%s",
                 "update":{"sessionUpdate":"tool_call","toolCallId":"m5-unknown","title":"fs_write",
                 "status":"in_progress","rawInput":{"path":"unannounced-target.txt"}}}}
                """.formatted(SESSION)));
            io.feed(permissionFrame(0, "m5-unknown"));
            awaitType(signals, AgentSignalType.DECISION_REQUEST);

            String question = collect(signals).stream()
                .filter(s -> s.type() == AgentSignalType.DECISION_REQUEST)
                .findFirst().orElseThrow().payload().path("question").asString("");
            assertTrue(collect(signals).stream().noneMatch(s -> s.type() == AgentSignalType.TOOL_ACTIVITY),
                "an unknown method must not publish tool activity either");
            assertFalse(question.contains("unannounced-target.txt"),
                "an unknown method must not become a remembered target: " + question);
            assertTrue(question.contains("目标未观察"), "and the card says the target was not observed");
        }
    }

    /** The observed path keeps its own leading and trailing spaces: display never rewrites the target. */
    @Test void aFileTargetKeepsItsObservedBoundarySpaces() throws Exception {
        List<DriverSignal> signals = new CopyOnWriteArrayList<>();
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signals::add)) {
            open(io, driver);
            beginTurn(io, driver);
            io.feed(line("""
                {"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"%s",
                 "update":{"sessionUpdate":"tool_call","toolCallId":"m5-spaces","title":"fs_write",
                 "rawInput":{"path":"  ../linux target  "}}}}
                """.formatted(SESSION)));
            io.feed(permissionFrame(0, "m5-spaces"));
            awaitType(signals, AgentSignalType.DECISION_REQUEST);

            String question = collect(signals).stream()
                .filter(s -> s.type() == AgentSignalType.DECISION_REQUEST)
                .findFirst().orElseThrow().payload().path("question").asString("");
            assertTrue(question.contains("  ../linux target  "),
                "the exact observed fragment including its boundary spaces must survive: <" + question + ">");
        }
    }

    /** A bash approval names the command and the observed workdir, and nothing else from rawInput. */
    @Test void aBashPermissionNamesOnlyASafeCommandAndObservedWorkdir() throws Exception {
        List<DriverSignal> signals = new CopyOnWriteArrayList<>();
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signals::add)) {
            open(io, driver);
            beginTurn(io, driver);
            io.feed(line("""
                {"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"%s",
                 "update":{"sessionUpdate":"tool_call","toolCallId":"m5-bash","title":"bash",
                 "status":"in_progress","rawInput":{"command":"git status --short -- SYNTHETIC_PRIVATE_M5_ARG",
                 "workdir":"  ../command workdir  ","description":"SYNTHETIC_PRIVATE_M5_DESCRIPTION",
                 "env":{"TOKEN":"SYNTHETIC_PRIVATE_M5_ENV"},"content":"SYNTHETIC_PRIVATE_M5_CONTENT",
                 "body":"SYNTHETIC_PRIVATE_M5_BODY"}}}}
                """.formatted(SESSION)));
            io.feed(permissionFrame(0, "m5-bash"));
            awaitType(signals, AgentSignalType.DECISION_REQUEST);

            JsonNode ref = refOf(signals);
            var evidence = driver.answer(ref, json("{\"optionId\":\"allow-once\"}"))
                .toCompletableFuture().get(3, TimeUnit.SECONDS);
            JsonNode reply = io.awaitWritten(3);
            String question = collect(signals).stream()
                .filter(s -> s.type() == AgentSignalType.DECISION_REQUEST)
                .findFirst().orElseThrow().payload().path("question").asString("");
            StringBuilder payloads = new StringBuilder();
            for (AgentSignal signal : collect(signals)) payloads.append(signal.payload());
            String published = payloads.toString();

            assertAll(
                () -> assertTrue(question.contains("bash"), "the tool is named: " + question),
                () -> assertTrue(question.contains("命令：git status"),
                    "a short safe command prefix is shown: " + question),
                () -> assertTrue(question.contains("参数已隐藏"),
                    "the rest of the arguments are explicitly hidden: " + question),
                () -> assertTrue(question.contains("  ../command workdir  "),
                    "the observed workdir keeps its exact fragment: " + question),
                () -> assertFalse(published.contains("SYNTHETIC_PRIVATE_M5_ARG"), "arguments stay private"),
                () -> assertFalse(published.contains("SYNTHETIC_PRIVATE_M5_DESCRIPTION"), "description stays private"),
                () -> assertFalse(published.contains("SYNTHETIC_PRIVATE_M5_ENV"), "env stays private"),
                () -> assertFalse(published.contains("SYNTHETIC_PRIVATE_M5_CONTENT"), "content stays private"),
                () -> assertFalse(published.contains("SYNTHETIC_PRIVATE_M5_BODY"), "body stays private"),
                () -> assertTrue(evidence.proven(), "the legal answer is still delivered"),
                () -> assertTrue(reply.path("id").isIntegralNumber() && reply.path("id").asInt() == 0,
                    "the wire answer keeps the agent's numeric id 0"));
        }
    }

    /** The same boundary for pwsh: program and observed workdir, never the arguments. */
    @Test void aPwshPermissionNamesOnlyASafeCommandAndObservedWorkdir() throws Exception {
        List<DriverSignal> signals = new CopyOnWriteArrayList<>();
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signals::add)) {
            open(io, driver);
            beginTurn(io, driver);
            io.feed(line("""
                {"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"%s",
                 "update":{"sessionUpdate":"tool_call","toolCallId":"m5-pwsh","title":"pwsh",
                 "status":"in_progress","rawInput":{"command":"Get-ChildItem -LiteralPath SYNTHETIC_PRIVATE_M5_ARG",
                 "workdir":"../pwsh workspace","description":"SYNTHETIC_PRIVATE_M5_DESCRIPTION",
                 "env":{"TOKEN":"SYNTHETIC_PRIVATE_M5_ENV"}}}}}
                """.formatted(SESSION)));
            io.feed(permissionFrame(0, "m5-pwsh"));
            awaitType(signals, AgentSignalType.DECISION_REQUEST);

            JsonNode ref = refOf(signals);
            var evidence = driver.answer(ref, json("{\"optionId\":\"allow-once\"}"))
                .toCompletableFuture().get(3, TimeUnit.SECONDS);
            JsonNode reply = io.awaitWritten(3);
            String question = collect(signals).stream()
                .filter(s -> s.type() == AgentSignalType.DECISION_REQUEST)
                .findFirst().orElseThrow().payload().path("question").asString("");
            StringBuilder payloads = new StringBuilder();
            for (AgentSignal signal : collect(signals)) payloads.append(signal.payload());
            String published = payloads.toString();

            assertAll(
                () -> assertTrue(question.contains("pwsh"), "the tool is named: " + question),
                () -> assertTrue(question.contains("命令：Get-ChildItem"),
                    "the safe program is shown: " + question),
                () -> assertTrue(question.contains("参数已隐藏"),
                    "the rest of the arguments are explicitly hidden: " + question),
                () -> assertTrue(question.contains("../pwsh workspace"),
                    "the observed workdir is shown: " + question),
                () -> assertFalse(published.contains("SYNTHETIC_PRIVATE_M5_ARG"), "arguments stay private"),
                () -> assertFalse(published.contains("SYNTHETIC_PRIVATE_M5_DESCRIPTION"), "description stays private"),
                () -> assertFalse(published.contains("SYNTHETIC_PRIVATE_M5_ENV"), "env stays private"),
                () -> assertTrue(evidence.proven(), "the legal answer is still delivered"),
                () -> assertTrue(reply.path("id").isIntegralNumber() && reply.path("id").asInt() == 0,
                    "the wire answer keeps the agent's numeric id 0"));
        }
    }

    private static String permissionFrame(int wireId, String callId) {
        return line("""
            {"jsonrpc":"2.0","id":%d,"method":"session/request_permission","params":{"sessionId":"%s",
             "toolCall":{"toolCallId":"%s"},"options":[{"optionId":"allow-once","name":"Allow once","kind":"allow_once"},
             {"optionId":"reject-once","name":"Reject","kind":"reject_once"}]}}
            """.formatted(wireId, SESSION, callId));
    }

    private static void awaitNewDecision(List<DriverSignal> signals, int expected) throws InterruptedException {
        for (int attempt = 0; attempt < 200; attempt++) {
            long cards = collect(signals).stream().filter(s -> s.type() == AgentSignalType.DECISION_REQUEST).count();
            if (cards >= expected) return;
            Thread.sleep(10);
        }
        fail("expected " + expected + " decision cards, saw "
            + collect(signals).stream().filter(s -> s.type() == AgentSignalType.DECISION_REQUEST).count());
    }

    private static void awaitType(List<DriverSignal> signals, AgentSignalType type) throws InterruptedException {
        for (int attempt = 0; attempt < 200; attempt++) {
            if (collect(signals).stream().anyMatch(s -> s.type() == type)) return;
            Thread.sleep(10);
        }
        fail("no " + type + " signal arrived; saw "
            + collect(signals).stream().map(s -> s.type().name()).toList());
    }
}
