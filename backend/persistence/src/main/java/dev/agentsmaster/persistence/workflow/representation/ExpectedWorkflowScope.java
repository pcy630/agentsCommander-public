package dev.agentsmaster.persistence.workflow.representation;

import java.util.Objects;
import java.util.UUID;

/**
 * Independent trusted workflow scope supplied by the caller's same RR snapshot or same locked
 * transaction workflow row. It is never parsed from the raw envelope, a client header or a request
 * path, and a trusted installation context may only confirm the row host, never replace this value.
 *
 * <p>No hostId column is added to the event/Profile tables by this type.
 */
public record ExpectedWorkflowScope(UUID expectedHostId, UUID expectedProjectId, UUID expectedWorkflowId) {
    public ExpectedWorkflowScope {
        Objects.requireNonNull(expectedHostId, "expectedHostId");
        Objects.requireNonNull(expectedProjectId, "expectedProjectId");
        Objects.requireNonNull(expectedWorkflowId, "expectedWorkflowId");
    }
}
