package dev.agentsmaster.persistence;

import java.sql.Timestamp;
import java.util.UUID;
import dev.agentsmaster.adapter_api.ErrorCode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

public final class JdbcEventWriter implements EventWriter {
    private record Receipt(long seq, UUID actor, UUID session, UUID task, String fingerprint) {}
    private final JdbcTemplate jdbc;
    private final CompletedMessageProjection projection;
    public JdbcEventWriter(JdbcTemplate jdbc) { this(jdbc, new CompletedMessageProjection(jdbc)); }
    public JdbcEventWriter(JdbcTemplate jdbc, CompletedMessageProjection projection) { this.jdbc = jdbc; this.projection = projection; }
    @Override public StoredEvent append(EventDraft input) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("Event append requires a caller transaction");
        EventDraft event = EventPayloadPolicy.sanitize(input);
        if ((event.runtimeId() == null) != (event.runtimeEpoch() == null)) throw new IllegalArgumentException("Runtime identity and epoch must be paired");
        UUID session = event.sessionId();
        if (session == null && event.taskId() != null)
            session = jdbc.queryForObject("select session_id from tasks where task_id=?", UUID.class, event.taskId());
        if (session == null) throw new IllegalArgumentException("Owned session or task required");
        var owners = jdbc.query("select actor_id from sessions where session_id=? for update", (rs, n) -> rs.getObject(1, UUID.class), session);
        if (owners.isEmpty()) throw new RepositoryException(ErrorCode.NOT_FOUND);
        UUID actor = owners.getFirst();
        if (event.taskId() != null) {
            var tasks = jdbc.query("select task_id from tasks where task_id=? and session_id=? and actor_id=? for update", (rs,n) -> rs.getObject(1, UUID.class), event.taskId(), session, actor);
            if (tasks.isEmpty()) throw new RepositoryException(ErrorCode.NOT_FOUND);
            if(Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from task_replay_fences where task_id=?)",Boolean.class,event.taskId())))throw new RepositoryException(ErrorCode.STALE_RUNTIME_EPOCH);
        }
        if(event.runtimeId()!=null&&Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from runtime_recovery where runtime_id=? and replay_state='EXPIRED')",Boolean.class,event.runtimeId())))throw new RepositoryException(ErrorCode.STALE_RUNTIME_EPOCH);
        // Uniform order: session -> task -> projection capacity -> event clock. Retention and producers agree.
        projection.lockCapacity();
        // Lock after business rows. Holding this until caller commit prevents invisible low cursors.
        var clock=jdbc.queryForMap("select last_seq,receipt_count from event_clock where singleton=true for update");
        long last=((Number)clock.get("last_seq")).longValue(),receiptCount=((Number)clock.get("receipt_count")).longValue();
        var bound = new EventDraft(event.eventId(), event.runtimeId(), event.runtimeEpoch(), session, event.taskId(), event.type(), event.occurredAt(), 1, event.sourceType(), event.payload());
        String fingerprint = CommandIdempotency.hash(actor + ":" + EventJsonCodec.toWire(new StoredEvent(0, bound)));
        var existing = jdbc.query("select seq,actor_id,session_id,task_id,fingerprint from event_receipts where event_id=?", (rs,n) -> new Receipt(rs.getLong(1), rs.getObject(2,UUID.class), rs.getObject(3,UUID.class), rs.getObject(4,UUID.class), rs.getString(5)), event.eventId());
        if (!existing.isEmpty()) {
            var receipt = existing.getFirst();
            if (!actor.equals(receipt.actor()) || !session.equals(receipt.session()) || !java.util.Objects.equals(event.taskId(), receipt.task()) || !fingerprint.equals(receipt.fingerprint()))
                throw new RepositoryException(ErrorCode.IDEMPOTENCY_CONFLICT);
            return new StoredEvent(receipt.seq(), bound);
        }
        // Durable receipts precede the live fence: lost acknowledgments remain replayable after stop.
        // Fixed capacity preserves accepted replay identities; normal output cannot consume recovery headroom.
        long limit=event.type().equals("task.queued")?99000:event.runtimeId()!=null?100000:100128;
        if(receiptCount>=limit)throw new RepositoryException(ErrorCode.RUNTIME_UNAVAILABLE);
        validateRuntimeBinding(bound, actor);
        if (event.runtimeId() != null && event.type().equals("task.state")) applyRuntimeState(bound, actor);
        long seq = Math.incrementExact(last);
        jdbc.update("update event_clock set last_seq=?,receipt_count=receipt_count+1 where singleton=true", seq);
        jdbc.update("insert into event_receipts(event_id,seq,actor_id,session_id,task_id,fingerprint) values (?,?,?,?,?,?)", event.eventId(), seq, actor, session, event.taskId(), fingerprint);
        jdbc.update("insert into events(seq,event_id,actor_id,session_id,task_id,runtime_id,runtime_epoch,type,occurred_at,schema_version,source_type,payload) values (?,?,?,?,?,?,?,?,?,?,?,cast(? as jsonb))",
            seq, event.eventId(), actor, session, event.taskId(), event.runtimeId(), event.runtimeEpoch(), event.type(), Timestamp.from(event.occurredAt()), event.schemaVersion(), event.sourceType(), event.payload().toString());
        // First-insert path only: receipt replays above never re-append projection content.
        projection.accept(new StoredEvent(seq, bound));
        return new StoredEvent(seq, bound);
    }
    private void validateRuntimeBinding(EventDraft event, UUID actor) {
        if (event.runtimeId() == null) return;
        if (event.taskId() == null || jdbc.queryForObject("""
            select count(*) from runtime_bindings r join tasks t on t.task_id=r.task_id
            where r.runtime_id=? and r.epoch=? and r.actor_id=? and r.session_id=? and r.task_id=?
              and r.status in ('RESERVED','RUNNING') and t.runtime_epoch=r.epoch
              and t.actor_id=r.actor_id and t.session_id=r.session_id
              and t.workspace_copy_id=r.workspace_copy_id and t.state_namespace_id=r.state_namespace_id
            """, Integer.class, event.runtimeId(), event.runtimeEpoch(), actor, event.sessionId(), event.taskId()) != 1)
            throw new IllegalArgumentException("Runtime event is not bound to the current task generation");
    }

    private void applyRuntimeState(EventDraft event, UUID actor) {
        var before = new TaskRepository(jdbc).get(actor, event.taskId());
        var state = event.payload().get("state");
        var version = event.payload().get("version");
        if (state == null || !state.isString() || version == null || !version.isIntegralNumber()
            || version.asLong() != Math.incrementExact(before.version()))
            throw new IllegalStateException("Runtime state version is not current");
        var signal = switch (state.asString()) {
            case "running" -> before.state() == dev.agentsmaster.domain.TaskState.WAITING_USER
                ? dev.agentsmaster.domain.SignalType.RESUME : dev.agentsmaster.domain.SignalType.DISPATCH_ACK;
            case "waiting_user" -> dev.agentsmaster.domain.SignalType.WAIT;
            case "succeeded" -> dev.agentsmaster.domain.SignalType.COMPLETE;
            case "failed" -> dev.agentsmaster.domain.SignalType.FAIL;
            default -> throw new IllegalArgumentException("Unsupported native state transition");
        };
        var next = new dev.agentsmaster.domain.TaskStateMachine().decide(
            new dev.agentsmaster.domain.TaskSnapshot(before.taskId(), before.state(), before.version(), before.runtimeEpoch()),
            new dev.agentsmaster.domain.TaskSignal(signal, event.runtimeEpoch(), null));
        if (jdbc.update("update tasks set state=?,version=? where task_id=? and version=? and runtime_epoch=?",
            dev.agentsmaster.adapter_api.TaskStateCodec.toWire(next.nextState()), version.asLong(), event.taskId(), before.version(), event.runtimeEpoch()) != 1)
            throw new IllegalStateException("Runtime state CAS failed");
    }
}
