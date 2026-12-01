package dev.agentsmaster.runner.workflow;
import dev.agentsmaster.persistence.workflow.*;
import dev.agentsmaster.persistence.workflow.authority.*;
import dev.agentsmaster.persistence.workflow.qualification.*;
import dev.agentsmaster.runner.workflow.qualification.*;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.*;
/** Actual setup producer; candidate registration is possible before Q and never asserts qualification. */
public final class WorkflowExecutionPreparation {
    private final JdbcTemplate jdbc;private final TransactionTemplate tx;private final HostSessionAuthority authority;private final WorkflowFormatGateRepository gates;private final WorkflowWriterContext writer;
    private final WorkflowProfilePreparation profiles;private final WorkflowWorkspacePreparation workspaces;private final ProfileQualificationProbe probes;private final HostQualificationProvider host;private final ProfileQualificationRepository repository;private final Path profileFile;private final String profileSha;
    public WorkflowExecutionPreparation(JdbcTemplate jdbc,TransactionTemplate tx,HostSessionAuthority authority,WorkflowFormatGateRepository gates,WorkflowWriterContext writer,WorkflowProfilePreparation profiles,WorkflowWorkspacePreparation workspaces,HostQualificationProvider host,ProfileQualificationRepository repository,ProfileQualificationProbe probes,Path profileFile,String profileSha){
        this.jdbc=jdbc;this.tx=tx;this.authority=authority;this.gates=gates;this.writer=writer;this.profiles=profiles;this.workspaces=workspaces;this.probes=probes;this.host=host;this.repository=repository;this.profileFile=profileFile;this.profileSha=profileSha;
        host.executionDirectoryWith(workspaces::qualificationDirectory);
        repository.executionMutationWith(key->{jdbc.queryForList("select profile_id from wf_profile_stage where profile_id=? for update",UUID.class,key.profileId());});
    }
    public record Candidate(UUID profileId,UUID workspaceId,long resultingWorkflowRevision){}
    public Candidate stageCandidate(UUID project,UUID workflow,long expectedRevision,String baseRevision,AuthenticatedServerSessionRef session)throws Exception{
        if(TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("PREPARATION_OWNS_TRANSACTIONS");
        if(profileFile==null)throw new WorkflowMailboxStore.Conflict("CAPABILITY_UNVERIFIED",null,null);
        var configured=profiles.readConfigured(profileFile,profileSha);
        UUID profile=tx.execute(status->profiles.stageCandidate(WorkflowPreparationScope.begin(jdbc,project,authority,session,gates,writer),workflow,expectedRevision,configured));
        UUID host=jdbc.queryForObject("select host_id from wf_workflow where workflow_id=? and project_id=?",UUID.class,workflow,project);
        var physical=workspaces.prepare(project,workflow,host,baseRevision);
        UUID workspace=tx.execute(status->workspaces.recordPrepared(WorkflowPreparationScope.begin(jdbc,project,authority,session,gates,writer),profile,physical));
        long revision=jdbc.queryForObject("select entity_revision from wf_workflow where workflow_id=?",Long.class,workflow);return new Candidate(profile,workspace,revision);
    }
    public long sealCandidate(UUID project,UUID workflow,UUID profile,UUID workspace,long expectedRevision,AuthenticatedServerSessionRef session)throws Exception{
        if(TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("PREPARATION_OWNS_TRANSACTIONS");
        var current=host.load(profile);if(!host.requireExact(current.key()).qualified())throw new WorkflowMailboxStore.Conflict("CAPABILITY_UNVERIFIED",null,null);
        var proof=WorkflowQualificationProof.capture(jdbc,repository,current.key());var physical=workspaces.recheck(project,workflow,workspace);
        return tx.execute(s->workspaces.sealPrepared(WorkflowPreparationScope.begin(jdbc,project,authority,session,gates,writer),profile,workflow,expectedRevision,physical,proof));
    }
    /** Explicit operator/Tester call only, requiring separate native authorization. Never called by stage or PREPARE. */
    public QualificationDecision probeCandidate(UUID profile,UUID probe,String producer,String assignment,String relativeArtifact,Duration budget)throws Exception{
        if(!Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from wf_profile_workspace_candidate where profile_id=?)",Boolean.class,profile)))throw new WorkflowMailboxStore.Conflict("NOT_FOUND",null,null);
        return probes.run(profile,probe,producer,assignment,relativeArtifact,budget);
    }
}
