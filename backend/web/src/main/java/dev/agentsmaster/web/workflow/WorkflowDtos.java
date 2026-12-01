package dev.agentsmaster.web.workflow;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import dev.agentsmaster.persistence.workflow.representation.DecodedSnapshotEntity.BusinessRejectionReason;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.annotation.JsonValue;
import java.math.BigInteger;
import tools.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Draft transport DTOs; validation and authorization belong to the server, not these records. */
public final class WorkflowDtos {
    private WorkflowDtos() {}
    /** Canonical decimal text, range 0..Long.MAX_VALUE, checked at the JSON boundary. */
    public record Seq(String value) {
        public Seq {
            if (value == null || !value.matches("0|[1-9][0-9]{0,18}")
                || new BigInteger(value).compareTo(BigInteger.valueOf(Long.MAX_VALUE)) > 0)
                throw new IllegalArgumentException("invalid workflow sequence");
        }
        @JsonCreator public static Seq fromJson(JsonNode node) {
            if (node == null || !node.isString()) throw new IllegalArgumentException("sequence must be a JSON string");
            return new Seq(node.asString());
        }
        @JsonValue public String jsonValue() { return value; }
    }
    public enum WorkflowLifecycle { DRAFT, READY, ACTIVE, CANCELLING, ENDED }
    public enum WorkflowOutcome { COMPLETED, FAILED, CANCELLED }
    public enum TaskLifecycle { DRAFT, READY, ACTIVE, REVIEW_PENDING, CANCELLING, ENDED }
    public enum TaskOutcome { ACCEPTED, FAILED, CANCELLED, SUPERSEDED }
    public enum AttemptLifecycle { CREATED, ADMITTED, ACTIVE, STOPPING, ENDED }
    public enum AttemptOutcome { COMPLETED, FAILED, CANCELLED, INTERRUPTED, SUPERSEDED }
    public enum Phase { PREPARATION, PLANNING, EXECUTION, INTEGRATION, VALIDATION, DELIVERY }
    public enum RecoveryState { NONE, RECONCILING, MANUAL_REQUIRED }
    public enum Action { POST_MESSAGE, PAUSE_DISPATCH, RESUME_DISPATCH, CANCEL_WORKFLOW, ANSWER_QUESTION, READ_CANDIDATE, ANSWER_NATIVE_DECISION, ACCEPT_TASK, REPORT_RESULT, REPORT_REVIEW, ASSIGN_QA, REQUEST_REWORK, TAKE_OVER, RETURN_CONTROL }
    public record AllowedAction(Action action, boolean enabled, String reasonCode, Seq expectedEntityRevision) {}
    public record Blocker(String kind, String owner, String scope, String reference) {}
    public record Workflow(UUID workflowId, UUID projectId, UUID hostId, WorkflowLifecycle lifecycle,
        WorkflowOutcome outcome, Phase phase, String displayStatus, Seq entityRevision, boolean dispatchPaused,
        int activeCount, RecoveryState recoveryState, List<Blocker> blockers, List<AllowedAction> allowedActions) {}
    public record Task(UUID taskId, UUID workflowId, TaskLifecycle lifecycle, TaskOutcome outcome,
        Seq entityRevision, Seq contractRevision, UUID currentAttemptId, String displayStatus,
        List<Blocker> blockers, List<AllowedAction> allowedActions) {}
    public enum AcceptanceSource { TOOL_ACK, BOUNDARY_MANIFEST, RESTRICTED_RECEIVE_TURN }
    public record AssignmentClaim(UUID messageId, Seq messageRevision, UUID taskId, UUID attemptId,
        Seq contractRevision, String inputDigest, Seq bindingGeneration) {}
    public record AcceptanceReceipt(UUID messageId, Seq messageRevision, UUID taskId, UUID attemptId,
        Seq contractRevision, String inputDigest, Seq bindingGeneration, Instant receivedAt, AcceptanceSource source) {}
    public record Attempt(UUID attemptId, UUID taskId, AttemptLifecycle lifecycle, AttemptOutcome outcome,
        Seq entityRevision, UUID bindingId, Seq bindingGeneration, UUID currentTurnId, boolean superseding,
        UUID resultId, AcceptanceReceipt acceptanceReceipt) {}
    public enum TurnPurpose { RECEIVE, EXECUTE, RECEIVE_AND_EXECUTE }
    public record Turn(UUID turnId, UUID attemptId, UUID runId, TurnPurpose turnPurpose, Seq entityRevision) {}
    public enum Role { COORDINATOR, DEVELOPER, QA, INTEGRATOR }
    public record Binding(UUID bindingId, Seq generation, Role role, UUID profileSnapshotId, UUID conversationId, UUID workspaceId, UUID executionContextId) {}
    public record ProfileFact(String field, String requested, String observed, String applied, boolean unknown,
        List<String> evidenceRefs) {}
    public record ProfileSnapshot(UUID profileSnapshotId, String harness, String harnessVersion, String model,
        AcceptanceMode acceptanceMode, List<ProfileFact> facts, List<String> capabilityEvidenceRefs) {}
    public enum WorkspaceState { REQUESTED, READY, OCCUPIED, STOP_UNCONFIRMED, RELEASED }
    public record Workspace(UUID workspaceId, UUID hostId, UUID attemptId, UUID executionContextId, Seq bindingGeneration, String pathIdentityDigest, String repository, String canonicalPath,
        String actualCwd, String baseRevision, String inputDigest, WorkspaceState state, Seq entityRevision) {}
    public enum QueueState { QUEUED, CLAIMED, SETTLED, WITHDRAWN, EXPIRED }
    public enum RequestedMode { NEXT_SAFE_BOUNDARY, STEER_PREFERRED, STEER_REQUIRED }
    public enum ActualPath { NEXT_TURN, STEER }
    public enum NativeEvidence { NATIVE_ACK, WRITTEN, REFUSED, UNKNOWN }
    public enum BusinessAcceptance { PENDING, ACCEPTED, REJECTED }
    public enum AcceptanceMode { TOOL_ACK, BOUNDARY_MANIFEST, RESTRICTED_TWO_TURN }
    public enum DispatchPhase { NOT_CLAIMED, CLAIMED, SEND_STARTED, EVIDENCE_RECORDED }
    public record Delivery(UUID queueItemId, UUID logicalMessageId, UUID messageId, Seq messageRevision,
        Seq queueRevision, Seq mailboxSeq, UUID dispatchId, QueueState queueState, RequestedMode requestedMode,
        ActualPath actualPath, UUID targetTurnId, String fallbackReason, NativeEvidence nativeEvidence,
        BusinessAcceptance businessAcceptance, @JsonInclude(JsonInclude.Include.NON_NULL) BusinessRejectionReason businessRejectionReason,
        AcceptanceReceipt acceptanceReceipt, AcceptanceMode acceptanceMode,
        String evidenceRef, Instant observedAt, DispatchPhase dispatchPhase, Instant sendStartedAt) {}
    public enum QuestionStatus { OPEN, ANSWER_SUBMITTED, ANSWER_APPLIED, RESOLVED }
    public record Question(UUID questionId, UUID workflowId, Seq entityRevision, UUID correlationId,
        QuestionStatus status, String owner, String proposedOwner, List<UUID> blockingTaskIds, Seq contractRevision,
        String inputDigest, String prompt, Instant answerSubmittedAt, Instant answerAppliedAt, Instant resolvedAt,
        List<AllowedAction> allowedActions) {}
    /** nativeRef is Jackson's typed JSON tree; no stringify conversion is allowed. */
    public enum NativeDecisionStatus { OPEN, CLAIMED, ANSWERED, EXPIRED, UNKNOWN }
    public record NativeDecision(UUID decisionId, UUID hostId, UUID runId, UUID hostSessionId,
        Seq bindingGeneration, JsonNode nativeRef, NativeDecisionStatus status) {}
    public record Candidate(UUID resultId, Seq candidateRevision, UUID taskId, UUID attemptId, UUID executionContextId,
        String manifestDigest, String sourceRevision, String environmentDigest, boolean complete) {}
    public enum ArtifactKind { FILE, LOG, PATCH, UNTRACKED_INPUT }
    public record ArtifactEntry(String path, String digest, Seq sizeBytes, ArtifactKind kind) {}
    public record ArtifactManifest(int schemaVersion, UUID resultId, Seq candidateRevision, UUID executionContextId, String manifestDigest,
        String sourceRevision, String baseRevision, String inputDigest, String environmentDigest,
        List<ArtifactEntry> entries, boolean complete, Instant createdAt) {}
    public enum CheckStatus { PASS, FAIL, SKIPPED, UNKNOWN, NOT_APPLICABLE }
    public record Waiver(UUID waiverId, UUID originalCheckId, String reason, String scope, String approvedBy, Instant approvedAt) {}
    public record Check(UUID checkId, String name, boolean required, CheckStatus status, String evidenceRef, Waiver waiver) {}
    public enum AcceptanceDisposition { PASSED, WITH_EXCEPTIONS }
    public enum ExecutionCloseout { CONFIRMED, UNCONFIRMED }
    public enum EvidenceValidity { VERIFIED, INVALID, UNKNOWN }
    public enum ReviewStatus { PENDING, ACCEPTED, REJECTED, STALE }
    public record Review(UUID reviewTaskId, UUID reviewAttemptId, UUID reviewTargetTaskId, UUID resultId, Seq candidateRevision,
        String acceptanceDigest, String environmentDigest, UUID reviewerBindingId, List<Check> checks, ReviewStatus status, AcceptanceDisposition acceptanceDisposition, ExecutionCloseout executionCloseout, EvidenceValidity candidateIntegrity, EvidenceValidity reviewerIdentity) {}
    public record Budget(UUID goalLineageId, UUID authorizationGrantId, UUID budgetScopeId, UUID defectLineageId,
        int maxCalls, int maxAttempts, int usedAttempts, int usedCalls, int reservedCalls, int maxWallSeconds, int maxTasks, Seq maxArtifactBytes,
        Seq maxContextTokens, String maxCost, String knownCost, String currency, int automaticReworkUsed, int automaticReworkLimit, Integer usedWallSeconds, Integer reservedWallSeconds, Integer reservedAttempts, Integer usedTasks, Integer reservedTasks, Seq usedArtifactBytes, Seq reservedArtifactBytes, Seq usedContextTokens, Seq reservedContextTokens, String reservedCost) {}
    public enum Qualification { VERIFIED, UNVERIFIED, FAILED, NOT_APPLICABLE }
    public record Capability(String name, boolean featureEnabled, Qualification qualification, boolean available,
        List<String> reasonCodes, List<String> evidenceRefs) {}
    public record Readiness(UUID hostId, int schemaVersion, List<Integer> supportedProtocolVersions, String stage,
        List<Capability> capabilities, Instant observedAt) {}
    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.EXISTING_PROPERTY, property = "type", visible = true)
    @JsonSubTypes({
        @JsonSubTypes.Type(value=CreateWorkflowCommand.class, name="CREATE_WORKFLOW"),
        @JsonSubTypes.Type(value=PrepareWorkflowCommand.class,name="PREPARE_AND_ACTIVATE_WORKFLOW"),
        @JsonSubTypes.Type(value=PostMessageCommand.class, name="POST_MESSAGE"),
        @JsonSubTypes.Type(value=AnswerQuestionCommand.class, name="ANSWER_QUESTION"),
        @JsonSubTypes.Type(value=ControlCommand.class, name="PAUSE_DISPATCH"),
        @JsonSubTypes.Type(value=ControlCommand.class, name="RESUME_DISPATCH"),
        @JsonSubTypes.Type(value=ControlCommand.class, name="CANCEL_WORKFLOW"),
        @JsonSubTypes.Type(value=AcceptTaskCommand.class, name="ACCEPT_TASK"),
        @JsonSubTypes.Type(value=ReportResultCommand.class, name="REPORT_RESULT"),
        @JsonSubTypes.Type(value=ReportReviewCommand.class, name="REPORT_REVIEW"),
        @JsonSubTypes.Type(value=AssignQaCommand.class, name="ASSIGN_QA"),
        @JsonSubTypes.Type(value=CandidateControlCommand.class, name="REQUEST_REWORK"),
        @JsonSubTypes.Type(value=CandidateControlCommand.class, name="TAKE_OVER"),
        @JsonSubTypes.Type(value=CandidateControlCommand.class, name="RETURN_CONTROL")
    })
    public sealed interface Command permits PrepareWorkflowCommand, CreateWorkflowCommand, PostMessageCommand, AnswerQuestionCommand, ControlCommand, AcceptTaskCommand, ReportResultCommand, ReportReviewCommand, AssignQaCommand, CandidateControlCommand {
        int schemaVersion(); UUID commandId(); Seq expectedEntityRevision();
    }
    public record InitialAuthorization(UUID goalLineageId, UUID authorizationGrantId, UUID budgetScopeId,
        String approvedScope, int maxCalls, int maxAttempts, int maxWallSeconds, int maxTasks,
        Seq maxArtifactBytes, Seq maxContextTokens, String maxCost, String currency) {}
    public record AcceptanceRequirement(String key,String text){}
    public record PrepareWorkflowPayload(UUID profileId,UUID workspaceId,AcceptanceMode acceptanceMode,
        List<AcceptanceRequirement> acceptanceRequirements,String taskTitle,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String reason){
        public PrepareWorkflowPayload{acceptanceRequirements=List.copyOf(acceptanceRequirements);}
    }
    public record PrepareWorkflowCommand(int schemaVersion,UUID commandId,Seq expectedEntityRevision,String type,PrepareWorkflowPayload payload)implements Command{}
    public record CreateWorkflowPayload(UUID projectId, String title, InitialAuthorization authorization) {}
    public record PostMessagePayload(UUID taskId, UUID attemptId, String text, Seq expectedContractRevision,
        Seq expectedBindingGeneration, RequestedMode requestedMode) {}
    public record AnswerQuestionPayload(UUID questionId, Seq expectedQuestionRevision, String answer) {}
    public record CreateWorkflowCommand(int schemaVersion, UUID commandId, Seq expectedEntityRevision,
        String type, CreateWorkflowPayload payload) implements Command {}
    public record PostMessageCommand(int schemaVersion, UUID commandId, Seq expectedEntityRevision,
        String type, PostMessagePayload payload) implements Command {}
    public record AnswerQuestionCommand(int schemaVersion, UUID commandId, Seq expectedEntityRevision,
        String type, AnswerQuestionPayload payload) implements Command {}
    public record AcceptTaskPayload(UUID reportId, Seq expectedTaskRevision, Seq expectedAttemptRevision,
        Seq expectedBindingGeneration, AssignmentClaim acceptedAssignment) {}
    @JsonTypeInfo(use = JsonTypeInfo.Id.DEDUCTION)
    @JsonSubTypes({@JsonSubTypes.Type(ReportResultPayload.class), @JsonSubTypes.Type(ManagedResultPayload.class)})
    public sealed interface ResultPublication permits ReportResultPayload, ManagedResultPayload {}
    public record ReportResultPayload(UUID reportId, Seq expectedTaskRevision, Seq expectedAttemptRevision,
        Seq expectedContractRevision, Seq expectedBindingGeneration, Candidate candidate, AssignmentClaim acceptedAssignment) implements ResultPublication {}
    public record ManagedResultPayload(UUID resultId) implements ResultPublication {}
    public record ReportReviewPayload(UUID reportId, Seq expectedReviewTaskRevision, Seq expectedReviewAttemptRevision,
        Seq expectedTargetTaskRevision, Seq expectedBindingGeneration, Review review) {}
    public record AcceptTaskCommand(int schemaVersion, UUID commandId, Seq expectedEntityRevision,
        String type, AcceptTaskPayload payload) implements Command {}
    public record ReportResultCommand(int schemaVersion, UUID commandId, Seq expectedEntityRevision,
        String type, ResultPublication payload) implements Command {}
    public record ReportReviewCommand(int schemaVersion, UUID commandId, Seq expectedEntityRevision,
        String type, ReportReviewPayload payload) implements Command {}
    public record ControlPayload(String reason) {}
    public record AssignQaPayload(UUID resultId, Seq candidateRevision, String credentialDigest, String environmentDigest, Instant expiresAt) {}
    public record AssignQaCommand(int schemaVersion, UUID commandId, Seq expectedEntityRevision,
        String type, AssignQaPayload payload) implements Command {}
    public record CandidateControlPayload(UUID resultId, Seq candidateRevision) {}
    public record CandidateControlCommand(int schemaVersion, UUID commandId, Seq expectedEntityRevision,
        String type, CandidateControlPayload payload) implements Command {}
    public record ControlCommand(int schemaVersion, UUID commandId, Seq expectedEntityRevision,
        String type, ControlPayload payload) implements Command {}
    public record WorkflowCommandReceipt(int schemaVersion, UUID hostId, UUID projectId, UUID workflowId, UUID commandId,
        String commandType, String payloadDigest, String status, Instant persistedAt, Seq entityRevision, Seq workflowSeq,
        UUID messageId, UUID queueItemId, String receiptUrl,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) UUID successorWorkflowId) {}
    public record CurrentFacts(String entityKind, UUID entityId, String state, Seq entityRevision, Seq bindingGeneration) {}
    public record WorkflowError(int schemaVersion, String code, String reasonCode, String message, Seq currentEntityRevision,
        CurrentFacts currentFacts, List<AllowedAction> allowedActions, String receiptUrl, boolean retryable, String requestId, UUID runId) {}
    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.EXISTING_PROPERTY, property = "kind", visible = true)
    @JsonSubTypes({
        @JsonSubTypes.Type(value=WorkflowEntity.class, name="WORKFLOW"),
        @JsonSubTypes.Type(value=TaskEntity.class, name="TASK"),
        @JsonSubTypes.Type(value=AttemptEntity.class, name="ATTEMPT"),
        @JsonSubTypes.Type(value=TurnEntity.class, name="TURN"),
        @JsonSubTypes.Type(value=BindingEntity.class, name="BINDING"),
        @JsonSubTypes.Type(value=ProfileEntity.class, name="PROFILE"),
        @JsonSubTypes.Type(value=WorkspaceEntity.class, name="WORKSPACE"),
        @JsonSubTypes.Type(value=DeliveryEntity.class, name="DELIVERY"),
        @JsonSubTypes.Type(value=QuestionEntity.class, name="QUESTION"),
        @JsonSubTypes.Type(value=NativeDecisionEntity.class, name="NATIVE_DECISION"),
        @JsonSubTypes.Type(value=CandidateEntity.class, name="CANDIDATE"),
        @JsonSubTypes.Type(value=ReviewEntity.class, name="REVIEW"),
        @JsonSubTypes.Type(value=BudgetEntity.class, name="BUDGET")
    })
    public sealed interface SnapshotEntity permits WorkflowEntity, TaskEntity, AttemptEntity, TurnEntity,
        BindingEntity, ProfileEntity, WorkspaceEntity, DeliveryEntity, QuestionEntity, NativeDecisionEntity, CandidateEntity, ReviewEntity, BudgetEntity { String kind(); }
    public record WorkflowEntity(String kind, Workflow value) implements SnapshotEntity {}
    public record TaskEntity(String kind, Task value) implements SnapshotEntity {}
    public record AttemptEntity(String kind, Attempt value) implements SnapshotEntity {}
    public record TurnEntity(String kind, Turn value) implements SnapshotEntity {}
    public record BindingEntity(String kind, Binding value) implements SnapshotEntity {}
    public record ProfileEntity(String kind, ProfileSnapshot value) implements SnapshotEntity {}
    public record WorkspaceEntity(String kind, Workspace value) implements SnapshotEntity {}
    public record DeliveryEntity(String kind, Delivery value) implements SnapshotEntity {}
    public record QuestionEntity(String kind, Question value) implements SnapshotEntity {}
    public record NativeDecisionEntity(String kind, NativeDecision value) implements SnapshotEntity {}
    public record CandidateEntity(String kind, Candidate value) implements SnapshotEntity {}
    public record ReviewEntity(String kind, Review value) implements SnapshotEntity {}
    public record BudgetEntity(String kind, Budget value) implements SnapshotEntity {}
    public record SnapshotPage(int schemaVersion, UUID hostId, UUID workflowId, UUID snapshotId, Seq appliedWorkflowSeq,
        List<String> coverage, List<SnapshotEntity> items, boolean complete, String nextCursor, Instant expiresAt) {}
    public record WorkflowEvent(int schemaVersion, UUID eventId, UUID hostId, UUID workflowId, Seq workflowSeq,
        UUID causationId, Instant occurredAt, String type, SnapshotEntity entity) {}
    public record EventPage(int schemaVersion, UUID hostId, UUID workflowId, Seq afterSeq, List<WorkflowEvent> events,
        String nextCursor, boolean complete, Instant expiresAt) {}
    public record CandidateDiff(UUID resultId, Seq candidateRevision, String manifestDigest, String content,
        boolean truncated, List<String> binaryPaths, Instant expiresAt) {}
}
