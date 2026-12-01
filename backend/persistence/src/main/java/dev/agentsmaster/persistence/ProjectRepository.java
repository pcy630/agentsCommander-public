package dev.agentsmaster.persistence;

import dev.agentsmaster.adapter_api.ErrorCode;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * One row per real project directory (V19 {@code project}). Single table, no cross-table transaction:
 * a caller that needs "project + first conversation" opens the transaction itself.
 *
 * <p>There is no actor column on purpose: the console is a single account, so a per-row owner would be
 * a permission model nobody asked for.
 */
public final class ProjectRepository {
    /**
     * {@code defaultProviderId}/{@code defaultModelId} are hints for a new conversation, not a freeze.
     * {@code pinnedAt} is null for an unpinned project: a timestamp rather than a boolean so the pinned
     * block has a stable order (the most recently pinned first).
     */
    public record Project(UUID projectId, String name, String canonicalDirectory, String origin,
                          String defaultProviderId, String defaultModelId, Instant pinnedAt) {}

    private static final RowMapper<Project> ROW = (rs, index) -> new Project(
        rs.getObject("project_id", UUID.class), rs.getString("name"), rs.getString("canonical_directory"),
        rs.getString("origin"), rs.getString("default_provider_id"), rs.getString("default_model_id"),
        Jsonb.instant(rs.getTimestamp("pinned_at")));

    private final JdbcTemplate jdbc;

    public ProjectRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** Inserts a new project; a duplicate canonical directory violates {@code project_directory_identity}. */
    public void insert(UUID projectId, String name, String canonicalDirectory, String origin,
                       String defaultProviderId, String defaultModelId) {
        RequestLimits.id(projectId);
        RequestLimits.text(name, 200);
        RequestLimits.text(canonicalDirectory, 4096);
        jdbc.update("""
            insert into project(project_id,name,canonical_directory,origin,default_provider_id,default_model_id)
            values (?,?,?,?,?,?)""",
            projectId, name, canonicalDirectory, blankToNull(origin), blankToNull(defaultProviderId), blankToNull(defaultModelId));
    }

    public Optional<Project> find(UUID projectId) {
        RequestLimits.id(projectId);
        return first("select * from project where project_id=?", projectId);
    }

    /** The one project registered at this real path, if any. Alias paths never match. */
    public Optional<Project> findByDirectory(String canonicalDirectory) {
        RequestLimits.text(canonicalDirectory, 4096);
        return first("select * from project where canonical_directory=?", canonicalDirectory);
    }

    /** Pinned projects first (most recently pinned first), then creation order. */
    public List<Project> list() {
        return jdbc.query("""
            select * from project
            order by (pinned_at is null), pinned_at desc nulls last, created_at, project_id""", ROW);
    }

    /** The project-scoped FIFO number for a new run. A row update serializes concurrent submits. */
    public long allocateAdmissionSeq(UUID projectId) {
        RequestLimits.id(projectId);
        Long seq = jdbc.queryForObject(
            "update project set next_admission_seq=next_admission_seq+1,updated_at=now() where project_id=? returning next_admission_seq-1",
            Long.class, projectId);
        if (seq == null) throw new RepositoryException(ErrorCode.NOT_FOUND);
        return seq;
    }

    /** Changes the two defaults a new conversation inherits; an unknown id is NOT_FOUND. */
    public void setDefaults(UUID projectId, String providerId, String modelId) {
        RequestLimits.id(projectId);
        if (jdbc.update("update project set default_provider_id=?,default_model_id=?,updated_at=now() where project_id=?",
            blankToNull(providerId), blankToNull(modelId), projectId) != 1)
            throw new RepositoryException(ErrorCode.NOT_FOUND);
    }

    /** Pins or unpins a project; the instant is written here so every console reads the same order. */
    public void setPinned(UUID projectId, boolean pinned) {
        RequestLimits.id(projectId);
        if (jdbc.update("update project set pinned_at=case when ? then now() else null end,updated_at=now() "
            + "where project_id=?", pinned, projectId) != 1)
            throw new RepositoryException(ErrorCode.NOT_FOUND);
    }

    /**
     * Deletes the project row. Conversations, their messages, events, decisions and attachments go with it;
     * callers that need the run rows removed first must do so in their own transaction
     * ({@code ProjectDeletionService} owns that order).
     */
    public void delete(UUID projectId) {
        RequestLimits.id(projectId);
        if (jdbc.update("delete from project where project_id=?", projectId) != 1)
            throw new RepositoryException(ErrorCode.NOT_FOUND);
    }

    public void rename(UUID projectId, String name) {
        RequestLimits.id(projectId);
        RequestLimits.text(name, 200);
        if (jdbc.update("update project set name=?,updated_at=now() where project_id=?", name, projectId) != 1)
            throw new RepositoryException(ErrorCode.NOT_FOUND);
    }

    private Optional<Project> first(String sql, Object... arguments) {
        var rows = jdbc.query(sql, ROW, arguments);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    private static String blankToNull(String value) { return value == null || value.isBlank() ? null : value; }
}
