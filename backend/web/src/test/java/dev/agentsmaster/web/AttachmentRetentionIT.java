package dev.agentsmaster.web;

import dev.agentsmaster.persistence.testkit.OrdinaryRunFixture;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.domain.RunEndReason;
import dev.agentsmaster.persistence.AttachmentRepository;
import dev.agentsmaster.persistence.AttachmentUploadRepository;
import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.ProviderCatalogRepository;
import dev.agentsmaster.persistence.RepositoryException;
import dev.agentsmaster.persistence.RunJournal;
import dev.agentsmaster.persistence.TaskRunRepository;
import dev.agentsmaster.runner.run.RunAttachments;
import dev.agentsmaster.web.api.ProjectDeletionService;
import dev.agentsmaster.web.api.ConversationLifecycleService;
import dev.agentsmaster.web.attachments.AttachmentController;
import dev.agentsmaster.web.attachments.AttachmentService;
import dev.agentsmaster.web.attachments.AttachmentStorage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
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
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Attachment retention across restarts, waiting runs, project deletion and the sweep/bind race
 * (production issue 3, T3).
 *
 * <p>These are the failures that only appear once time, a second process and two concurrent transactions
 * are involved, so no layer is mocked: files are real files under a real root, rows are read from a
 * migrated PostgreSQL schema, admission is the real {@link RunJournal} transaction, the sweep is the real
 * {@link AttachmentService#gcExpired()}, and the pre-launch check is the real {@link RunAttachments}
 * resolver the driver uses.
 *
 * <p>A "restart" is modelled the only way a test can: a fresh service, storage and MVC built over the same
 * database and the same directory, with no in-memory state carried over. That is what the process really
 * owns — everything else is durable.
 */
class AttachmentRetentionIT {

    private static final String CSRF = "attachment-retention-it-token";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final List<Path> temporary = new ArrayList<>();

    /**
     * The upload clock. It is "now" rather than a frozen date because admission compares a draft's deadline
     * with the system clock: a date in the past would make every admission answer ATTACHMENT_NOT_READY for
     * the wrong reason and hide the race this suite exists to exercise.
     */
    private static final Instant START = Instant.now().truncatedTo(ChronoUnit.MILLIS);

    private JdbcTemplate admin;
    private JdbcTemplate jdbc;
    private DriverManagerDataSource source;
    private String schema;

    private UUID actor;
    private UUID projectId;
    private UUID conversationId;
    private Path root;
    private MockMvc mvc;
    private AttachmentStorage storage;
    private AttachmentUploadRepository uploads;
    private ConversationRepository conversations;
    private AttachmentRepository references;
    private TaskRunRepository runs;
    private TransactionTemplate transactions;
    private RunJournal journal;
    private OrdinaryRunFixture signed;
    private ProjectDeletionService deletions;

    private void database() {
        String url = required("AGENTSMASTER_TEST_JDBC_URL");
        String user = required("AGENTSMASTER_TEST_JDBC_USER");
        String password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        schema = "attachment_retention_" + UUID.randomUUID().toString().replace("-", "");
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
        ImportAuthorityFixture.consoleSession(jdbc, actor);
        signed = new OrdinaryRunFixture(jdbc);
        root = Path.of("target", "attachment-retention-it", UUID.randomUUID().toString())
            .toAbsolutePath().normalize();
        Files.createDirectories(root);
        temporary.add(root);

        storage = new AttachmentStorage(root.toString());
        uploads = new AttachmentUploadRepository(jdbc);
        conversations = new ConversationRepository(jdbc);
        references = new AttachmentRepository(jdbc);
        runs = new TaskRunRepository(jdbc);
        transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
        journal = new RunJournal(jdbc, transactions);
        deletions = new ProjectDeletionService(jdbc, transactions, storage);

        projectId = createProject("retention");
        conversationId = createConversation(projectId, "attachment retention");

        AttachmentService service = at(START);
        mvc = mvcFor(service);
    }

    /**
     * Staging finishes before the publish transaction starts. If a move to the recycle bin wins in that
     * window, the publish transaction must find the conversation gone: no READY row, no published file, and
     * only the request's own staging removed. The barrier is inside the service's own transaction template,
     * so this exercises the real final recheck rather than a mocked one.
     */
    @Test
    void aMoveDuringStagingRefusesThePublishAndLeavesNoReadyFile() throws Exception {
        var staged = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var first = new AtomicBoolean(true);
        var barrier = new TransactionTemplate(new DataSourceTransactionManager(source)) {
            @Override public <T> T execute(TransactionCallback<T> action) {
                if (first.compareAndSet(true, false)) {
                    staged.countDown();
                    try { release.await(10, TimeUnit.SECONDS); }
                    catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                }
                return super.execute(action);
            }
        };
        AttachmentService service = new AttachmentService(uploads, conversations, storage, barrier,
            Clock.fixed(START.plusSeconds(60), ZoneOffset.UTC));
        var barrierMvc = mvcFor(service);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<Integer> status = pool.submit(() -> barrierMvc.perform(
                    multipart("/api/conversations/" + conversationId + "/attachments")
                        .file(new MockMultipartFile("file", "racing.txt", "application/octet-stream",
                            text("published after the move?")))
                        .header("X-CSRF-Token", CSRF)
                        .header("Idempotency-Key", "racing-upload")
                        .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor))
                .andReturn().getResponse().getStatus());
            assertTrue(staged.await(10, TimeUnit.SECONDS), "the upload reached its final transaction");
            new ConversationLifecycleService(jdbc, transactions, conversations).trash(conversationId);
            release.countDown();
            assertEquals(404, status.get(20, TimeUnit.SECONDS),
                "the publish transaction rechecks the conversation and refuses");
        } finally {
            pool.shutdownNow();
            release.countDown();
        }
        assertEquals(0, rows("select count(*) from attachment_upload"), "no READY row was written");
        assertTrue(storedFileNames().isEmpty(), "no file was published; only staging was discarded");
    }

    /**
     * The recycle bin's promise for uploads: a READY draft and a bound file both survive the sweep while
     * the conversation is trashed, stay unreadable through every content route, and come back on restore.
     * The sweep is the real hourly job with a controlled clock; no production directory is touched.
     */
    @Test
    void trashingKeepsReadyDraftsAndBoundFilesThroughTheSweepUntilRestore() throws Exception {
        byte[] draftBytes = text("a draft of a trashed conversation");
        byte[] boundBytes = text("a file a trashed conversation already sent");
        UUID draftId = uploadedId(upload("trashed-draft", "draft.txt", draftBytes));
        UUID boundId = uploadedId(upload("trashed-bound", "sent.txt", boundBytes));
        UUID runId = admit(projectId, conversationId, "trashed-run", "", List.of(boundId));
        jdbc.update("update task_run set state='ENDED', end_reason='COMPLETED', ended_at=now() where run_id=?", runId);

        AttachmentService service = at(START.plusSeconds(3600));
        assertEquals(200, metadataStatus(service, draftId));
        assertEquals(200, contentStatus(service, boundId));

        new ConversationLifecycleService(jdbc, transactions, conversations).trash(conversationId);
        assertEquals(404, metadataStatus(service, draftId), "a trashed conversation's draft is not content");
        assertEquals(404, contentStatus(service, boundId), "a trashed conversation's history is not content");
        assertEquals(404, upload("trashed-draft", "draft.txt", draftBytes).getResponse().getStatus(),
            "a READY upload key cannot replay a draft into the recycle bin");
        assertEquals("READY", attachmentStatus(draftId), "the refused replay changed no row");

        at(START.plusSeconds(25 * 3600)).gcExpired();

        assertEquals("READY", attachmentStatus(draftId), "an unbound draft in the bin is not collected");
        assertEquals("READY", attachmentStatus(boundId), "a bound file in the bin is not collected");
        assertArrayEquals(draftBytes, Files.readAllBytes(pathOf(draftId)));
        assertArrayEquals(boundBytes, Files.readAllBytes(pathOf(boundId)));

        new ConversationLifecycleService(jdbc, transactions, conversations).restore(conversationId);
        AttachmentService restored = at(START.plusSeconds(26 * 3600));
        assertEquals(200, metadataStatus(restored, draftId), "restore makes the draft readable again");
        assertEquals(200, contentStatus(restored, boundId), "restore makes the sent file readable again");
        MvcResult replayed = upload("trashed-draft", "draft.txt", draftBytes);
        assertEquals(200, replayed.getResponse().getStatus(),
            "restore makes the same READY key a replay again, not a new run");
        assertEquals(draftId, uploadedIdAllowStatus(replayed, 200),
            "the replay returns the same stored draft id");
        assertEquals(1, rows("select count(*) from task_run where conversation_id=?", conversationId),
            "restore does not start another run");
    }

    /**
     * An upload bound to a QUEUED run is not a draft: a fresh process sweeping the directory a day later
     * must leave it alone, while an abandoned draft of the same actor is collected. The sweep must also not
     * disturb the queue itself — the run is still the head of the project FIFO.
     */
    @Test
    void aRestartCollectsOnlyTheAbandonedDraftAndKeepsTheQueuedRunsFile() throws Exception {
        byte[] kept = text("the file of a queued run");
        UUID keptId = uploadedId(upload("queued-kept", "kept.txt", kept));
        UUID draftId = uploadedId(upload("abandoned", "draft.txt", text("never sent")));
        UUID runId = admit(projectId, conversationId, "queued-run", "", List.of(keptId));
        assertEquals("QUEUED", runState(runId));
        assertEquals(runId, boundRun(keptId));

        // The process is replaced: new service, new storage object, same database and same directory.
        AttachmentService restarted = at(START.plusSeconds(3600));
        assertEquals(200, metadataStatus(restarted, draftId), "a draft is still addressable after a restart");
        assertEquals(200, metadataStatus(restarted, keptId), "a bound upload is still addressable after a restart");
        assertEquals(runId, runs.headQueued(projectId).orElseThrow().runId(),
            "the queued run survived the restart as the head of the project FIFO");

        at(START.plusSeconds(25 * 3600)).gcExpired();

        assertEquals("READY", attachmentStatus(keptId), "a bound row is never a draft to collect");
        assertEquals("DELETED", attachmentStatus(draftId), "an abandoned draft past 24 hours is collected");
        assertEquals(List.of("kept.txt"), storedFileNames(), "only the sent file is left on disk");
        assertArrayEquals(kept, Files.readAllBytes(pathOf(keptId)), "the queued run's bytes are unchanged");
        assertNoReadyRowWithoutItsFile();
        assertEquals(1, rows("select count(*) from attachment where run_id=?", runId),
            "the restart and the sweep did not touch the run's reference");
        var delivered = RunAttachments.resolve(references.listByRun(runId), root, "codex");
        assertEquals(1, delivered.size(), "the file still passes the pre-launch check");
        assertEquals(START.plusSeconds(86_400), expiresAt(draftId),
            "the draft's deadline was the design's 24 hours");
        assertEquals(1, rows("select count(*) from task_run"), "the sweep wrote no run");
    }

    /**
     * The other half of the restart rule: a draft that is only hours old stays readable through the
     * restart, and its own deadline — not a restart — is what ends it.
     */
    @Test
    void aDraftIsReadableThroughARestartAndIsCollectedOnlyAtItsDeadline() throws Exception {
        byte[] body = text("an unsent draft");
        UUID id = uploadedId(upload("draft-boundary", "notes.txt", body));

        AttachmentService restarted = at(START.plusSeconds(23 * 3600));
        assertEquals(200, metadataStatus(restarted, id), "a draft is readable after a restart");
        assertEquals(200, contentStatus(restarted, id), "its bytes are readable after a restart");
        restarted.gcExpired();
        assertEquals("READY", attachmentStatus(id), "a draft inside its 24 hours is not collected");
        assertEquals(List.of("notes.txt"), storedFileNames());

        at(START.plusSeconds(24 * 3600)).gcExpired();

        assertEquals("DELETED", attachmentStatus(id), "the deadline itself collects the draft");
        assertTrue(storedFileNames().isEmpty(), "the collected draft's file is removed");
    }

    /**
     * Long WAITING: a run parked on a native decision can outlive the draft deadline by weeks. Its file is
     * history, not a draft, so neither the sweep nor DELETE may remove it, and the pre-launch resolver must
     * still prove the bytes when the run is finally allowed to start.
     */
    @Test
    void aWaitingRunThatOutlivesTheDraftTtlKeepsItsFileUntilItStarts() throws Exception {
        byte[] body = text("the bytes a waiting run will send");
        UUID id = uploadedId(upload("waiting", "waiting.txt", body));
        UUID runId = admit(projectId, conversationId, "waiting-run", "decide this", List.of(id));
        assertTrue(runs.markStarted(runId), "the run is handed execution");
        assertTrue(runs.markWaiting(runId), "the run parks on a native decision");
        // The deadline passed while the run was waiting. Expiry alone must never decide about a bound row.
        jdbc.update("update attachment_upload set expires_at=? where upload_id=?",
            Timestamp.from(START.minusSeconds(3600)), id);

        at(START.plusSeconds(30L * 24 * 3600)).gcExpired();

        assertEquals("READY", attachmentStatus(id), "a waiting run's file is not a draft");
        assertEquals("WAITING", runState(runId), "the run is still waiting");
        assertArrayEquals(body, Files.readAllBytes(pathOf(id)), "the file is byte-for-byte what was admitted");
        assertEquals(409, deleteStatus(id), "DELETE refuses a bound attachment");
        assertEquals("READY", attachmentStatus(id), "the refused DELETE changed no row");
        assertArrayEquals(body, Files.readAllBytes(pathOf(id)), "and removed no file");

        assertTrue(runs.markRunning(runId), "the decision arrived and the run starts again");
        var delivered = RunAttachments.resolve(references.listByRun(runId), root, "codex");
        assertEquals(1, delivered.size(), "the bytes are still the admitted ones at launch");
        assertEquals(pathOf(id).toString(), delivered.getFirst().controlledPath());
        assertArrayEquals(body, Files.readAllBytes(Path.of(delivered.getFirst().controlledPath())));
    }

    /**
     * Deleting a project removes its console history, so its bytes go with it: the drafts of every
     * conversation, the files a run already sent, the rows, and nothing of another project that shares the
     * same root. The project directory itself is the user's work and is never touched.
     */
    @Test
    void deletingAProjectRemovesItsDraftAndBoundFilesAndNoOtherProjects() throws Exception {
        UUID secondConversation = createConversation(projectId, "the same project, another chat");
        UUID boundId = uploadedId(upload("a-bound", "bound.txt", text("sent from project A")));
        UUID boundRun = admit(projectId, conversationId, "a-bound-run", "", List.of(boundId));
        finish(boundRun);
        UUID draftId = uploadedId(upload(secondConversation, "a-draft", "draft.txt", text("draft of A")));
        Path boundFile = pathOf(boundId);
        Path draftFile = pathOf(draftId);

        UUID otherProject = createProject("the other project");
        UUID otherConversation = createConversation(otherProject, "the other chat");
        UUID otherBound = uploadedId(upload(otherConversation, "b-bound", "kept.txt", text("kept")));
        UUID otherDraft = uploadedId(upload(otherConversation, "b-draft", "also-kept.txt", text("also")));
        UUID otherRun = admit(otherProject, otherConversation, "b-run", "", List.of(otherBound));
        finish(otherRun);
        Path workspace = Path.of(jdbc.queryForObject(
            "select canonical_directory from project where project_id=?", String.class, projectId));
        assertEquals(4, storedFileNames().size());

        deletions.delete(projectId);

        assertTrue(new ProjectRepository(jdbc).find(projectId).isEmpty(), "the project row is gone");
        assertEquals(0, rows("select count(*) from conversation where project_id=?", projectId));
        assertEquals(0, rows("select count(*) from task_run where project_id=?", projectId));
        assertEquals(0, rows("select count(*) from attachment_upload where conversation_id in (?,?)",
            conversationId, secondConversation), "both conversations of the project lost their uploads");
        assertFalse(Files.exists(boundFile), "a sent file goes with the history it belongs to");
        assertFalse(Files.exists(draftFile), "an unbound draft of the deleted project is collected too");
        assertEquals(0, rows("select count(*) from attachment where run_id=?", boundRun),
            "the reference rows cascade with the run, so no row survives without a file");

        assertTrue(Files.isDirectory(workspace), "the project directory is the user's work: never deleted");
        assertEquals(List.of("also-kept.txt", "kept.txt"), storedFileNames(),
            "the other project's files are untouched");
        assertEquals("READY", attachmentStatus(otherBound));
        assertEquals("READY", attachmentStatus(otherDraft));
        assertArrayEquals(text("kept"), Files.readAllBytes(pathOf(otherBound)));
        assertEquals(200, contentStatus(mvc, otherConversation, otherBound), "the other project still serves its file");
        assertEquals(1, rows("select count(*) from attachment where run_id=?", otherRun));
        assertNoReadyRowWithoutItsFile();

        var again = assertThrows(RepositoryException.class, () -> deletions.delete(projectId),
            "deleting a project twice answers NOT_FOUND, like any other absent row");
        assertEquals(ErrorCode.NOT_FOUND, again.code());
        assertEquals(2, storedFileNames().size(), "the refused second delete removed nothing");
    }

    /**
     * The delete must not be able to run ahead of the queue: a project with a queued (or running) run is
     * refused before anything is claimed or unlinked, so a live turn never loses its bytes.
     */
    @Test
    void aProjectDeleteRefusedByAnOpenRunDeletesNoFiles() throws Exception {
        UUID id = uploadedId(upload("still-needed", "needed.txt", text("still needed")));
        UUID runId = admit(projectId, conversationId, "open-run", "queued turn", List.of(id));
        assertEquals("QUEUED", runState(runId));

        var refused = assertThrows(RepositoryException.class, () -> deletions.delete(projectId));

        assertEquals(ErrorCode.STATE_CONFLICT, refused.code());
        assertEquals("READY", attachmentStatus(id), "the refusal happened before any row was claimed");
        assertEquals(1, rows("select count(*) from attachment_upload"));
        assertEquals(1, storedFileNames().size(), "nothing was unlinked");
        assertEquals(1, rows("select count(*) from task_run"));
        RunAttachments.resolve(references.listByRun(runId), root, "codex");
    }

    /**
     * A referenced file is not a draft, whatever its {@code expires_at} says: DELETE refuses it and the
     * sweep — run months later — still does not select it. The reference and the bytes keep agreeing.
     */
    @Test
    void aReferencedFileIsRefusedByDeleteAndNeverCollectedPastItsDeadline() throws Exception {
        byte[] body = text("this file is history");
        UUID id = uploadedId(upload("history", "history.txt", body));
        UUID runId = admit(projectId, conversationId, "history-run", "keep this", List.of(id));
        jdbc.update("update attachment_upload set expires_at=? where upload_id=?",
            Timestamp.from(START.minusSeconds(86_400)), id);

        MvcResult refusedDelete = mvc.perform(delete(attachmentRoute(id))
            .header("X-CSRF-Token", CSRF).requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor)).andReturn();
        assertEquals(409, refusedDelete.getResponse().getStatus());
        assertEquals("STATE_CONFLICT",
            JSON.readTree(refusedDelete.getResponse().getContentAsString()).path("code").asString());

        at(START.plusSeconds(400L * 24 * 3600)).gcExpired();

        assertEquals("READY", attachmentStatus(id), "a referenced row is never a sweeper candidate");
        assertArrayEquals(body, Files.readAllBytes(pathOf(id)), "the file is still there, byte for byte");
        assertEquals(1, rows("select count(*) from attachment where run_id=?", runId));
        assertEquals(id, jdbc.queryForObject("select upload_id from attachment where run_id=?", UUID.class, runId));
        RunAttachments.resolve(references.listByRun(runId), root, "codex");
    }

    /**
     * The one race the design calls out: the hourly sweep claims an expired draft at the same moment an
     * admission binds it. Exactly one wins, and neither order may leave a READY/bound row whose file is
     * gone — the sweep's claim is the only writer allowed to unlink, and admission re-reads the row under
     * the lock the claim took.
     */
    @Test
    void aConcurrentAdmissionAndSweepNeverLeaveABoundRowWithoutItsFile() throws Exception {
        int rounds = 10;
        for (int round = 0; round < rounds; round++) {
            int index = round;
            byte[] body = text("race round " + index);
            UUID id = uploadedId(upload("race-" + index, "race-" + index + ".txt", body));
            UUID runId = UUID.randomUUID();
            var barrier = new CyclicBarrier(2);
            var admission = new AtomicReference<Object>();
            var sweepFailure = new AtomicReference<Throwable>();

            Thread binder = new Thread(() -> {
                try {
                    barrier.await();
                    admission.set(signed.admit(journal, new RunJournal.Admission(runId, projectId, conversationId,
                        "", selection(), "race-admit-" + index, "unit-" + runId, null, actor.toString(), List.of(id))));
                } catch (RepositoryException refused) {
                    admission.set(refused);
                } catch (Exception unexpected) {
                    admission.set(unexpected);
                }
            }, "attachment-binder-" + index);
            Thread sweeper = new Thread(() -> {
                try {
                    barrier.await();
                    at(START.plusSeconds(30 * 3600)).gcExpired();
                } catch (Throwable failed) {
                    sweepFailure.set(failed);
                }
            }, "attachment-sweeper-" + index);

            binder.start();
            sweeper.start();
            binder.join(30_000);
            sweeper.join(30_000);
            assertFalse(binder.isAlive(), "the admission thread finished");
            assertFalse(sweeper.isAlive(), "the sweep thread finished");
            assertNull(sweepFailure.get(), "the sweep itself must not fail: " + sweepFailure.get());

            Object outcome = admission.get();
            if (outcome instanceof RunJournal.Reservation won) {
                assertEquals(runId, won.runId());
                assertEquals("READY", attachmentStatus(id), "the binder won: the row is still READY");
                assertEquals(runId, boundRun(id));
                assertTrue(Files.isRegularFile(pathOf(id)), "the binder won: the file must still exist");
                assertArrayEquals(body, Files.readAllBytes(pathOf(id)));
                assertEquals(1, rows("select count(*) from attachment where run_id=?", runId));
                assertEquals(1, rows("select count(*) from task_run where run_id=?", runId));
                RunAttachments.resolve(references.listByRun(runId), root, "codex");
            } else {
                assertTrue(outcome instanceof RepositoryException,
                    "an admission either binds or is refused as not-ready, got: " + outcome);
                assertEquals(ErrorCode.ATTACHMENT_NOT_READY, ((RepositoryException) outcome).code(),
                    "the sweep won: the row the admission locked was already claimed");
                assertEquals("DELETED", attachmentStatus(id), "the winner finished the deletion it claimed");
                assertFalse(Files.exists(pathOf(id)), "the sweep won: the file is gone");
                assertEquals(0, rows("select count(*) from task_run where run_id=?", runId),
                    "a refused admission writes no run");
                assertEquals(0, rows("select count(*) from attachment where upload_id=?", id),
                    "and no run-local reference");
            }
            assertNoReadyRowWithoutItsFile();
        }
        assertEquals(0, rows("select count(*) from attachment_upload where status='DELETING'"),
            "no row is left claimed when both transactions are done");
    }

    /** Every row that claims READY must name a file that exists: the invariant all the above protect. */
    private void assertNoReadyRowWithoutItsFile() {
        List<String> keys = jdbc.queryForList(
            "select storage_key from attachment_upload where status='READY'", String.class);
        for (String key : keys)
            assertTrue(Files.isRegularFile(Path.of(key)), "a READY row names a file that is really there");
        for (String key : jdbc.queryForList("select storage_key from attachment", String.class))
            assertTrue(Files.isRegularFile(Path.of(key)),
                "a run reference names a file that is really there");
    }

    private AttachmentService at(Instant instant) {
        return new AttachmentService(uploads, conversations, storage, transactions,
            Clock.fixed(instant, ZoneOffset.UTC));
    }

    private MockMvc mvcFor(AttachmentService service) {
        return MockMvcBuilders.standaloneSetup(new AttachmentController(service))
            .setControllerAdvice(new ContractErrorAdvice())
            .setMessageConverters(new ResourceHttpMessageConverter(),
                new JacksonJsonHttpMessageConverter(JsonMapper.builder().build()))
            .build();
    }

    private UUID createProject(String name) throws IOException {
        UUID id = UUID.randomUUID();
        Path directory = Path.of("target", "attachment-retention-workspace", UUID.randomUUID().toString())
            .toAbsolutePath().normalize();
        Files.createDirectories(directory);
        temporary.add(directory);
        new ProjectRepository(jdbc).insert(id, name, directory.toString(), null, "codex", null);
        new ProviderCatalogRepository(jdbc).upsert("codex", id.toString(), "test", "model-list",
            JSON.readTree("""
                {"models":[{"id":"attachment-model","default":true,
                    "thoughtLevels":[{"id":"low","default":true}]}],
                 "thoughtLevels":[{"id":"low","default":true}]}
                """));
        return id;
    }

    private UUID createConversation(UUID project, String title) {
        UUID id = UUID.randomUUID();
        signed.conversation(id, project, "codex", title, null);
        return id;
    }

    private MvcResult upload(String key, String fileName, byte[] content) throws Exception {
        return upload(conversationId, key, fileName, content);
    }

    private MvcResult upload(UUID conversation, String key, String fileName, byte[] content) throws Exception {
        return mvc.perform(multipart("/api/conversations/" + conversation + "/attachments")
                .file(new MockMultipartFile("file", fileName, "application/octet-stream", content))
                .header("X-CSRF-Token", CSRF)
                .header("Idempotency-Key", key)
                .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor))
            .andReturn();
    }

    private UUID uploadedId(MvcResult result) throws Exception {
        String body = result.getResponse().getContentAsString();
        assertEquals(201, result.getResponse().getStatus(), "unexpected status; body=" + body);
        return UUID.fromString(JSON.readTree(body).path("attachmentId").asString());
    }

    private UUID uploadedIdAllowStatus(MvcResult result, int status) throws Exception {
        String body = result.getResponse().getContentAsString();
        assertEquals(status, result.getResponse().getStatus(), "unexpected status; body=" + body);
        return UUID.fromString(JSON.readTree(body).path("attachmentId").asString());
    }

    private UUID admit(UUID project, UUID conversation, String key, String text, List<UUID> attachmentIds) {
        UUID runId = UUID.randomUUID();
        signed.admit(journal, new RunJournal.Admission(runId, project, conversation, text, selection(), key,
            "unit-" + runId, null, actor.toString(), attachmentIds));
        return runId;
    }

    /** A completed turn: only then does the project delete accept that its history is over. */
    private void finish(UUID runId) {
        assertTrue(runs.settle(runId, RunEndReason.COMPLETED, null).isPresent(), "the run settled");
    }

    private int metadataStatus(AttachmentService service, UUID uploadId) {
        try {
            return mvcFor(service).perform(get(attachmentRoute(uploadId))
                    .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor))
                .andReturn().getResponse().getStatus();
        } catch (Exception unperformable) {
            throw new AssertionError("the metadata route could not be performed", unperformable);
        }
    }

    private int contentStatus(AttachmentService service, UUID uploadId) {
        try {
            return mvcFor(service).perform(get(attachmentRoute(uploadId) + "/content")
                    .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor))
                .andReturn().getResponse().getStatus();
        } catch (Exception unperformable) {
            throw new AssertionError("the content route could not be performed", unperformable);
        }
    }

    private int contentStatus(MockMvc mvc, UUID conversation, UUID uploadId) throws Exception {
        return mvc.perform(get("/api/conversations/" + conversation + "/attachments/" + uploadId + "/content")
                .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor))
            .andReturn().getResponse().getStatus();
    }

    private int deleteStatus(UUID uploadId) throws Exception {
        return mvc.perform(delete(attachmentRoute(uploadId))
                .header("X-CSRF-Token", CSRF)
                .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor))
            .andReturn().getResponse().getStatus();
    }

    private String attachmentRoute(UUID uploadId) {
        return "/api/conversations/" + conversationId + "/attachments/" + uploadId;
    }

    private String attachmentStatus(UUID uploadId) {
        return jdbc.queryForObject("select status from attachment_upload where upload_id=?", String.class, uploadId);
    }

    private UUID boundRun(UUID uploadId) {
        return jdbc.queryForObject("select bound_run_id from attachment_upload where upload_id=?", UUID.class, uploadId);
    }

    private Instant expiresAt(UUID uploadId) {
        return jdbc.queryForObject("select expires_at from attachment_upload where upload_id=?",
            Timestamp.class, uploadId).toInstant();
    }

    private String runState(UUID runId) {
        return jdbc.queryForObject("select state from task_run where run_id=?", String.class, runId);
    }

    private Path pathOf(UUID uploadId) {
        return Path.of(jdbc.queryForObject(
            "select storage_key from attachment_upload where upload_id=?", String.class, uploadId));
    }

    private List<String> storedFileNames() throws IOException {
        if (!Files.isDirectory(root)) return List.of();
        try (var paths = Files.walk(root)) {
            return paths.filter(Files::isRegularFile)
                .map(path -> path.getFileName().toString()).sorted().toList();
        }
    }

    private int rows(String sql, Object... arguments) {
        Integer total = jdbc.queryForObject(sql, Integer.class, arguments);
        return total == null ? 0 : total;
    }

    private static byte[] text(String value) { return value.getBytes(StandardCharsets.UTF_8); }

    private static tools.jackson.databind.JsonNode selection() {
        return JSON.readTree("""
            {"providerId":"codex","model":"attachment-model","thoughtLevel":"low"}
            """);
    }

    private static void deleteTree(Path directory) throws Exception {
        if (!Files.exists(directory)) return;
        try (var paths = Files.walk(directory)) {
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
