package dev.agentsmaster.adapter_api.driver;

import java.util.List;

/**
 * One user turn to send to an already opened session.
 *
 * <p>A turn is text, files, or both: an attachment-only message is a real user message (production issue
 * 3), so the emptiness rule is "at least one of them", not "text is required". The list is immutable and
 * ordered — the order is the one the user attached the files in, and a native side that renders them in
 * another order would show a different message than the one that was admitted.
 */
public record TurnIntent(String nativeSessionId, String text, List<TurnAttachment> attachments) {

    public TurnIntent {
        if (nativeSessionId == null || nativeSessionId.isBlank())
            throw new IllegalArgumentException("A turn needs a bound native session");
        text = text == null ? "" : text;
        attachments = attachments == null ? List.of() : List.copyOf(attachments);
        if (text.isBlank() && attachments.isEmpty())
            throw new IllegalArgumentException("A turn needs text or a file");
    }

    /** The text-only shape every pre-attachment caller used; its meaning is unchanged. */
    public TurnIntent(String nativeSessionId, String text) {
        this(nativeSessionId, text, List.of());
    }

    public boolean hasAttachments() { return !attachments.isEmpty(); }

    /** True when the native side must be given image bytes instead of a path to read. */
    public boolean hasNativeImages() {
        for (TurnAttachment attachment : attachments) if (attachment.nativeImage()) return true;
        return false;
    }
}
