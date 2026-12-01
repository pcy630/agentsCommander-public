package dev.agentsmaster.runner.run;

import static org.junit.jupiter.api.Assertions.*;
import dev.agentsmaster.domain.RunEndReason;
import dev.agentsmaster.adapter_api.driver.*;
import tools.jackson.databind.JsonNode;
import dev.agentsmaster.persistence.TaskRunRepository;
import dev.agentsmaster.runner.exec.SettlementIntent;
import dev.agentsmaster.runtime.process.*;
import java.lang.reflect.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;

/** Candidate-only API tests; real service and controlled facts, no real OS or DB. */
@Timeout(20)
class StopAttemptObserverTest {
    private static final UUID RUN=StopCleanupContractTest.RUN;
    private static final SettlementIntent INTENT=StopCleanupContractTest.INTENT;
    private static void join(Thread t,long ms)throws InterruptedException {t.join(ms);assertFalse(t.isAlive(),"test-owned thread did not terminate");}
    private static CompletableFuture<?> observedAttempt(RunCleanupService cleanup)throws Exception {
        Field f=RunCleanupService.class.getDeclaredField("attemptsInFlight");f.setAccessible(true);Object attempt=((Map<?,?>)f.get(cleanup)).get(RUN);assertNotNull(attempt);
        Method completed=attempt.getClass().getDeclaredMethod("completed");completed.setAccessible(true);return (CompletableFuture<?>)completed.invoke(attempt);
    }
    private static final class BlockingCloseDriver implements AgentDriver {
        final CompletableFuture<Void> closed = new CompletableFuture<>();
        final CountDownLatch entered = new CountDownLatch(1);
        final AtomicInteger calls = new AtomicInteger();
        private final StopCleanupContractTest.Fixture fixture;
        BlockingCloseDriver(StopCleanupContractTest.Fixture fixture) { this.fixture = fixture; }
        @Override public CompletionStage<Void> prepareClose() {
            assertFalse(fixture.gate.heldByCurrentThread(RUN), "native close must be entered outside the run gate");
            calls.incrementAndGet(); fixture.events.add("scanner.close.entered"); entered.countDown(); return closed;
        }
        @Override public CompletionStage<DriverHandshake> initialize() { throw new UnsupportedOperationException(); }
        @Override public CompletionStage<DriverSession> openSession(SessionRequest request) { throw new UnsupportedOperationException(); }
        @Override public CompletionStage<DeliveryEvidence> submit(TurnIntent turn) { throw new UnsupportedOperationException(); }
        @Override public CompletionStage<DeliveryEvidence> answer(JsonNode ref, JsonNode answer) { throw new UnsupportedOperationException(); }
        @Override public CompletionStage<Void> reject(JsonNode ref, String code, String detail) { throw new UnsupportedOperationException(); }
        @Override public CompletionStage<InterruptResult> interrupt() { throw new UnsupportedOperationException(); }
        @Override public void close() { closed.complete(null); }
    }

    private static void runBlockedStop(boolean interrupt) throws Exception {
        var currentDriver = new AtomicReference<AgentDriver>();
        var f = new StopCleanupContractTest.Fixture(id -> Optional.ofNullable(currentDriver.get()));
        f.cleanup.executorStarted(RUN);
        var blocked = new BlockingCloseDriver(f);
        var result = new AtomicReference<RunStopService.Outcome>();
        var failure = new AtomicReference<Throwable>();
        var preserved = new AtomicBoolean();
        Thread stop = StopCleanupContractTest.thread("test-stop", () -> {
            result.set(f.stopService.stop(RUN));
            preserved.set(Thread.currentThread().isInterrupted());
        }, failure);
        Thread scanner = null;
        try {
            assertTrue(f.firstRead.await(3, TimeUnit.SECONDS));
            assertTrue(f.stopped); assertFalse(f.terminal); assertEquals(1, f.stopCount.get());
            f.releaseRead.countDown();
            assertTrue(StopCleanupContractTest.waitingAt(stop, "waitForExecutor", 2500),
                "stop must first wait on the actual report");
            long start = System.nanoTime();
            if (!interrupt) assertFalse(new CountDownLatch(1).await(1200, TimeUnit.MILLISECONDS),
                "spend a measured part of the shared five-second budget");

            currentDriver.set(blocked);
            scanner = StopCleanupContractTest.thread("test-scanner", () -> f.cleanup.retryNow(RUN), failure);
            assertTrue(blocked.entered.await(3, TimeUnit.SECONDS));
            assertTrue(StopCleanupContractTest.waitingAt(scanner, "prepareNativeClose", 1000),
                "the scanner must actually own the pass while awaiting native close");
            var future = observedAttempt(f.cleanup);
            assertFalse(future.isDone()); assertFalse(future.isCancelled());
            assertEquals(1, blocked.calls.get());
            long reportedAt = System.nanoTime();
            f.cleanup.executorCompletedIfLive(RUN, INTENT);
            assertSame(future, observedAttempt(f.cleanup), "report completion must coalesce with the scanner's pass");
            assertTrue(StopCleanupContractTest.waitingAt(stop, "retryNowAndAwait", 2500),
                "stop must wait on the already owned attempt");
            if (interrupt) stop.interrupt();
            join(stop, 7500);
            long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            long remainingWait = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - reportedAt);
            assertNull(failure.get());
            assertEquals(RunStopService.Outcome.UNCONFIRMED, result.get());
            assertFalse(f.terminal); assertTrue(f.stopped); assertTrue(f.cleanup.isPending(RUN));
            assertEquals(0, f.releaseCount.get());
            assertFalse(future.isDone()); assertFalse(future.isCancelled());
            assertFalse(blocked.closed.isDone()); assertFalse(blocked.closed.isCancelled());
            assertTrue(scanner.isAlive());
            if (interrupt) assertTrue(preserved.get(), "interrupted status must remain set");
            else {
                assertFalse(preserved.get());
                assertTrue(elapsed >= 4600 && elapsed < 7000, "5s total report budget: " + elapsed);
                assertTrue(remainingWait >= 2200 && remainingWait < 4600,
                    "observer uses remainder rather than new budget: " + remainingWait);
            }
            blocked.closed.complete(null);
            join(scanner, 4000);
            assertNull(failure.get()); assertTrue(future.isDone()); assertFalse(future.isCancelled());
            assertTrue(f.terminal && f.stopped); assertFalse(f.cleanup.isPending(RUN));
            assertEquals(1, f.stopCount.get()); assertEquals(1, f.releaseCount.get());
            assertEquals(1, blocked.calls.get()); assertFalse(f.supervisorSawGate);
            System.out.println("BUDGET interrupted=" + interrupt + " elapsed_ms=" + elapsed
                + " after_report_ms=" + remainingWait + " outcome=" + result.get()
                + " interrupt_preserved=" + preserved.get() + " pass_cancelled=" + future.isCancelled()
                + " owner=scanner events=" + f.events);
        } finally {
            blocked.close(); f.free(); join(stop, 7500); if (scanner != null) join(scanner, 4000);
        }
    }
    @Test void timeoutIsUnconfirmedAndDoesNotCancelAttempt()throws Exception{runBlockedStop(false);}
    @Test void interruptIsPreservedAndDoesNotCancelAttempt()throws Exception{runBlockedStop(true);}

    @Test void completedButFailedPassDoesNotInventStopped()throws Exception {
        var f=new StopCleanupContractTest.Fixture();f.cleanup.executorStarted(RUN);f.holdCallbackPlan=true;f.failSettlement=true;
        var result=new AtomicReference<RunStopService.Outcome>();var failure=new AtomicReference<Throwable>();
        Thread stop=StopCleanupContractTest.thread("test-stop",()->result.set(f.stopService.stop(RUN)),failure);Thread callback=null;
        try {assertTrue(f.firstRead.await(3,TimeUnit.SECONDS));callback=StopCleanupContractTest.thread("test-executor-report",()->f.cleanup.executorCompletedIfLive(RUN,INTENT),failure);
            assertTrue(f.callbackPlan.await(3,TimeUnit.SECONDS));var future=observedAttempt(f.cleanup);f.releaseRead.countDown();assertTrue(StopCleanupContractTest.waitingAt(stop,"retryNowAndAwait",2500));
            f.releasePlan.countDown();join(callback,4000);join(stop,4000);assertNull(failure.get());assertTrue(future.isDone());assertFalse(future.isCancelled());
            assertEquals(RunStopService.Outcome.UNCONFIRMED,result.get());assertFalse(f.terminal);assertTrue(f.stopped);assertTrue(f.cleanup.isPending(RUN));assertEquals(0,f.releaseCount.get());
            f.failSettlement=false;f.cleanup.retryNow(RUN);assertTrue(f.terminal&&f.stopped);assertEquals(1,f.releaseCount.get());assertEquals(1,f.stopCount.get());
            System.out.println("FAILED_PASS completed=true outcome="+result.get()+" later_retry=confirmed events="+f.events);
        } finally{f.free();join(stop,4000);if(callback!=null)join(callback,4000);}
    }

    @Test void gateHolderWithoutExistingPassDoesNotRunSupervisorInsideGate()throws Exception {
        var f=new StopCleanupContractTest.Fixture();f.stopRequested=true;f.cleanup.register(RUN,INTENT,RunCleanupService.ProcessKnowledge.MUST_PROVE_STOP);
        var failure=new AtomicReference<Throwable>();Thread holder=StopCleanupContractTest.thread("gate-no-owner",()->f.gate.withRun(RUN,()->{f.cleanup.retryNowAndAwait(RUN,Duration.ofSeconds(1));return null;}),failure);
        try {join(holder,4000);assertNull(failure.get());System.out.println("GATE_NO_OWNER supervisor_in_gate="+f.supervisorSawGate+" events="+f.events);
            assertFalse(f.supervisorSawGate,"gate holder must not enter a potentially blocking supervisor stop");
            assertEquals(0,f.stopCount.get(),"no stop while holding the gate");
            assertTrue(f.cleanup.isPending(RUN),"cleanup must remain pending for a later retry");
            assertFalse(f.terminal);assertFalse(f.stopped);assertEquals(0,f.releaseCount.get());
            f.cleanup.retryNow(RUN);
            assertEquals(1,f.stopCount.get());assertFalse(f.supervisorSawGate);
            assertTrue(f.terminal && f.stopped,"both authoritative facts required");
            assertEquals(1,f.releaseCount.get());assertFalse(f.cleanup.isPending(RUN));
            System.out.println("GATE_RETRY stop="+f.stopCount+" terminal="+f.terminal+" stopped="+f.stopped+" release="+f.releaseCount+" pending="+f.cleanup.isPending(RUN)+" events="+f.events);}
        finally{f.free();join(holder,4000);}
    }

    private static final class State { volatile boolean stopped,terminal; }
    @Test void ownerAndGateDoNotSelfWaitAndOtherRunProceeds()throws Exception {
        UUID b=UUID.fromString("00000000-0000-4000-8000-000000000001");
        while(RunControlGate.stripeOf(b)==RunControlGate.stripeOf(RUN))b=new UUID(b.getMostSignificantBits(),b.getLeastSignificantBits()+1);
        final UUID other=b;var states=new ConcurrentHashMap<UUID,State>();states.put(RUN,new State());states.put(other,new State());
        var gate=new RunControlGate();var releaseOwner=new CountDownLatch(1);var stopEntered=new CountDownLatch(1);var ownerReentered=new CountDownLatch(1);var gateReturned=new CountDownLatch(1);var otherReturned=new CountDownLatch(1);
        var failure=new AtomicReference<Throwable>();var callsA=new AtomicInteger();var callsB=new AtomicInteger();var cleanupRef=new AtomicReference<RunCleanupService>();
        RunCleanupService.Store store=new RunCleanupService.Store(){
            public Optional<TaskRunRepository.TaskRun> find(UUID id){State s=states.get(id);return Optional.of(new TaskRunRepository.TaskRun(id,UUID.randomUUID(),UUID.randomUUID(),1,"id","x",null,s.terminal?TaskRunRepository.ENDED:TaskRunRepository.STOPPING,s.terminal?RunEndReason.CANCELLED:null,null,"x",0,TaskRunRepository.OutputIntegrity.CLEAN,Instant.EPOCH,Instant.now(),s.stopped?Instant.now():null,s.terminal?Instant.now():null));}
            public boolean recordStopped(UUID id){states.get(id).stopped=true;return true;}public OptionalLong settle(UUID id,SettlementIntent i){states.get(id).terminal=true;return OptionalLong.of(1);}
        };
        ProcessSupervisor sup=new ProcessSupervisor(){public RunHandle launch(String id,LaunchSpec s){throw new UnsupportedOperationException();}public EndFacts endFacts(String id){return EndFacts.unknown();}public void release(String id){}
            public StopOutcome stop(String raw){UUID id=UUID.fromString(raw);if(id.equals(RUN)){callsA.incrementAndGet();cleanupRef.get().retryNowAndAwait(RUN,Duration.ofSeconds(2));ownerReentered.countDown();stopEntered.countDown();try{if(!releaseOwner.await(6,TimeUnit.SECONDS))throw new AssertionError("owner barrier");}catch(InterruptedException e){Thread.currentThread().interrupt();throw new AssertionError(e);}}else callsB.incrementAndGet();return StopOutcome.stopped(StopOutcome.Method.ALREADY_EXITED);}};
        var cleanup=new RunCleanupService(store,sup,gate);cleanupRef.set(cleanup);cleanup.register(RUN,INTENT,RunCleanupService.ProcessKnowledge.MUST_PROVE_STOP);cleanup.register(other,INTENT,RunCleanupService.ProcessKnowledge.MUST_PROVE_STOP);
        Thread owner=StopCleanupContractTest.thread("owner",()->cleanup.retryNow(RUN),failure);Thread inGate=null,independent=null;
        try {
            assertTrue(stopEntered.await(3,TimeUnit.SECONDS));assertTrue(ownerReentered.await(1,TimeUnit.SECONDS));
            inGate=StopCleanupContractTest.thread("gate",()->gate.withRun(RUN,()->{cleanup.retryNowAndAwait(RUN,Duration.ofSeconds(2));cleanup.retryNow(RUN);gateReturned.countDown();return null;}),failure);
            assertTrue(gateReturned.await(1,TimeUnit.SECONDS),"gate holder and void retry must not wait on owner");
            independent=StopCleanupContractTest.thread("other",()->{cleanup.retryNow(other);otherReturned.countDown();},failure);
            assertTrue(otherReturned.await(2,TimeUnit.SECONDS),"different run must progress");assertTrue(states.get(other).terminal);assertEquals(1,callsA.get());assertEquals(1,callsB.get());assertFalse(states.get(RUN).terminal);
            releaseOwner.countDown();join(owner,4000);assertNull(failure.get());assertTrue(states.get(RUN).terminal);System.out.println("REENTRANCY owner=true gate=true void=true other=true stopA="+callsA+" stopB="+callsB);
        } finally {releaseOwner.countDown();join(owner,4000);if(inGate!=null)join(inGate,4000);if(independent!=null)join(independent,4000);}
    }
}
