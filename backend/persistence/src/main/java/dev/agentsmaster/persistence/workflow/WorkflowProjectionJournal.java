package dev.agentsmaster.persistence.workflow;

import java.sql.Timestamp;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.time.temporal.ChronoUnit;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import dev.agentsmaster.domain.workflow.WorkflowFoundation.Profile;
import dev.agentsmaster.persistence.workflow.representation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Durable workflow projection journal. Call only after locking/inserting the workflow row, on the
 * same transaction/connection as the state write. A gap is internal metadata, never a public event.
 * This class has no web DTO, native run, authorization or external-I/O dependency.
 */
final class WorkflowProjectionJournal {
    private static final JsonMapper JSON=JsonMapper.builder()
        .enable(tools.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
    private final WorkflowRepresentationDecoder decoder = new FrozenWorkflowRepresentationDecoder();
    private final JdbcTemplate jdbc;
    private final WorkflowFormatGateRepository formatGate;
    WorkflowProjectionJournal(JdbcTemplate jdbc) { this.jdbc=Objects.requireNonNull(jdbc); this.formatGate=new WorkflowFormatGateRepository(jdbc); }

    void requireStateTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || jdbc.getDataSource() == null
                || !TransactionSynchronizationManager.hasResource(jdbc.getDataSource())) {
            throw new IllegalStateException("projection requires the state transaction and DataSource");
        }
    }

    private record Allocation(UUID hostId,UUID projectId,long sequence) { }
    private ExpectedWorkflowScope requireWorkflow(UUID workflow, WorkflowFormatGateRepository.WriterLease lease) {
        requireStateTransaction();
        if(lease==null) throw new IllegalStateException("FORMAT_LEASE_EXPIRED");
        formatGate.requireWriter(lease,lease.gate().hostId(),false);
        var rows=jdbc.query("select host_id,project_id,workflow_id from wf_workflow where workflow_id=? for update",
            (r,n)->new ExpectedWorkflowScope(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getObject(3,UUID.class)),workflow);
        if(rows.size()!=1) throw new IllegalStateException("PROFILE_SCOPE_MISMATCH");
        formatGate.requireWriter(lease,rows.getFirst().expectedHostId(),false);
        return rows.getFirst();
    }
    private Allocation next(UUID workflow, WorkflowFormatGateRepository.WriterLease lease) {
        requireWorkflow(workflow,lease);
        var rows=jdbc.query("""
            update wf_workflow set workflow_seq=workflow_seq+1 where workflow_id=?
            returning host_id,project_id,workflow_seq
            """,(rs,n)->new Allocation(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),rs.getLong(3)),workflow);
        if(rows.size()!=1) throw new IllegalStateException("projection workflow not found");
        return rows.getFirst();
    }

    void gap(UUID workflow,String kind,UUID entity,String reason,WorkflowFormatGateRepository.WriterLease lease) {
        Objects.requireNonNull(entity);
        Allocation a=next(workflow,lease);Instant now=Instant.now();
        jdbc.update("insert into wf_projection_gap(workflow_id,workflow_seq,entity_kind,entity_id,reason_code,created_at) values (?,?,?,?,?,?)",
            workflow,a.sequence(),kind,entity,reason,Timestamp.from(now));
    }

    /** Only registration of an actually active binding is currently representable in .4. */
    void binding(UUID workflow,UUID binding,WorkflowFormatGateRepository.WriterLease lease) {
        requireWorkflow(workflow,lease);
        var rows=jdbc.query("""
            select binding_id,generation,role,profile_id,active from wf_binding where workflow_id=? and binding_id=?
            """,(rs,n)->new Object[]{rs.getObject(1,UUID.class),rs.getLong(2),rs.getString(3),rs.getObject(4,UUID.class),rs.getBoolean(5)},workflow,binding);
        if(rows.size()!=1)throw new IllegalStateException("projection binding scope mismatch");
        Object[] row=rows.getFirst();
        if(!Boolean.TRUE.equals(row[4])) { gap(workflow,"BINDING",binding,"BINDING_ACTIVE_STATE_UNREPRESENTABLE",lease);return; }
        ObjectNode value=JSON.createObjectNode();
        value.put("bindingId",((UUID)row[0]).toString());value.put("generation",Long.toString((long)row[1]));
        value.put("role",(String)row[2]);value.put("profileSnapshotId",((UUID)row[3]).toString());
        // No such host-managed context has been recorded by A/B3; null preserves unknown/absent.
        value.putNull("conversationId");value.putNull("workspaceId");value.putNull("executionContextId");
        event(workflow,"BINDING",value,lease);
    }

    /** The persisted row is decoded once, and no stored raw JSON is re-read to build the event. */
    void profile(UUID workflow,UUID profile,WorkflowFormatGateRepository.WriterLease lease) {
        ExpectedWorkflowScope scope=requireWorkflow(workflow,lease);
        var rows=jdbc.query("""
            select profile_id,workflow_id,representation,harness,harness_version,model,acceptance_mode,
                   sanitized_facts::text,profile_bytes,profile_bytes_sha256
            from wf_profile_snapshot where workflow_id=? and profile_id=?
            """,(r,n)->new RawProfileStorageRow(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getString(3),r.getString(4),
                r.getString(5),r.getString(6),r.getString(7),r.getString(8),r.getBytes(9),r.getString(10)),workflow,profile);
        if(rows.size()!=1) throw new IllegalStateException("PROFILE_SCOPE_MISMATCH");
        publishProfile(workflow,decodedProfile(rows.getFirst(),scope),lease);
    }

    /** Validate a new input through the same decoder; this one immutable value drives both writes. */
    DecodedProfileSnapshot prepareNewProfile(Profile profile,ExpectedWorkflowScope scope) {
        Objects.requireNonNull(profile);
        if(profile.acceptanceMode()==null) throw new IllegalArgumentException("PROFILE_FACTS_INVALID");
        var raw=new RawProfileStorageRow(profile.id(),profile.workflowId(),"JSONB_V1",profile.harness(),
            profile.harnessVersion(),profile.model(),profile.acceptanceMode().name(),profile.sanitizedFactsJson(),null,null);
        try { return decodedProfile(raw,scope); }
        catch(IllegalStateException invalid) { throw new IllegalArgumentException("PROFILE_FACTS_INVALID",invalid); }
    }
    private DecodedProfileSnapshot decodedProfile(RawProfileStorageRow row,ExpectedWorkflowScope scope) {
        if(!(decoder.decodeProfile(row,scope) instanceof ProfileDecodeResult.Valid valid))
            throw new IllegalStateException("PROFILE_DECODE_INVALID");
        DecodedProfileSnapshot value=valid.value().value();
        return value;
    }
    void insertProfile(UUID workflow,DecodedProfileSnapshot value,WorkflowFormatGateRepository.WriterLease lease) {
        ExpectedWorkflowScope scope=requireWorkflow(workflow,lease);
        formatGate.requireWriter(lease,scope.expectedHostId(),lease.bytesWrite());
        if(lease.bytesWrite()) {
            byte[] bytes=value.toProfileJson().getBytes(StandardCharsets.UTF_8);
            jdbc.update("""
                insert into wf_profile_snapshot(profile_id,workflow_id,representation,profile_bytes,profile_bytes_sha256)
                values (?,?,'UTF8_JSON_V1',?,?)
                """,value.profileSnapshotId(),workflow,bytes,sha256(bytes));
        } else {
            jdbc.update("""
                insert into wf_profile_snapshot(profile_id,workflow_id,harness,harness_version,model,acceptance_mode,sanitized_facts)
                values (?,?,?,?,?,?,cast(? as jsonb))
                """,value.profileSnapshotId(),workflow,value.harness(),value.harnessVersion(),value.model(),
                value.acceptanceMode(),value.sanitizedFactsJson());
        }
    }
    void publishProfile(UUID workflow,DecodedProfileSnapshot value,WorkflowFormatGateRepository.WriterLease lease) {
        // Parse only the serializer output of the immutable validated value, never the raw stored JSON.
        JsonNode complete=JSON.readTree(value.toProfileJson());
        event(workflow,"PROFILE",(ObjectNode)complete,lease);
    }
    private static String sha256(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch(NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    void event(UUID workflow,String kind,ObjectNode value,WorkflowFormatGateRepository.WriterLease lease) {
        Allocation a=next(workflow,lease);UUID id=UUID.randomUUID();Instant now=Instant.now().truncatedTo(ChronoUnit.MICROS);
        ObjectNode entity=JSON.createObjectNode();entity.put("kind",kind);entity.set("value",value);
        ObjectNode event=JSON.createObjectNode();event.put("schemaVersion",1);event.put("eventId",id.toString());
        event.put("hostId",a.hostId().toString());event.put("workflowId",workflow.toString());
        event.put("workflowSeq",Long.toString(a.sequence()));event.putNull("causationId");event.put("occurredAt",now.toString());
        event.put("type","ENTITY_UPSERTED");event.set("entity",entity);
        String encoded=JSON.writeValueAsString(event);
        formatGate.insertProjectionEvent(lease,new WorkflowFormatGateRepository.EventInput(workflow,a.sequence(),id,null,now,encoded),kind);
    }
}
