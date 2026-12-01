package dev.agentsmaster.persistence.workflow;
import dev.agentsmaster.persistence.workflow.qualification.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
/** File evaluation happens at capture, never in a claim or aggregate lock transaction. */
public final class WorkflowQualificationProof {
    private final JdbcTemplate jdbc;private final ExecutionProfileKey key;private final UUID probe,assessment;private final String observation,review;
    private WorkflowQualificationProof(JdbcTemplate jdbc,ExecutionProfileKey key,UUID probe,UUID assessment,String observation,String review){this.jdbc=jdbc;this.key=key;this.probe=probe;this.assessment=assessment;this.observation=observation;this.review=review;}
    public static WorkflowQualificationProof capture(JdbcTemplate jdbc,ProfileQualificationRepository real,ExecutionProfileKey currentKey){
        if(TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("QUALIFICATION_FILES_OUTSIDE_TRANSACTION");
        QualificationDecision decision=real.current(currentKey);if(!decision.qualified())throw new WorkflowMailboxStore.Conflict("CAPABILITY_UNVERIFIED",null,null);
        String review=decision.evidenceRefs().stream().filter(r->r.startsWith("independent-review:sha256:")).findFirst().orElseThrow().substring("independent-review:sha256:".length());
        String observed=decision.evidenceRefs().stream().filter(r->r.startsWith("qualification-probe:")).findFirst().orElseThrow().substring("qualification-probe:".length());
        var rows=jdbc.query("select p.probe_id,a.assessment_id,p.observations_sha256,a.review_sha256 from wf_profile_qualification_probe p join wf_profile_qualification_assessment a on a.probe_id=p.probe_id and a.observation_sha256=p.observations_sha256 where p.profile_id=? and p.key_sha256=? and p.probe_id=cast(? as uuid) and a.review_sha256=? order by p.created_at desc,p.probe_id,a.created_at desc,a.assessment_id desc limit 1",
            (r,n)->new WorkflowQualificationProof(jdbc,currentKey,r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getString(3),r.getString(4)),currentKey.profileId(),currentKey.fingerprint(),observed,review);
        if(rows.isEmpty()||rows.getFirst().review==null)throw new WorkflowMailboxStore.Conflict("CAPABILITY_UNVERIFIED",null,null);return rows.getFirst();
    }
    void requireLocked(UUID workflow,UUID profile){
        if(!TransactionSynchronizationManager.isActualTransactionActive()||!key.workflowId().equals(workflow)||!key.profileId().equals(profile))throw new WorkflowMailboxStore.Conflict("CAPABILITY_UNVERIFIED",null,null);
        var locks=jdbc.queryForList("select profile_id from wf_profile_stage where workflow_id=? and profile_id=? for update",UUID.class,workflow,profile);
        if(locks.size()!=1)throw new WorkflowMailboxStore.Conflict("NOT_FOUND",null,null);
        var latest=jdbc.queryForList("select probe_id from wf_profile_qualification_probe where profile_id=? order by created_at desc,probe_id limit 1",UUID.class,profile);
        if(latest.size()!=1||!latest.getFirst().equals(probe)||!Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from wf_profile_qualification_probe p join wf_profile_qualification_assessment a on a.probe_id=p.probe_id where p.probe_id=? and p.key_sha256=? and p.phase='COMPLETE' and p.observations_sha256=? and a.assessment_id=? and a.review_sha256=?)",Boolean.class,probe,key.fingerprint(),observation,assessment,review)))throw new WorkflowMailboxStore.Conflict("CAPABILITY_UNVERIFIED",null,null);
    }
    public ExecutionProfileKey key(){return key;}public UUID probeId(){return probe;}public UUID assessmentId(){return assessment;}public String observationSha256(){return observation;}public String reviewSha256(){return review;}
}
