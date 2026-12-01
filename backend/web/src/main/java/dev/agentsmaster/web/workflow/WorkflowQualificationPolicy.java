package dev.agentsmaster.web.workflow;

import dev.agentsmaster.persistence.workflow.WorkflowMailboxStore;
import dev.agentsmaster.persistence.workflow.qualification.QualificationDecision;
import dev.agentsmaster.runner.workflow.qualification.HostQualificationProvider;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.ListableBeanFactory;

/** Feature intent, exact Profile qualification and actual V/R bean installation remain separate. */
public final class WorkflowQualificationPolicy implements WorkflowCommandConfiguration.Policy {
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    private final boolean enabled;
    private final UUID profile;
    private final HostQualificationProvider qualification;
    private final ListableBeanFactory beans;
    // These are fixed concrete production consumer names from the V/R handoff, not stub implementations.
    static final List<String> REQUIRED_CONSUMERS=List.of(
        "dev.agentsmaster.runner.workflow.WorkflowExecutionPreparation",
        "dev.agentsmaster.runner.workflow.ManagedRunAdmissionBridge",
        "dev.agentsmaster.runner.workflow.WorkflowDispatchService",
        "dev.agentsmaster.runner.workflow.RunTerminalConsumer",
        "dev.agentsmaster.runner.workflow.WorkflowControlProcessor",
        "dev.agentsmaster.web.workflow.WorkflowLockedProfileAuthorization",
        "dev.agentsmaster.persistence.workflow.WorkflowExecutionProjection");
    public WorkflowQualificationPolicy(boolean enabled,UUID profile,HostQualificationProvider qualification,ListableBeanFactory beans) {
        this(enabled,profile,qualification,beans,null);
    }
    public WorkflowQualificationPolicy(boolean enabled,UUID profile,HostQualificationProvider qualification,ListableBeanFactory beans,org.springframework.jdbc.core.JdbcTemplate jdbc){
        this.jdbc=jdbc;this.enabled=enabled;this.profile=profile;this.qualification=qualification;this.beans=beans;
    }
    @Override public WorkflowMailboxStore.HostPolicy current() {
        return new WorkflowMailboxStore.HostPolicy(enabled,qualification().qualified());
    }
    @Override public WorkflowMailboxStore.RegistrationPolicy registration() {
        return new WorkflowMailboxStore.RegistrationPolicy(enabled);
    }
    @Override public WorkflowMailboxStore.HostPolicy forProfile(UUID requested){return enabled?new WorkflowMailboxStore.HostPolicy(true,qualificationFor(requested).qualified()):new WorkflowMailboxStore.HostPolicy(false,false);}
    @Override public WorkflowMailboxStore.HostPolicy forWorkflow(UUID project,UUID workflow){
        if(!enabled||jdbc==null)return new WorkflowMailboxStore.HostPolicy(enabled,false);
        var keys=jdbc.queryForList("select profile_key from wf_execution_context where project_id=? and workflow_id=?",byte[].class,project,workflow);
        if(keys.size()!=1)return new WorkflowMailboxStore.HostPolicy(enabled,false);
        try{var key=tools.jackson.databind.json.JsonMapper.builder().build().readValue(keys.getFirst(),dev.agentsmaster.persistence.workflow.qualification.ExecutionProfileKey.class);
            var loaded=qualification.load(key.profileId());return new WorkflowMailboxStore.HostPolicy(enabled,key.equals(loaded.key())&&qualificationFor(key.profileId()).qualified()&&qualification.requireExact(key).qualified());
        }catch(IllegalStateException invalid){
            String reason=invalid.getMessage();if("PROFILE_NOT_FOUND".equals(reason))throw new WorkflowMailboxStore.Conflict("NOT_FOUND",null,null);
            if(java.util.Set.of("PROFILE_STORAGE_NOT_VALID","CURRENT_INSTALLATION_MISMATCH","CURRENT_PROFILE_MISMATCH","QUALIFICATION_KEY_CORRUPT","QUALIFICATION_OBSERVATION_CORRUPT").contains(reason==null?"":reason))throw new WorkflowMailboxStore.Conflict("STORAGE_UNAVAILABLE",null,null);
            return new WorkflowMailboxStore.HostPolicy(enabled,false);
        }catch(Exception invalid){throw new WorkflowMailboxStore.Conflict("STORAGE_UNAVAILABLE",null,null);}
    }
    @Override public WorkflowMailboxStore.PostPolicy forWorkflowPost(UUID project,UUID workflow){
        var policy=forWorkflow(project,workflow);if(!policy.featureEnabled()||!policy.qualified())return new WorkflowMailboxStore.PostPolicy(policy,null);
        try{
            byte[] bytes=jdbc.queryForObject("select profile_key from wf_execution_context where project_id=? and workflow_id=?",byte[].class,project,workflow);
            var key=tools.jackson.databind.json.JsonMapper.builder().build().readValue(bytes,dev.agentsmaster.persistence.workflow.qualification.ExecutionProfileKey.class);
            return new WorkflowMailboxStore.PostPolicy(policy,qualification.captureProof(jdbc,key));
        }catch(WorkflowMailboxStore.Conflict expected){throw expected;}
        catch(IllegalStateException invalid){
            String reason=invalid.getMessage();if("PROFILE_NOT_FOUND".equals(reason))throw new WorkflowMailboxStore.Conflict("NOT_FOUND",null,null);
            if(java.util.Set.of("PROFILE_STORAGE_NOT_VALID","CURRENT_INSTALLATION_MISMATCH","CURRENT_PROFILE_MISMATCH","QUALIFICATION_KEY_CORRUPT","QUALIFICATION_OBSERVATION_CORRUPT").contains(reason==null?"":reason))throw new WorkflowMailboxStore.Conflict("STORAGE_UNAVAILABLE",null,null);
            return new WorkflowMailboxStore.PostPolicy(new WorkflowMailboxStore.HostPolicy(enabled,false),null);
        }
        catch(Exception invalid){throw new WorkflowMailboxStore.Conflict("STORAGE_UNAVAILABLE",null,null);}
    }
    @Override public boolean featureEnabled() {return enabled;}
    @Override public QualificationDecision qualification() {
        return qualificationFor(profile);
    }
    private QualificationDecision qualificationFor(UUID requested){
        var decision=requested==null?QualificationDecision.missing("CONFIGURED_PROFILE_REFERENCE_MISSING"):qualification.current(requested);
        List<String> reasons=new ArrayList<>(decision.reasons());
        for(String name:REQUIRED_CONSUMERS) {
            try {
                Class<?> type=Class.forName(name,false,getClass().getClassLoader());
                if(beans.getBeansOfType(type,false,false).size()!=1) reasons.add("CONSUMER_NOT_INSTALLED_"+simple(name));
            } catch(ClassNotFoundException absent) { reasons.add("CONSUMER_NOT_INSTALLED_"+simple(name)); }
            catch(RuntimeException failed) { reasons.add("CONSUMER_NOT_READY_"+simple(name)); }
        }
        if(!reasons.isEmpty()) return new QualificationDecision(QualificationDecision.Status.UNVERIFIED,reasons,decision.evidenceRefs());
        return decision;
    }
    private static String simple(String name) {return name.substring(name.lastIndexOf('.')+1).toUpperCase(java.util.Locale.ROOT);}
}
