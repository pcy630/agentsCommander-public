package dev.agentsmaster.persistence.workflow.authority;

/**
 * A-03 verifier: check the actual server session and current administrator generation on the same
 * transaction-bound connection, then return an opaque transaction-limited capability.
 *
 * <p>Authentication-fact failures are 401; every transaction/connection/deserializer/authority failure
 * is 503 and rollback-only. The implementation must not fall back to a scalar HostPrincipal.
 */
public interface HostSessionAuthority {
    VerifiedHostAuthority verify(CurrentTransactionConnection currentTransactionConnection,
                                 AuthenticatedServerSessionRef serverSessionRef);
}
