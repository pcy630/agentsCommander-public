package dev.agentsmaster.adapter_dsh;

import static org.junit.jupiter.api.Assertions.*;

import dev.agentsmaster.adapter_api.AgentSignalType;
import dev.agentsmaster.adapter_api.driver.DeliveryEvidence;
import dev.agentsmaster.adapter_api.driver.DriverSignal;
import dev.agentsmaster.adapter_api.driver.SessionRequest;
import dev.agentsmaster.adapter_api.driver.TurnIntent;
import java.lang.management.ManagementFactory;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Real driver calls and wire receipts, with explicit barriers at the contested boundaries. */
@Timeout(15)
class DshPromptOwnershipTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String SESSION = "ownership-session";

    @Test void concurrentFirstSubmitsHaveOneOwnerAndOneWirePrompt() throws Exception {
        var signals = new CopyOnWriteArrayList<DriverSignal>();
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signals::add);
             var callers = Executors.newFixedThreadPool(2)) {
            open(io, driver);
            var start = new CyclicBarrier(2);
            var first = callers.submit(() -> {
                start.await(3, TimeUnit.SECONDS);
                return driver.submit(new TurnIntent(SESSION, "first")).toCompletableFuture().get(3, TimeUnit.SECONDS);
            });
            var second = callers.submit(() -> {
                start.await(3, TimeUnit.SECONDS);
                return driver.submit(new TurnIntent(SESSION, "second")).toCompletableFuture().get(3, TimeUnit.SECONDS);
            });
            var outcomes = List.of(first.get(4, TimeUnit.SECONDS).kind(), second.get(4, TimeUnit.SECONDS).kind());
            assertEquals(1, outcomes.stream().filter(kind -> kind == DeliveryEvidence.Kind.WRITTEN).count());
            assertEquals(1, outcomes.stream().filter(kind -> kind == DeliveryEvidence.Kind.REFUSED).count());
            assertEquals(2, io.writeCount(), "one session/new plus exactly one prompt");
            assertEquals("session/prompt", io.awaitWritten(2).path("method").asString());
        }
    }

    @Test void aBlockedPromptWriteDoesNotAdmitAnotherPromptOrRetireItsCard() throws Exception {
        var signals = new CopyOnWriteArrayList<DriverSignal>();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signals::add)) {
            open(io, driver);
            io.answerInsideWrite(() -> {
                entered.countDown();
                awaitRelease(release);
            });
            try {
                var first = driver.submit(new TurnIntent(SESSION, "first")).toCompletableFuture();
                assertTrue(entered.await(3, TimeUnit.SECONDS), "the real writer reached the flush barrier");
                assertFalse(first.isDone(), "the first write has not returned");
                driver.receive(permission(0));
                JsonNode original = latestReference(signals);
                assertEquals(DeliveryEvidence.Kind.REFUSED,
                    driver.submit(new TurnIntent(SESSION, "second")).toCompletableFuture().get(2, TimeUnit.SECONDS).kind());
                var answer = driver.answer(original, JSON.readTree("{\"optionId\":\"allow-once\"}"))
                    .toCompletableFuture();
                // Do not query FakeIo's synchronized line buffer while its flush is deliberately blocked.
                io.answerInsideWrite(() -> {});
                release.countDown();
                assertEquals(DeliveryEvidence.Kind.WRITTEN, first.get(3, TimeUnit.SECONDS).kind());
                assertEquals(DeliveryEvidence.Kind.WRITTEN, answer.get(3, TimeUnit.SECONDS).kind());
                assertEquals(3, io.writeCount(), "new, first prompt, original card answer; no second prompt");
                assertEquals(0, io.awaitWritten(3).path("id").asInt());
            } finally {
                io.answerInsideWrite(() -> {});
                release.countDown();
            }
        }
    }

    @Test void aTerminalBlockedBeforeCleanupCannotReleaseThePromptSlot() throws Exception {
        var signals = new CopyOnWriteArrayList<DriverSignal>();
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signals::add)) {
            open(io, driver);
            assertEquals(DeliveryEvidence.Kind.WRITTEN,
                driver.submit(new TurnIntent(SESSION, "first")).toCompletableFuture().get(3, TimeUnit.SECONDS).kind());
            JsonNode prompt = io.awaitWritten(2);
            Object monitor = pendingMonitor(driver);
            var delivered = new CompletableFuture<Void>();
            Thread response = Thread.ofPlatform().daemon(true).unstarted(() -> {
                try {
                    driver.receive(result(prompt, "end_turn"));
                    delivered.complete(null);
                } catch (Throwable failure) {
                    delivered.completeExceptionally(failure);
                }
            });
            try {
                synchronized (monitor) {
                    response.start();
                    awaitBlockedOn(response, monitor);
                    assertFalse(delivered.isDone());
                    assertEquals(DeliveryEvidence.Kind.REFUSED,
                        driver.submit(new TurnIntent(SESSION, "too early")).toCompletableFuture()
                            .get(2, TimeUnit.SECONDS).kind(),
                        "a terminal waiting to clear its cards must not have released its slot");
                    assertEquals(2, io.writeCount(), "the blocked terminal admitted no new prompt");
                }
                delivered.get(3, TimeUnit.SECONDS);
            } finally {
                response.join(3000);
                assertFalse(response.isAlive(), "the terminal thread must be released by this test");
            }
        }
    }

    @Test void terminalPublicationFinishesBeforeReuseAndOldResultsCannotRetireANewCard() throws Exception {
        var signals = new CopyOnWriteArrayList<DriverSignal>();
        var publishing = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signal -> {
            signals.add(signal);
            if (signal instanceof DriverSignal.Signal event && event.signal().type() == AgentSignalType.TURN_COMPLETED) {
                publishing.countDown();
                awaitRelease(release);
            }
        })) {
            open(io, driver);
            driver.submit(new TurnIntent(SESSION, "first")).toCompletableFuture().get(3, TimeUnit.SECONDS);
            JsonNode firstPrompt = io.awaitWritten(2);
            var delivered = new CompletableFuture<Void>();
            Thread response = Thread.ofPlatform().daemon(true).start(() -> {
                try {
                    driver.receive(result(firstPrompt, "end_turn"));
                    delivered.complete(null);
                } catch (Throwable failure) {
                    delivered.completeExceptionally(failure);
                }
            });
            try {
                assertTrue(publishing.await(3, TimeUnit.SECONDS), "the real terminal sink is now blocked");
                assertEquals(DeliveryEvidence.Kind.REFUSED,
                    driver.submit(new TurnIntent(SESSION, "too early")).toCompletableFuture().get(2, TimeUnit.SECONDS).kind());
                assertEquals(2, io.writeCount());
                release.countDown();
                delivered.get(3, TimeUnit.SECONDS);
                assertEquals(DeliveryEvidence.Kind.WRITTEN,
                    driver.submit(new TurnIntent(SESSION, "next")).toCompletableFuture().get(3, TimeUnit.SECONDS).kind());
                driver.receive(permission(0));
                JsonNode nextCard = latestReference(signals);
                driver.receive(result(firstPrompt, "cancelled"));
                assertEquals(DeliveryEvidence.Kind.WRITTEN,
                    driver.answer(nextCard, JSON.readTree("{\"optionId\":\"allow-once\"}"))
                        .toCompletableFuture().get(3, TimeUnit.SECONDS).kind());
                assertEquals(4, io.writeCount(), "new, first prompt, next prompt and next card answer");
            } finally {
                release.countDown();
                response.join(3000);
                assertFalse(response.isAlive());
            }
        }
    }

    @Test void anUnknownPromptWriteDoesNotMakeTheSessionReusable() throws Exception {
        var signals = new CopyOnWriteArrayList<DriverSignal>();
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signals::add)) {
            open(io, driver);
            io.armFailure("synthetic uncertain flush");
            assertEquals(DeliveryEvidence.Kind.UNKNOWN,
                driver.submit(new TurnIntent(SESSION, "first")).toCompletableFuture().get(3, TimeUnit.SECONDS).kind());
            int attempted = io.writeCount();
            assertEquals(DeliveryEvidence.Kind.REFUSED,
                driver.submit(new TurnIntent(SESSION, "retry")).toCompletableFuture().get(3, TimeUnit.SECONDS).kind());
            assertEquals(attempted, io.writeCount());
            assertTrue(signals.stream().noneMatch(signal -> signal instanceof DriverSignal.Signal event
                && event.signal().type() == AgentSignalType.TURN_STARTED));
        }
    }

    @Test void aRealCancelledResultSettlesItsOwnerAfterPermissionGenerationChanges() throws Exception {
        var signals = new CopyOnWriteArrayList<DriverSignal>();
        try (var io = FakeIo.empty(); var driver = new DshDriver(io, signals::add)) {
            open(io, driver);
            driver.submit(new TurnIntent(SESSION, "first")).toCompletableFuture().get(3, TimeUnit.SECONDS);
            JsonNode firstPrompt = io.awaitWritten(2);
            assertTrue(driver.interrupt().toCompletableFuture().get(3, TimeUnit.SECONDS).requested());
            assertEquals(DeliveryEvidence.Kind.REFUSED,
                driver.submit(new TurnIntent(SESSION, "before result")).toCompletableFuture().get(3, TimeUnit.SECONDS).kind());
            driver.receive(result(firstPrompt, "cancelled"));
            assertTrue(signals.stream().anyMatch(signal -> signal instanceof DriverSignal.Signal event
                && event.signal().type() == AgentSignalType.TURN_INTERRUPTED));
            assertEquals(DeliveryEvidence.Kind.WRITTEN,
                driver.submit(new TurnIntent(SESSION, "next")).toCompletableFuture().get(3, TimeUnit.SECONDS).kind());
            driver.receive(permission(0));
            assertEquals(DeliveryEvidence.Kind.WRITTEN,
                driver.answer(latestReference(signals), JSON.readTree("{\"optionId\":\"allow-once\"}"))
                    .toCompletableFuture().get(3, TimeUnit.SECONDS).kind());
        }
    }

    private static void open(FakeIo io, DshDriver driver) throws Exception {
        var opened = driver.openSession(SessionRequest.fresh("D:/synthetic-owner"));
        JsonNode request = io.awaitWritten(1);
        var receipt = JSON.createObjectNode().put("sessionId", SESSION);
        receipt.putArray("configOptions");
        driver.receive(JSON.createObjectNode().put("jsonrpc", "2.0").set("id", request.path("id"))
            .set("result", receipt).toString());
        assertEquals(SESSION, opened.toCompletableFuture().get(3, TimeUnit.SECONDS).nativeSessionId());
    }

    private static String result(JsonNode request, String reason) {
        return JSON.createObjectNode().put("jsonrpc", "2.0").set("id", request.path("id"))
            .set("result", JSON.createObjectNode().put("stopReason", reason)).toString();
    }

    private static String permission(int id) {
        return """
            {"jsonrpc":"2.0","id":%d,"method":"session/request_permission","params":{"sessionId":"%s",
            "toolCall":{"toolCallId":"synthetic-owned-tool"},"options":[
            {"optionId":"allow-once","name":"Allow once","kind":"allow_once"},
            {"optionId":"reject-once","name":"Reject once","kind":"reject_once"}]}}
            """.formatted(id, SESSION).replace("\n", " ");
    }

    private static JsonNode latestReference(List<DriverSignal> signals) {
        return signals.stream().filter(signal -> signal instanceof DriverSignal.Signal event
                && event.signal().type() == AgentSignalType.DECISION_REQUEST)
            .map(signal -> ((DriverSignal.Signal) signal).signal().payload().path("nativeRef"))
            .reduce((first, last) -> last).orElseThrow(() -> new AssertionError("No real decision was published"));
    }

    private static Object pendingMonitor(DshDriver driver) throws Exception {
        var field = DshDriver.class.getDeclaredField("pendingPermissions");
        field.setAccessible(true);
        return field.get(driver);
    }

    private static void awaitBlockedOn(Thread thread, Object monitor) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        var threads = ManagementFactory.getThreadMXBean();
        while (System.nanoTime() < deadline) {
            var info = threads.getThreadInfo(thread.threadId());
            if (info != null && info.getThreadState() == Thread.State.BLOCKED && info.getLockInfo() != null
                    && info.getLockInfo().getIdentityHashCode() == System.identityHashCode(monitor)
                    && info.getLockOwnerId() == Thread.currentThread().threadId()) return;
            Thread.onSpinWait();
        }
        fail("The actual terminal thread did not reach the held pending monitor");
    }

    private static void awaitRelease(CountDownLatch latch) {
        try {
            if (!latch.await(8, TimeUnit.SECONDS)) throw new AssertionError("test barrier was not released");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("test barrier interrupted", interrupted);
        }
    }
}
