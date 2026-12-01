package dev.agentsmaster.web;

import java.time.Instant;
import java.util.UUID;

/** Host-issued assignment identity, scoped to one frozen candidate revision. */
public record WorkflowQaIdentity(UUID assignmentId, UUID projectId, UUID workflowId, UUID resultId,
                                 long candidateRevision, Instant expiresAt) {}
