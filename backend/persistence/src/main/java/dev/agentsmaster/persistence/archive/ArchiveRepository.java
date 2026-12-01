package dev.agentsmaster.persistence.archive;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Read-only access to the imported legacy history (SOP T3.1).
 *
 * <p>This is the "历史正文可打开" half of the card. It is a repository on purpose, not a controller:
 * P3 is a downgraded phase (no real data to migrate), so the archive is stored and provably readable
 * without inventing a second product surface. Whatever later shows it -- a page, a drawer, an export --
 * reads these four queries and nothing else.
 *
 * <p>Nothing here returns a native session id for reuse: {@code archive_conversation.native_session_ref}
 * is deliberately absent from {@link Conversation}, so a caller cannot accidentally hand an old session
 * to a new driver.
 */
public final class ArchiveRepository {

    public record Project(UUID projectId, String name, String registeredPath, String copyState,
                          String copyStateRaw, String directoryName, int files, int symlinks,
                          String gitHead, Instant importedAt) {}

    public record Conversation(UUID conversationId, UUID projectId, String title, String agentId,
                               String model, int runCount, Instant createdAt, Instant lastUsedAt) {}

    public record Run(UUID runId, UUID conversationId, int ordinal, String userText, String result,
                      String resultRaw, Instant createdAt) {}

    public record Message(UUID messageId, UUID runId, int ordinal, String role, String stream, String body,
                          String completeness, String completenessRaw, String sourceRef) {}

    public record Decision(UUID decisionId, UUID runId, String kind, String question, JsonNode options,
                           JsonNode answer, String state, String stateRaw, Instant requestedAt) {}

    public record Attachment(UUID attachmentId, UUID runId, int ordinal, String storageKey, String fileName,
                             String mime, Long sizeBytes, boolean available) {}

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final RowMapper<Project> PROJECT = (rs, index) -> new Project(
        rs.getObject("project_id", UUID.class), rs.getString("name"), rs.getString("registered_path"),
        rs.getString("copy_state"), rs.getString("copy_state_raw"), rs.getString("directory_name"),
        rs.getInt("file_count"), rs.getInt("symlink_count"), rs.getString("git_head"),
        instant(rs.getTimestamp("imported_at")));

    private static final RowMapper<Conversation> CONVERSATION = (rs, index) -> new Conversation(
        rs.getObject("conversation_id", UUID.class), rs.getObject("project_id", UUID.class),
        rs.getString("title"), rs.getString("agent_id"), rs.getString("model"), rs.getInt("run_count"),
        instant(rs.getTimestamp("created_at")), instant(rs.getTimestamp("last_used_at")));

    private static final RowMapper<Run> RUN = (rs, index) -> new Run(
        rs.getObject("run_id", UUID.class), rs.getObject("conversation_id", UUID.class), rs.getInt("ordinal"),
        rs.getString("user_text"), rs.getString("result"), rs.getString("result_raw"),
        instant(rs.getTimestamp("created_at")));

    private static final RowMapper<Message> MESSAGE = (rs, index) -> new Message(
        rs.getObject("message_id", UUID.class), rs.getObject("run_id", UUID.class), rs.getInt("ordinal"),
        rs.getString("role"), rs.getString("stream"), rs.getString("body"), rs.getString("completeness"),
        rs.getString("completeness_raw"), rs.getString("source_ref"));

    private static final RowMapper<Decision> DECISION = (rs, index) -> new Decision(
        rs.getObject("decision_id", UUID.class), rs.getObject("run_id", UUID.class), rs.getString("kind"),
        rs.getString("question"), JSON.readTree(rs.getString("options")), JSON.readTree(rs.getString("answer")),
        rs.getString("state"), rs.getString("state_raw"), instant(rs.getTimestamp("requested_at")));

    private static final RowMapper<Attachment> ATTACHMENT = (rs, index) -> new Attachment(
        rs.getObject("attachment_id", UUID.class), rs.getObject("run_id", UUID.class), rs.getInt("ordinal"),
        rs.getString("storage_key"), rs.getString("file_name"), rs.getString("mime"),
        rs.getObject("size_bytes", Long.class), rs.getBoolean("available"));

    private final JdbcTemplate jdbc;

    public ArchiveRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Projects in import order, which is the legacy creation order the exporter preserved. */
    public List<Project> projects() {
        return jdbc.query("select * from archive_project order by imported_at, name, project_id", PROJECT);
    }

    public Optional<Project> project(UUID projectId) {
        List<Project> rows = jdbc.query("select * from archive_project where project_id=?", PROJECT, projectId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    public List<Conversation> conversations(UUID projectId) {
        return jdbc.query("""
            select * from archive_conversation where project_id=? order by created_at nulls last, conversation_id""",
            CONVERSATION, projectId);
    }

    public Optional<Conversation> conversation(UUID conversationId) {
        List<Conversation> rows = jdbc.query(
            "select * from archive_conversation where conversation_id=?", CONVERSATION, conversationId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    public List<Run> runs(UUID conversationId) {
        return jdbc.query("select * from archive_run where conversation_id=? order by ordinal",
            RUN, conversationId);
    }

    /** The readable body of an archived conversation: user asks and agent answers in legacy order. */
    public List<Message> messages(UUID runId) {
        return jdbc.query("select * from archive_message where run_id=? order by ordinal", MESSAGE, runId);
    }

    public Optional<Message> message(UUID messageId) {
        List<Message> rows = jdbc.query("select * from archive_message where message_id=?", MESSAGE, messageId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    public List<Decision> decisions(UUID runId) {
        return jdbc.query("select * from archive_decision where run_id=? order by requested_at nulls last",
            DECISION, runId);
    }

    /**
     * The references one run holds, in its own ordinal order. Identity is {@code (runId, attachmentId)}:
     * the same archived artifact can be referenced by another run, and that is a second row, not a copy.
     */
    public List<Attachment> attachments(UUID runId) {
        return jdbc.query("select * from archive_attachment where run_id=? order by ordinal", ATTACHMENT, runId);
    }

    /** Number of imports the archive holds; a rehearsal asserts that re-importing does not grow it. */
    public int importCount() {
        Integer total = jdbc.queryForObject("select count(*) from archive_import", Integer.class);
        return total == null ? 0 : total;
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
