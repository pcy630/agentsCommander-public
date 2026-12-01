package dev.agentsmaster.persistence.workflow.authority;

import java.sql.Connection;
import java.util.Objects;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Opaque, non-serializable proof produced only inside this package by a {@link HostSessionAuthority}
 * after it locked the actual server session and confirmed actor/current generation on the
 * transaction-bound connection.
 *
 * <p>Consumption re-captures the thread's actual transaction resource instead of trusting the handle
 * supplied by the caller, then requires the same physical connection, the transaction-scoped advisory
 * marker taken after the authentication locks at the same savepoint depth, freshly re-read facts, and
 * the earlier of the session and console expiries. A savepoint rollback that releases the locks also
 * releases the marker; a suspended outer transaction cannot pass the fresh capture in an inner one.
 *
 * <p>It is a call-integrity capability for resolver/signer consumers, not a DB grant, not a remote
 * spoofing defense against arbitrary malicious same-process code, and never appears in HTTP/events/logs.
 * The value becomes unusable after commit/rollback. The scalar minting entry is package-private; the
 * public API only accepts an already verified value.
 */
public final class VerifiedHostAuthority {
    private final UUID actorId;
    private final long currentCredentialGeneration;
    private final String sessionId;
    private final long expiresAtEpochMillis;
    private final DataSource dataSource;
    private final Connection connection;
    private final long marker;
    private final AuthorityRevalidator revalidator;
    private final UUID verificationId;
    private volatile boolean active = true;

    private VerifiedHostAuthority(UUID actorId, long currentCredentialGeneration, String sessionId,
                                  long expiresAtEpochMillis, DataSource dataSource, Connection connection,
                                  long marker, AuthorityRevalidator revalidator, UUID verificationId) {
        this.actorId = Objects.requireNonNull(actorId);
        this.currentCredentialGeneration = currentCredentialGeneration;
        this.sessionId = Objects.requireNonNull(sessionId);
        this.expiresAtEpochMillis = expiresAtEpochMillis;
        this.dataSource = Objects.requireNonNull(dataSource);
        this.connection = Objects.requireNonNull(connection);
        this.marker = marker;
        this.revalidator = Objects.requireNonNull(revalidator);
        this.verificationId = Objects.requireNonNull(verificationId);
    }

    /**
     * Package-private on purpose: only {@link JdbcSessionHostSessionAuthority} can mint a successful
     * value, after its same-connection lock/decode checks. A public scalar factory would bypass the
     * controlled issuance contract.
     */
    static VerifiedHostAuthority issue(DataSource dataSource, CurrentTransactionConnection current,
                                       UUID actorId, long currentCredentialGeneration, String sessionId,
                                       long expiresAtEpochMillis, long marker,
                                       AuthorityRevalidator revalidator) {
        Objects.requireNonNull(current, "current");
        Objects.requireNonNull(dataSource, "dataSource");
        if (!current.active() || !current.boundTo(dataSource)) {
            throw new HostAuthorityFailure.TransactionIntegrityFailure("NO_ACTIVE_TRANSACTION");
        }
        VerifiedHostAuthority authority = new VerifiedHostAuthority(actorId, currentCredentialGeneration,
            sessionId, expiresAtEpochMillis, dataSource, current.connection(), marker, revalidator,
            UUID.randomUUID());
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) {
                authority.active = false;
            }
        });
        return authority;
    }

    public UUID actorId() {
        return actorId;
    }

    public long currentCredentialGeneration() {
        return currentCredentialGeneration;
    }

    public String sessionId() {
        return sessionId;
    }

    public UUID verificationId() {
        return verificationId;
    }

    /**
     * Resolver/signer call before using the capability. The supplied handle is intentionally not
     * trusted for the check; the current thread's bound resource is captured afresh.
     */
    public void requireActiveIn(CurrentTransactionConnection current) {
        if (!active) {
            throw new HostAuthorityFailure.TransactionIntegrityFailure("AUTHORITY_INACTIVE");
        }
        CurrentTransactionConnection fresh = CurrentTransactionConnection.capture(dataSource);
        if (fresh.connection() != connection) {
            throw new HostAuthorityFailure.TransactionIntegrityFailure("AUTHORITY_FOREIGN_CONNECTION");
        }
        if (System.currentTimeMillis() >= expiresAtEpochMillis) {
            throw new HostAuthorityFailure.TransactionIntegrityFailure("AUTHORITY_EXPIRED");
        }
        revalidator.requireStillValid(fresh.connection());
    }

    @Override
    public String toString() {
        return "VerifiedHostAuthority[actorId=" + actorId + ", verificationId=" + verificationId + "]";
    }
}

/** Re-check the marker and the freshly visible authentication facts on the actual connection. */
@FunctionalInterface
interface AuthorityRevalidator {
    void requireStillValid(Connection connection);
}
