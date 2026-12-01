package dev.agentsmaster.persistence.uqueued;

import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Server-custodied, byte-pinned original admission and executor handoff records. No HTTP fact factory. */
public final class FixedQueuedRecordVerifier {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private static final Map<String,String> REVIEWED=Map.of(
        "RunJournal","f98ea682c43f6e22927146d7a4ca6b4c9b54b373a104ee6648266e66746cd4b2",
        "TaskRunRepository","e1b5b009dd2b932920a956bfcdd2ca146cfb2bfefa06648f49bda55ef686d5b3",
        "JdbcRunQueue","b6605553e6037ebf99c173d389991fa0744239c588ca3e86fe06553d51ac95b5",
        "RunDispatcher","e39fc7dc0dbe727b924ad45726cdbbab65a03b10ba33c2ca5725ffc3a8ce6606");
    private final JdbcTemplate jdbc;
    private final Path root,attachments;
    private final String indexSha,custodian;
    public FixedQueuedRecordVerifier(JdbcTemplate jdbc,Path root,String indexSha,String custodian,Path attachments){
        this.jdbc=Objects.requireNonNull(jdbc);this.root=root;this.indexSha=indexSha;this.custodian=custodian;this.attachments=attachments;
    }
    public static final class Prepared {
        private final UUID runId; private final JsonNode binding,evidence; private final String digest;
        private Prepared(UUID runId,JsonNode binding,JsonNode evidence){
            this.runId=runId;this.binding=binding.deepCopy();this.evidence=evidence.deepCopy();this.digest=sha(binding.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        public UUID runId(){return runId;}
        public JsonNode binding(){return binding.deepCopy();}
        public JsonNode evidence(){return evidence.deepCopy();}
        public String requestSha256(){return digest;}
    }
    public JsonNode currentBinding(UUID run){
        var rows=jdbc.query("select wf_uq_request_binding(?)::text",(r,n)->r.getString(1),run);
        if(rows.isEmpty()||rows.getFirst()==null)throw fail(404,"UQ_RUN_NOT_VISIBLE");
        return JSON.readTree(rows.getFirst());
    }
    public Prepared prepare(UUID run){return prepare(run,false);}
    /** Native context may change only to this handle's persisted opened ref; the repository checks it. */
    public Prepared prepareForOwner(UUID run){return prepare(run,true);}
    private Prepared prepare(UUID run,boolean owner){
        if(root==null||indexSha==null||custodian==null||custodian.isBlank())throw fail(503,"UQ_REAL_RECORDS_NOT_SUPPLIED");
        try {
            JsonNode index=read(root.resolve("index.json"),indexSha);
            require(index.path("custodianId").asString("").equals(custodian),"UQ_CUSTODIAN_MISMATCH");
            JsonNode entry=index.path("runs").path(run.toString());
            JsonNode original=record(entry.path("admission"));
            JsonNode version=record(entry.path("version"));
            JsonNode handoff=record(entry.path("handoff"));
            JsonNode binding=currentBinding(run);
            JsonNode originalBinding=original.path("binding");
            require(original.path("runId").asString("").equals(run.toString()),"UQ_ORIGINAL_RUN_MISMATCH");
            JsonNode comparable=binding.deepCopy();
            if(owner && comparable instanceof tools.jackson.databind.node.ObjectNode object)
                object.set("nativeSessionRef",originalBinding.path("nativeSessionRef"));
            require(comparable.equals(originalBinding),"UQ_ORIGINAL_REQUEST_MISMATCH");
            for(var hash:REVIEWED.entrySet())require(hash.getValue().equals(version.path("sourceSha256").path(hash.getKey()).asString("")),"UQ_ORIGINAL_VERSION_UNREVIEWED");
            require("f4-start-before-launch-and-send-v1".equals(version.path("invariantId").asString("")),"UQ_ORIGINAL_VERSION_UNREVIEWED");
            require(original.path("versionId").equals(version.path("versionId")),"UQ_VERSION_LINK_MISMATCH");
            require(handoff.path("hostId").equals(binding.path("hostId")),"UQ_INSTALLATION_MISMATCH");
            Instant created=Instant.parse(original.path("admittedAt").asString(""));
            require(created.equals(Instant.parse(binding.path("createdAt").asString(""))),"UQ_ADMISSION_TIME_MISMATCH");
            Instant through=created;
            JsonNode segments=handoff.path("executorSegments");
            require(segments.isArray()&&!segments.isEmpty(),"UQ_EXECUTOR_HISTORY_MISSING");
            Set<String> instances=new HashSet<>();
            for(JsonNode segment:segments){
                String instance=segment.path("executorInstanceId").asString("");
                require(!instance.isBlank()&&instances.add(instance),"UQ_EXECUTOR_INSTANCE_INVALID");
                require(segment.path("versionId").equals(version.path("versionId")),"UQ_EXECUTOR_VERSION_MISMATCH");
                Instant from=Instant.parse(segment.path("from").asString(""));
                Instant until=Instant.parse(segment.path("until").asString(""));
                require(!from.isAfter(through)&&until.isAfter(through),"UQ_EXECUTOR_COVERAGE_GAP");
                JsonNode ledger=record(segment.path("finalLedger"));
                require(ledger.path("executorInstanceId").asString("").equals(instance),"UQ_LEDGER_INSTANCE_MISMATCH");
                require(ledger.path("closedThrough").equals(segment.path("until")),"UQ_LEDGER_NOT_FINAL");
                require(ledger.path("hostId").equals(binding.path("hostId"))&&ledger.path("versionId").equals(version.path("versionId")),"UQ_LEDGER_HOST_VERSION_MISMATCH");
                JsonNode snapshot=ledger.path("runs").path(run.toString());
                require(snapshot.path("requestBinding").equals(originalBinding),"UQ_HANDOFF_REQUEST_MISMATCH");
                require("QUEUED".equals(snapshot.path("state").asString(""))&&snapshot.path("revision").isIntegralNumber()&&snapshot.path("revision").asLong(-1)==0,"UQ_PRIOR_EXECUTION_OR_MISSING_FACT");
                for(String field:List.of("startedAt","stopRequestedAt","stoppedAt","endedAt","endReason","nativeOutcome","deliveryEvidence","nativeSessionRef"))
                    require(snapshot.has(field)&&snapshot.path(field).isNull(),"UQ_PRIOR_EXECUTION_OR_MISSING_FACT");
                require(snapshot.path("outputTruncated").isBoolean()&&!snapshot.path("outputTruncated").asBoolean(true)
                    &&snapshot.path("outputComplete").isBoolean()&&snapshot.path("outputComplete").asBoolean(false)
                    &&snapshot.path("outputDroppedFrames").isIntegralNumber()&&snapshot.path("outputDroppedFrames").asLong(-1)==0
                    &&"UNKNOWN".equals(snapshot.path("outputEofState").asString("")),"UQ_OLD_OUTPUT_FACTS_NOT_PRISTINE");
                for(String field:List.of("eventRows","decisionRows"))require(snapshot.path(field).isArray()&&snapshot.path(field).isEmpty(),"UQ_OLD_EXECUTION_ROWS_PRESENT_OR_MISSING");
                JsonNode stop=record(segment.path("stopRecord"));
                require(stop.path("executorInstanceId").asString("").equals(instance)&&"LOCAL_PROCESS_GROUP".equals(stop.path("supervisorKind").asString("")),"UQ_OLD_EXECUTOR_STOP_UNPROVEN");
                UUID.fromString(stop.path("bootId").asString(""));
                require(stop.path("processGroupId").isIntegralNumber()&&stop.path("processGroupId").asLong(0)>0,"UQ_OLD_EXECUTOR_STOP_UNPROVEN");
                JsonNode members=stop.path("stoppedMembers");require(members.isArray()&&!members.isEmpty(),"UQ_OLD_EXECUTOR_STOP_UNPROVEN");
                Set<Long> pids=new HashSet<>();boolean leader=false;
                for(JsonNode member:members){
                    long pid=member.path("pid").asLong(0);require(member.path("pid").isIntegralNumber()&&pid>0&&pids.add(pid)
                        &&member.path("startTicks").isIntegralNumber()&&member.path("startTicks").asLong(0)>0,"UQ_OLD_PROCESS_IDENTITY_MISSING");
                    Instant exit=Instant.parse(member.path("exitObservedAt").asString(""));require(!exit.isBefore(until)&&!exit.isAfter(Instant.now()),"UQ_STOP_BEFORE_FINAL_LEDGER");
                    if(pid==stop.path("processGroupId").asLong())leader=true;
                }
                JsonNode absence=stop.path("groupAbsentObservation");
                require(leader&&absence.path("bootId").equals(stop.path("bootId"))&&absence.path("processGroupId").equals(stop.path("processGroupId"))
                    &&absence.path("members").isArray()&&absence.path("members").isEmpty(),"UQ_GROUP_STOP_UNPROVEN");
                Instant observed=Instant.parse(absence.path("observedAt").asString(""));
                require(!observed.isBefore(until)&&!observed.isAfter(Instant.now()),"UQ_GROUP_STOP_UNPROVEN");
                through=until;
            }
            require(handoff.path("currentCustodianId").asString("").equals(custodian),"UQ_HANDOFF_CUSTODIAN_MISMATCH");
            require(through.equals(Instant.parse(handoff.path("acceptedAt").asString(""))),"UQ_HANDOFF_INTERVAL_INCOMPLETE");
            require(handoff.path("admissionRecordSha256").equals(entry.path("admission").path("sha256")),"UQ_HANDOFF_ORIGINAL_LINK_MISMATCH");
            JsonNode ordered=original.path("attachmentBytes");
            require(ordered.isArray()&&ordered.size()==binding.path("attachments").size(),"UQ_ATTACHMENT_RECORDS_MISSING");
            for(int i=0;i<ordered.size();i++){
                JsonNode row=binding.path("attachments").get(i), bytes=ordered.get(i);
                require(row.path("attachmentId").equals(bytes.path("attachmentId")),"UQ_ATTACHMENT_ORDER_MISMATCH");
                if(attachments==null)throw fail(503,"UQ_ATTACHMENT_ROOT_MISSING");
                Path base=attachments.toRealPath(), file=base.resolve(row.path("storageKey").asString("")).normalize();
                require(file.startsWith(base)&&!Files.isSymbolicLink(file)&&Files.isRegularFile(file),"UQ_ATTACHMENT_UNREADABLE");
                require(file.toRealPath().startsWith(base),"UQ_ATTACHMENT_OUTSIDE_ROOT");
                require(Files.size(file)==row.path("sizeBytes").asLong(-1)&&sha(Files.readAllBytes(file)).equals(bytes.path("sha256").asString("")),"UQ_ATTACHMENT_BYTES_MISMATCH");
            }
            var evidence=JSON.createObjectNode(); evidence.put("custodianId",custodian);evidence.put("indexSha256",indexSha);
            evidence.set("entry",entry);evidence.set("originalBinding",originalBinding);evidence.set("attachmentBytes",ordered);evidence.set("executionHandoff",original.path("executionHandoff"));
            return new Prepared(run,originalBinding,evidence);
        }catch(CurrentExecutionFailure failure){throw failure;}
        catch(Exception unavailable){throw fail(503,"UQ_FIXED_RECORD_UNREADABLE");}
    }
    private JsonNode record(JsonNode reference)throws Exception {
        String name=reference.path("file").asString("");
        Path base=root.toRealPath(),path=base.resolve(name).normalize();
        require(!name.isBlank()&&path.startsWith(base)&&path.toRealPath().startsWith(base),"UQ_RECORD_OUTSIDE_CUSTODY");
        return read(path,reference.path("sha256").asString(""));
    }
    private static JsonNode read(Path file,String expected)throws Exception {
        byte[] bytes=Files.readAllBytes(file);require(expected.matches("[0-9a-f]{64}")&&sha(bytes).equals(expected),"UQ_FIXED_RECORD_HASH_MISMATCH");return JSON.readTree(bytes);
    }
    public static String sha(byte[] bytes){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}catch(Exception e){throw new IllegalStateException(e);}}
    private static void require(boolean value,String why){if(!value)throw fail(409,why);}
    private static CurrentExecutionFailure fail(int status,String why){return new CurrentExecutionFailure(status,why);}
}
