package dev.agentsmaster.runner.run;

import dev.agentsmaster.adapter_api.driver.TurnAttachment;
import dev.agentsmaster.persistence.AttachmentRepository;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * Resolves a run's stored attachment references into the controlled paths a driver may read (design §5.5).
 *
 * <p>This runs before the run gate opens and before the supervisor is asked for a process, and that timing
 * is the point. A file that was deleted, renamed, truncated or replaced between admission and dispatch must
 * fail the turn <em>here</em>: if the turn were sent anyway, the model would answer a message that is not
 * the one the user wrote, and the native side would have no way to tell that a file was meant to be part of
 * it. Dropping an unreadable file and sending the text alone is exactly the silent downgrade this class
 * exists to prevent — refusing is always better than dispatching something else.
 *
 * <p>Nothing here decides how a file travels: the kind is copied from the row and the adapter chooses a
 * native image block, a path or an opaque archive. The resolver only proves that the bytes it hands over
 * are the bytes that were admitted. The row never authorises a path by itself, so the stored key must land
 * inside the configured root; the size must match what the upload recorded; and when a digest is known the
 * bytes must hash to it. A null digest is "written before uploads existed" (V19 rows), never "matches".
 *
 * <p>Pure by design: no Spring, no SQL, no logging. Every refusal carries one lowercase token that becomes
 * the run's native outcome, while the message beside it names the offending file for the operator log.
 */
public final class RunAttachments {
    /** A run cannot prove any file is controlled when the installation configured no absolute root. */
    private static final String ROOT_UNCONFIGURED = "attachment_root_unconfigured";

    /** The row's key is not inside the attachment root; the root, not the row, decides what is readable. */
    private static final String PATH_OUTSIDE_ROOT = "attachment_path_outside_root";

    /** Nothing readable exists at the stored key: deleted, renamed, a directory, or unreadable bytes. */
    private static final String MISSING = "attachment_missing";

    /** The bytes on disk are not the number of bytes the upload admitted. */
    private static final String SIZE_MISMATCH = "attachment_size_mismatch";

    /** The bytes on disk are not the bytes the upload admitted. */
    private static final String DIGEST_MISMATCH = "attachment_digest_mismatch";

    /** The display name is not one path segment, so it cannot be shown to the native side as a file. */
    private static final String NAME_INVALID = "attachment_name_invalid";

    /** The stored kind is not one of the delivery classes the contract knows. */
    private static final String KIND_UNKNOWN = "attachment_kind_unknown";

    private RunAttachments() {}

    /**
     * The ordered attachments of one run, ready to be carried by a {@code TurnIntent}.
     *
     * <p>Order is the user's: the rows arrive ordered by {@code ordinal} and the result keeps that order,
     * because a native side that renders files in another order would show a different message than the
     * one that was admitted.
     *
     * @param rows       the run's attachment rows, already ordered; null or empty means a text-only turn
     * @param root       the absolute directory every controlled path must stay inside
     * @param providerId the provider the turn is about to be sent to; names the receiver in a refusal
     * @return an immutable list, empty when the run has no files
     * @throws Refused with one lowercase reason token when any file cannot be proven to be the admitted one
     */
    public static List<TurnAttachment> resolve(List<AttachmentRepository.Attachment> rows, Path root,
                                               String providerId) {
        if (rows == null || rows.isEmpty()) return List.of();
        Path confinedRoot = confinedRoot(root);
        List<TurnAttachment> resolved = new ArrayList<>(rows.size());
        for (AttachmentRepository.Attachment row : rows)
            resolved.add(resolve(row, confinedRoot, providerId));
        return List.copyOf(resolved);
    }

    /** Every path is checked against a normalized absolute root, never against the row's own claim. */
    private static Path confinedRoot(Path root) {
        if (root == null || !root.isAbsolute())
            throw refusal(ROOT_UNCONFIGURED, null, null,
                "the configured attachment root is not an absolute path");
        return root.normalize();
    }

    private static TurnAttachment resolve(AttachmentRepository.Attachment row, Path root, String providerId) {
        Path file = storedFile(row, providerId);
        String name = row.fileName();
        if (!file.startsWith(root))
            throw refusal(PATH_OUTSIDE_ROOT, name, providerId, "the stored key leaves the attachment root");
        // A directory, a vanished file and an unreadable one are one fact here: the bytes cannot be handed
        // over. Reading them also proves the driver's later open is not the first time anyone looked.
        if (!Files.isRegularFile(file) || !Files.isReadable(file))
            throw refusal(MISSING, name, providerId, "no readable regular file exists at the stored key");
        long size;
        try {
            size = Files.size(file);
        } catch (IOException unreadable) {
            throw refusal(MISSING, name, providerId, "the stored file cannot be measured: " + unreadable);
        }
        if (size != row.sizeBytes())
            throw refusal(SIZE_MISMATCH, name, providerId,
                "the stored file is " + size + " bytes, the admitted one was " + row.sizeBytes());
        if (row.sha256() != null && !row.sha256().equalsIgnoreCase(sha256(file, name, providerId)))
            throw refusal(DIGEST_MISMATCH, name, providerId, "the stored bytes are not the admitted bytes");
        String fileName = oneSegment(name, providerId);
        var kind = TurnAttachment.Kind.fromWire(row.kind())
            .orElseThrow(() -> refusal(KIND_UNKNOWN, fileName, providerId,
                "the stored kind '" + row.kind() + "' is not a delivery class"));
        return new TurnAttachment(kind, file.toString(), fileName, row.mime(), size, row.sha256());
    }

    /** The absolute stored path, or a refusal: a key that cannot name a file cannot name an admitted one. */
    private static Path storedFile(AttachmentRepository.Attachment row, String providerId) {
        String key = row.storageKey();
        if (key == null || key.isBlank())
            throw refusal(MISSING, row.fileName(), providerId, "the row names no stored file");
        try {
            return Path.of(key).toAbsolutePath().normalize();
        } catch (InvalidPathException malformed) {
            throw refusal(MISSING, row.fileName(), providerId, "the stored key is not a usable path");
        }
    }

    /** A display name is one segment: separators or a traversal name would describe another file. */
    private static String oneSegment(String name, String providerId) {
        if (name == null || name.isBlank() || ".".equals(name) || "..".equals(name)
            || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0)
            throw refusal(NAME_INVALID, name, providerId, "the display name is not one path segment");
        return name;
    }

    private static String sha256(Path file, String name, String providerId) {
        try (InputStream bytes = Files.newInputStream(file)) {
            var digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            int read;
            while ((read = bytes.read(buffer)) > 0) digest.update(buffer, 0, read);
            return HexFormat.of().formatHex(digest.digest());
        } catch (IOException | NoSuchAlgorithmException unreadable) {
            throw refusal(MISSING, name, providerId, "the stored bytes cannot be read: " + unreadable);
        }
    }

    private static Refused refusal(String reason, String fileName, String providerId, String detail) {
        String file = fileName == null ? "<unnamed>" : "'" + fileName + "'";
        String receiver = providerId == null ? "an unknown provider" : providerId;
        return new Refused(reason,
            "attachment " + file + " refused for " + receiver + " (" + reason + "): " + detail);
    }

    /**
     * A turn that cannot carry what the user attached.
     *
     * <p>{@link #reason} is the token stored as the run's native outcome; the message is for the log and
     * names the file, so an operator can tell "the upload was deleted" from "the root is misconfigured"
     * without reading the row.
     */
    public static final class Refused extends RuntimeException {
        public final String reason;

        private Refused(String reason, String message) {
            super(message);
            this.reason = reason;
        }
    }
}
