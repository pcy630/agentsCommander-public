package dev.agentsmaster.adapter_dsh;

import static org.junit.jupiter.api.Assertions.*;

import dev.agentsmaster.adapter_api.AgentSignalType;
import dev.agentsmaster.adapter_api.driver.DeliveryEvidence;
import dev.agentsmaster.adapter_api.driver.DriverSignal;
import dev.agentsmaster.adapter_api.driver.InterruptResult;
import dev.agentsmaster.adapter_api.driver.SessionRequest;
import dev.agentsmaster.adapter_api.driver.TurnIntent;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The actual sink can pause or reenter; no protocol algorithm or driver state is replaced. */
@Timeout(12)
class DshPermissionPublicationTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String SESSION = "synthetic-publication-session";
    private static final JsonNode ALLOW = JSON.readTree("{\"optionId\":\"allow-once\"}");

    @Test void aNativeTerminalFollowsTheAdmittedDecisionHandoff() throws Exception {
        try (var h = new H()) {
            h.openAndTurn();
            h.blockDecision();
            h.receivePermissionAsync();
            h.awaitEntered();
            h.terminal("end_turn");
            assertFalse(h.has(AgentSignalType.TURN_COMPLETED), "terminal must follow the outstanding handoff");
            assertEquals(DeliveryEvidence.Kind.REFUSED, await(h.driver.submit(new TurnIntent(SESSION, "too soon"))).kind());
            h.releaseDecision();
            h.joinReceiver();
            assertEquals(List.of("TURN_STARTED", "DECISION_REQUEST", "TURN_COMPLETED"), h.types());
            h.assertOldRefRefused();
            h.assertNextTurnAndSameWireIdWork();
        }
    }

    @Test void cancelCompletionFollowsTheDecisionButTheCallDoesNotWaitOnTheSink() throws Exception {
        try (var h = new H()) {
            h.openAndTurn();
            h.blockDecision();
            h.receivePermissionAsync();
            h.awaitEntered();
            CompletionStage<InterruptResult> cancelled = h.driver.interrupt();
            assertEquals("session/cancel", h.io.awaitWritten(3).path("method").asString());
            assertFalse(cancelled.toCompletableFuture().isDone(), "written cancel must not overtake a claimed decision handoff");
            synchronized (h.monitor()) { assertTrue(((Map<?, ?>) h.monitor()).isEmpty()); }
            h.assertOldRefRefused();
            assertEquals(DeliveryEvidence.Kind.REFUSED, await(h.driver.submit(new TurnIntent(SESSION, "cancel is not terminal"))).kind());
            h.releaseDecision();
            h.joinReceiver();
            assertTrue(await(cancelled).requested());
            assertEquals(List.of("TURN_STARTED", "DECISION_REQUEST"), h.types());
        }
    }

    @Test void aCancelledTerminalCannotReleaseAnUnfinishedDecisionHandoff() throws Exception {
        try (var h = new H()) {
            h.openAndTurn();
            h.blockDecision();
            h.receivePermissionAsync();
            h.awaitEntered();
            var cancelled = h.driver.interrupt();
            h.io.awaitWritten(3);
            h.terminal("cancelled");
            assertFalse(h.has(AgentSignalType.TURN_INTERRUPTED), "cancelled result is ordered after the handoff");
            assertEquals(DeliveryEvidence.Kind.REFUSED, await(h.driver.submit(new TurnIntent(SESSION, "too soon"))).kind());
            h.releaseDecision();
            h.joinReceiver();
            assertTrue(await(cancelled).requested());
            assertEquals(List.of("TURN_STARTED", "DECISION_REQUEST", "TURN_INTERRUPTED"), h.types());
            h.assertOldRefRefused();
            h.assertNextTurnAndSameWireIdWork();
        }
    }

    @Test void aReentrantSinkCanRequestCancelWithoutHoldingOrWaitingOnThePendingMonitor() throws Exception {
        try (var h = new H()) {
            h.openAndTurn();
            var cancelled = new AtomicReference<CompletionStage<InterruptResult>>();
            var reentered = new AtomicBoolean();
            h.beforeDelivery = signal -> {
                if (!decision(signal)) return;
                try { assertFalse(Thread.holdsLock(h.monitor()), "arbitrary sink must run outside pending monitor"); }
                catch (ReflectiveOperationException failure) { throw new AssertionError(failure); }
                cancelled.set(h.driver.interrupt()); // Returns a stage; the driver never waits for its own callback.
                reentered.set(true);
            };
            h.driver.receive(permission());
            assertTrue(reentered.get());
            assertTrue(await(cancelled.get()).requested());
            assertEquals(List.of("TURN_STARTED", "DECISION_REQUEST"), h.types());
            h.terminal("cancelled");
            assertTrue(h.has(AgentSignalType.TURN_INTERRUPTED));
        }
    }

    @Test void aThrowingSinkDoesNotLeaveAPublicationOrPromptPermanentlyOwned() throws Exception {
        try (var h = new H()) {
            h.openAndTurn();
            h.beforeDelivery = signal -> { if (decision(signal)) throw new IllegalStateException("synthetic sink failure"); };
            h.driver.receive(permission());
            assertTrue(await(h.driver.interrupt()).requested());
            h.terminal("cancelled");
            assertTrue(h.has(AgentSignalType.TURN_INTERRUPTED));
            h.beforeDelivery = signal -> {};
            h.assertNextTurnAndSameWireIdWork();
        }
    }

    @Test void eofEndsControlWaitersImmediatelyButItsSignalFollowsTheDecisionHandoff() throws Exception {
        try (var h = new H()) {
            h.openAndTurn();
            h.blockDecision();
            h.receivePermissionAsync();
            h.awaitEntered();
            var nativeClose = h.driver.prepareClose();
            h.io.awaitWritten(3);
            h.io.endStdout();
            assertThrows(ExecutionException.class, () -> await(nativeClose));
            assertFalse(h.signals.stream().anyMatch(DriverSignal.Closed.class::isInstance), "Closed must not overtake the handoff");
            h.assertOldRefRefused();
            assertEquals(DeliveryEvidence.Kind.UNKNOWN, await(h.driver.submit(new TurnIntent(SESSION, "after EOF"))).kind());
            h.releaseDecision();
            h.joinReceiver();
            assertEquals(List.of("TURN_STARTED", "DECISION_REQUEST", "CLOSED"), h.types());
        }
    }

    @Test void anAdmittedNativeTerminalIsNotLostWhenEofArrivesDuringTheHandoff() throws Exception {
        try (var h = new H()) {
            h.openAndTurn();
            h.blockDecision();
            h.receivePermissionAsync();
            h.awaitEntered();
            h.terminal("end_turn");
            var nativeClose = h.driver.prepareClose();
            h.io.awaitWritten(3);
            h.io.endStdout();
            assertThrows(ExecutionException.class, () -> await(nativeClose));
            assertFalse(h.has(AgentSignalType.TURN_COMPLETED), "native terminal waits for the admitted decision");
            h.releaseDecision();
            h.joinReceiver();
            assertEquals(List.of("TURN_STARTED", "DECISION_REQUEST", "TURN_COMPLETED", "CLOSED"), h.types());
            assertEquals(DeliveryEvidence.Kind.UNKNOWN, await(h.driver.submit(new TurnIntent(SESSION, "after EOF"))).kind());
        }
    }

    private static boolean decision(DriverSignal signal) {
        return signal instanceof DriverSignal.Signal s && s.signal().type() == AgentSignalType.DECISION_REQUEST;
    }

    private static <T> T await(CompletionStage<T> stage) throws Exception {
        return stage.toCompletableFuture().get(3, TimeUnit.SECONDS);
    }

    private static String permission() {
        return """
            {"jsonrpc":"2.0","id":7,"method":"session/request_permission","params":{
            "sessionId":"synthetic-publication-session","toolCall":{"toolCallId":"synthetic-tool"},
            "options":[{"optionId":"allow-once","name":"Allow","kind":"allow_once"},
            {"optionId":"reject-once","name":"Reject","kind":"reject_once"}]}}
            """.replace("\n", " ");
    }

    private static final class H implements AutoCloseable {
        final FakeIo io = FakeIo.empty();
        final List<DriverSignal> signals = new CopyOnWriteArrayList<>();
        final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        volatile Consumer<DriverSignal> beforeDelivery = signal -> {};
        volatile JsonNode oldRef;
        final DshDriver driver = new DshDriver(io, signal -> { beforeDelivery.accept(signal); signals.add(signal); });
        final CompletableFuture<Void> receiverFinished = new CompletableFuture<>();
        Thread receiver;
        JsonNode prompt;

        void openAndTurn() throws Exception {
            var opened = driver.openSession(SessionRequest.fresh("D:/synthetic-publication"));
            var request = io.awaitWritten(1);
            var receipt = JSON.createObjectNode().put("sessionId", SESSION);
            receipt.putArray("configOptions");
            driver.receive(JSON.createObjectNode().put("jsonrpc", "2.0").set("id", request.path("id")).set("result", receipt).toString());
            await(opened);
            assertEquals(DeliveryEvidence.Kind.WRITTEN, await(driver.submit(new TurnIntent(SESSION, "first"))).kind());
            prompt = io.awaitWritten(2);
        }

        void blockDecision() {
            beforeDelivery = signal -> {
                if (!decision(signal)) return;
                oldRef = ((DriverSignal.Signal) signal).signal().payload().path("nativeRef").deepCopy();
                entered.countDown();
                try { assertTrue(release.await(8, TimeUnit.SECONDS), "test must release its sink barrier"); }
                catch (InterruptedException failure) { Thread.currentThread().interrupt(); throw new AssertionError(failure); }
            };
        }

        void receivePermissionAsync() {
            receiver = Thread.ofPlatform().daemon(true).name("dsh-permission-publication-test").start(() -> {
                try { driver.receive(permission()); receiverFinished.complete(null); }
                catch (Throwable failure) { receiverFinished.completeExceptionally(failure); }
            });
        }

        void awaitEntered() throws Exception { assertTrue(entered.await(3, TimeUnit.SECONDS)); }
        void releaseDecision() { release.countDown(); }
        void joinReceiver() throws Exception { await(receiverFinished); receiver.join(3000); assertFalse(receiver.isAlive()); }
        void terminal(String reason) { driver.receive(JSON.createObjectNode().put("jsonrpc", "2.0")
            .set("id", prompt.path("id")).set("result", JSON.createObjectNode().put("stopReason", reason)).toString()); }
        boolean has(AgentSignalType type) { return signals.stream().anyMatch(s -> s instanceof DriverSignal.Signal a && a.signal().type() == type); }
        List<String> types() { return signals.stream().map(s -> s instanceof DriverSignal.Signal a ? a.signal().type().name() : "CLOSED").toList(); }
        Object monitor() throws ReflectiveOperationException {
            var field = DshDriver.class.getDeclaredField("pendingPermissions"); field.setAccessible(true); return field.get(driver);
        }

        void assertOldRefRefused() throws Exception {
            int before = io.writeCount();
            assertTrue(oldRef != null && oldRef.isObject());
            assertThrows(ExecutionException.class, () -> await(driver.answer(oldRef, ALLOW)));
            assertThrows(ExecutionException.class, () -> await(driver.reject(oldRef, "-32601", "synthetic old")));
            assertEquals(before, io.writeCount(), "dead ref must write neither allow nor reject");
        }

        void assertNextTurnAndSameWireIdWork() throws Exception {
            beforeDelivery = signal -> {};
            assertEquals(DeliveryEvidence.Kind.WRITTEN, await(driver.submit(new TurnIntent(SESSION, "next"))).kind());
            driver.receive(permission());
            var fresh = signals.stream().filter(DshPermissionPublicationTest::decision)
                .map(s -> ((DriverSignal.Signal) s).signal().payload().path("nativeRef")).reduce((a, b) -> b).orElseThrow();
            if (oldRef != null) assertNotEquals(oldRef, fresh);
            assertEquals(DeliveryEvidence.Kind.WRITTEN, await(driver.answer(fresh, ALLOW)).kind());
            assertTrue(io.lastWritten().path("id").isIntegralNumber());
            assertEquals(7, io.lastWritten().path("id").asInt());
        }

        @Override public void close() throws Exception {
            release.countDown();
            if (receiver != null) { receiver.join(4000); assertFalse(receiver.isAlive(), "test receiver leaked"); }
            driver.close();
            io.close();
        }
    }
}
