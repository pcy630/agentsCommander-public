package dev.agentsmaster.domain.workflow;

import java.util.Objects;
import java.util.UUID;

/** Domain vocabulary for managed workflows. Native task_run remains a separate model. */
public final class WorkflowModel {
    private WorkflowModel() { }

    public enum WorkflowLife { DRAFT, READY, ACTIVE, CANCELLING, ENDED }
    public enum WorkflowOutcome { COMPLETED, FAILED, CANCELLED }
    public enum TaskLife { DRAFT, READY, ACTIVE, REVIEW_PENDING, CANCELLING, ENDED }
    public enum TaskOutcome { ACCEPTED, FAILED, CANCELLED, SUPERSEDED }
    public enum AttemptLife { CREATED, ADMITTED, ACTIVE, STOPPING, ENDED }
    public enum AttemptOutcome { COMPLETED, FAILED, CANCELLED, INTERRUPTED, SUPERSEDED }
    public enum Phase { PREPARATION, PLANNING, EXECUTION, INTEGRATION, VALIDATION, DELIVERY }
    public enum Recovery { NONE, RECONCILING, MANUAL_REQUIRED }
    public enum Role { COORDINATOR, DEVELOPER, QA, INTEGRATOR }
    public enum AcceptanceMode { TOOL_ACK, BOUNDARY_MANIFEST, RESTRICTED_TWO_TURN }
    /** Additional design purposes are persisted but must not be exposed through a narrower frozen DTO. */
    public enum TurnPurpose { RECEIVE, EXECUTE, RECEIVE_AND_EXECUTE, CLARIFY, REVIEW, RECONCILE }

    public record Workflow(UUID id, UUID projectId, UUID hostId, UUID goalId, UUID grantId,
                           UUID budgetScopeId, UUID predecessorId, WorkflowLife life,
                           WorkflowOutcome outcome, Phase phase, Recovery recovery,
                           boolean dispatchPaused, long revision) {
        public Workflow {
            Objects.requireNonNull(id); Objects.requireNonNull(projectId); Objects.requireNonNull(hostId);
            Objects.requireNonNull(goalId); Objects.requireNonNull(grantId); Objects.requireNonNull(budgetScopeId);
            Objects.requireNonNull(life); Objects.requireNonNull(phase); Objects.requireNonNull(recovery);
            WorkflowModel.revision(revision); terminal(life == WorkflowLife.ENDED, outcome);
            if (id.equals(predecessorId)) throw new IllegalArgumentException("workflow cannot precede itself");
        }
    }

    public record Task(UUID id, UUID workflowId, UUID defectId, Role assignedRole, TaskLife life, TaskOutcome outcome,
                       long revision, long contractRevision, UUID currentAttemptId) {
        public Task {
            Objects.requireNonNull(id); Objects.requireNonNull(workflowId); Objects.requireNonNull(assignedRole); Objects.requireNonNull(life);
            WorkflowModel.revision(revision); WorkflowModel.revision(contractRevision); terminal(life == TaskLife.ENDED, outcome);
        }
    }

    public record Attempt(UUID id, UUID taskId, UUID workflowId, UUID bindingId, long bindingGeneration,
                          AttemptLife life, AttemptOutcome outcome, long revision, boolean executionClosed) {
        public Attempt {
            Objects.requireNonNull(id); Objects.requireNonNull(taskId); Objects.requireNonNull(workflowId);
            Objects.requireNonNull(bindingId); Objects.requireNonNull(life); WorkflowModel.revision(revision);
            if (bindingGeneration < 1) throw new IllegalArgumentException("binding generation must be positive");
            terminal(life == AttemptLife.ENDED, outcome);
            if (executionClosed && life != AttemptLife.ENDED)
                throw new IllegalArgumentException("closeout only on a terminal attempt");
        }
    }

    public record Binding(UUID id, UUID workflowId, UUID actorId, UUID profileId, Role role,
                          long generation, boolean active) {
        public Binding {
            Objects.requireNonNull(id); Objects.requireNonNull(workflowId); Objects.requireNonNull(actorId);
            Objects.requireNonNull(profileId); Objects.requireNonNull(role);
            if (generation < 1) throw new IllegalArgumentException("binding generation must be positive");
        }
    }

    private static void revision(long value) {
        if (value < 0) throw new IllegalArgumentException("revision must be non-negative");
    }
    private static void terminal(boolean ended, Object outcome) {
        if (ended != (outcome != null)) throw new IllegalArgumentException("outcome must exist exactly when ended");
    }
}
