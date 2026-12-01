package dev.agentsmaster.persistence;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;
import dev.agentsmaster.adapter_api.ErrorCode;

/** Opaque keyset cursor bound to the actor and query; it never grants resource access. */
final class PageCursor {
    static String encode(UUID actor, String scope, UUID last) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString((actor + ":" + scope + ":" + last).getBytes(StandardCharsets.UTF_8));
    }
    static UUID decode(UUID actor, String scope, String cursor) {
        if (cursor == null) return null;
        try {
            if (cursor.length() > 512 || cursor.isBlank()) throw new IllegalArgumentException();
            String decoded = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            String prefix = actor + ":" + scope + ":";
            if (!decoded.startsWith(prefix)) throw new IllegalArgumentException();
            String last = decoded.substring(prefix.length());
            UUID id = UUID.fromString(last);
            if (!id.toString().equals(last)) throw new IllegalArgumentException();
            return id;
        } catch (IllegalArgumentException ex) { throw new RepositoryException(ErrorCode.INVALID_REQUEST); }
    }
}
