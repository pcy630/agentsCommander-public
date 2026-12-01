package dev.agentsmaster.adapter_api.driver;

import java.util.Locale;

/**
 * One file a turn carries, as the adapter needs it (production issue 3, T4).
 *
 * <p>This is a projection of a server-side upload, never a client-supplied path: {@code controlledPath}
 * is resolved by the workbench from the attachment row it bound to the run, so a caller of
 * {@link TurnIntent} cannot name a file the user never uploaded. The display name is kept beside it
 * because the native side is told what the file is called, while the file it reads is named by the
 * server.
 *
 * <p>{@code sha256} is null only for a reference written by the pre-upload path (V19 rows), which has no
 * digest to compare. A null digest is "not known", never "matches".
 */
public record TurnAttachment(Kind kind, String controlledPath, String fileName, String mime,
                             long sizeBytes, String sha256) {

    /** The three delivery classes the console accepts; the kind decides how a turn carries the file. */
    public enum Kind {
        /** PNG, JPEG or WebP: a native image block, not a path for the agent to read. */
        IMAGE("image"),
        /** Text or code: the agent reads the controlled path itself. */
        FILE("file"),
        /** ZIP and friends: stored opaque, never extracted by the workbench. */
        ARCHIVE("archive");

        private final String wire;

        Kind(String wire) { this.wire = wire; }

        /** The lowercase token the upload row and the API use. */
        public String wire() { return wire; }

        /** Only an exact token resolves; anything else is empty rather than a guessed class. */
        public static java.util.Optional<Kind> fromWire(String wire) {
            if (wire == null) return java.util.Optional.empty();
            for (Kind kind : values()) if (kind.wire.equals(wire.toLowerCase(Locale.ROOT)))
                return java.util.Optional.of(kind);
            return java.util.Optional.empty();
        }
    }

    public TurnAttachment {
        if (kind == null) throw new IllegalArgumentException("An attachment needs a kind");
        if (controlledPath == null || controlledPath.isBlank())
            throw new IllegalArgumentException("An attachment needs a controlled path");
        if (fileName == null || fileName.isBlank())
            throw new IllegalArgumentException("An attachment needs a display name");
        if (mime == null || mime.isBlank())
            throw new IllegalArgumentException("An attachment needs a media type");
        if (sizeBytes < 0) throw new IllegalArgumentException("An attachment size cannot be negative");
        if (sha256 != null && sha256.length() != 64)
            throw new IllegalArgumentException("An attachment digest is 64 hex characters");
    }

    /** True when the native side must be handed the bytes rather than a path it can read itself. */
    public boolean nativeImage() { return kind == Kind.IMAGE; }
}
