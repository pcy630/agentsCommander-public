package dev.agentsmaster.adapter_api;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Planned owned artifact metadata. Never exposes the internal storage key. */
public record ArtifactView(UUID artifactId, String displayName, String mime, long sizeBytes,
                           String sha256, UUID workspaceCopyId, UUID sessionId,
                           String status, Instant expiresAt) {
    public ArtifactView {
        Objects.requireNonNull(artifactId, "artifactId");
        Objects.requireNonNull(displayName, "displayName");
        Objects.requireNonNull(mime, "mime");
        if (sizeBytes < 0) throw new IllegalArgumentException("sizeBytes must be nonnegative");
        Objects.requireNonNull(status, "status");
    }
}
