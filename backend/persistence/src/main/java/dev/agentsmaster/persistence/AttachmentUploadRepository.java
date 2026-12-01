package dev.agentsmaster.persistence;

import dev.agentsmaster.adapter_api.ErrorCode;
import java.time.Instant;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import java.sql.Timestamp;

/**
 * One row per uploaded file before any run exists (V30 {@code attachment_upload}).
 *
 * <p>An upload is a draft until the admission transaction binds it to a run; the draft sweep only sees
 * unbound rows, so a sent attachment is kept with the conversation and is never collected by
 * {@code expires_at}. {@code storage_key} is a server-generated absolute path: it is read here and by
 * nobody else, and it must never reach an API response, an event or a log line.
 *
 * <p>The state machine is deliberately small. Uploads reserve UPLOADING and publish/flip READY inside
 * one short transaction; no unfinished reservation commits. {@code DELETING} decides who deletes the
 * file, and {@code DELETED} is a tombstone that keeps the idempotency key so a retried upload cannot
 * create a second object under it. {@code status_changed_at} dates the last transition, so a row left
 * DELETING by a process that died can be found by age and finished by the sweep.
 */
public final class AttachmentUploadRepository {
    public static final String UPLOADING = "UPLOADING", READY = "READY", FAILED = "FAILED",
        DELETING = "DELETING", DELETED = "DELETED";

    /** The bytes a draft still holds: a claimed row is counted until its file is actually gone. */
    private static final String HOLDING = "(status in ('UPLOADING','READY','DELETING'))";

    public record Upload(UUID uploadId, UUID conversationId, String actorId, String fileName, String mime,
                         String kind, long sizeBytes, String sha256, String storageKey, String status,
                         String idempotencyKey, UUID boundRunId, Instant createdAt, Instant expiresAt) {}

    private static final RowMapper<Upload> ROW = (rs, index) -> new Upload(
        rs.getObject("upload_id", UUID.class), rs.getObject("conversation_id", UUID.class),
        rs.getString("actor_id"), rs.getString("file_name"), rs.getString("mime"), rs.getString("kind"),
        rs.getLong("size_bytes"), rs.getString("sha256"), rs.getString("storage_key"),
        rs.getString("status"), rs.getString("idempotency_key"),
        rs.getObject("bound_run_id", UUID.class), Jsonb.instant(rs.getTimestamp("created_at")),
        Jsonb.instant(rs.getTimestamp("expires_at")));

    private final JdbcTemplate jdbc;

    public AttachmentUploadRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** Writes one published draft. The file is already on disk, so the row only ever starts at READY. */
    public void insert(Upload upload) {
        insertWithStatus(upload, READY);
    }

    /** Serializes all quota increases, including different actors/processes, until this transaction commits. */
    public void lockDraftQuota() {
        jdbc.query("select pg_advisory_xact_lock(hashtextextended('attachment-draft-quota-v1', 0))", rs -> {});
    }

    public void reserve(Upload upload) {
        insertWithStatus(upload, UPLOADING);
    }

    public void markReady(UUID uploadId) {
        if (jdbc.update("update attachment_upload set status='READY',status_changed_at=now() "
                + "where upload_id=? and status='UPLOADING'", uploadId) != 1)
            throw new RepositoryException(ErrorCode.STATE_CONFLICT);
    }

    /** A failed transaction whose published file could not be removed remains tracked and charged. */
    public void trackCleanup(Upload upload) {
        insertWithStatus(upload, DELETING);
    }

    private void insertWithStatus(Upload upload, String initialStatus) {
        RequestLimits.id(upload.uploadId());
        RequestLimits.id(upload.conversationId());
        RequestLimits.text(upload.actorId(), 200);
        RequestLimits.text(upload.fileName(), 400);
        RequestLimits.text(upload.mime(), 200);
        RequestLimits.text(upload.storageKey(), 4096);
        RequestLimits.key(upload.idempotencyKey());
        jdbc.update("""
            insert into attachment_upload(upload_id,conversation_id,actor_id,file_name,mime,kind,size_bytes,
                sha256,storage_key,status,idempotency_key,bound_run_id,created_at,expires_at)
            values (?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
            upload.uploadId(), upload.conversationId(), upload.actorId(), upload.fileName(), upload.mime(),
            upload.kind(), upload.sizeBytes(), upload.sha256(), upload.storageKey(), initialStatus,
            upload.idempotencyKey(), upload.boundRunId(), Timestamp.from(upload.createdAt()),
            Timestamp.from(upload.expiresAt()));
    }

    public Optional<Upload> find(UUID uploadId) {
        RequestLimits.id(uploadId);
        var rows = jdbc.query("select * from attachment_upload where upload_id=?", ROW, uploadId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    /** The idempotency authority of one conversation: a retried request reads the row it created. */
    public Optional<Upload> findByKey(UUID conversationId, String idempotencyKey) {
        RequestLimits.id(conversationId);
        RequestLimits.key(idempotencyKey);
        var rows = jdbc.query("select * from attachment_upload where conversation_id=? and idempotency_key=?",
            ROW, conversationId, idempotencyKey);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    /**
     * Locks the named uploads for one admission, in id order so two admissions holding overlapping sets
     * take the row locks in the same sequence. Must run inside the caller's transaction.
     */
    public List<Upload> lockByIds(Collection<UUID> uploadIds) {
        if (uploadIds == null) return List.of();
        var ids = uploadIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) return List.of();
        String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
        return jdbc.query("select * from attachment_upload where upload_id in (" + placeholders
            + ") order by upload_id for update", ROW, ids.toArray());
    }

    /**
     * Binds a READY draft to the first run that carries it.
     *
     * <p>Binding is not exclusive (design §5.5): a later message of the same conversation may reference the
     * same upload again and gets its own {@code attachment} row. {@code bound_run_id} records the first
     * run, which is what protects the file from the draft sweep; a second bind therefore succeeds and
     * leaves that first reference untouched.
     *
     * @throws RepositoryException {@code ATTACHMENT_NOT_READY} when the row was deleted or is not READY
     */
    public void bindToRun(UUID uploadId, UUID runId) {
        RequestLimits.id(uploadId);
        RequestLimits.id(runId);
        int rows = jdbc.update("update attachment_upload set bound_run_id=coalesce(bound_run_id,?) "
            + "where upload_id=? and status='READY'", runId, uploadId);
        if (rows != 1) throw new RepositoryException(
            ErrorCode.ATTACHMENT_NOT_READY);
    }

    /**
     * The named uploads, for a read that renders records already bound to a run. It takes no lock: a
     * timeline read must never wait on an admission, and the rows are immutable once written.
     */
    public List<Upload> listByIds(Collection<UUID> uploadIds) {
        if (uploadIds == null) return List.of();
        var ids = uploadIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) return List.of();
        String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
        return jdbc.query("select * from attachment_upload where upload_id in (" + placeholders
            + ") order by upload_id", ROW, ids.toArray());
    }

    /** READY and unbound → DELETING. The winner of this update is the only writer allowed to remove the file. */
    public int claimForDeletion(UUID uploadId) {
        RequestLimits.id(uploadId);
        // The conversation predicate closes the race with a move to the recycle bin: a draft that belongs
        // to a trashed conversation is kept, and the caller holds the same conversation lock before calling.
        return jdbc.update("""
            update attachment_upload u set status='DELETING', status_changed_at=now()
            where u.upload_id=? and u.status='READY' and u.bound_run_id is null
              and exists(select 1 from conversation c where c.conversation_id=u.conversation_id
                  and c.deleted_at is null)""", uploadId);
    }

    public void markDeleted(UUID uploadId) {
        RequestLimits.id(uploadId);
        jdbc.update("update attachment_upload set status='DELETED', status_changed_at=now() "
            + "where upload_id=? and status='DELETING'", uploadId);
    }

    /**
     * Deletions that stopped between the claim and the tombstone: their file may or may not still be
     * there, and only the sweep can finish them. Bound rows are never DELETING, so nothing historical is
     * touched.
     */
    public List<Upload> staleDeleting(Instant olderThan, int limit) {
        if (limit < 1) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        return jdbc.query("select * from attachment_upload "
            + "where status='DELETING' and status_changed_at<? "
            + "order by status_changed_at, upload_id limit ?", ROW, Timestamp.from(olderThan), limit);
    }

    /**
     * The bounded draft sweep: expired and still unbound, oldest first. Bound rows are never included, and
     * a draft of a trashed conversation is kept with that conversation's history (the recycle bin promises
     * uploaded files come back on restore).
     */
    public List<Upload> expiredDrafts(Instant now, int limit) {
        if (limit < 1) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        return jdbc.query("""
            select u.* from attachment_upload u join conversation c on c.conversation_id=u.conversation_id
            where u.status='READY' and u.bound_run_id is null and u.expires_at<=?
              and c.deleted_at is null
            order by u.expires_at, u.upload_id limit ?""", ROW, Timestamp.from(now), limit);
    }

    /**
     * Every stored path of a project's uploads, bound and unbound, read before the rows are removed.
     *
     * <p>The project delete path needs the paths while the rows still exist: {@code conversation} is the
     * foreign key that removes these rows with the project, and a file no row names can never be found
     * again. It must therefore run inside the same transaction as the deletes, before them.
     */
    public List<String> storageKeysOfProject(UUID projectId) {
        RequestLimits.id(projectId);
        return jdbc.queryForList("""
            select u.storage_key from attachment_upload u
            join conversation c on c.conversation_id=u.conversation_id
            where c.project_id=? order by u.upload_id""", String.class, projectId);
    }

    public long unboundBytesForActor(String actorId) {
        RequestLimits.text(actorId, 200);
        Long total = jdbc.queryForObject("select coalesce(sum(size_bytes),0) from attachment_upload "
            + "where actor_id=? and bound_run_id is null and " + HOLDING, Long.class, actorId);
        return total == null ? 0 : total;
    }

    public long unboundCountForActor(String actorId) {
        RequestLimits.text(actorId, 200);
        Long total = jdbc.queryForObject("select count(*) from attachment_upload "
            + "where actor_id=? and bound_run_id is null and " + HOLDING, Long.class, actorId);
        return total == null ? 0 : total;
    }

    public long unboundBytesGlobal() {
        Long total = jdbc.queryForObject("select coalesce(sum(size_bytes),0) from attachment_upload "
            + "where bound_run_id is null and " + HOLDING, Long.class);
        return total == null ? 0 : total;
    }
}
