package dev.agentsmaster.persistence.workflow;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** A successor must have its own qualified, sealed workspace containing the rejected input. */
final class WorkflowManagedRepair {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    record Target(UUID workflow, UUID profile, UUID workspace, long revision, String input, String title,
                  JsonNode requirements, String instruction, JsonNode review, String manifest) {}
    record Plan(Target target, WorkflowCommandInput.Prepare command, SingleDeveloperTemplateService.Inputs inputs,
                WorkflowMailboxStore.PrepareConsumer consumer) {}

    static Target target(JdbcTemplate jdbc, UUID project, UUID parent, UUID result, long revision) {
        var rows=jdbc.query("""
            select child.workflow_id, p.workspace_id, pc.profile_id, child.entity_revision, pcfg.configuration_sha256,
                tc.title, rs.ordered_requirements, msg.body, a.review, c.manifest->>'manifestDigest' digest,
                case when c.revision=1 then close.final_input_digest else c.manifest->>'inputDigest' end input
            from wf_workflow child join wf_workspace_preparation p using(workflow_id,project_id)
            join wf_profile_workspace_candidate pc using(workspace_id,workflow_id)
            join wf_profile_stage pcfg using(profile_id,workflow_id)
            join wf_candidate_revision c on c.workflow_id=child.predecessor_id
            join wf_quality_state qs on qs.workflow_id=c.workflow_id and qs.result_id=c.result_id and qs.candidate_revision=c.revision
            join wf_qa_assignment a on a.workflow_id=c.workflow_id and a.result_id=c.result_id and a.candidate_revision=c.revision
            join wf_managed_result mr on mr.result_id=c.result_id
            join wf_managed_submit_intent i on i.run_id=mr.run_id and i.workflow_id=c.workflow_id
            join wf_profile_stage cfg on cfg.profile_id=i.profile_id and cfg.configuration_sha256=pcfg.configuration_sha256
            join wf_message_version msg on msg.message_id=i.message_id
            join wf_managed_execution_closeout close on close.run_id=i.run_id
            join wf_task_contract_snapshot tc on tc.task_id=i.task_id
            join wf_acceptance_requirement_set rs using(requirement_set_id)
            where child.project_id=? and child.predecessor_id=? and c.result_id=? and c.revision=?
                and child.lifecycle='DRAFT' and child.recovery='NONE' and not child.dispatch_paused
                and p.state='READY' and qs.state='REJECTED' and a.superseded_at is null
                and a.review->>'status'='REJECTED'
            """,(r,n)->new Target(r.getObject("workflow_id",UUID.class),r.getObject("profile_id",UUID.class),
                r.getObject("workspace_id",UUID.class),r.getLong("entity_revision"),r.getString("input"),
                r.getString("title"),JSON.readTree(r.getString("ordered_requirements")),r.getString("body"),
                JSON.readTree(r.getString("review")),r.getString("digest")),project,parent,result,revision);
        if(rows.size()!=1)throw new WorkflowMailboxStore.Conflict("CAPABILITY_UNVERIFIED",null,null);
        return rows.getFirst();
    }

    /** Freeze the grant's remaining native execution time and retained managed output bytes. */
    static void budget(JdbcTemplate jdbc,UUID workflow,tools.jackson.databind.node.ObjectNode facts) {
        var budget=jdbc.queryForMap("""
            select b.budget_scope_id,b.max_wall_seconds,b.max_artifact_bytes
            from wf_workflow w join wf_budget_scope b using(budget_scope_id) where w.workflow_id=? for update of b
            """,workflow);
        UUID scope=(UUID)budget.get("budget_scope_id");
        var prior=jdbc.queryForMap("""
            select count(*) filter(where r.state is distinct from 'ENDED' or (r.started_at is not null and r.stopped_at is null)) unfinished,
                   ceil(coalesce(sum(extract(epoch from(r.stopped_at-r.started_at))*1000),0)) as used_ms
            from wf_workflow w join wf_managed_submit_intent i using(workflow_id)
            left join task_run r on r.run_id=i.run_id where w.budget_scope_id=?
            """,scope);
        if(((Number)prior.get("unfinished")).longValue()!=0)throw new WorkflowMailboxStore.Conflict("STOP_UNCONFIRMED",null,null);
        var usedBytes=jdbc.queryForObject("""
            select coalesce(sum((file->>'size')::numeric),0) from wf_workflow w join wf_managed_submit_intent i using(workflow_id)
            join wf_managed_result m using(run_id) cross join lateral jsonb_array_elements(m.artifact_manifest) file
            where w.budget_scope_id=?
            """,java.math.BigDecimal.class,scope);
        var time=java.math.BigDecimal.valueOf(((Number)budget.get("max_wall_seconds")).longValue()).movePointRight(3)
            .subtract((java.math.BigDecimal)prior.get("used_ms"));
        var bytes=java.math.BigDecimal.valueOf(((Number)budget.get("max_artifact_bytes")).longValue()).subtract(usedBytes);
        if(time.signum()<=0 || bytes.signum()<=0)throw new WorkflowMailboxStore.Conflict("BUDGET_EXHAUSTED",null,null);
        facts.put("remainingWallMillis",time.min(java.math.BigDecimal.valueOf(Long.MAX_VALUE)).longValueExact())
            .put("remainingArtifactBytes",bytes.longValueExact());
    }

    static WorkflowCommandInput.Prepare preparation(Target target) {
        var root=envelope("PREPARE_AND_ACTIVATE_WORKFLOW",target.revision());
        var payload=root.putObject("payload").put("profileId",target.profile().toString())
            .put("workspaceId",target.workspace().toString()).put("taskTitle",target.title())
            .put("acceptanceMode","BOUNDARY_MANIFEST");
        payload.set("acceptanceRequirements",target.requirements());
        return WorkflowCommandInput.prepare(JSON.writeValueAsBytes(root));
    }

    static WorkflowCommandInput.Post assignment(Target target, SingleDeveloperTemplateService.Prepared task) {
        // The complete QA findings and frozen identity are in the immutable task contract.
        // Keep the original bounded work instruction across both rounds.
        var root=envelope("POST_MESSAGE",task.workflowRevision());
        root.putObject("payload").put("taskId",task.taskId().toString()).put("attemptId",task.attemptId().toString())
            .put("text",target.instruction()).put("expectedContractRevision","0").put("expectedBindingGeneration","1")
            .put("requestedMode","NEXT_SAFE_BOUNDARY");
        return WorkflowCommandInput.post(JSON.writeValueAsBytes(root));
    }

    private static tools.jackson.databind.node.ObjectNode envelope(String type,long revision) {
        return JSON.createObjectNode().put("schemaVersion",1).put("commandId",UUID.randomUUID().toString())
            .put("expectedEntityRevision",Long.toString(revision)).put("type",type);
    }
}
