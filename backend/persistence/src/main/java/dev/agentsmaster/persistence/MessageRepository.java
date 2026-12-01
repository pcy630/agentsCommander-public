package dev.agentsmaster.persistence;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * The display timeline of one conversation (V20 {@code message}).
 *
 * <p>Ordinal comes from {@code ConversationRepository#allocateMessageOrdinal}: a user message and a
 * streaming agent reply can be written at the same moment, so the position is taken from a row update
 * rather than from {@code max(ordinal)+1} (which two writers can read at the same value).
 *
 * <p>{@code runRevision} ties an agent message to the event that produced it, so replaying a run cannot
 * duplicate the timeline: the second insert violates {@code message_run_revision}.
 */
public final class MessageRepository {
    public static final String USER = "user", AGENT = "agent", SYSTEM = "system";

    public record Message(UUID messageId, UUID conversationId, UUID runId, String role, String body,
                          long ordinal, Long runRevision, Instant createdAt) {}

    private static final RowMapper<Message> ROW = (rs, index) -> new Message(
        rs.getObject("message_id", UUID.class), rs.getObject("conversation_id", UUID.class),
        rs.getObject("run_id", UUID.class), rs.getString("role"), rs.getString("body"), rs.getLong("ordinal"),
        rs.getObject("run_revision", Long.class), Jsonb.instant(rs.getTimestamp("created_at")));

    private final JdbcTemplate jdbc;

    public MessageRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** Appends one message at an already-allocated timeline position. */
    public void append(UUID messageId, UUID conversationId, UUID runId, String role, String body, long ordinal,
                       Long runRevision) {
        RequestLimits.id(messageId); RequestLimits.id(conversationId);
        if (!USER.equals(role) && !AGENT.equals(role) && !SYSTEM.equals(role))
            throw new RepositoryException(dev.agentsmaster.adapter_api.ErrorCode.INVALID_REQUEST);
        if (ordinal <= 0) throw new RepositoryException(dev.agentsmaster.adapter_api.ErrorCode.INVALID_REQUEST);
        jdbc.update("""
            insert into message(message_id,conversation_id,run_id,role,body,ordinal,run_revision)
            values (?,?,?,?,?,?,?)""",
            messageId, conversationId, runId, role, body, ordinal, runRevision);
    }

    public Optional<Message> find(UUID messageId) {
        RequestLimits.id(messageId);
        var rows = jdbc.query("select * from message where message_id=?", ROW, messageId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    /** Newest first, optionally starting before a known ordinal; a null cursor starts at the tail. */
    public List<Message> page(UUID conversationId, Long beforeOrdinal, int limit) {
        RequestLimits.id(conversationId); RequestLimits.page(limit);
        return beforeOrdinal == null
            ? jdbc.query("select * from message where conversation_id=? order by ordinal desc limit ?",
                ROW, conversationId, limit)
            : jdbc.query("select * from message where conversation_id=? and ordinal<? order by ordinal desc limit ?",
                ROW, conversationId, beforeOrdinal, limit);
    }

    public int count(UUID conversationId) {
        RequestLimits.id(conversationId);
        Integer total = jdbc.queryForObject("select count(*) from message where conversation_id=?", Integer.class, conversationId);
        return total == null ? 0 : total;
    }
}
