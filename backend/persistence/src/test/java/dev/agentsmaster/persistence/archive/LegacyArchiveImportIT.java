package dev.agentsmaster.persistence.archive;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.agentsmaster.persistence.archive.LegacyArchiveImporter.ImportRefused;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@link LegacyArchiveImporter} against the real V23 schema and a real bundle directory.
 *
 * <p>What only a database can prove, and therefore what these cases are about:
 *
 * <ul>
 *   <li>the whole bundle lands in one transaction -- a refused import leaves zero archive rows,
 *   <li>the same bundle imported twice is one import, not two (content-addressed {@code source_export_id}),
 *   <li>the closed archive vocabulary is enforced while the legacy literal survives in {@code *_raw},
 *   <li>a body is actually readable afterwards, including non-ASCII text, which is where a byte/char
 *       confusion in {@code body_bytes} would surface.
 * </ul>
 */
class LegacyArchiveImportIT {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final UUID PROJECT = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID CONVERSATION = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID RUN_DONE = UUID.fromString("33333333-3333-3333-3333-333333333333");
    private static final UUID RUN_LIVE = UUID.fromString("44444444-4444-4444-4444-444444444444");
    private static final UUID MESSAGE_USER = UUID.fromString("55555555-5555-5555-5555-555555555555");
    private static final UUID MESSAGE_AGENT = UUID.fromString("66666666-6666-6666-6666-666666666666");
    private static final UUID DECISION = UUID.fromString("77777777-7777-7777-7777-777777777777");
    private static final UUID ATTACHMENT = UUID.fromString("88888888-8888-8888-8888-888888888888");
    private static final UUID ATTACHMENT_OTHER = UUID.fromString("99999999-9999-9999-9999-999999999999");
    private static final String EXPORT_ID = "a".repeat(64);

    private static String url;
    private static String user;
    private static String password;
    private static JdbcTemplate admin;
    private static JdbcTemplate jdbc;
    private static String schema;
    private static DriverManagerDataSource source;

    private ArchiveRepository archive;
    private LegacyArchiveImporter importer;

    @TempDir Path root;

    @BeforeAll
    static void database() {
        url = required("AGENTSMASTER_TEST_JDBC_URL");
        user = required("AGENTSMASTER_TEST_JDBC_USER");
        password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        schema = "archive_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + schema);
        source = new DriverManagerDataSource(
            url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema, user, password);
        jdbc = new JdbcTemplate(source);
        Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
    }

    @AfterAll
    static void drop() {
        if (admin != null && schema != null) admin.execute("drop schema if exists " + schema + " cascade");
    }

    @BeforeEach
    void cleanArchive() {
        for (String table : List.of("archive_attachment", "archive_decision", "archive_message", "archive_run",
            "archive_conversation", "archive_project", "archive_import"))
            jdbc.update("delete from " + table);
        importer = new LegacyArchiveImporter(source);
        archive = new ArchiveRepository(jdbc);
    }

    @Test void oneBundleLandsCompletelyAndItsBodiesAreReadable() throws IOException {
        var report = importer.importBundle(bundle("bundle-1", EXPORT_ID, counts(1, 1, 2, 2, 1, 1)));

        assertFalse(report.alreadyImported());
        assertEquals(1, archive.importCount());
        assertEquals(1, report.counts().get("projects"));
        assertEquals(2, report.counts().get("runs"));
        assertEquals(2, report.counts().get("messages"));

        var project = archive.project(PROJECT).orElseThrow();
        assertEquals("demo", project.name());
        assertEquals("FILES_PRESENT", project.copyState());
        assertEquals("ready", project.copyStateRaw());
        assertEquals(42, project.files());
        assertEquals(1, project.symlinks());
        assertEquals("f".repeat(40), project.gitHead());

        var conversation = archive.conversation(CONVERSATION).orElseThrow();
        assertEquals("重命名归档的会话", conversation.title());
        assertEquals("codex-0.162.1", conversation.agentId());
        assertEquals(2, conversation.runCount(), "the importer counts runs, the bundle does not claim them");

        // A settled legacy task keeps its outcome; a live one has no outcome and must not invent one.
        var runs = archive.runs(CONVERSATION);
        assertEquals(List.of("COMPLETED", "UNKNOWN"), runs.stream().map(ArchiveRepository.Run::result).toList());
        assertEquals(List.of("succeeded", "running"), runs.stream().map(ArchiveRepository.Run::resultRaw).toList());
        assertTrue(report.unmapped().stream().anyMatch(entry -> entry.contains("result=UNKNOWN raw=running")));

        // The body, not just the row: a reader can open what was said, Chinese included.
        var messages = archive.messages(RUN_DONE);
        assertEquals(2, messages.size());
        assertEquals("USER", messages.getFirst().role());
        assertEquals("请把「旧仓库」里的 README 改写成中文说明", messages.getFirst().body());
        assertEquals("AGENT", messages.get(1).role());
        assertEquals("已改写 README，并保留原有的一级标题。", messages.get(1).body());
        assertEquals("COMPLETE", messages.get(1).completeness());
        assertEquals("已改写 README，并保留原有的一级标题。".getBytes(StandardCharsets.UTF_8).length,
            jdbc.queryForObject("select body_bytes from archive_message where message_id=?", Integer.class,
                MESSAGE_AGENT));
    }

    @Test void theSameBundleImportedTwiceIsOneImport() throws IOException {
        var first = importer.importBundle(bundle("bundle-1", EXPORT_ID, counts(1, 1, 2, 2, 1, 1)));
        var second = importer.importBundle(bundle("bundle-1", EXPORT_ID, counts(1, 1, 2, 2, 1, 1)));

        assertTrue(second.alreadyImported());
        assertEquals(first.importId(), second.importId());
        assertEquals(1, archive.importCount());
        assertEquals(2, jdbc.queryForObject("select count(*) from archive_run", Integer.class));
    }

    @Test void aCountThatDoesNotMatchTheBundleRefusesTheWholeImport() throws IOException {
        // The manifest claims three runs; the bundle carries two. Nothing may land.
        var refusal = assertThrows(ImportRefused.class,
            () -> importer.importBundle(bundle("bundle-1", EXPORT_ID, counts(1, 1, 3, 2, 1, 1))));

        assertTrue(refusal.getMessage().contains("bundle_counts_mismatch"), refusal.getMessage());
        assertEquals(0, archive.importCount());
        assertEquals(0, jdbc.queryForObject("select count(*) from archive_project", Integer.class));
    }

    @Test void aBundleWithoutAnEntityFileIsRefused() throws IOException {
        Path bundle = bundle("bundle-1", EXPORT_ID, counts(1, 1, 2, 2, 1, 1));
        Files.delete(bundle.resolve("history").resolve("decisions.ndjson"));

        var refusal = assertThrows(ImportRefused.class, () -> importer.importBundle(bundle));

        assertTrue(refusal.getMessage().contains("bundle_entity_missing decisions"), refusal.getMessage());
        assertEquals(0, archive.importCount());
    }

    @Test void anUnknownFormatIsRefusedBeforeAnyWrite() throws IOException {
        Path bundle = bundle("bundle-1", EXPORT_ID, counts(1, 1, 2, 2, 1, 1));
        Files.writeString(bundle.resolve("manifest.json"), manifest(2, EXPORT_ID, counts(1, 1, 2, 2, 1, 1)),
            StandardCharsets.UTF_8);

        var refusal = assertThrows(ImportRefused.class, () -> importer.importBundle(bundle));

        assertTrue(refusal.getMessage().contains("bundle_format_unsupported"), refusal.getMessage());
        assertEquals(0, archive.importCount());
    }

    @Test void aDecisionIsAnsweredWhenItsAnswerExistsEvenIfTheStatusSaysOtherwise() throws IOException {
        importer.importBundle(bundle("bundle-1", EXPORT_ID, counts(1, 1, 2, 2, 1, 1)));

        var decision = archive.decisions(RUN_DONE).getFirst();
        assertEquals("ANSWERED", decision.state());
        assertEquals("pending", decision.stateRaw(), "the raw status still says what the old row said");
        assertEquals("approve", decision.answer().path("optionId").asString());
        assertEquals("Allow the write?", decision.question());
        assertEquals(1, decision.options().size());
    }

    @Test void anAttachmentKeepsItsReferenceWithoutClaimingItsBytes() throws IOException {
        importer.importBundle(bundle("bundle-1", EXPORT_ID, counts(1, 1, 2, 2, 1, 1)));

        var attachment = archive.attachments(RUN_DONE).getFirst();
        assertEquals("artifacts/2026/10/read me.txt", attachment.storageKey());
        assertEquals("read me.txt", attachment.fileName());
        assertFalse(attachment.available(), "artifact bytes are not in the bundle, and the row says so");
    }

    /**
     * One legacy artifact handed to two runs is two references, not two artifacts. Before V27 the
     * single-column primary key refused the second row and rolled the whole bundled history back.
     */
    @Test void sharedArtifactAcrossRunsImportsAtomically() throws IOException {
        var report = importer.importBundle(bundle("bundle-shared", "c".repeat(64), counts(1, 1, 2, 2, 1, 2),
            attachmentRow(ATTACHMENT, RUN_DONE, 1, "artifacts/2026/10/shared.txt", false),
            attachmentRow(ATTACHMENT, RUN_LIVE, 1, "artifacts/2026/10/shared.txt", false)));

        assertEquals(2, report.counts().get("attachments"), "the bundle carries two references");
        assertEquals(List.of(ATTACHMENT),
            archive.attachments(RUN_DONE).stream().map(ArchiveRepository.Attachment::attachmentId).toList());
        assertEquals(List.of(ATTACHMENT),
            archive.attachments(RUN_LIVE).stream().map(ArchiveRepository.Attachment::attachmentId).toList(),
            "the same artifact is readable from both runs");
        assertEquals(2, jdbc.queryForObject("select count(*) from archive_attachment", Integer.class));
        assertEquals(1, jdbc.queryForObject("select count(distinct attachment_id) from archive_attachment",
            Integer.class), "two references, one artifact: references exceed artifacts by exactly one");
    }

    @Test void duplicateArtifactWithinRunRollsBackBundle() throws IOException {
        var refusal = assertThrows(ImportRefused.class, () -> importer.importBundle(
            bundle("bundle-duplicate", "d".repeat(64), counts(1, 1, 2, 2, 1, 2),
                attachmentRow(ATTACHMENT, RUN_DONE, 1, "artifacts/shared.txt", false),
                attachmentRow(ATTACHMENT, RUN_DONE, 2, "artifacts/shared.txt", false))));

        assertTrue(refusal.getMessage().contains("bundle_attachment_reference_duplicated"), refusal.getMessage());
        assertEquals(0, archive.importCount(), "a refused bundle leaves no archive_import");
        assertEquals(0, jdbc.queryForObject("select count(*) from archive_project", Integer.class));
        assertEquals(0, jdbc.queryForObject("select count(*) from archive_attachment", Integer.class));
    }

    @Test void duplicateOrdinalWithinRunRollsBackBundle() throws IOException {
        var refusal = assertThrows(ImportRefused.class, () -> importer.importBundle(
            bundle("bundle-ordinal", "f".repeat(64), counts(1, 1, 2, 2, 1, 2),
                attachmentRow(ATTACHMENT, RUN_DONE, 1, "artifacts/a.txt", false),
                attachmentRow(ATTACHMENT_OTHER, RUN_DONE, 1, "artifacts/b.txt", false))));

        assertTrue(refusal.getMessage().contains("bundle_attachment_ordinal_duplicated"), refusal.getMessage());
        assertEquals(0, archive.importCount(), "a refused bundle leaves no archive_import");
        assertEquals(0, jdbc.queryForObject("select count(*) from archive_attachment", Integer.class));
    }

    /**
     * The migration is compatible with data already imported at V23: only the primary key changes, so
     * every existing attachment id, run id and storage key survives, and the old bundle stays idempotent.
     */
    @Test void schema23ArchiveSurvivesMigrationWithIdentitiesUnchanged() throws IOException {
        var temporary = temporarySchema("archive23");
        try {
            migrate(temporary.source(), temporary.name(), "23");
            assertEquals(23, schemaVersion(temporary.jdbc(), temporary.name()));

            var oldImporter = new LegacyArchiveImporter(temporary.source());
            Path bundle = bundle("bundle-v23", "e".repeat(64), counts(1, 1, 2, 2, 1, 1));
            assertFalse(oldImporter.importBundle(bundle).alreadyImported());
            var identities = attachmentIdentities(temporary.jdbc());
            assertEquals(1, identities.size());

            migrate(temporary.source(), temporary.name(), null);

            assertEquals(59, schemaVersion(temporary.jdbc(), temporary.name()),
                "V59 must be the current schema head");
            assertEquals(List.of("run_id", "attachment_id"),
                primaryKeyColumns(temporary.jdbc(), temporary.name()),
                "the attachment identity is the (run_id, attachment_id) reference");
            assertEquals(identities, attachmentIdentities(temporary.jdbc()),
                "migration must not rewrite ids, runs, ordinals or storage keys");

            var again = oldImporter.importBundle(bundle);
            assertTrue(again.alreadyImported(), "an old single-reference bundle stays idempotent after V27");
            assertEquals(1, new ArchiveRepository(temporary.jdbc()).importCount());
            assertEquals(1, temporary.jdbc().queryForObject("select count(*) from archive_attachment",
                Integer.class));
        } finally {
            admin.execute("drop schema if exists " + temporary.name() + " cascade");
        }
    }

    @Test void theLegacyVocabulariesMapWithoutLosingTheLiteral() {
        assertEquals("COMPLETED", LegacyArchiveImporter.runResult("succeeded"));
        assertEquals("FAILED", LegacyArchiveImporter.runResult("failed"));
        assertEquals("CANCELLED", LegacyArchiveImporter.runResult("cancelled"));
        assertEquals("INTERRUPTED", LegacyArchiveImporter.runResult("interrupted"));
        assertEquals("UNKNOWN", LegacyArchiveImporter.runResult("waiting_user"));
        assertEquals("UNKNOWN", LegacyArchiveImporter.runResult("reconciling"));
        assertEquals("UNKNOWN", LegacyArchiveImporter.runResult("some-future-state"));
        assertEquals("UNKNOWN", LegacyArchiveImporter.runResult(null));

        assertEquals("ANSWERED", LegacyArchiveImporter.decisionState("responded"));
        assertEquals("PENDING", LegacyArchiveImporter.decisionState("response_queued"));
        assertEquals("EXPIRED", LegacyArchiveImporter.decisionState("stale"));
        assertEquals("UNSUPPORTED", LegacyArchiveImporter.decisionState("unsupported"));
        assertEquals("UNKNOWN", LegacyArchiveImporter.decisionState("brand-new"));

        assertEquals("COMPLETE", LegacyArchiveImporter.messageCompleteness("COMPLETE"));
        assertEquals("GAP", LegacyArchiveImporter.messageCompleteness("GAP"));
        assertEquals("TOO_LARGE", LegacyArchiveImporter.messageCompleteness("TOO_LARGE"));
        assertEquals("INCOMPLETE", LegacyArchiveImporter.messageCompleteness("AWAITING_SETTLEMENT"));
        assertEquals("UNKNOWN", LegacyArchiveImporter.messageCompleteness("VENDOR_SPECIFIC"));
    }

    // ------------------------------------------------------------------------------------------
    // Bundle fixture
    // ------------------------------------------------------------------------------------------

    private static String counts(int projects, int conversations, int runs, int messages, int decisions,
                                 int attachments) {
        return "{\"projects\":" + projects + ",\"conversations\":" + conversations + ",\"runs\":" + runs
            + ",\"messages\":" + messages + ",\"decisions\":" + decisions + ",\"attachments\":" + attachments
            + ",\"copies_present\":1,\"copies_missing\":0}";
    }

    private static String manifest(int format, String exportId, String counts) {
        return "{\"format\":" + format + ",\"exportId\":\"" + exportId + "\",\"source\":\"postgresql://demo\","
            + "\"exportedAt\":\"2026-10-21T10:00:00Z\",\"counts\":" + counts + "}";
    }

    private Path bundle(String name, String exportId, String counts) throws IOException {
        return bundle(name, exportId, counts,
            attachmentRow(ATTACHMENT, RUN_DONE, 1, "artifacts/2026/10/read me.txt", false));
    }

    private Path bundle(String name, String exportId, String counts, ObjectNode... attachments)
        throws IOException {
        Path bundle = root.resolve(name);
        Files.createDirectories(bundle.resolve("history"));
        Files.writeString(bundle.resolve("manifest.json"), manifest(1, exportId, counts), StandardCharsets.UTF_8);

        write(bundle, "projects", object()
            .put("project_id", PROJECT.toString()).put("name", "demo")
            .put("registered_path", "/srv/legacy/demo").put("status", "ready")
            .put("created_at", "2026-09-01T08:00:00Z").put("directory", PROJECT.toString())
            .put("files", 42).put("symlinks", 1).put("git_head", "f".repeat(40))
            .put("git_status_sha256", "e".repeat(64)));
        write(bundle, "conversations", object()
            .put("conversation_id", CONVERSATION.toString()).put("project_id", PROJECT.toString())
            .put("title", "重命名归档的会话").put("agent_id", "codex-0.162.1").put("model", "gpt-5-codex")
            .put("native_session_ref", "legacy-native-1").put("created_at", "2026-09-01T08:05:00Z")
            .put("last_used_at", "2026-09-02T09:00:00Z"));
        write(bundle, "runs",
            object().put("run_id", RUN_DONE.toString()).put("conversation_id", CONVERSATION.toString())
                .put("ordinal", 1).put("user_text", "请把「旧仓库」里的 README 改写成中文说明")
                .put("state", "succeeded").put("may_write", true).put("created_at", "2026-09-01T08:06:00Z"),
            object().put("run_id", RUN_LIVE.toString()).put("conversation_id", CONVERSATION.toString())
                .put("ordinal", 2).put("user_text", "再补一段安装说明")
                .put("state", "running").put("may_write", true).put("created_at", "2026-09-02T09:00:00Z"));
        write(bundle, "messages",
            object().put("message_id", MESSAGE_USER.toString()).put("run_id", RUN_DONE.toString())
                .put("ordinal", 0).put("role", "USER").put("stream", (String) null)
                .put("body", "请把「旧仓库」里的 README 改写成中文说明").put("status", (String) null)
                .put("source_ref", "task.text"),
            object().put("message_id", MESSAGE_AGENT.toString()).put("run_id", RUN_DONE.toString())
                .put("ordinal", 1).put("role", "AGENT").put("stream", "stdout")
                .put("body", "已改写 README，并保留原有的一级标题。").put("status", "COMPLETE")
                .put("source_ref", "msg-1"));
        var options = JSON.createArrayNode();
        options.add(object().put("optionId", "approve").put("label", "Approve"));
        var answer = object().put("optionId", "approve");
        var payload = object().put("question", "Allow the write?");
        var decision = object()
            .put("decision_id", DECISION.toString()).put("run_id", RUN_DONE.toString())
            .put("kind", "item/commandExecution/requestApproval").put("question", "Allow the write?")
            .put("status", "pending").put("requested_at", "2026-09-01T08:07:00Z");
        decision.set("options", options);
        decision.set("answer", answer);
        decision.set("payload", payload);
        write(bundle, "decisions", decision);
        write(bundle, "attachments", attachments);
        return bundle;
    }

    private static ObjectNode attachmentRow(UUID attachmentId, UUID runId, int ordinal, String storageKey,
                                            boolean available) {
        return object()
            .put("attachment_id", attachmentId.toString()).put("run_id", runId.toString())
            .put("ordinal", ordinal).put("storage_key", storageKey)
            .put("file_name", storageKey.substring(storageKey.lastIndexOf('/') + 1))
            .put("mime", "text/plain").put("size_bytes", 12).put("available", available);
    }

    private record TemporarySchema(String name, DriverManagerDataSource source, JdbcTemplate jdbc) {}

    /** A throw-away schema that can be migrated to a historical target and then forwards. */
    private static TemporarySchema temporarySchema(String prefix) {
        String name = prefix + "_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + name);
        var dataSource = new DriverManagerDataSource(
            url + (url.contains("?") ? "&" : "?") + "currentSchema=" + name, user, password);
        return new TemporarySchema(name, dataSource, new JdbcTemplate(dataSource));
    }

    private static void migrate(DriverManagerDataSource dataSource, String schema, String target) {
        var configuration = Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema);
        if (target != null) configuration = configuration.target(MigrationVersion.fromVersion(target));
        configuration.load().migrate();
    }

    private static int schemaVersion(JdbcTemplate jdbc, String schema) {
        Integer version = jdbc.queryForObject("select max(cast(version as integer)) from \"" + schema
            + "\".flyway_schema_history where success and version is not null", Integer.class);
        return version == null ? 0 : version;
    }

    private static List<String> attachmentIdentities(JdbcTemplate jdbc) {
        return jdbc.queryForList("""
            select run_id::text || '/' || attachment_id::text || '/' || ordinal || '/' || storage_key
            from archive_attachment order by run_id, ordinal""", String.class);
    }

    private static List<String> primaryKeyColumns(JdbcTemplate jdbc, String schema) {
        return jdbc.queryForList("""
            select a.attname
            from pg_constraint c
            join unnest(c.conkey) with ordinality as key(attnum, position) on true
            join pg_attribute a on a.attrelid = c.conrelid and a.attnum = key.attnum
            where c.conrelid = ?::regclass and c.contype = 'p'
            order by key.position""", String.class, schema + ".archive_attachment");
    }

    private static void write(Path bundle, String entity, ObjectNode... rows) throws IOException {
        StringBuilder text = new StringBuilder();
        for (ObjectNode row : rows) text.append(row.toString()).append('\n');
        Files.writeString(bundle.resolve("history").resolve(entity + ".ndjson"), text.toString(),
            StandardCharsets.UTF_8);
    }

    private static ObjectNode object() {
        return JSON.createObjectNode();
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException(name + " is not set");
        return value;
    }
}
