package dev.agentsmaster.web.workflow;

import dev.agentsmaster.persistence.workflow.representation.DecodedProfileSnapshot;
import dev.agentsmaster.persistence.workflow.representation.DecodedSnapshotEntity;
import dev.agentsmaster.persistence.workflow.representation.DecodedWorkflowEvent;
import dev.agentsmaster.persistence.workflow.representation.EventDecodeResult;
import dev.agentsmaster.persistence.workflow.representation.ExpectedWorkflowScope;
import dev.agentsmaster.persistence.workflow.representation.FrozenWorkflowRepresentationDecoder;
import dev.agentsmaster.persistence.workflow.representation.RawEventStorageRow;
import dev.agentsmaster.persistence.workflow.representation.WorkflowRepresentationDecoder;
import java.util.List;

/**
 * Adapts one raw workflow event row to the public .4 snapshot union.
 *
 * <p>All representation/tag/branch/hash/UTF-8/schema/envelope/scope validation happens in the shared
 * persistence decoder; this class only maps an already validated typed value to the wire DTO. A
 * non-VALID result becomes the existing reader storage failure and never yields a partial event or a
 * cursor-bearing value.
 */
final class WorkflowEventDecoder {
    private static final WorkflowRepresentationDecoder DECODER = new FrozenWorkflowRepresentationDecoder();

    private WorkflowEventDecoder() { }

    static WorkflowDtos.WorkflowEvent decode(RawEventStorageRow row, ExpectedWorkflowScope scope) {
        EventDecodeResult result = DECODER.decodeEvent(row, scope);
        if (result instanceof EventDecodeResult.Valid valid) {
            return dto(valid.value().value());
        }
        String reason = result instanceof EventDecodeResult.SchemaInvalid invalid
            ? invalid.reason() : ((EventDecodeResult.CorruptStorage) result).reason();
        throw new StorageFailure("workflow event storage is not readable: " + reason);
    }

    static WorkflowDtos.ProfileSnapshot profile(DecodedProfileSnapshot value) {
        List<WorkflowDtos.ProfileFact> facts = value.facts().stream()
            .map(fact -> new WorkflowDtos.ProfileFact(fact.field(), fact.requested(), fact.observed(),
                fact.applied(), fact.unknown(), fact.evidenceRefs()))
            .toList();
        return new WorkflowDtos.ProfileSnapshot(value.profileSnapshotId(), value.harness(),
            value.harnessVersion(), value.model(), WorkflowDtos.AcceptanceMode.valueOf(value.acceptanceMode()),
            facts, value.capabilityEvidenceRefs());
    }

    private static WorkflowDtos.WorkflowEvent dto(DecodedWorkflowEvent event) {
        return new WorkflowDtos.WorkflowEvent(event.schemaVersion(), event.eventId(), event.hostId(),
            event.workflowId(), new WorkflowDtos.Seq(event.workflowSeqValue()), event.causationId(),
            event.occurredAt(), event.type(), dto(event.entity()));
    }

    private static WorkflowDtos.SnapshotEntity dto(DecodedSnapshotEntity entity) {
        return switch (entity) {
            case DecodedSnapshotEntity.Workflow workflow -> new WorkflowDtos.WorkflowEntity("WORKFLOW",
                new WorkflowDtos.Workflow(workflow.workflowId(), workflow.projectId(), workflow.hostId(),
                    WorkflowDtos.WorkflowLifecycle.valueOf(workflow.lifecycle()),
                    workflow.outcome() == null ? null : WorkflowDtos.WorkflowOutcome.valueOf(workflow.outcome()),
                    WorkflowDtos.Phase.valueOf(workflow.phase()), workflow.displayStatus(),
                    new WorkflowDtos.Seq(Long.toString(workflow.entityRevision())), workflow.dispatchPaused(),
                    workflow.activeCount(), WorkflowDtos.RecoveryState.valueOf(workflow.recoveryState()),
                    blockers(workflow.blockers()), actions(workflow.allowedActions())));
            case DecodedSnapshotEntity.Task task -> new WorkflowDtos.TaskEntity("TASK",
                new WorkflowDtos.Task(task.taskId(), task.workflowId(),
                    WorkflowDtos.TaskLifecycle.valueOf(task.lifecycle()),
                    task.outcome() == null ? null : WorkflowDtos.TaskOutcome.valueOf(task.outcome()),
                    new WorkflowDtos.Seq(Long.toString(task.entityRevision())),
                    new WorkflowDtos.Seq(Long.toString(task.contractRevision())), task.currentAttemptId(),
                    task.displayStatus(), blockers(task.blockers()), actions(task.allowedActions())));
            case DecodedSnapshotEntity.Attempt attempt -> new WorkflowDtos.AttemptEntity("ATTEMPT",
                new WorkflowDtos.Attempt(attempt.attemptId(), attempt.taskId(),
                    WorkflowDtos.AttemptLifecycle.valueOf(attempt.lifecycle()),
                    attempt.outcome() == null ? null : WorkflowDtos.AttemptOutcome.valueOf(attempt.outcome()),
                    new WorkflowDtos.Seq(Long.toString(attempt.entityRevision())), attempt.bindingId(),
                    new WorkflowDtos.Seq(Long.toString(attempt.bindingGeneration())), attempt.currentTurnId(),
                    attempt.superseding(), attempt.resultId(), receipt(attempt.acceptanceReceipt())));
            case DecodedSnapshotEntity.Binding binding -> new WorkflowDtos.BindingEntity("BINDING",
                new WorkflowDtos.Binding(binding.bindingId(),
                    new WorkflowDtos.Seq(Long.toString(binding.generation())),
                    WorkflowDtos.Role.valueOf(binding.role()), binding.profileSnapshotId(),
                    binding.conversationId(), binding.workspaceId(), binding.executionContextId()));
            case DecodedSnapshotEntity.Turn turn -> new WorkflowDtos.TurnEntity("TURN",new WorkflowDtos.Turn(turn.turnId(),turn.attemptId(),turn.runId(),WorkflowDtos.TurnPurpose.valueOf(turn.turnPurpose()),new WorkflowDtos.Seq(Long.toString(turn.entityRevision()))));
            case DecodedSnapshotEntity.Workspace workspace -> new WorkflowDtos.WorkspaceEntity("WORKSPACE",
                new WorkflowDtos.Workspace(workspace.workspaceId(),workspace.hostId(),workspace.attemptId(),workspace.executionContextId(),
                    new WorkflowDtos.Seq(Long.toString(workspace.bindingGeneration())),workspace.pathIdentityDigest(),workspace.repository(),workspace.canonicalPath(),workspace.actualCwd(),workspace.baseRevision(),workspace.inputDigest(),
                    WorkflowDtos.WorkspaceState.valueOf(workspace.state()),new WorkflowDtos.Seq(Long.toString(workspace.entityRevision()))));
            case DecodedSnapshotEntity.Profile profile -> new WorkflowDtos.ProfileEntity("PROFILE",
                profile(profile.value()));
            case DecodedSnapshotEntity.Candidate candidate -> new WorkflowDtos.CandidateEntity("CANDIDATE",
                new WorkflowDtos.Candidate(candidate.resultId(),new WorkflowDtos.Seq(Long.toString(candidate.revision())),
                    candidate.taskId(),candidate.attemptId(),candidate.contextId(),candidate.manifestDigest(),
                    candidate.sourceRevision(),candidate.environmentDigest(),candidate.complete()));
            case DecodedSnapshotEntity.Review review -> new WorkflowDtos.ReviewEntity("REVIEW",
                new WorkflowDtos.Review(review.taskId(),review.attemptId(),review.targetTaskId(),review.resultId(),
                    new WorkflowDtos.Seq(Long.toString(review.revision())),review.acceptanceDigest(),review.environmentDigest(),
                    review.bindingId(),review.checks().stream().map(check -> new WorkflowDtos.Check(check.checkId(),
                        check.name(),check.required(),WorkflowDtos.CheckStatus.valueOf(check.status()),check.evidenceRef(),null)).toList(),
                    WorkflowDtos.ReviewStatus.valueOf(review.status()),
                    review.disposition()==null?null:WorkflowDtos.AcceptanceDisposition.valueOf(review.disposition()),
                    WorkflowDtos.ExecutionCloseout.valueOf(review.closeout()),WorkflowDtos.EvidenceValidity.valueOf(review.integrity()),
                    WorkflowDtos.EvidenceValidity.valueOf(review.identity())));
            case DecodedSnapshotEntity.Delivery delivery -> new WorkflowDtos.DeliveryEntity("DELIVERY",
                new WorkflowDtos.Delivery(delivery.queueItemId(), delivery.logicalMessageId(),
                    delivery.messageId(), new WorkflowDtos.Seq(Long.toString(delivery.messageRevision())),
                    new WorkflowDtos.Seq(Long.toString(delivery.queueRevision())),
                    new WorkflowDtos.Seq(Long.toString(delivery.mailboxSeq())), delivery.dispatchId(),
                    WorkflowDtos.QueueState.valueOf(delivery.queueState()),
                    WorkflowDtos.RequestedMode.valueOf(delivery.requestedMode()),
                    delivery.actualPath() == null ? null : WorkflowDtos.ActualPath.valueOf(delivery.actualPath()),
                    delivery.targetTurnId(), delivery.fallbackReason(),
                    delivery.nativeEvidence() == null ? null
                        : WorkflowDtos.NativeEvidence.valueOf(delivery.nativeEvidence()),
                    WorkflowDtos.BusinessAcceptance.valueOf(delivery.businessAcceptance()), delivery.businessRejectionReason(),
                    receipt(delivery.acceptanceReceipt()),
                    WorkflowDtos.AcceptanceMode.valueOf(delivery.acceptanceMode()), delivery.evidenceRef(),
                    delivery.observedAt(), WorkflowDtos.DispatchPhase.valueOf(delivery.dispatchPhase()),
                    delivery.sendStartedAt()));
        };
    }

    private static List<WorkflowDtos.Blocker> blockers(List<DecodedSnapshotEntity.Blocker> blockers) {
        return blockers.stream()
            .map(blocker -> new WorkflowDtos.Blocker(blocker.kind(), blocker.owner(), blocker.scope(),
                blocker.reference()))
            .toList();
    }

    private static List<WorkflowDtos.AllowedAction> actions(List<DecodedSnapshotEntity.AllowedAction> actions) {
        return actions.stream()
            .map(action -> new WorkflowDtos.AllowedAction(WorkflowDtos.Action.valueOf(action.action()),
                action.enabled(), action.reasonCode(),
                new WorkflowDtos.Seq(Long.toString(action.expectedEntityRevision()))))
            .toList();
    }

    private static WorkflowDtos.AcceptanceReceipt receipt(DecodedSnapshotEntity.AcceptanceReceipt receipt) {
        if (receipt == null) return null;
        return new WorkflowDtos.AcceptanceReceipt(receipt.messageId(),
            new WorkflowDtos.Seq(Long.toString(receipt.messageRevision())), receipt.taskId(),
            receipt.attemptId(), new WorkflowDtos.Seq(Long.toString(receipt.contractRevision())),
            receipt.inputDigest(), new WorkflowDtos.Seq(Long.toString(receipt.bindingGeneration())),
            receipt.receivedAt(), WorkflowDtos.AcceptanceSource.valueOf(receipt.source()));
    }

    private static final class StorageFailure extends WorkflowReadService.StorageFailure {
        StorageFailure(String message) { super(message); }
    }
}
