package dev.agentsmaster.adapter_api;

import java.util.Objects;

/**
 * Planned public inspection request. {@code directoryAfter} is the last name of the previous
 * page in the same directory; it is not a content snapshot cursor.
 */
public record InspectionRequest(java.util.UUID sessionId, InspectionOperation operation,
                                String relativePath, String directoryAfter) {
    public InspectionRequest {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(operation, "operation");
    }
}
