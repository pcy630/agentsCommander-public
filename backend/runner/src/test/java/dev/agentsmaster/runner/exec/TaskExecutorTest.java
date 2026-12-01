package dev.agentsmaster.runner.exec;

import dev.agentsmaster.adapter_api.RawAgentEvent;
import dev.agentsmaster.adapter_api.EofState;
import dev.agentsmaster.domain.RunEndReason;
import dev.agentsmaster.persistence.RunJournal;
import dev.agentsmaster.persistence.TaskRunRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The shared pipeline (T1.6) end to end, without a database or a provider.
 *
 * <p>What is asserted is what the SOP's acceptance asks for: a ten-megabyte text burst must not cost the
 * terminal or the decision, a normal turn must report no loss at all, and a write that cannot be
 * committed must be recorded as missing text while the turn's own outcome is still written.
 */
class TaskExecutorTest {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private static final UUID RUN=UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final Duration SHORT=Duration.ofMillis(200);

    // ---- fixtures -------------------------------------------------------------------------------

    private static RawAgentEvent delta(String message,String text){
        return frame("delta",JSON.createObjectNode().put("messageId",message).put("text",text));
    }
    private static RawAgentEvent bulk(String text){
        return frame("item/completed",JSON.createObjectNode().put("text",text));
    }
    private static RawAgentEvent decision(String id){
        return frame("request",JSON.createObjectNode().put("id",id));
    }
    private static RawAgentEvent terminal(){
        return frame("turn/completed",JSON.createObjectNode().put("status","completed"));
    }
    private static RawAgentEvent closed(EofState eof){
        return frame("runtime.closed",JSON.createObjectNode().put("eofState",eof.name()));
    }
    private static RawAgentEvent frame(String type,tools.jackson.databind.node.ObjectNode payload){
        return new RawAgentEvent(UUID.randomUUID(),1,"native","turn",type,Instant.parse("2026-10-21T03:00:00Z"),payload);
    }

    /** A provider-shaped policy: only protocol knowledge, no scheduling or storage. */
    private static class FakePolicy implements TaskExecutor.Policy {
        @Override public boolean accept(RawAgentEvent frame){return true;}
        @Override public boolean terminal(RawAgentEvent frame){return frame.sourceType().equals("turn/completed");}
        @Override public boolean endOfStream(RawAgentEvent frame){return frame.sourceType().equals("runtime.closed");}
        @Override public boolean decision(RawAgentEvent frame){return frame.sourceType().equals("request")&&frame.payload().has("id");}
        @Override public RawAgentEvent merge(RawAgentEvent tail,RawAgentEvent incoming){
            if(!tail.sourceType().equals("delta")||!incoming.sourceType().equals("delta"))return null;
            if(!Objects.equals(tail.payload().path("messageId").asString(null),incoming.payload().path("messageId").asString(null)))return null;
            var payload=(tools.jackson.databind.node.ObjectNode)tail.payload().deepCopy();
            payload.put("text",tail.payload().path("text").asString("")+incoming.payload().path("text").asString(""));
            return new RawAgentEvent(tail.runtimeId(),tail.epoch(),tail.nativeSessionId(),tail.nativeTurnId(),
                tail.sourceType(),tail.occurredAt(),payload);
        }
        @Override public Optional<RunJournal.EventDraft> normalize(RawAgentEvent frame){
            if(frame.sourceType().equals("delta"))
                return Optional.of(new RunJournal.EventDraft(UUID.randomUUID(),"output.delta",frame.occurredAt(),
                    JSON.createObjectNode().put("text",frame.payload().path("text").asString(""))));
            if(frame.sourceType().equals("item/completed"))
                return Optional.of(new RunJournal.EventDraft(UUID.randomUUID(),"output.delta",frame.occurredAt(),
                    JSON.createObjectNode().put("text",frame.payload().path("text").asString(""))));
            if(frame.sourceType().equals("turn/completed"))
                return Optional.of(new RunJournal.EventDraft(UUID.randomUUID(),"task.state",frame.occurredAt(),
                    JSON.createObjectNode().put("state","SUCCEEDED")));
            return Optional.empty();
        }
        @Override public Optional<RunEndReason> endReason(RawAgentEvent frame){return Optional.of(RunEndReason.COMPLETED);}
        @Override public String nativeOutcome(RawAgentEvent frame){return "SUCCEEDED";}
        @Override public EofState eofState(RawAgentEvent frame){return EofState.parse(frame.payload().path("eofState").asString(null));}
    }

    /** Records the two writes the pipeline is allowed to make. */
    private static final class FakePort implements TaskExecutor.RunPort {
        final List<TaskRunRepository.OutputIntegrity> integrity=new ArrayList<>();
        final List<RunEndReason> reasons=new ArrayList<>();
        final List<String> outcomes=new ArrayList<>();
        final List<RawAgentEvent> decisions=new ArrayList<>();
        final AtomicInteger terminations=new AtomicInteger();
        volatile boolean active=true;
        volatile boolean activeFailure;
        volatile RuntimeException settleFailure;
        volatile Error settleError;
        volatile Runnable beforeSettle=()->{};
        volatile boolean settleWins=true;
        volatile TaskExecutor.RunPort.PersistedEnd persistedEnd;
        volatile boolean nativeTerminalObserved;
        @Override public boolean active(){
            if(activeFailure)throw new IllegalStateException("active read failed");
            return active;
        }
        @Override public Optional<TaskExecutor.RunPort.PersistedEnd> persistedEnd(){
            return Optional.ofNullable(persistedEnd);
        }
        @Override public synchronized void onDecision(RawAgentEvent frame){decisions.add(frame);}
        @Override public synchronized OptionalLong settle(RunEndReason reason,String outcome,
                                                          TaskRunRepository.OutputIntegrity value){
            beforeSettle.run();
            if(settleError!=null)throw settleError;
            if(settleFailure!=null)throw settleFailure;
            reasons.add(reason);outcomes.add(outcome);integrity.add(value);
            return settleWins?OptionalLong.of(1):OptionalLong.empty();
        }
        @Override public synchronized OptionalLong settle(RunEndReason reason,String outcome,
                TaskRunRepository.OutputIntegrity value,boolean observed){
            nativeTerminalObserved=observed;
            return settle(reason,outcome,value);
        }
        @Override public void terminate(){terminations.incrementAndGet();}
        synchronized TaskRunRepository.OutputIntegrity lastIntegrity(){return integrity.isEmpty()?null:integrity.getLast();}
        synchronized RunEndReason lastReason(){return reasons.isEmpty()?null:reasons.getLast();}
        synchronized String lastOutcome(){return outcomes.isEmpty()?null:outcomes.getLast();}
    }

    /** The sink runs on the executor's virtual thread, so a latch wait cannot surface a checked exception. */
    private static void awaitGate(CountDownLatch gate){
        try{ assertTrue(gate.await(10,TimeUnit.SECONDS),"test released the writer"); }
        catch(InterruptedException interrupted){ Thread.currentThread().interrupt(); throw new IllegalStateException(interrupted); }
    }

    private static boolean settled(TaskExecutor executor) throws Exception {
        return executor.settled().toCompletableFuture().get(10,TimeUnit.SECONDS);
    }

    // ---- tests ----------------------------------------------------------------------------------

    @Test void dispatcherFailureIsUsedWhenNoNativeTerminalArrived() throws Exception {
        var port=new FakePort();
        var executor=new TaskExecutor(RUN,new FakePolicy(),port,batch->batch.size(),Clock.systemUTC(),
            NativeFrameQueue.MAX_UNWRITTEN_BYTES,SHORT,Duration.ofMillis(200));
        executor.start();
        executor.accept(delta("m1","hello"));
        executor.closeWith(RunEndReason.FAILED,"handshake_failed");

        assertFalse(settled(executor),"no clean EOF, so the output is not complete");
        assertEquals(RunEndReason.FAILED,port.lastReason(),
            "the dispatcher's known failure replaces the executor's generic UNKNOWN");
        assertEquals("handshake_failed",port.lastOutcome());
        assertFalse(port.nativeTerminalObserved);
        assertNotNull(port.lastIntegrity(),"the executor still owns the observed output facts");
    }

    @Test void nativeTerminalWinsOverDispatcherFailure() throws Exception {
        var port=new FakePort();
        var executor=new TaskExecutor(RUN,new FakePolicy(),port,batch->batch.size(),Clock.systemUTC(),
            NativeFrameQueue.MAX_UNWRITTEN_BYTES,SHORT,Duration.ofMillis(200));
        executor.start();
        executor.accept(terminal());
        executor.closeWith(RunEndReason.FAILED,"handshake_failed");

        // The settlement may legitimately report incomplete output: this test is about the reason and
        // the native candidate, not about inventing a CLEAN/complete verdict for a fast close.
        assertDoesNotThrow(()->settled(executor));
        assertEquals(RunEndReason.COMPLETED,port.lastReason(),
            "a real native terminal is never replaced by the dispatcher's candidate");
        assertEquals("SUCCEEDED",port.lastOutcome());
        assertNotNull(port.lastIntegrity(),"the executor's observed output facts are kept as they are");
    }

    @Test void realUnknownTerminalIsNotReplacedByDispatcherFailure() throws Exception {
        var port=new FakePort();
        var policy=new FakePolicy(){
            @Override public Optional<RunEndReason> endReason(RawAgentEvent frame){
                return Optional.of(RunEndReason.UNKNOWN);
            }
            @Override public String nativeOutcome(RawAgentEvent frame){return null;}
        };
        var executor=new TaskExecutor(RUN,policy,port,batch->batch.size(),Clock.systemUTC(),
            NativeFrameQueue.MAX_UNWRITTEN_BYTES,SHORT,Duration.ofMillis(200));
        executor.start();
        executor.accept(terminal());
        executor.closeWith(RunEndReason.FAILED,"handshake_failed");

        assertDoesNotThrow(()->settled(executor));
        assertEquals(RunEndReason.UNKNOWN,port.lastReason(),
            "a received terminal is a native fact even when the protocol states UNKNOWN and no detail");
        assertNull(port.lastOutcome());
        assertTrue(port.nativeTerminalObserved, "an UNKNOWN terminal still carries native provenance");
    }

    @Test void dispatcherFailureIsCarriedBySettlementFailed() throws Exception {
        var port=new FakePort();
        port.settleFailure=new IllegalStateException("database is down");
        var executor=new TaskExecutor(RUN,new FakePolicy(),port,batch->batch.size(),Clock.systemUTC(),
            NativeFrameQueue.MAX_UNWRITTEN_BYTES,SHORT,Duration.ofMillis(200));
        executor.start();
        executor.accept(delta("m1","hello"));
        executor.closeWith(RunEndReason.FAILED,"handshake_failed");

        var thrown=assertThrows(ExecutionException.class,
            ()->executor.settled().toCompletableFuture().get(10,TimeUnit.SECONDS));
        var failed=assertInstanceOf(SettlementFailed.class,thrown.getCause());
        assertEquals(RunEndReason.FAILED,failed.intent().reason(),
            "a failed write must carry the dispatcher's reason, not re-derive UNKNOWN");
        assertEquals("handshake_failed",failed.intent().nativeOutcome());
        assertNotNull(failed.intent().output());
    }

    @Test void unexpectedErrorDuringSettlementCompletesFutureWithObservedNativeAndOutput() {
        var port=new FakePort();
        port.settleError=new AssertionError("uncertain database result");
        var executor=new TaskExecutor(RUN,new FakePolicy(),port,batch->batch.size(),Clock.systemUTC(),
            NativeFrameQueue.MAX_UNWRITTEN_BYTES,SHORT,Duration.ofMillis(200));
        executor.accept(terminal());
        executor.start();
        executor.close();
        var thrown=assertThrows(ExecutionException.class,
            ()->executor.settled().toCompletableFuture().get(1,TimeUnit.SECONDS));
        var failed=assertInstanceOf(SettlementFailed.class,thrown.getCause());
        assertEquals(RunEndReason.COMPLETED,failed.intent().reason());
        assertEquals("SUCCEEDED",failed.intent().nativeOutcome());
        assertTrue(failed.intent().nativeTerminalObserved());
        assertNotNull(failed.intent().output());
    }

    @Test void unexpectedErrorWritingObservedTerminalKeepsNativeOutcomeAndMarksOutputIncomplete() {
        var port=new FakePort();
        var executor=new TaskExecutor(RUN,new FakePolicy(),port,batch->{throw new AssertionError("write interrupted");},
            Clock.systemUTC(),NativeFrameQueue.MAX_UNWRITTEN_BYTES,SHORT,Duration.ofMillis(200));
        executor.accept(terminal());
        executor.start();
        var thrown=assertThrows(ExecutionException.class,
            ()->executor.settled().toCompletableFuture().get(1,TimeUnit.SECONDS));
        var failed=assertInstanceOf(SettlementFailed.class,thrown.getCause());
        assertTrue(failed.intent().nativeTerminalObserved());
        assertEquals(RunEndReason.COMPLETED,failed.intent().reason());
        assertTrue(failed.intent().output().truncated());
        assertFalse(failed.intent().output().complete());
        assertTrue(port.reasons.isEmpty(), "an unexpected Error is handed to cleanup, not committed as success");
    }

    @Test void unexpectedErrorWritingWithoutNativeTerminalKeepsOutputLoss() {
        var port=new FakePort();
        var executor=new TaskExecutor(RUN,new FakePolicy(),port,batch->{throw new AssertionError("write interrupted");},
            Clock.systemUTC(),NativeFrameQueue.MAX_UNWRITTEN_BYTES,SHORT,Duration.ofMillis(200));
        executor.accept(delta("m1","output"));
        executor.start();
        var thrown=assertThrows(ExecutionException.class,
            ()->executor.settled().toCompletableFuture().get(1,TimeUnit.SECONDS));
        var failed=assertInstanceOf(SettlementFailed.class,thrown.getCause());
        assertFalse(failed.intent().nativeTerminalObserved());
        assertEquals(RunEndReason.OUTPUT_LOST,failed.intent().reason());
        assertTrue(failed.intent().output().truncated());
    }

    @Test void aShortTurnWritesEveryEventAndReportsNoLoss() throws Exception {
        var port=new FakePort();
        var written=new AtomicInteger();
        var executor=new TaskExecutor(RUN,new FakePolicy(),port,batch->{written.addAndGet(batch.size());return batch.size();},
            Clock.systemUTC());
        // Everything this turn produces is queued before the writer runs: the merge under test is the
        // queue's own rule, not a race with the writer's first poll. Starting first made the assertion a
        // coin flip on a loaded machine, where the writer drained the first delta before the second arrived.
        executor.accept(delta("m1","hello "));
        executor.accept(delta("m1","world"));
        executor.accept(terminal());
        executor.accept(closed(EofState.CLEAN));
        executor.start();
        assertTrue(settled(executor),"a clean turn settles as complete");
        var counters=executor.counters();
        assertEquals(0,counters.dropped());
        assertEquals(0,counters.timedOut());
        assertEquals(1,counters.merged(),"the two chunks were merged into one frame");
        assertEquals(2,written.get(),"the merged delta and the terminal event were written; a close is not an event");
        assertEquals(RunEndReason.COMPLETED,port.lastReason());
        assertEquals("SUCCEEDED",port.outcomes.getLast());
        var integrity=port.lastIntegrity();
        assertTrue(integrity.complete(),"no gate, no drop and a clean EOF is a complete output");
        assertFalse(integrity.truncated());
        assertEquals(0,integrity.droppedFrames());
    }

    @Test void aTenMegabyteTextFloodKeepsTheTerminalAndMarksTheOutputIncomplete() throws Exception {
        var port=new FakePort();
        var gate=new CountDownLatch(1);
        var entering=new CountDownLatch(1);
        var written=new AtomicInteger();
        var executor=new TaskExecutor(RUN,new FakePolicy(),port,batch->{
            entering.countDown();
            awaitGate(gate);
            written.addAndGet(batch.size());
            return batch.size();
        },Clock.systemUTC());
        executor.start();
        String chunk="x".repeat(29_000);
        // The flood must beat the 10 MiB budget *plus* the 64-frame batch the writer may already hold,
        // otherwise whether the gate trips depends on how fast the executor pulled its first batch.
        for(int i=0;i<600;i++)executor.accept(bulk(chunk));
        assertTrue(entering.await(5,TimeUnit.SECONDS),"the writer is blocked, so the flood accumulates in the queue");
        executor.accept(decision("req-1"));
        executor.accept(terminal());
        executor.accept(closed(EofState.CLEAN));
        gate.countDown();
        assertFalse(settled(executor),"ten megabytes of text is a gap, never a complete output");
        var counters=executor.counters();
        assertTrue(counters.dropped()>0,"the bytes past the budget are counted as loss");
        assertEquals(0,counters.timedOut(),"the byte gate is not the time gate");
        var integrity=port.lastIntegrity();
        assertTrue(integrity.truncated(),"the queue gate truncates the output");
        assertTrue(integrity.droppedFrames()>0);
        assertFalse(integrity.complete());
        assertEquals(RunEndReason.COMPLETED,port.lastReason(),"the native terminal still decides the outcome");
        assertEquals(1,port.decisions.size(),"the decision survived the flood");
        assertTrue(written.get()>0);
    }

    /**
     * A terminal write slower than the grace must not cost the EOF: the close frame was already handed
     * over, so it is read before the grace can decide the stream never closed. A 100 ms grace against a
     * write held for 300 ms is the same ordering the slow database exposes.
     */
    @Test void aCloseThatArrivedBeforeTheGraceIsStillRead() throws Exception {
        var port=new FakePort();
        var terminalWriteStarted=new CountDownLatch(1);
        var releaseWrite=new CountDownLatch(1);
        var executor=new TaskExecutor(RUN,new FakePolicy(),port,batch->{
            if(batch.stream().anyMatch(draft -> "task.state".equals(draft.type()))){
                terminalWriteStarted.countDown();
                awaitGate(releaseWrite);
            }
            return batch.size();
        },Clock.systemUTC(),NativeFrameQueue.MAX_UNWRITTEN_BYTES,SHORT,Duration.ofMillis(100));
        executor.start();
        executor.accept(delta("m1","hello"));
        executor.accept(terminal());
        executor.accept(closed(EofState.CLEAN));
        assertTrue(terminalWriteStarted.await(5,TimeUnit.SECONDS),"the terminal write is in flight");
        Thread.sleep(300);
        releaseWrite.countDown();

        assertTrue(settled(executor),"the turn settles normally");
        var integrity=port.lastIntegrity();
        assertEquals(EofState.CLEAN,integrity.eof(),
            "a close handed over before the grace is a fact about the stream, not an unobserved EOF");
        assertTrue(integrity.complete());
    }

    @Test void aGateWithoutATerminalEndsAsInterruptedAndAsksForTheProcessGroupToStop() throws Exception {
        var port=new FakePort();
        var gate=new CountDownLatch(1);
        var entering=new CountDownLatch(1);
        var executor=new TaskExecutor(RUN,new FakePolicy(),port,batch->{
            entering.countDown();
            awaitGate(gate);
            return batch.size();
        },Clock.systemUTC(),64*1024,SHORT,Duration.ofMillis(100));
        executor.start();
        String chunk="x".repeat(20_000);
        for(int i=0;i<10;i++)executor.accept(bulk(chunk));
        assertTrue(entering.await(5,TimeUnit.SECONDS));
        gate.countDown();
        assertFalse(settled(executor));
        assertEquals(RunEndReason.INTERRUPTED,port.lastReason(),"a turn stopped by a gate has no known outcome");
        assertEquals(1,port.terminations.get(),"the executor asks the driver to stop the process group");
        assertTrue(port.lastIntegrity().truncated());
    }

    @Test void aTerminalWithoutACloseIsCompleteEvenThoughTheEofStaysUnknown() throws Exception {
        var port=new FakePort();
        var executor=new TaskExecutor(RUN,new FakePolicy(),port,batch->batch.size(),Clock.systemUTC(),
            NativeFrameQueue.MAX_UNWRITTEN_BYTES,SHORT,Duration.ofMillis(200));
        executor.start();
        executor.accept(delta("m1","done"));
        executor.accept(terminal());
        assertTrue(settled(executor),"a finished turn is complete even when the session CLI stays alive");
        assertEquals(RunEndReason.COMPLETED,port.lastReason());
        var integrity=port.lastIntegrity();
        assertEquals(EofState.UNKNOWN,integrity.eof(),"nobody observed the end, so it is neither clean nor truncated");
        assertFalse(integrity.truncated(),"a terminal ends the turn; a missing close loses no text");
        assertTrue(integrity.complete());
    }

    @Test void aCloseThatNeverObservedTheEofDoesNotTruncateAFinishedTurn() throws Exception {
        var port=new FakePort();
        var executor=new TaskExecutor(RUN,new FakePolicy(),port,batch->batch.size(),Clock.systemUTC());
        executor.start();
        executor.accept(delta("m1","done"));
        executor.accept(terminal());
        // A driver shutting the workbench's own pipe publishes no clean EOF; it may say so explicitly.
        executor.accept(closed(EofState.UNKNOWN));
        assertTrue(settled(executor),"UNKNOWN is an unobserved EOF, not a broken stream");
        var integrity=port.lastIntegrity();
        assertEquals(EofState.UNKNOWN,integrity.eof());
        assertFalse(integrity.truncated());
        assertTrue(integrity.complete());
    }

    @Test void aNonCleanEofIsRecordedAsAGapSource() throws Exception {
        var port=new FakePort();
        var executor=new TaskExecutor(RUN,new FakePolicy(),port,batch->batch.size(),Clock.systemUTC());
        executor.start();
        executor.accept(delta("m1","partial"));
        executor.accept(terminal());
        executor.accept(closed(EofState.TRUNCATED));
        assertFalse(settled(executor));
        var integrity=port.lastIntegrity();
        assertEquals(EofState.TRUNCATED, integrity.eof(), "a broken stream is stored as the fact it was");
        assertFalse(integrity.complete());
    }

    @Test void anUnwritableBodyWithoutATerminalIsLostText() throws Exception {
        var port=new FakePort();
        var executor=new TaskExecutor(RUN,new FakePolicy(),port,batch->{throw new IllegalStateException("database is down");},
            Clock.systemUTC(),NativeFrameQueue.MAX_UNWRITTEN_BYTES,SHORT,Duration.ofSeconds(1));
        executor.start();
        executor.accept(delta("m1","never stored"));
        assertFalse(settled(executor));
        assertEquals(RunEndReason.OUTPUT_LOST,port.lastReason(),"missing text without a native terminal is OUTPUT_LOST");
        var integrity=port.lastIntegrity();
        assertTrue(integrity.truncated());
        assertFalse(integrity.complete());
    }

    @Test void terminalEventWriteFailureKeepsNativeOutcome() throws Exception {
        var port=new FakePort();
        var executor=new TaskExecutor(RUN,new FakePolicy(),port,batch->{
            if(batch.stream().anyMatch(draft->draft.type().equals("task.state")))
                throw new IllegalStateException("terminal event could not be written");
            return batch.size();
        },Clock.systemUTC(),NativeFrameQueue.MAX_UNWRITTEN_BYTES,SHORT,Duration.ofMillis(200));
        executor.start();
        executor.accept(delta("m1","text"));
        executor.accept(terminal());
        executor.accept(closed(EofState.CLEAN));
        assertFalse(settled(executor),"the terminal event was not persisted, so the output is incomplete");
        assertEquals(RunEndReason.COMPLETED,port.lastReason(),
            "a failed terminal-event write must not replace the received native outcome");
        assertEquals("SUCCEEDED",port.outcomes.getLast());
        assertTrue(port.lastIntegrity().truncated());
        assertFalse(port.lastIntegrity().complete());
    }

    @Test void postTerminalActiveReadFailureKeepsNativeOutcome() throws Exception {
        var port=new FakePort();
        var executor=new TaskExecutor(RUN,new FakePolicy(),port,batch->{
            if(batch.stream().anyMatch(draft->draft.type().equals("task.state")))port.activeFailure=true;
            return batch.size();
        },Clock.systemUTC());
        executor.start();
        executor.accept(delta("m1","text"));
        executor.accept(terminal());
        executor.accept(closed(EofState.CLEAN));
        assertFalse(settled(executor));
        assertEquals(RunEndReason.COMPLETED,port.lastReason(),
            "a later active() failure must not overwrite a terminal that was already received");
        assertEquals("SUCCEEDED",port.outcomes.getLast());
        assertTrue(port.lastIntegrity().truncated());
    }

    @Test void closeWithQueuedTerminalKeepsNativeOutcome() throws Exception {
        var port=new FakePort();
        var entered=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        var executor=new TaskExecutor(RUN,new FakePolicy(),port,batch->{
            entered.countDown();
            awaitUninterruptibly(release);
            return batch.size();
        },Clock.systemUTC());
        try{
            executor.start();
            executor.accept(delta("m1","text"));
            executor.accept(terminal());
            executor.accept(closed(EofState.CLEAN));
            assertTrue(entered.await(10,TimeUnit.SECONDS),"the body write is blocked");
            executor.close();
        }finally{
            release.countDown();
            executor.close();
        }
        assertFalse(settled(executor));
        assertEquals(RunEndReason.COMPLETED,port.lastReason(),
            "a terminal captured on receive survives close while its body is still blocked");
        assertEquals("SUCCEEDED",port.outcomes.getLast());
        assertFalse(port.lastIntegrity().complete());
    }

    @Test void stoppingWithQueuedTerminalCarriesIntent() throws Exception {
        var port=new FakePort();
        var entered=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        var executor=new TaskExecutor(RUN,new FakePolicy(),port,batch->{
            entered.countDown();
            awaitUninterruptibly(release);
            return batch.size();
        },Clock.systemUTC());
        try{
            try{
                executor.start();
                executor.accept(delta("m1","text"));
                executor.accept(terminal());
                executor.accept(closed(EofState.CLEAN));
                assertTrue(entered.await(10,TimeUnit.SECONDS),"the body write is blocked");
                port.persistedEnd=new TaskExecutor.RunPort.PersistedEnd(TaskRunRepository.STOPPING,false,false);
                port.active=false;
            }finally{
                release.countDown();
            }
            var thrown=assertThrows(ExecutionException.class,
                ()->executor.settled().toCompletableFuture().get(10,TimeUnit.SECONDS),
                "STOPPING is not a persisted terminal");
            var failed=assertInstanceOf(SettlementFailed.class,thrown.getCause());
            assertEquals(RunEndReason.COMPLETED,failed.intent().reason(),
                "the received terminal survives the failed persisted-end proof");
            assertEquals("SUCCEEDED",failed.intent().nativeOutcome());
            assertTrue(failed.intent().nativeTerminalObserved());
            assertFalse(failed.intent().output().complete());
        }finally{
            release.countDown();
            executor.close();
        }
    }

    @Test void aRunSettledElsewhereCompletesFromThePersistedTerminal() throws Exception {
        var port=new FakePort();
        port.active=false;
        port.persistedEnd=new TaskExecutor.RunPort.PersistedEnd(TaskRunRepository.ENDED,true,true);
        var executor=new TaskExecutor(RUN,new FakePolicy(),port,batch->batch.size(),Clock.systemUTC());
        executor.start();
        executor.accept(delta("m1","late"));
        assertTrue(settled(executor),"a persisted terminal is proof the ending exists");
        assertTrue(port.integrity.isEmpty(),"a run that was cancelled elsewhere keeps its own verdict");
        assertTrue(port.reasons.isEmpty(),"and its own end reason");
    }

    @Test void abandonedStoppingRunCompletesExceptionally() {
        var port=new FakePort();
        port.active=false;
        port.persistedEnd=new TaskExecutor.RunPort.PersistedEnd(TaskRunRepository.STOPPING,false,false);
        var executor=new TaskExecutor(RUN,new FakePolicy(),port,batch->batch.size(),Clock.systemUTC());
        executor.start();
        executor.accept(delta("m1","late"));

        var thrown=assertThrows(ExecutionException.class,
            ()->executor.settled().toCompletableFuture().get(10,TimeUnit.SECONDS),
            "STOPPING is not a terminal and must not be reported as a normal completion");
        var failed=assertInstanceOf(SettlementFailed.class,thrown.getCause());
        assertEquals(RunEndReason.UNKNOWN,failed.intent().reason());
        assertFalse(failed.intent().nativeTerminalObserved());
        assertNotNull(failed.intent().output());
    }

    @Test void settleWithoutPersistedTerminalCompletesExceptionally() {
        var port=new FakePort();
        port.settleWins=false;
        var executor=new TaskExecutor(RUN,new FakePolicy(),port,batch->batch.size(),Clock.systemUTC());
        executor.start();
        executor.accept(delta("m1","text"));
        executor.accept(terminal());
        executor.accept(closed(EofState.CLEAN));

        var thrown=assertThrows(ExecutionException.class,
            ()->executor.settled().toCompletableFuture().get(10,TimeUnit.SECONDS),
            "an empty compare-and-set without a persisted terminal is not a completion");
        var failed=assertInstanceOf(SettlementFailed.class,thrown.getCause());
        assertEquals(RunEndReason.COMPLETED,failed.intent().reason());
        assertEquals("SUCCEEDED",failed.intent().nativeOutcome());
        assertTrue(failed.intent().output().complete());
    }

    @Test void settleFailureCompletesExceptionally() {
        var port=new FakePort();
        port.settleFailure=new IllegalStateException("database is down");
        var executor=new TaskExecutor(RUN,new FakePolicy(),port,batch->batch.size(),Clock.systemUTC());
        executor.start();
        executor.accept(delta("m1","text"));
        executor.accept(terminal());
        executor.accept(closed(EofState.CLEAN));

        var thrown=assertThrows(ExecutionException.class,
            ()->executor.settled().toCompletableFuture().get(10,TimeUnit.SECONDS),
            "a failed terminal transaction must never look like a successful settlement");
        var failed=assertInstanceOf(SettlementFailed.class,thrown.getCause());
        assertEquals(RunEndReason.COMPLETED,failed.intent().reason());
        assertEquals("SUCCEEDED",failed.intent().nativeOutcome());
        assertTrue(failed.intent().output().complete());
        assertTrue(failed.intent().output().eof().clean());
    }

    @Test void closeDuringSettlementDoesNotCompleteEarly() throws Exception {
        var port=new FakePort();
        var entered=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        port.beforeSettle=()->{entered.countDown();awaitUninterruptibly(release);};
        var executor=new TaskExecutor(RUN,new FakePolicy(),port,batch->batch.size(),Clock.systemUTC());
        try{
            executor.start();
            executor.accept(delta("m1","text"));
            executor.accept(terminal());
            executor.accept(closed(EofState.CLEAN));
            assertTrue(entered.await(10,TimeUnit.SECONDS),"the executor reached settlement");
            executor.close();
            try{
                assertFalse(executor.settled().toCompletableFuture().isDone(),
                    "close must not report a verdict while the terminal transaction is still running");
            }finally{
                release.countDown();
            }
            assertTrue(executor.settled().toCompletableFuture().get(10,TimeUnit.SECONDS));
        }finally{
            release.countDown();
            executor.close();
        }
    }

    /**
     * GATE-01 pairing: 400 frames at the IT's payload size, with the writer already holding a full
     * batch, stay below the 10 MiB queue budget. No frame is refused, so the large output is complete.
     * The old IT used the same 400 frames but could not control how many the writer had taken; this
     * pair states the legal no-drop schedule instead of claiming every large flood is a gap.
     */
    private static void aFourHundredFrameFloodWithAFullFirstBatchIsComplete(int firstBatch) throws Exception {
        var port=new FakePort();
        var gate=new CountDownLatch(1);
        var entering=new CountDownLatch(1);
        var seen=new AtomicInteger(-1);
        var executor=new TaskExecutor(RUN,new FakePolicy(),port,batch->{
            seen.compareAndSet(-1,batch.size());
            entering.countDown();
            awaitGate(gate);
            return batch.size();
        },Clock.systemUTC());
        String chunk="x".repeat(29_000);
        try{
            // Frames accepted before start are already queued for the executor's first poll.
            for(int i=0;i<firstBatch;i++)executor.accept(bulk(chunk));
            executor.start();
            assertTrue(entering.await(5,TimeUnit.SECONDS),"the writer is blocked on the first batch");
            assertEquals(firstBatch,seen.get(),"the controlled first batch is exactly what the writer holds");
            for(int i=firstBatch;i<400;i++)executor.accept(bulk(chunk));
            assertEquals(0,executor.counters().dropped(),
                "400 frames with "+firstBatch+" already in the writer fit the queue budget");
            executor.accept(terminal());
            executor.accept(closed(EofState.CLEAN));
            gate.countDown();
            assertTrue(settled(executor),"no refused frame means the output is complete");
            var integrity=port.lastIntegrity();
            assertTrue(integrity.complete());
            assertFalse(integrity.truncated());
            assertEquals(0,integrity.droppedFrames());
            assertEquals(RunEndReason.COMPLETED,port.lastReason());
        }finally{
            gate.countDown();
            executor.close();
        }
    }

    @Test void fourHundredFramesWithAThirtyNineFrameFirstBatchAreStillComplete() throws Exception {
        aFourHundredFrameFloodWithAFullFirstBatchIsComplete(39);
    }

    @Test void fourHundredFramesWithASixtyFourFrameFirstBatchAreStillComplete() throws Exception {
        aFourHundredFrameFloodWithAFullFirstBatchIsComplete(64);
    }

    /** A blocking database call is not cancelled by the interrupt close() sends to the reader. */
    private static void awaitUninterruptibly(CountDownLatch latch){
        boolean interrupted=false;
        while(true){
            try{latch.await();break;}
            catch(InterruptedException stop){interrupted=true;}
        }
        if(interrupted)Thread.currentThread().interrupt();
    }

}
