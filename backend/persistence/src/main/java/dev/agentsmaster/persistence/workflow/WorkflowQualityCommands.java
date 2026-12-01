package dev.agentsmaster.persistence.workflow;

import static dev.agentsmaster.persistence.workflow.WorkflowCandidateStore.conflict;
import static dev.agentsmaster.persistence.workflow.WorkflowCandidateStore.id;
import static dev.agentsmaster.persistence.workflow.WorkflowCandidateStore.one;

import dev.agentsmaster.persistence.workflow.WorkflowCandidateStore.Scope;
import dev.agentsmaster.persistence.workflow.WorkflowCandidateStore.Source;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Runs inside the authenticated Workflow mailbox transaction. */
public final class WorkflowQualityCommands {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private final JdbcTemplate jdbc;
    private final WorkflowCandidateStore candidates;
    private final WorkflowExecutionProjection projection;
    private final WorkflowQualityControl control;

    public WorkflowQualityCommands(JdbcTemplate jdbc,WorkflowCandidateStore candidates,
                                   WorkflowExecutionProjection projection) {
        this.jdbc=jdbc;
        this.candidates=candidates;
        this.projection=projection;
        this.control=new WorkflowQualityControl(jdbc);
    }

    public record QaActor(UUID assignmentId,UUID project,UUID workflow,UUID result,long revision) { }
    private record Current(UUID result,long revision,String state,UUID humanActor) { }
    private record Assignment(UUID actor,UUID binding,UUID task,UUID attempt,String environment,
                              Instant expires,boolean claimed,JsonNode review) {
        String revision() { return review!=null ? "2" : claimed ? "1" : "0"; }
    }

    void lockQaIssuer(QaActor qa) {
        var rows=jdbc.queryForList("""
            select admin.actor_id from wf_qa_assignment a join console_administrator admin on admin.actor_id=a.assigned_by
            where a.actor_id=? and a.assigned_generation=admin.credential_generation and admin.enabled
            for share of admin
            """,UUID.class,qa.assignmentId());
        if (rows.isEmpty()) throw conflict("UNAUTHENTICATED");
    }

    public void requireQaScope(Scope scope,QaActor qa) {
        if (!scope.project().equals(qa.project()) || !scope.workflow().equals(qa.workflow())
            || !scope.result().equals(qa.result()) || scope.revision()!=qa.revision()) throw conflict("NOT_FOUND");
        boolean active=Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists(select 1 from wf_qa_active_credential where assignment_id=? and
                project_id=? and workflow_id=? and result_id=? and candidate_revision=?)
            """,Boolean.class,qa.assignmentId(),scope.project(),scope.workflow(),scope.result(),scope.revision()));
        if (!active) throw conflict("UNAUTHENTICATED");
    }

    WorkflowCandidateStore.Prepared prepare(UUID project,UUID workflow,WorkflowCommandInput.Quality command) {
        return switch (command.type()) {
            case "REPORT_RESULT" -> candidates.prepare(project,workflow,result(command.payload()),false);
            case "RETURN_CONTROL" -> candidates.prepare(project,workflow,result(command.payload()),true);
            default -> null;
        };
    }

    void preflight(UUID project,UUID workflow,UUID actor,WorkflowCommandInput.Quality command) {
        if ("REQUEST_REWORK".equals(command.type())) {
            Current current=requireCurrent(workflow,result(command.payload()),seq(command.payload(),"candidateRevision"));
            if (!"REJECTED".equals(current.state())) throw conflict("STATE_CONFLICT");
            if (Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists(select 1 from wf_task t join wf_task_contract_snapshot c using(task_id)
                    join wf_defect_lineage d on d.goal_id=t.goal_id and
                    (d.defect_id=t.defect_id or d.fingerprint='quality-repair:'||c.requirement_set_id::text)
                    where t.workflow_id=? and d.automatic_rework_used>=2)
                """,Boolean.class,workflow))) throw conflict("REWORK_LIMIT_REACHED");
        } else if ("RETURN_CONTROL".equals(command.type())) {
            Current current=requireCurrent(workflow,result(command.payload()),seq(command.payload(),"candidateRevision"));
            if (!actor.equals(current.humanActor())) throw conflict("FORBIDDEN");
        } else if ("REPORT_RESULT".equals(command.type()) && current(workflow)!=null) {
            throw conflict("STATE_CONFLICT");
        }
    }

    UUID apply(UUID project,UUID workflow,UUID actor,long credentialGeneration,
               QaActor qa,WorkflowCommandInput.Quality command,WorkflowCandidateStore.Prepared prepared,
               WorkflowFormatGateRepository.WriterLease lease) {
        JsonNode payload=command.payload();
        switch(command.type()) {
            case "REPORT_RESULT" -> publishInitial(project,workflow,payload,prepared,lease);
            case "ASSIGN_QA" -> assign(project,workflow,actor,credentialGeneration,payload);
            case "ACCEPT_TASK" -> claim(qa,payload);
            case "REPORT_REVIEW" -> review(qa,payload,lease);
            case "REQUEST_REWORK" -> {
                UUID result=result(payload);
                long revision=seq(payload,"candidateRevision");
                requireCurrent(workflow,result,revision);
                Source source=candidates.source(project,workflow,result);
                if (!canDeliver(workflow,source.task())) throw conflict("STOP_UNCONFIRMED");
                UUID defect=control.apply(project,workflow,actor,result,revision,command.type());
                jdbc.update("update wf_workflow set lifecycle='ENDED',outcome='FAILED',entity_revision=entity_revision+1 where workflow_id=?",workflow);
                projection.task(workflow,source.task(),lease);
                projection.workflow(workflow,lease);
                return defect;
            }
            case "TAKE_OVER","RETURN_CONTROL" -> {
                UUID result=result(payload);
                long revision=seq(payload,"candidateRevision");
                requireCurrent(workflow,result,revision);
                if ("RETURN_CONTROL".equals(command.type())) requireSameSource(project,workflow,result,prepared);
                supersede(workflow,result,revision,lease);
                control.apply(project,workflow,actor,result,revision,command.type());
                if ("RETURN_CONTROL".equals(command.type())) {
                    Scope next=new Scope(project,workflow,result,Math.addExact(revision,1));
                    candidates.freeze(next,prepared);
                    publish(workflow,"CANDIDATE",result,lease);
                }
            }
            default -> throw conflict("INVALID_REQUEST");
        }
        jdbc.update("update wf_workflow set entity_revision=entity_revision+1 where workflow_id=?",workflow);
        projection.workflow(workflow,lease);
        return null;
    }

    private void publishInitial(UUID project,UUID workflow,JsonNode payload,WorkflowCandidateStore.Prepared prepared,
                                WorkflowFormatGateRepository.WriterLease lease) {
        UUID result=result(payload);
        if (current(workflow)!=null) throw conflict("STATE_CONFLICT");
        Source source=requireSameSource(project,workflow,result,prepared);
        if (payload.has("candidate")) {
            JsonNode claim=payload.path("candidate");
            expect(source.taskRevision(),payload,"expectedTaskRevision");
            expect(source.attemptRevision(),payload,"expectedAttemptRevision");
            expect(source.contractRevision(),payload,"expectedContractRevision");
            expect(source.bindingGeneration(),payload,"expectedBindingGeneration");
            expect(1,claim,"candidateRevision");
            if (!matches(claim,"taskId",source.task()) || !matches(claim,"attemptId",source.attempt())
                || !matches(claim,"executionContextId",source.context()) || !matches(claim,"sourceRevision",source.head())
                || !matches(claim,"manifestDigest",source.originalDigest()) || !matches(claim,"environmentDigest",source.environment())
                || !claim.path("complete").asBoolean()
                || (!payload.path("acceptedAssignment").isNull() && !payload.path("acceptedAssignment").equals(assignmentClaim(source.receipt()))))
                throw conflict("CANDIDATE_INTEGRITY");
        }
        candidates.freeze(new Scope(project,workflow,result,1),prepared);
        publish(workflow,"CANDIDATE",result,lease);
    }

    private Source requireSameSource(UUID project,UUID workflow,UUID result,WorkflowCandidateStore.Prepared prepared) {
        Source actual=candidates.source(project,workflow,result);
        if (prepared==null || !prepared.source().equals(actual)) throw conflict("STATE_CONFLICT");
        String lifecycle=jdbc.queryForObject("select lifecycle from wf_task where task_id=? for update",String.class,actual.task());
        if (!"REVIEW_PENDING".equals(lifecycle)) throw conflict("STATE_CONFLICT");
        return actual;
    }

    private void assign(UUID project,UUID workflow,UUID actor,long generation,JsonNode payload) {
        UUID result=result(payload);
        long revision=seq(payload,"candidateRevision");
        Current current=requireCurrent(workflow,result,revision);
        Scope scope=new Scope(project,workflow,result,revision);
        Source source=candidates.source(project,workflow,result);
        String env=payload.path("environmentDigest").asString();
        if (source.developer().equals(actor) || source.environment().equals(env)) throw conflict("FORBIDDEN");
        Instant expiry=OffsetDateTime.parse(payload.path("expiresAt").asString()).toInstant();
        Instant now=Instant.now();
        if (!expiry.isAfter(now) || expiry.isAfter(now.plus(Duration.ofDays(7)))) throw conflict("INVALID_REQUEST");
        if (!candidates.intact(scope)) throw conflict("CANDIDATE_INTEGRITY");
        if (!"FROZEN".equals(current.state())) {
            boolean expired=("ASSIGNED".equals(current.state()) || "CLAIMED".equals(current.state()))
                && jdbc.update("""
                   update wf_qa_assignment set superseded_at=clock_timestamp()
                   where workflow_id=? and result_id=? and candidate_revision=? and superseded_at is null
                     and expires_at<=clock_timestamp() and review is null
                   """,workflow,result,revision)==1;
            if (!expired) throw conflict("STATE_CONFLICT");
        }
        if (jdbc.update("""
            insert into wf_qa_assignment(binding_id,actor_id,workflow_id,result_id,candidate_revision,
                task_id,attempt_id,credential_digest,environment_digest,expires_at,assigned_by,assigned_generation)
            values(?,?,?,?,?,?,?,?,?,?,?,?) on conflict(credential_digest) do nothing
            """,UUID.randomUUID(),UUID.randomUUID(),workflow,result,revision,UUID.randomUUID(),UUID.randomUUID(),
            payload.path("credentialDigest").asString(),env,Timestamp.from(expiry),actor,generation)!=1)
            throw conflict("STATE_CONFLICT");
        state(workflow,"ASSIGNED");
    }

    private void claim(QaActor qa,JsonNode payload) {
        Scope scope=scope(qa);
        Current current=requireCurrent(qa.workflow(),qa.result(),qa.revision());
        if (!"ASSIGNED".equals(current.state())) throw conflict("STATE_CONFLICT");
        Assignment assignment=assignment(scope,qa);
        expect(0,payload,"expectedTaskRevision");
        expect(0,payload,"expectedAttemptRevision");
        expect(1,payload,"expectedBindingGeneration");
        if (!claim(scope,assignment).equals(payload.path("acceptedAssignment"))) throw conflict("FORBIDDEN");
        jdbc.update("update wf_qa_assignment set claimed_at=clock_timestamp() where actor_id=?",qa.assignmentId());
        state(qa.workflow(),"CLAIMED");
    }

    private void review(QaActor qa,JsonNode payload,WorkflowFormatGateRepository.WriterLease lease) {
        Scope scope=scope(qa);
        Current current=requireCurrent(qa.workflow(),qa.result(),qa.revision());
        if (!"CLAIMED".equals(current.state())) throw conflict("STATE_CONFLICT");
        Assignment assignment=assignment(scope,qa);
        Source source=candidates.source(qa.project(),qa.workflow(),qa.result());
        expect(1,payload,"expectedReviewTaskRevision");
        expect(1,payload,"expectedReviewAttemptRevision");
        expect(source.taskRevision(),payload,"expectedTargetTaskRevision");
        expect(1,payload,"expectedBindingGeneration");
        JsonNode report=payload.path("review");
        if (!matches(report,"resultId",qa.result()) || seq(report,"candidateRevision")!=qa.revision())
            throw conflict("CANDIDATE_REVISION_STALE");
        if (qa.assignmentId().equals(source.developer()) || !matches(report,"reviewTargetTaskId",source.task())
            || !matches(report,"reviewTaskId",assignment.task()) || !matches(report,"reviewAttemptId",assignment.attempt())
            || !matches(report,"reviewerBindingId",assignment.binding()) || !matches(report,"environmentDigest",assignment.environment())
            || !matches(report,"acceptanceDigest",source.acceptanceDigest())) throw conflict("FORBIDDEN");

        var submitted=new HashMap<String,JsonNode>();
        for (JsonNode entry : report.path("checks")) {
            if (!entry.path("waiver").isNull() || submitted.put(entry.path("checkId").asString(),entry)!=null)
                throw conflict("INVALID_REQUEST");
        }
        ArrayNode checks=checks(assignment,source);
        boolean passed=true;
        for (JsonNode requirement : checks) {
            ObjectNode check=(ObjectNode)requirement;
            JsonNode entry=submitted.remove(check.path("checkId").asString());
            if (entry!=null) {
                if (!entry.path("required").asBoolean() || !entry.path("name").equals(check.path("name")))
                    throw conflict("INVALID_REQUEST");
                check.set("status",entry.path("status"));
                check.set("evidenceRef",entry.path("evidenceRef"));
            }
            passed &= "PASS".equals(check.path("status").asString())
                && check.path("evidenceRef").isString() && !check.path("evidenceRef").asString().isBlank();
        }
        if (!submitted.isEmpty()) throw conflict("INVALID_REQUEST");

        boolean intact=candidates.intact(scope);
        boolean closed=canDeliver(qa.workflow(),source.task());
        boolean accepted=passed && intact && closed;
        ObjectNode finalReview=reviewIdentity(scope,assignment,source)
            .put("status",accepted?"ACCEPTED":"REJECTED")
            .put("executionCloseout",closed?"CONFIRMED":"UNCONFIRMED")
            .put("candidateIntegrity",intact?"VERIFIED":"INVALID").put("reviewerIdentity","VERIFIED");
        finalReview.set("checks",checks);
        if (accepted) finalReview.put("acceptanceDisposition","PASSED"); else finalReview.putNull("acceptanceDisposition");
        jdbc.update("update wf_qa_assignment set review=cast(? as jsonb) where actor_id=?",finalReview.toString(),qa.assignmentId());
        state(qa.workflow(),accepted?"DELIVERED":"REJECTED");
        publish(qa.workflow(),"REVIEW",assignment.task(),lease);
        if (accepted) {
            if (jdbc.update("""
                update wf_task set lifecycle='ENDED',outcome='ACCEPTED',entity_revision=entity_revision+1
                where task_id=? and lifecycle='REVIEW_PENDING'
                """,source.task())!=1) throw conflict("STATE_CONFLICT");
            jdbc.update("update wf_workflow set lifecycle='ENDED',outcome='COMPLETED',phase='DELIVERY' where workflow_id=?",qa.workflow());
            projection.task(qa.workflow(),source.task(),lease);
        }
    }

    private boolean canDeliver(UUID workflow,UUID target) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            select not exists(select 1 from wf_task where workflow_id=? and task_id<>?
                and (lifecycle<>'ENDED' or outcome is distinct from 'ACCEPTED'))
              and not exists(select 1 from wf_attempt where workflow_id=? and not execution_closed)
              and not exists(select 1 from wf_queue_slot where workflow_id=? and queue_state in ('QUEUED','CLAIMED'))
              and not exists(select 1 from wf_managed_submit_intent i
                  left join wf_managed_terminal_effect e using(run_id)
                  where i.workflow_id=? and e.stop_consumed_at is null)
              and not exists(select 1 from wf_claim_resource c join wf_managed_submit_intent i on i.run_id=c.holder_run_id
                  where i.workflow_id=?)
            """,Boolean.class,workflow,target,workflow,workflow,workflow,workflow));
    }

    public JsonNode qaPackage(Scope scope,QaActor qa) {
        Current current=requireCurrent(scope.workflow(),scope.result(),scope.revision());
        Assignment assignment=assignment(scope,qa);
        Source source=candidates.source(scope.project(),scope.workflow(),scope.result());
        ObjectNode result=reviewIdentity(scope,assignment,source)
            .put("schemaVersion",1).put("projectId",scope.project().toString()).put("workflowId",scope.workflow().toString())
            .put("manifestDigest",candidates.manifest(scope).path("manifestDigest").asString())
            .put("reviewTaskRevision",assignment.revision()).put("reviewAttemptRevision",assignment.revision())
            .put("targetTaskRevision",Long.toString(source.taskRevision())).put("bindingGeneration","1")
            .put("workflowRevision",jdbc.queryForObject("select entity_revision::text from wf_workflow where workflow_id=? and project_id=?",
                String.class,scope.workflow(),scope.project()))
            .put("expiresAt",assignment.expires().toString())
            .put("status",switch(current.state()) {
                case "DELIVERED","REJECTED" -> current.state();
                case "ASSIGNED","CLAIMED" -> assignment.expires().isAfter(Instant.now())?current.state():"STALE";
                default -> "STALE";
            });
        result.set("acceptedAssignment",claim(scope,assignment));
        result.set("review",assignment.review());
        result.set("checks",assignment.review()==null ? checks(assignment,source) : assignment.review().path("checks"));
        return result;
    }

    private Assignment assignment(Scope scope,QaActor qa) {
        if (qa!=null) requireQaScope(scope,qa);
        return one(jdbc.query("""
            select a.* from wf_qa_assignment a join wf_workflow w using(workflow_id)
            where w.project_id=? and a.workflow_id=? and a.result_id=? and a.candidate_revision=?
              and a.superseded_at is null and (cast(? as uuid) is null or a.actor_id=?)
            """,(r,n)->new Assignment(id(r,"actor_id"),id(r,"binding_id"),id(r,"task_id"),id(r,"attempt_id"),
                r.getString("environment_digest"),r.getTimestamp("expires_at").toInstant(),
                r.getTimestamp("claimed_at")!=null,r.getString("review")==null?null:JSON.readTree(r.getString("review"))),
            scope.project(),scope.workflow(),scope.result(),scope.revision(),qa==null?null:qa.assignmentId(),qa==null?null:qa.assignmentId()));
    }

    private ObjectNode claim(Scope scope,Assignment assignment) {
        return JSON.createObjectNode().put("messageId",assignment.actor().toString()).put("messageRevision","0")
            .put("taskId",assignment.task().toString()).put("attemptId",assignment.attempt().toString())
            .put("contractRevision","0").put("bindingGeneration","1")
            .put("inputDigest",candidates.manifest(scope).path("manifestDigest").asString());
    }

    private static ObjectNode reviewIdentity(Scope scope,Assignment assignment,Source source) {
        return JSON.createObjectNode().put("reviewTaskId",assignment.task().toString())
            .put("reviewAttemptId",assignment.attempt().toString()).put("reviewTargetTaskId",source.task().toString())
            .put("resultId",scope.result().toString()).put("candidateRevision",Long.toString(scope.revision()))
            .put("acceptanceDigest",source.acceptanceDigest()).put("environmentDigest",assignment.environment())
            .put("reviewerBindingId",assignment.binding().toString());
    }

    private static ObjectNode assignmentClaim(JsonNode receipt) {
        var claim=JSON.createObjectNode();
        for(String field:java.util.List.of("messageId","messageRevision","taskId","attemptId","contractRevision","inputDigest","bindingGeneration"))
            claim.set(field,receipt.get(field));
        return claim;
    }

    private static ArrayNode checks(Assignment assignment,Source source) {
        ArrayNode results=JSON.createArrayNode();
        for (JsonNode requirement : source.requirements()) {
            UUID check=UUID.nameUUIDFromBytes((assignment.task()+":"+requirement.path("key").asString()).getBytes(StandardCharsets.UTF_8));
            results.addObject().put("checkId",check.toString()).put("name",requirement.path("text").asString())
                .put("required",true).put("status","UNKNOWN").putNull("evidenceRef").putNull("waiver");
        }
        return results;
    }

    private void supersede(UUID workflow,UUID result,long revision,WorkflowFormatGateRepository.WriterLease lease) {
        var tasks=jdbc.query("""
            update wf_qa_assignment set superseded_at=clock_timestamp(),
                review=case when review is null then null else jsonb_set(review,'{status}','"STALE"') end
            where workflow_id=? and result_id=? and candidate_revision=? and superseded_at is null
            returning task_id,review
            """,(r,n)->r.getString("review")==null?null:id(r,"task_id"),workflow,result,revision);
        for (UUID task : tasks) if (task!=null) publish(workflow,"REVIEW",task,lease);
    }

    private Current current(UUID workflow) {
        var rows=jdbc.query("select * from wf_quality_state where workflow_id=?",
            (r,n)->new Current(id(r,"result_id"),r.getLong("candidate_revision"),r.getString("state"),id(r,"human_actor_id")),workflow);
        return rows.isEmpty()?null:rows.getFirst();
    }

    private Current requireCurrent(UUID workflow,UUID result,long revision) {
        Current current=current(workflow);
        if (current==null || !current.result().equals(result)) throw conflict("NOT_FOUND");
        if (current.revision()!=revision) throw conflict("CANDIDATE_REVISION_STALE");
        return current;
    }

    private void state(UUID workflow,String state) {
        jdbc.update("update wf_quality_state set state=?,human_actor_id=null where workflow_id=?",state,workflow);
    }

    private void publish(UUID workflow,String kind,UUID id,WorkflowFormatGateRepository.WriterLease lease) {
        var gate=lease.gate();
        jdbc.query("select wf_publish_quality_projection(?,?,?,?,?,?,?)",r -> { },gate.hostId(),gate.epoch(),
            gate.readerFloor(),workflow,kind,id,UUID.randomUUID());
    }

    static Scope scope(QaActor qa) {
        return new Scope(qa.project(),qa.workflow(),qa.result(),qa.revision());
    }

    private static UUID result(JsonNode payload) {
        return UUID.fromString((payload.has("candidate")?payload.path("candidate"):payload).path("resultId").asString());
    }

    private static boolean matches(JsonNode value,String field,Object expected) {
        return expected.toString().equals(value.path(field).asString());
    }

    private static long seq(JsonNode node,String field) {
        return Long.parseLong(node.path(field).asString());
    }

    private static void expect(long expected,JsonNode node,String field) {
        if (seq(node,field)!=expected) throw new WorkflowMailboxStore.Conflict("VERSION_CONFLICT",expected,null);
    }
}
