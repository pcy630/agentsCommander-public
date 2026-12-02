package dev.agentsmaster.persistence.workflow;

import dev.agentsmaster.persistence.workflow.qualification.ExecutionProfileKey;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

public final class WorkflowCandidateStore {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final JdbcTemplate jdbc;
    private final WorkflowWorkspacePreparation workspaces;
    private final String git;

    public WorkflowCandidateStore(JdbcTemplate jdbc, WorkflowWorkspacePreparation workspaces, String git) {
        this.jdbc = jdbc;
        this.workspaces = workspaces;
        this.git = git;
    }

    public record Scope(UUID project, UUID workflow, UUID result, long revision) { }

    record Source(UUID run, UUID task, UUID attempt, UUID context, UUID workspace, UUID developer,
                  long taskRevision, long attemptRevision, long contractRevision, long bindingGeneration,
                  String base, String head, String input, String environment, String finalInput,
                  String originalDigest, JsonNode artifacts, JsonNode receipt, JsonNode requirements,
                  String acceptanceDigest, long maximumBytes) { }

    record Prepared(Source source, WorkflowCandidateFiles.Payload payload, String head, String finalInput, boolean returning) { }

    Source source(UUID project, UUID workflow, UUID result) {
        var sources = jdbc.query("""
            select mr.*, i.task_id, i.attempt_id, i.execution_context_id, i.binding_generation,
                x.workspace_id, p.base_revision, b.actor_id, t.entity_revision as task_revision,
                a.entity_revision as attempt_revision, t.contract_revision, c.final_input_digest,
                q.ordered_requirements, q.requirements_digest, least(budget.max_artifact_bytes,(tc.contract_json#>>'{repair,remainingArtifactBytes}')::bigint) as max_artifact_bytes
            from wf_managed_result mr
            join wf_managed_submit_intent i using(run_id)
            join wf_execution_context x using(execution_context_id)
            join wf_workspace_preparation p using(workspace_id)
            join wf_binding b on b.binding_id=i.binding_id and b.role='DEVELOPER'
            join wf_attempt a on a.attempt_id=i.attempt_id
            join wf_task t on t.task_id=i.task_id and t.current_attempt_id=a.attempt_id
            join wf_task_contract_snapshot tc on tc.task_id=t.task_id and tc.contract_revision=t.contract_revision
            join wf_acceptance_requirement_set q on q.requirement_set_id=tc.requirement_set_id
            join wf_workflow w on w.workflow_id=i.workflow_id and w.project_id=i.project_id
            join wf_budget_scope budget on budget.budget_scope_id=w.budget_scope_id
            join wf_managed_execution_closeout c using(run_id)
            join wf_managed_terminal_effect e using(run_id)
            join task_run r using(run_id)
            where i.project_id=? and i.workflow_id=? and mr.result_id=? and w.deleted_at is null
              and a.lifecycle='ENDED' and a.outcome='COMPLETED' and a.execution_closed
              and t.lifecycle in ('REVIEW_PENDING','ENDED') and e.stop_consumed_at is not null
              and r.state='ENDED' and r.end_reason='COMPLETED' and r.output_complete
              and r.started_at is not null and r.stopped_at is not null
            """, (r,n) -> new Source(
                id(r,"run_id"), id(r,"task_id"), id(r,"attempt_id"), id(r,"execution_context_id"),
                id(r,"workspace_id"), id(r,"actor_id"), r.getLong("task_revision"), r.getLong("attempt_revision"),
                r.getLong("contract_revision"), r.getLong("binding_generation"), r.getString("base_revision"),
                r.getString("source_revision"), r.getString("input_digest"), r.getString("environment_digest"),
                r.getString("final_input_digest"), r.getString("manifest_digest"), json(r,"artifact_manifest"),
                json(r,"acceptance_receipt"), json(r,"ordered_requirements"), r.getString("requirements_digest"),
                r.getLong("max_artifact_bytes")), project,workflow,result);
        if (sources.size()!=1) throw conflict("NOT_FOUND");
        return sources.getFirst();
    }

    Prepared prepare(UUID project, UUID workflow, UUID result, boolean returning) {
        Source source = source(project,workflow,result);
        try {
            var before = workspaces.recheck(project,workflow,source.workspace());
            String head = workspaces.currentRevision(before);
            if (!returning && (!source.head().equals(head) || !source.finalInput().equals(before.inputDigest())))
                throw conflict("CANDIDATE_INTEGRITY");
            var directory = returning ? before.path() : workspaces.frozenArtifactDirectory(source.run());
            WorkflowCandidateFiles.Payload payload = WorkflowCandidateFiles.capture(
                directory,source.artifacts(),before.path(),source.base(),git,source.maximumBytes(),returning);
            var after = workspaces.recheck(project,workflow,source.workspace());
            if (!before.inputDigest().equals(after.inputDigest()) || !head.equals(workspaces.currentRevision(after)))
                throw conflict("CANDIDATE_INTEGRITY");
            return new Prepared(source,payload,head,before.inputDigest(),returning);
        } catch (WorkflowMailboxStore.Conflict failure) {
            if ("CANDIDATE_INTEGRITY".equals(failure.reason())) throw failure;
            throw conflict("CANDIDATE_INTEGRITY");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw conflict("STORAGE_UNAVAILABLE");
        } catch (Exception unavailable) {
            throw conflict("CANDIDATE_INTEGRITY");
        }
    }

    void freeze(Scope scope, Prepared prepared) {
        Source source = prepared.source();
        var manifest = JSON.createObjectNode().put("schemaVersion",1)
            .put("resultId",scope.result().toString()).put("candidateRevision",Long.toString(scope.revision()))
            .put("executionContextId",source.context().toString()).put("sourceRevision",prepared.head())
            .put("originKind",prepared.returning()?"MANUAL_RETURN":"MANAGED_RUN").put("originatingRunId",source.run().toString())
            .put("baseRevision",source.base()).put("inputDigest",prepared.returning()?prepared.finalInput():source.input())
            .put("environmentDigest",source.environment()).put("complete",true)
            .put("createdAt",Instant.now().truncatedTo(ChronoUnit.MICROS).toString());
        var entries=manifest.putArray("entries");
        for (JsonNode file : prepared.payload().artifacts()) {
            entries.addObject().put("path",file.path("path").asString())
                .put("digest","sha256:"+file.path("sha256").asString())
                .put("sizeBytes",Long.toString(file.path("size").asLong())).put("kind","FILE");
        }
        String digest=WorkflowJcs.digest(manifest);
        manifest.put("manifestDigest",digest);
        var candidate = JSON.createObjectNode().put("resultId",scope.result().toString())
            .put("candidateRevision",Long.toString(scope.revision())).put("taskId",source.task().toString())
            .put("attemptId",source.attempt().toString()).put("executionContextId",source.context().toString())
            .put("manifestDigest",digest).put("sourceRevision",prepared.head())
            .put("environmentDigest",source.environment()).put("complete",true);
        var diff = JSON.createObjectNode().put("resultId",scope.result().toString())
            .put("candidateRevision",Long.toString(scope.revision())).put("manifestDigest",digest)
            .put("content",prepared.payload().diff()).put("truncated",prepared.payload().truncated())
            .putNull("expiresAt");
        diff.set("binaryPaths",JSON.valueToTree(prepared.payload().binaryPaths()));
        byte[] archive=prepared.payload().archive();
        jdbc.update("""
            insert into wf_candidate_revision(workflow_id,result_id,revision,candidate,manifest,archive,archive_digest,diff)
            values(?,?,?,cast(? as jsonb),cast(? as jsonb),?,?,cast(? as jsonb))
            """,scope.workflow(),scope.result(),scope.revision(),candidate.toString(),manifest.toString(),
            archive,archiveDigest(archive),diff.toString());
        jdbc.update("""
            insert into wf_quality_state(workflow_id,result_id,candidate_revision,state) values(?,?,?,'FROZEN')
            on conflict(workflow_id) do update set result_id=excluded.result_id,
              candidate_revision=excluded.candidate_revision,state='FROZEN',human_actor_id=null
            """,scope.workflow(),scope.result(),scope.revision());
    }

    public JsonNode manifest(Scope scope) {
        return value(scope, "manifest");
    }

    public JsonNode diff(Scope scope) {
        return value(scope, "diff");
    }

    private JsonNode value(Scope scope,String field) {
        String column = switch (field) {
            case "manifest" -> "c.manifest";
            case "diff" -> "c.diff";
            default -> throw new IllegalArgumentException();
        };
        return one(jdbc.query(scopedCandidate(column), (r,n) -> JSON.readTree(r.getString(1)),
            scope.project(),scope.workflow(),scope.result(),scope.revision()));
    }

    public byte[] archive(Scope scope) {
        return one(jdbc.query(scopedCandidate("c.archive, c.archive_digest"), (r,n) -> {
            byte[] bytes=r.getBytes(1);
            if (!archiveDigest(bytes).equals(r.getString(2))) throw conflict("STORAGE_UNAVAILABLE");
            return bytes;
        },scope.project(),scope.workflow(),scope.result(),scope.revision()));
    }

    boolean intact(Scope scope) {
        JsonNode manifest=manifest(scope);
        ObjectNode unsigned=((ObjectNode)manifest).deepCopy();
        String digest=unsigned.remove("manifestDigest").asString();
        if (!WorkflowJcs.digest(unsigned).equals(digest)) return false;
        archive(scope);
        return true;
    }

    private static String scopedCandidate(String columns) {
        return """
             select %s
             from wf_candidate_revision c join wf_workflow w using(workflow_id)
             where w.project_id=? and c.workflow_id=? and c.result_id=? and c.revision=? and w.deleted_at is null
             """.formatted(columns);
    }

    private static String archiveDigest(byte[] bytes) {
        return "sha256:"+ExecutionProfileKey.sha256(bytes);
    }

    static UUID id(ResultSet r,String column) throws SQLException { return r.getObject(column,UUID.class); }
    static JsonNode json(ResultSet r,String column) throws SQLException { return JSON.readTree(r.getString(column)); }
    static <T> T one(List<T> rows) {
        if (rows.size()!=1) throw conflict("NOT_FOUND");
        return rows.getFirst();
    }
    static WorkflowMailboxStore.Conflict conflict(String reason) {
        return new WorkflowMailboxStore.Conflict(reason,null,null);
    }
}
