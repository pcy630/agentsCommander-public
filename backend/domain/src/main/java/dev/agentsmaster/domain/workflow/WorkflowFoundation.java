package dev.agentsmaster.domain.workflow;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;
import static dev.agentsmaster.domain.workflow.WorkflowModel.*;

/** Immutable authorization and identity inputs; no credentials belong in a profile snapshot. */
public final class WorkflowFoundation {
    private WorkflowFoundation() { }
    public record Goal(UUID id, UUID projectId, String title, String acceptanceReference) {
        public Goal { Objects.requireNonNull(id); Objects.requireNonNull(projectId); text(title); text(acceptanceReference); }
    }
    public record Grant(UUID id, UUID projectId, UUID goalId, String approvedBy, String approvedScope) {
        public Grant { Objects.requireNonNull(id); Objects.requireNonNull(projectId); Objects.requireNonNull(goalId); text(approvedBy); text(approvedScope); }
    }
    public record Budget(UUID id, UUID projectId, UUID goalId, UUID grantId, int maxCalls, int maxAttempts,
                         int maxTasks, long maxWallSeconds, long maxArtifactBytes, Long maxContextTokens,
                         BigDecimal maxCost, String currency) {
        public Budget {
            Objects.requireNonNull(id); Objects.requireNonNull(projectId); Objects.requireNonNull(goalId); Objects.requireNonNull(grantId);
            if (maxCalls < 0 || maxAttempts < 0 || maxTasks < 0 || maxWallSeconds < 0 || maxArtifactBytes < 0
                || (maxContextTokens != null && maxContextTokens < 0) || (maxCost != null && maxCost.signum() < 0))
                throw new IllegalArgumentException("negative budget");
            if (maxCost != null) text(currency);
        }
    }
    public record Defect(UUID id, UUID goalId, String fingerprint, String rootWorkPackage) {
        public Defect { Objects.requireNonNull(id); Objects.requireNonNull(goalId); text(fingerprint); text(rootWorkPackage); }
    }
    public record Profile(UUID id, UUID workflowId, String harness, String harnessVersion, String model,
                          AcceptanceMode acceptanceMode, String sanitizedFactsJson) {
        public Profile {
            Objects.requireNonNull(id); Objects.requireNonNull(workflowId); text(harness); text(model);
            profileString(harness); profileString(model);
            if (harnessVersion != null) profileString(harnessVersion);
            Objects.requireNonNull(acceptanceMode); text(sanitizedFactsJson);
        }
    }
    public record Turn(UUID id, UUID attemptId, UUID runId, TurnPurpose purpose, long ordinal) {
        public Turn {
            Objects.requireNonNull(id); Objects.requireNonNull(attemptId); Objects.requireNonNull(purpose);
            if (runId == null) throw new IllegalArgumentException("fixed runId required before native admit");
            if (ordinal < 1) throw new IllegalArgumentException("turn ordinal must be positive");
        }
    }
    private static void text(String value) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("required text is blank");
    }
    /** JSON Schema string lengths are Unicode code points, not UTF-16 code units. */
    private static void profileString(String value) {
        if (value == null) throw new IllegalArgumentException("profile string is null");
        int length=value.codePointCount(0,value.length());
        if (length<1 || length>4096) throw new IllegalArgumentException("profile string length outside 1..4096");
    }
}
