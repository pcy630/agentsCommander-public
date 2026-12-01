package dev.agentsmaster.persistence.workflow.authority;

import java.util.UUID;

/**
 * Produced only by the server authentication filter/request session, never from a body, header or
 * route parameter. The verifier consumes these scalars as claims to check, not as proof.
 */
public interface AuthenticatedServerSessionRef {
    UUID actorId();

    long credentialGeneration();

    String sessionId();

    long expiresAtEpochMillis();
}
