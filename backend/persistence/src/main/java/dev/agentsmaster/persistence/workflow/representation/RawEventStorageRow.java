package dev.agentsmaster.persistence.workflow.representation;

import java.time.Instant;
import java.util.UUID;

/**
 * Unnormalized workflow event row shape: payload format tag, the JSONB text, the bytes branch and
 * its exact-byte hash are all preserved as read. {@code payloadEntityKind} is intentionally nullable:
 * a null kind is a value on the JSONB branch, not an absent field; the decoder rejects a null kind on
 * the bytes branch.
 *
 * <p>{@code eventBytes} is defensively copied on the way in and out.
 */
public record RawEventStorageRow(
    UUID workflowId,
    long workflowSeq,
    UUID eventId,
    UUID causationId,
    Instant occurredAt,
    String payloadFormat,
    String payloadEntityKind,
    String eventJson,
    byte[] eventBytes,
    String eventBytesSha256) {

    public RawEventStorageRow {
        eventBytes = eventBytes == null ? null : eventBytes.clone();
    }

    @Override
    public byte[] eventBytes() {
        return eventBytes == null ? null : eventBytes.clone();
    }
}
