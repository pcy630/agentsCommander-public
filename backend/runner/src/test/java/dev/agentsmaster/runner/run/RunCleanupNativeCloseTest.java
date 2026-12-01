package dev.agentsmaster.runner.run;

import static org.junit.jupiter.api.Assertions.*;

import dev.agentsmaster.adapter_api.driver.*;
import dev.agentsmaster.domain.RunEndReason;
import dev.agentsmaster.persistence.TaskRunRepository;
import dev.agentsmaster.runner.exec.SettlementIntent;
import dev.agentsmaster.runtime.process.*;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import tools.jackson.databind.JsonNode;

/** Real six-argument cleanup and gate; driver, supervisor and durable facts are controlled fixtures. */
@Timeout(15)
class RunCleanupNativeCloseTest {
    private static final UUID RUN = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa");
    private static final UUID PROJECT = UUID.fromString("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb");
    private static final UUID CONVERSATION = UUID.fromString("cccccccc-cccc-4ccc-8ccc-cccccccccccc");
    private static final SettlementIntent INTENT = new SettlementIntent(RunEndReason.COMPLETED, "synthetic", null);

    private static final class Driver implements AgentDriver {
        final CompletableFuture<Void> stage = new CompletableFuture<>();
        final AtomicInteger calls = new AtomicInteger();
        final CountDownLatch entered = new CountDownLatch(1);
        final List<String> events;
        volatile Runnable onPrepare = () -> {};
        Driver(List<String> events) { this.events = events; }
        @Override public CompletionStage<Void> prepareClose() {
            calls.incrementAndGet();
            events.add("close-call");
            entered.countDown();
            onPrepare.run();
            return stage;
        }
        @Override public CompletionStage<DriverHandshake> initialize() { throw new UnsupportedOperationException(); }
        @Override public CompletionStage<DriverSession> openSession(SessionRequest request) { throw new UnsupportedOperationException(); }
        @Override public CompletionStage<DeliveryEvidence> submit(TurnIntent intent) { throw new UnsupportedOperationException(); }
        @Override public CompletionStage<DeliveryEvidence> answer(JsonNode ref, JsonNode answer) { throw new UnsupportedOperationException(); }
        @Override public CompletionStage<Void> reject(JsonNode ref, String code, String detail) { throw new UnsupportedOperationException(); }
        @Override public CompletionStage<InterruptResult> interrupt() { throw new UnsupportedOperationException(); }
        @Override public void close() {}
    }

    private static final class Store implements RunCleanupService.Store {
        final List<String> events;
        volatile boolean terminal, stopped, hideStopped;
        volatile int records, settles;
        Store(List<String> events) { this.events = events; }
        @Override public Optional<TaskRunRepository.TaskRun> find(UUID run) {
            events.add("find:" + terminal + ":" + (stopped && !hideStopped));
            return Optional.of(new TaskRunRepository.TaskRun(run, PROJECT, CONVERSATION, 1, "idem", "do", null,
                terminal ? TaskRunRepository.ENDED : TaskRunRepository.STOPPING,
                terminal ? RunEndReason.COMPLETED : null, null, "synthetic", 0,
                TaskRunRepository.OutputIntegrity.CLEAN, Instant.now(), null,
                stopped && !hideStopped ? Instant.now() : null, terminal ? Instant.now() : null));
        }
        @Override public boolean recordStopped(UUID run) {
            events.add("record-stop"); records++; stopped = true; return true;
        }
        @Override public OptionalLong settle(UUID run, SettlementIntent intent) {
            events.add("settle"); settles++; terminal = true; return OptionalLong.of(1);
        }
    }

    private static final class Supervisor implements ProcessSupervisor {
        final List<String> events;
        final AtomicInteger stops = new AtomicInteger(), releases = new AtomicInteger();
        final CountDownLatch stopEntered = new CountDownLatch(1);
        volatile StopOutcome outcome = StopOutcome.stopped(StopOutcome.Method.TERMINATE);
        Supervisor(List<String> events) { this.events = events; }
        @Override public RunHandle launch(String id, LaunchSpec spec) { throw new UnsupportedOperationException(); }
        @Override public StopOutcome stop(String id) {
            events.add("stop"); stops.incrementAndGet(); stopEntered.countDown(); return outcome;
        }
        @Override public EndFacts endFacts(String id) { return EndFacts.unknown(); }
        @Override public void release(String id) { events.add("release"); releases.incrementAndGet(); }
    }

    private static final class Fixture {
        final List<String> events = new CopyOnWriteArrayList<>();
        final Store store = new Store(events);
        final Supervisor supervisor = new Supervisor(events);
        final Driver driver = new Driver(events);
        final AtomicReference<AgentDriver> current = new AtomicReference<>(driver);
        final AtomicInteger lookups = new AtomicInteger();
        final RunCleanupService service = new RunCleanupService(store, supervisor, new RunControlGate(), () -> {},
            id -> true, id -> { lookups.incrementAndGet(); return Optional.ofNullable(current.get()); });
        void register() { service.register(RUN, INTENT, RunCleanupService.ProcessKnowledge.MUST_PROVE_STOP); }
        void completeClose() { events.add("close-complete"); driver.stage.complete(null); }
    }

    private static Thread start(Fixture fixture, String name, AtomicReference<Throwable> error) {
        return Thread.ofPlatform().name(name).start(() -> {
            try { fixture.service.retryNow(RUN); }
            catch (Throwable failed) { error.compareAndSet(null, failed); }
        });
    }
    private static void join(Thread thread) throws InterruptedException {
        thread.join(4_000);
        assertFalse(thread.isAlive(), "owned test thread was not released");
    }
    private static void returnedBeforeClose(Thread thread) throws InterruptedException {
        thread.join(2_000);
        assertFalse(thread.isAlive(), "a duplicate void retry must return to the existing cleanup owner");
    }
    private static void noEarlyWork(Fixture fixture) {
        assertEquals(0, fixture.supervisor.stops.get(), "a duplicate retry cannot stop before the owner finishes close");
        assertEquals(1, fixture.lookups.get(), "a duplicate retry cannot start a competing driver lookup");
        assertEquals(1, fixture.driver.calls.get());
        assertFalse(fixture.driver.stage.isDone());
    }
    private static void ordered(List<String> events) {
        int close = events.indexOf("close-complete"), stop = events.indexOf("stop");
        int record = events.indexOf("record-stop"), settle = events.indexOf("settle");
        int read = events.indexOf("find:true:true"), release = events.indexOf("release");
        assertTrue(close >= 0 && close < stop && stop < record && record < settle && settle < read && read < release,
            "close/stop/facts/readback/release order: " + events);
    }

    @Test void concurrentRetriesCoalesceBeforeStop() throws Exception {
        Fixture fixture = new Fixture(); fixture.register();
        AtomicReference<Throwable> error = new AtomicReference<>();
        Thread first = null, second = null;
        try {
            first = start(fixture, "native-first", error);
            assertTrue(fixture.driver.entered.await(2, TimeUnit.SECONDS));
            second = start(fixture, "native-second", error);
            returnedBeforeClose(second);
            noEarlyWork(fixture);
            fixture.completeClose(); join(first);
            assertNull(error.get()); ordered(fixture.events);
            assertEquals(1, fixture.supervisor.stops.get());
            assertFalse(fixture.service.isPending(RUN));
        } finally {
            fixture.completeClose();
            if (first != null) join(first);
            if (second != null) join(second);
        }
    }

    @Test void exceptionalCloseFallsBackToSupervisor() {
        Fixture fixture = new Fixture(); fixture.register();
        fixture.driver.stage.completeExceptionally(new IllegalStateException("synthetic"));
        fixture.supervisor.outcome = StopOutcome.unconfirmed("synthetic");
        fixture.service.retryNow(RUN);
        assertTrue(fixture.service.isPending(RUN));
        assertEquals(0, fixture.supervisor.releases.get());
        fixture.supervisor.outcome = StopOutcome.stopped(StopOutcome.Method.TERMINATE);
        fixture.service.retryNow(RUN);
        assertEquals(2, fixture.driver.calls.get(), "an unsuccessful pass must release its local attempt claim");
        assertEquals(2, fixture.supervisor.stops.get());
        assertEquals(1, fixture.supervisor.releases.get());
        assertFalse(fixture.service.isPending(RUN));
    }

    @Test void neverStageUsesRealFiveSecondBudgetAndDoesNotCancelSharedFuture() throws Exception {
        Fixture fixture = new Fixture(); fixture.register();
        AtomicReference<Throwable> error = new AtomicReference<>(); Thread thread = null;
        long begin = System.nanoTime();
        try {
            thread = start(fixture, "native-timeout", error);
            assertTrue(fixture.driver.entered.await(2, TimeUnit.SECONDS));
            assertEquals(0, fixture.supervisor.stops.get());
            assertTrue(fixture.supervisor.stopEntered.await(8, TimeUnit.SECONDS), "supervisor fallback missing");
            long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin);
            assertTrue(elapsed >= 4_700 && elapsed < 8_000, "observed ms=" + elapsed);
            join(thread);
            assertFalse(fixture.driver.stage.isCancelled());
            assertFalse(fixture.driver.stage.isDone());
            assertEquals(1, fixture.supervisor.releases.get());
            assertNull(error.get());
            System.out.println("actual_timeout_ms=" + elapsed);
        } finally { fixture.completeClose(); if (thread != null) join(thread); }
    }

    @Test void driverCanAppearAfterAnUnconfirmedStop() {
        Fixture fixture = new Fixture(); fixture.current.set(null);
        fixture.supervisor.outcome = StopOutcome.unconfirmed("synthetic");
        fixture.register(); fixture.service.retryNow(RUN);
        assertTrue(fixture.service.isPending(RUN));
        assertEquals(0, fixture.driver.calls.get());
        assertEquals(0, fixture.store.records);
        assertEquals(0, fixture.supervisor.releases.get());
        fixture.current.set(fixture.driver); fixture.completeClose();
        fixture.supervisor.outcome = StopOutcome.stopped(StopOutcome.Method.TERMINATE);
        fixture.service.retryNow(RUN);
        assertEquals(1, fixture.driver.calls.get());
        assertEquals(2, fixture.supervisor.stops.get());
        assertFalse(fixture.service.isPending(RUN));
    }

    @Test void closeDoesNotProveStopAndReleaseRequiresReadback() {
        Fixture fixture = new Fixture(); fixture.register(); fixture.completeClose();
        fixture.supervisor.outcome = StopOutcome.unconfirmed("synthetic");
        fixture.service.retryNow(RUN);
        assertEquals(0, fixture.store.records); assertEquals(0, fixture.store.settles);
        assertEquals(0, fixture.supervisor.releases.get()); assertTrue(fixture.service.isPending(RUN));
        fixture.supervisor.outcome = StopOutcome.stopped(StopOutcome.Method.TERMINATE);
        fixture.store.hideStopped = true; fixture.service.retryNow(RUN);
        assertTrue(fixture.store.stopped); assertTrue(fixture.store.terminal);
        assertTrue(fixture.service.isPending(RUN)); assertEquals(0, fixture.supervisor.releases.get());
        fixture.store.hideStopped = false; fixture.service.retryNow(RUN);
        assertFalse(fixture.service.isPending(RUN)); assertEquals(1, fixture.supervisor.releases.get());
    }

    @Test void inFlightCloseStillBlocksRetryWhenLookupBecomesEmpty() throws Exception {
        Fixture fixture = new Fixture(); fixture.register();
        fixture.supervisor.outcome = StopOutcome.unconfirmed("synthetic");
        AtomicReference<Throwable> error = new AtomicReference<>(); Thread first = null, second = null;
        try {
            first = start(fixture, "native-bound", error);
            assertTrue(fixture.driver.entered.await(2, TimeUnit.SECONDS));
            fixture.current.set(null);
            second = start(fixture, "native-missing", error);
            returnedBeforeClose(second); noEarlyWork(fixture);
        } finally {
            fixture.completeClose();
            if (first != null) join(first);
            if (second != null) join(second);
        }
        assertNull(error.get()); assertTrue(fixture.service.isPending(RUN));
        assertEquals(0, fixture.supervisor.releases.get());
    }

    @Test void reentrantRetryDoesNotWaitForItsOwnClose() throws Exception {
        Fixture fixture = new Fixture(); fixture.register();
        CountDownLatch reentered = new CountDownLatch(1);
        fixture.driver.onPrepare = () -> { fixture.service.retryNow(RUN); reentered.countDown(); };
        AtomicReference<Throwable> error = new AtomicReference<>(); Thread thread = null;
        try {
            thread = start(fixture, "native-reentrant", error);
            assertTrue(reentered.await(2, TimeUnit.SECONDS), "a reentrant retry waited for its own close dependency");
            noEarlyWork(fixture);
            fixture.completeClose(); join(thread);
            assertNull(error.get()); ordered(fixture.events);
            assertEquals(1, fixture.supervisor.stops.get());
            assertFalse(fixture.service.isPending(RUN));
        } finally { fixture.completeClose(); if (thread != null) join(thread); }
    }
}
