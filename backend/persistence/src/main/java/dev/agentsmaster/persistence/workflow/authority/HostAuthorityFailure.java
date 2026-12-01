package dev.agentsmaster.persistence.workflow.authority;

import org.springframework.transaction.interceptor.TransactionAspectSupport;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The only two failure classes after authentication: missing/expired authentication facts
 * (401) and transaction/connection/authority-integrity failures (503, rollback-only).
 *
 * <p>This is an abstract sealed exception rather than a sealed interface with records because a
 * verifier must throw the value; the two permitted classes preserve the frozen classification.
 */
public abstract sealed class HostAuthorityFailure extends RuntimeException
    permits HostAuthorityFailure.AuthenticationFactFailure, HostAuthorityFailure.TransactionIntegrityFailure {

    private final String code;

    private HostAuthorityFailure(String code) {
        super(code, null, false, false);
        this.code = code;
    }

    public String code() {
        return code;
    }

    /** 401 UNAUTHENTICATED only: the authentication facts are missing, stale or for another actor. */
    public static final class AuthenticationFactFailure extends HostAuthorityFailure {
        public AuthenticationFactFailure(String code) {
            super(code);
        }
    }

    /**
     * 503 RUNTIME_UNAVAILABLE: the current transaction must not commit.
     *
     * <p>{@code TransactionAspectSupport.currentTransactionStatus()} is unavailable under a plain
     * {@code TransactionTemplate} (no AOP transaction context). Registering a {@code beforeCommit}
     * synchronization is reliable for that case: even when the caller catches this exception inside
     * the callback and returns normally, the commit attempt throws and Spring rolls the transaction
     * back. A participating nested transaction therefore marks only its actual transaction.
     */
    public static final class TransactionIntegrityFailure extends HostAuthorityFailure {
        public TransactionIntegrityFailure(String code) {
            super(code);
            boolean marked = false;
            try {
                if (TransactionSynchronizationManager.isSynchronizationActive()) {
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override
                        public void beforeCommit(boolean readOnly) {
                            throw TransactionIntegrityFailure.this;
                        }
                    });
                    marked = true;
                }
            } catch (RuntimeException registrationFailure) {
                // Fall through to the AOP status probe below; never silently return a committable tx.
            }
            if (!marked && TransactionSynchronizationManager.isActualTransactionActive()) {
                try {
                    TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
                    marked = true;
                } catch (RuntimeException noAopTransaction) {
                    // No AOP status either; the check below fails closed.
                }
            }
            if (TransactionSynchronizationManager.isActualTransactionActive() && !marked) {
                throw new IllegalStateException("AUTHORITY_ROLLBACK_UNAVAILABLE", this);
            }
        }
    }
}
