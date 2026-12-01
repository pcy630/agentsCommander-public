package dev.agentsmaster.persistence.workflow;

import dev.agentsmaster.persistence.workflow.representation.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Transaction-bound storage primitives for the single-host format gate. This class does not
 * authenticate a maintenance attestation; that must be supplied by the deployment coordinator.
 * Event validation uses BE1's shared representation decoder. No bean is
 * installed here and a digest or a Java object is not evidence that old processes drained.
 */
public final class WorkflowFormatGateRepository {
    public static final String D = "DUAL_READ_LEGACY_WRITE", R = "OLD_PROCESS_DRAINED", W = "BYTES_WRITER_ENABLED";
    private static final AtomicLong NEXT_MARKER = new AtomicLong(ThreadLocalRandom.current().nextLong());
    private final JdbcTemplate jdbc;
    private final WorkflowRepresentationDecoder decoder = new FrozenWorkflowRepresentationDecoder();
    private final MaintenanceVerifier maintenanceVerifier;

    /** Default product construction cannot authorize a maintenance transition. */
    public WorkflowFormatGateRepository(JdbcTemplate jdbc) {
        this(jdbc,(gate,target,evidence)->{ throw new IllegalStateException("FORMAT_MAINTENANCE_UNAVAILABLE"); });
    }
    /** Reserved for an installed coordinator or isolated tests; not itself a database authority. */
    WorkflowFormatGateRepository(JdbcTemplate jdbc, MaintenanceVerifier verifier) {
        this.jdbc=Objects.requireNonNull(jdbc); this.maintenanceVerifier=Objects.requireNonNull(verifier);
    }

    public record Gate(UUID hostId, String state, long epoch, UUID receiptId, boolean bytesMayExist, String readerFloor) { }
    public record EventInput(UUID workflowId, long workflowSeq, UUID eventId, UUID causationId,
                             Instant occurredAt, String eventJson) {
        public EventInput { Objects.requireNonNull(workflowId); Objects.requireNonNull(eventId);
            Objects.requireNonNull(occurredAt); Objects.requireNonNull(eventJson); }
    }
    /** Identity of the exact locked and decoded eligibility event that was consumed. */
    public record ConsumedEligibility(UUID effectId, UUID workflowId, UUID eventId) { }
    /** Identity and kind from the exact locked, decoded event used for a durable handoff. */
    public record ConsumedEffect(UUID effectId, UUID workflowId, UUID eventId, String effectKind) { }
    /** Must authenticate a deployment-owned attestation and its current fence; never return based only on a digest. */
    @FunctionalInterface public interface MaintenanceVerifier {
        void requireVerified(Gate current, String targetState, MaintenanceEvidence evidence);
    }
    public record MaintenanceEvidence(String coordinatorVersion, String coordinatorDigest, String deploymentScope,
                                      String maintenanceGeneration, String drainAttestationDigest, String readerFloor) {
        public MaintenanceEvidence { Objects.requireNonNull(coordinatorVersion); Objects.requireNonNull(coordinatorDigest);
            Objects.requireNonNull(deploymentScope); Objects.requireNonNull(maintenanceGeneration);
            Objects.requireNonNull(drainAttestationDigest); Objects.requireNonNull(readerFloor); }
    }
    public static final class AuditResult {
        private final UUID auditId; private final long count; private final String contentSha256;
        private final TransitionLease owner;
        private AuditResult(UUID auditId,long count,String contentSha256,TransitionLease owner) {
            this.auditId=auditId; this.count=count; this.contentSha256=contentSha256; this.owner=owner;
        }
        public UUID auditId() { return auditId; } public long count() { return count; }
        public String contentSha256() { return contentSha256; }
    }
    /** Complete, non-persisted diagnostic; failure also marks the transaction rollback-only. */
    public static final class AuditFailure extends IllegalStateException {
        private final long scanned, valid;
        private final Map<String,Long> errorCounts;
        private AuditFailure(long scanned,long valid,Map<String,Long> counts) {
            super("ELIGIBILITY_AUDIT_FAILED scanned="+scanned+" valid="+valid+" errors="+counts);
            this.scanned=scanned; this.valid=valid; this.errorCounts=Map.copyOf(counts);
        }
        public long scanned() { return scanned; } public long valid() { return valid; }
        public String scope() { return "ALL_PENDING_ELIGIBILITY"; }
        public Map<String,Long> errorCounts() { return errorCounts; }
    }
    public static final class TransitionLease {
        private final Connection connection; private final Gate gate; private final String target;
        private final MaintenanceEvidence evidence; private final long marker; private boolean active=true;
        private TransitionLease(Connection connection,Gate gate,String target,MaintenanceEvidence evidence,long marker) {
            this.connection=connection; this.gate=gate; this.target=target; this.evidence=evidence; this.marker=marker;
        }
        public Gate gate() { return gate; }
    }

    /** Opaque lease is valid only on the bound connection until this transaction finishes. */
    public static final class WriterLease {
        private final Connection connection;
        private final Gate gate; private final long marker; private final boolean bytesWrite;
        private boolean active=true;
        private WriterLease(Connection connection, Gate gate,long marker,boolean bytesWrite) { this.connection=connection; this.gate=gate; this.marker=marker; this.bytesWrite=bytesWrite; }
        public Gate gate() { return gate; }
        public boolean bytesWrite() { return bytesWrite; }
    }

    /** Invoke after applicable lifecycle/session locks and before taking any workflow lock. */
    public WriterLease lockWriter(WorkflowWriterContext writer) {
        Objects.requireNonNull(writer);
        UUID expectedHost=writer.hostId(); long expectedEpoch=writer.expectedEpoch();
        String readerFloor=writer.readerFloor(); boolean bytesWrite=writer.bytesWrite();
        Connection connection = transactionConnection();
        rejectMixedLeases(connection, false);
        Gate gate = oneGate("select host_id,state,writer_epoch,receipt_id,bytes_may_exist,reader_floor from wf_lock_writer_gate()");
        if (!gate.hostId().equals(expectedHost) || gate.epoch()!=expectedEpoch || !gate.readerFloor().equals(readerFloor)
                || (writer.expectedReceipt() != null && !writer.expectedReceipt().equals(gate.receiptId()))
                || R.equals(gate.state()) || (bytesWrite && !W.equals(gate.state()))
                || (!D.equals(gate.state()) && !W.equals(gate.state()))) throw new IllegalStateException("FORMAT_GATE_REJECTED");
        WriterLease lease=new WriterLease(connection,gate,acquireMarker(),bytesWrite);
        TransactionSynchronizationManager.registerSynchronization(new WriterLeaseSync(lease));
        return lease;
    }

    /** Verify the opaque lease on this connection after the workflow scope is read. */
    void requireWriter(WriterLease lease, UUID workflowHost, boolean bytesWrite) {
        requireLease(lease);
        if(!lease.gate.hostId().equals(workflowHost) || (bytesWrite && !W.equals(lease.gate.state())))
            throw new IllegalStateException("FORMAT_GATE_REJECTED");
    }

    /**
     * Lock the installation at the authority boundary, before the gate. The process context must
     * be pinned at startup; this check is not a writer lease and does not authorize a write.
     */
    public UUID lockInstallationForWriter(WorkflowWriterContext context) {
        Objects.requireNonNull(context); transactionConnection();
        var hosts=jdbc.query("select wf_lock_ordinary_installation()",(r,n)->r.getObject(1,UUID.class));
        if(hosts.size()!=1 || hosts.getFirst()==null || !context.hostId().equals(hosts.getFirst()))
            throw new IllegalStateException("FORMAT_SCOPE_MISMATCH");
        return hosts.getFirst();
    }

    /** Take the immutable installation row's existing create-path SHARE lock without table UPDATE. */
    public UUID lockInstallationForCreate(WriterLease lease) {
        requireLease(lease);
        var hosts=jdbc.query("select wf_lock_ordinary_installation()",(r,n)->r.getObject(1,UUID.class));
        if(hosts.size()!=1 || hosts.getFirst()==null || !lease.gate.hostId().equals(hosts.getFirst()))
            throw new IllegalStateException("FORMAT_SCOPE_MISMATCH");
        return hosts.getFirst();
    }

    /** Gate-locked atomic insert. Validator must use the shared decoder on exactly this envelope. */
    public void insertEligibility(WriterLease lease, EventInput event, UUID effectId) {
        requireLease(lease); Objects.requireNonNull(effectId); Objects.requireNonNull(event);
        var scope=jdbc.query("select host_id,project_id from wf_workflow where workflow_id=? for update",
            (rs,n)->new UUID[]{rs.getObject(1,UUID.class),rs.getObject(2,UUID.class)},event.workflowId());
        if(scope.size()!=1 || !lease.gate.hostId().equals(scope.getFirst()[0])) throw new IllegalStateException("FORMAT_SCOPE_MISMATCH");
        UUID queue=delivery(new RawEventStorageRow(event.workflowId(),event.workflowSeq(),event.eventId(),event.causationId(),
            event.occurredAt(),"JSONB_V1",null,event.eventJson(),null,null),
            new ExpectedWorkflowScope(scope.getFirst()[0],scope.getFirst()[1],event.workflowId()));
        lockQueueSlot(event.workflowId(),queue);
        jdbc.query("select wf_append_eligibility(?,?,?,?,?,?,?,?,cast(? as jsonb),?)",(org.springframework.jdbc.core.ResultSetExtractor<Void>) r->null,
            lease.gate.hostId(),lease.gate.epoch(),lease.gate.readerFloor(),event.workflowId(),event.workflowSeq(),event.eventId(),
            event.causationId(),Timestamp.from(event.occurredAt()),event.eventJson(),effectId);
    }

    /**
     * Lock the complete target set after the gate and before consuming any effects. Each raw row is decoded through the shared decoder; a failed decode aborts the transaction.
     */
    public List<UUID> lockPendingForWithdrawal(WriterLease lease, UUID workflowId, UUID queueItemId) {
        requireLease(lease); Objects.requireNonNull(workflowId); Objects.requireNonNull(queueItemId);
        ExpectedWorkflowScope expected=lockWorkflowScope(lease,workflowId);
        var slots=jdbc.query("select queue_item_id from wf_queue_slot where workflow_id=? and queue_item_id=? for update",
            (r,n)->r.getObject(1,UUID.class),workflowId,queueItemId);
        if(slots.size()!=1) throw new IllegalStateException("ELIGIBILITY_SLOT_MISMATCH");
        List<UUID> result=new ArrayList<>();
        jdbc.query(connection -> {
            var ps=connection.prepareStatement("select * from wf_lock_withdrawal_effects(?,?)");
            ps.setObject(1,workflowId); ps.setObject(2,queueItemId); ps.setFetchSize(128); return ps;
        }, (org.springframework.jdbc.core.RowCallbackHandler) r -> {
            RawEventStorageRow raw=rawEvent(r);
            if(!workflowId.equals(r.getObject("outbox_workflow_id",UUID.class))
                    || !Objects.equals(raw.eventId(),r.getObject("outbox_event_id",UUID.class)))
                throw new IllegalStateException("ELIGIBILITY_DECODE_MISMATCH");
            UUID decoded=delivery(raw,expected);
            if(!queueItemId.equals(decoded)) throw new IllegalStateException("ELIGIBILITY_DECODE_MISMATCH");
            result.add(r.getObject("effect_id",UUID.class));
        });
        return List.copyOf(result);
    }

    /** Decode and lock the complete target set before consuming any of its effects. */
    public int consumePendingForWithdrawal(WriterLease lease, UUID workflowId, UUID queueItemId, String consumerId) {
        Objects.requireNonNull(consumerId);
        List<UUID> effects=lockPendingForWithdrawal(lease,workflowId,queueItemId);
        for(UUID effect:effects) {
            Boolean consumed=jdbc.queryForObject("select wf_consume_eligibility(?,?,?,?,?,?)",Boolean.class,
                lease.gate.hostId(),lease.gate.epoch(),lease.gate.readerFloor(),workflowId,effect,consumerId);
            if(!Boolean.TRUE.equals(consumed)) throw new IllegalStateException("ELIGIBILITY_CONSUMPTION_CONFLICT");
        }
        return effects.size();
    }

    /** Expire only never-claimed slots, under the same workflow lock used to freeze a claim. */
    public void expireUnclaimedForCancellation(WriterLease lease, UUID workflowId) {
        lockWorkflowScope(lease, workflowId);
        var queues = jdbc.queryForList("""
            select q.queue_item_id from wf_queue_slot q join wf_workflow w using (workflow_id)
            where q.workflow_id=? and q.queue_state='QUEUED'
              and (w.lifecycle='CANCELLING' or (w.lifecycle='ENDED' and w.outcome='CANCELLED'))
              and not exists (select 1 from wf_managed_submit_intent i where i.queue_item_id=q.queue_item_id)
            order by q.mailbox_seq, q.queue_item_id
            """, UUID.class, workflowId);
        for (UUID queue : queues) {
            consumePendingForWithdrawal(lease, workflowId, queue, "WORKFLOW_CANCELLED");
            if (!projectUnclaimedDelivery(lease, workflowId, queue, "WORKFLOW_CANCELLED"))
                throw new IllegalStateException("CANCELLED_SLOT_PROJECTION_MISMATCH");
        }
    }

    boolean projectUnclaimedDelivery(WriterLease lease, UUID workflowId, UUID queueItemId, String reason) {
        requireLease(lease);
        return Boolean.TRUE.equals(jdbc.queryForObject("select wf_project_unclaimed_delivery(?,?,?,?,?,?,?)",
            Boolean.class, lease.gate.hostId(), lease.gate.epoch(), lease.gate.readerFloor(),
            workflowId, queueItemId, reason, UUID.randomUUID()));
    }

    /**
     * Consume one supported PENDING effect for the normal inbox handoff. The caller must perform
     * its DB-only business mutation in this transaction and propagate failure for rollback.
     */
    public boolean consumePendingEffect(WriterLease lease, UUID workflowId, UUID effectId, String consumerId) {
        return consumePendingEffectWithIdentity(lease,workflowId,effectId,consumerId).isPresent();
    }

    /**
     * Lock, validate and consume either supported kind. For ELIGIBILITY, the decoded queue is
     * locked before the effect; initialization has no queue. The result comes from the locked row.
     * Empty means absent, not pending or already received, and is not a validation success.
     */
    public Optional<ConsumedEffect> consumePendingEffectWithIdentity(WriterLease lease, UUID workflowId,
                                                                     UUID effectId, String consumerId) {
        requireLease(lease); Objects.requireNonNull(workflowId); Objects.requireNonNull(effectId);
        if(consumerId==null || !consumerId.matches("[A-Za-z0-9_.-]{1,80}"))
            throw new IllegalArgumentException("invalid consumer id");
        ExpectedWorkflowScope expected=lockWorkflowScope(lease,workflowId);
        var kinds=jdbc.query("select effect_kind from wf_outbox where workflow_id=? and effect_id=? and state='PENDING'",
            (r,n)->r.getString(1),workflowId,effectId);
        if(kinds.isEmpty()) return Optional.empty();
        if("ELIGIBILITY".equals(kinds.getFirst())) {
            return consumePendingEligibility(lease,workflowId,effectId,consumerId)
                .map(e->new ConsumedEffect(e.effectId(),e.workflowId(),e.eventId(),"ELIGIBILITY"));
        }
        if(!"WORKFLOW_INITIALIZED".equals(kinds.getFirst())) throw new IllegalStateException("OUTBOX_KIND_UNSUPPORTED");
        var locked=jdbc.query("select * from wf_lock_pending_initialization(?,?)",(r,n)->effectRow(r),workflowId,effectId);
        if(locked.isEmpty()) return Optional.empty();
        EffectRow row=locked.getFirst();
        if(locked.size()!=1 || !effectId.equals(row.effect()) || !workflowId.equals(row.outboxWorkflow())
                || row.raw().eventId()==null || !row.raw().eventId().equals(row.outboxEvent()))
            throw new IllegalStateException("INITIALIZED_EVENT_INVALID");
        DecodedWorkflowEvent decoded=decodedEvent(row.raw(),expected);
        if(decoded.workflowSeq()!=1 || !(decoded.entity() instanceof DecodedSnapshotEntity.Workflow w)
                || !w.workflowId().equals(expected.expectedWorkflowId()) || !w.projectId().equals(expected.expectedProjectId())
                || !w.hostId().equals(expected.expectedHostId())) throw new IllegalStateException("INITIALIZED_EVENT_INVALID");
        if(!Boolean.TRUE.equals(jdbc.queryForObject("select wf_consume_initialization(?,?,?,?,?,?)",Boolean.class,
                lease.gate.hostId(),lease.gate.epoch(),lease.gate.readerFloor(),workflowId,effectId,consumerId)))
            return Optional.empty();
        return Optional.of(new ConsumedEffect(row.effect(),row.outboxWorkflow(),row.outboxEvent(),"WORKFLOW_INITIALIZED"));
    }

    /**
     * Consume an eligibility effect and return identity from the locked, re-decoded row. Callers
     * must execute their DB-only handoff in this transaction and propagate every failure.
     */
    public Optional<ConsumedEligibility> consumePendingEligibility(WriterLease lease, UUID workflowId,
                                                                    UUID effectId, String consumerId) {
        return handoffPendingEligibility(lease, workflowId, effectId, consumerId, ignored -> true);
    }

    /** Return false from the DB-only handoff to retain the locked, validated effect for the next scan. */
    Optional<ConsumedEligibility> handoffPendingEligibility(WriterLease lease, UUID workflowId,
            UUID effectId, String consumerId, java.util.function.Predicate<ConsumedEligibility> handoff) {
        requireLease(lease); Objects.requireNonNull(workflowId); Objects.requireNonNull(effectId);
        if(consumerId==null || !consumerId.matches("[A-Za-z0-9_.-]{1,80}"))
            throw new IllegalArgumentException("invalid consumer id");
        ExpectedWorkflowScope expected=lockWorkflowScope(lease,workflowId);
        // Peek while holding workflow, then lock its decoded queue before locking the effect.
        // Re-read and re-decode the locked effect; neither a count nor the peek is authority.
        var peek=jdbc.query("""
            select o.effect_id,o.workflow_id as outbox_workflow_id,o.event_id as outbox_event_id,
                   e.workflow_id,e.workflow_seq,e.event_id,e.causation_id,e.created_at,
                   e.payload_format,e.payload_entity_kind,e.event_json::text as event_json,e.event_bytes,e.event_bytes_sha256
              from wf_outbox o left join wf_event e on e.event_id=o.event_id and e.workflow_id=o.workflow_id
             where o.workflow_id=? and o.effect_id=? and o.state='PENDING' and o.effect_kind='ELIGIBILITY'
            """,(r,n)->effectRow(r),workflowId,effectId);
        if(peek.isEmpty()) return Optional.empty();
        UUID queue=verifiedEffect(peek.getFirst(),workflowId,effectId,expected);
        lockQueueSlot(workflowId,queue);
        var locked=jdbc.query("select * from wf_lock_pending_effect(?,?)",(r,n)->effectRow(r),workflowId,effectId);
        if(locked.size()!=1 || !queue.equals(verifiedEffect(locked.getFirst(),workflowId,effectId,expected)))
            throw new IllegalStateException("ELIGIBILITY_DECODE_MISMATCH");
        if(Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from wf_consumer_inbox where consumer_id=? and effect_id=?)",
                Boolean.class,consumerId,effectId))) return Optional.empty();
        EffectRow row=locked.getFirst();
        var identity = new ConsumedEligibility(row.effect(), row.outboxWorkflow(), row.outboxEvent());
        if (!handoff.test(identity)) return Optional.empty();
        boolean consumed=Boolean.TRUE.equals(jdbc.queryForObject("select wf_consume_eligibility(?,?,?,?,?,?)",Boolean.class,
            lease.gate.hostId(),lease.gate.epoch(),lease.gate.readerFloor(),workflowId,effectId,consumerId));
        if (!consumed) throw new IllegalStateException("ELIGIBILITY_CONSUMPTION_CONFLICT");
        return Optional.of(identity);
    }

    /** Append an already-allocated PROFILE/BINDING event on the journal transaction. */
    void insertProjectionEvent(WriterLease lease, EventInput event, String kind) {
        requireLease(lease); Objects.requireNonNull(event);
        if(!java.util.Set.of("PROFILE","BINDING","WORKFLOW","TASK","ATTEMPT","WORKSPACE","DELIVERY","TURN").contains(kind)) throw new IllegalArgumentException("PROJECTION_KIND_INVALID");
        ExpectedWorkflowScope expected=lockWorkflowScope(lease,event.workflowId());
        boolean bytesWrite="PROFILE".equals(kind) && lease.bytesWrite();
        byte[] bytes=bytesWrite?event.eventJson().getBytes(StandardCharsets.UTF_8):null;
        String digest=bytesWrite?HexFormat.of().formatHex(sha256().digest(bytes)):null;
        RawEventStorageRow raw=new RawEventStorageRow(event.workflowId(),event.workflowSeq(),event.eventId(),event.causationId(),
            event.occurredAt(),bytesWrite?"UTF8_JSON_V1":"JSONB_V1",bytesWrite?"PROFILE":null,
            bytesWrite?null:event.eventJson(),bytes,digest);
        if(!kind.equals(decodedEvent(raw,expected).entity().kind())) throw new IllegalStateException("PROJECTION_EVENT_INVALID");
        jdbc.query("select wf_append_projection_event(?,?,?,?,?,?,?,?,cast(? as jsonb),?,?)",
            (org.springframework.jdbc.core.ResultSetExtractor<Void>) r->null,
            lease.gate.hostId(),lease.gate.epoch(),lease.gate.readerFloor(),event.workflowId(),event.workflowSeq(),event.eventId(),
            Timestamp.from(event.occurredAt()),kind,bytesWrite?null:event.eventJson(),bytes,digest);
    }

    /** Append the validated delivery withdrawal after its slot was updated in this transaction. */
    public void insertWithdrawalEvent(WriterLease lease, EventInput event, UUID queueItemId) {
        requireLease(lease); Objects.requireNonNull(event); Objects.requireNonNull(queueItemId);
        ExpectedWorkflowScope expected=lockWorkflowScope(lease,event.workflowId());
        DecodedWorkflowEvent decoded=decodedEvent(jsonEvent(event),expected);
        if(!(decoded.entity() instanceof DecodedSnapshotEntity.Delivery d)
                || !queueItemId.equals(d.queueItemId()) || !"WITHDRAWN".equals(d.queueState()))
            throw new IllegalStateException("WITHDRAWAL_EVENT_INVALID");
        var slots=jdbc.query("""
            select logical_message_id,message_id,mailbox_seq,queue_revision,queue_state,requested_mode,acceptance_mode
              from wf_queue_slot where workflow_id=? and queue_item_id=? for update
            """,(r,n)->new Object[]{r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getLong(3),r.getLong(4),
                r.getString(5),r.getString(6),r.getString(7)},event.workflowId(),queueItemId);
        if(slots.size()!=1) throw new IllegalStateException("WITHDRAWAL_SLOT_MISMATCH");
        Object[] s=slots.getFirst();
        if(!d.logicalMessageId().equals(s[0]) || !d.messageId().equals(s[1]) || d.mailboxSeq()!=(long)s[2]
                || d.queueRevision()!=(long)s[3] || !d.queueState().equals(s[4])
                || !d.requestedMode().equals(s[5]) || !d.acceptanceMode().equals(s[6]))
            throw new IllegalStateException("WITHDRAWAL_SLOT_MISMATCH");
        jdbc.query("select wf_append_withdrawal_event(?,?,?,?,?,?,?,?,?,?,cast(? as jsonb))",
            (org.springframework.jdbc.core.ResultSetExtractor<Void>) r->null,
            lease.gate.hostId(),lease.gate.epoch(),lease.gate.readerFloor(),event.workflowId(),event.workflowSeq(),event.eventId(),
            event.causationId(),Timestamp.from(event.occurredAt()),queueItemId,d.queueRevision(),event.eventJson());
    }

    /** Atomically append the first workflow event and its initialization effect. */
    public void insertInitializedEvent(WriterLease lease, EventInput event, UUID effectId) {
        validateInitializedEvent(lease,event,effectId);
        jdbc.query("select wf_append_initialized_event(?,?,?,?,?,?,?,?,cast(? as jsonb),?)",
            (org.springframework.jdbc.core.ResultSetExtractor<Void>) r->null,
            lease.gate.hostId(),lease.gate.epoch(),lease.gate.readerFloor(),event.workflowId(),event.workflowSeq(),event.eventId(),
            event.causationId(),Timestamp.from(event.occurredAt()),event.eventJson(),effectId);
    }

    void writeCreateRegistration(WriterLease lease, EventInput event, UUID effectId, UUID actor,
                                 WorkflowCommandInput.Create command, String receipt) {
        ExpectedWorkflowScope expected=validateInitializedEvent(lease,event,effectId);
        if (!expected.expectedProjectId().equals(command.projectId()) || !command.commandId().equals(event.causationId()))
            throw new IllegalStateException("INITIALIZED_EVENT_INVALID");
        jdbc.query("select wf_write_create_registration(?,?,?,?,?,?,?,?,?,?,cast(? as jsonb),?,?,cast(? as jsonb))",
            (org.springframework.jdbc.core.ResultSetExtractor<Void>) r->null,
            lease.gate.hostId(),lease.gate.epoch(),lease.gate.readerFloor(),command.projectId(),event.workflowId(),
            actor,command.commandId(),event.eventId(),effectId,Timestamp.from(event.occurredAt()),event.eventJson(),
            command.canonicalCommand(),command.digest(),receipt);
    }

    private ExpectedWorkflowScope validateInitializedEvent(WriterLease lease, EventInput event, UUID effectId) {
        requireLease(lease); Objects.requireNonNull(event); Objects.requireNonNull(effectId);
        ExpectedWorkflowScope expected=lockWorkflowScope(lease,event.workflowId());
        DecodedWorkflowEvent decoded=decodedEvent(jsonEvent(event),expected);
        if(event.workflowSeq()!=1 || !(decoded.entity() instanceof DecodedSnapshotEntity.Workflow w)
                || !w.workflowId().equals(expected.expectedWorkflowId()) || !w.projectId().equals(expected.expectedProjectId())
                || !w.hostId().equals(expected.expectedHostId())) throw new IllegalStateException("INITIALIZED_EVENT_INVALID");
        return expected;
    }

    private ExpectedWorkflowScope lockWorkflowScope(WriterLease lease,UUID workflowId) {
        var rows=jdbc.query("select host_id,project_id from wf_workflow where workflow_id=? for update",
            (r,n)->new UUID[]{r.getObject(1,UUID.class),r.getObject(2,UUID.class)},workflowId);
        if(rows.size()!=1 || !lease.gate.hostId().equals(rows.getFirst()[0])) throw new IllegalStateException("FORMAT_SCOPE_MISMATCH");
        return new ExpectedWorkflowScope(rows.getFirst()[0],rows.getFirst()[1],workflowId);
    }
    private void lockQueueSlot(UUID workflowId,UUID queueItemId) {
        var rows=jdbc.query("select queue_item_id from wf_queue_slot where workflow_id=? and queue_item_id=? for update",
            (r,n)->r.getObject(1,UUID.class),workflowId,queueItemId);
        if(rows.size()!=1) throw new IllegalStateException("ELIGIBILITY_SLOT_MISMATCH");
    }
    private record EffectRow(UUID effect,UUID outboxWorkflow,UUID outboxEvent,RawEventStorageRow raw) { }
    private static EffectRow effectRow(ResultSet r) throws SQLException {
        return new EffectRow(r.getObject("effect_id",UUID.class),r.getObject("outbox_workflow_id",UUID.class),
            r.getObject("outbox_event_id",UUID.class),rawEvent(r));
    }
    private UUID verifiedEffect(EffectRow row,UUID workflowId,UUID effectId,ExpectedWorkflowScope expected) {
        if(!effectId.equals(row.effect()) || !workflowId.equals(row.outboxWorkflow()) || row.raw().eventId()==null
                || !row.raw().eventId().equals(row.outboxEvent())) throw new IllegalStateException("ELIGIBILITY_DECODE_INVALID");
        return delivery(row.raw(),expected);
    }
    private static RawEventStorageRow jsonEvent(EventInput event) {
        return new RawEventStorageRow(event.workflowId(),event.workflowSeq(),event.eventId(),event.causationId(),
            event.occurredAt(),"JSONB_V1",null,event.eventJson(),null,null);
    }
    private DecodedWorkflowEvent decodedEvent(RawEventStorageRow raw,ExpectedWorkflowScope scope) {
        if(decoder.decodeEvent(raw,scope) instanceof EventDecodeResult.Valid valid) return valid.value().value();
        throw new IllegalStateException("WRITER_EVENT_INVALID");
    }

    /** Maintenance transaction: lock gate before workflow or outbox, then verify an actual external attestation. */
    public TransitionLease lockForTransition(UUID host, String expectedState, long expectedEpoch, UUID expectedReceipt,
                                  String targetState, MaintenanceEvidence evidence) {
        Connection connection=transactionConnection(); Objects.requireNonNull(evidence);
        rejectMixedLeases(connection, true);
        Gate gate=oneGate("select host_id,state,writer_epoch,receipt_id,bytes_may_exist,reader_floor from wf_projection_format_gate where singleton for update");
        if (!gate.hostId().equals(host) || !gate.state().equals(expectedState) || gate.epoch()!=expectedEpoch
                || !gate.receiptId().equals(expectedReceipt) || gate.epoch()==Long.MAX_VALUE || !legal(gate.state(),targetState))
            throw new IllegalStateException("FORMAT_GATE_CAS_FAILED");
        maintenanceVerifier.requireVerified(gate,targetState,evidence);
        if ((W.equals(targetState) && !WorkflowWriterContext.DUAL_READER_FLOOR.equals(evidence.readerFloor()))
                || (gate.bytesMayExist() && !gate.readerFloor().equals(evidence.readerFloor())))
            throw new IllegalStateException("FORMAT_READER_FLOOR_REJECTED");
        TransitionLease lease=new TransitionLease(connection,gate,targetState,evidence,acquireMarker());
        TransactionSynchronizationManager.registerSynchronization(new TransitionLeaseSync(lease));
        return lease;
    }

    /**
     * Under the exclusive gate, stream the complete unfiltered pending set. Any missing row,
     * decoder failure or slot mismatch throws and the caller must roll back the whole transaction.
     * The digest is an audit fingerprint, not authorization. A zero count remains explicitly zero.
     */
    public AuditResult auditPending(TransitionLease lease, String validatorVersion) {
        requireTransitionLease(lease); Gate locked=lease.gate;
        Objects.requireNonNull(validatorVersion);
        if(!W.equals(lease.target) || !R.equals(locked.state())) throw new IllegalStateException("FORMAT_GATE_NOT_DRAINED");
        MessageDigest digest=sha256(); long[] count={0,0}; Map<String,Long> errors=new LinkedHashMap<>();
        jdbc.query(connection -> {
            var ps=connection.prepareStatement("""
                select o.effect_id,o.workflow_id as outbox_workflow_id,o.event_id as outbox_event_id,
                       w.host_id,w.project_id,e.workflow_id,e.workflow_seq,e.event_id,e.causation_id,e.created_at,
                       e.payload_format,e.payload_entity_kind,e.event_json::text as event_json,e.event_bytes,e.event_bytes_sha256
                from wf_outbox o left join wf_event e on e.event_id=o.event_id and e.workflow_id=o.workflow_id
                left join wf_workflow w on w.workflow_id=o.workflow_id
                where o.state='PENDING' and o.effect_kind='ELIGIBILITY' order by o.effect_id
                """); ps.setFetchSize(128); return ps;
        }, (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
            count[0]++;
            UUID effect=rs.getObject("effect_id",UUID.class), workflow=rs.getObject("outbox_workflow_id",UUID.class);
            UUID event=rs.getObject("event_id",UUID.class), host=rs.getObject("host_id",UUID.class);
            String error=null; UUID queue=null;
            if(event==null) error="MISSING_EVENT";
            else if(host==null || rs.getObject("project_id",UUID.class)==null || !host.equals(locked.hostId())
                    || !workflow.equals(rs.getObject("workflow_id",UUID.class))) error="SCOPE_MISMATCH";
            else if(!"JSONB_V1".equals(rs.getString("payload_format")) || rs.getString("payload_entity_kind")!=null) error="FORMAT";
            else {
                EventDecodeResult decoded=decoder.decodeEvent(rawEvent(rs),scope(rs));
                if(decoded instanceof EventDecodeResult.SchemaInvalid bad) error="SCHEMA_INVALID:"+bad.reason();
                else if(decoded instanceof EventDecodeResult.CorruptStorage bad) error="CORRUPT_STORAGE:"+bad.reason();
                else if(decoded instanceof EventDecodeResult.Valid good
                    && good.value().value().entity() instanceof DecodedSnapshotEntity.Delivery d
                    && "JSONB_V1".equals(good.value().payloadFormat())) queue=d.queueItemId();
                else error="NOT_DELIVERY";
            }
            if(error==null && !Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from wf_queue_slot where workflow_id=? and queue_item_id=?)",
                    Boolean.class,workflow,queue))) error="SLOT_MISMATCH";
            if(error!=null) { errors.merge(error,1L,Long::sum); return; }
            count[1]++;
            fingerprint(digest,effect.toString()); fingerprint(digest,workflow.toString()); fingerprint(digest,event.toString());
            fingerprint(digest,rs.getString("event_json"));
        });
        if(!errors.isEmpty()) {
            Object resource=TransactionSynchronizationManager.getResource(Objects.requireNonNull(jdbc.getDataSource()));
            if(resource instanceof org.springframework.jdbc.datasource.ConnectionHolder holder) holder.setRollbackOnly();
            throw new AuditFailure(count[0],count[1],errors);
        }
        UUID id=UUID.randomUUID(); String hash=HexFormat.of().formatHex(digest.digest());
        jdbc.update("""
            insert into wf_projection_eligibility_audit(audit_id,host_id,target_epoch,audit_status,scanned_count,valid_count,scope,content_sha256,validator_version,error_counts)
            values (?,?,?,'VALID',?,?,'ALL_PENDING_ELIGIBILITY',?,?,cast('{}' as jsonb))
            """,id,locked.hostId(),locked.epoch()+1,count[0],count[0],hash,validatorVersion);
        return new AuditResult(id,count[0],hash,lease);
    }

    /** Append receipt and CAS the gate in the same transaction. W requires audit from this transaction. */
    public Gate transition(TransitionLease lease, AuditResult audit) {
        requireTransitionLease(lease); Gate locked=lease.gate; String targetState=lease.target; MaintenanceEvidence evidence=lease.evidence;
        if(!legal(locked.state(),targetState) || locked.epoch()==Long.MAX_VALUE || (W.equals(targetState)!=(audit!=null))
                || (audit!=null && audit.owner!=lease))
            throw new IllegalStateException("FORMAT_GATE_TRANSITION_INVALID");
        UUID receipt=UUID.randomUUID(); long epoch=locked.epoch()+1;
        jdbc.update("""
            insert into wf_projection_format_receipt(receipt_id,host_id,writer_epoch,from_state,to_state,prior_receipt_id,prior_epoch,
                coordinator_version,coordinator_digest,deployment_scope,maintenance_generation,drain_attestation_digest,reader_floor,audit_id,audit_status)
            values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
            """,receipt,locked.hostId(),epoch,locked.state(),targetState,locked.receiptId(),locked.epoch(),
            evidence.coordinatorVersion(),evidence.coordinatorDigest(),evidence.deploymentScope(),evidence.maintenanceGeneration(),
            evidence.drainAttestationDigest(),evidence.readerFloor(),audit==null?null:audit.auditId(),audit==null?null:"VALID");
        int changed=jdbc.update("""
            update wf_projection_format_gate set state=?,writer_epoch=?,receipt_id=?,bytes_may_exist=(bytes_may_exist or ?),reader_floor=?,updated_at=now()
            where singleton and host_id=? and state=? and writer_epoch=? and receipt_id=?
            """,targetState,epoch,receipt,W.equals(targetState),evidence.readerFloor(),locked.hostId(),locked.state(),locked.epoch(),locked.receiptId());
        if(changed!=1) throw new IllegalStateException("FORMAT_GATE_CAS_FAILED");
        lease.active=false;
        return new Gate(locked.hostId(),targetState,epoch,receipt,locked.bytesMayExist() || W.equals(targetState),evidence.readerFloor());
    }

    private UUID delivery(RawEventStorageRow raw, ExpectedWorkflowScope scope) {
        var result=decoder.decodeEvent(raw,scope);
        if(result instanceof EventDecodeResult.Valid valid && valid.value().value().entity() instanceof DecodedSnapshotEntity.Delivery d
                && "JSONB_V1".equals(valid.value().payloadFormat())) return d.queueItemId();
        throw new IllegalStateException("ELIGIBILITY_DECODE_INVALID");
    }
    private static RawEventStorageRow rawEvent(ResultSet r) throws SQLException {
        Timestamp at=r.getTimestamp("created_at");
        return new RawEventStorageRow(r.getObject("workflow_id",UUID.class),r.getLong("workflow_seq"),r.getObject("event_id",UUID.class),
            r.getObject("causation_id",UUID.class),at==null?null:at.toInstant(),r.getString("payload_format"),
            r.getString("payload_entity_kind"),r.getString("event_json"),r.getBytes("event_bytes"),r.getString("event_bytes_sha256"));
    }
    private static ExpectedWorkflowScope scope(ResultSet r) throws SQLException {
        return new ExpectedWorkflowScope(r.getObject("host_id",UUID.class),r.getObject("project_id",UUID.class),r.getObject("workflow_id",UUID.class));
    }

    /* The marker is acquired AFTER the row lock, at the same PostgreSQL savepoint depth.
       A rollback that releases the row lock also releases this xact advisory marker. Unlike
       Spring callbacks this also covers a direct JDBC rollback to a savepoint. Marker probes
       inspect pg_locks only; they never reacquire the gate after a workflow lock. */
    private long acquireMarker() {
        long marker=NEXT_MARKER.getAndIncrement();
        jdbc.query("select pg_advisory_xact_lock_shared(?,?)",
            (org.springframework.jdbc.core.ResultSetExtractor<Void>) rs -> null, (int)(marker >>> 32),(int)marker);
        return marker;
    }
    private boolean markerHeld(long marker) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists(select 1 from pg_catalog.pg_locks
              where locktype='advisory' and pid=pg_backend_pid() and granted and mode='ShareLock'
                and objsubid=2 and classid::bigint=? and objid::bigint=?)
            """,Boolean.class,Integer.toUnsignedLong((int)(marker >>> 32)),Integer.toUnsignedLong((int)marker)));
    }
    private static final class WriterLeaseSync implements TransactionSynchronization {
        final WriterLease lease; WriterLeaseSync(WriterLease lease) { this.lease=lease; }
        @Override public void afterCompletion(int status) { lease.active=false; }
    }
    private static final class TransitionLeaseSync implements TransactionSynchronization {
        final TransitionLease lease; TransitionLeaseSync(TransitionLease lease) { this.lease=lease; }
        @Override public void afterCompletion(int status) { lease.active=false; }
    }
    private void rejectMixedLeases(Connection connection,boolean acquiringTransition) {
        for (TransactionSynchronization s:TransactionSynchronizationManager.getSynchronizations()) {
            if(acquiringTransition && s instanceof WriterLeaseSync w && w.lease.connection==connection
                || !acquiringTransition && s instanceof TransitionLeaseSync t && t.lease.connection==connection)
                throw new IllegalStateException("FORMAT_MIXED_LEASES_UNSUPPORTED");
        }
    }
    private Gate currentGate() {
        return oneGate("select host_id,state,writer_epoch,receipt_id,bytes_may_exist,reader_floor from wf_projection_format_gate where singleton");
    }
    private void requireTransitionLease(TransitionLease lease) {
        if(lease==null || !lease.active || lease.connection!=transactionConnection() || !markerHeld(lease.marker))
            throw new IllegalStateException("FORMAT_LEASE_EXPIRED");
        if(!currentGate().equals(lease.gate)) throw new IllegalStateException("FORMAT_GATE_CAS_FAILED");
    }
    private void requireLease(WriterLease lease) {
        if(lease==null || !lease.active || lease.connection!=transactionConnection() || !markerHeld(lease.marker))
            throw new IllegalStateException("FORMAT_LEASE_EXPIRED");
        if(!currentGate().equals(lease.gate)) throw new IllegalStateException("FORMAT_GATE_REJECTED");
    }
    private Connection transactionConnection() {
        var ds=Objects.requireNonNull(jdbc.getDataSource());
        if(!TransactionSynchronizationManager.isActualTransactionActive() || !TransactionSynchronizationManager.isSynchronizationActive()
                || !TransactionSynchronizationManager.hasResource(ds)) throw new IllegalStateException("FORMAT_REQUIRES_TRANSACTION");
        return DataSourceUtils.getConnection(ds);
    }
    private Gate oneGate(String sql) {
        List<Gate> rows=jdbc.query(sql,(r,n)->new Gate(r.getObject(1,UUID.class),r.getString(2),r.getLong(3),r.getObject(4,UUID.class),r.getBoolean(5),r.getString(6)));
        if(rows.size()!=1) throw new IllegalStateException("FORMAT_GATE_MISSING"); return rows.getFirst();
    }
    static boolean legal(String from,String to) { return D.equals(from)&&R.equals(to) || R.equals(from)&&(D.equals(to)||W.equals(to)) || W.equals(from)&&D.equals(to); }
    private static MessageDigest sha256() { try { return MessageDigest.getInstance("SHA-256"); } catch(NoSuchAlgorithmException e) { throw new IllegalStateException(e); } }
    private static void fingerprint(MessageDigest d,String value) {
        byte[] b=Objects.requireNonNull(value).getBytes(StandardCharsets.UTF_8); int n=b.length;
        d.update((byte)(n>>>24));d.update((byte)(n>>>16));d.update((byte)(n>>>8));d.update((byte)n);d.update(b);
    }
}
