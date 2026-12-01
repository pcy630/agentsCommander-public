package dev.agentsmaster.domain;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import static org.junit.jupiter.api.Assertions.*;

class TaskStateMachineTest {
    private static final UUID TASK = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private final TaskStateMachine machine = new TaskStateMachine();
    private Transition decide(TaskState state, SignalType type) { return machine.decide(new TaskSnapshot(TASK,state,7,3),new TaskSignal(type,3,null)); }
    @Test void terminalStateRejectsLateRunningSignal() { assertThrows(IllegalStateException.class, () -> decide(TaskState.SUCCEEDED,SignalType.DISPATCH_ACK)); }
    @Test void dispatchLossRequiresReconciliation() { assertEquals(new Transition(TaskState.RECONCILING,true,"task.reconciling"),decide(TaskState.DISPATCHING,SignalType.LOST)); }
    @Test void waitingRetainsExecutionLease() { assertEquals(new Transition(TaskState.WAITING_USER,true,"task.waiting_user"),decide(TaskState.RUNNING,SignalType.WAIT)); }
    @ParameterizedTest @EnumSource(value=TaskState.class,names={"SUCCEEDED","FAILED","CANCELLED","INTERRUPTED"})
    void everyTerminalStateRejectsEverySignal(TaskState state) { for (SignalType type: SignalType.values()) assertThrows(IllegalStateException.class, () -> decide(state,type)); }
    @ParameterizedTest @EnumSource(TaskState.class)
    void staleOrUnboundEpochNeverChangesState(TaskState state) { for(long epoch:new long[]{2,4}) assertThrows(IllegalStateException.class, () -> machine.decide(new TaskSnapshot(TASK,state,7,3),new TaskSignal(SignalType.COMPLETE,epoch,null))); }
    @Test void normalExecutionAcquiresAndReleasesLease() {
        assertEquals(new Transition(TaskState.DISPATCHING,true,"task.dispatching"),decide(TaskState.QUEUED,SignalType.BEGIN_DISPATCH));
        assertEquals(new Transition(TaskState.RUNNING,true,"task.running"),decide(TaskState.DISPATCHING,SignalType.DISPATCH_ACK));
        assertEquals(new Transition(TaskState.RUNNING,true,"task.running"),decide(TaskState.WAITING_USER,SignalType.RESUME));
        assertEquals(new Transition(TaskState.SUCCEEDED,false,"task.succeeded"),decide(TaskState.RUNNING,SignalType.COMPLETE));
    }
    @Test void queuedCancellationNeedsNoProcessStop() { assertEquals(new Transition(TaskState.CANCELLED,false,"task.cancelled"),decide(TaskState.QUEUED,SignalType.CANCEL_REQUEST)); }
    @ParameterizedTest @EnumSource(value=TaskState.class,names={"DISPATCHING","RUNNING","WAITING_USER","RECONCILING"})
    void activeCancellationRetainsLeaseUntilStopConfirmed(TaskState state) { assertEquals(new Transition(TaskState.CANCELLING,true,"task.cancelling"),decide(state,SignalType.CANCEL_REQUEST)); assertEquals(new Transition(TaskState.CANCELLED,false,"task.cancelled"),decide(TaskState.CANCELLING,SignalType.STOP_CONFIRMED)); }
    @Test void repeatedCancellationIsStable() { assertEquals(new Transition(TaskState.CANCELLING,true,"task.cancelling"),decide(TaskState.CANCELLING,SignalType.CANCEL_REQUEST)); }
    @Test void authoritativeNativeCompletionWinsCancellationRace() { assertEquals(TaskState.SUCCEEDED,decide(TaskState.CANCELLING,SignalType.COMPLETE).nextState()); assertEquals(TaskState.FAILED,decide(TaskState.CANCELLING,SignalType.FAIL).nextState()); }
    @ParameterizedTest @EnumSource(value=TaskState.class,names={"DISPATCHING","RUNNING","WAITING_USER","CANCELLING","RECONCILING"})
    void lossRetainsLease(TaskState state) { assertEquals(new Transition(TaskState.RECONCILING,true,"task.reconciling"),decide(state,SignalType.LOST)); }
    @Test void uncertainDispatchCannotBeRequeuedOrRedispatched() { for(SignalType type:new SignalType[]{SignalType.SUBMIT,SignalType.BEGIN_DISPATCH,SignalType.DISPATCH_ACK,SignalType.RESUME}) assertThrows(IllegalStateException.class,()->decide(TaskState.RECONCILING,type)); }
    @Test void reconciliationAcceptsOnlyExplicitTerminalEvidence() {
        assertEquals(TaskState.SUCCEEDED,reconcile("SUCCEEDED").nextState()); assertEquals(TaskState.FAILED,reconcile("FAILED").nextState()); assertEquals(TaskState.INTERRUPTED,reconcile("INTERRUPTED").nextState());
        for(String code:new String[]{null,"UNKNOWN","RUNNING","CANCELLED","succeeded","STOPPED"}) assertThrows(IllegalStateException.class,()->reconcile(code));
        assertFalse(reconcile("INTERRUPTED").retainLease());
    }
    private Transition reconcile(String code) { return machine.decide(new TaskSnapshot(TASK,TaskState.RECONCILING,7,3),new TaskSignal(SignalType.RECONCILED,3,code)); }
    @Test void confirmedStopDuringReconciliationReleasesLeaseAsInterrupted() { assertEquals(new Transition(TaskState.INTERRUPTED,false,"task.interrupted"),decide(TaskState.RECONCILING,SignalType.STOP_CONFIRMED)); }
    @Test void queuedTaskRejectsNativeSignals() { for(SignalType type:new SignalType[]{SignalType.COMPLETE,SignalType.FAIL,SignalType.STOP_CONFIRMED,SignalType.LOST,SignalType.WAIT}) assertThrows(IllegalStateException.class,()->decide(TaskState.QUEUED,type)); }
    @Test void submitPreservesQueuedWithoutLease() { assertEquals(new Transition(TaskState.QUEUED,false,"task.queued"),decide(TaskState.QUEUED,SignalType.SUBMIT)); }
}
