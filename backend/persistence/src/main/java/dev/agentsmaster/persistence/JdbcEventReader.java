package dev.agentsmaster.persistence;

import java.util.List;
import java.util.UUID;
import dev.agentsmaster.adapter_api.ErrorCode;
import org.springframework.jdbc.core.*;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

public final class JdbcEventReader implements EventReader {
    static final RowMapper<StoredEvent> ROW = (rs, n) -> new StoredEvent(rs.getLong("seq"), new EventDraft(
        rs.getObject("event_id", UUID.class), rs.getObject("runtime_id", UUID.class), rs.getObject("runtime_epoch", Long.class),
        rs.getObject("session_id", UUID.class), rs.getObject("task_id", UUID.class), rs.getString("type"), rs.getTimestamp("occurred_at").toInstant(),
        rs.getInt("schema_version"), rs.getString("source_type"), JsonMapper.builder().build().readTree(rs.getString("payload"))));
    private final JdbcTemplate jdbc;
    private final TransactionTemplate reads, writes;
    public JdbcEventReader(JdbcTemplate jdbc, PlatformTransactionManager manager) {
        this.jdbc = jdbc; reads = consistentRead(manager); writes = new TransactionTemplate(manager);
    }
    static TransactionTemplate consistentRead(PlatformTransactionManager manager) {
        var tx = new TransactionTemplate(manager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ); tx.setReadOnly(true);
        tx.setTimeout(10); return tx;
    }
    static void authorize(JdbcTemplate jdbc, EventScope scope) {
        if (scope.sessionId() != null && jdbc.queryForObject("select count(*) from sessions where actor_id=? and session_id=?", Integer.class, scope.actorId(), scope.sessionId()) != 1)
            throw new RepositoryException(ErrorCode.NOT_FOUND);
    }
    @Override public List<StoredEvent> readAfter(long cursor, int limit, EventScope scope) {
        if (cursor < 0 || limit < 1 || limit > 100) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        return reads.execute(s -> {
            authorize(jdbc, scope);
            long floor = jdbc.queryForObject("select retained_after from event_clock where singleton=true", Long.class);
            if (cursor < floor) throw new RepositoryException(ErrorCode.CURSOR_EXPIRED);
            return scope.sessionId() == null
                ? jdbc.query("select * from events where actor_id=? and seq>? order by seq limit ?", ROW, scope.actorId(), cursor, limit)
                : jdbc.query("select * from events where actor_id=? and session_id=? and seq>? order by seq limit ?", ROW, scope.actorId(), scope.sessionId(), cursor, limit);
        });
    }
    /** Internal retention operation; never exposed as a client-selected mutation. */
    public void pruneThrough(long cursor) {
        writes.executeWithoutResult(s -> {
            long last = jdbc.queryForObject("select last_seq from event_clock where singleton=true for update", Long.class);
            if (cursor < 0 || cursor > last) throw new IllegalArgumentException("Invalid retention cursor");
            jdbc.update("delete from events where seq<=?", cursor);
            jdbc.update("update event_clock set retained_after=greatest(retained_after,?) where singleton=true", cursor);
        });
    }
}
