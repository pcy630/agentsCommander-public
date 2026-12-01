package dev.agentsmaster.persistence;

import java.util.UUID;
import dev.agentsmaster.adapter_api.ErrorCode;

public final class RequestLimits {
    private RequestLimits() {}

    /**
     * How many files one message may carry, and how many bytes they may total.
     *
     * <p>These live here, next to the admission transaction that enforces them, and the upload policy the
     * console reads is built from them ({@code AttachmentPolicy}): a limit that one layer advertises and
     * another does not enforce is a promise the API cannot keep.
     */
    public static final int ATTACHMENTS_PER_MESSAGE = 8;

    /** The whole message's files together; eight 10 MiB files do not fit in one turn. */
    public static final long ATTACHMENT_BYTES_PER_MESSAGE = 33_554_432L;

    /** Images travel inline in an ACP frame, so their total is bounded separately from the file total. */
    public static final long ATTACHMENT_IMAGE_BYTES_PER_MESSAGE = 4_194_304L;

    public static void key(String key) { text(key, 200); }
    public static void text(String value, int maximum) {
        if (value == null || value.isBlank() || value.length() > maximum || value.indexOf('\0') >= 0)
            throw new RepositoryException(ErrorCode.INVALID_REQUEST);
    }

    /**
     * The same shape check for a field that may be empty: an attachment-only turn carries no text, so
     * "blank" is a legal value here. Null is still refused — a missing value is not an empty one — and the
     * length cap and the NUL check are unchanged. Whether an empty value is acceptable <em>for the request
     * as a whole</em> is decided where the other facts are visible (the admission transaction).
     */
    public static void textAllowEmpty(String value, int maximum) {
        if (value == null || value.length() > maximum || value.indexOf('\0') >= 0)
            throw new RepositoryException(ErrorCode.INVALID_REQUEST);
    }
    public static void id(UUID id) { if (id == null) throw new RepositoryException(ErrorCode.INVALID_REQUEST); }
    public static void page(int limit) { if (limit < 1 || limit > 100) throw new RepositoryException(ErrorCode.INVALID_REQUEST); }
}
