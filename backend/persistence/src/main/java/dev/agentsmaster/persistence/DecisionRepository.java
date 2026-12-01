package dev.agentsmaster.persistence;

import dev.agentsmaster.adapter_api.ErrorCode;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * Native decisions of one run (V19 {@code decision}). One row is one question the CLI asked and this
 * workbench has to answer.
 *
 * <p>Delivery is a compare-and-set, not a flag: {@link #claimForAnswer} moves QUEUED to SENDING and only
 * the single winning caller may write to the process. A duplicate click loses the race and is told the
 * current state instead of sending a second answer (invariant I5).
 */
public final class DecisionRepository {
    public static final String QUEUED = "QUEUED", SENDING = "SENDING", DELIVERED = "DELIVERED",
        EXPIRED = "EXPIRED", UNSUPPORTED = "UNSUPPORTED";

    /**
     * One stored question.
     *
     * <p>{@code questions} is the complete form the native request carried (V25). An empty array is a row
     * that predates the column: it keeps its historical text and options and is never upgraded by guessing
     * a multi-question structure from a flattened option list.
     */
    public record Decision(UUID decisionId, UUID runId, JsonNode nativeRef, String nativeRefHash, String kind,
                           String question, JsonNode options, JsonNode questions, JsonNode answer,
                           String deliveryState, Instant requestedAt, Instant answeredAt) {
        public boolean answered() { return answer != null; }
    }

    /** The three outcomes of the claim transaction, each a different thing to tell the caller. */
    public enum Claim {
        /** This caller owns the one write. */
        CLAIMED,
        /** Someone else already moved the row out of QUEUED. */
        NOT_QUEUED,
        /** The run is STOPPING/ENDED (or gone): no answer may reach a process that is on its way out. */
        RUN_NOT_ANSWERABLE
    }

    private static final RowMapper<Decision> ROW = (rs, index) -> new Decision(
        rs.getObject("decision_id", UUID.class), rs.getObject("run_id", UUID.class),
        Jsonb.parse(rs.getString("native_ref")), rs.getString("native_ref_hash"), rs.getString("kind"),
        rs.getString("question"), Jsonb.parse(rs.getString("options")), Jsonb.parse(rs.getString("questions")),
        Jsonb.parse(rs.getString("answer")), rs.getString("delivery_state"),
        Jsonb.instant(rs.getTimestamp("requested_at")), Jsonb.instant(rs.getTimestamp("answered_at")));

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public DecisionRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        var manager = jdbc.getDataSource() == null ? null : new DataSourceTransactionManager(jdbc.getDataSource());
        this.transactions = manager == null ? null : new TransactionTemplate(manager);
    }

    /**
     * Stores one native question, hashing the typed reference so the same native id asked twice within a
     * run collides on {@code decision_run_native_ref} instead of creating a second answerable row.
     *
     * <p>This is the raw write; the production path is {@link #insertIfAnswerable}, which adds the run-state
     * guard in the same transaction. Fixtures that need a row for a run in any state use this one.
     */
    public void insert(UUID decisionId, UUID runId, JsonNode nativeRef, String kind, String question,
                       JsonNode options, JsonNode questions) {
        RequestLimits.id(decisionId); RequestLimits.id(runId);
        RequestLimits.text(kind, 40); RequestLimits.text(question, 64 * 1024);
        String canonical = NativeRef.canonical(nativeRef);
        jdbc.update("""
            insert into decision(decision_id,run_id,native_ref,native_ref_hash,kind,question,options,questions)
            values (?,?,cast(? as jsonb),?,?,?,coalesce(cast(? as jsonb),'[]'::jsonb),
                    coalesce(cast(? as jsonb),'[]'::jsonb))""",
            decisionId, runId, canonical, NativeRef.hashOfCanonical(canonical), kind, question,
            Jsonb.text(options), Jsonb.text(questions));
    }

    public Optional<Decision> find(UUID decisionId) {
        RequestLimits.id(decisionId);
        return first("select * from decision where decision_id=?", decisionId);
    }

    /**
     * Inserts one question only while the run can still be answered.
     *
     * <p>A native question is written from the executor's frame path, so the decision "is this run still
     * live" has to be made without holding any lock the dispatcher or a slow answer delivery may own. It is
     * therefore one short transaction with the same lock order as settle and claim — run → decision:
     * {@code select ... for update} on the run, then the insert. A run that ended (or is stopping) between
     * the driver publishing the frame and this write is refused, which is what keeps a late question from
     * surviving the terminal transaction that already expired its siblings.
     *
     * @return true when the row was written; false when the run is no longer answerable
     */
    public boolean insertIfAnswerable(UUID decisionId, UUID runId, JsonNode nativeRef, String kind,
                                      String question, JsonNode options, JsonNode questions) {
        if (transactions == null) throw new IllegalStateException("An answerable insert needs a transaction manager");
        return Boolean.TRUE.equals(transactions.execute(status -> {
            List<String> states = jdbc.queryForList(
                "select state from task_run where run_id=? for update", String.class, runId);
            if (states.isEmpty()) return false;
            String state = states.getFirst();
            if (!TaskRunRepository.RUNNING.equals(state) && !TaskRunRepository.WAITING.equals(state)) return false;
            insert(decisionId, runId, nativeRef, kind, question, options, questions);
            return true;
        }));
    }

    /** Unanswered questions of one run, oldest first; the run must still be live to answer them. */
    public List<Decision> listOpen(UUID runId) {
        RequestLimits.id(runId);
        return jdbc.query("""
            select * from decision where run_id=? and delivery_state in ('QUEUED','SENDING')
            order by requested_at, decision_id""", ROW, runId);
    }

    /**
     * Unanswered questions of a whole conversation, oldest first.
     *
     * <p>The console opens one conversation, so "what is waiting for me" is a conversation question, not a
     * run question. It stays one query instead of one per run so the snapshot cannot turn into N reads.
     */
    public List<Decision> listOpenByConversation(UUID conversationId) {
        RequestLimits.id(conversationId);
        return jdbc.query("""
            select d.* from decision d join task_run t on t.run_id=d.run_id
            where t.conversation_id=? and d.delivery_state in ('QUEUED','SENDING')
            order by d.requested_at, d.decision_id""", ROW, conversationId);
    }

    /**
     * The recently closed questions of a whole conversation, newest first and bounded by {@code limit}.
     *
     * <p>"Closed" is what the user was shown and can no longer answer: {@code DELIVERED} (the answer
     * reached the process) and {@code EXPIRED} (the run ended before it could). {@code UNSUPPORTED} rows
     * are not part of it — nothing was ever answerable there, so there is no history to read back.
     *
     * <p>The limit is a parameter, not a cursor: history is a window on the page, so there is no
     * {@code before} to walk back through and no way for a long conversation to make this read unbounded.
     * Reading is all it does; a closed row is never re-claimed, re-sent or expired again here.
     */
    public List<Decision> listClosedByConversation(UUID conversationId, int limit) {
        RequestLimits.id(conversationId); RequestLimits.page(limit);
        return jdbc.query("""
            select d.* from decision d join task_run t on t.run_id=d.run_id
            where t.conversation_id=? and d.delivery_state in ('DELIVERED','EXPIRED')
            order by coalesce(d.answered_at, d.requested_at) desc, d.decision_id desc
            limit ?""", ROW, conversationId, limit);
    }

    /**
     * The production claim: one short transaction, one lock order (run → decision).
     *
     * <p>Locking the run first is what makes "stop before answer" a real ordering instead of two
     * interleaved reads: the stop path updates the same run row, so whichever transaction gets there first
     * decides. A run that is {@code STOPPING} or {@code ENDED} is not answerable even when the decision row
     * still says QUEUED, because the process it belongs to is on its way out.
     *
     * <p>No native IO, no queue drain and no future is awaited inside this transaction: it only reads and
     * writes the two rows it names.
     */
    public Claim claimForAnswer(UUID runId, UUID decisionId) {
        RequestLimits.id(runId); RequestLimits.id(decisionId);
        if (transactions == null) throw new IllegalStateException("A claim needs a transaction manager");
        return transactions.execute(status -> {
            List<String> states = jdbc.queryForList(
                "select state from task_run where run_id=? for update", String.class, runId);
            if (states.isEmpty()) return Claim.RUN_NOT_ANSWERABLE;
            String state = states.getFirst();
            if (!TaskRunRepository.RUNNING.equals(state) && !TaskRunRepository.WAITING.equals(state))
                return Claim.RUN_NOT_ANSWERABLE;
            int updated = jdbc.update("""
                update decision set delivery_state='SENDING'
                where decision_id=? and run_id=? and delivery_state='QUEUED'""", decisionId, runId);
            if (updated != 1) return Claim.NOT_QUEUED;
            return Claim.CLAIMED;
        });
    }

    /**
     * Whether the run's parent conversation is still in the active console.
     *
     * <p>The answer path checks this before replaying a DELIVERED answer: a trashed conversation must not
     * become answerable again through its idempotent path.
     */
    public boolean conversationVisible(UUID runId) {
        RequestLimits.id(runId);
        return !jdbc.query("""
            select 1 from task_run r join conversation c on c.conversation_id=r.conversation_id
            where r.run_id=? and c.deleted_at is null""", (rs, index) -> Boolean.TRUE, runId).isEmpty();
    }

    /** Records the answer actually written to the process; only a SENDING row may reach this state. */
    public boolean markDelivered(UUID decisionId, JsonNode answer) {
        RequestLimits.id(decisionId);
        if (answer == null || answer.isNull()) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        return jdbc.update("""
            update decision set delivery_state='DELIVERED',answer=cast(? as jsonb),answered_at=now()
            where decision_id=? and delivery_state='SENDING'""",
            Jsonb.text(answer), decisionId) == 1;
    }

    /** A claimed answer whose delivery is unknown is not retried and not reported as delivered. */
    public boolean markDeliveryUnknown(UUID decisionId) {
        RequestLimits.id(decisionId);
        return jdbc.update("update decision set delivery_state='EXPIRED' where decision_id=? and delivery_state='SENDING'",
            decisionId) == 1;
    }

    /** Records that this interaction cannot be answered at all; the run is told to stop, never stalled. */
    public void markUnsupported(UUID decisionId) {
        RequestLimits.id(decisionId);
        jdbc.update("update decision set delivery_state='UNSUPPORTED' where decision_id=? and delivery_state='QUEUED'",
            decisionId);
    }

    /**
     * Invalidates every unanswered decision of a finished run. An answer that arrives afterwards must
     * never be written to the next process (design §9.5), so this runs in the same transaction as settle.
     */
    public int expireOpen(UUID runId) {
        RequestLimits.id(runId);
        return jdbc.update("""
            update decision set delivery_state='EXPIRED'
            where run_id=? and delivery_state in ('QUEUED','SENDING')""", runId);
    }

    private Optional<Decision> first(String sql, Object... arguments) {
        var rows = jdbc.query(sql, ROW, arguments);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }
}
