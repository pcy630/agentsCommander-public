package dev.agentsmaster.web;

import java.util.UUID;
import jakarta.servlet.http.HttpServletRequest;
import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.persistence.RepositoryException;

/** The security filter must set these attributes after authentication. Never populate from caller headers. */
public final class TrustedActor {
    public static final String ACTOR_ATTRIBUTE = "agentsmaster.actorId";
    public static final String ADMIN_ATTRIBUTE = "agentsmaster.admin";
    public static final String CREDENTIAL_GENERATION_ATTRIBUTE = "agentsmaster.credentialGeneration";
    public static final String AUTH_SESSION_ATTRIBUTE = "agentsmaster.authSessionId";
    public static final String AUTH_EXPIRY_ATTRIBUTE = "agentsmaster.authExpiry";
    public static final String STREAM_SESSION_ATTRIBUTE = "agentsmaster.streamSession";
    static final String QA_ATTRIBUTE = "agentsmaster.workflowQaAssignment";
    public static java.util.Optional<WorkflowQaIdentity> workflowQa(HttpServletRequest request) {
        return request.getAttribute(QA_ATTRIBUTE) instanceof WorkflowQaIdentity qa
                ? java.util.Optional.of(qa) : java.util.Optional.empty();
    }
    /** Installed by the server authentication filter; Task8 supplies live revocation/expiry lookup. */
    public record StreamSession(UUID actorId, java.util.function.BooleanSupplier valid) {
        public StreamSession { java.util.Objects.requireNonNull(actorId); java.util.Objects.requireNonNull(valid); }
        public boolean isValid() { try { return valid.getAsBoolean(); } catch (RuntimeException failure) { return false; } }
    }
    private TrustedActor() {}
    public static UUID actor(HttpServletRequest request) {
        if (request.getAttribute(ACTOR_ATTRIBUTE) instanceof UUID id) return id;
        throw new RepositoryException(ErrorCode.UNAUTHENTICATED);
    }
    public static UUID administrator(HttpServletRequest request) {
        UUID actor = actor(request);
        if (!Boolean.TRUE.equals(request.getAttribute(ADMIN_ATTRIBUTE))) throw new RepositoryException(ErrorCode.FORBIDDEN);
        return actor;
    }
    /** Generation authenticated from the server-side session, never a request header. */
    public static long credentialGeneration(HttpServletRequest request) {
        administrator(request);
        if (request.getAttribute(CREDENTIAL_GENERATION_ATTRIBUTE) instanceof Long value) return value;
        throw new RepositoryException(ErrorCode.UNAUTHENTICATED);
    }
    public static String authenticationSession(HttpServletRequest request) {
        administrator(request);
        if (request.getAttribute(AUTH_SESSION_ATTRIBUTE) instanceof String value && !value.isBlank()) return value;
        throw new RepositoryException(ErrorCode.UNAUTHENTICATED);
    }
    public static long authenticationExpiry(HttpServletRequest request) {
        administrator(request);
        if (request.getAttribute(AUTH_EXPIRY_ATTRIBUTE) instanceof Long value) return value;
        throw new RepositoryException(ErrorCode.UNAUTHENTICATED);
    }
    public static StreamSession streamSession(HttpServletRequest request) {
        UUID actor = actor(request);
        if (request.getAttribute(STREAM_SESSION_ATTRIBUTE) instanceof StreamSession session && actor.equals(session.actorId()) && session.isValid()) return session;
        throw new RepositoryException(ErrorCode.UNAUTHENTICATED);
    }
}
