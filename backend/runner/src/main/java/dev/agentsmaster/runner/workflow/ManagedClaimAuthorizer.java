package dev.agentsmaster.runner.workflow;
import dev.agentsmaster.persistence.workflow.*;
import dev.agentsmaster.persistence.workflow.qualification.*;
import dev.agentsmaster.runner.workflow.qualification.HostQualificationProvider;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
/** Exact Q/physical observations are captured after the old scan transaction has exited. */
public final class ManagedClaimAuthorizer {
    private final JdbcTemplate jdbc;private final ManagedExecutionRepository repository;private final HostQualificationProvider host;private final ProfileQualificationRepository qualifications;private final WorkflowWorkspacePreparation workspaces;
    public ManagedClaimAuthorizer(JdbcTemplate jdbc,ManagedExecutionRepository repository,HostQualificationProvider host,ProfileQualificationRepository qualifications,WorkflowWorkspacePreparation workspaces){this.jdbc=jdbc;this.repository=repository;this.host=host;this.qualifications=qualifications;this.workspaces=workspaces;}
    public static final class Prepared {
        private final UUID run;private final WorkflowQualificationProof proof;private final WorkflowWorkspacePreparation.Observed physical;private final HostQualificationProvider.Current current;
        private Prepared(UUID run,WorkflowQualificationProof proof,HostQualificationProvider.Current current,WorkflowWorkspacePreparation.Observed physical){this.run=run;this.proof=proof;this.current=current;this.physical=physical;}
        public HostQualificationProvider.Current current(){return current;}
        public WorkflowQualificationProof proof(){return proof;}
    }
    private java.util.function.BooleanSupplier enabled=()->false;
    public void enabledWhen(java.util.function.BooleanSupplier processFeature){enabled=Objects.requireNonNull(processFeature);}
    public Prepared prepare(UUID run)throws Exception{
        if(!enabled.getAsBoolean())throw new IllegalStateException("WORKFLOW_ADMISSION_DISABLED");
        if(TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("MANAGED_Q_IO_OUTSIDE_CLAIM_TRANSACTION");
        var target=repository.targetRun(run);var actual=host.load(target.profile());var proof=WorkflowQualificationProof.capture(jdbc,qualifications,actual.key());
        var physical=workspaces.recheck(target.project(),target.workflow(),target.workspace());
        if(!actual.launch().workingDirectory().toRealPath().equals(physical.path()))throw new IllegalStateException("MANAGED_CURRENT_CWD_MISMATCH");
        var frozen=jdbc.queryForMap("select profile_key,input_digest from wf_managed_submit_intent where run_id=?",run);
        if(!Arrays.equals((byte[])frozen.get("profile_key"),actual.key().bytes())||!frozen.get("input_digest").equals(physical.inputDigest()))throw new IllegalStateException("MANAGED_CURRENT_INPUT_OR_KEY_MISMATCH");
        return new Prepared(run,proof,actual,physical);
    }
    public ManagedExecutionRepository.ClaimHandle consume(UUID run,Prepared prepared){
        if(!enabled.getAsBoolean())throw ManagedExecutionRepository.ClaimUnavailable.consumerDisabled();
        if(prepared==null||!run.equals(prepared.run))throw new IllegalStateException("MANAGED_CLAIM_INPUT_MISMATCH");return repository.claim(run,prepared.proof);
    }
    public boolean renewExpired(UUID run)throws Exception{var observed=prepare(run);return repository.renewReservation(run,observed.proof,observed.physical);}
    public void claimPrefix(UUID project){repository.claimPrefix(project);}
    public void requireLocked(UUID run,Prepared prepared){if(!enabled.getAsBoolean())throw ManagedExecutionRepository.ClaimUnavailable.consumerDisabled();if(prepared==null||!run.equals(prepared.run))throw new IllegalStateException("MANAGED_CLAIM_INPUT_MISMATCH");repository.requireClaimable(run,prepared.proof);}
}
