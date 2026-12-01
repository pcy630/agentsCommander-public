package dev.agentsmaster.adapter_api;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * An immutable page of a READY diff artifact. {@code continuesLine} is true only when a single
 * line was split at a codepoint boundary; {@code truncated} is the artifact-level output limit.
 */
public record DiffPage(UUID artifactId, String text, String nextCursor,
                       boolean truncated, boolean continuesLine, List<String> warnings) {
    public DiffPage {
        Objects.requireNonNull(artifactId, "artifactId");
        Objects.requireNonNull(text, "text");
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
    }
}
