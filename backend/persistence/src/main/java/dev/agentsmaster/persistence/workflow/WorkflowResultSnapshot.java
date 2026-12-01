package dev.agentsmaster.persistence.workflow;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import dev.agentsmaster.persistence.workflow.representation.DecodedSnapshotEntity.BusinessRejectionReason;
import tools.jackson.databind.json.JsonMapper;
/** Actual stopped output/files -> frozen result. Construction is private; no client verified flag. */
public final class WorkflowResultSnapshot {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private final UUID run,result;private final JsonNode manifest,artifacts;private final String source,finalInput;private final boolean valid;
    private final BusinessRejectionReason businessRejectionReason;
    private static final class BusinessRejection extends IllegalArgumentException {
        final BusinessRejectionReason reason;
        BusinessRejection(BusinessRejectionReason reason) { super(reason.name()); this.reason=reason; }
    }
    private WorkflowResultSnapshot(UUID run,UUID result,JsonNode manifest,JsonNode artifacts,String source,String finalInput,boolean valid,BusinessRejectionReason reason){this.businessRejectionReason=reason;this.run=run;this.result=result;this.manifest=manifest.deepCopy();this.artifacts=artifacts.deepCopy();this.source=source;this.finalInput=finalInput;this.valid=valid;}
    public static WorkflowResultSnapshot capture(JdbcTemplate jdbc,WorkflowWorkspacePreparation workspaces,UUID run)throws Exception{
        if(TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("RESULT_FILES_OUTSIDE_TRANSACTION");
        var i=jdbc.queryForMap("select i.*,r.state,r.end_reason,r.output_complete,r.output_truncated,r.output_dropped_frames,r.delivery_evidence->>'kind' as delivery_kind,r.delivery_evidence->>'reference' as delivery_turn,r.stopped_at,r.started_at,p.workspace_id,least(b.max_artifact_bytes,(tc.contract_json#>>'{repair,remainingArtifactBytes}')::bigint) as max_artifact_bytes from wf_managed_submit_intent i join task_run r using(run_id) join wf_task_contract_snapshot tc on tc.task_id=i.task_id join wf_execution_context x using(execution_context_id) join wf_workspace_preparation p using(workspace_id) join wf_workflow w on w.workflow_id=i.workflow_id join wf_budget_scope b on b.budget_scope_id=w.budget_scope_id where i.run_id=?",run);
        if(!"ENDED".equals(i.get("state"))||(i.get("started_at")!=null&&i.get("stopped_at")==null))throw new IllegalStateException("RESULT_REQUIRES_TERMINAL_AND_ACTUAL_STOP");
        var physical=workspaces.recheck((UUID)i.get("project_id"),(UUID)i.get("workflow_id"),(UUID)i.get("workspace_id"));String revision=workspaces.currentRevision(physical);
        JsonNode parsed=JSON.createObjectNode();var artifacts=JSON.createArrayNode();boolean valid=false;
        BusinessRejectionReason reason=null;
        if("COMPLETED".equals(i.get("end_reason"))&&Boolean.TRUE.equals(i.get("output_complete"))){
            var bodies=jdbc.queryForList("select body from message where run_id=? and role='agent' order by ordinal",String.class,run);
            if(bodies.size()==1){
                try{
                    String turn="NATIVE_ACK".equals(i.get("delivery_kind"))&&!Boolean.TRUE.equals(i.get("output_truncated"))
                        &&((Number)i.get("output_dropped_frames")).longValue()==0?(String)i.get("delivery_turn"):null;
                    byte[] bytes=ManagedFinalItem.select(jdbc,run,turn,bodies.getFirst());
                    if(bytes.length>4*1024*1024)throw new IllegalArgumentException("MANIFEST_TOO_LARGE");parsed=WorkflowJcs.parse(bytes,4*1024*1024);
                    JsonNode list=validateArtifacts(parsed,(String)i.get("assignment_digest"),physical.path(),
                        ((Number)i.get("max_artifact_bytes")).longValue());
                    Path destination=workspaces.artifactDirectory(run);
                    for(JsonNode item:list){String name=item.path("path").asString();Path source=confined(physical.path(),name),copy=destination.resolve(name).normalize();safeParents(destination,copy.getParent());if(!Files.exists(copy,LinkOption.NOFOLLOW_LINKS)){
                        Path temporary=copy.resolveSibling(copy.getFileName()+".partial-"+UUID.randomUUID());
                        try{copyBounded(source,temporary,item.path("size").asLong());if(!hash(temporary,item.path("size").asLong()).equals(item.path("sha256").asString()))throw new IllegalStateException("ARTIFACT_CHANGED_DURING_COPY");try{Files.move(temporary,copy,StandardCopyOption.ATOMIC_MOVE);}catch(java.nio.file.AtomicMoveNotSupportedException unsupported){Files.move(temporary,copy);}}finally{Files.deleteIfExists(temporary);}
                    }if(Files.isSymbolicLink(copy)||!hash(copy,item.path("size").asLong()).equals(item.path("sha256").asString()))throw new IllegalStateException("FROZEN_ARTIFACT_COPY_MISMATCH");artifacts.add(item.deepCopy());}
                    valid=true;
                }catch(tools.jackson.core.JacksonException | IllegalArgumentException invalid){
                    if(invalid instanceof BusinessRejection rejection)reason=rejection.reason;
                    parsed=JSON.createObjectNode().put("rejection","MANIFEST_INVALID_OR_INCOMPLETE");}
            }
        }
        return new WorkflowResultSnapshot(run,UUID.nameUUIDFromBytes(("workflow-result:"+run).getBytes(StandardCharsets.UTF_8)),parsed,artifacts,revision,physical.inputDigest(),valid,reason);
    }
    static JsonNode validateArtifacts(JsonNode parsed,String assignment,Path root,long limit)throws Exception {
        if(!parsed.path("schemaVersion").isIntegralNumber()||parsed.path("schemaVersion").asInt()!=1||!assignment.equals(parsed.path("acceptedAssignmentDigest").asString()))throw new IllegalArgumentException("MANIFEST_ASSIGNMENT_MISMATCH");
        fields(parsed,Set.of("schemaVersion","acceptedAssignmentDigest","complete","result"));
        if(!parsed.path("complete").isBoolean())throw new IllegalArgumentException("MANIFEST_FIELDS");
        if(!parsed.path("complete").booleanValue())throw new BusinessRejection(BusinessRejectionReason.MANIFEST_INCOMPLETE);
        JsonNode result=parsed.path("result");fields(result,Set.of("artifacts","validation"));JsonNode list=result.path("artifacts");if(!list.isArray()||list.size()>128||!result.path("validation").isObject())throw new IllegalArgumentException("MANIFEST_INVALID_RESULT");
        long total=0;Set<Path> paths=new HashSet<>();
        // First validate the entire manifest and every source byte; no partial business result.
        for(JsonNode item:list){
            fields(item,Set.of("path","size","sha256"));
            JsonNode sizeNode=item.path("size"), digest=item.path("sha256");
            if(!sizeNode.isIntegralNumber()||!sizeNode.canConvertToLong()||sizeNode.longValue()<0
                    ||!digest.isString()||!digest.stringValue().matches("[0-9a-f]{64}")||!item.path("path").isString())
                throw new IllegalArgumentException("MANIFEST_ARTIFACT_INVALID");
            Path file=confined(root,item.path("path").stringValue());
            long size=sizeNode.longValue();
            if(!paths.add(file.toRealPath())||Files.size(file)!=size)throw new IllegalArgumentException("MANIFEST_ARTIFACT_MISMATCH");
            if(size>limit-total)throw new BusinessRejection(BusinessRejectionReason.ARTIFACT_BUDGET_EXCEEDED);
            if(!hash(file,size).equals(digest.stringValue()))throw new IllegalArgumentException("MANIFEST_ARTIFACT_MISMATCH");
            total+=size;
        }
        return list;
    }
    private static void fields(JsonNode value,Set<String> expected){
        if(!value.isObject())throw new IllegalArgumentException("MANIFEST_FIELDS");
        for(var property:value.properties())if(!expected.contains(property.getKey()))throw new IllegalArgumentException("MANIFEST_FIELDS");
        if(value.size()!=expected.size())throw new BusinessRejection(BusinessRejectionReason.MANIFEST_INCOMPLETE);
    }
    private static Path confined(Path root,String name)throws Exception{
        if(name==null||name.isBlank()||name.indexOf('\\')>=0||name.indexOf(':')>=0||name.startsWith(".workflow-result-owner"))
            throw new IllegalArgumentException("ARTIFACT_PATH");
        Path relative=Path.of(name);
        if(relative.isAbsolute()||!relative.normalize().toString().replace('\\','/').equals(name))
            throw new IllegalArgumentException("ARTIFACT_PATH");
        Path path=root.resolve(relative).normalize();
        if(!path.startsWith(root)||path.equals(root))throw new IllegalArgumentException("ARTIFACT_PATH");
        for(Path cursor=path;!cursor.equals(root);cursor=cursor.getParent())
            if(Files.isSymbolicLink(cursor))throw new IllegalArgumentException("ARTIFACT_LINK");
        if(Files.notExists(path,LinkOption.NOFOLLOW_LINKS))throw new BusinessRejection(BusinessRejectionReason.ARTIFACT_FILE_MISSING);
        if(!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)||!path.toRealPath().startsWith(root))
            throw new IllegalArgumentException("ARTIFACT_PATH");
        return path;
    }
    private static void safeParents(Path root,Path parent)throws Exception{if(!parent.startsWith(root))throw new IllegalArgumentException("ARTIFACT_PATH");Path cursor=root;for(Path part:root.relativize(parent)){cursor=cursor.resolve(part);if(Files.isSymbolicLink(cursor))throw new IllegalArgumentException("ARTIFACT_LINK");Files.createDirectories(cursor);}}
    private static String hash(Path path,long expectedSize)throws Exception{
        var sha=java.security.MessageDigest.getInstance("SHA-256");long read=0;
        try(var in=Files.newInputStream(path)){byte[] bytes=new byte[8192];int n;while((n=in.read(bytes))!=-1){if(n>expectedSize-read)throw new IllegalArgumentException("ARTIFACT_CHANGED_OR_TOO_LARGE");read+=n;sha.update(bytes,0,n);}}
        if(read!=expectedSize)throw new IllegalArgumentException("ARTIFACT_SIZE_CHANGED");return HexFormat.of().formatHex(sha.digest());
    }
    private static void copyBounded(Path source,Path destination,long expectedSize)throws Exception{
        long read=0;try(var in=Files.newInputStream(source);var out=Files.newOutputStream(destination,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE)){
            byte[] bytes=new byte[8192];int n;while((n=in.read(bytes))!=-1){if(n>expectedSize-read)throw new IllegalArgumentException("ARTIFACT_CHANGED_OR_TOO_LARGE");read+=n;out.write(bytes,0,n);}
        }if(read!=expectedSize)throw new IllegalArgumentException("ARTIFACT_SIZE_CHANGED");
    }
    public BusinessRejectionReason businessRejectionReason(){return businessRejectionReason;}
    public UUID runId(){return run;}public UUID resultId(){return result;}public boolean valid(){return valid;}public JsonNode manifest(){return manifest.deepCopy();}public JsonNode artifacts(){return artifacts.deepCopy();}public String sourceRevision(){return source;}public String finalInputDigest(){return finalInput;}
}
