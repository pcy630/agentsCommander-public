package dev.agentsmaster.persistence.workflow;
import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.workflow.authority.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
/** Opaque request scope; creation order is lifecycle -> real A03 -> installation -> expected writer gate. */
public final class WorkflowPreparationScope {
    final JdbcTemplate jdbc;final CurrentTransactionConnection current;final VerifiedHostAuthority authority;
    final WorkflowFormatGateRepository gates;final WorkflowFormatGateRepository.WriterLease lease;final UUID project;
    private WorkflowPreparationScope(JdbcTemplate jdbc,CurrentTransactionConnection current,VerifiedHostAuthority authority,WorkflowFormatGateRepository gates,WorkflowFormatGateRepository.WriterLease lease,UUID project){this.jdbc=jdbc;this.current=current;this.authority=authority;this.gates=gates;this.lease=lease;this.project=project;}
    public static WorkflowPreparationScope begin(JdbcTemplate jdbc,UUID project,HostSessionAuthority verifier,AuthenticatedServerSessionRef session,WorkflowFormatGateRepository gates,WorkflowWriterContext writer){
        CurrentTransactionConnection current=CurrentTransactionConnection.capture(jdbc.getDataSource());new ConversationRepository(jdbc).shareProjectLifecycle(project);
        VerifiedHostAuthority auth=Objects.requireNonNull(verifier).verify(current,Objects.requireNonNull(session));auth.requireActiveIn(current);
        try{gates.lockInstallationForWriter(writer);var lease=gates.lockWriter(writer);return new WorkflowPreparationScope(jdbc,current,auth,gates,lease,project);}
        catch(IllegalStateException unavailable){throw new HostAuthorityFailure.TransactionIntegrityFailure("PREPARATION_WRITER_GATE_UNAVAILABLE");}
    }
    void require(UUID workflow){authority.requireActiveIn(current);if(!current.boundTo(jdbc.getDataSource()))throw new HostAuthorityFailure.TransactionIntegrityFailure("PREPARATION_FOREIGN_TRANSACTION");
        var hosts=jdbc.queryForList("select host_id from wf_workflow where workflow_id=? and project_id=?",UUID.class,workflow,project);
        if(hosts.size()!=1)throw new WorkflowMailboxStore.Conflict("NOT_FOUND",null,null);try{gates.requireWriter(lease,hosts.getFirst(),false);}catch(IllegalStateException unavailable){throw new HostAuthorityFailure.TransactionIntegrityFailure("PREPARATION_WRITER_LEASE_UNAVAILABLE");}
    }
    void requireActiveGrant(UUID workflow){
        require(workflow);var grants=jdbc.queryForList("select g.grant_id from wf_workflow w join wf_authorization_grant g on g.grant_id=w.grant_id and g.goal_id=w.goal_id and g.project_id=w.project_id where w.workflow_id=? and g.state='ACTIVE' for share of g",UUID.class,workflow);
        if(grants.size()!=1)throw new WorkflowMailboxStore.Conflict("STATE_CONFLICT",null,null);
    }
    public UUID actorId(){authority.requireActiveIn(current);return authority.actorId();}
    public long credentialGeneration(){authority.requireActiveIn(current);return authority.currentCredentialGeneration();}
}
