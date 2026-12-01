package dev.agentsmaster.persistence;

import dev.agentsmaster.adapter_api.EofState;
import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.domain.RunEndReason;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import javax.sql.DataSource;
import tools.jackson.databind.JsonNode;

/**
 * One row per user message = one run (V19 {@code task_run}). This class is the SQL primitive set for the
 * run lifecycle; it deliberately owns no transaction, no revision allocation and no queue policy --
 * those belong to {@code RunJournal} (T1.5) and {@code ProjectQueueExecutor} (T1.4).
 *
 * <p>Three facts are kept apart, exactly as the design requires: {@code end_reason} (how the turn ended),
 * {@code stopped_at} (the process group is really gone) and the output-integrity columns (the text is
 * complete). Nothing here derives one from another, and no method writes a terminal value twice.
 */
public final class TaskRunRepository {
    /** The five user-visible phases. Success/failure/cancel/interrupt is {@code endReason}, not a phase. */
    public static final String QUEUED = "QUEUED", RUNNING = "RUNNING", WAITING = "WAITING",
        STOPPING = "STOPPING", ENDED = "ENDED";

    /** Output completeness as stored: three raw facts plus the derived verdict they are allowed to set. */
    public record OutputIntegrity(boolean truncated, EofState eof, long droppedFrames, boolean complete) {
        public static final OutputIntegrity CLEAN = new OutputIntegrity(false, EofState.CLEAN, 0, true);
    }

    public record TaskRun(UUID runId, UUID projectId, UUID conversationId, long admissionSeq,
                          String idempotencyKey, String userText, JsonNode frozenSelection, String state,
                          RunEndReason endReason, String nativeOutcome, String unitName, long revision,
                          OutputIntegrity output, Instant startedAt, Instant stopRequestedAt,
                          Instant stoppedAt, Instant endedAt) {
        public boolean terminal() { return ENDED.equals(state); }
        /** The process group is provably gone; a null timestamp is "not confirmed", never "not needed". */
        public boolean stopped() { return stoppedAt != null; }
    }

    private static final RowMapper<TaskRun> ROW = (rs, index) -> new TaskRun(
        rs.getObject("run_id", UUID.class), rs.getObject("project_id", UUID.class),
        rs.getObject("conversation_id", UUID.class), rs.getLong("admission_seq"),
        rs.getString("idempotency_key"), rs.getString("user_text"),
        Jsonb.parse(rs.getString("frozen_selection")), rs.getString("state"),
        endReason(rs.getString("end_reason")), rs.getString("native_outcome"), rs.getString("unit_name"),
        rs.getLong("revision"),
        new OutputIntegrity(rs.getBoolean("output_truncated"), EofState.parse(rs.getString("output_eof_state")),
            rs.getLong("output_dropped_frames"), rs.getBoolean("output_complete")),
        Jsonb.instant(rs.getTimestamp("started_at")), Jsonb.instant(rs.getTimestamp("stop_requested_at")),
        Jsonb.instant(rs.getTimestamp("stopped_at")), Jsonb.instant(rs.getTimestamp("ended_at")));

    private final JdbcTemplate jdbc;

    public TaskRunRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** Claim orchestration must bind all primitives to the exact same transaction DataSource. */
    public boolean usesDataSource(DataSource source) { return jdbc.getDataSource() == source; }

    /**
     * Reserves one run at an already-allocated project position. The sequence comes from
     * {@code ProjectRepository#allocateAdmissionSeq} so this table never reads project state itself; a
     * burned number is harmless, only the relative order matters.
     */
    public void insert(UUID runId, UUID projectId, UUID conversationId, long admissionSeq, String idempotencyKey,
                       String userText, JsonNode frozenSelection, String unitName) {
        RequestLimits.id(runId);
        boolean outer=TransactionSynchronizationManager.isActualTransactionActive();
        if (outer && (jdbc.getDataSource()==null || !(TransactionSynchronizationManager.getResource(jdbc.getDataSource()) instanceof ConnectionHolder)))
            throw new IllegalStateException("ADMIT_REQUIRES_BOUND_DATASOURCE");
        if (outer && managedIdentity(runId)) throw new IllegalStateException("INDEPENDENT_MANAGED_ADMIT_REQUIRED");
        insertFromJournal(runId,projectId,conversationId,admissionSeq,idempotencyKey,userText,frozenSelection,unitName);
        // An uncommitted identity could have become visible while the INSERT was
        // waiting. Ensure even a caller that catches this exception cannot commit
        // the unsafe outer-transaction insert.
        if (outer && managedIdentity(runId)) {
            Object holder=TransactionSynchronizationManager.getResource(jdbc.getDataSource());
            if (!(holder instanceof ConnectionHolder connection))
                throw new IllegalStateException("ADMIT_REQUIRES_BOUND_DATASOURCE");
            connection.setRollbackOnly();
            throw new IllegalStateException("INDEPENDENT_MANAGED_ADMIT_REQUIRED");
        }
    }

    private boolean managedIdentity(UUID runId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists(select 1 from wf_run_identity where run_id=? and identity_kind='MANAGED')""",Boolean.class,runId));
    }

    // Only RunJournal uses this package-private primitive after rejecting an
    // active outer transaction for managed or unclassified identity.
    void insertFromJournal(UUID runId, UUID projectId, UUID conversationId, long admissionSeq, String idempotencyKey,
                           String userText, JsonNode frozenSelection, String unitName) {
        RequestLimits.id(runId); RequestLimits.id(projectId); RequestLimits.id(conversationId);
        if (admissionSeq <= 0) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        // V30 widened the column: an attachment-only turn has no text, and "text or a file" is enforced by
        // the admission transaction, which is the only place that can see both.
        RequestLimits.key(idempotencyKey);
        boolean managedInput=Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from wf_managed_submit_intent where run_id=? and project_id=? and conversation_id=? and prompt=?)",Boolean.class,runId,projectId,conversationId,userText));
        RequestLimits.textAllowEmpty(userText, managedInput?4 * 1024 * 1024:64 * 1024);
        RequestLimits.text(unitName, 200);
        // Fail before requesting the task_run table lock when the caller just
        // created managed identity in this same transaction. Managed admission
        // must follow a separately committed fixed identity/turn transaction.
        if (TransactionSynchronizationManager.isActualTransactionActive() && Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists(select 1 from wf_run_identity where run_id=? and identity_kind='MANAGED'
                              and created_txid=txid_current())""",Boolean.class,runId)))
            throw new IllegalStateException("MANAGED_IDENTITY_MUST_COMMIT_BEFORE_ADMIT");
        jdbc.update("""
            insert into task_run(run_id,project_id,conversation_id,admission_seq,idempotency_key,user_text,
                frozen_selection,unit_name)
            values (?,?,?,?,?,?,coalesce(cast(? as jsonb),'{}'::jsonb),?)""",
            runId, projectId, conversationId, admissionSeq, idempotencyKey, userText,
            Jsonb.text(frozenSelection), unitName);
    }

    public Optional<TaskRun> find(UUID runId) {
        RequestLimits.id(runId);
        return first("select * from task_run where run_id=?", runId);
    }

    public Optional<TaskRun> findByIdempotencyKey(String idempotencyKey) {
        RequestLimits.key(idempotencyKey);
        return first("select * from task_run where idempotency_key=?", idempotencyKey);
    }

    /** The project FIFO the executor must follow; the DB is the queue, memory is only an index. */
    public List<TaskRun> listQueued(UUID projectId) {
        RequestLimits.id(projectId);
        return jdbc.query("select * from task_run where project_id=? and state='QUEUED' order by admission_seq",
            ROW, projectId);
    }

    /**
     * The single run this project must execute next. One row instead of the whole queue keeps the
     * dispatch path off a list that grows while it is being read.
     */
    public Optional<TaskRun> headQueued(UUID projectId) {
        RequestLimits.id(projectId);
        return first("select * from task_run where project_id=? and state='QUEUED' order by admission_seq limit 1",
            projectId);
    }

    /**
     * The durable capacity predicate of design §3.1, used verbatim so the query can use the partial
     * index {@code task_run_occupying}. A queued run has not been handed execution; every claimed run
     * keeps its slot until both the ending and the stop fact are committed.
     */
    private static final String OCCUPYING =
        "started_at is not null and (state <> 'ENDED' or stopped_at is null)";

    /** First statement of a claim transaction: serialises admission without touching any other table. */
    public void lockTableForClaim() {
        jdbc.execute("lock table task_run in exclusive mode");
    }

    /** How many runs currently own execution, globally. */
    public long countOccupyingRuns() {
        return jdbc.queryForObject("select count(*) from task_run where " + OCCUPYING, Long.class);
    }

    /** Whether any run of this project owns durable execution capacity (diagnostics). */
    public boolean hasOccupyingRun(UUID projectId) {
        RequestLimits.id(projectId);
        return Boolean.TRUE.equals(jdbc.queryForObject(
            "select exists(select 1 from task_run where project_id=? and " + OCCUPYING + ")",
            Boolean.class, projectId));
    }

    /**
     * The earliest eligible run of one project, claimed with its execution right. A conversation with
     * an occupant is skipped, so its followups never block another conversation in the same directory.
     * The caller must already hold the claim table lock; the {@code state='QUEUED'} predicate stays in
     * the statement so a stale caller can still never promote a row twice.
     */
    public Optional<TaskRun> claimNextQueued(UUID projectId) {
        RequestLimits.id(projectId);
        return first("""
            update task_run set state='RUNNING',started_at=now()
            where run_id=(select candidate.run_id from task_run candidate
                where candidate.project_id=? and candidate.state='QUEUED' and candidate.stop_requested_at is null
                  and exists(select 1 from wf_run_identity i where i.run_id=candidate.run_id and i.identity_kind='LEGACY')
                  and not exists(select 1 from task_run earlier where earlier.conversation_id=candidate.conversation_id
                    and (earlier.admission_seq,earlier.run_id)<(candidate.admission_seq,candidate.run_id)
                    and (earlier.state<>'ENDED' or (earlier.started_at is not null and earlier.stopped_at is null))
                    and not (earlier.state='STOPPING' and earlier.started_at is null
                      and exists(select 1 from wf_run_identity i where i.run_id=earlier.run_id and i.identity_kind='LEGACY')))
                  and not exists(select 1 from task_run occupied
                    where occupied.conversation_id=candidate.conversation_id
                      and occupied.started_at is not null
                      and (occupied.state <> 'ENDED' or occupied.stopped_at is null))
                order by candidate.admission_seq limit 1)
              and state='QUEUED'
            returning *""", projectId);
    }

    /**
     * Records the stop request and returns the row as updated: the caller must decide from this fact,
     * not from a snapshot taken before the race. Empty means the row already left the stoppable states
     * (terminal, or another stop already owns it).
     */
    public Optional<TaskRun> requestStop(UUID runId) {
        RequestLimits.id(runId);
        return first("""
            update task_run set state='STOPPING',stop_requested_at=coalesce(stop_requested_at,now())
            where run_id=? and state in ('QUEUED','RUNNING','WAITING')
            returning *""", runId);
    }

    /**
     * The read-only half of the send intent: only a row that was already claimed may begin sending.
     * It deliberately cannot promote {@code QUEUED} -- admission is {@link #claimNextQueued} alone.
     */
    public boolean claimedForSend(UUID runId) {
        RequestLimits.id(runId);
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists(select 1 from task_run r join wf_run_identity i on i.run_id=r.run_id
                where r.run_id=? and r.state='RUNNING' and r.started_at is not null
                  and r.stop_requested_at is null and r.stopped_at is null
                  and not exists(select 1 from wf_managed_submit_intent where run_id=r.run_id)
                  and ((i.identity_kind='LEGACY' and exists(
                      select 1 from wf_run_legacy_source s join wf_host_installation h
                        on h.singleton and h.host_id=s.host_installation_id
                      where s.run_id=r.run_id and s.identity_kind=i.identity_kind
                        and s.project_id=r.project_id and s.conversation_id=r.conversation_id
                        and s.source_epoch=1)) or (i.identity_kind='MANAGED' and exists(
                      select 1 from wf_claim_reservation q
                      where q.run_id=r.run_id and q.project_id=r.project_id
                        and q.conversation_id=r.conversation_id and q.state='CONSUMED'))))""",
                Boolean.class, runId));
    }

    /** Every run that has been handed project execution but has no end reason yet (startup recovery). */
    public List<TaskRun> listUnsettledStarted() {
        return jdbc.query("select * from task_run where started_at is not null and state<>'ENDED' order by started_at",
            ROW);
    }

    /**
     * Every run that was handed execution and still owns it, whatever its state. The startup sweep reads
     * exactly this set (design §3.4): a completed history row has nothing left to release, and walking it
     * would make the sweep's cost grow with the deployment's age instead of with what a crash left open.
     */
    public List<TaskRun> listOccupyingStarted() {
        return jdbc.query("select * from task_run where " + OCCUPYING + " order by started_at, run_id", ROW);
    }

    /** How many runs are waiting for admission; part of {@code GET /api/queue}, never a dispatch input. */
    public long countQueuedRuns() {
        return jdbc.queryForObject("select count(*) from task_run where state='QUEUED'", Long.class);
    }

    public List<TaskRun> listByConversation(UUID conversationId, int limit) {
        RequestLimits.id(conversationId); RequestLimits.page(limit);
        return jdbc.query("select * from task_run where conversation_id=? order by admission_seq desc limit ?",
            ROW, conversationId, limit);
    }

    /**
     * Every run of this conversation that was handed execution and has not ended, whatever its place in
     * the admission order.
     *
     * <p>The snapshot merges this set into its recent page (design §6.4): a conversation with more than
     * {@code 20} queued successors would otherwise push the run that is producing output out of the page
     * that is supposed to show it. The predicate is the duration, not the age.
     */
    public List<TaskRun> listStartedUnendedByConversation(UUID conversationId) {
        RequestLimits.id(conversationId);
        return jdbc.query("""
            select * from task_run where conversation_id=? and started_at is not null and state<>'ENDED'
            order by admission_seq desc""", ROW, conversationId);
    }

    /** A restriction only: UUID-only callers cannot acquire this capability from a persisted grant. */
    public boolean requiresManagedExecutionHandle(UUID runId){return Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from wf_managed_submit_intent where run_id=?)",Boolean.class,runId));}
    public boolean requiresCurrentExecutionHandle(UUID runId){
        return Boolean.TRUE.equals(jdbc.queryForObject("select wf_uq_requires_handle(?)",Boolean.class,runId));
    }

    /** Marks the moment the project execution right was granted; a second call changes nothing. */
    public boolean markStarted(UUID runId) {
        RequestLimits.id(runId);
        return jdbc.update("""
            update task_run set state='RUNNING',started_at=coalesce(started_at,now())
            where run_id=? and state in ('QUEUED','RUNNING')
              and exists(select 1 from wf_run_identity i
                join wf_run_legacy_source s on s.run_id=i.run_id and s.identity_kind=i.identity_kind
                join wf_host_installation h on h.singleton and h.host_id=s.host_installation_id
                where i.run_id=task_run.run_id and i.identity_kind='LEGACY' and s.source_epoch=1
                  and s.project_id=task_run.project_id and s.conversation_id=task_run.conversation_id)""", runId) == 1;
    }

    /** A turn that is parked on a native decision; the run still owns its conversation and global capacity. */
    public boolean markWaiting(UUID runId) {
        RequestLimits.id(runId);
        return jdbc.update("update task_run set state='WAITING' where run_id=? and state='RUNNING' and not wf_uq_requires_handle(task_run.run_id) and not exists(select 1 from wf_managed_submit_intent where run_id=task_run.run_id)", runId) == 1;
    }

    public boolean markRunning(UUID runId) {
        RequestLimits.id(runId);
        return jdbc.update("update task_run set state='RUNNING' where run_id=? and state='WAITING' and not wf_uq_requires_handle(task_run.run_id) and not exists(select 1 from wf_managed_submit_intent where run_id=task_run.run_id)", runId) == 1;
    }

    public boolean markStopping(UUID runId) {
        RequestLimits.id(runId);
        return jdbc.update("""
            update task_run set state='STOPPING',stop_requested_at=coalesce(stop_requested_at,now())
            where run_id=? and state in ('QUEUED','RUNNING','WAITING')""", runId) == 1;
    }

    /**
     * Records that the process group is provably gone. This is its own fact: a run can be stopped
     * without being settled, and a settled run can still be waiting for this (design §9.2).
     */
    public boolean recordStopped(UUID runId) {
        RequestLimits.id(runId);
        return jdbc.update("update task_run set stopped_at=coalesce(stopped_at,now()) where run_id=?", runId) == 1;
    }

    /** The native receipt the driver actually observed; it is evidence, never a state transition. */
    public boolean recordDeliveryEvidence(UUID runId, JsonNode evidence) {
        RequestLimits.id(runId);
        return jdbc.update("update task_run set delivery_evidence=cast(? as jsonb) where run_id=? and state<>'ENDED'",
            Jsonb.text(evidence), runId) == 1;
    }

    /** Keeps the already stored integrity facts; the four-argument form is the atomic one. */
    public OptionalLong settle(UUID runId, RunEndReason reason, String nativeOutcome) {
        return settle(runId, reason, nativeOutcome, null);
    }

    /**
     * Writes the terminal row, its output-integrity facts and the revision in one statement, so the last
     * committed revision of a run is the one that belongs to its ending.
     *
     * <p>The guard is the state, not the caller: a late terminal or a retried settle leaves the first
     * end reason and the first integrity untouched and returns empty (invariant I1). Output columns are
     * only assigned by this same statement, so a losing terminal cannot overwrite them either.
     */
    public OptionalLong settle(UUID runId, RunEndReason reason, String nativeOutcome, OutputIntegrity output) {
        RequestLimits.id(runId);
        if (reason == null) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        if (output != null) validateOutput(output);
        var revisions = jdbc.queryForList("""
            update task_run set state='ENDED',end_reason=?,native_outcome=?,ended_at=now(),revision=revision+1,
                output_truncated=coalesce(cast(? as boolean),output_truncated),
                output_eof_state=coalesce(cast(? as text),output_eof_state),
                output_dropped_frames=coalesce(cast(? as bigint),output_dropped_frames),
                output_complete=coalesce(cast(? as boolean),output_complete)
            where run_id=? and state<>'ENDED' returning revision""",
            Long.class, reason.name(), blankToNull(nativeOutcome),
            output == null ? null : output.truncated(),
            output == null ? null : output.eof().name(),
            output == null ? null : output.droppedFrames(),
            output == null ? null : output.complete(),
            runId);
        return revisions.isEmpty() ? OptionalLong.empty() : OptionalLong.of(revisions.getFirst());
    }

    /**
     * Reserves {@code count} consecutive revisions while the run is still open, returning the highest one
     * allocated. Empty means the run already ended, so the caller must write no event at all.
     *
     * <p>Reserving and inserting happen in one transaction: a rollback returns the numbers to the run,
     * which is what keeps a reconnecting reader from seeing a revision that was never committed.
     */
    public OptionalLong reserveRevisions(UUID runId, int count) {
        RequestLimits.id(runId);
        if (count <= 0) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        var revisions = jdbc.queryForList("""
            update task_run set revision=revision+? where run_id=? and state<>'ENDED' returning revision""",
            Long.class, (long) count, runId);
        return revisions.isEmpty() ? OptionalLong.empty() : OptionalLong.of(revisions.getFirst());
    }

    /**
     * {@code complete} may only be false when one of the three facts is dirty; a caller that passes an
     * unjustified gap gets an INVALID_REQUEST instead of a silent GAP.
     */
    private static void validateOutput(OutputIntegrity integrity) {
        if (integrity.eof() == null) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        if (!integrity.complete() && !integrity.truncated() && integrity.eof().clean()
            && integrity.droppedFrames() == 0)
            throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        if (integrity.droppedFrames() < 0) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
    }

    private Optional<TaskRun> first(String sql, Object... arguments) {
        var rows = jdbc.query(sql, ROW, arguments);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    /** A vocabulary value the enum does not know is a schema/domain drift, not a parse to swallow. */
    private static RunEndReason endReason(String wire) {
        return wire == null ? null : RunEndReason.valueOf(wire);
    }

    private static String blankToNull(String value) { return value == null || value.isBlank() ? null : value; }
}
