package dev.agentsmaster.persistence;

import java.util.UUID;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;

/** In-transaction bounded projection of completed assistant messages for authorized search.
 * All methods require the caller's active transaction; accepts require the already-held global
 * capacity lock (lockCapacity). Lock order everywhere: session -> task -> projection -> event clock.
 * Only fully started, gap-free, settled messages ever become COMPLETE; partial text never searches. */
public final class CompletedMessageProjection {
    static final int MAX_MESSAGES = 10000;
    static final long MAX_BYTES = 64L * 1024 * 1024;
    static final long MAX_MESSAGE_BYTES = 1024 * 1024;
    private final JdbcTemplate jdbc;
    public CompletedMessageProjection(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** Lock the global capacity row after session/task locks and before the event clock. */
    public void lockCapacity() {
        jdbc.queryForMap("select message_count,text_bytes from projection_clock where singleton=true for update");
    }

    /** Admit one freshly appended event on the first-insert path only; capacity lock is already held. */
    public void accept(StoredEvent stored) {
        var event = stored.event();
        if (!Set.of("output.message.started","output.delta","output.message.completed","output.gap").contains(event.type())) return;
        if (event.taskId()==null || event.runtimeId()==null || event.runtimeEpoch()==null) {
            // The shared writer also accepts scoped session output with no runtime binding.
            markSearchGap(event.taskId());
            return;
        }
        if (!event.type().equals("output.gap") && messageId(event).isEmpty()) {
            // No identity can prove which message received this segment. Persist coverage loss
            // and invalidate all open messages of the affected runtime/stream, without inventing an ID.
            jdbc.update("update completed_messages set status='GAP' where task_id=? and runtime_id=? and runtime_epoch=? and stream=? and status in ('BUILDING','AWAITING_SETTLEMENT')",
                event.taskId(),event.runtimeId(),event.runtimeEpoch(),stream(event));
            markSearchGap(event.taskId());
            return;
        }
        switch (event.type()) {
            case "output.message.started" -> started(stored);
            case "output.delta" -> delta(stored);
            case "output.message.completed" -> completed(stored);
            case "output.gap" -> gap(stored);
            default -> { }
        }
    }

    private UUID actor(UUID session) {
        return jdbc.queryForObject("select actor_id from sessions where session_id=?", UUID.class, session);
    }

    private void started(StoredEvent stored) {
        var e = stored.event();
        if (overCapacity(0)) { markSearchGap(e.taskId()); return; }
        int inserted = jdbc.update("""
            insert into completed_messages(actor_id,session_id,task_id,runtime_id,runtime_epoch,message_id,stream,first_seq,last_seq,status)
            values (?,?,?,?,?,?,?,?,?,'BUILDING') on conflict do nothing
            """, actor(e.sessionId()), e.sessionId(), e.taskId(), e.runtimeId(), e.runtimeEpoch(),
            messageId(e), stream(e), stored.seq(), stored.seq());
        if (inserted == 1) count(1, 0);
    }

    private void delta(StoredEvent stored) {
        var e = stored.event();
        String text = e.payload().path("text").asString("");
        int bytes = text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        UUID who = actor(e.sessionId());
        var rows = jdbc.query("""
            select status,text_bytes from completed_messages
            where actor_id=? and session_id=? and task_id=? and runtime_id=? and runtime_epoch=? and message_id=? and stream=?
            for update""",
            (rs, n) -> new Object[]{rs.getString(1), rs.getLong(2)},
            who, e.sessionId(), e.taskId(), e.runtimeId(), e.runtimeEpoch(), messageId(e), stream(e));
        if (rows.isEmpty()) {
            // Deltas without a started marker stay as gap evidence: never accumulated, never completed.
            if (overCapacity(0)) { markSearchGap(e.taskId()); return; }
            jdbc.update("""
                insert into completed_messages(actor_id,session_id,task_id,runtime_id,runtime_epoch,message_id,stream,first_seq,last_seq,status)
                values (?,?,?,?,?,?,?,?,?,'GAP')
                """, who, e.sessionId(), e.taskId(), e.runtimeId(), e.runtimeEpoch(), messageId(e), stream(e), stored.seq(), stored.seq());
            count(1, 0);
            return;
        }
        String status = (String) rows.getFirst()[0];
        long bytesSoFar = (Long) rows.getFirst()[1];
        switch (status) {
            case "BUILDING" -> {
                if (bytesSoFar + bytes > MAX_MESSAGE_BYTES) {
                    // Over-limit body: stop allocating text, keep the bounded evidence unsearchable.
                    jdbc.update("update completed_messages set last_seq=?,status='TOO_LARGE' where actor_id=? and task_id=? and runtime_id=? and runtime_epoch=? and message_id=? and stream=? and status='BUILDING'",
                        stored.seq(), who, e.taskId(), e.runtimeId(), e.runtimeEpoch(), messageId(e), stream(e));
                } else if (overCapacity(bytes)) {
                    jdbc.update("update completed_messages set last_seq=?,status='GAP' where actor_id=? and task_id=? and runtime_id=? and runtime_epoch=? and message_id=? and stream=? and status='BUILDING'",
                        stored.seq(), who, e.taskId(), e.runtimeId(), e.runtimeEpoch(), messageId(e), stream(e));
                    markSearchGap(e.taskId());
                } else {
                    jdbc.update("update completed_messages set last_seq=?,text=coalesce(text,'')||?,text_bytes=text_bytes+? where actor_id=? and task_id=? and runtime_id=? and runtime_epoch=? and message_id=? and stream=? and status='BUILDING'",
                        stored.seq(), text, bytes, who, e.taskId(), e.runtimeId(), e.runtimeEpoch(), messageId(e), stream(e));
                    count(0, bytes);
                }
            }
            case "AWAITING_SETTLEMENT" ->
                // Content after the completion marker breaks the received evidence chain.
                jdbc.update("update completed_messages set status='GAP' where actor_id=? and task_id=? and runtime_id=? and runtime_epoch=? and message_id=? and stream=? and status='AWAITING_SETTLEMENT'",
                    who, e.taskId(), e.runtimeId(), e.runtimeEpoch(), messageId(e), stream(e));
            default -> { }
        }
    }

    private void completed(StoredEvent stored) {
        var e = stored.event();
        UUID who = actor(e.sessionId());
        int updated = jdbc.update("update completed_messages set status='AWAITING_SETTLEMENT',completed_seq=? where actor_id=? and task_id=? and runtime_id=? and runtime_epoch=? and message_id=? and stream=? and status='BUILDING'",
            stored.seq(), who, e.taskId(), e.runtimeId(), e.runtimeEpoch(), messageId(e), stream(e));
        if (updated != 1 && !jdbc.queryForObject(
            "select exists(select 1 from completed_messages where actor_id=? and task_id=? and runtime_id=? and runtime_epoch=? and message_id=? and stream=?)",
            Boolean.class, who, e.taskId(), e.runtimeId(), e.runtimeEpoch(), messageId(e), stream(e))) {
            if (overCapacity(0)) { markSearchGap(e.taskId()); return; }
            // Completed marker without its started marker: broken evidence chain, never COMPLETE.
            jdbc.update("insert into completed_messages(actor_id,session_id,task_id,runtime_id,runtime_epoch,message_id,stream,first_seq,last_seq,completed_seq,status) values (?,?,?,?,?,?,?,?,?,?,'GAP')",
                who, e.sessionId(), e.taskId(), e.runtimeId(), e.runtimeEpoch(), messageId(e), stream(e), stored.seq(), stored.seq(), stored.seq());
            count(1, 0);
        }
    }

    private void gap(StoredEvent stored) {
        var e = stored.event();
        if (e.runtimeId() == null) return;
        // A reported output gap makes every unsettled message of this runtime generation unverifiable.
        jdbc.update("update completed_messages set status='GAP' where task_id=? and runtime_id=? and runtime_epoch=? and status in ('BUILDING','AWAITING_SETTLEMENT')",
            e.taskId(), e.runtimeId(), e.runtimeEpoch());
    }

    /** Settle one exact generation: both native terminal and original output prove completeness. */
    public void finalizeTask(UUID taskId, UUID runtimeId, long epoch, boolean settled, boolean nativeTerminal) {
        if (settled) {
            jdbc.update("update completed_messages set status=? where task_id=? and runtime_id=? and runtime_epoch=? and status='AWAITING_SETTLEMENT'", nativeTerminal ? "COMPLETE" : "INCOMPLETE", taskId, runtimeId, epoch);
            jdbc.update("update completed_messages set status='INCOMPLETE' where task_id=? and runtime_id=? and runtime_epoch=? and status='BUILDING'", taskId, runtimeId, epoch);
        } else {
            jdbc.update("update completed_messages set status='GAP' where task_id=? and runtime_id=? and runtime_epoch=? and status in ('BUILDING','AWAITING_SETTLEMENT')", taskId, runtimeId, epoch);
        }
    }

    /** Expire whole messages whose first segment entered the deleted prefix; release their counted capacity. */
    public void expireThrough(long through) {
        jdbc.update("""
            with gone as (
              delete from completed_messages where first_seq<=?
              returning text_bytes
            ), totals as (
              select count(*)::bigint as messages, coalesce(sum(text_bytes),0)::bigint as bytes from gone
            )
            update projection_clock set message_count=message_count-(select messages from totals),
              text_bytes=text_bytes-(select bytes from totals) where singleton=true
            """, through);
    }

    private boolean overCapacity(long incoming) {
        var clock = jdbc.queryForMap("select message_count,text_bytes from projection_clock where singleton=true");
        return ((Number) clock.get("message_count")).longValue() >= MAX_MESSAGES
            || ((Number) clock.get("text_bytes")).longValue() + incoming > MAX_BYTES;
    }

    private void count(int messages, long bytes) {
        jdbc.update("update projection_clock set message_count=message_count+?,text_bytes=text_bytes+? where singleton=true", messages, bytes);
    }

    private void markSearchGap(UUID taskId) {
        jdbc.update("update tasks set search_gap=true where task_id=?", taskId);
    }

    private static String messageId(EventDraft e) {
        var id=e.payload().path("messageId");
        // Projection metadata must fit its bounded identity column. Invalid metadata
        // degrades indexing; it must never reject an otherwise durable core event.
        if(!id.isString())return "";
        String value=id.asString("");
        return value.isEmpty()||value.length()>200?"":value;
    }
    private static String stream(EventDraft e) {
        String s = e.payload().path("stream").asString("stdout");
        return s.equals("stderr") ? "stderr" : "stdout";
    }
}
