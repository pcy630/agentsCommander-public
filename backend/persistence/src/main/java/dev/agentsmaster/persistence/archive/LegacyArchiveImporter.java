package dev.agentsmaster.persistence.archive;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Imports one offline legacy bundle into the {@code archive_*} tables (SOP T3.1).
 *
 * <p>The archive is evidence, not state: this class writes rows and never schedules, resumes or hands
 * anything to a driver. Three properties are the whole contract:
 *
 * <ul>
 *   <li><b>One transaction.</b> A bundle either lands completely or not at all, so a refused import never
 *       leaves a half-readable history behind.
 *   <li><b>One import per bundle.</b> {@code source_export_id} is content-addressed by the exporter; a
 *       second import of the same bundle is a no-op that reports the import which already exists (I4).
 *   <li><b>A mapped column keeps its raw value.</b> The archive vocabulary is closed, the legacy one was
 *       not: an unmappable state becomes {@code UNKNOWN}, the literal is stored beside it, and the report
 *       names it so the rehearsal can show what did not fit.
 * </ul>
 *
 * <p>Everything the importer needs is in the bundle. It never reads the legacy tables and never touches
 * the old directories, which is what makes it usable after the old platform is gone.
 */
public final class LegacyArchiveImporter {

    /** Bundle format this importer understands. A different number is a different tool. */
    public static final int SUPPORTED_FORMAT = 1;

    private static final List<String> ENTITIES =
        List.of("projects", "conversations", "runs", "messages", "decisions", "attachments");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** What an import did: counts are the rows actually written, not what the manifest claimed. */
    public record Report(UUID importId, String sourceExportId, boolean alreadyImported,
                         Map<String, Integer> counts, List<String> unmapped) {}

    private final DataSource source;

    public LegacyArchiveImporter(DataSource source) {
        this.source = source;
    }

    public Report importBundle(Path bundle) {
        JsonNode manifest = readManifest(bundle);
        String exportId = requireText(manifest, "exportId");
        if (!exportId.matches("[0-9a-f]{64}")) throw new ImportRefused("bundle_export_id_invalid");
        int format = manifest.path("format").asInt(-1);
        if (format != SUPPORTED_FORMAT)
            throw new ImportRefused("bundle_format_unsupported expected=" + SUPPORTED_FORMAT + " actual=" + format);
        String described = manifest.path("source").asString("");
        String description = described.isBlank() ? "bundle without a source description" : described;
        Map<String, Integer> declared = declaredCounts(manifest);

        try (Connection connection = source.getConnection()) {
            connection.setAutoCommit(false);
            try {
                Report existing = existingImport(connection, exportId);
                if (existing != null) {
                    connection.rollback();
                    return existing;
                }
                Report report = write(connection, bundle, exportId, description, manifest, declared);
                connection.commit();
                return report;
            } catch (RuntimeException | SQLException failure) {
                connection.rollback();
                throw failure;
            }
        } catch (SQLException failure) {
            throw new ImportRefused("import_failed " + failure.getMessage());
        }
    }

    private Report write(Connection connection, Path bundle, String exportId, String description,
                         JsonNode manifest, Map<String, Integer> declared) throws SQLException {
        UUID importId = UUID.randomUUID();
        List<String> unmapped = new ArrayList<>();
        Map<String, Integer> counts = new LinkedHashMap<>();

        insertImport(connection, importId, exportId, description, instant(manifest.path("exportedAt").asString("")));
        counts.put("projects", readEntities(bundle, "projects", row -> insertProject(connection, importId, row)));
        counts.put("conversations", readEntities(bundle, "conversations",
            row -> insertConversation(connection, importId, row)));
        counts.put("runs", readEntities(bundle, "runs", row -> insertRun(connection, importId, row, unmapped)));
        counts.put("messages", readEntities(bundle, "messages", row -> insertMessage(connection, row)));
        counts.put("decisions", readEntities(bundle, "decisions", row -> insertDecision(connection, row, unmapped)));
        // A reference is (run_id, attachment_id): one artifact may appear under several runs, but never
        // twice under the same run, and a run's ordinals are its own.
        Set<String> references = new HashSet<>();
        Set<String> positions = new HashSet<>();
        counts.put("attachments", readEntities(bundle, "attachments",
            row -> insertAttachment(connection, row, references, positions)));
        updateRunCounts(connection);

        for (Map.Entry<String, Integer> entry : declared.entrySet()) {
            int actual = counts.getOrDefault(entry.getKey(), -1);
            if (actual != entry.getValue())
                throw new ImportRefused("bundle_counts_mismatch " + entry.getKey()
                    + " manifest=" + entry.getValue() + " bundle=" + actual);
        }
        ensureRunCountsMatch(connection);

        updateCounts(connection, importId, counts, unmapped);
        return new Report(importId, exportId, false, counts, List.copyOf(unmapped));
    }

    // ------------------------------------------------------------------------------------------
    // Rows in foreign-key order: import -> project -> conversation -> run -> message/decision/attachment
    // ------------------------------------------------------------------------------------------

    private void insertImport(Connection connection, UUID importId, String exportId, String description,
                              Instant exportedAt) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
            insert into archive_import(import_id,source_export_id,source_description,bundle_format,exported_at)
            values (?,?,?,?,?)""")) {
            statement.setObject(1, importId);
            statement.setString(2, exportId);
            statement.setString(3, description);
            statement.setInt(4, SUPPORTED_FORMAT);
            statement.setTimestamp(5, exportedAt == null ? null : Timestamp.from(exportedAt));
            statement.executeUpdate();
        }
    }

    private void insertProject(Connection connection, UUID importId, JsonNode row) throws SQLException {
        String directory = text(row, "directory");
        String copyState = directory == null || directory.isBlank() ? "FILES_MISSING" : "FILES_PRESENT";
        try (PreparedStatement statement = connection.prepareStatement("""
            insert into archive_project(project_id,import_id,name,registered_path,copy_state,copy_state_raw,
                directory_name,file_count,symlink_count,git_head,git_status_sha256)
            values (?,?,?,?,?,?,?,?,?,?,?)""")) {
            statement.setObject(1, uuid(row, "project_id"));
            statement.setObject(2, importId);
            statement.setString(3, requireText(row, "name"));
            statement.setString(4, text(row, "registered_path"));
            statement.setString(5, copyState);
            statement.setString(6, text(row, "status"));
            statement.setString(7, directory);
            statement.setInt(8, row.path("files").asInt(0));
            statement.setInt(9, row.path("symlinks").asInt(0));
            statement.setString(10, text(row, "git_head"));
            statement.setString(11, text(row, "git_status_sha256"));
            statement.executeUpdate();
        }
    }

    private void insertConversation(Connection connection, UUID importId, JsonNode row) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
            insert into archive_conversation(conversation_id,import_id,project_id,title,agent_id,model,
                native_session_ref,created_at,last_used_at,run_count)
            values (?,?,?,?,?,?,?,?,?,0)""")) {
            statement.setObject(1, uuid(row, "conversation_id"));
            statement.setObject(2, importId);
            statement.setObject(3, uuid(row, "project_id"));
            statement.setString(4, requireText(row, "title"));
            statement.setString(5, text(row, "agent_id"));
            statement.setString(6, text(row, "model"));
            statement.setString(7, text(row, "native_session_ref"));
            statement.setTimestamp(8, timestamp(row, "created_at"));
            statement.setTimestamp(9, timestamp(row, "last_used_at"));
            statement.executeUpdate();
        }
    }

    private void insertRun(Connection connection, UUID importId, JsonNode row, List<String> unmapped)
        throws SQLException {
        String raw = text(row, "state");
        String result = runResult(raw);
        try (PreparedStatement statement = connection.prepareStatement("""
            insert into archive_run(run_id,import_id,conversation_id,ordinal,user_text,result,result_raw,
                may_write,created_at)
            values (?,?,?,?,?,?,?,?,?)""")) {
            statement.setObject(1, uuid(row, "run_id"));
            statement.setObject(2, importId);
            statement.setObject(3, uuid(row, "conversation_id"));
            statement.setInt(4, row.path("ordinal").asInt(0));
            statement.setString(5, requireText(row, "user_text"));
            statement.setString(6, result);
            statement.setString(7, raw == null ? "unknown" : raw);
            statement.setBoolean(8, row.path("may_write").asBoolean(true));
            statement.setTimestamp(9, timestamp(row, "created_at"));
            statement.executeUpdate();
        }
        if ("UNKNOWN".equals(result)) unmapped.add("run " + text(row, "run_id") + " result=UNKNOWN raw=" + raw);
    }

    private void insertMessage(Connection connection, JsonNode row) throws SQLException {
        String role = requireText(row, "role");
        String body = requireText(row, "body");
        String rawStatus = text(row, "status");
        String completeness = "USER".equals(role) ? "COMPLETE" : messageCompleteness(rawStatus);
        try (PreparedStatement statement = connection.prepareStatement("""
            insert into archive_message(message_id,run_id,ordinal,role,stream,body,body_bytes,completeness,
                completeness_raw,source_ref)
            values (?,?,?,?,?,?,?,?,?,?)""")) {
            statement.setObject(1, uuid(row, "message_id"));
            statement.setObject(2, uuid(row, "run_id"));
            statement.setInt(3, row.path("ordinal").asInt(0));
            statement.setString(4, role);
            statement.setString(5, text(row, "stream"));
            statement.setString(6, body);
            statement.setInt(7, body.getBytes(StandardCharsets.UTF_8).length);
            statement.setString(8, completeness);
            statement.setString(9, rawStatus);
            statement.setString(10, text(row, "source_ref"));
            statement.executeUpdate();
        }
    }

    private void insertDecision(Connection connection, JsonNode row, List<String> unmapped) throws SQLException {
        String raw = text(row, "status");
        JsonNode answer = row.get("answer");
        boolean answered = answer != null && !answer.isNull();
        // The answer column wins over the status: the database enforces that the two agree.
        String state = answered ? "ANSWERED" : decisionState(raw);
        try (PreparedStatement statement = connection.prepareStatement("""
            insert into archive_decision(decision_id,run_id,kind,question,options,answer,state,state_raw,payload,
                requested_at)
            values (?,?,?,?,?::jsonb,?::jsonb,?,?,?::jsonb,?)""")) {
            statement.setObject(1, uuid(row, "decision_id"));
            statement.setObject(2, uuid(row, "run_id"));
            statement.setString(3, requireText(row, "kind"));
            statement.setString(4, requireText(row, "question"));
            statement.setString(5, jsonOrEmptyArray(row.path("options")));
            statement.setString(6, answered ? json(answer) : null);
            statement.setString(7, state);
            statement.setString(8, raw == null ? "unknown" : raw);
            statement.setString(9, json(row.path("payload")));
            statement.setTimestamp(10, timestamp(row, "requested_at"));
            statement.executeUpdate();
        }
        if ("UNKNOWN".equals(state))
            unmapped.add("decision " + text(row, "decision_id") + " state=UNKNOWN raw=" + raw);
    }

    private void insertAttachment(Connection connection, JsonNode row, Set<String> references, Set<String> positions)
        throws SQLException {
        UUID attachmentId = uuid(row, "attachment_id");
        UUID runId = uuid(row, "run_id");
        int ordinal = row.path("ordinal").asInt(0);
        // Refused before the database has to say it: one transaction, one readable reason, no half bundle.
        if (!references.add(runId + "/" + attachmentId))
            throw new ImportRefused("bundle_attachment_reference_duplicated run=" + runId
                + " attachment=" + attachmentId);
        if (!positions.add(runId + "/" + ordinal))
            throw new ImportRefused("bundle_attachment_ordinal_duplicated run=" + runId + " ordinal=" + ordinal);
        try (PreparedStatement statement = connection.prepareStatement("""
            insert into archive_attachment(attachment_id,run_id,ordinal,storage_key,file_name,mime,size_bytes,
                available)
            values (?,?,?,?,?,?,?,?)""")) {
            statement.setObject(1, attachmentId);
            statement.setObject(2, runId);
            statement.setInt(3, ordinal);
            statement.setString(4, requireText(row, "storage_key"));
            statement.setString(5, text(row, "file_name"));
            statement.setString(6, text(row, "mime"));
            statement.setObject(7, row.path("size_bytes").isNumber() ? row.path("size_bytes").asLong() : null);
            statement.setBoolean(8, row.path("available").asBoolean(false));
            statement.executeUpdate();
        }
    }

    private void updateRunCounts(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
            update archive_conversation c
            set run_count = (select count(*) from archive_run r where r.conversation_id = c.conversation_id)""")) {
            statement.executeUpdate();
        }
    }

    /** A conversation that claims fewer runs than it has rows is a bundle that was edited by hand. */
    private void ensureRunCountsMatch(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
            select count(*) from archive_conversation c where c.run_count <>
                (select count(*) from archive_run r where r.conversation_id = c.conversation_id)""");
             ResultSet result = statement.executeQuery()) {
            result.next();
            int mismatched = result.getInt(1);
            if (mismatched != 0) throw new ImportRefused("archive_run_count_mismatch conversations=" + mismatched);
        }
    }

    // ------------------------------------------------------------------------------------------
    // Vocabulary
    // ------------------------------------------------------------------------------------------

    /** Legacy task state to archive result. Anything without a settled outcome is UNKNOWN, not a guess. */
    static String runResult(String legacyState) {
        if (legacyState == null) return "UNKNOWN";
        return switch (legacyState) {
            case "succeeded" -> "COMPLETED";
            case "failed" -> "FAILED";
            case "cancelled" -> "CANCELLED";
            case "interrupted" -> "INTERRUPTED";
            default -> "UNKNOWN";
        };
    }

    /** Legacy request status to archive state; the answer column wins. */
    static String decisionState(String legacyStatus) {
        if (legacyStatus == null) return "UNKNOWN";
        return switch (legacyStatus) {
            case "responded" -> "ANSWERED";
            case "pending", "response_queued", "dispatching" -> "PENDING";
            case "expired", "stale" -> "EXPIRED";
            case "unsupported" -> "UNSUPPORTED";
            default -> "UNKNOWN";
        };
    }

    /** Legacy message status to archive completeness; independent of how the run ended. */
    static String messageCompleteness(String legacyStatus) {
        if (legacyStatus == null) return "UNKNOWN";
        return switch (legacyStatus) {
            case "COMPLETE" -> "COMPLETE";
            case "GAP" -> "GAP";
            case "TOO_LARGE" -> "TOO_LARGE";
            case "INCOMPLETE", "BUILDING", "AWAITING_SETTLEMENT" -> "INCOMPLETE";
            default -> "UNKNOWN";
        };
    }

    // ------------------------------------------------------------------------------------------
    // Bundle reading
    // ------------------------------------------------------------------------------------------

    private static JsonNode readManifest(Path bundle) {
        Path path = bundle.resolve("manifest.json");
        if (!Files.isRegularFile(path)) throw new ImportRefused("bundle_manifest_missing " + path);
        try {
            return JSON.readTree(Files.readString(path, StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException failure) {
            throw new ImportRefused("bundle_manifest_unreadable " + path);
        }
    }

    private static Map<String, Integer> declaredCounts(JsonNode manifest) {
        Map<String, Integer> declared = new LinkedHashMap<>();
        JsonNode counts = manifest.get("counts");
        if (counts == null || !counts.isObject()) return declared;
        for (String entity : ENTITIES) {
            JsonNode value = counts.get(entity);
            if (value != null && value.isNumber()) declared.put(entity, value.asInt());
        }
        return declared;
    }

    /** Streams one entity file; the consumer writes one row per document. */
    private static int readEntities(Path bundle, String entity, RowConsumer consumer) {
        Path path = bundle.resolve("history").resolve(entity + ".ndjson");
        if (!Files.isRegularFile(path)) throw new ImportRefused("bundle_entity_missing " + entity);
        int rows = 0;
        int number = 0;
        try (BufferedReader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                number++;
                if (line.isBlank()) continue;
                JsonNode row;
                try {
                    row = JSON.readTree(line);
                } catch (RuntimeException failure) {
                    throw new ImportRefused("bundle_entity_row_unreadable " + entity + " line=" + number);
                }
                try {
                    consumer.accept(row);
                } catch (SQLException failure) {
                    throw new ImportRefused("bundle_entity_write_failed " + entity + " line=" + number
                        + " " + failure.getMessage());
                }
                rows++;
            }
        } catch (IOException failure) {
            throw new ImportRefused("bundle_entity_unreadable " + entity);
        }
        return rows;
    }

    @FunctionalInterface
    private interface RowConsumer {
        void accept(JsonNode row) throws SQLException;
    }

    private Report existingImport(Connection connection, String exportId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
            "select import_id,counts from archive_import where source_export_id=?")) {
            statement.setString(1, exportId);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) return null;
                UUID importId = result.getObject(1, UUID.class);
                Map<String, Integer> counts = new LinkedHashMap<>();
                List<String> unmapped = new ArrayList<>();
                JsonNode stored = JSON.readTree(result.getString(2));
                if (stored != null && stored.isObject()) {
                    for (String entity : ENTITIES)
                        if (stored.has(entity)) counts.put(entity, stored.path(entity).asInt(0));
                    JsonNode listed = stored.get("unmapped");
                    if (listed != null && listed.isArray()) listed.forEach(value -> unmapped.add(value.asString("")));
                }
                return new Report(importId, exportId, true, counts, List.copyOf(unmapped));
            }
        }
    }

    private void updateCounts(Connection connection, UUID importId, Map<String, Integer> counts,
                              List<String> unmapped) throws SQLException {
        var payload = JSON.createObjectNode();
        counts.forEach(payload::put);
        var list = payload.putArray("unmapped");
        unmapped.forEach(list::add);
        try (PreparedStatement statement = connection.prepareStatement(
            "update archive_import set counts=?::jsonb where import_id=?")) {
            statement.setString(1, payload.toString());
            statement.setObject(2, importId);
            statement.executeUpdate();
        }
    }

    // ------------------------------------------------------------------------------------------
    // Small conversions
    // ------------------------------------------------------------------------------------------

    private static String json(JsonNode node) {
        return node == null || node.isNull() ? "null" : node.toString();
    }

    private static String jsonOrEmptyArray(JsonNode node) {
        return node == null || node.isNull() ? "[]" : node.toString();
    }

    private static String text(JsonNode row, String field) {
        JsonNode node = row.get(field);
        return node == null || node.isNull() ? null : node.asString(null);
    }

    private static String requireText(JsonNode row, String field) {
        String value = text(row, field);
        if (value == null || value.isBlank()) throw new ImportRefused("bundle_field_missing " + field);
        return value;
    }

    private static UUID uuid(JsonNode row, String field) {
        String value = requireText(row, field);
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException failure) {
            throw new ImportRefused("bundle_field_not_a_uuid " + field + "=" + value);
        }
    }

    private static Instant instant(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return Instant.parse(value);
        } catch (RuntimeException failure) {
            return null;
        }
    }

    private static Timestamp timestamp(JsonNode row, String field) {
        Instant value = instant(text(row, field));
        return value == null ? null : Timestamp.from(value);
    }

    /** An import the operator has to fix, never a stack trace. */
    public static final class ImportRefused extends RuntimeException {
        public ImportRefused(String message) {
            super(message);
        }
    }
}
