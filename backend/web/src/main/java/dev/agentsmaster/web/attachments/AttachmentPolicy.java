package dev.agentsmaster.web.attachments;

import dev.agentsmaster.persistence.RequestLimits;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The server-owned upload policy: the numbers and the type allowlist the console must not copy.
 *
 * <p>The type rule is "extension selects the candidate, bytes decide the rest". An image is only an
 * image when the signature of its head matches PNG, JPEG or WebP — a {@code .png} full of text is
 * refused rather than stored and later served as a picture. A text or code file must be valid UTF-8
 * throughout the file with no NUL, because the CLI will read it as text. Archives are stored opaque and
 * are never extracted here; every supported archive extension must match its container signature.
 *
 * <p>SVG is a text file: {@link Kind#kind()} is {@code file}, so the download route serves it as
 * {@code application/octet-stream} and no browser renders it as an active document.
 */
public record AttachmentPolicy(int maxFilesPerMessage, long maxFileBytes, long maxMessageBytes,
                               long maxImageBytes, long draftTtlSeconds, List<String> imageMimeTypes,
                               List<String> fileExtensions) {

    /**
     * The seven values are binding (production issue 3); a deployment may tune them at the source only.
     *
     * <p>The per-message count and the two totals are read from {@link RequestLimits}, which is where the
     * admission transaction enforces them: the endpoint that advertises a limit and the code that refuses
     * it must not be able to disagree.
     */
    public static final int FILES_PER_MESSAGE = RequestLimits.ATTACHMENTS_PER_MESSAGE;
    public static final long FILE_BYTES = 10_485_760L;
    public static final long MESSAGE_BYTES = RequestLimits.ATTACHMENT_BYTES_PER_MESSAGE;
    public static final long IMAGE_BYTES = RequestLimits.ATTACHMENT_IMAGE_BYTES_PER_MESSAGE;
    public static final long DRAFT_TTL_SECONDS = 86_400L;

    private static final Set<String> IMAGE_EXTENSIONS = Set.of(".png", ".jpg", ".jpeg", ".webp");
    private static final Set<String> ARCHIVE_EXTENSIONS = Set.of(".zip", ".tar", ".gz", ".tgz", ".7z", ".rar");

    /** The 44 entries of the contract, lowercase and with the dot, in the contract's own order. */
    private static final List<String> FILE_EXTENSIONS = List.of(
        ".zip", ".tar", ".gz", ".tgz", ".7z", ".rar",
        ".txt", ".md", ".markdown", ".json", ".yaml", ".yml", ".csv", ".log", ".xml", ".html", ".css",
        ".js", ".mjs", ".cjs", ".ts", ".tsx", ".jsx", ".py", ".java", ".kt", ".go", ".rs", ".c", ".h",
        ".cpp", ".hpp", ".cs", ".rb", ".php", ".sh", ".ps1", ".sql", ".toml", ".ini", ".conf", ".gradle",
        ".properties", ".svg");

    private static final List<String> IMAGE_MIME_TYPES = List.of("image/png", "image/jpeg", "image/webp");

    public AttachmentPolicy {
        imageMimeTypes = List.copyOf(imageMimeTypes);
        fileExtensions = List.copyOf(fileExtensions);
    }

    /** The one instance every caller reads; a record of immutable lists is safe to share. */
    public static final AttachmentPolicy STANDARD = new AttachmentPolicy(FILES_PER_MESSAGE, FILE_BYTES,
        MESSAGE_BYTES, IMAGE_BYTES, DRAFT_TTL_SECONDS, IMAGE_MIME_TYPES, FILE_EXTENSIONS);

    public static AttachmentPolicy standard() { return STANDARD; }

    /** What one accepted file is, as the adapter needs it: the kind decides delivery, the mime the route. */
    public record Kind(String kind, String mime) {}

    /**
     * The candidate type of one file, or null when the server refuses it.
     *
     * @param fileName the display name; only its extension is read
     * @param head     signature bytes; for text this overload treats them as the complete content
     */
    public Kind classify(String fileName, byte[] head) {
        return classify(fileName, head, isText(head == null ? new byte[0] : head));
    }

    /** The text verdict is obtained by streaming the entire staged file, not just its signature sample. */
    public Kind classify(String fileName, byte[] head, boolean validUtf8Text) {
        String extension = extension(fileName);
        byte[] bytes = head == null ? new byte[0] : head;

        if (IMAGE_EXTENSIONS.contains(extension)) {
            String mime = imageMime(bytes);
            return mime == null ? null : new Kind("image", mime);
        }
        if (ARCHIVE_EXTENSIONS.contains(extension)) {
            if (!archive(extension, bytes)) return null;
            return new Kind("archive", archiveMime(extension));
        }
        if (fileExtensions.contains(extension) && validUtf8Text) {
            return new Kind("file", textMime(extension));
        }
        return null;
    }

    public static String extension(String fileName) {
        if (fileName == null) return "";
        int dot = fileName.lastIndexOf('.');
        return dot < 0 ? "" : fileName.substring(dot).toLowerCase(Locale.ROOT);
    }

    /**
     * A PNG, JPEG or WebP signature, or null. The declared content type is never consulted: the bytes
     * are the only statement about what the file is, and a name that claims an image but does not carry
     * one is refused by the caller.
     */
    private static String imageMime(byte[] head) {
        if (starts(head, 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A)) return "image/png";
        if (head.length >= 3 && (head[0] & 0xFF) == 0xFF && (head[1] & 0xFF) == 0xD8
            && (head[2] & 0xFF) == 0xFF) return "image/jpeg";
        if (head.length >= 12 && starts(head, 'R', 'I', 'F', 'F')
            && head[8] == 'W' && head[9] == 'E' && head[10] == 'B' && head[11] == 'P') return "image/webp";
        return null;
    }

    private static boolean zip(byte[] head) {
        return starts(head, 'P', 'K', 0x03, 0x04) || starts(head, 'P', 'K', 0x05, 0x06)
            || starts(head, 'P', 'K', 0x07, 0x08);
    }

    private static boolean archive(String extension, byte[] head) {
        return switch (extension) {
            case ".zip" -> zip(head);
            case ".gz", ".tgz" -> head.length >= 10 && starts(head, 0x1f, 0x8b, 8)
                && (head[3] & 0xe0) == 0;
            case ".7z" -> starts(head, 0x37, 0x7a, 0xbc, 0xaf, 0x27, 0x1c);
            case ".rar" -> starts(head, 'R', 'a', 'r', '!', 0x1a, 7, 0)
                || starts(head, 'R', 'a', 'r', '!', 0x1a, 7, 1, 0);
            case ".tar" -> tar(head);
            default -> false;
        };
    }

    /** TAR has no universal magic (V7 predates ustar); its first 512-byte header has an octal checksum. */
    private static boolean tar(byte[] head) {
        if (head.length < 512) return false;
        boolean empty = true;
        for (int i = 0; i < 512; i++) if (head[i] != 0) { empty = false; break; }
        if (empty) {
            if (head.length < 1024) return false;
            for (int i = 512; i < 1024; i++) if (head[i] != 0) return false;
            return true;
        }
        String checksum = new String(head, 148, 8, StandardCharsets.US_ASCII).replace('\0', ' ').trim();
        if (!checksum.matches("[0-7]{1,7}")) return false;
        long expected = Long.parseLong(checksum, 8);
        long actual = 0;
        for (int i = 0; i < 512; i++) actual += i >= 148 && i < 156 ? 32 : head[i] & 255;
        return actual == expected;
    }

    private static boolean starts(byte[] head, int... signature) {
        if (head.length < signature.length) return false;
        for (int index = 0; index < signature.length; index++) {
            if ((head[index] & 0xFF) != (signature[index] & 0xFF)) return false;
        }
        return true;
    }

    /**
     * Strict UTF-8 for callers supplying a complete byte array. Uploads use the full streaming verdict
     * instead, so a signature sample ending inside a valid character cannot reject the file.
     */
    private static boolean isText(byte[] head) {
        for (byte value : head) if (value == 0) return false;
        var decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            decoder.decode(ByteBuffer.wrap(head));
            return true;
        } catch (CharacterCodingException invalid) {
            return false;
        }
    }

    private static String archiveMime(String extension) {
        return switch (extension) {
            case ".zip" -> "application/zip";
            case ".tar" -> "application/x-tar";
            case ".gz", ".tgz" -> "application/gzip";
            case ".7z" -> "application/x-7z-compressed";
            case ".rar" -> "application/vnd.rar";
            default -> "application/octet-stream";
        };
    }

    private static String textMime(String extension) {
        return switch (extension) {
            case ".md", ".markdown" -> "text/markdown";
            case ".json" -> "application/json";
            case ".yaml", ".yml" -> "application/yaml";
            case ".csv" -> "text/csv";
            case ".xml" -> "application/xml";
            case ".html" -> "text/html";
            case ".css" -> "text/css";
            case ".js", ".mjs", ".cjs" -> "text/javascript";
            case ".svg" -> "image/svg+xml";
            case ".toml" -> "application/toml";
            default -> "text/plain";
        };
    }
}
