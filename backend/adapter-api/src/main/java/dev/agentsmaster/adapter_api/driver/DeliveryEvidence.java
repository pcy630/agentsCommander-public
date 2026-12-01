package dev.agentsmaster.adapter_api.driver;

/**
 * What is known about one attempt to put a message into the CLI.
 *
 * <p>The four kinds exist because "sent" is not one fact. A protocol that answers with a native turn id
 * proved the model received the turn; a protocol whose only answer is the turn's own result proved
 * nothing beyond the bytes having been written; an explicit rejection is a refusal; and a failed or
 * expired write is an unknown outcome that must never be retried automatically (design §9.1).
 */
public record DeliveryEvidence(Kind kind, String reference, String detail) {

    public enum Kind {
        /** The protocol itself acknowledged the turn and handed back its native identity. */
        NATIVE_ACK,
        /** The frame was fully written; the protocol has no separate admission answer. */
        WRITTEN,
        /** The CLI explicitly refused the turn. */
        REFUSED,
        /** Admission or delivery could not be proven; the outcome is unknown, not failed. */
        UNKNOWN
    }

    public DeliveryEvidence {
        if (kind == null) throw new IllegalArgumentException("kind is required");
    }

    public static DeliveryEvidence nativeAck(String reference) { return new DeliveryEvidence(Kind.NATIVE_ACK, reference, null); }

    public static DeliveryEvidence written(String correlation) { return new DeliveryEvidence(Kind.WRITTEN, correlation, null); }

    public static DeliveryEvidence refused(String detail) { return new DeliveryEvidence(Kind.REFUSED, null, detail); }

    public static DeliveryEvidence unknown(String detail) { return new DeliveryEvidence(Kind.UNKNOWN, null, detail); }

    /** True when the model certainly received the turn, so a retry would duplicate it. */
    public boolean proven() { return kind == Kind.NATIVE_ACK || kind == Kind.WRITTEN; }
}
