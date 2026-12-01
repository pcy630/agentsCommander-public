package dev.agentsmaster.web.session;

import dev.agentsmaster.persistence.workflow.authority.AuthenticatedServerSessionRef;
import java.util.Objects;
import java.util.UUID;

/**
 * The only implementation is created from the real server authentication filter attributes in
 * {@link #from(jakarta.servlet.http.HttpServletRequest)}; there is no JSON/body/header binding.
 */
public record ServerSessionRef(UUID actorId, long credentialGeneration, String sessionId,
                               long expiresAtEpochMillis) implements AuthenticatedServerSessionRef {
    public ServerSessionRef {
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(sessionId, "sessionId");
    }

    public static ServerSessionRef from(jakarta.servlet.http.HttpServletRequest request) {
        return new ServerSessionRef(dev.agentsmaster.web.TrustedActor.actor(request),
            dev.agentsmaster.web.TrustedActor.credentialGeneration(request),
            dev.agentsmaster.web.TrustedActor.authenticationSession(request),
            dev.agentsmaster.web.TrustedActor.authenticationExpiry(request));
    }

    @Override
    public String toString() {
        return "ServerSessionRef[actorId=" + actorId + ", sessionId=<redacted>]";
    }
}
