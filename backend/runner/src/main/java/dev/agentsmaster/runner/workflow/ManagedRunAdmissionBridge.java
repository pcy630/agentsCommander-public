package dev.agentsmaster.runner.workflow;
import dev.agentsmaster.persistence.RunJournal;
import dev.agentsmaster.persistence.workflow.ManagedExecutionRepository;
import java.util.UUID;
import org.springframework.transaction.support.TransactionSynchronizationManager;
/** The stable run is read back after independent journal admission, including after an unknown commit. */
public final class ManagedRunAdmissionBridge {
    private final RunJournal journal;private final ManagedExecutionRepository repository;
    public ManagedRunAdmissionBridge(RunJournal journal,ManagedExecutionRepository repository){this.journal=journal;this.repository=repository;}
    public void admit(UUID run){if(TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("MANAGED_BRIDGE_OUTSIDE_WORKFLOW_TRANSACTION");repository.confirm(run,journal.admitManaged(run));}
    public void recover(int limit){for(UUID run:repository.pendingAdmission(limit)){try{admit(run);}catch(RuntimeException unavailable){System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING,"Managed admission retained for "+run,unavailable);}}}
}
