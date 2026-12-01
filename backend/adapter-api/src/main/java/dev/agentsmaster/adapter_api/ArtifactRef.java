package dev.agentsmaster.adapter_api;

import java.util.*;
import java.time.Instant;
import tools.jackson.databind.JsonNode;
import dev.agentsmaster.domain.TaskState;
public record ArtifactRef(UUID artifactId, String storageKey, String mime, long sizeBytes) {
    public ArtifactRef {
        Objects.requireNonNull(artifactId,"artifactId");
        Objects.requireNonNull(storageKey,"storageKey");
        if(storageKey.isBlank()) throw new IllegalArgumentException("storageKey must not be blank");
        Objects.requireNonNull(mime,"mime");
        if(mime.isBlank()) throw new IllegalArgumentException("mime must not be blank");
        if(sizeBytes<0) throw new IllegalArgumentException("Size must be nonnegative");
    }
}
