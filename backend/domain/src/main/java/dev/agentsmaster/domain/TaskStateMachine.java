package dev.agentsmaster.domain;

import java.util.Locale;
import java.util.Objects;

/** Pure decision logic; repositories own version CAS and atomic event persistence. */
public final class TaskStateMachine {
    public Transition decide(TaskSnapshot current, TaskSignal signal) {
        Objects.requireNonNull(current, "current");
        Objects.requireNonNull(signal, "signal");
        if (current.runtimeEpoch() != signal.runtimeEpoch()) throw new IllegalStateException("Runtime epoch does not match task binding");
        TaskState state = current.state();
        if (terminal(state)) throw new IllegalStateException("Terminal task cannot transition");
        TaskState next = switch (signal.type()) {
            case SUBMIT -> state == TaskState.QUEUED ? TaskState.QUEUED : reject();
            case BEGIN_DISPATCH -> state == TaskState.QUEUED ? TaskState.DISPATCHING : reject();
            case DISPATCH_ACK -> state == TaskState.DISPATCHING ? TaskState.RUNNING : reject();
            case WAIT -> state == TaskState.RUNNING ? TaskState.WAITING_USER : reject();
            case RESUME -> state == TaskState.WAITING_USER ? TaskState.RUNNING : reject();
            case COMPLETE -> active(state) ? TaskState.SUCCEEDED : reject();
            case FAIL -> active(state) ? TaskState.FAILED : reject();
            case CANCEL_REQUEST -> state == TaskState.QUEUED ? TaskState.CANCELLED : TaskState.CANCELLING;
            case STOP_CONFIRMED -> switch (state) {
                case CANCELLING -> TaskState.CANCELLED;
                case RECONCILING -> TaskState.INTERRUPTED;
                default -> reject();
            };
            case LOST -> active(state) ? TaskState.RECONCILING : reject();
            case RECONCILED -> state == TaskState.RECONCILING ? reconciled(signal.detailCode()) : reject();
        };
        return new Transition(next, next != TaskState.QUEUED && !terminal(next), "task." + next.name().toLowerCase(Locale.ROOT));
    }
    private static TaskState reconciled(String code) {
        if (code == null) return reject();
        return switch (code) { case "SUCCEEDED" -> TaskState.SUCCEEDED; case "FAILED" -> TaskState.FAILED; case "INTERRUPTED" -> TaskState.INTERRUPTED; default -> reject(); };
    }
    private static boolean active(TaskState state) { return state != TaskState.QUEUED && !terminal(state); }
    private static boolean terminal(TaskState state) { return switch(state) { case SUCCEEDED, FAILED, CANCELLED, INTERRUPTED -> true; default -> false; }; }
    private static TaskState reject() { throw new IllegalStateException("Signal is not valid for current task state or evidence"); }
}
