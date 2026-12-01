package dev.agentsmaster.persistence;

import dev.agentsmaster.adapter_api.ErrorCode;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import tools.jackson.databind.JsonNode;

/**
 * One row per conversation inside a project (V19 {@code conversation}).
 *
 * <p>{@code nativeSessionRef} is stored as jsonb, not text, because a native session id keeps the type
 * the protocol used: numeric {@code 0} and string {@code "0"} are different sessions. The ref is only
 * ever an input to a native resume; it is never parsed to rebuild platform state.
 */
public final class ConversationRepository {
    /**
     * @param titleSource PLACEHOLDER (nobody named it yet), AUTO (the first message did) or MANUAL — the
     *                    marker that lets admission rename a conversation exactly once without guessing
     *                    from the text or from {@code ordinal == 0}
     */
    public record Conversation(UUID conversationId, UUID projectId, String providerId, String title,
                               String titleSource, String modelId, String thoughtLevel, JsonNode nativeSessionRef,
                               JsonNode recoveryConfig, String executionState, long executionRevision,
                               Instant executionLockedAt, UUID executionLockedByRunId, boolean archived,
                               Instant createdAt, Instant updatedAt, Instant lastUsedAt, Instant deletedAt,
                               boolean awaitingReview) {}

    /**
     * The one projection the console reads for a conversation, in a list or alone.
     *
     * <p>{@code awaiting_review} is a server fact, not a UI guess: a decision still waiting for a person
     * inside a live run. The aggregate is part of the row read, so listing a project is one query even when
     * many conversations have open questions; the list and the detail can never disagree about the dot.
     */
    private static final String PROJECTION = """
        select c.*, exists(
            select 1 from decision d join task_run r on r.run_id=d.run_id
            where r.conversation_id=c.conversation_id
              and r.state in ('RUNNING','WAITING')
              and d.delivery_state='QUEUED' and d.answer is null
        ) as awaiting_review
        from conversation c""";

    private static final RowMapper<Conversation> ROW = (rs, index) -> new Conversation(
        rs.getObject("conversation_id", UUID.class), rs.getObject("project_id", UUID.class),
        rs.getString("provider_id"), rs.getString("title"), rs.getString("title_source"),
        rs.getString("model_id"), rs.getString("thought_level"),
        Jsonb.parse(rs.getString("native_session_ref")), Jsonb.parse(rs.getString("recovery_config")),
        rs.getString("execution_state"), rs.getLong("execution_revision"),
        Jsonb.instant(rs.getTimestamp("execution_locked_at")),
        rs.getObject("execution_locked_by_run_id", UUID.class),
        rs.getBoolean("archived"), Jsonb.instant(rs.getTimestamp("created_at")),
        Jsonb.instant(rs.getTimestamp("updated_at")), Jsonb.instant(rs.getTimestamp("last_used_at")),
        Jsonb.instant(rs.getTimestamp("deleted_at")), rs.getBoolean("awaiting_review"));

    private final JdbcTemplate jdbc;

    public ConversationRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** Creates a conversation with no native ref yet; the first successful handshake fills it in. */
    public void insert(UUID conversationId, UUID projectId, String providerId, String title, JsonNode recoveryConfig) {
        insert(conversationId, projectId, providerId, title, TitleSource.PLACEHOLDER, recoveryConfig);
    }

    /**
     * Creates a conversation and records where its title came from.
     *
     * <p>A name a person chose is MANUAL; the project name the import used for its first conversation is
     * AUTO. Only PLACEHOLDER may be replaced by the first accepted message.
     */
    public void insert(UUID conversationId, UUID projectId, String providerId, String title, String titleSource,
                       JsonNode recoveryConfig) {
        RequestLimits.id(conversationId); RequestLimits.id(projectId);
        RequestLimits.text(providerId, 100); RequestLimits.text(title, 400);
        jdbc.update("""
            insert into conversation(conversation_id,project_id,provider_id,title,title_source,recovery_config)
            values (?,?,?,?,?,cast(? as jsonb))""",
            conversationId, projectId, providerId, title, TitleSource.require(titleSource), Jsonb.text(recoveryConfig));
    }

    public void requireOrdinaryMutation(UUID conversationId){
        if(Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from wf_managed_conversation where conversation_id=?)",Boolean.class,conversationId)))throw new RepositoryException(dev.agentsmaster.adapter_api.ErrorCode.STATE_CONFLICT);
    }
    /** Actual registered managed cwd; no fallback to the original project when ownership exists. */
    public Optional<String> managedDirectory(UUID conversationId){return jdbc.query("select p.actual_cwd from wf_managed_conversation c join wf_execution_context x using(execution_context_id) join wf_workspace_preparation p using(workspace_id) where c.conversation_id=?",(rs,n)->rs.getString(1),conversationId).stream().findFirst();}

    /** One active conversation. A trashed row is deliberately absent: every content route 404s until restore. */
    public Optional<Conversation> find(UUID conversationId) {
        RequestLimits.id(conversationId);
        var rows = jdbc.query(PROJECTION + " where c.conversation_id=? and c.deleted_at is null", ROW, conversationId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    /** The recycle-bin and restore paths need the row itself, including its trash marker. */
    public Optional<Conversation> findIncludingDeleted(UUID conversationId) {
        RequestLimits.id(conversationId);
        var rows = jdbc.query(PROJECTION + " where c.conversation_id=?", ROW, conversationId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    /**
     * The active list, newest user operation first.
     *
     * <p>{@code last_used_at} is bumped only by the first acceptance of a new message in the admission
     * transaction, so opening, browsing, answering a decision, background output, polling, replay and
     * restore cannot reorder the rail. Two rows written in the same transaction are separated by creation
     * time and id instead of by an arbitrary database plan.
     */
    public List<Conversation> listByProject(UUID projectId) {
        return listByProject(projectId, false);
    }

    /** @param deleted true returns the recycle bin (newest deletion first) instead of the active list */
    public List<Conversation> listByProject(UUID projectId, boolean deleted) {
        RequestLimits.id(projectId);
        if (deleted) return jdbc.query(PROJECTION
                + " where c.project_id=? and c.deleted_at is not null"
                + " order by c.deleted_at desc, c.conversation_id", ROW, projectId);
        return jdbc.query(PROJECTION
                + " where c.project_id=? and c.deleted_at is null"
                + " order by c.last_used_at desc, c.created_at desc, c.conversation_id", ROW, projectId);
    }

    /**
     * Records a newly accepted message that orders the rail.
     *
     * <p>The database clock decides, and `greatest` keeps the value strictly monotonic even when two
     * operations commit in the same microsecond or the host clock steps backwards. Only the admission
     * transaction calls this, once per accepted new idempotency key; a replayed key, a refused admission,
     * an explicit open, an answered decision and background output never do.
     *
     * @return true when an active conversation was updated
     */
    public boolean touchLastUsed(UUID conversationId) {
        RequestLimits.id(conversationId);
        return jdbc.update("""
            update conversation
            set last_used_at = greatest(clock_timestamp(), last_used_at + interval '1 microsecond')
            where conversation_id=? and deleted_at is null""", conversationId) == 1;
    }

    /** Moves one active conversation to the recycle bin; false when it was already trashed or unknown. */
    public boolean trash(UUID conversationId) {
        requireOrdinaryMutation(conversationId);
        RequestLimits.id(conversationId);
        return jdbc.update("""
            update conversation set deleted_at=clock_timestamp()
            where conversation_id=? and deleted_at is null""", conversationId) == 1;
    }

    /**
     * Serializes conversation lifecycle changes with project deletion for one project.
     *
     * <p>A transaction-scoped advisory lock, not a table lock: trashing reads {@code task_run} while holding
     * a conversation row, and project deletion holds the {@code task_run} table while it cascades into
     * {@code conversation}. Taking this lock first in both paths keeps that pair from forming a cycle.
     */
    public void lockProjectLifecycle(UUID projectId) {
        RequestLimits.id(projectId);
        jdbc.queryForList("select pg_advisory_xact_lock(hashtextextended(?, 0))",
            "conversation-lifecycle:" + projectId);
    }

    /**
     * The shared half of {@link #lockProjectLifecycle(UUID)}.
     *
     * <p>Admissions and conversation moves of one project take it before touching a conversation row. They
     * may run together, while a project deletion takes the exclusive form and therefore waits for them; an
     * admission that starts after the deletion has the exclusive lock waits here and then finds its
     * conversation gone. This is the ordering that removes the admission(conversation→project) versus
     * deletion(project→conversation cascade) cycle.
     */
    public void shareProjectLifecycle(UUID projectId) {
        RequestLimits.id(projectId);
        jdbc.queryForList("select pg_advisory_xact_lock_shared(hashtextextended(?, 0))",
            "conversation-lifecycle:" + projectId);
    }

    /** The project a conversation belongs to; a conversation never changes project. */
    public Optional<UUID> projectIdOf(UUID conversationId) {
        RequestLimits.id(conversationId);
        var rows = jdbc.queryForList(
            "select project_id from conversation where conversation_id=?", UUID.class, conversationId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    /**
     * Locks one active conversation for a write that must not land after a move to the recycle bin.
     *
     * <p>{@code FOR SHARE} lets concurrent uploads proceed together but makes a trashing transaction wait;
     * whichever commits first decides whether this write is legal. The upload paths call this inside their
     * own transaction, before inserting a draft row.
     */
    public boolean lockActiveForShare(UUID conversationId) {
        requireOrdinaryMutation(conversationId);
        RequestLimits.id(conversationId);
        return !jdbc.query("select 1 from conversation where conversation_id=? and deleted_at is null for share",
            (rs, index) -> Boolean.TRUE, conversationId).isEmpty();
    }

    /** Restores one trashed conversation; false when it was already active or unknown. */
    public boolean restore(UUID conversationId) {
        requireOrdinaryMutation(conversationId);
        RequestLimits.id(conversationId);
        return jdbc.update("""
            update conversation set deleted_at=null
            where conversation_id=? and deleted_at is not null""", conversationId) == 1;
    }

    /** The next timeline position. A row update serializes a user message and a streaming agent reply. */
    public long allocateMessageOrdinal(UUID conversationId) {
        RequestLimits.id(conversationId);
        Long ordinal = jdbc.queryForObject(
            "update conversation set next_message_ordinal=next_message_ordinal+1,updated_at=now() where conversation_id=? returning next_message_ordinal",
            Long.class, conversationId);
        if (ordinal == null) throw new RepositoryException(ErrorCode.NOT_FOUND);
        return ordinal;
    }

    /**
     * Sets the conversation's default execution: the model and the thinking effort a new submit starts from.
     *
     * <p>Both values are nullable and null means "the CLI's own default" — writing null is how the console
     * says "go back to the CLI's choice", so this is one statement rather than two optional updates. It does
     * not touch any queued or running run: those already carry their own frozen selection.
     *
     * <p>A LOCKED conversation refuses the change: its first accepted message already froze the pair. LEGACY
     * conversations are not frozen and keep the old "next turn" rule.
     *
     * @throws RepositoryException {@code CONVERSATION_EXECUTION_LOCKED} when the row is LOCKED
     */
    public void updateExecution(UUID conversationId, String modelId, String thoughtLevel) {
        requireOrdinaryMutation(conversationId);
        RequestLimits.id(conversationId);
        if (modelId != null) RequestLimits.text(modelId, 200);
        if (thoughtLevel != null) RequestLimits.text(thoughtLevel, 40);
        int rows = jdbc.update("update conversation set model_id=?,thought_level=?,"
            + "execution_revision=execution_revision+1,updated_at=now() "
            + "where conversation_id=? and execution_state<>'LOCKED' and deleted_at is null",
            blankToNull(modelId), blankToNull(thoughtLevel), conversationId);
        if (rows == 1) return;
        if (find(conversationId).isEmpty()) throw new RepositoryException(ErrorCode.NOT_FOUND);
        throw new RepositoryException(ErrorCode.CONVERSATION_EXECUTION_LOCKED);
    }

    /**
     * Freezes the conversation's execution at its first accepted message.
     *
     * <p>Called inside the admission transaction, after the caller locked the row and checked its revision.
     * The state guard keeps a second admission from locking twice, and LEGACY rows are left on their old
     * rule instead of being retrofitted.
     *
     * @return true when this call performed the lock
     */
    public boolean lockExecution(UUID conversationId, UUID runId, String modelId, String thoughtLevel) {
        RequestLimits.id(conversationId);
        RequestLimits.id(runId);
        if (modelId != null) RequestLimits.text(modelId, 200);
        if (thoughtLevel != null) RequestLimits.text(thoughtLevel, 40);
        return jdbc.update("""
            update conversation set execution_state='LOCKED', execution_locked_at=now(),
                execution_locked_by_run_id=?, model_id=?, thought_level=?,
                execution_revision=execution_revision+1, updated_at=now()
            where conversation_id=? and execution_state='EDITABLE'""",
            runId, blankToNull(modelId), blankToNull(thoughtLevel), conversationId) == 1;
    }

    /** The three rule versions `conversation_execution_state_vocabulary` accepts. */
    public static final class ExecutionState {
        public static final String LEGACY = "LEGACY";
        public static final String EDITABLE = "EDITABLE";
        public static final String LOCKED = "LOCKED";

        private ExecutionState() {}
    }

    private static String blankToNull(String value) { return value == null || value.isBlank() ? null : value; }

    /** Records the native session a resume must target; an archived conversation keeps its ref read-only. */
    public void recordNativeSessionRef(UUID conversationId, JsonNode reference) {
        requireOrdinaryMutation(conversationId);
        RequestLimits.id(conversationId);
        if (jdbc.update("update conversation set native_session_ref=cast(? as jsonb),updated_at=now() where conversation_id=?",
            Jsonb.text(reference), conversationId) != 1)
            throw new RepositoryException(ErrorCode.NOT_FOUND);
    }

    public void recordRecoveryConfig(UUID conversationId, JsonNode config) {
        requireOrdinaryMutation(conversationId);
        RequestLimits.id(conversationId);
        if (jdbc.update("update conversation set recovery_config=cast(? as jsonb),updated_at=now() where conversation_id=?",
            Jsonb.text(config), conversationId) != 1)
            throw new RepositoryException(ErrorCode.NOT_FOUND);
    }

    public void retitle(UUID conversationId, String title) {
        retitle(conversationId, title, TitleSource.MANUAL);
    }

    /**
     * Replaces the title and records who named it.
     *
     * <p>The source travels with the title in one statement: a caller that wrote the text and then forgot
     * the marker would leave a conversation named by its first message looking unnamed, and the next
     * message would rename it.
     */
    public void retitle(UUID conversationId, String title, String titleSource) {
        requireOrdinaryMutation(conversationId);
        RequestLimits.id(conversationId);
        RequestLimits.text(title, 400);
        if (jdbc.update("update conversation set title=?,title_source=?,updated_at=now() where conversation_id=?",
            title, TitleSource.require(titleSource), conversationId) != 1)
            throw new RepositoryException(ErrorCode.NOT_FOUND);
    }

    /**
     * Names a conversation from its first message, and only when nobody has named it yet.
     *
     * <p>The guard is in the statement, not in the caller: two admissions of one conversation cannot both
     * rename it, and a replay that runs the whole reserve again finds the source already AUTO and changes
     * nothing instead of needing to remember whether it had.
     *
     * @return true when this call performed the rename
     */
    public boolean claimPlaceholderTitle(UUID conversationId, String title) {
        RequestLimits.id(conversationId);
        RequestLimits.text(title, 400);
        return jdbc.update("""
            update conversation set title=?,title_source='AUTO',updated_at=now()
            where conversation_id=? and title_source='PLACEHOLDER'""", title, conversationId) == 1;
    }

    /** The three values `conversation_title_source_vocabulary` accepts. */
    public static final class TitleSource {
        public static final String PLACEHOLDER = "PLACEHOLDER";
        public static final String AUTO = "AUTO";
        public static final String MANUAL = "MANUAL";

        private TitleSource() {}

        static String require(String value) {
            if (PLACEHOLDER.equals(value) || AUTO.equals(value) || MANUAL.equals(value)) return value;
            throw new IllegalArgumentException("title source must be PLACEHOLDER, AUTO or MANUAL");
        }
    }

    /** Marks a legacy snapshot read-only; it never carries new runs. */
    public void archive(UUID conversationId) {
        requireOrdinaryMutation(conversationId);
        RequestLimits.id(conversationId);
        if (jdbc.update("update conversation set archived=true,updated_at=now() where conversation_id=?", conversationId) != 1)
            throw new RepositoryException(ErrorCode.NOT_FOUND);
    }

}
