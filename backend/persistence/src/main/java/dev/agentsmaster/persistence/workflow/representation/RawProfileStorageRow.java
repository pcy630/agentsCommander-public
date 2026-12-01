package dev.agentsmaster.persistence.workflow.representation;

import java.util.UUID;

/**
 * Unnormalized Profile row shape: every representation tag and both storage branches are carried
 * exactly as read from the database. The shared decoder checks the raw shape before any typed value
 * exists; adapters must not null out an unknown tag, drop a contradictory branch or pre-merge the
 * legacy/bytes columns.
 *
 * <p>{@code profileBytes} is defensively copied on the way in and out so a mutable array cannot be
 * changed after the raw row was created.
 */
public record RawProfileStorageRow(
    UUID profileId,
    UUID workflowId,
    String representation,
    String harness,
    String harnessVersion,
    String model,
    String acceptanceMode,
    String sanitizedFactsJson,
    byte[] profileBytes,
    String profileBytesSha256) {

    public RawProfileStorageRow {
        profileBytes = profileBytes == null ? null : profileBytes.clone();
    }

    @Override
    public byte[] profileBytes() {
        return profileBytes == null ? null : profileBytes.clone();
    }
}
