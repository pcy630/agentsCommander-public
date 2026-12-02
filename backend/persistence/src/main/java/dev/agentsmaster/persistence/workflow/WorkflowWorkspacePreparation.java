package dev.agentsmaster.persistence.workflow;
import dev.agentsmaster.persistence.workflow.qualification.ExecutionProfileKey;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
/** Real Git worktree producer. External preparation and revalidation never hold a DB transaction. */
public final class WorkflowWorkspacePreparation {
    private static final JsonMapper JSON=JsonMapper.builder().build();private final JdbcTemplate jdbc;private final Path root;private final String git;
    public WorkflowWorkspacePreparation(JdbcTemplate jdbc,Path root,String git){this.jdbc=jdbc;this.root=root;this.git=Objects.requireNonNull(git);}
    public static final class Observed {
        private final UUID workspace,project,workflow,host,operation;private final Path repository,path;private final String base,input,environment,identity,observationSha;private final JsonNode observation;private final long revision;
        private Observed(UUID workspace,UUID project,UUID workflow,UUID host,UUID operation,Path repository,Path path,String base,String input,String environment,String identity,JsonNode observation,long revision){this.workspace=workspace;this.project=project;this.workflow=workflow;this.host=host;this.operation=operation;this.repository=repository;this.path=path;this.base=base;this.input=input;this.environment=environment;this.identity=identity;this.observation=observation.deepCopy();this.observationSha=ExecutionProfileKey.sha256(JSON.writeValueAsBytes(observation));this.revision=revision;}
        public UUID workspaceId(){return workspace;}public UUID projectId(){return project;}public UUID workflowId(){return workflow;}public UUID hostId(){return host;}public Path path(){return path;}public String observationSha256(){return observationSha;}public long revision(){return revision;}public String environmentDigest(){return environment;}public String inputDigest(){return input;}
    }
    public Observed prepare(UUID project,UUID workflow,UUID expectedHost,String baseRevision)throws Exception{
        outside();if(root==null||!root.isAbsolute()||baseRevision==null||!baseRevision.matches("[0-9a-fA-F]{40}|[0-9a-fA-F]{64}"))throw conflict("STATE_CONFLICT");
        var scope=jdbc.query("select p.canonical_directory from wf_workflow w join project p on p.project_id=w.project_id join wf_authorization_grant g on g.grant_id=w.grant_id where w.workflow_id=? and w.project_id=? and w.host_id=? and w.lifecycle='DRAFT' and w.recovery='NONE' and not w.dispatch_paused and g.state='ACTIVE'",(r,n)->r.getString(1),workflow,project,expectedHost);
        if(scope.size()!=1)throw conflict("NOT_FOUND");Path source=Path.of(scope.getFirst()).toRealPath();
        String commit=git(source,"rev-parse","--verify",baseRevision+"^{commit}").strip();if(!commit.equalsIgnoreCase(baseRevision))throw conflict("STATE_CONFLICT");
        UUID workspace=UUID.randomUUID(),operation=UUID.randomUUID();Path base=Files.createDirectories(root).toRealPath();Path target=base.resolve(expectedHost.toString()).resolve(workflow.toString()).resolve(workspace.toString());
        Files.createDirectories(target.getParent());if(Files.exists(target))throw conflict("STATE_CONFLICT");
        git(source,"worktree","add","--detach",target.toString(),commit);
        Path actual=target.toRealPath();if(!actual.startsWith(base)||!actual.equals(target))throw conflict("STATE_CONFLICT");
        RepairInput repair=repairInput(project,workflow);
        JsonNode physical;
        if(repair==null)physical=observe(actual,source,commit);
        else {
            try {
                physical=seedRepairInput(actual,source,commit,repair);
            } catch(Exception failure) {
                // Only the fresh, private worktree just created by this staging operation.
                git(source,"worktree","remove","--force",actual.toString());
                throw failure;
            }
        }
        String identity="sha256:"+ExecutionProfileKey.sha256((actual+"\n"+physical.path("directoryFileKey").asString()).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String input=WorkflowJcs.digest(physical.path("approvedInput"));
        String environment="sha256:"+ExecutionProfileKey.sha256((System.getProperty("os.name")+"\n"+System.getProperty("os.arch")+"\n"+actual).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return new Observed(workspace,project,workflow,expectedHost,operation,source,actual,commit,input,environment,identity,physical,0);
    }
    private record RepairInput(UUID parent,UUID workspace,String input,String base,String head) {}

    private RepairInput repairInput(UUID project,UUID workflow) {
        var rows=jdbc.query("""
            select parent.workflow_id,x.workspace_id,
                case when c.revision=1 then close.final_input_digest else c.manifest->>'inputDigest' end input,
                c.manifest->>'baseRevision' base,c.manifest->>'sourceRevision' head
            from wf_workflow child join wf_workflow parent on parent.workflow_id=child.predecessor_id
            join wf_quality_state s on s.workflow_id=parent.workflow_id and s.state='REJECTED'
            join wf_candidate_revision c on c.workflow_id=s.workflow_id and c.result_id=s.result_id and c.revision=s.candidate_revision
            join wf_managed_result mr on mr.result_id=c.result_id
            join wf_managed_execution_closeout close on close.run_id=mr.run_id
            join wf_managed_submit_intent i on i.run_id=mr.run_id and i.workflow_id=parent.workflow_id
            join wf_execution_context x on x.execution_context_id=i.execution_context_id
            where child.project_id=? and child.workflow_id=?
            """,(r,n)->new RepairInput(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getString(3),
                r.getString(4),r.getString(5)),project,workflow);
        if(rows.size()>1)throw conflict("STATE_CONFLICT");
        return rows.isEmpty()?null:rows.getFirst();
    }

    private JsonNode seedRepairInput(Path destination,Path repository,String base,RepairInput repair)throws Exception {
        // Reconstruct only tracked and non-ignored files in the Host-observed stopped input.
        // Never inherit .git, ignored credentials, external links or the predecessor's conversation.
        UUID project=jdbc.queryForObject("select project_id from wf_workflow where workflow_id=?",UUID.class,repair.parent());
        Observed before=recheck(project,repair.parent(),repair.workspace());
        if(!before.inputDigest().equals(repair.input())||!base.equals(repair.base())
            ||!currentRevision(before).equals(repair.head()))throw conflict("CANDIDATE_INTEGRITY");
        git(destination,"checkout","--detach",repair.head());
        for(String group:List.of("tracked","untracked")){
            for(JsonNode entry:before.observation.path("approvedInput").path(group)){
                String name=entry.path("path").asString();
                Path from=checkedRelative(before.path,name), to=checkedRelative(destination,name);
                for(Path segment:destination.relativize(to)){
                    if(".git".equalsIgnoreCase(segment.toString()))throw conflict("CANDIDATE_INTEGRITY");
                }
                if("DELETED".equals(entry.path("state").asString(""))){
                    Files.deleteIfExists(to);
                    continue;
                }
                Files.createDirectories(to.getParent());
                Files.copy(from,to,LinkOption.NOFOLLOW_LINKS,StandardCopyOption.COPY_ATTRIBUTES,StandardCopyOption.REPLACE_EXISTING);
            }
        }
        // Recreate index membership only. File data and Git differences must match independently.
        Set<String> indexed=new HashSet<>(Arrays.asList(git(destination,"ls-files","--cached","-z").split(String.valueOf((char)0))));
        for(JsonNode entry:before.observation.path("approvedInput").path("tracked")){
            String name=entry.path("path").asString();
            if(!indexed.remove(name)&&!entry.has("state"))git(destination,"--literal-pathspecs","add","-f","--",name);
        }
        for(String name:indexed)if(!name.isEmpty())git(destination,"--literal-pathspecs","rm","--cached","--",name);
        JsonNode physical=observe(destination,repository,base,false);
        if(!WorkflowJcs.digest(physical.path("approvedInput")).equals(repair.input()))
            throw conflict("CANDIDATE_INTEGRITY");
        return physical;
    }
    public UUID recordPrepared(WorkflowPreparationScope scope,UUID profile,Observed actual){
        scope.require(actual.workflow);if(!scope.project.equals(actual.project)||!scope.lease.gate().hostId().equals(actual.host))throw conflict("NOT_FOUND");
        var workflow=jdbc.queryForList("select lifecycle from wf_workflow where workflow_id=? and deleted_at is null for update",String.class,actual.workflow);
        if(workflow.size()!=1||!"DRAFT".equals(workflow.getFirst()))throw conflict("STATE_CONFLICT");
        scope.requireActiveGrant(actual.workflow);
        if(!Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from wf_profile_snapshot where workflow_id=? and profile_id=?)",Boolean.class,actual.workflow,profile)))throw conflict("NOT_FOUND");
        jdbc.update("insert into wf_workspace_preparation(workspace_id,host_id,project_id,workflow_id,operation_id,repository,canonical_path,actual_cwd,base_revision,path_identity_digest,input_digest,environment_digest,physical_observation,observation_sha256,state,created_by,credential_generation) values(?,?,?,?,?,?,?,?,?,?,?,?,cast(? as jsonb),?,'STAGED',?,?)",actual.workspace,actual.host,actual.project,actual.workflow,actual.operation,actual.repository.toString(),actual.path.toString(),actual.path.toString(),actual.base,actual.identity,actual.input,actual.environment,actual.observation.toString(),actual.observationSha,scope.actorId(),scope.credentialGeneration());
        jdbc.update("insert into wf_profile_workspace_candidate(profile_id,workspace_id,workflow_id) values(?,?,?)",profile,actual.workspace,actual.workflow);return actual.workspace;
    }
    public Observed recheck(UUID project,UUID workflow,UUID workspace)throws Exception{
        outside();var rows=jdbc.query("select * from wf_workspace_preparation where project_id=? and workflow_id=? and workspace_id=?",(r,n)->new Object[]{r.getObject("host_id",UUID.class),r.getObject("operation_id",UUID.class),r.getString("repository"),r.getString("canonical_path"),r.getString("base_revision"),r.getString("input_digest"),r.getString("environment_digest"),r.getString("path_identity_digest"),r.getString("physical_observation"),r.getString("observation_sha256"),r.getLong("record_revision"),r.getString("state")},project,workflow,workspace);
        if(rows.size()!=1)throw conflict("NOT_FOUND");Object[] r=rows.getFirst();if(!List.of("STAGED","READY","BOUND").contains(r[11]))throw conflict("STATE_CONFLICT");Path repository=Path.of((String)r[2]).toRealPath(),path=Path.of((String)r[3]).toRealPath();
        if(root==null||!path.startsWith(root.toRealPath()))throw conflict("STATE_CONFLICT");boolean initial=!"BOUND".equals(r[11]) && repairInput(project,workflow)==null;
        JsonNode observation=observe(path,repository,(String)r[4],initial);
        JsonNode stored=JSON.readTree((String)r[8]);
        if("STAGED".equals(r[11])||"BOUND".equals(r[11])){
            var before=(tools.jackson.databind.node.ObjectNode)stored.deepCopy();var after=(tools.jackson.databind.node.ObjectNode)observation.deepCopy();before.remove("approvedInput");after.remove("approvedInput");
            if(!before.equals(after))throw conflict("STATE_CONFLICT");
        }else if(!WorkflowJcs.canonical(stored).equals(WorkflowJcs.canonical(observation))||!ExecutionProfileKey.sha256(JSON.writeValueAsBytes(observation)).equals(r[9]))throw conflict("STATE_CONFLICT");
        return new Observed(workspace,project,workflow,(UUID)r[0],(UUID)r[1],repository,path,(String)r[4],WorkflowJcs.digest(observation.path("approvedInput")),(String)r[6],(String)r[7],observation,(Long)r[10]);
    }
    public long sealPrepared(WorkflowPreparationScope scope,UUID profile,UUID workflow,long expectedRevision,Observed current,WorkflowQualificationProof proof){
        scope.require(workflow);var states=jdbc.query("select entity_revision,lifecycle from wf_workflow where workflow_id=? and deleted_at is null for update",(r,n)->new Object[]{r.getLong(1),r.getString(2)},workflow);
        if(states.size()!=1||!"DRAFT".equals(states.getFirst()[1]))throw conflict("STATE_CONFLICT");long revision=(Long)states.getFirst()[0];if(revision!=expectedRevision)throw new WorkflowMailboxStore.Conflict("VERSION_CONFLICT",revision,null);
        scope.requireActiveGrant(workflow);proof.requireLocked(workflow,profile);
        if(!current.workflow.equals(workflow)||!current.project.equals(scope.project)||!current.host.equals(proof.key().installationId()))throw conflict("NOT_FOUND");
        int rows=jdbc.update("update wf_workspace_preparation set state='READY',record_revision=record_revision+1,input_digest=?,environment_digest=?,physical_observation=cast(? as jsonb),observation_sha256=?,sealed_by=?,sealed_generation=?,sealed_at=clock_timestamp() where workspace_id=? and workflow_id=? and project_id=? and state='STAGED' and record_revision=? and canonical_path=?",current.input,"sha256:"+proof.key().environmentSha256(),current.observation.toString(),current.observationSha,scope.actorId(),scope.credentialGeneration(),current.workspace,workflow,scope.project,current.revision,current.path.toString());
        if(rows!=1)throw conflict("STATE_CONFLICT");
        if(jdbc.update("update wf_workflow set entity_revision=entity_revision+1 where workflow_id=? and entity_revision=?",workflow,revision)!=1)throw conflict("STATE_CONFLICT");
        new WorkflowExecutionProjection(jdbc).workflow(workflow,scope.lease);return revision+1;
    }
    public Path qualificationDirectory(UUID profile)throws Exception{
        outside();var refs=jdbc.query("select p.project_id,p.workflow_id,p.workspace_id from wf_profile_workspace_candidate c join wf_workspace_preparation p on p.workspace_id=c.workspace_id where c.profile_id=?",(r,n)->new UUID[]{r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getObject(3,UUID.class)},profile);
        if(refs.isEmpty())return null;if(refs.size()!=1)throw conflict("STATE_CONFLICT");UUID[] ids=refs.getFirst();return recheck(ids[0],ids[1],ids[2]).path;
    }
    public Path artifactDirectory(UUID run)throws Exception {
        return artifactDirectory(run,true);
    }
    Path frozenArtifactDirectory(UUID run)throws Exception {
        return artifactDirectory(run,false);
    }
    private Path artifactDirectory(UUID run,boolean create)throws Exception {
        outside();
        if(root==null) throw conflict("STORAGE_UNAVAILABLE");
        Path managed=(create?Files.createDirectories(root):root).toRealPath();
        Path results=managed.resolve("results");
        if(Files.isSymbolicLink(results)) throw conflict("STORAGE_UNAVAILABLE");
        Path result=results.resolve(run.toString());
        if(Files.isSymbolicLink(result)) throw conflict("STORAGE_UNAVAILABLE");
        if(create) Files.createDirectories(result);
        if(!result.toRealPath().equals(result) || !Files.isDirectory(result,LinkOption.NOFOLLOW_LINKS))
            throw conflict("STORAGE_UNAVAILABLE");
        Path marker=result.resolve(".workflow-result-owner");
        Object key=Files.readAttributes(result,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS).fileKey();
        if(key==null) throw conflict("STORAGE_UNAVAILABLE");
        String identity=run+"\n"+key;
        if(create && !Files.exists(marker,LinkOption.NOFOLLOW_LINKS)) {
            try(var entries=Files.list(result)) {
                if(entries.findAny().isPresent()) throw conflict("STORAGE_UNAVAILABLE");
            }
            Files.writeString(marker,identity,java.nio.charset.StandardCharsets.UTF_8,StandardOpenOption.CREATE_NEW);
        }
        if(Files.isSymbolicLink(marker)||!Files.readString(marker).equals(identity)) throw conflict("STORAGE_UNAVAILABLE");
        return result;
    }
    public String currentRevision(Observed observed)throws Exception{outside();return git(observed.path,"rev-parse","HEAD").strip();}
    /** Commit-created tombstones survive a crash; dirty or replaced roots remain PENDING. */
    public void recoverCleanup(JdbcTemplate store,int limit){
        outside();for(var job:store.queryForList("select * from wf_workspace_cleanup where state='PENDING' order by created_at,cleanup_id limit ?",limit)){
            try{
                if(root==null)continue;Path base=root.toRealPath(),path=Path.of(job.get("canonical_path").toString()).toAbsolutePath().normalize();
                if(!path.startsWith(base)||path.equals(base)||Files.isSymbolicLink(path))throw new IllegalStateException("WORKSPACE_CLEANUP_SCOPE_MISMATCH");
                if(Files.exists(path,LinkOption.NOFOLLOW_LINKS)){
                    var expected=JSON.readTree(job.get("physical_observation").toString());
                    Path real=path.toRealPath();if(!real.startsWith(base)||!real.equals(path))throw new IllegalStateException("WORKSPACE_CLEANUP_ALIAS_CHANGED");
                    var actual=observe(real,Path.of(job.get("repository").toString()),expected.path("baseRevision").asString(),false);
                    for(String field:List.of("directoryFileKey","gitMarkerFileKey","gitMarkerSha256","canonicalPath","source","baseRevision"))if(!actual.path(field).equals(expected.path(field)))throw new IllegalStateException("WORKSPACE_CLEANUP_IDENTITY_CHANGED");
                    if(!WorkflowJcs.digest(actual.path("approvedInput")).equals(job.get("final_input_digest")))throw new IllegalStateException("WORKSPACE_CLEANUP_DIRTY_AFTER_CLOSEOUT");
                    // Only the private, identified, stopped worktree. Original project repository remains.
                    git(Path.of(job.get("repository").toString()),"worktree","remove","--force",path.toString());
                }
                var artifacts=JSON.readTree(job.get("artifact_manifests").toString());
                for(var item:artifacts.properties())retireArtifacts(UUID.fromString(item.getKey()));
                store.update("update wf_workspace_cleanup set state='COMPLETE',completed_at=clock_timestamp() where cleanup_id=? and state='PENDING'",job.get("cleanup_id"));
            }catch(Exception unavailable){System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING,"Workspace cleanup retained for "+job.get("cleanup_id"),unavailable);}
        }
    }
    private void retireArtifacts(UUID run)throws Exception{
        Path base=root.toRealPath(),directory=base.resolve("results").resolve(run.toString()).normalize();if(!Files.exists(directory,LinkOption.NOFOLLOW_LINKS))return;
        if(!directory.startsWith(base)||Files.isSymbolicLink(directory)||!directory.toRealPath().equals(directory))throw new IllegalStateException("ARTIFACT_CLEANUP_SCOPE_MISMATCH");
        String key=Files.readAttributes(directory,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS).fileKey().toString();Path marker=directory.resolve(".workflow-result-owner");
        if(Files.isSymbolicLink(marker)||!Files.readString(marker).equals(run+"\n"+key))throw new IllegalStateException("ARTIFACT_CLEANUP_IDENTITY_CHANGED");
        Files.walkFileTree(directory,new SimpleFileVisitor<>(){
            @Override public FileVisitResult preVisitDirectory(Path path,BasicFileAttributes attrs)throws java.io.IOException{if(Files.isSymbolicLink(path)||!path.toRealPath().startsWith(directory))throw new java.io.IOException("ARTIFACT_CLEANUP_LINK");return FileVisitResult.CONTINUE;}
            @Override public FileVisitResult visitFile(Path path,BasicFileAttributes attrs)throws java.io.IOException{if(attrs.isSymbolicLink())throw new java.io.IOException("ARTIFACT_CLEANUP_LINK");if(path.equals(marker))return FileVisitResult.CONTINUE;var dos=Files.getFileAttributeView(path,java.nio.file.attribute.DosFileAttributeView.class,LinkOption.NOFOLLOW_LINKS);if(dos!=null&&dos.readAttributes().isReadOnly())dos.setReadOnly(false);Files.delete(path);return FileVisitResult.CONTINUE;}
            @Override public FileVisitResult postVisitDirectory(Path path,java.io.IOException error)throws java.io.IOException{if(error!=null)throw error;if(path.equals(directory)){
                Files.delete(marker);
                try{Files.delete(path);}catch(java.io.IOException failure){
                    try{if(!Files.isSymbolicLink(path)&&key.equals(Files.readAttributes(path,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS).fileKey().toString()))Files.writeString(marker,run+"\n"+key,java.nio.charset.StandardCharsets.UTF_8,StandardOpenOption.CREATE_NEW);}catch(java.io.IOException restore){failure.addSuppressed(restore);}throw failure;
                }
            }else Files.delete(path);return FileVisitResult.CONTINUE;}
        });
    }
    void requireLocked(WorkflowPreparationScope scope,UUID profile,Observed expected){
        scope.require(expected.workflow);var rows=jdbc.queryForList("select p.workspace_id from wf_workspace_preparation p join wf_profile_workspace_candidate c on c.workspace_id=p.workspace_id and c.profile_id=? where p.workspace_id=? and p.workflow_id=? and p.project_id=? and p.host_id=? and p.state='READY' and p.record_revision=? and p.observation_sha256=? for update of p",UUID.class,profile,expected.workspace,expected.workflow,expected.project,expected.host,expected.revision,expected.observationSha);
        if(rows.size()!=1)throw conflict("STATE_CONFLICT");
        if(Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from wf_claim_resource where resource_key=? and holder_run_id is not null)",Boolean.class,"path:"+expected.identity)))throw conflict("STATE_CONFLICT");
    }
    private JsonNode observe(Path path,Path source,String commit)throws Exception{return observe(path,source,commit,true);}
    private JsonNode observe(Path path,Path source,String commit,boolean initial)throws Exception{
        if(!Path.of(git(path,"rev-parse","--show-toplevel").strip()).toRealPath().equals(path))throw conflict("STATE_CONFLICT");
        if(initial){if(!git(path,"rev-parse","HEAD").strip().equalsIgnoreCase(commit))throw conflict("STATE_CONFLICT");}
        else git(path,"merge-base","--is-ancestor",commit,"HEAD");
        Path marker=path.resolve(".git");BasicFileAttributes d=Files.readAttributes(path,BasicFileAttributes.class),m=Files.readAttributes(marker,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        if(d.fileKey()==null||m.fileKey()==null||Files.isSymbolicLink(marker))throw conflict("STATE_CONFLICT");
        var observed=JSON.createObjectNode().put("directoryFileKey",d.fileKey().toString()).put("gitMarkerFileKey",m.fileKey().toString()).put("gitMarkerSha256",ExecutionProfileKey.sha256(Files.readAllBytes(marker))).put("source",source.toString()).put("canonicalPath",path.toString()).put("baseRevision",commit);
        var input=observed.putObject("approvedInput").put("repository",source.toString()).put("baseRevision",commit);
        input.put("trackedDiffSha256",ExecutionProfileKey.sha256(git(path,"diff","--binary","--no-ext-diff","--no-textconv",commit).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        Set<String> deleted=new HashSet<>();
        if(!initial){
            tools.jackson.databind.node.ArrayNode deletionFacts=null;
            for(String name:git(path,"diff","--name-only","--diff-filter=D","-z","--no-ext-diff","--no-textconv",commit,"--").split(String.valueOf((char)0))){
                if(name.isEmpty())continue;Path missing=checkedRelative(path,name);
                if(Files.exists(missing,LinkOption.NOFOLLOW_LINKS))throw conflict("STATE_CONFLICT");
                deleted.add(name);if(deletionFacts==null)deletionFacts=input.putArray("deletedTracked");deletionFacts.addObject().put("path",name.replace((char)92,'/')).put("state","DELETED");
            }
        }
        for(String group:List.of("tracked","untracked")){
            var entries=input.putArray(group);String names="tracked".equals(group)?git(path,"ls-files","--cached","-z"):git(path,"ls-files","--others","--exclude-standard","-z");
            for(String name:names.split(String.valueOf((char)0))){
                if(name.isEmpty())continue;Path file=initial?path.resolve(name).normalize():checkedRelative(path,name);
                if(!initial&&"tracked".equals(group)&&deleted.contains(name)&&!Files.exists(file,LinkOption.NOFOLLOW_LINKS)){entries.addObject().put("path",name.replace((char)92,'/')).put("state","DELETED");continue;}
                if(!file.startsWith(path)||Files.isSymbolicLink(file)||!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)||!file.toRealPath().startsWith(path))throw conflict("STATE_CONFLICT");
                try(var bytes=Files.newInputStream(file)){var digest=java.security.MessageDigest.getInstance("SHA-256");byte[] chunk=new byte[8192];int n;while((n=bytes.read(chunk))!=-1)digest.update(chunk,0,n);entries.addObject().put("path",name.replace('\\','/')).put("size",Files.size(file)).put("executable",Files.isExecutable(file)).put("sha256",java.util.HexFormat.of().formatHex(digest.digest()));}
            }
        }
        return observed;
    }
    private static Path checkedRelative(Path root,String name)throws Exception{
        Path relative=Path.of(name);if(relative.isAbsolute()||name.indexOf((char)92)>=0||name.indexOf(':')>=0)throw conflict("STATE_CONFLICT");
        Path file=root.resolve(relative).normalize();if(!file.startsWith(root)||file.equals(root))throw conflict("STATE_CONFLICT");
        for(Path cursor=file;cursor!=null&&!cursor.equals(root);cursor=cursor.getParent()){
            if(Files.isSymbolicLink(cursor))throw conflict("STATE_CONFLICT");
            if(Files.exists(cursor,LinkOption.NOFOLLOW_LINKS)&&!cursor.toRealPath().startsWith(root))throw conflict("STATE_CONFLICT");
        }return file;
    }
    private String git(Path cwd,String...args)throws Exception{
        List<String> command=new ArrayList<>(List.of(git,"-C",cwd.toString()));command.addAll(List.of(args));Process process=new ProcessBuilder(command).redirectErrorStream(true).start();
        var bytes=new java.io.ByteArrayOutputStream();var readFailure=new java.util.concurrent.atomic.AtomicReference<java.io.IOException>();Thread reader=Thread.ofVirtual().start(()->{try(var in=process.getInputStream()){byte[] chunk=new byte[4096];int n;while((n=in.read(chunk))!=-1){if(bytes.size()+n>67108864){readFailure.set(new java.io.IOException("WORKSPACE_GIT_OUTPUT_LIMIT"));process.destroyForcibly();return;}bytes.write(chunk,0,n);}}catch(java.io.IOException failure){readFailure.set(failure);}});
        if(!process.waitFor(30,TimeUnit.SECONDS)){process.descendants().forEach(ProcessHandle::destroyForcibly);process.destroyForcibly();throw new IllegalStateException("WORKSPACE_GIT_TIMEOUT");}reader.join(Duration.ofSeconds(5));if(reader.isAlive()||readFailure.get()!=null||process.exitValue()!=0)throw new IllegalStateException("WORKSPACE_GIT_FAILED");return bytes.toString(java.nio.charset.StandardCharsets.UTF_8);
    }
    private static void outside(){if(TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("WORKSPACE_IO_OUTSIDE_TRANSACTION");}
    private static WorkflowMailboxStore.Conflict conflict(String reason){return new WorkflowMailboxStore.Conflict(reason,null,null);}
}
