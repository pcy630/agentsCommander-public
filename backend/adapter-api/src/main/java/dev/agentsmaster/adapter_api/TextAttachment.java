package dev.agentsmaster.adapter_api;

import java.util.Objects;
import java.util.UUID;

/** A verified, materialized UTF-8 attachment ready to become a native text input item. */
public record TextAttachment(UUID artifactId, String displayName, String sha256, String utf8Text) {
    public TextAttachment {
        Objects.requireNonNull(artifactId, "artifactId");
        Objects.requireNonNull(displayName, "displayName");
        if (displayName.indexOf('\n') >= 0 || displayName.indexOf('\r') >= 0 || displayName.indexOf('\0') >= 0)
            throw new IllegalArgumentException("displayName must not contain CR, LF or NUL");
        Objects.requireNonNull(sha256, "sha256");
        Objects.requireNonNull(utf8Text, "utf8Text");
    }
}
