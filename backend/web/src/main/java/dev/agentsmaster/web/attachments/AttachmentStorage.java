package dev.agentsmaster.web.attachments;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.persistence.RepositoryException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Where an uploaded file lives on disk (production issue 3).
 *
 * <p>The root is deployment configuration ({@code agentsmaster.attachments.dir}). A blank root is not a
 * reason to fall back to the working directory: upload, read and delete answer
 * {@link ErrorCode#RUNTIME_UNAVAILABLE} instead, because writing attachments next to whatever the
 * process happened to start in would put user files somewhere nobody backs up or cleans.
 *
 * <p>A file is written to {@code <root>/.staging/<uploadId>.part}, hashed while it is copied, and is
 * moved into {@code <root>/<conversationId>/<uploadId>/<fileName>} only after its type was accepted. The
 * stored name is the display name, so the path is readable by an operator; it is never taken from a
 * request without passing {@link #fileName(String)} first, and it is never returned by an API.
 */
public final class AttachmentStorage {

    /** Enough bytes for every supported container signature. Text is validated as a complete stream. */
    private static final int HEAD_BYTES = 8192;

    /**
     * The display name is also the last path segment, so it is bounded by what a filesystem accepts:
     * 200 characters is far inside NAME_MAX on every platform, and 255 UTF-8 bytes is the byte ceiling
     * a name may not cross (a few CJK characters reach it long before 200 characters do).
     */
    private static final int MAX_NAME_CHARS = 200;
    private static final int MAX_NAME_BYTES = 255;

    /** Windows resolves these to devices, with or without an extension, in any case. */
    private static final Set<String> WINDOWS_DEVICE_NAMES = Set.of(
        "CON", "PRN", "AUX", "NUL",
        "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
        "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9");

    private final Path root;

    public AttachmentStorage(String directory) {
        String configured = directory == null ? "" : directory.trim();
        this.root = configured.isEmpty() ? null : Path.of(configured).toAbsolutePath().normalize();
    }

    public boolean configured() { return root != null; }

    /** The configured root, or the contract's "this deployment cannot store files" answer. */
    public Path root() {
        if (root == null)
            throw new RepositoryException(ErrorCode.RUNTIME_UNAVAILABLE);
        return root;
    }

    public Path stagingDirectory() { return root().resolve(".staging"); }

    public Path stagingFile(UUID uploadId) { return stagingDirectory().resolve(uploadId + ".part"); }

    /**
     * The uploaded content while it is still a partial file: its length, digest and head, which are the
     * three facts classification and the stored row are built from.
     */
    public record Staged(Path file, long sizeBytes, String sha256, byte[] head) {}

    /**
     * Copies one request body into the staging area, counting bytes and SHA-256 as it goes.
     *
     * <p>The size limit is enforced on the observed count, not on the declared length: a client cannot
     * make a file shorter by lying about it. The moment the count passes the policy's per-file limit the
     * copy stops and the partial file is removed, so a refused upload leaves nothing behind.
     *
     * @throws RepositoryException {@code PAYLOAD_TOO_LARGE} over {@code limit}; {@code RUNTIME_UNAVAILABLE}
     *                             when the storage cannot be written
     */
    public Staged stage(UUID uploadId, InputStream content, long limit) {
        Path partial = stagingFile(uploadId);
        try {
            Files.createDirectories(partial.getParent());
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] head = new byte[HEAD_BYTES];
            int headLength = 0;
            long total = 0;
            try (OutputStream sink = Files.newOutputStream(partial,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
                byte[] buffer = new byte[64 * 1024];
                for (int read; (read = content.read(buffer)) >= 0; ) {
                    if (read == 0) continue;
                    total += read;
                    if (total > limit) throw new RepositoryException(ErrorCode.PAYLOAD_TOO_LARGE);
                    if (headLength < head.length) {
                        int copy = Math.min(read, head.length - headLength);
                        System.arraycopy(buffer, 0, head, headLength, copy);
                        headLength += copy;
                    }
                    digest.update(buffer, 0, read);
                    sink.write(buffer, 0, read);
                }
            }
            return new Staged(partial, total, HexFormat.of().formatHex(digest.digest()),
                Arrays.copyOf(head, headLength));
        } catch (RepositoryException refused) {
            discard(partial);
            throw refused;
        } catch (IOException | NoSuchAlgorithmException failed) {
            discard(partial);
            throw new RepositoryException(ErrorCode.RUNTIME_UNAVAILABLE);
        }
    }

    /**
     * Moves a staged file into its final directory and returns the path the row stores.
     *
     * <p>Staging and the final directory are under the same root, so the rename is atomic and a reader
     * never sees a half-written attachment. {@code fileName} must already have passed
     * {@link #fileName(String)}; the check is repeated here because this method turns a string into a
     * path segment.
     */
    public Path publish(UUID conversationId, UUID uploadId, String fileName) {
        Path target = destination(conversationId, uploadId, fileName);
        Path directory = target.getParent();
        try {
            Files.createDirectories(directory);
            Path staged = stagingFile(uploadId);
            try {
                Files.move(staged, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException crossDevice) {
                Files.move(staged, target, StandardCopyOption.REPLACE_EXISTING);
            }
            return target;
        } catch (IOException failed) {
            discard(stagingFile(uploadId));
            throw new RepositoryException(ErrorCode.RUNTIME_UNAVAILABLE);
        }
    }

    /** The server-owned path is known before the short quota reservation/publish transaction starts. */
    public Path destination(UUID conversationId, UUID uploadId, String fileName) {
        String name = fileName(fileName);
        Path directory = root().resolve(conversationId.toString()).resolve(uploadId.toString());
        Path target = directory.resolve(name);
        if (!directory.equals(target.getParent()))
            throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        return target;
    }

    /** Bounded-memory validation, with strict decoder EOF handling and NUL checks beyond the head. */
    public boolean isUtf8Text(Path staged) {
        var decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
        try (var reader = new InputStreamReader(Files.newInputStream(staged), decoder)) {
            char[] buffer = new char[8192];
            for (int read; (read = reader.read(buffer)) != -1; )
                for (int i = 0; i < read; i++) if (buffer[i] == 0) return false;
            return true;
        } catch (CharacterCodingException invalid) {
            return false;
        } catch (IOException unavailable) {
            throw new RepositoryException(ErrorCode.RUNTIME_UNAVAILABLE);
        }
    }

    /**
     * The stored path of one attachment, if the server can read it right now.
     *
     * <p>The path comes from the row, not from the request, and it must still be under the configured
     * root: a row that points elsewhere is treated as missing rather than as permission to read it.
     *
     * @throws RepositoryException {@code NOT_FOUND} when the file is absent, unreadable or outside the root
     */
    public Path readable(String storageKey) {
        Path file;
        try {
            file = Path.of(storageKey).toAbsolutePath().normalize();
        } catch (InvalidPathException unparsable) {
            throw new RepositoryException(ErrorCode.NOT_FOUND);
        }
        if (!file.startsWith(root()) || !Files.isRegularFile(file) || !Files.isReadable(file))
            throw new RepositoryException(ErrorCode.NOT_FOUND);
        return file;
    }

    /** Removes one stored file and the empty directories above it; true when nothing is left behind. */
    public boolean delete(String storageKey) {
        Path file;
        try {
            file = Path.of(storageKey).toAbsolutePath().normalize();
        } catch (InvalidPathException unparsable) {
            return false;
        }
        if (!file.startsWith(root())) return false;
        try {
            Files.deleteIfExists(file);
            prune(file.getParent());
            return true;
        } catch (IOException failed) {
            return false;
        }
    }

    /** Best effort: a partial file that cannot be removed is an orphan, not a failed request. */
    public void discard(Path partial) {
        if (partial == null) return;
        try {
            Files.deleteIfExists(partial);
        } catch (IOException ignored) {
            // The sweeper and the operator own the orphan; the caller's answer is already decided.
        }
    }

    private void prune(Path directory) {
        Path boundary = root();
        for (Path current = directory; current != null && current.startsWith(boundary)
                && !current.equals(boundary); current = current.getParent()) {
            try (var entries = Files.list(current)) {
                if (entries.findAny().isPresent()) return;
            } catch (IOException unreadable) {
                return;
            }
            try {
                Files.deleteIfExists(current);
            } catch (IOException notEmpty) {
                return;
            }
        }
    }

    /**
     * One display name, checked as a single path segment.
     *
     * <p>The name is shown to the user and used as the last path element, so both jobs need the same
     * guarantee: no separator, no control character, not one of the two names that address a directory,
     * inside the character and byte bounds a filesystem accepts, and not a name a Windows host would
     * resolve to a device. Anything else is refused before a byte is written, so a refused name is a
     * 400 and never a filesystem error surfacing as 503.
     */
    public static String fileName(String fileName) {
        if (fileName == null) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        String name = fileName;
        if (name.isBlank() || name.length() > MAX_NAME_CHARS
            || name.getBytes(StandardCharsets.UTF_8).length > MAX_NAME_BYTES)
            throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        if (name.indexOf('\0') >= 0 || name.indexOf('\r') >= 0 || name.indexOf('\n') >= 0
            || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0)
            throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        if (name.equals(".") || name.equals("..")) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        // Windows silently strips a trailing dot or space; the name the user sees would then differ
        // from the name on disk, and two distinct requests could collide on one file.
        if (name.endsWith(".") || name.endsWith(" ")) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        if (isWindowsDeviceName(name)) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        try {
            Path segment = Path.of(name);
            // A drive letter or a multi-element path is not one display name, whatever the platform.
            if (segment.isAbsolute() || segment.getNameCount() != 1 || segment.getRoot() != null)
                throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        } catch (InvalidPathException unparsable) {
            throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        }
        return name;
    }

    /** {@code CON.txt} addresses the console device on Windows just as {@code CON} does. */
    private static boolean isWindowsDeviceName(String name) {
        int dot = name.indexOf('.');
        String stem = (dot < 0 ? name : name.substring(0, dot)).strip();
        return !stem.isEmpty() && WINDOWS_DEVICE_NAMES.contains(stem.toUpperCase(Locale.ROOT));
    }
}
