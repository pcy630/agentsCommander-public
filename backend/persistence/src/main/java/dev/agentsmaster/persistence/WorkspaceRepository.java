package dev.agentsmaster.persistence;
import java.util.UUID;
import java.util.List;
import java.util.ArrayDeque;
import java.time.Instant;
import dev.agentsmaster.adapter_api.ErrorCode;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

public final class WorkspaceRepository {
    /** Logical registration plus the derived physical availability; paths are never carried. */
    public record WorkspaceCopy(UUID workspaceCopyId, String name, String status,
                                String physicalStatus, Instant observedAt, String errorCode) {}
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private static final String SELECT = """
        select c.workspace_copy_id,w.name,c.status,a.physical_status,a.observed_at,a.error_code
        from workspace_copies c
        join workspaces w on w.workspace_id=c.workspace_id and w.actor_id=c.actor_id
        left join lateral (
            select av.physical_status,av.observed_at,av.error_code from workspace_availability av
            where av.actor_id=c.actor_id and av.copy_id=c.workspace_copy_id
            order by av.observed_at desc limit 1
        ) a on true
        """;
    private static final RowMapper<WorkspaceCopy> ROW = (rs, index) -> {
        var availability = WorkspaceAvailabilityRepository.derive(rs.getString("physical_status"),
            rs.getTimestamp("observed_at") == null ? null : rs.getTimestamp("observed_at").toInstant(),
            rs.getString("error_code"), Instant.now());
        return new WorkspaceCopy(rs.getObject("workspace_copy_id", UUID.class), rs.getString("name"), rs.getString("status"),
            availability.physicalStatus(), availability.observedAt(), availability.errorCode());
    };
    public WorkspaceRepository(JdbcTemplate jdbc, TransactionTemplate transactions) { this.jdbc = jdbc; this.transactions = transactions; }
    /** Caller must be an authenticated administrator; paths are server POSIX paths, never client working directories. */
    public WorkspaceCopy register(UUID actorId, String key, String name, String path) {
        RequestLimits.id(actorId); RequestLimits.key(key); RequestLimits.text(name, 200);
        String normalized = normalizePath(path);
        String canonical = CommandIdempotency.json(List.of("register-workspace-v1", name, normalized));
        try {
            return transactions.execute(status -> {
                var existing = CommandIdempotency.lockAndFind(jdbc, actorId, "register_workspace", key, CommandIdempotency.hash(canonical));
                // The matching canonical hash verifies the original name/path. Live resource state belongs to GET.
                if (existing != null) return new WorkspaceCopy(existing.workspaceCopyId(), name, "ready", "UNVERIFIED", null, null);
                UUID workspace = UUID.randomUUID(), copy = UUID.randomUUID(), command = UUID.randomUUID();
                jdbc.update("insert into workspaces(workspace_id,actor_id,name) values (?,?,?)", workspace, actorId, name);
                jdbc.update("insert into workspace_copies(workspace_copy_id,workspace_id,actor_id,registered_path) values (?,?,?,?)", copy, workspace, actorId, normalized);
                CommandIdempotency.insert(jdbc, command, actorId, "register_workspace", key, canonical, null, copy);
                // Registration is already applied; it must not be dispatched as a runner command.
                jdbc.update("update commands set status='completed' where command_id=?", command);
                return new WorkspaceCopy(copy, name, "ready", "UNVERIFIED", null, null);
            });
        } catch (DataIntegrityViolationException ex) { throw new RepositoryException(ErrorCode.STATE_CONFLICT); }
    }
    public WorkspaceCopy get(UUID actorId, UUID copyId) {
        RequestLimits.id(actorId); RequestLimits.id(copyId);
        var rows = jdbc.query(SELECT + "where c.actor_id=? and c.workspace_copy_id=?", ROW, actorId, copyId);
        if (rows.isEmpty()) throw new RepositoryException(ErrorCode.NOT_FOUND);
        return rows.getFirst();
    }
    public Page<WorkspaceCopy> list(UUID actorId, String cursor, int limit) {
        RequestLimits.id(actorId); RequestLimits.page(limit);
        UUID last = PageCursor.decode(actorId, "workspaces", cursor);
        var rows = last == null
            ? jdbc.query(SELECT + "where c.actor_id=? order by c.workspace_copy_id limit ?", ROW, actorId, limit + 1)
            : jdbc.query(SELECT + "where c.actor_id=? and c.workspace_copy_id>? order by c.workspace_copy_id limit ?", ROW, actorId, last, limit + 1);
        boolean more = rows.size() > limit;
        var items = more ? rows.subList(0, limit) : rows;
        return new Page<>(items, more ? PageCursor.encode(actorId, "workspaces", items.getLast().workspaceCopyId()) : null);
    }
    private static String normalizePath(String path) {
        RequestLimits.text(path, 4096);
        if (!path.startsWith("/") || path.indexOf('\\') >= 0) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        var components = new ArrayDeque<String>();
        for (String component : path.split("/")) {
            if (component.isEmpty() || component.equals(".")) continue;
            if (component.equals("..")) {
                if (components.isEmpty()) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
                components.removeLast();
            } else components.addLast(component);
        }
        return "/" + String.join("/", components);
    }
}
