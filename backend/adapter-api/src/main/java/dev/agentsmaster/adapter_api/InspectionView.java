package dev.agentsmaster.adapter_api;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Planned inspection view. QUEUED/RUNNING carry empty entries and the current status;
 * a failed job is a completed 200 query result with a fixed {@code errorCode}.
 * {@code binary} marks a READY preview whose bytes are not text, so no empty artifact
 * exists; {@code warnings} carries non-fatal diagnostics collected by the tool.
 */
public record InspectionView(UUID inspectionId, String status, InspectionOperation operation,
                             List<FileEntry> entries, String nextDirectoryAfter, UUID artifactId,
                             boolean truncated, String errorCode, Instant observedAt, String consistency,
                             boolean binary, List<String> warnings) {
    public InspectionView {
        Objects.requireNonNull(inspectionId, "inspectionId");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(operation, "operation");
        entries = entries == null ? List.of() : List.copyOf(entries);
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
    }
}
