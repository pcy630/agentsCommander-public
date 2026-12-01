package dev.agentsmaster.adapter_api;

import java.util.Objects;

/**
 * The one correlation that ties a dispatched turn to its native or client-side identity.
 *
 * <p>{@code Origin} is fixed and the two origins are never merged. For {@code NATIVE_TURN} the
 * correlation is the native runtime's own turn id, carried as the bare token. For
 * {@code CLIENT_JSON_RPC} the correlation is the client's request id carried as its JSON-encoded
 * value — the number {@code 0} encodes as {@code 0} and the string {@code "0"} as {@code "0"} — so
 * the two JSON-RPC identities stay distinct end to end (T06 binds its producers to this encoding).
 * The correlation is frozen before any native result arrives so a crash can reconcile by identity
 * instead of by guesswork.</p>
 */
public record TurnIdentity(String correlationId, Origin origin) {
    public enum Origin { NATIVE_TURN, CLIENT_JSON_RPC }

    public TurnIdentity {
        Objects.requireNonNull(correlationId, "correlationId");
        if (correlationId.isBlank()) throw new IllegalArgumentException("correlationId must not be blank");
        if (correlationId.indexOf('\0') >= 0) throw new IllegalArgumentException("correlationId must not contain NUL");
        Objects.requireNonNull(origin, "origin");
    }
}
