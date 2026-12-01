package dev.agentsmaster.web;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.persistence.AttachmentRepository;
import dev.agentsmaster.persistence.AttachmentUploadRepository;
import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.RepositoryException;
import dev.agentsmaster.web.attachments.AttachmentController;
import dev.agentsmaster.web.attachments.AttachmentService;
import dev.agentsmaster.web.attachments.AttachmentStorage;
import java.io.File;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.Arrays;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.http.converter.ResourceHttpMessageConverter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The upload routes of production issue 3 against a real filesystem and PostgreSQL.
 *
 * <p>The point of this suite is that no layer is mocked: a multipart request reaches the real controller,
 * the real service writes a real file under a real root, and the row is read back from a migrated
 * schema. A mocked service would pass while the interesting failures — a path the client chose, a type
 * judged by its name, a file left behind by a refused request — went unnoticed.
 *
 * <p>The clock is fixed, so "24 hours from now" is an exact assertion rather than a tolerance.
 */
class AttachmentUploadHttpIT {

    private static final String CSRF = "attachment-it-token";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Instant NOW = Instant.parse("2026-10-24T09:00:00Z");
    private final List<Path> temporary = new ArrayList<>();

    /** A 1x1 PNG: the smallest real image, so the image cases exercise the signature rule. */
    private static final byte[] PNG = java.util.Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==");

    private JdbcTemplate admin;
    private JdbcTemplate jdbc;
    private DriverManagerDataSource source;
    private String schema;

    private UUID actor;
    private UUID projectId;
    private UUID conversationId;
    private Path root;
    private MockMvc mvc;
    private AttachmentService service;
    private AttachmentUploadRepository uploads;

    private void database() {
        String url = required("AGENTSMASTER_TEST_JDBC_URL");
        String user = required("AGENTSMASTER_TEST_JDBC_USER");
        String password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        schema = "attachment_" + UUID.randomUUID().toString().replace("-", "");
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
        root = Path.of("target", "attachment-it", UUID.randomUUID().toString()).toAbsolutePath().normalize();
        Files.createDirectories(root);
        temporary.add(root);

        projectId = UUID.randomUUID();
        new ProjectRepository(jdbc).insert(projectId, "attachments", root.toString(), null, "codex", null);
        conversationId = UUID.randomUUID();
        new ConversationRepository(jdbc).insert(conversationId, projectId, "codex", "uploads", null);

        uploads = new AttachmentUploadRepository(jdbc);
        service = new AttachmentService(uploads, new ConversationRepository(jdbc),
            new AttachmentStorage(root.toString()),
            new TransactionTemplate(new DataSourceTransactionManager(source)),
            Clock.fixed(NOW, ZoneOffset.UTC));
        mvc = MockMvcBuilders.standaloneSetup(new AttachmentController(service))
            .setControllerAdvice(new ContractErrorAdvice())
            .setMessageConverters(new ResourceHttpMessageConverter(),
                new JacksonJsonHttpMessageConverter(JsonMapper.builder().build()))
            .build();
    }

    @Test
    void policyAnswersTheSevenValuesAndBothAllowlists() throws Exception {
        JsonNode policy = json(mvc.perform(get("/api/attachment-policy")
            .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor)).andReturn(), 200);

        assertEquals(8, policy.path("maxFilesPerMessage").asInt());
        assertEquals(10_485_760L, policy.path("maxFileBytes").asLong());
        assertEquals(33_554_432L, policy.path("maxMessageBytes").asLong());
        assertEquals(4_194_304L, policy.path("maxImageBytes").asLong());
        assertEquals(86_400L, policy.path("draftTtlSeconds").asLong());
        assertEquals(List.of("image/png", "image/jpeg", "image/webp"), strings(policy.path("imageMimeTypes")));
        List<String> extensions = strings(policy.path("fileExtensions"));
        assertEquals(44, extensions.size(), "the contract's allowlist has 44 entries");
        assertTrue(extensions.containsAll(List.of(".zip", ".tar", ".gz", ".tgz", ".7z", ".rar", ".svg", ".md")));
    }

    @Test
    void pngUploadStoresOneReadyDraftWithoutItsPath() throws Exception {
        JsonNode created = json(upload(conversationId, "key-png", "screen shot.png", PNG, actor), 201);

        assertNotNull(created.path("attachmentId").asString());
        assertEquals("screen shot.png", created.path("fileName").asString());
        assertEquals("image", created.path("kind").asString());
        assertEquals("image/png", created.path("mime").asString());
        assertEquals(PNG.length, created.path("sizeBytes").asInt());
        assertEquals(sha256(PNG), created.path("sha256").asString());
        assertEquals("READY", created.path("status").asString());
        assertEquals(NOW.plusSeconds(86_400), Instant.parse(created.path("expiresAt").asString()));
        assertFalse(created.has("storageKey"), "the stored path is never a field of the view");

        assertEquals(1, count("select count(*) from attachment_upload"));
        List<Path> files = files(root);
        assertEquals(1, files.size(), "one draft is one file");
        assertEquals("screen shot.png", files.getFirst().getFileName().toString());
        assertEquals("image", jdbc.queryForObject("select kind from attachment_upload", String.class));
        assertEquals(root, files.getFirst().getParent().getParent().getParent());
    }

    @Test
    void theSameKeyWithTheSameFileReplaysTheDraft() throws Exception {
        JsonNode first = json(upload(conversationId, "replay-key", "notes.txt", text("hello"), actor), 201);
        JsonNode second = json(upload(conversationId, "replay-key", "notes.txt", text("hello"), actor), 200);

        assertEquals(first.path("attachmentId").asString(), second.path("attachmentId").asString());
        assertEquals(1, count("select count(*) from attachment_upload"), "a replay creates no second draft");
        assertEquals(1, files(root).size(), "a replay creates no second file");
    }

    @Test
    void theSameKeyWithDifferentContentConflicts() throws Exception {
        json(upload(conversationId, "conflict-key", "notes.txt", text("first"), actor), 201);

        JsonNode conflict = json(upload(conversationId, "conflict-key", "notes.txt", text("much longer"), actor), 409);

        assertEquals("IDEMPOTENCY_CONFLICT", conflict.path("code").asString());
        assertEquals(1, count("select count(*) from attachment_upload"));
        assertEquals(1, files(root).size(), "the refused copy is removed from staging");
    }

    /**
     * The case a name-and-size check cannot see: the retried body is a different file of exactly the
     * same length. The contract identifies the key by its bytes, so this is a conflict and the stored
     * draft must keep its original digest and file.
     */
    @Test
    void theSameKeyWithDifferentBytesOfTheSameSizeConflicts() throws Exception {
        byte[] original = text("alpha");
        JsonNode first = json(upload(conversationId, "same-size-key", "notes.txt", original, actor), 201);

        JsonNode conflict = json(upload(conversationId, "same-size-key", "notes.txt", text("bravo"), actor), 409);

        assertEquals("IDEMPOTENCY_CONFLICT", conflict.path("code").asString());
        assertEquals(first.path("attachmentId").asString(),
            jdbc.queryForObject("select upload_id::text from attachment_upload", String.class),
            "the original draft is the surviving row");
        assertEquals(sha256(original), jdbc.queryForObject("select sha256 from attachment_upload", String.class),
            "the stored digest still describes the original bytes");
        assertEquals(1, count("select count(*) from attachment_upload"));
        List<Path> stored = files(root);
        assertEquals(1, stored.size(), "the conflicting copy is discarded, not published");
        assertArrayEquals(original, Files.readAllBytes(stored.getFirst()),
            "the original file is untouched");
    }

    @Test
    void aFileOverTheLimitIsRefusedBeforeAnythingIsStored() throws Exception {
        byte[] tooLarge = new byte[10_485_761];

        JsonNode refused = json(upload(conversationId, "too-large", "huge.bin", tooLarge, actor), 413);

        assertEquals("PAYLOAD_TOO_LARGE", refused.path("code").asString());
        assertEquals(0, count("select count(*) from attachment_upload"));
        assertEquals(List.of(), files(root), "a refused upload leaves neither a row nor a file");
    }

    @Test
    void anEmptyFileIsRefused() throws Exception {
        JsonNode refused = json(upload(conversationId, "empty", "empty.txt", new byte[0], actor), 400);

        assertEquals("INVALID_REQUEST", refused.path("code").asString());
        assertEquals(0, count("select count(*) from attachment_upload"));
        assertEquals(List.of(), files(root));
    }

    @Test
    void anUnknownExtensionIsRefused() throws Exception {
        JsonNode refused = json(upload(conversationId, "exe", "payload.exe", text("MZ"), actor), 415);

        assertEquals("MEDIA_TYPE_UNSUPPORTED", refused.path("code").asString());
        assertEquals(0, count("select count(*) from attachment_upload"));
        assertEquals(List.of(), files(root));
    }

    @Test
    void anImageNameWithNonImageBytesIsRefused() throws Exception {
        JsonNode refused = json(upload(conversationId, "fake-png", "fake.png", text("not a picture"), actor), 415);

        assertEquals("MEDIA_TYPE_UNSUPPORTED", refused.path("code").asString(),
            "the signature decides, not the extension");
        assertEquals(List.of(), files(root));
    }

    @Test
    void namesThatAreNotOneSegmentAreRefusedWithoutTouchingTheDisk() throws Exception {
        for (String name : List.of("../x.png", "a/b.png", "a\\b.png", "bad\0name.png", ".", "..")) {
            JsonNode refused = json(upload(conversationId, "name-" + name.hashCode(), name, PNG, actor), 400);
            assertEquals("INVALID_REQUEST", refused.path("code").asString(), name);
        }

        assertEquals(0, count("select count(*) from attachment_upload"));
        assertEquals(List.of(), files(root), "no refused name may leave a file behind");
        assertFalse(Files.exists(root.getParent().resolve("x.png")), "nothing is written outside the root");
    }

    /**
     * The name is also a path segment, so it has to fit what a filesystem accepts: 200 characters and
     * 255 UTF-8 bytes. Exceeding either is the request's fault (400), never a file error (503).
     */
    @Test
    void aNameBeyondTheCharacterOrByteCapIsRefused() throws Exception {
        String justFits = "a".repeat(196) + ".txt";
        String tooManyChars = "a".repeat(201) + ".txt";
        String tooManyBytes = "报".repeat(84) + ".txt";
        assertEquals(200, justFits.length());
        assertTrue(tooManyChars.length() > 200);
        assertTrue(tooManyBytes.getBytes(StandardCharsets.UTF_8).length > 255);

        json(upload(conversationId, "name-cap-fits", justFits, text("fits"), actor), 201);

        for (String name : List.of(tooManyChars, tooManyBytes)) {
            JsonNode refused = json(upload(conversationId, "name-cap-" + name.length(), name, text("x"), actor), 400);
            assertEquals("INVALID_REQUEST", refused.path("code").asString(), "name of " + name.length() + " chars");
        }

        assertEquals(1, count("select count(*) from attachment_upload"), "only the accepted name has a row");
        assertEquals(1, files(root).size(), "a refused name is never staged");
    }

    /**
     * A Windows host resolves these stems to devices and silently strips a trailing dot or space, so a
     * name that looks distinct could address a device or collide with another request's file.
     */
    @Test
    void windowsDeviceNamesAndTrailingDotsOrSpacesAreRefused() throws Exception {
        for (String name : List.of("CON", "con.txt", "NUL", "aux", "COM1.txt", "LPT9", "notes.txt.", "notes.txt ")) {
            JsonNode refused = json(upload(conversationId, "device-" + name.hashCode(), name, text("x"), actor), 400);
            assertEquals("INVALID_REQUEST", refused.path("code").asString(), name);
        }

        assertEquals(0, count("select count(*) from attachment_upload"));
        assertEquals(List.of(), files(root));
    }

    /**
     * A request body that fails while it is being closed has already been staged: the bytes are on disk
     * even though the request is refused, so the partial file has to be removed before the 400.
     */
    @Test
    void aBodyThatFailsWhileClosingLeavesNoStagedFile() throws Exception {
        MultipartFile unreadable = closeFailing(new MockMultipartFile(
            "file", "notes.txt", "text/plain", text("staged but never stored")));

        var refused = assertThrows(RepositoryException.class,
            () -> service.upload(actor, conversationId, "close-fails", unreadable));

        assertEquals(ErrorCode.INVALID_REQUEST, refused.code());
        assertEquals(0, count("select count(*) from attachment_upload"));
        assertEquals(List.of(), files(root), "the staged bytes are removed with the refused request");
    }

    /**
     * Disk full, first shape: the configured root cannot be written at all (here a regular file occupies
     * its path, which is the same IOException a full or read-only volume produces). The deployment answers
     * the existing retryable storage code, writes no row, leaves the obstruction untouched, and the same
     * Idempotency-Key is a new upload — not a replay and not a conflict — once the storage works.
     */
    @Test
    void anUnwritableStorageRootRefusesTheUploadAndTheSameKeyCanBeRetried() throws Exception {
        Path blockedRoot = Path.of("target", "attachment-it", UUID.randomUUID() + "-blocked")
            .toAbsolutePath().normalize();
        Files.createDirectories(blockedRoot.getParent());
        Files.writeString(blockedRoot, "a regular file where the configured storage root should be");
        temporary.add(blockedRoot);
        MockMvc blocked = mvcFor(new AttachmentService(uploads, new ConversationRepository(jdbc),
            new AttachmentStorage(blockedRoot.toString()),
            new TransactionTemplate(new DataSourceTransactionManager(source)), Clock.fixed(NOW, ZoneOffset.UTC)));

        JsonNode refused = json(blocked.perform(multipart("/api/conversations/" + conversationId + "/attachments")
                .file(new MockMultipartFile("file", "notes.txt", "application/octet-stream", text("no room")))
                .header("X-CSRF-Token", CSRF).header("Idempotency-Key", "no-space")
                .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor))
            .andReturn(), 503);

        assertEquals("RUNTIME_UNAVAILABLE", refused.path("code").asString());
        assertTrue(refused.path("retryable").asBoolean(), "a storage failure is worth retrying unchanged");
        assertEquals(0, count("select count(*) from attachment_upload"), "a refused upload has no row");
        assertTrue(Files.isRegularFile(blockedRoot), "the refused write did not modify the obstruction");
        assertNoReadyRowWithoutAFile();

        // The operator fixed the volume: the same key must now create the object it never created.
        Files.delete(blockedRoot);
        Files.createDirectories(blockedRoot);
        JsonNode stored = json(blocked.perform(multipart("/api/conversations/" + conversationId + "/attachments")
                .file(new MockMultipartFile("file", "notes.txt", "application/octet-stream", text("no room")))
                .header("X-CSRF-Token", CSRF).header("Idempotency-Key", "no-space")
                .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor))
            .andReturn(), 201);

        assertEquals("READY", stored.path("status").asString(), "a repair makes the retried key succeed");
        assertEquals(1, count("select count(*) from attachment_upload"));
        assertEquals(1, files(blockedRoot).size(), "the retry published exactly one file");
        assertTrue(files(blockedRoot).getFirst().startsWith(blockedRoot));
        assertNoReadyRowWithoutAFile();
    }

    /**
     * Disk full, second shape: staging succeeded and the atomic publish cannot create its directory. The
     * staged copy must be discarded — a half-published file under a name no row can find is exactly the
     * orphan this compensation exists to prevent — and the retried key then stores one file.
     */
    @Test
    void aPublishThatCannotCreateItsDirectoryDiscardsTheStagedFile() throws Exception {
        Path obstruction = root.resolve(conversationId.toString());
        Files.writeString(obstruction, "a regular file where the conversation directory should be");

        JsonNode refused = json(upload(conversationId, "publish-blocked", "notes.txt", text("published later"), actor), 503);

        assertEquals("RUNTIME_UNAVAILABLE", refused.path("code").asString());
        assertTrue(refused.path("retryable").asBoolean());
        assertEquals(0, count("select count(*) from attachment_upload"), "nothing is READY for a missing file");
        assertEquals(List.of(obstruction), files(root),
            "the staged copy is discarded, so only the obstruction is left under the root");
        assertEquals(List.of(), staged(root), "nothing is left in the staging area");
        assertNoReadyRowWithoutAFile();

        Files.delete(obstruction);
        JsonNode stored = json(upload(conversationId, "publish-blocked", "notes.txt", text("published later"), actor), 201);

        assertEquals("READY", stored.path("status").asString());
        assertEquals(1, count("select count(*) from attachment_upload"));
        assertEquals(List.of("notes.txt"), files(root).stream().map(path -> path.getFileName().toString()).toList());
        assertNoReadyRowWithoutAFile();
    }

    /**
     * Disk full, third shape: the copy stops in the middle of the body (what ENOSPC looks like to the
     * writer). The partial {@code .part} file must be removed, no row may be written, and the key stays
     * free for a retry that actually completes.
     */
    @Test
    void aWriteThatStopsMidFileLeavesNoPartialFileAndTheKeyCanBeRetried() throws Exception {
        MockMultipartFile stopsMidway = failingAfter("half.txt", text("0123456789"), 4);

        JsonNode refused = json(mvc.perform(multipart("/api/conversations/" + conversationId + "/attachments")
                .file(stopsMidway)
                .header("X-CSRF-Token", CSRF).header("Idempotency-Key", "half-write")
                .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor))
            .andReturn(), 503);

        assertEquals("RUNTIME_UNAVAILABLE", refused.path("code").asString());
        assertEquals(0, count("select count(*) from attachment_upload"));
        assertEquals(List.of(), files(root), "the half-written staging file is removed");
        assertEquals(List.of(), staged(root), "nothing is left in the staging area");
        assertNoReadyRowWithoutAFile();

        JsonNode stored = json(upload(conversationId, "half-write", "half.txt", text("0123456789"), actor), 201);

        assertEquals("READY", stored.path("status").asString(), "the interrupted key is not idempotency-conflicted");
        assertEquals(1, files(root).size());
    }

    /**
     * The publish/commit order, from the other side: the file is already in its final directory when the
     * row insert fails. The service must remove the published file, so the database never keeps a READY row
     * for a file that is not there and the disk never keeps a file no row names. The failure is a real
     * database refusal (a trigger in the test schema), not a mocked repository.
     */
    @Test
    void aDatabaseFailureAfterPublishDeletesThePublishedFileAndTheKeyCanBeRetried() throws Exception {
        jdbc.execute("create function " + schema + ".attachment_insert_refused() returns trigger "
            + "language plpgsql as $$ begin raise exception 'simulated insert failure after publish'; end $$");
        jdbc.execute("create trigger attachment_insert_refused before update on attachment_upload "
            + "for each row when (new.status='READY') execute function " + schema + ".attachment_insert_refused()");
        try {
            JsonNode refused = json(upload(conversationId, "db-failure", "notes.txt", text("owned by nobody"), actor), 503);

            assertEquals("RUNTIME_UNAVAILABLE", refused.path("code").asString(),
                "a database failure is the deployment's retryable code, not a new one");
            assertTrue(refused.path("retryable").asBoolean());
            assertEquals(0, count("select count(*) from attachment_upload"), "the failed insert wrote no row");
            assertEquals(List.of(), files(root), "the compensation deleted the published file");
            assertNoReadyRowWithoutAFile();
        } finally {
            jdbc.execute("drop trigger if exists attachment_insert_refused on attachment_upload");
            jdbc.execute("drop function if exists " + schema + ".attachment_insert_refused()");
        }

        JsonNode stored = json(upload(conversationId, "db-failure", "notes.txt", text("owned by nobody"), actor), 201);

        assertEquals("READY", stored.path("status").asString(), "the same key can be retried after the failure");
        assertEquals(1, count("select count(*) from attachment_upload"));
        assertEquals(List.of("notes.txt"),
            files(root).stream().map(path -> path.getFileName().toString()).toList());
        assertNoReadyRowWithoutAFile();
    }

    @Test
    void metadataIsReadableAndDeleteIsIdempotent() throws Exception {
        UUID attachmentId = uploadedId(upload(conversationId, "lifecycle", "notes.txt", text("keep"), actor));
        String path = "/api/conversations/" + conversationId + "/attachments/" + attachmentId;

        assertEquals(attachmentId.toString(),
            json(mvc.perform(get(path).requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor)).andReturn(), 200)
                .path("attachmentId").asString());

        assertEquals(204, mvc.perform(delete(path).header("X-CSRF-Token", CSRF)
            .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor)).andReturn().getResponse().getStatus());
        assertEquals(404, mvc.perform(get(path).requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor))
            .andReturn().getResponse().getStatus(), "a deleted draft is gone for its owner too");
        assertEquals(204, mvc.perform(delete(path).header("X-CSRF-Token", CSRF)
            .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor)).andReturn().getResponse().getStatus(),
            "repeating the delete of a deleted draft is not an error");
        assertEquals("DELETED", jdbc.queryForObject("select status from attachment_upload", String.class));
        assertEquals(List.of(), files(root), "the file is removed with the draft");
    }

    @Test
    void aBoundDraftIsHistoryAndCannotBeDeleted() throws Exception {
        UUID attachmentId = uploadedId(upload(conversationId, "bound", "notes.txt", text("sent"), actor));
        UUID runId = UUID.randomUUID();
        jdbc.update("insert into task_run(run_id,project_id,conversation_id,admission_seq,idempotency_key,"
                + "user_text,unit_name) values (?,?,?,?,?,?,?)",
            runId, projectId, conversationId, 1, "run-key", "sent with a file", "unit-" + runId);
        jdbc.update("update attachment_upload set bound_run_id=? where upload_id=?", runId, attachmentId);

        MvcResult refused = mvc.perform(delete("/api/conversations/" + conversationId + "/attachments/" + attachmentId)
            .header("X-CSRF-Token", CSRF).requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor)).andReturn();

        assertEquals(409, refused.getResponse().getStatus());
        assertEquals("STATE_CONFLICT", JSON.readTree(refused.getResponse().getContentAsString()).path("code").asString());
        assertEquals("READY", jdbc.queryForObject("select status from attachment_upload", String.class));
        assertEquals(1, files(root).size(), "a bound attachment keeps its file");
    }

    @Test
    void contentCarriesTheBytesAndTheRightDisposition() throws Exception {
        byte[] text = text("attachment body: 你好\n");
        UUID textId = uploadedId(upload(conversationId, "content-text", "notes.txt", text, actor));

        MvcResult download = mvc.perform(get("/api/conversations/" + conversationId + "/attachments/" + textId
                + "/content").requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor))
            .andReturn();

        assertEquals(200, download.getResponse().getStatus());
        assertArrayEquals(text, download.getResponse().getContentAsByteArray(), "the bytes are the uploaded ones");
        assertEquals("application/octet-stream", download.getResponse().getContentType());
        assertEquals("attachment; filename*=UTF-8''notes.txt",
            download.getResponse().getHeader("Content-Disposition"));
        assertEquals("nosniff", download.getResponse().getHeader("X-Content-Type-Options"));

        // A name the header grammar cannot carry literally is percent-encoded as UTF-8, not quoted.
        UUID unicodeId = uploadedId(upload(conversationId, "content-unicode", "报告 一.txt", text("报告"), actor));
        MvcResult unicode = mvc.perform(get("/api/conversations/" + conversationId + "/attachments/" + unicodeId
                + "/content").requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor))
            .andReturn();
        assertEquals("attachment; filename*=UTF-8''%E6%8A%A5%E5%91%8A%20%E4%B8%80.txt",
            unicode.getResponse().getHeader("Content-Disposition"));

        UUID imageId = uploadedId(upload(conversationId, "content-image", "图片 一.png", PNG, actor));
        MvcResult image = mvc.perform(get("/api/conversations/" + conversationId + "/attachments/" + imageId
                + "/content").requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor))
            .andReturn();

        assertEquals(200, image.getResponse().getStatus());
        assertArrayEquals(PNG, image.getResponse().getContentAsByteArray());
        assertEquals("image/png", image.getResponse().getContentType());
        assertEquals("inline", image.getResponse().getHeader("Content-Disposition"));
    }

    /**
     * The run reference the next batch writes: the row stores only the upload id, and the content facts
     * are read back through the join. A legacy row without an upload must still read as a file.
     */
    @Test
    void aRunReferenceReadsBackTheUploadFacts() throws Exception {
        UUID uploadId = uploadedId(upload(conversationId, "reference", "notes.txt", text("sent"), actor));
        var upload = uploads.find(uploadId).orElseThrow();
        UUID runId = UUID.randomUUID();
        jdbc.update("insert into task_run(run_id,project_id,conversation_id,admission_seq,idempotency_key,"
                + "user_text,unit_name) values (?,?,?,?,?,?,?)",
            runId, projectId, conversationId, 1, "run-key", "sent with a file", "unit-" + runId);

        var references = new AttachmentRepository(jdbc);
        UUID attachmentId = UUID.randomUUID();
        references.insertAll(runId, List.of(new AttachmentRepository.Attachment(
            attachmentId, runId, 0, uploadId, upload.storageKey(), upload.fileName(), upload.mime(),
            upload.sizeBytes(), upload.kind(), upload.sha256())));
        UUID legacyId = UUID.randomUUID();
        references.insertAll(runId, List.of(new AttachmentRepository.Attachment(
            legacyId, runId, 1, null, upload.storageKey(), "old.txt", "text/plain", 4, null, null)));

        List<AttachmentRepository.Attachment> rows = references.listByRun(runId);

        assertEquals(List.of(0, 1), rows.stream().map(
            AttachmentRepository.Attachment::ordinal).toList());
        assertEquals(uploadId, rows.getFirst().uploadId());
        assertEquals("file", rows.getFirst().kind());
        assertEquals(upload.sha256(), rows.getFirst().sha256());
        assertNull(rows.getLast().uploadId(), "a legacy reference carries no upload");
        assertEquals("file", rows.getLast().kind(), "a legacy reference still reports a kind");
        assertNull(rows.getLast().sha256(), "a legacy reference has no digest to report");
        assertEquals(rows, references.listByRuns(List.of(runId)).get(runId));
        assertEquals(Map.of(), references.listByRuns(List.of()));
    }

    /**
     * The sweep only collects what a user abandoned: an expired draft is deleted, while an expired row a
     * run already bound keeps its file and its READY status.
     */
    @Test
    void theDraftSweepRemovesOnlyUnboundExpiredDrafts() throws Exception {
        UUID draft = uploadedId(upload(conversationId, "sweep-draft", "notes.txt", text("draft"), actor));
        UUID bound = uploadedId(upload(conversationId, "sweep-bound", "shot.png", PNG, actor));
        UUID runId = UUID.randomUUID();
        jdbc.update("insert into task_run(run_id,project_id,conversation_id,admission_seq,idempotency_key,"
                + "user_text,unit_name) values (?,?,?,?,?,?,?)",
            runId, projectId, conversationId, 1, "run-key", "sent with a file", "unit-" + runId);
        jdbc.update("update attachment_upload set bound_run_id=? where upload_id=?", runId, bound);

        sweepAt(NOW.plusSeconds(25 * 60 * 60)).gcExpired();

        assertEquals("DELETED", jdbc.queryForObject(
            "select status from attachment_upload where upload_id=?", String.class, draft));
        assertEquals("READY", jdbc.queryForObject(
            "select status from attachment_upload where upload_id=?", String.class, bound));
        assertEquals(List.of("shot.png"),
            files(root).stream().map(path -> path.getFileName().toString()).toList(),
            "the bound attachment keeps its file");
    }

    /**
     * A delete commits its claim before it unlinks, so a process that dies in that window leaves a row
     * that is DELETING forever: invisible to the draft query, holding its quota, possibly with its file
     * still on disk. The same sweep step adopts it by age, removes the file and writes the tombstone; a
     * deletion that may still be running is left alone.
     */
    @Test
    void theSweepFinishesADeletionThatDiedBeforeItsTombstone() throws Exception {
        UUID abandoned = uploadedId(upload(conversationId, "stale-deleting", "stale.txt", text("abandoned"), actor));
        UUID running = uploadedId(upload(conversationId, "live-deleting", "live.txt", text("in flight"), actor));
        jdbc.update("update attachment_upload set status='DELETING', status_changed_at=? where upload_id=?",
            Timestamp.from(NOW.minusSeconds(3600)), abandoned);
        jdbc.update("update attachment_upload set status='DELETING', status_changed_at=? where upload_id=?",
            Timestamp.from(NOW.minusSeconds(30)), running);

        sweepAt(NOW).gcExpired();

        assertEquals("DELETED", statusOf(abandoned), "an abandoned deletion is finished by the sweep");
        assertEquals(List.of("live.txt"),
            files(root).stream().map(path -> path.getFileName().toString()).toList(),
            "the abandoned file is removed, the live one is not touched");
        assertEquals("DELETING", statusOf(running), "a deletion young enough to still be running is not adopted");
    }


    @Test
    void anotherActorsOrConversationsAttachmentIsNotFound() throws Exception {
        UUID attachmentId = uploadedId(upload(conversationId, "owner", "notes.txt", text("mine"), actor));

        assertEquals(404, mvc.perform(get("/api/conversations/" + conversationId + "/attachments/" + attachmentId)
                .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, UUID.randomUUID())).andReturn().getResponse().getStatus());
        assertEquals(404, mvc.perform(get("/api/conversations/" + UUID.randomUUID() + "/attachments/" + attachmentId)
                .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor)).andReturn().getResponse().getStatus());
        assertEquals(404, mvc.perform(get("/api/conversations/" + conversationId + "/attachments/" + attachmentId
                + "/content").requestAttr(TrustedActor.ACTOR_ATTRIBUTE, UUID.randomUUID()))
            .andReturn().getResponse().getStatus());
    }

    /**
     * A deployment without a root must say so instead of writing next to the process. The service is
     * built with the same repositories and an unconfigured storage, which is exactly what the blank
     * property produces at boot.
     */
    @Test
    void aBlankRootRefusesEveryRouteInsteadOfGuessingAPath() throws Exception {
        var service = new AttachmentService(uploads, new ConversationRepository(jdbc),
            new AttachmentStorage(""), new TransactionTemplate(new DataSourceTransactionManager(source)),
            Clock.fixed(NOW, ZoneOffset.UTC));
        MockMvc unconfigured = MockMvcBuilders.standaloneSetup(new AttachmentController(service))
            .setControllerAdvice(new ContractErrorAdvice())
            .setMessageConverters(new ResourceHttpMessageConverter(),
                new JacksonJsonHttpMessageConverter(JsonMapper.builder().build()))
            .build();

        MvcResult refused = unconfigured.perform(multipart("/api/conversations/" + conversationId + "/attachments")
                .file(new MockMultipartFile("file", "notes.txt", "application/octet-stream", text("x")))
                .header("X-CSRF-Token", CSRF).header("Idempotency-Key", "no-root")
                .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor))
            .andReturn();

        assertEquals(503, refused.getResponse().getStatus());
        assertEquals("RUNTIME_UNAVAILABLE",
            JSON.readTree(refused.getResponse().getContentAsString()).path("code").asString());
        assertEquals(0, count("select count(*) from attachment_upload"));
    }

    /** The same wiring with a later clock: what the hourly task sees one day after the upload. */
    private AttachmentService sweepAt(Instant instant) {
        return new AttachmentService(uploads, new ConversationRepository(jdbc),
            new AttachmentStorage(root.toString()),
            new TransactionTemplate(new DataSourceTransactionManager(source)), Clock.fixed(instant, ZoneOffset.UTC));
    }

    private MvcResult upload(UUID conversation, String key, String fileName, byte[] content, UUID asActor)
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

    private static JsonNode json(MvcResult result, int expectedStatus) throws Exception {
        String content = result.getResponse().getContentAsString();
        assertEquals(expectedStatus, result.getResponse().getStatus(), "unexpected status; body=" + content);
        return JSON.readTree(content);
    }

    private static List<String> strings(JsonNode array) {
        List<String> values = new ArrayList<>();
        for (JsonNode entry : array) values.add(entry.asString());
        return values;
    }

    private static byte[] text(String value) { return value.getBytes(StandardCharsets.UTF_8); }

    private String statusOf(UUID uploadId) {
        return jdbc.queryForObject("select status from attachment_upload where upload_id=?", String.class, uploadId);
    }

    @Test
    void invalidTextAfterTheSampleAndMalformedEofLeaveNoReadyFile() throws Exception {
        byte[] lateInvalid = new byte[16_384];
        Arrays.fill(lateInvalid, (byte)'a');
        lateInvalid[12_000] = (byte)255;
        byte[] lateNul = lateInvalid.clone();
        lateNul[12_000] = 0;
        for (byte[] body : List.of(new byte[]{65,(byte)255}, new byte[]{65,(byte)0xe4,(byte)0xb8},
                lateInvalid, lateNul)) {
            JsonNode refused = json(upload(conversationId, "utf8-" + Arrays.hashCode(body),
                "notes.txt", body, actor), 415);
            assertEquals("MEDIA_TYPE_UNSUPPORTED", refused.path("code").asString());
        }
        assertEquals(0, count("select count(*) from attachment_upload"));
        assertEquals(List.of(), files(root));
    }

    @Test
    void changedInvalidTextUnderAnExistingKeyStillConflictsWithTheOriginalBytes() throws Exception {
        uploadedId(upload(conversationId, "invalid-replay", "notes.txt", text("good"), actor));
        JsonNode conflict = json(upload(conversationId, "invalid-replay", "notes.txt",
            new byte[]{65,(byte)255}, actor), 409);
        assertEquals("IDEMPOTENCY_CONFLICT", conflict.path("code").asString());
        assertEquals(1, files(root).size());
    }

    @Test
    void failedCommitAndFailedUnlinkKeepADurableCleanupClaimWithoutConsumingTheRequestKey() throws Exception {
        var manager = new DataSourceTransactionManager(source) {
            private boolean first = true;
            @Override protected void doCommit(DefaultTransactionStatus transaction) {
                if (first) {
                    first = false;
                    Path published = Path.of(jdbc.queryForObject(
                        "select storage_key from attachment_upload where idempotency_key='commit-fails'", String.class));
                    try {
                        Files.delete(published);
                        Files.createDirectory(published);
                        Files.writeString(published.resolve("held"), "held");
                    } catch (IOException failed) { throw new AssertionError(failed); }
                    throw new TransactionSystemException("simulated commit failure after publication");
                }
                super.doCommit(transaction);
            }
        };
        manager.setRollbackOnCommitFailure(true);
        var failing = new AttachmentService(uploads, new ConversationRepository(jdbc),
            new AttachmentStorage(root.toString()), new TransactionTemplate(manager), Clock.fixed(NOW, ZoneOffset.UTC));
        assertThrows(TransactionSystemException.class, () -> failing.upload(actor, conversationId,
            "commit-fails", new MockMultipartFile("file", "notes.txt", "text/plain", text("held"))));
        assertEquals(1, count("select count(*) from attachment_upload where status='DELETING'"));
        assertTrue(uploads.findByKey(conversationId, "commit-fails").isEmpty(), "the failed key remains retryable");
        assertEquals(4, uploads.unboundBytesForActor(actor.toString()));
        UUID id = jdbc.queryForObject("select upload_id from attachment_upload", UUID.class);
        Path file = Path.of(jdbc.queryForObject("select storage_key from attachment_upload", String.class));
        retryDeletionAfterRepair(id, file);
        assertEquals(201, upload(conversationId, "commit-fails", "notes.txt", text("held"), actor)
            .getResponse().getStatus());
    }

    @Test
    void validMultibyteTextAcrossSampleAndReadBoundariesRemainsByteExact() throws Exception {
        for (int prefix : new int[]{8191, 65_535}) {
            byte[] body = text("a".repeat(prefix) + "中文😀tail");
            UUID id = uploadedId(upload(conversationId, "split-" + prefix, "notes.txt", body, actor));
            String key = jdbc.queryForObject("select storage_key from attachment_upload where upload_id=?",
                String.class, id);
            assertArrayEquals(body, Files.readAllBytes(Path.of(key)));
        }
    }

    @Test
    void failedDeleteKeepsItsClaimAndQuotaUntilRecoveryActuallyRemovesTheFile() throws Exception {
        UUID id = uploadedId(upload(conversationId, "delete-failure", "notes.txt", text("held"), actor));
        Path file = obstructDeletion(id);
        service.delete(actor, conversationId, id);
        assertEquals("DELETING", statusOf(id));
        assertEquals(1, uploads.unboundCountForActor(actor.toString()));
        assertEquals(4, uploads.unboundBytesForActor(actor.toString()));
        retryDeletionAfterRepair(id, file);
    }

    @Test
    void failedExpiredDraftSweepKeepsItsClaimUntilRecoveryActuallyRemovesTheFile() throws Exception {
        UUID id = uploadedId(upload(conversationId, "gc-failure", "notes.txt", text("held"), actor));
        Path file = obstructDeletion(id);
        sweepAt(NOW.plusSeconds(25 * 3600)).gcExpired();
        assertEquals("DELETING", statusOf(id));
        assertEquals(4, uploads.unboundBytesGlobal());
        retryDeletionAfterRepair(id, file);
    }

    @Test
    void failedStaleDeletionRecoveryKeepsItsClaimAndCanRecoverOnANextPass() throws Exception {
        UUID id = uploadedId(upload(conversationId, "recovery-failure", "notes.txt", text("held"), actor));
        Path file = obstructDeletion(id);
        jdbc.update("update attachment_upload set status='DELETING',status_changed_at=? where upload_id=?",
            Timestamp.from(NOW.minusSeconds(3600)), id);
        sweepAt(NOW).gcExpired();
        assertEquals("DELETING", statusOf(id));
        assertEquals(4, uploads.unboundBytesGlobal());
        retryDeletionAfterRepair(id, file);
    }

    private Path obstructDeletion(UUID id) throws Exception {
        Path file = Path.of(jdbc.queryForObject("select storage_key from attachment_upload where upload_id=?",
            String.class, id));
        Files.delete(file);
        Files.createDirectory(file);
        Files.writeString(file.resolve("held"), "held");
        return file;
    }

    private void retryDeletionAfterRepair(UUID id, Path file) throws Exception {
        Files.delete(file.resolve("held"));
        Files.delete(file);
        Files.writeString(file, "held");
        jdbc.update("update attachment_upload set status_changed_at=? where upload_id=?",
            Timestamp.from(NOW.minusSeconds(3600)), id);
        sweepAt(NOW).gcExpired();
        assertEquals("DELETED", statusOf(id));
        assertFalse(Files.exists(file));
        assertEquals(0, uploads.unboundCountForActor(actor.toString()));
        assertEquals(0, uploads.unboundBytesGlobal());
    }

    @Test
    void twoUploadsCannotTakeTheLastDraftCountSlot() throws Exception {
        seedDrafts(actor, 99, 1);
        raceLastQuota(4, actor);
        assertEquals(100, uploads.unboundCountForActor(actor.toString()));
    }

    @Test
    void twoUploadsCannotBothTakeTheLastActorByteAllowance() throws Exception {
        seedDrafts(actor, 19, 10_485_760L);
        raceLastQuota(10_485_760, actor);
        assertEquals(209_715_200L, uploads.unboundBytesForActor(actor.toString()));
    }

    @Test
    void differentActorsCannotBothTakeTheLastGlobalByteAllowance() throws Exception {
        for (int index = 0; index < 5; index++) seedDrafts(UUID.randomUUID(), 20, 10_485_760L);
        seedDrafts(UUID.randomUUID(), 1, 10_485_760L);
        raceLastQuota(10_485_760, UUID.randomUUID());
        assertEquals(1_069_547_520L, uploads.unboundBytesGlobal());
    }

    @Test
    void quotaUsesTheObservedByteCountRatherThanTheDeclaredLength() throws Exception {
        seedDrafts(actor, 19, 10_485_760L);
        seedDrafts(actor, 1, 10_485_756L);
        var understated = new MockMultipartFile("file", "notes.txt", "text/plain", text("too long")) {
            @Override public long getSize() { return 1; }
        };
        var refused = assertThrows(RepositoryException.class,
            () -> service.upload(actor, conversationId, "understated", understated));
        assertEquals(ErrorCode.ATTACHMENT_LIMIT_EXCEEDED, refused.code());
        assertEquals(209_715_196L, uploads.unboundBytesForActor(actor.toString()));
        assertEquals(List.of(), files(root));
    }

    @Test
    void concurrentSameKeyReplaysInsteadOfChargingTheLastQuotaSlotTwice() throws Exception {
        seedDrafts(actor, 99, 1);
        var barrier = new CyclicBarrier(2);
        var first = new AtomicReference<Object>();
        var second = new AtomicReference<Object>();
        Thread left = quotaUpload(actor, text("same"), barrier, first, "shared-last-key");
        Thread right = quotaUpload(actor, text("same"), barrier, second, "shared-last-key");
        left.start();
        right.start();
        left.join(30_000);
        right.join(30_000);
        assertFalse(left.isAlive());
        assertFalse(right.isAlive());
        assertTrue(first.get() instanceof AttachmentService.Stored, "unexpected first result: " + first.get());
        assertTrue(second.get() instanceof AttachmentService.Stored, "unexpected second result: " + second.get());
        var a = (AttachmentService.Stored) first.get();
        var b = (AttachmentService.Stored) second.get();
        assertEquals(a.upload().uploadId(), b.upload().uploadId());
        assertTrue(a.replay() != b.replay(), "one creation and one replay");
        assertEquals(100, uploads.unboundCountForActor(actor.toString()));
        assertEquals(1, files(root).size());
        assertEquals(List.of(), staged(root));
    }

    private void seedDrafts(UUID owner, int count, long bytes) {
        for (int index = 0; index < count; index++) {
            UUID id = UUID.randomUUID();
            uploads.insert(new AttachmentUploadRepository.Upload(id, conversationId, owner.toString(),
                "seed.txt", "text/plain", "file", bytes, "a".repeat(64), root.resolve("seed-" + id).toString(),
                "READY", "seed-" + id, null, NOW, NOW.plusSeconds(86_400)));
        }
    }

    private void raceLastQuota(int bytes, UUID secondActor) throws Exception {
        byte[] body = new byte[bytes];
        Arrays.fill(body, (byte)'a');
        var barrier = new CyclicBarrier(2);
        var first = new AtomicReference<Object>();
        var second = new AtomicReference<Object>();
        Thread left = quotaUpload(actor, body, barrier, first);
        Thread right = quotaUpload(secondActor, body, barrier, second);
        left.start();
        right.start();
        left.join(30_000);
        right.join(30_000);
        assertFalse(left.isAlive());
        assertFalse(right.isAlive());
        long accepted = java.util.stream.Stream.of(first.get(), second.get())
            .filter(AttachmentService.Stored.class::isInstance).count();
        assertEquals(1, accepted, "exactly one upload fits, outcomes=" + first.get() + "," + second.get());
        Object refused = first.get() instanceof AttachmentService.Stored ? second.get() : first.get();
        assertTrue(refused instanceof RepositoryException, "unexpected upload outcome: " + refused);
        assertEquals(ErrorCode.ATTACHMENT_LIMIT_EXCEEDED, ((RepositoryException)refused).code());
        assertEquals(1, files(root).size(), "the refused staged/published file was removed");
        assertEquals(List.of(), staged(root));
    }

    private Thread quotaUpload(UUID owner, byte[] body, CyclicBarrier barrier, AtomicReference<Object> result) {
        return quotaUpload(owner, body, barrier, result, UUID.randomUUID().toString());
    }

    private Thread quotaUpload(UUID owner, byte[] body, CyclicBarrier barrier, AtomicReference<Object> result,
                               String key) {
        return new Thread(() -> {
            AttachmentService anotherProcess = sweepAt(NOW);
            MockMultipartFile request = new MockMultipartFile("file", "race.txt", "text/plain", body) {
                @Override public InputStream getInputStream() {
                    return new FilterInputStream(new java.io.ByteArrayInputStream(body)) {
                        @Override public void close() throws IOException {
                            super.close();
                            try { barrier.await(15, TimeUnit.SECONDS); }
                            catch (Exception failed) { throw new IOException(failed); }
                        }
                    };
                }
            };
            try { result.set(anotherProcess.upload(owner, conversationId, key, request)); }
            catch (Throwable failed) { result.set(failed); }
        });
    }

    /** The same bytes, but the request stream fails when it is closed after staging succeeded. */
    private static MultipartFile closeFailing(MockMultipartFile base) {
        return new MultipartFile() {
            @Override public String getName() { return base.getName(); }
            @Override public String getOriginalFilename() { return base.getOriginalFilename(); }
            @Override public String getContentType() { return base.getContentType(); }
            @Override public boolean isEmpty() { return base.isEmpty(); }
            @Override public long getSize() { return base.getSize(); }
            @Override public byte[] getBytes() throws IOException { return base.getBytes(); }
            @Override public InputStream getInputStream() throws IOException {
                return new FilterInputStream(base.getInputStream()) {
                    @Override public void close() throws IOException {
                        super.close();
                        throw new IOException("the client went away while the body was closing");
                    }
                };
            }
            @Override public void transferTo(File destination) throws IOException { base.transferTo(destination); }
        };
    }

    /**
     * The same bytes, but the stream stops after {@code bytes} bytes with an I/O error: what a full or
     * failing volume looks like to the writer, without pretending that filling a real disk is a unit test.
     */
    private static MockMultipartFile failingAfter(String fileName, byte[] content, int bytes) {
        return new MockMultipartFile("file", fileName, "text/plain", content) {
            @Override public InputStream getInputStream() {
                return new FilterInputStream(new java.io.ByteArrayInputStream(content)) {
                    private int remaining = bytes;
                    @Override public int read(byte[] buffer, int offset, int length) throws IOException {
                        if (remaining <= 0) throw new IOException("No space left on device");
                        int read = super.read(buffer, offset, Math.min(length, remaining));
                        if (read > 0) remaining -= read;
                        return read;
                    }
                    @Override public int read() throws IOException {
                        if (remaining <= 0) throw new IOException("No space left on device");
                        int value = super.read();
                        if (value >= 0) remaining--;
                        return value;
                    }
                };
            }
        };
    }

    private static MockMvc mvcFor(AttachmentService service) {
        return MockMvcBuilders.standaloneSetup(new AttachmentController(service))
            .setControllerAdvice(new ContractErrorAdvice())
            .setMessageConverters(new ResourceHttpMessageConverter(),
                new JacksonJsonHttpMessageConverter(JsonMapper.builder().build()))
            .build();
    }

    /**
     * The invariant every failure path above has to keep: a row that claims READY (or a run reference)
     * names a file that is really on disk. A row without its bytes is worse than a failed upload.
     */
    private void assertNoReadyRowWithoutAFile() {
        for (String key : jdbc.queryForList(
                "select storage_key from attachment_upload where status='READY'", String.class))
            assertTrue(Files.isRegularFile(Path.of(key)), "a READY row names a file that exists: " + key);
        for (String key : jdbc.queryForList("select storage_key from attachment", String.class))
            assertTrue(Files.isRegularFile(Path.of(key)), "a run reference names a file that exists");
    }

    /** The partial files still in the staging area: empty means the writer left nothing half-done. */
    private static List<Path> staged(Path root) throws IOException {
        Path staging = root.resolve(".staging");
        if (!Files.isDirectory(staging)) return List.of();
        try (var entries = Files.list(staging)) {
            return entries.filter(Files::isRegularFile).sorted().toList();
        }
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private int count(String sql, Object... arguments) {
        Integer total = jdbc.queryForObject(sql, Integer.class, arguments);
        return total == null ? 0 : total;
    }

    /** Every regular file under the root, sorted, so "nothing was stored" is one comparison. */
    private static List<Path> files(Path directory) throws IOException {
        if (!Files.exists(directory)) return List.of();
        try (var paths = Files.walk(directory)) {
            return paths.filter(Files::isRegularFile).sorted().toList();
        }
    }

    private static void deleteTree(Path root) throws Exception {
        if (!Files.exists(root)) return;
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                try { Files.deleteIfExists(path); } catch (IOException ignored) { }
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
