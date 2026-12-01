package dev.agentsmaster.persistence.workflow.representation;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Fully validated frozen .4 SnapshotEntity value. Only the kinds already supported by the reader
 * (WORKFLOW/TASK/ATTEMPT/BINDING/PROFILE/DELIVERY) have typed records; any other kind is rejected by
 * the shared decoder as unsupported rather than partially applied.
 *
 * <p>Enum-like fields are validated strings from the frozen .4 schema. They are deliberately not web
 * enum constants so that persistence never depends on the web module.
 */
public sealed interface DecodedSnapshotEntity {
    String kind();

    record Blocker(String kind, String owner, String scope, String reference) { }

    record AllowedAction(String action, boolean enabled, String reasonCode, long expectedEntityRevision) { }

    record Workflow(UUID workflowId, UUID projectId, UUID hostId, String lifecycle, String outcome,
                    String phase, String displayStatus, long entityRevision, boolean dispatchPaused,
                    int activeCount, String recoveryState, List<Blocker> blockers,
                    List<AllowedAction> allowedActions) implements DecodedSnapshotEntity {
        public Workflow {
            Objects.requireNonNull(workflowId, "workflowId");
            Objects.requireNonNull(projectId, "projectId");
            Objects.requireNonNull(hostId, "hostId");
            blockers = List.copyOf(blockers);
            allowedActions = List.copyOf(allowedActions);
        }

        @Override
        public String kind() {
            return "WORKFLOW";
        }
    }

    record Task(UUID taskId, UUID workflowId, String lifecycle, String outcome, long entityRevision,
                long contractRevision, UUID currentAttemptId, String displayStatus, List<Blocker> blockers,
                List<AllowedAction> allowedActions) implements DecodedSnapshotEntity {
        public Task {
            Objects.requireNonNull(taskId, "taskId");
            Objects.requireNonNull(workflowId, "workflowId");
            blockers = List.copyOf(blockers);
            allowedActions = List.copyOf(allowedActions);
        }

        @Override
        public String kind() {
            return "TASK";
        }
    }

    record AcceptanceReceipt(UUID messageId, long messageRevision, UUID taskId, UUID attemptId,
                             long contractRevision, String inputDigest, long bindingGeneration,
                             Instant receivedAt, String source) { }

    record Attempt(UUID attemptId, UUID taskId, String lifecycle, String outcome, long entityRevision,
                   UUID bindingId, long bindingGeneration, UUID currentTurnId, boolean superseding,
                   UUID resultId, AcceptanceReceipt acceptanceReceipt) implements DecodedSnapshotEntity {
        public Attempt {
            Objects.requireNonNull(attemptId, "attemptId");
            Objects.requireNonNull(taskId, "taskId");
            Objects.requireNonNull(bindingId, "bindingId");
        }

        @Override
        public String kind() {
            return "ATTEMPT";
        }
    }

    record Binding(UUID bindingId, long generation, String role, UUID profileSnapshotId,
                   UUID conversationId, UUID workspaceId, UUID executionContextId)
        implements DecodedSnapshotEntity {
        public Binding {
            Objects.requireNonNull(bindingId, "bindingId");
            Objects.requireNonNull(profileSnapshotId, "profileSnapshotId");
        }

        @Override
        public String kind() {
            return "BINDING";
        }
    }

    record Turn(UUID turnId,UUID attemptId,UUID runId,String turnPurpose,long entityRevision) implements DecodedSnapshotEntity {
        @Override public String kind(){return "TURN";}
    }

    record Workspace(UUID workspaceId,UUID hostId,UUID attemptId,UUID executionContextId,long bindingGeneration,
                     String pathIdentityDigest,String repository,String canonicalPath,String actualCwd,String baseRevision,
                     String inputDigest,String state,long entityRevision) implements DecodedSnapshotEntity {
        @Override public String kind(){return "WORKSPACE";}
    }

    record Profile(DecodedProfileSnapshot value) implements DecodedSnapshotEntity {
        public Profile {
            Objects.requireNonNull(value, "value");
        }

        @Override
        public String kind() {
            return "PROFILE";
        }
    }

    record Candidate(UUID resultId,long revision,UUID taskId,UUID attemptId,UUID contextId,
                     String manifestDigest,String sourceRevision,String environmentDigest,boolean complete)
        implements DecodedSnapshotEntity {
        @Override public String kind() { return "CANDIDATE"; }
    }

    record ReviewCheck(UUID checkId,String name,boolean required,String status,String evidenceRef) { }

    record Review(UUID taskId,UUID attemptId,UUID targetTaskId,UUID resultId,long revision,String acceptanceDigest,
                  String environmentDigest,UUID bindingId,List<ReviewCheck> checks,String status,
                  String disposition,String closeout,String integrity,String identity) implements DecodedSnapshotEntity {
        public Review { checks=List.copyOf(checks); }
        @Override public String kind() { return "REVIEW"; }
    }

    enum BusinessRejectionReason { ARTIFACT_FILE_MISSING, MANIFEST_INCOMPLETE, ARTIFACT_BUDGET_EXCEEDED }
    record Delivery(UUID queueItemId, UUID logicalMessageId, UUID messageId, long messageRevision,
                    long queueRevision, long mailboxSeq, UUID dispatchId, String queueState,
                    String requestedMode, String actualPath, UUID targetTurnId, String fallbackReason,
                    String nativeEvidence, String businessAcceptance, BusinessRejectionReason businessRejectionReason, AcceptanceReceipt acceptanceReceipt,
                    String acceptanceMode, String evidenceRef, Instant observedAt, String dispatchPhase,
                    Instant sendStartedAt) implements DecodedSnapshotEntity {
        public Delivery {
            Objects.requireNonNull(queueItemId, "queueItemId");
            Objects.requireNonNull(logicalMessageId, "logicalMessageId");
            Objects.requireNonNull(messageId, "messageId");
        }

        @Override
        public String kind() {
            return "DELIVERY";
        }
    }
}
