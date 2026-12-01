package dev.agentsmaster.adapter_api;

import java.util.*;
import java.time.Instant;
import tools.jackson.databind.JsonNode;
import dev.agentsmaster.domain.TaskState;
/**
 * The native acknowledgment of one dispatched turn. {@code identity} names the correlation and its
 * origin; {@code deliveryEvidence} is fixed to {@code native_ack} (the native runtime acknowledged
 * the turn) or {@code written} (the request bytes were fully written to the native transport, which
 * is transport admission, never a native execution confirmation). A null identity/evidence is a
 * legacy Codex receipt whose correlation is derived by the journal, never invented by the adapter.
 *
 * <p>A {@code written} receipt therefore carries no native turn id at all: the transport that only
 * proves admission has no native turn id to report, and fabricating one would make a client-owned
 * request id look like a native identity. Its correlation is the client JSON-RPC request id, encoded
 * as the JSON value the client owns — the number {@code 0} encodes as {@code 0} and the string
 * {@code "0"} as {@code "0"} — so the two identities never merge.</p>
 */
public record TurnReceipt(String nativeTurnId, String nativeRequestId, TurnIdentity identity, String deliveryEvidence) {
    public static final String EVIDENCE_NATIVE_ACK = "native_ack";
    public static final String EVIDENCE_WRITTEN = "written";
    public TurnReceipt {
        if (deliveryEvidence != null && !deliveryEvidence.equals(EVIDENCE_NATIVE_ACK) && !deliveryEvidence.equals(EVIDENCE_WRITTEN))
            throw new IllegalArgumentException("deliveryEvidence must be native_ack or written");
        if (EVIDENCE_WRITTEN.equals(deliveryEvidence)) {
            if (identity == null) throw new IllegalArgumentException("A written receipt carries the client JSON-RPC correlation");
            if (identity.origin() != TurnIdentity.Origin.CLIENT_JSON_RPC)
                throw new IllegalArgumentException("A written receipt correlates by CLIENT_JSON_RPC");
            if (nativeTurnId != null) throw new IllegalArgumentException("A written receipt never fabricates a native turn id");
        }
        // The two origins are never mixed: a client-correlated turn has no native identity at all, and a
        // native turn is acknowledged by its native receipt rather than by a mere write. Rejecting the
        // contradictory combinations here keeps a persisted attempt from ever carrying both.
        if (identity != null && identity.origin() == TurnIdentity.Origin.CLIENT_JSON_RPC) {
            if (nativeTurnId != null) throw new IllegalArgumentException("A client-correlated turn has no native turn id");
            if (!EVIDENCE_WRITTEN.equals(deliveryEvidence))
                throw new IllegalArgumentException("A client-correlated turn is admitted by the write, nothing else");
        }
    }
    /**
     * Transport admission of an ACP turn: the prompt bytes reached the native transport, no native
     * acknowledgment exists. Callers must not read native execution confirmation out of this.
     */
    public static TurnReceipt written(TurnIdentity identity) {
        return new TurnReceipt(null, null, identity, EVIDENCE_WRITTEN);
    }
    /** Legacy two-field form kept for existing Codex callers; identity/evidence stay unset. */
    public TurnReceipt(String nativeTurnId, String nativeRequestId) { this(nativeTurnId, nativeRequestId, null, null); }
}
