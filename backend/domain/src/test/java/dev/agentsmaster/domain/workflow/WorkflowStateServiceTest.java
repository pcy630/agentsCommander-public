package dev.agentsmaster.domain.workflow;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import static dev.agentsmaster.domain.workflow.WorkflowModel.*;
import static org.junit.jupiter.api.Assertions.*;

class WorkflowStateServiceTest {
    private final WorkflowStateService service = new WorkflowStateService();
    private final WorkflowStateService.Facts yes = new WorkflowStateService.Facts(true, true, true);
    private final WorkflowStateService.Facts no = new WorkflowStateService.Facts(false, false, false);

    @Test void workflowRequiresDependenciesAndLegalEdges() {
        assertThrows(IllegalStateException.class, () -> service.workflow(WorkflowLife.DRAFT, WorkflowLife.READY, null, no));
        assertThrows(IllegalStateException.class, () -> service.workflow(WorkflowLife.DRAFT, WorkflowLife.ACTIVE, null, yes));
        assertDoesNotThrow(() -> service.workflow(WorkflowLife.DRAFT, WorkflowLife.READY, null, yes));
        assertDoesNotThrow(() -> service.workflow(WorkflowLife.READY, WorkflowLife.ACTIVE, null, yes));
    }
    @Test void workflowSuccessNeedsAcceptanceAndCloseout() {
        assertThrows(IllegalStateException.class, () -> service.workflow(WorkflowLife.ACTIVE, WorkflowLife.ENDED, WorkflowOutcome.COMPLETED, no));
        assertThrows(IllegalStateException.class, () -> service.workflow(WorkflowLife.ACTIVE, WorkflowLife.ENDED, WorkflowOutcome.COMPLETED, new WorkflowStateService.Facts(true, false, true)));
        assertDoesNotThrow(() -> service.workflow(WorkflowLife.ACTIVE, WorkflowLife.ENDED, WorkflowOutcome.COMPLETED, yes));
    }
    @Test void cancellingCannotImpersonateSuccessOrReopen() {
        assertThrows(IllegalStateException.class, () -> service.workflow(WorkflowLife.CANCELLING, WorkflowLife.ENDED, WorkflowOutcome.COMPLETED, yes));
        assertThrows(IllegalStateException.class, () -> service.workflow(WorkflowLife.ACTIVE, WorkflowLife.ENDED, WorkflowOutcome.CANCELLED, yes));
        assertThrows(IllegalStateException.class, () -> service.workflow(WorkflowLife.CANCELLING, WorkflowLife.ENDED, WorkflowOutcome.CANCELLED, no));
        assertDoesNotThrow(() -> service.workflow(WorkflowLife.CANCELLING, WorkflowLife.ENDED, WorkflowOutcome.CANCELLED, yes));
        for (WorkflowLife life : WorkflowLife.values())
            assertThrows(IllegalStateException.class, () -> service.workflow(WorkflowLife.ENDED, life, life == WorkflowLife.ENDED ? WorkflowOutcome.COMPLETED : null, yes));
    }
    @Test void taskAcceptanceRequiresDeliveryAndClosedExecution() {
        assertThrows(IllegalStateException.class, () -> service.task(TaskLife.ACTIVE, TaskLife.REVIEW_PENDING, null, no));
        assertThrows(IllegalStateException.class, () -> service.task(TaskLife.REVIEW_PENDING, TaskLife.ENDED, TaskOutcome.ACCEPTED, new WorkflowStateService.Facts(true, false, true)));
        assertDoesNotThrow(() -> service.task(TaskLife.REVIEW_PENDING, TaskLife.ENDED, TaskOutcome.ACCEPTED, yes));
        assertThrows(IllegalStateException.class, () -> service.task(TaskLife.ENDED, TaskLife.READY, null, yes));
    }
    @Test void attemptsCannotSkipAdmissionOrReopen() {
        assertThrows(IllegalStateException.class, () -> service.attempt(AttemptLife.CREATED, AttemptLife.ACTIVE, null));
        assertDoesNotThrow(() -> service.attempt(AttemptLife.CREATED, AttemptLife.ADMITTED, null));
        assertDoesNotThrow(() -> service.attempt(AttemptLife.ADMITTED, AttemptLife.ACTIVE, null));
        assertThrows(IllegalStateException.class, () -> service.attempt(AttemptLife.STOPPING, AttemptLife.ENDED, AttemptOutcome.COMPLETED));
        assertDoesNotThrow(() -> service.attempt(AttemptLife.STOPPING, AttemptLife.ENDED, AttemptOutcome.CANCELLED));
        assertThrows(IllegalStateException.class, () -> service.attempt(AttemptLife.ENDED, AttemptLife.CREATED, null));
    }
    @Test void invalidOutcomeOrPrematureCloseoutRejectedByDomain() {
        UUID id = UUID.randomUUID();
        assertThrows(IllegalArgumentException.class, () -> new Task(id,id,null,Role.DEVELOPER,TaskLife.ENDED,null,0,0,null));
        assertThrows(IllegalArgumentException.class, () -> new Task(id,id,null,Role.DEVELOPER,TaskLife.READY,TaskOutcome.FAILED,0,0,null));
        assertThrows(IllegalArgumentException.class, () -> new Task(id,id,null,Role.DEVELOPER,TaskLife.DRAFT,null,-1,0,null));
        assertThrows(IllegalArgumentException.class, () -> new Attempt(id,id,id,id,1,AttemptLife.ACTIVE,null,0,true));
    }
}
