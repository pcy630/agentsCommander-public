package dev.agentsmaster.persistence.workflow;
import dev.agentsmaster.domain.workflow.WorkflowFoundation.Profile;
import dev.agentsmaster.domain.workflow.WorkflowModel.AcceptanceMode;
import dev.agentsmaster.persistence.workflow.qualification.ExecutionProfileKey;
import dev.agentsmaster.persistence.workflow.representation.ExpectedWorkflowScope;
import java.nio.file.*;
import java.util.*;
import tools.jackson.databind.JsonNode;
/** Initial immutable registration deliberately precedes qualification; no registered row asserts PASS. */
public final class WorkflowProfilePreparation {
    public record Configured(String sha256,String harness,String version,String model,AcceptanceMode mode,String facts){}
    public Configured readConfigured(Path file,String expectedSha)throws Exception{
        byte[] bytes=Files.readAllBytes(file);if(bytes.length>262144||expectedSha==null||!expectedSha.equals(ExecutionProfileKey.sha256(bytes)))throw new IllegalStateException("PROFILE_CONFIGURATION_PIN_MISMATCH");
        JsonNode n=WorkflowJcs.parse(bytes,262144);if(!Set.copyOf(n.propertyNames()).equals(Set.of("harness","harnessVersion","model","acceptanceMode","sanitizedFacts")))throw new IllegalArgumentException("PROFILE_CONFIGURATION_INVALID");
        for(String key:List.of("harness","harnessVersion","model","acceptanceMode"))if(!n.path(key).isString()||n.path(key).asString().isBlank())throw new IllegalArgumentException("PROFILE_CONFIGURATION_INVALID");
        if(!n.path("sanitizedFacts").isObject())throw new IllegalArgumentException("PROFILE_CONFIGURATION_INVALID");
        return new Configured(expectedSha,n.path("harness").asString(),n.path("harnessVersion").asString(),n.path("model").asString(),AcceptanceMode.valueOf(n.path("acceptanceMode").asString()),n.path("sanitizedFacts").toString());
    }
    public UUID stageCandidate(WorkflowPreparationScope scope,UUID workflow,long expectedRevision,Configured config){
        scope.require(workflow);var states=scope.jdbc.query("select entity_revision,lifecycle from wf_workflow where workflow_id=? and deleted_at is null for update",(r,n)->new Object[]{r.getLong(1),r.getString(2)},workflow);
        if(states.size()!=1)throw new WorkflowMailboxStore.Conflict("NOT_FOUND",null,null);Object[] w=states.getFirst();
        if((Long)w[0]!=expectedRevision)throw new WorkflowMailboxStore.Conflict("VERSION_CONFLICT",(Long)w[0],null);if(!"DRAFT".equals(w[1]))throw new WorkflowMailboxStore.Conflict("STATE_CONFLICT",(Long)w[0],null);
        scope.requireActiveGrant(workflow);UUID id=UUID.randomUUID();Profile p=new Profile(id,workflow,config.harness,config.version,config.model,config.mode,config.facts);var journal=new WorkflowProjectionJournal(scope.jdbc);
        var decoded=journal.prepareNewProfile(p,new ExpectedWorkflowScope(scope.lease.gate().hostId(),scope.project,workflow));journal.insertProfile(workflow,decoded,scope.lease);
        scope.jdbc.update("insert into wf_profile_stage(profile_id,workflow_id,configuration_sha256,staged_by,credential_generation) values(?,?,?,?,?)",id,workflow,config.sha256,scope.actorId(),scope.credentialGeneration());
        if(scope.jdbc.update("update wf_workflow set entity_revision=entity_revision+1 where workflow_id=? and entity_revision=?",workflow,expectedRevision)!=1)throw new WorkflowMailboxStore.Conflict("VERSION_CONFLICT",expectedRevision,null);
        journal.publishProfile(workflow,decoded,scope.lease);new WorkflowExecutionProjection(scope.jdbc).workflow(workflow,scope.lease);return id;
    }
}
