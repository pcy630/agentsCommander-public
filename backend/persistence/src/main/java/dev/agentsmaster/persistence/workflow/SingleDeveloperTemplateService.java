package dev.agentsmaster.persistence.workflow;
import dev.agentsmaster.domain.workflow.WorkflowModel.*;
import dev.agentsmaster.domain.workflow.WorkflowStateService;
import java.util.*;
import java.nio.charset.StandardCharsets;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;
/** DB-only atomic DRAFT -> READY -> ACTIVE aggregate. No call/turn/run/native action is issued. */
public final class SingleDeveloperTemplateService {
    private static final JsonMapper JSON=JsonMapper.builder().build();private final JdbcTemplate jdbc;private final WorkflowWorkspacePreparation workspaces;private final WorkflowExecutionProjection projection;private final WorkflowStateService states=new WorkflowStateService();
    public SingleDeveloperTemplateService(JdbcTemplate jdbc,WorkflowWorkspacePreparation workspaces,WorkflowExecutionProjection projection){this.jdbc=jdbc;this.workspaces=workspaces;this.projection=projection;}
    public record Inputs(WorkflowQualificationProof profile,WorkflowWorkspacePreparation.Observed workspace){public Inputs{Objects.requireNonNull(profile);Objects.requireNonNull(workspace);}}
    public record Prepared(UUID taskId,UUID attemptId,UUID bindingId,UUID executionContextId,long workflowRevision,long workflowSequence){}
    public Prepared prepare(WorkflowPreparationScope scope,UUID workflow,WorkflowCommandInput.Prepare command,Inputs inputs){
        return prepare(scope,workflow,command,inputs,null,null);
    }
    public Prepared prepare(WorkflowPreparationScope scope,UUID workflow,WorkflowCommandInput.Prepare command,Inputs inputs,UUID repairDefect,tools.jackson.databind.JsonNode repairFacts){
        scope.require(workflow);var rows=jdbc.query("select * from wf_workflow where workflow_id=? and project_id=? for update",(r,n)->new Object[]{r.getString("lifecycle"),r.getString("recovery"),r.getBoolean("dispatch_paused"),r.getLong("entity_revision"),r.getObject("goal_id",UUID.class),r.getObject("grant_id",UUID.class),r.getObject("budget_scope_id",UUID.class)},workflow,scope.project);
        if(rows.size()!=1)throw conflict("NOT_FOUND",null);Object[] w=rows.getFirst();long revision=(Long)w[3];if(revision!=command.expectedEntityRevision())throw conflict("VERSION_CONFLICT",revision);
        if(!"DRAFT".equals(w[0])||!"NONE".equals(w[1])||(Boolean)w[2])throw conflict("STATE_CONFLICT",revision);
        if(!"BOUNDARY_MANIFEST".equals(command.acceptanceMode()))throw conflict("CAPABILITY_UNVERIFIED",revision);
        UUID goal=(UUID)w[4],grant=(UUID)w[5],budget=(UUID)w[6];
        var goals=jdbc.queryForList("select acceptance_reference from wf_goal_lineage where goal_id=? and project_id=? for update",String.class,goal,scope.project);
        if(goals.size()!=1)throw conflict("STATE_CONFLICT",revision);
        if(!Boolean.TRUE.equals(jdbc.queryForObject("select state='ACTIVE' from wf_authorization_grant where grant_id=? and goal_id=? and project_id=? for share",Boolean.class,grant,goal,scope.project)))throw conflict("STATE_CONFLICT",revision);
        var budgets=jdbc.query("select max_calls,used_calls,reserved_calls,max_attempts,used_attempts,max_tasks,max_wall_seconds,max_artifact_bytes,max_context_tokens,max_cost from wf_budget_scope where budget_scope_id=? and goal_id=? and grant_id=? and project_id=? for update",(r,n)->new Object[]{r.getInt(1),r.getInt(2),r.getInt(3),r.getInt(4),r.getInt(5),r.getInt(6),r.getLong(7),r.getLong(8),r.getObject(9),r.getBigDecimal(10)},budget,goal,grant,scope.project);
        if(budgets.size()!=1)throw conflict("STATE_CONFLICT",revision);Object[] limit=budgets.getFirst();
        long tasks=jdbc.queryForObject("select count(*) from wf_task t join wf_workflow w on w.workflow_id=t.workflow_id where w.budget_scope_id=?",Long.class,budget);
        if((Integer)limit[1]+(Integer)limit[2]>=(Integer)limit[0]||(Integer)limit[4]>=(Integer)limit[3]||tasks>=(Integer)limit[5]||(Long)limit[6]<=0||(Long)limit[7]<=0)throw conflict("STATE_CONFLICT",revision);
        // This first provider contract cannot claim a cost/token cap it cannot enforce. Unknown is not zero.
        if(limit[8]!=null||limit[9]!=null)throw conflict("CAPABILITY_UNVERIFIED",revision);
        if(Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from wf_task where workflow_id=?) or exists(select 1 from wf_binding where workflow_id=?) or exists(select 1 from wf_control_outbox where workflow_id=? and state='PENDING')",Boolean.class,workflow,workflow,workflow)))throw conflict("STATE_CONFLICT",revision);
        // Ordinary successors can resume an ended lineage. Rejected work needs the bounded repair transaction.
        if(repairDefect==null && Boolean.TRUE.equals(jdbc.queryForObject("""
            with recursive ancestors as (
                select predecessor_id as id from wf_workflow where workflow_id=?
                union all select w.predecessor_id from wf_workflow w join ancestors a on w.workflow_id=a.id)
            select exists(select 1 from ancestors a join wf_workflow w on w.workflow_id=a.id
                left join wf_quality_state q on q.workflow_id=w.workflow_id
                where w.lifecycle<>'ENDED' or q.state='REJECTED')
            """,Boolean.class,workflow)))throw conflict("STATE_CONFLICT",revision);
        UUID task=UUID.randomUUID();
        jdbc.update("insert into wf_task(task_id,workflow_id,project_id,goal_id,defect_id,assigned_role,lifecycle,entity_revision,contract_revision) values(?,?,?,?,?,'DEVELOPER','DRAFT',0,0)",task,workflow,scope.project,goal,repairDefect);
        inputs.profile.requireLocked(workflow,command.profileId());
        if(!inputs.profile.key().installationId().equals(scope.lease.gate().hostId())||!inputs.profile.key().projectId().equals(scope.project)||!"BOUNDARY_MANIFEST".equals(inputs.profile.key().acceptanceMode())||!inputs.workspace.environmentDigest().equals("sha256:"+inputs.profile.key().environmentSha256())||!inputs.workspace.workspaceId().equals(command.workspaceId()))throw conflict("CAPABILITY_UNVERIFIED",revision);
        UUID binding=UUID.randomUUID(),actor;do{actor=UUID.randomUUID();}while(actor.equals(scope.actorId()));
        jdbc.update("insert into wf_binding(binding_id,workflow_id,actor_id,profile_id,role,generation,active) values(?,?,?,?,'DEVELOPER',1,true)",binding,workflow,actor,command.profileId());
        var requirements=JSON.valueToTree(command.acceptanceRequirements());String requirementDigest=WorkflowJcs.digest(requirements);UUID requirement;
        if(goals.getFirst().startsWith("pending:goal-acceptance:")){
            requirement=UUID.randomUUID();jdbc.update("insert into wf_acceptance_requirement_set(requirement_set_id,project_id,workflow_id,goal_id,command_id,ordered_requirements,requirements_digest,registered_by,credential_generation) values(?,?,?,?,?,cast(? as jsonb),?,?,?)",requirement,scope.project,workflow,goal,command.commandId(),requirements.toString(),requirementDigest,scope.actorId(),scope.credentialGeneration());
            changed(jdbc.update("update wf_goal_lineage set acceptance_reference=? where goal_id=? and acceptance_reference=?","workflow-requirements:"+requirement+":"+requirementDigest,goal,goals.getFirst()));
        }else{
            var existing=jdbc.queryForList("select requirement_set_id from wf_acceptance_requirement_set where goal_id=? and project_id=? and requirements_digest=? and ordered_requirements=cast(? as jsonb)",UUID.class,goal,scope.project,requirementDigest,requirements.toString());
            if(existing.size()!=1)throw conflict("STATE_CONFLICT",revision);requirement=existing.getFirst();if(!goals.getFirst().equals("workflow-requirements:"+requirement+":"+requirementDigest))throw conflict("STATE_CONFLICT",revision);
        }
        var contract=JSON.createObjectNode().put("schemaVersion",1).put("taskId",task.toString()).put("contractRevision","0").put("title",command.taskTitle()).put("acceptanceReference","workflow-requirements:"+requirement+":"+requirementDigest).put("acceptanceDigest",requirementDigest);contract.set("requirements",requirements);
        if(repairDefect!=null)contract.set("repair",Objects.requireNonNull(repairFacts));
        jdbc.update("insert into wf_task_contract_snapshot(task_id,workflow_id,requirement_set_id,contract_revision,title,contract_json,contract_digest) values(?,?,?,0,?,cast(? as jsonb),?)",task,workflow,requirement,command.taskTitle(),contract.toString(),WorkflowJcs.digest(contract));
        // All dependency facts above are actual checked records; existence alone never supplied Q qualification.
        boolean dependencies=jdbc.queryForObject("select exists(select 1 from wf_task_contract_snapshot where task_id=?) and exists(select 1 from wf_binding where binding_id=? and active and generation=1)",Boolean.class,task,binding);
        var facts=new WorkflowStateService.Facts(dependencies,false,false);states.workflow(WorkflowLife.DRAFT,WorkflowLife.READY,null,facts);
        changed(jdbc.update("update wf_workflow set lifecycle='READY',entity_revision=entity_revision+1 where workflow_id=? and lifecycle='DRAFT' and entity_revision=?",workflow,revision));
        states.workflow(WorkflowLife.READY,WorkflowLife.ACTIVE,null,facts);changed(jdbc.update("update wf_workflow set lifecycle='ACTIVE',phase='EXECUTION',entity_revision=entity_revision+1 where workflow_id=? and lifecycle='READY' and entity_revision=?",workflow,revision+1));
        states.task(TaskLife.DRAFT,TaskLife.READY,null,facts);changed(jdbc.update("update wf_task set lifecycle='READY',entity_revision=1 where task_id=? and lifecycle='DRAFT' and entity_revision=0",task));
        UUID attempt=UUID.randomUUID(),context=UUID.randomUUID(),conversation=UUID.randomUUID();
        jdbc.update("insert into wf_attempt(attempt_id,task_id,workflow_id,binding_id,binding_generation,assigned_role,lifecycle,entity_revision,execution_closed) values(?,?,?,?,1,'DEVELOPER','CREATED',0,false)",attempt,task,workflow,binding);
        changed(jdbc.update("update wf_task set current_attempt_id=?,entity_revision=2 where task_id=? and entity_revision=1",attempt,task));
        workspaces.requireLocked(scope,command.profileId(),inputs.workspace);
        var proof=inputs.profile;
        jdbc.update("insert into wf_execution_context(execution_context_id,host_id,project_id,workflow_id,task_id,attempt_id,binding_id,binding_generation,profile_id,workspace_id,conversation_id,profile_key,key_sha256,probe_id,observation_sha256,assessment_id,review_sha256) values(?,?,?,?,?,?,?,1,?,?,?,?,?,?,?,?,?)",context,scope.lease.gate().hostId(),scope.project,workflow,task,attempt,binding,command.profileId(),command.workspaceId(),conversation,proof.key().bytes(),proof.key().fingerprint(),proof.probeId(),proof.observationSha256(),proof.assessmentId(),proof.reviewSha256());
        changed(jdbc.update("update wf_workspace_preparation set state='BOUND',record_revision=record_revision+1,binding_id=?,attempt_id=?,execution_context_id=? where workspace_id=? and record_revision=? and state='READY'",binding,attempt,context,command.workspaceId(),inputs.workspace.revision()));
        // The forward BEFORE INSERT attempt trigger charged this exact new attempt once. T2 creates only a turn.
        scope.require(workflow);projection.binding(workflow,binding,scope.lease);projection.workspace(workflow,command.workspaceId(),scope.lease);projection.task(workflow,task,scope.lease);projection.attempt(workflow,attempt,scope.lease);projection.workflow(workflow,scope.lease);
        long sequence=jdbc.queryForObject("select workflow_seq from wf_workflow where workflow_id=?",Long.class,workflow);return new Prepared(task,attempt,binding,context,revision+2,sequence);
    }
    private static void changed(int count){if(count!=1)throw conflict("STATE_CONFLICT",null);}
    private static WorkflowMailboxStore.Conflict conflict(String reason,Long revision){return new WorkflowMailboxStore.Conflict(reason,revision,null);}
}
