package dev.agentsmaster.persistence.workflow.representation;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Fully validated frozen .4 ENTITY_UPSERTED envelope. Structural fields exactly match the raw row and
 * independent {@link ExpectedWorkflowScope}; the entity is a typed value, never a raw JSON tree.
 */
public record DecodedWorkflowEvent(
    int schemaVersion,
    UUID eventId,
    UUID hostId,
    UUID workflowId,
    long workflowSeq,
    UUID causationId,
    Instant occurredAt,
    String type,
    DecodedSnapshotEntity entity) {

    public DecodedWorkflowEvent {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(hostId, "hostId");
        Objects.requireNonNull(workflowId, "workflowId");
        Objects.requireNonNull(occurredAt, "occurredAt");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(entity, "entity");
    }

    /** Canonical decimal text of {@link #workflowSeq()}, as required by the .4 Seq schema. */
    public String workflowSeqValue() {
        return Long.toString(workflowSeq);
    }
}
