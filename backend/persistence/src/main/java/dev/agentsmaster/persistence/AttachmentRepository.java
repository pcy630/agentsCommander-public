package dev.agentsmaster.persistence;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * Attachment references of one run (V19 {@code attachment}). Only the reference lives here; the bytes are
 * a file the driver reads before launch, so a run row never carries a blob and a deleted run does not
 * silently delete a file another run still points at.
 *
 * <p>Since V30 the row also names the upload it was copied from ({@code upload_id}) and the content facts
 * live on that upload: {@code kind} is never stored twice and {@code sha256} is the digest the upload
 * computed while streaming. A row written by the old path carries no upload; it reads back as
 * {@code kind="file"} with no digest instead of failing, because the history it belongs to is never
 * rewritten.
 */
public final class AttachmentRepository {
    public record Attachment(UUID attachmentId, UUID runId, int ordinal, UUID uploadId, String storageKey,
                             String fileName, String mime, long sizeBytes, String kind, String sha256) {}

    /** Left join: a legacy reference has no upload row, so the defaults describe what is still unknown. */
    private static final String SELECT = """
        select a.attachment_id,a.run_id,a.ordinal,a.upload_id,a.storage_key,a.file_name,a.mime,a.size_bytes,
               coalesce(u.kind,'file') as kind,u.sha256 as sha256
        from attachment a left join attachment_upload u on u.upload_id=a.upload_id""";

    private static final RowMapper<Attachment> ROW = (rs, index) -> new Attachment(
        rs.getObject("attachment_id", UUID.class), rs.getObject("run_id", UUID.class), rs.getInt("ordinal"),
        rs.getObject("upload_id", UUID.class), rs.getString("storage_key"), rs.getString("file_name"),
        rs.getString("mime"), rs.getLong("size_bytes"), rs.getString("kind"), rs.getString("sha256"));

    private final JdbcTemplate jdbc;

    public AttachmentRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** Writes every attachment of a run in one statement set; ordinal is the user-visible order. */
    public void insertAll(UUID runId, List<Attachment> attachments) {
        RequestLimits.id(runId);
        if (attachments == null || attachments.isEmpty()) return;
        jdbc.batchUpdate("""
            insert into attachment(attachment_id,run_id,ordinal,upload_id,storage_key,file_name,mime,size_bytes)
            values (?,?,?,?,?,?,?,?)""",
            attachments.stream().map(attachment -> new Object[] {
                attachment.attachmentId(), runId, attachment.ordinal(), attachment.uploadId(),
                attachment.storageKey(), attachment.fileName(), attachment.mime(),
                attachment.sizeBytes()}).toList());
    }

    public List<Attachment> listByRun(UUID runId) {
        RequestLimits.id(runId);
        return jdbc.query(SELECT + " where a.run_id=? order by a.ordinal", ROW, runId);
    }

    /**
     * The same read for a page of runs, so a message projection renders every turn's files without one
     * query per message. Runs without attachments are absent from the map rather than mapped to an empty
     * list; the caller decides how it renders "none".
     */
    public Map<UUID, List<Attachment>> listByRuns(Collection<UUID> runIds) {
        if (runIds == null) return Map.of();
        var ids = runIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) return Map.of();
        String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
        List<Attachment> rows = jdbc.query(
            SELECT + " where a.run_id in (" + placeholders + ") order by a.run_id, a.ordinal", ROW,
            ids.toArray());
        Map<UUID, List<Attachment>> byRun = new LinkedHashMap<>();
        for (Attachment row : rows) byRun.computeIfAbsent(row.runId(), ignored -> new ArrayList<>()).add(row);
        return byRun;
    }
}
