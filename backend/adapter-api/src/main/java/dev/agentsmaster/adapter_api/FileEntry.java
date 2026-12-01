package dev.agentsmaster.adapter_api;

import java.time.Instant;
import java.util.Objects;

/** One directory entry. {@code type} is one of directory, file or unsupported. */
public record FileEntry(String relativePath, String name, String type,
                        long sizeBytes, Instant modifiedAt) {
    public FileEntry {
        Objects.requireNonNull(relativePath, "relativePath");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(type, "type");
        if (sizeBytes < 0) throw new IllegalArgumentException("sizeBytes must be nonnegative");
        Objects.requireNonNull(modifiedAt, "modifiedAt");
    }
}
