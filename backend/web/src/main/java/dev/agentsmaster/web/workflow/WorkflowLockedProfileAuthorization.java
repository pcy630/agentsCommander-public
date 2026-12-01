package dev.agentsmaster.web.workflow;
import dev.agentsmaster.persistence.workflow.*;
import dev.agentsmaster.persistence.workflow.qualification.*;
import dev.agentsmaster.runner.workflow.qualification.HostQualificationProvider;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
/** Real exact-key authorization and physical preflight; never calls Q file IO under aggregate locks. */
public final class WorkflowLockedProfileAuthorization implements WorkflowMailboxStore.PrepareConsumer {
    private final JdbcTemplate jdbc;private final HostQualificationProvider host;private final ProfileQualificationRepository repository;
    private final WorkflowWorkspacePreparation workspaces;private final SingleDeveloperTemplateService template;
    public WorkflowLockedProfileAuthorization(JdbcTemplate jdbc,HostQualificationProvider host,ProfileQualificationRepository repository,WorkflowWorkspacePreparation workspaces,SingleDeveloperTemplateService template){this.jdbc=jdbc;this.host=host;this.repository=repository;this.workspaces=workspaces;this.template=template;}
    @Override public SingleDeveloperTemplateService.Inputs prepareOutside(UUID project,UUID workflow,WorkflowCommandInput.Prepare command){
        if(!Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from wf_profile_snapshot p join wf_workflow w on w.workflow_id=p.workflow_id where w.project_id=? and w.workflow_id=? and p.profile_id=?) and exists(select 1 from wf_workspace_preparation where project_id=? and workflow_id=? and workspace_id=?)",Boolean.class,project,workflow,command.profileId(),project,workflow,command.workspaceId())))throw new WorkflowMailboxStore.Conflict("NOT_FOUND",null,null);
        if(!"BOUNDARY_MANIFEST".equals(command.acceptanceMode()))throw new WorkflowMailboxStore.Conflict("CAPABILITY_UNVERIFIED",null,null);
        try{var current=host.load(command.profileId());if(!current.key().projectId().equals(project)||!current.key().workflowId().equals(workflow)||!"BOUNDARY_MANIFEST".equals(current.key().acceptanceMode())||!host.requireExact(current.key()).qualified())throw new WorkflowMailboxStore.Conflict("CAPABILITY_UNVERIFIED",null,null);
            var proof=WorkflowQualificationProof.capture(jdbc,repository,current.key());var physical=workspaces.recheck(project,workflow,command.workspaceId());
            if(!physical.path().equals(current.launch().workingDirectory().toRealPath()))throw new WorkflowMailboxStore.Conflict("CAPABILITY_UNVERIFIED",null,null);
            return new SingleDeveloperTemplateService.Inputs(proof,physical);
        }catch(WorkflowMailboxStore.Conflict failed){throw failed;}
        catch(IllegalStateException failed){
            String reason=failed.getMessage();
            if("PROFILE_NOT_FOUND".equals(reason))throw new WorkflowMailboxStore.Conflict("NOT_FOUND",null,null);
            if(Set.of("PROFILE_STORAGE_NOT_VALID","CURRENT_INSTALLATION_MISMATCH","CURRENT_PROFILE_MISMATCH","QUALIFICATION_KEY_CORRUPT","QUALIFICATION_OBSERVATION_CORRUPT").contains(reason==null?"":reason))throw new WorkflowMailboxStore.Conflict("STORAGE_UNAVAILABLE",null,null);
            throw new WorkflowMailboxStore.Conflict("CAPABILITY_UNVERIFIED",null,null);
        }catch(Exception failed){throw new WorkflowMailboxStore.Conflict("STORAGE_UNAVAILABLE",null,null);}
    }
    @Override public SingleDeveloperTemplateService.Prepared apply(WorkflowPreparationScope scope,UUID workflow,WorkflowCommandInput.Prepare command,SingleDeveloperTemplateService.Inputs prepared){return template.prepare(scope,workflow,command,prepared);}
    @Override public SingleDeveloperTemplateService.Prepared repair(WorkflowPreparationScope scope,UUID workflow,WorkflowCommandInput.Prepare command,
            SingleDeveloperTemplateService.Inputs inputs,UUID defect,tools.jackson.databind.JsonNode facts) {
        return template.prepare(scope,workflow,command,inputs,defect,facts);
    }
}
