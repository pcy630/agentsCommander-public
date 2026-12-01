package dev.agentsmaster.persistence.workflow;

import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Reservation-side revocation primitive. The Host must authenticate and hold the established
 * lifecycle/workflow/grant/task/binding/attempt locks before calling this from its transaction.
 * It does not submit or stop a native run, and it cannot authorize or activate a reservation.
 */
public final class WorkflowClaimReservationRepository {
    public enum RevokeResult { REVOKED, ALREADY_REVOKED, CLAIM_WON, MISSING }
    private final JdbcTemplate jdbc;
    public WorkflowClaimReservationRepository(JdbcTemplate jdbc){this.jdbc=Objects.requireNonNull(jdbc);}

    /** A CLAIM_WON result requires a separate durable stop/reconciliation effect, not a release. */
    public RevokeResult revokeInCurrentTransaction(UUID runId) {
        Objects.requireNonNull(runId,"runId");
        if(!TransactionSynchronizationManager.isActualTransactionActive() || jdbc.getDataSource()==null
            || !TransactionSynchronizationManager.hasResource(jdbc.getDataSource()))
            throw new IllegalStateException("revocation requires the authorized state transaction");
        var rows=jdbc.query("select state from wf_claim_reservation where run_id=? for update",(r,n)->r.getString(1),runId);
        if(rows.isEmpty())return RevokeResult.MISSING;
        return switch(rows.getFirst()) {
            case "REVOKED" -> RevokeResult.ALREADY_REVOKED;
            case "CONSUMED" -> RevokeResult.CLAIM_WON;
            case "PENDING","RESERVED" -> {
                if(jdbc.update("update wf_claim_reservation set state='REVOKED' where run_id=? and state in ('PENDING','RESERVED')",runId)!=1)
                    throw new IllegalStateException("reservation changed while locked");
                yield RevokeResult.REVOKED;
            }
            default -> throw new IllegalStateException("unknown reservation state");
        };
    }
}
