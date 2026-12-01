package dev.agentsmaster.web;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import dev.agentsmaster.persistence.AttachmentRepository;
import dev.agentsmaster.persistence.AttachmentUploadRepository;
import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.DecisionRepository;
import dev.agentsmaster.persistence.MessageRepository;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.ProviderCatalogRepository;
import dev.agentsmaster.persistence.RunEventRepository;
import dev.agentsmaster.persistence.RunJournal;
import dev.agentsmaster.persistence.TaskRunRepository;
import dev.agentsmaster.web.api.ConversationEventController;
import dev.agentsmaster.web.api.ConversationSnapshotReader;
import dev.agentsmaster.web.api.HistoryController;
import dev.agentsmaster.web.api.MessageController;
import dev.agentsmaster.web.attachments.AttachmentController;
import dev.agentsmaster.web.attachments.AttachmentService;
import dev.agentsmaster.web.attachments.AttachmentStorage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.ResourceHttpMessageConverter;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Uploaded files admitted as part of the message (production issue 3, T3 part 2).
 *
 * <p>The point of this suite is that no layer is mocked: a multipart upload writes a real file and a real
 * {@code attachment_upload} row, the submit reaches the real {@link MessageController} and the real
 * admission transaction, and the timeline is read back through the real snapshot and history projections.
 * Only that combination can show the four claims of the batch — the files join the admission transaction
 * rather than a second one, an upload may be referenced again by a later message, the client-facing id is
 * the upload id, and a legacy reference stays unaddressable instead of breaking the page.
 */
class AttachmentAdmissionIT {

    private static final String CSRF = "attachment-admission-it-token";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final List<Path> temporary = new ArrayList<>();

    private JdbcTemplate admin;
    private JdbcTemplate jdbc;
    private DriverManagerDataSource source;
    private String schema;

    private UUID actor;
    private UUID projectId;
    private UUID conversationId;
    private Path root;
    private MockMvc mvc;
    private ConversationRepository conversations;
    private MessageRepository messages;

    private void database() {
        String url = required("AGENTSMASTER_TEST_JDBC_URL");
        String user = required("AGENTSMASTER_TEST_JDBC_USER");
        String password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        schema = "attachment_admission_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + schema);
        source = new DriverManagerDataSource(
            url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema, user, password);
        jdbc = new JdbcTemplate(source);
        Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
    }

    @AfterEach
    void cleanup() throws Exception {
        if (schema != null) admin.execute("drop schema " + schema + " cascade");
        for (Path path : temporary) deleteTree(path);
    }

    @BeforeEach
    void fixture() throws Exception {
        database();
        actor = UUID.randomUUID();
        // Two disjoint trees: the project directory is a legitimate response field, the storage root is not,
        // so sharing one path would make the "no path is published" assertion prove nothing.
        root = Path.of("target", "attachment-admission-it", UUID.randomUUID().toString())
            .toAbsolutePath().normalize();
        Path workspace = Path.of("target", "attachment-admission-workspace",
            UUID.randomUUID().toString()).toAbsolutePath().normalize();
        Files.createDirectories(root);
        Files.createDirectories(workspace);
        temporary.add(root);
        temporary.add(workspace);

        var projects = new ProjectRepository(jdbc);
        conversations = new ConversationRepository(jdbc);
        messages = new MessageRepository(jdbc);
        var runs = new TaskRunRepository(jdbc);
        var decisions = new DecisionRepository(jdbc);
        var references = new AttachmentRepository(jdbc);
        var uploads = new AttachmentUploadRepository(jdbc);
        var transactions = new TransactionTemplate(new DataSourceTransactionManager(source));

        projectId = UUID.randomUUID();
        projects.insert(projectId, "admission", workspace.toString(), null, "codex", null);
        new ProviderCatalogRepository(jdbc).upsert("codex", projectId.toString(), "test", "model-list",
            JSON.readTree("""
                {"models":[{"id":"attachment-model","default":true,
                    "thoughtLevels":[{"id":"low","default":true}]}],
                 "thoughtLevels":[{"id":"low","default":true}]}
                """));
        conversationId = UUID.randomUUID();
        conversations.insert(conversationId, projectId, "codex", "attachment chat", null);

        var service = new AttachmentService(uploads, conversations, new AttachmentStorage(root.toString()),
            transactions, Clock.fixed(Instant.now(), ZoneOffset.UTC));
        var snapshots = new ConversationSnapshotReader(conversations, projects, runs, messages, decisions,
            references, uploads, new RunEventRepository(jdbc),
            new DataSourceTransactionManager(source));
        mvc = MockMvcBuilders.standaloneSetup(
                new AttachmentController(service),
                new MessageController(conversations, projects, new RunJournal(jdbc, transactions)),
                new ConversationEventController(conversations, projects, runs, snapshots,
                    new RunEventRepository(jdbc)),
                new HistoryController(conversations, messages, references, uploads, new RunEventRepository(jdbc)))
            .setControllerAdvice(new ContractErrorAdvice())
            .setMessageConverters(new ResourceHttpMessageConverter(),
                new JacksonJsonHttpMessageConverter(JsonMapper.builder().build()))
            .build();
    }

    /**
     * The attachment-only turn: no text, one file, and the timeline must still read as a message. The
     * conversation is named after the file because there is no text to name it with.
     */
    @Test
    void anAttachmentOnlyMessageIsAdmittedWithItsFile() throws Exception {
        UUID upload = uploadedId(upload("only-file", "notes.txt", text("the file body")));

        JsonNode admitted = accepted(submit("only-file-key", "", List.of(upload)));

        UUID runId = UUID.fromString(admitted.path("runId").asString());
        assertFalse(admitted.path("replay").asBoolean());
        assertEquals("", jdbc.queryForObject("select user_text from task_run where run_id=?", String.class, runId),
            "an attachment-only turn stores an empty body, not a placeholder");

        var message = jdbc.queryForMap("select role, body from message where run_id=?", runId);
        assertEquals("user", message.get("role"));
        assertEquals("", message.get("body"));

        var reference = jdbc.queryForMap(
            "select ordinal, upload_id, file_name, storage_key from attachment where run_id=?", runId);
        assertEquals(0, ((Number) reference.get("ordinal")).intValue(), "ordinal is the user's order");
        assertEquals(upload, reference.get("upload_id"));
        assertEquals("notes.txt", reference.get("file_name"));
        assertEquals(root.toString(), Path.of((String) reference.get("storage_key")).getParent().getParent()
            .getParent().toString(), "the row stores the server's absolute path under the configured root");

        var conversation = conversations.find(conversationId).orElseThrow();
        assertEquals("notes.txt", conversation.title(),
            "a conversation with no text is named after its first file");
        assertEquals(ConversationRepository.TitleSource.AUTO, conversation.titleSource());
        assertEquals(runId, jdbc.queryForObject(
            "select bound_run_id from attachment_upload where upload_id=?", UUID.class, upload),
            "the first run that sent the file is the one that protects it");

        // An attachment-only message is still a new accepted message: it orders the rail once. The
        // same idempotency key is a replay and must not move the time again.
        var firstConversation = conversations.find(conversationId).orElseThrow();
        Instant acceptedAt = firstConversation.lastUsedAt();
        assertTrue(acceptedAt.isAfter(firstConversation.createdAt()),
            "the first attachment-only acceptance moves the order time after creation");
        JsonNode replay = accepted(submit("only-file-key", "", List.of(upload)));
        assertTrue(replay.path("replay").asBoolean());
        assertEquals(acceptedAt, conversations.find(conversationId).orElseThrow().lastUsedAt(),
            "an attachment replay does not move the order time");
    }

    /**
     * The other half of the same rule: neither a file nor text is still an empty turn. A blank body is
     * refused too, because whitespace is not something a model can answer.
     */
    @Test
    void anEmptyTurnIsRefusedAndWritesNothing() throws Exception {
        for (String text : List.of("", "   \n\t ")) {
            JsonNode refused = refused(submit("empty-" + text.hashCode(), text, List.of()), 400);
            assertEquals("INVALID_REQUEST", refused.path("code").asString());
        }

        assertEquals(0, count("select count(*) from task_run"));
        assertEquals(0, count("select count(*) from message"));
        assertEquals("EDITABLE", jdbc.queryForObject(
            "select execution_state from conversation where conversation_id=?", String.class, conversationId),
            "a refused first message leaves the conversation editable");
    }

    /**
     * An upload is visible only in the conversation and to the actor that made it: another conversation's
     * id, and another actor's id, both read as absent. Neither case may reveal that a row exists.
     */
    @Test
    void anUploadOfAnotherConversationOrActorIsNotUsable() throws Exception {
        UUID otherConversation = UUID.randomUUID();
        conversations.insert(otherConversation, projectId, "codex", "somewhere else", null);
        UUID otherConversationUpload = uploadedId(
            upload(otherConversation, actor, "elsewhere", "other.txt", text("other conversation")));

        refused(submit("foreign-conversation", "", List.of(otherConversationUpload)), 404);
        assertEquals(0, count("select count(*) from task_run"));

        UUID stranger = UUID.randomUUID();
        UUID strangerUpload = uploadedId(upload("stranger", "mine.txt", text("someone else")));
        assertEquals(2, count("select count(*) from attachment_upload"), "both drafts exist");

        JsonNode refused = refused(submit("foreign-actor", "", List.of(strangerUpload), stranger), 404);
        assertEquals("NOT_FOUND", refused.path("code").asString(), "another actor's id reads as absent");
        assertEquals(0, count("select count(*) from task_run"), "a refused admission writes no run");
        assertEquals(0, count("select count(*) from message"));
    }

    @Test
    void nineIdsAndDuplicateIdsAreRefused() throws Exception {
        List<UUID> nine = new ArrayList<>();
        for (int index = 0; index < 9; index++)
            nine.add(uploadedId(upload("nine-" + index, "f" + index + ".txt", text("file " + index))));

        assertEquals("INVALID_REQUEST", refused(submit("nine", "", nine), 400).path("code").asString());
        UUID first = nine.getFirst();
        assertEquals("INVALID_REQUEST",
            refused(submit("duplicate", "", List.of(first, first)), 400).path("code").asString());

        assertEquals(0, count("select count(*) from task_run"), "a malformed id list writes no run");
        assertEquals(0, count("select count(*) from message"));
        assertEquals(9, count("select count(*) from attachment_upload"), "the drafts are untouched");
    }

    /**
     * The state machine of the upload decides, not the request: a row still being written, one already
     * being deleted and one whose draft deadline passed are all unusable for a message.
     */
    @Test
    void anUploadThatIsNotReadyIsRefused() throws Exception {
        UUID uploading = uploadedId(upload("still-uploading", "one.txt", text("one")));
        UUID deleting = uploadedId(upload("being-deleted", "two.txt", text("two")));
        UUID expired = uploadedId(upload("expired", "three.txt", text("three")));
        jdbc.update("update attachment_upload set status='UPLOADING' where upload_id=?", uploading);
        jdbc.update("update attachment_upload set status='DELETING' where upload_id=?", deleting);
        jdbc.update("update attachment_upload set expires_at=? where upload_id=?",
            java.sql.Timestamp.from(Instant.now().minusSeconds(60)), expired);

        for (UUID id : List.of(uploading, deleting, expired)) {
            JsonNode refused = refused(submit("not-ready-" + id, "", List.of(id)), 409);
            assertEquals("ATTACHMENT_NOT_READY", refused.path("code").asString());
        }

        assertEquals(0, count("select count(*) from task_run"));
        assertEquals(0, count("select count(*) from message"));
        assertEquals("READY", jdbc.queryForObject(
            "select status from attachment_upload where upload_id=?", String.class, expired),
            "a refused admission changes no upload row");
    }

    /**
     * The key names one message: the same text and the same ordered files replay the stored run, while the
     * same key with another file is a different request and must not be answered as a replay.
     */
    @Test
    void theSameKeyReplaysTheSameRequestAndADifferentFileSetConflicts() throws Exception {
        UUID first = uploadedId(upload("replay-file", "same.txt", text("same")));

        JsonNode accepted = accepted(submit("replay-key", "hello", List.of(first)));
        JsonNode replay = accepted(submit("replay-key", "hello", List.of(first)));

        assertTrue(replay.path("replay").asBoolean());
        assertEquals(accepted.path("runId").asString(), replay.path("runId").asString());
        assertEquals(1, count("select count(*) from task_run"));
        assertEquals(1, count("select count(*) from message"));
        assertEquals(1, count("select count(*) from attachment"));

        UUID second = uploadedId(upload("another-file", "other.txt", text("other")));
        JsonNode conflict = refused(submit("replay-key", "hello", List.of(second)), 409);
        assertEquals("STATE_CONFLICT", conflict.path("code").asString());
        assertEquals(1, count("select count(*) from task_run"), "a conflicting replay writes nothing");
        assertEquals(1, count("select count(*) from attachment"));
        assertEquals(null, jdbc.queryForObject(
            "select bound_run_id from attachment_upload where upload_id=?", UUID.class, second),
            "the refused file stays an unbound draft");
    }

    /**
     * Design §5.5: one upload can be referenced by later messages of the same conversation. Each message
     * gets its own run-local reference, and the client keeps addressing the one upload id.
     */
    @Test
    void aLaterMessageMayReferenceTheSameUploadAgain() throws Exception {
        byte[] body = text("shared bytes");
        UUID upload = uploadedId(upload("shared-file", "shared.txt", body));

        UUID firstRun = UUID.fromString(accepted(submit("first-send", "", List.of(upload)))
            .path("runId").asString());
        UUID secondRun = UUID.fromString(accepted(submit("second-send", "", List.of(upload)))
            .path("runId").asString());
        assertNotEquals(firstRun, secondRun);

        assertEquals(1, count("select count(*) from attachment where run_id=?", firstRun));
        assertEquals(1, count("select count(*) from attachment where run_id=?", secondRun),
            "each message gets its own run-local reference");
        assertEquals(0, jdbc.queryForObject(
            "select ordinal from attachment where run_id=?", Integer.class, secondRun),
            "each run numbers its own files from zero");
        assertEquals(firstRun, jdbc.queryForObject(
            "select bound_run_id from attachment_upload where upload_id=?", UUID.class, upload),
            "the first binding is kept; the second message does not steal the file");

        JsonNode snapshot = json(mvc.perform(get("/api/conversations/" + conversationId + "/events")
            .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor)).andReturn(), 200);
        assertEquals(upload.toString(), snapshot.path("messages").path(0).path("attachments").path(0)
            .path("attachmentId").asString());
        assertEquals(upload.toString(), snapshot.path("messages").path(1).path("attachments").path(0)
            .path("attachmentId").asString(), "both messages address the same upload");

        MvcResult content = mvc.perform(get("/api/conversations/" + conversationId + "/attachments/"
                + upload + "/content").requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor))
            .andReturn();
        assertEquals(200, content.getResponse().getStatus());
        assertArrayEquals(body, content.getResponse().getContentAsByteArray(),
            "a bound upload is still readable after being sent");
    }

    /**
     * The timeline is the reader the user actually sees: the files of a user message are the upload ids,
     * in the order sent, and no projection ever publishes the stored path. An agent message carries none.
     */
    @Test
    void theSnapshotAndTheHistoryCarryTheUserFilesAndNoPath() throws Exception {
        UUID upload = uploadedId(upload("timeline-file", "报告 一.txt", text("报告 body")));
        UUID runId = UUID.fromString(accepted(submit("timeline", "read it", List.of(upload)))
            .path("runId").asString());
        messages.append(UUID.randomUUID(), conversationId, runId, MessageRepository.AGENT, "the answer",
            conversations.allocateMessageOrdinal(conversationId), null);

        MvcResult snapshotResult = mvc.perform(get("/api/conversations/" + conversationId + "/events")
            .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor)).andReturn();
        JsonNode snapshot = json(snapshotResult, 200);
        JsonNode userMessage = snapshot.path("messages").path(0);
        assertEquals("user", userMessage.path("role").asString());
        assertEquals(1, userMessage.path("attachments").size());
        JsonNode file = userMessage.path("attachments").path(0);
        assertEquals(upload.toString(), file.path("attachmentId").asString(),
            "the client id is the upload id, never the run-local attachment id");
        assertEquals("报告 一.txt", file.path("fileName").asString());
        assertEquals("file", file.path("kind").asString());
        assertEquals("READY", file.path("status").asString());
        assertTrue(file.path("storageKey").isMissingNode(), "no projection teaches a client a path");
        assertEquals(0, snapshot.path("messages").path(1).path("attachments").size(),
            "an agent message carries an empty list");

        String snapshotBody = snapshotResult.getResponse().getContentAsString();
        assertNoStoragePath(snapshotBody);

        MvcResult historyResult = mvc.perform(get("/api/conversations/" + conversationId + "/history")
            .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor)).andReturn();
        JsonNode history = json(historyResult, 200);
        assertEquals("agent", history.path("messages").path(0).path("role").asString());
        assertEquals(0, history.path("messages").path(0).path("attachments").size());
        JsonNode historic = history.path("messages").path(1);
        assertEquals("user", historic.path("role").asString());
        assertEquals("read it", historic.path("body").asString());
        assertEquals(upload.toString(), historic.path("attachments").path(0).path("attachmentId").asString());
        assertEquals("报告 一.txt", historic.path("attachments").path(0).path("fileName").asString());
        assertNoStoragePath(historyResult.getResponse().getContentAsString());

        assertEquals("read it", conversations.find(conversationId).orElseThrow().title(),
            "text names the conversation when it is present");
    }

    /** Every response of these routes is searched for the absolute root, escaped or not. */
    private void assertNoStoragePath(String body) {
        assertFalse(body.contains("storageKey"), body);
        assertFalse(body.contains("storage_key"), body);
        assertFalse(body.contains(root.toString()), "the storage root must never be published");
        assertFalse(body.contains(root.toString().replace("\\", "\\\\")),
            "the escaped storage root must never be published either");
    }

    private MvcResult upload(String key, String fileName, byte[] content) throws Exception {
        return upload(conversationId, actor, key, fileName, content);
    }

    private MvcResult upload(UUID conversation, UUID asActor, String key, String fileName, byte[] content)
            throws Exception {
        return mvc.perform(multipart("/api/conversations/" + conversation + "/attachments")
                .file(new MockMultipartFile("file", fileName, "application/octet-stream", content))
                .header("X-CSRF-Token", CSRF)
                .header("Idempotency-Key", key)
                .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, asActor))
            .andReturn();
    }

    private UUID uploadedId(MvcResult result) throws Exception {
        return UUID.fromString(json(result, 201).path("attachmentId").asString());
    }

    private MvcResult submit(String key, String text, List<UUID> attachmentIds) throws Exception {
        return submit(conversationId, actor, key, text, attachmentIds);
    }

    private MvcResult submit(String key, String text, List<UUID> attachmentIds, UUID asActor) throws Exception {
        return submit(conversationId, asActor, key, text, attachmentIds);
    }

    private MvcResult submit(UUID conversation, UUID asActor, String key, String text,
                             List<UUID> attachmentIds) throws Exception {
        var body = new LinkedHashMap<String, Object>();
        body.put("text", text);
        body.put("attachmentIds", attachmentIds.stream().map(UUID::toString).toList());
        // A new-rule conversation freezes its execution at this submit, so the request states the revision
        // the page edited against — the same field the console sends.
        body.put("execution", Map.of("selectionRevision", 0,
            "requestedModelId", "attachment-model", "thoughtLevel", "low"));
        return mvc.perform(post("/api/conversations/" + conversation + "/messages")
                .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, asActor)
                .header("Idempotency-Key", key)
                .header("X-CSRF-Token", CSRF)
                .contentType("application/json")
                .content(JSON.writeValueAsString(body)))
            .andReturn();
    }

    private JsonNode accepted(MvcResult result) throws Exception {
        return json(result, 202);
    }

    private JsonNode refused(MvcResult result, int expectedStatus) throws Exception {
        return json(result, expectedStatus);
    }

    private static JsonNode json(MvcResult result, int expectedStatus) throws Exception {
        String content = result.getResponse().getContentAsString();
        assertEquals(expectedStatus, result.getResponse().getStatus(), "unexpected status; body=" + content);
        return JSON.readTree(content);
    }

    private static byte[] text(String value) { return value.getBytes(StandardCharsets.UTF_8); }

    private int count(String sql, Object... arguments) {
        Integer total = jdbc.queryForObject(sql, Integer.class, arguments);
        return total == null ? 0 : total;
    }

    private static void deleteTree(Path root) throws Exception {
        if (!Files.exists(root)) return;
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
                try { Files.deleteIfExists(path); } catch (java.io.IOException ignored) { }
            }
        }
    }

    private static String required(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank())
            throw new IllegalStateException("Required integration configuration missing: " + key);
        return value;
    }
}
