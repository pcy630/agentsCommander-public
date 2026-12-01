package dev.agentsmaster.persistence;

import java.util.List;
import java.util.UUID;
import dev.agentsmaster.adapter_api.TaskStateCodec;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

public final class SnapshotRepository {
    public record Snapshot(String snapshotSeq, List<SessionRepository.Session> sessions, List<TaskRepository.Task> tasks, List<PendingRequestRepository.Request> requests) {}
    private final JdbcTemplate jdbc;
    private final TransactionTemplate reads;
    public SnapshotRepository(JdbcTemplate jdbc, PlatformTransactionManager manager) { this.jdbc = jdbc; reads = JdbcEventReader.consistentRead(manager); }
    public Snapshot get(EventScope scope) {
        return reads.execute(s -> {
            JdbcEventReader.authorize(jdbc, scope);
            String cursor = Long.toString(jdbc.queryForObject("select last_seq from event_clock where singleton=true", Long.class));
            String filter = scope.sessionId() == null ? "actor_id=?" : "actor_id=? and session_id=?";
            Object[] args = scope.sessionId() == null ? new Object[]{scope.actorId()} : new Object[]{scope.actorId(), scope.sessionId()};
            var sessions = jdbc.query("select " + SessionRepository.COLUMNS + " from sessions where " + filter + " order by last_used_at desc, created_at desc, session_id", SessionRepository.ROW, args);
            // Tasks are listed in acceptance order, never in identifier order: a task_id is a random uuid,
            // so ordering by it hands the console an arbitrary "last row" as the newest task. The
            // identifier is only a stable tie-break for tasks accepted in the very same instant; it does
            // not claim to describe which of those two really arrived first.
            var tasks = jdbc.query("select task_id,session_id,state,version,runtime_epoch from tasks where " + filter + " order by created_at, task_id", (rs,n) -> new TaskRepository.Task(rs.getObject(1,UUID.class), rs.getObject(2,UUID.class), TaskStateCodec.fromWire(rs.getString(3)), rs.getLong(4), rs.getLong(5)), args);
            return new Snapshot(cursor, List.copyOf(sessions), List.copyOf(tasks), List.copyOf(PendingRequestRepository.owned(jdbc,scope)));
        });
    }
}
