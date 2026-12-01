package dev.agentsmaster.domain.workflow;

import java.util.Objects;
import static dev.agentsmaster.domain.workflow.WorkflowModel.*;

/** Pure transition rules. Caller supplies current authoritative facts and commits with CAS. */
public final class WorkflowStateService {
    public record Facts(boolean dependenciesReady, boolean deliveryAccepted, boolean executionClosed) { }

    public void workflow(WorkflowLife from, WorkflowLife to, WorkflowOutcome outcome, Facts facts) {
        Objects.requireNonNull(from); Objects.requireNonNull(to); Objects.requireNonNull(facts);
        if ((to == WorkflowLife.ENDED) != (outcome != null)) throw invalid();
        boolean edge = switch (from) {
            case DRAFT -> to == WorkflowLife.READY || to == WorkflowLife.CANCELLING;
            case READY -> to == WorkflowLife.ACTIVE || to == WorkflowLife.CANCELLING;
            case ACTIVE -> to == WorkflowLife.CANCELLING || (to == WorkflowLife.ENDED && outcome != WorkflowOutcome.CANCELLED);
            case CANCELLING -> to == WorkflowLife.ENDED && outcome == WorkflowOutcome.CANCELLED;
            case ENDED -> false;
        };
        if (!edge || (to == WorkflowLife.READY && !facts.dependenciesReady())
            || (to == WorkflowLife.ENDED && (!facts.executionClosed()
                || (outcome == WorkflowOutcome.COMPLETED && !facts.deliveryAccepted())))) throw invalid();
    }

    public void task(TaskLife from, TaskLife to, TaskOutcome outcome, Facts facts) {
        Objects.requireNonNull(from); Objects.requireNonNull(to); Objects.requireNonNull(facts);
        if ((to == TaskLife.ENDED) != (outcome != null)) throw invalid();
        boolean edge = switch (from) {
            case DRAFT -> to == TaskLife.READY || to == TaskLife.CANCELLING || (to == TaskLife.ENDED && outcome == TaskOutcome.FAILED);
            case READY -> to == TaskLife.ACTIVE || to == TaskLife.CANCELLING || (to == TaskLife.ENDED && outcome == TaskOutcome.FAILED);
            case ACTIVE -> to == TaskLife.REVIEW_PENDING || to == TaskLife.CANCELLING || (to == TaskLife.ENDED && outcome == TaskOutcome.FAILED);
            case REVIEW_PENDING -> to == TaskLife.READY || to == TaskLife.CANCELLING
                || (to == TaskLife.ENDED && (outcome == TaskOutcome.ACCEPTED || outcome == TaskOutcome.FAILED));
            case CANCELLING -> to == TaskLife.ENDED && (outcome == TaskOutcome.CANCELLED || outcome == TaskOutcome.SUPERSEDED);
            case ENDED -> false;
        };
        if (!edge || ((to == TaskLife.READY || to == TaskLife.ACTIVE) && !facts.dependenciesReady())
            || ((to == TaskLife.REVIEW_PENDING || to == TaskLife.ENDED) && !facts.executionClosed())
            || (outcome == TaskOutcome.ACCEPTED && !facts.deliveryAccepted())) throw invalid();
    }

    public void attempt(AttemptLife from, AttemptLife to, AttemptOutcome outcome) {
        Objects.requireNonNull(from); Objects.requireNonNull(to);
        if ((to == AttemptLife.ENDED) != (outcome != null)) throw invalid();
        boolean edge = switch (from) {
            case CREATED -> to == AttemptLife.ADMITTED || to == AttemptLife.STOPPING;
            case ADMITTED -> to == AttemptLife.ACTIVE || to == AttemptLife.STOPPING;
            case ACTIVE -> to == AttemptLife.STOPPING || (to == AttemptLife.ENDED
                && (outcome == AttemptOutcome.COMPLETED || outcome == AttemptOutcome.FAILED));
            case STOPPING -> to == AttemptLife.ENDED && (outcome == AttemptOutcome.CANCELLED
                || outcome == AttemptOutcome.INTERRUPTED || outcome == AttemptOutcome.SUPERSEDED || outcome == AttemptOutcome.FAILED);
            case ENDED -> false;
        };
        if (!edge) throw invalid();
    }

    private IllegalStateException invalid() { return new IllegalStateException("INVALID_WORKFLOW_TRANSITION"); }
}
