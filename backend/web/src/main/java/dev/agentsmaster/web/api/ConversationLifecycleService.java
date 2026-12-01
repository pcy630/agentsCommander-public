package dev.agentsmaster.web.api;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.RepositoryException;
import dev.agentsmaster.persistence.RequestLimits;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Moving a conversation into and out of the recycle bin, and serving the compatibility touch route.
 *
 * <p>It is a service rather than a repository method because the move reads another table ({@code task_run})
 * and the ordering of those reads is the whole safety argument:
 *
 * <ol>
 *   <li><b>An open run refuses the move.</b> A queued, running, waiting or stopping run would keep a
 *       process attached to a conversation the user cannot see; the console has an explicit stop, so the
 *       move waits for it instead of stopping or deleting the run silently.</li>
 *   <li><b>The conversation row is locked before the check.</b> Message admission already takes that same
 *       row lock first, so the two serialize: either the admission commits and this move sees its QUEUED
 *       run (409), or the move commits and the admission sees {@code deleted_at} and refuses (404). A
 *       check-then-update without the lock would leave a runnable run in the bin.</li>
 *   <li><b>The project lifecycle advisory lock is taken before the table check.</b> Project deletion takes
 *       the same lock before its {@code task_run} table lock, so the two cannot hold each other's next
 *       lock (row lock here, table lock there).</li>
 *   <li><b>Restore is idempotent and keeps {@code lastUsedAt}.</b> Restoring is not using: the row keeps
 *       the time it had before the move. The legacy touch route also leaves it unchanged; only a newly
 *       accepted message moves the order time.</li>
 * </ol>
 *
 * <p>Nothing here deletes history: messages, runs, decisions and uploaded files stay attached to the
 * conversation, and the files are not swept while its rows exist.
 */
@Component
public final class ConversationLifecycleService {

    /**
     * One lifecycle outcome.
     *
     * @param conversation the row after the operation, with its trash marker and review aggregate
     * @param changed      false when the requested state was already the current one (idempotent repeat)
     */
    public record Move(ConversationRepository.Conversation conversation, boolean changed) {}

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final ConversationRepository conversations;

    public ConversationLifecycleService(JdbcTemplate jdbc, TransactionTemplate transactions,
                                        ConversationRepository conversations) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.conversations = conversations;
    }

    /**
     * Returns an active conversation for the legacy touch route without changing its order time.
     *
     * <p>Opening or browsing is not using a conversation. The route remains for old clients and keeps
     * its response shape, but only the first acceptance of a new message in the admission transaction may
     * move {@code last_used_at}. A trashed conversation still answers 404.
     *
     * @throws RepositoryException NOT_FOUND for an unknown or trashed conversation
     */
    public ConversationRepository.Conversation touch(UUID conversationId) {
        RequestLimits.id(conversationId);
        return conversations.find(conversationId)
            .orElseThrow(() -> new RepositoryException(ErrorCode.NOT_FOUND, conversationId));
    }

    /**
     * Moves one conversation to the recycle bin.
     *
     * @throws RepositoryException NOT_FOUND for an unknown id, STATE_CONFLICT while any run is not ENDED
     */
    public Move trash(UUID conversationId) {
        RequestLimits.id(conversationId);
        return transactions.execute(status -> {
            UUID projectId = projectOf(conversationId);
            // Shared with admissions (they may run together), exclusive only against project deletion.
            conversations.shareProjectLifecycle(projectId);
            // A list, not queryForObject: project deletion may remove the row between projectOf and this
            // lock, and that race is the same 404 as an id that never existed, not a 503.
            List<String> locked = jdbc.query(
                "select deleted_at::text from conversation where conversation_id=? for update",
                (rs, index) -> rs.getString(1), conversationId);
            if (locked.isEmpty()) throw new RepositoryException(ErrorCode.NOT_FOUND, conversationId);
            String deletedAt = locked.getFirst();
            // Repeating the move is the same intent: answer 204 without touching the stored deletion time.
            if (deletedAt != null) return new Move(row(conversationId), false);
            List<String> open = jdbc.queryForList(
                "select state from task_run where conversation_id=? and state <> 'ENDED' order by admission_seq limit 1",
                String.class, conversationId);
            if (!open.isEmpty())
                throw new RepositoryException(ErrorCode.STATE_CONFLICT, conversationId);
            conversations.trash(conversationId);
            return new Move(row(conversationId), true);
        });
    }

    /**
     * Restores one trashed conversation.
     *
     * @throws RepositoryException NOT_FOUND for an unknown id
     */
    public Move restore(UUID conversationId) {
        RequestLimits.id(conversationId);
        return transactions.execute(status -> {
            UUID projectId = projectOf(conversationId);
            // The shared lifecycle lock orders restore with project deletion without blocking other
            // conversations' admissions; it is released when the restore transaction commits.
            conversations.shareProjectLifecycle(projectId);
            List<Boolean> rows = jdbc.queryForList(
                "select deleted_at is not null from conversation where conversation_id=? for update",
                Boolean.class, conversationId);
            if (rows.isEmpty()) throw new RepositoryException(ErrorCode.NOT_FOUND, conversationId);
            boolean deleted = rows.getFirst();
            // Restoring an active conversation returns it unchanged; repeating a lost response is not an error.
            if (!deleted) return new Move(row(conversationId), false);
            conversations.restore(conversationId);
            return new Move(row(conversationId), true);
        });
    }

    private UUID projectOf(UUID conversationId) {
        List<UUID> rows = jdbc.queryForList(
            "select project_id from conversation where conversation_id=?", UUID.class, conversationId);
        if (rows.isEmpty()) throw new RepositoryException(ErrorCode.NOT_FOUND, conversationId);
        return rows.getFirst();
    }

    private ConversationRepository.Conversation row(UUID conversationId) {
        return conversations.findIncludingDeleted(conversationId)
            .orElseThrow(() -> new RepositoryException(ErrorCode.NOT_FOUND, conversationId));
    }
}
