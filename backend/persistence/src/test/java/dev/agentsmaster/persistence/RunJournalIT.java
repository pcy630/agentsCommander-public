package dev.agentsmaster.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.agentsmaster.adapter_api.EofState;
import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.domain.RunEndReason;
import dev.agentsmaster.persistence.workflow.authority.AuthenticatedServerSessionRef;
import dev.agentsmaster.persistence.workflow.authority.CurrentTransactionConnection;
import dev.agentsmaster.persistence.workflow.authority.HostSessionAuthority;
import dev.agentsmaster.persistence.workflow.authority.JdbcSessionHostSessionAuthority;
import dev.agentsmaster.persistence.workflow.authority.ServerSessionAttributes;
import dev.agentsmaster.persistence.workflow.authority.VerifiedHostAuthority;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.core.serializer.support.SerializingConverter;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link RunJournal} against the real schema: the three invariants of the card that no in-memory fake can
 * prove, because each one is enforced by a constraint rather than by Java code.
 *
 * <ul>
 *   <li>I1 — a terminal write happens once and late frames add no revision; the {@code where} clause owns
 *       it, so a late caller cannot reopen a run.</li>
 *   <li>I4 — the idempotency key, not a pre-check, decides that a submit happened once, including two
 *       concurrent submits.</li>
 *   <li>Rollback — revisions are allocated inside the writing transaction, so an aborted write leaves no
 *       hole for a reconnecting reader to fall into.</li>
 * </ul>
 */
class RunJournalIT {

    private static JdbcTemplate admin;
    private static JdbcTemplate jdbc;
    private static String schema;
    private static DriverManagerDataSource source;
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Instant WHEN = Instant.parse("2026-10-21T02:00:00Z");

    private RunJournal journal;
    private TaskRunRepository runs;
    private ProjectRepository projects;
    private UUID projectId;
    private UUID conversationId;
    private TransactionTemplate transactions;
    private OrdinarySourceRepository ordinary;
    private final UUID actor=UUID.randomUUID();
    private record FixtureRef(UUID actorId,long credentialGeneration,String sessionId,long expiresAtEpochMillis)
        implements AuthenticatedServerSessionRef { }
    private HostSessionAuthority authority;
    private long fixtureExpiry;
    private FixtureRef fixtureRef() { return new FixtureRef(actor,1,"journal-storage-fixture",fixtureExpiry); }

    private void installAuthorityFixture() {
        fixtureExpiry=System.currentTimeMillis()+60_000;
        jdbc.update("""
            insert into console_administrator(singleton,actor_id,password_hash,totp_ciphertext,enabled,credential_generation)
            values (true,?,'fixture','fixture',true,1)
            on conflict(singleton) do update set actor_id=excluded.actor_id,enabled=true,credential_generation=1
            """, actor);
        jdbc.update("delete from spring_session");
        long now=System.currentTimeMillis();
        jdbc.update("""
            insert into spring_session(primary_id,session_id,creation_time,last_access_time,
                max_inactive_interval,expiry_time,principal_name) values (?,?,?,?,1800,?,?)
            """, "journal-storage-fixture","journal-storage-fixture",now,now,fixtureExpiry,actor.toString());
        var converter=new SerializingConverter();
        jdbc.update("insert into spring_session_attributes(session_primary_id,attribute_name,attribute_bytes) values (?,?,?)",
            "journal-storage-fixture",ServerSessionAttributes.ACTOR,converter.convert(actor));
        jdbc.update("insert into spring_session_attributes(session_primary_id,attribute_name,attribute_bytes) values (?,?,?)",
            "journal-storage-fixture",ServerSessionAttributes.GENERATION,converter.convert(1L));
        jdbc.update("insert into spring_session_attributes(session_primary_id,attribute_name,attribute_bytes) values (?,?,?)",
            "journal-storage-fixture",ServerSessionAttributes.EXPIRES,converter.convert(fixtureExpiry));
        authority=new JdbcSessionHostSessionAuthority(jdbc);
    }

    @BeforeAll
    static void database() {
        String url = required("AGENTSMASTER_TEST_JDBC_URL");
        String user = required("AGENTSMASTER_TEST_JDBC_USER");
        String password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        assertEquals("180006", admin.queryForObject("show server_version_num", String.class));
        schema = "journal_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + schema);
        source = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema,
            user, password);
        jdbc = new JdbcTemplate(source);
        Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
    }

    @AfterAll
    static void cleanup() {
        if (schema != null) admin.execute("drop schema " + schema + " cascade");
    }

    @BeforeEach
    void fixture() {
        transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
        installAuthorityFixture();
        // Source and identity facts cannot be broadly TRUNCATEd. Delete the
        // per-project source chain and its tasks in the same transaction.
        transactions.executeWithoutResult(status->{
            jdbc.query("select wf_delete_project_ordinary_sources(project_id) from project",
                (org.springframework.jdbc.core.ResultSetExtractor<Void>) rs->null);
            jdbc.update("delete from event");
            jdbc.update("delete from message");
            jdbc.update("delete from task_run");
            jdbc.update("delete from conversation");
            jdbc.update("delete from project");
        });
        journal = new RunJournal(jdbc, transactions);
        ordinary = new OrdinarySourceRepository(jdbc);
        runs = new TaskRunRepository(jdbc);
        projects = new ProjectRepository(jdbc);
        projectId = UUID.randomUUID();
        projects.insert(projectId, "alpha", "/srv/alpha", null, "codex", null);
        conversationId = UUID.randomUUID();
        transactions.executeWithoutResult(status->{
            var current=CurrentTransactionConnection.capture(source);
            var scope=ordinary.begin(current,projectId,authority,fixtureRef());
            ordinary.createConversation(current,scope,conversationId,"codex","alpha chat",
                ConversationRepository.TitleSource.PLACEHOLDER,null);
        });
        // These journal/queue cases exercise the pre-existing execution semantics; first-turn catalog
        // validation is covered by ConversationExecutionLockIT.
        jdbc.update("update conversation set execution_state='LEGACY' where conversation_id=?", conversationId);
    }

    /**
     * The explicit claim: since R02 the send intent only confirms a claimed run, so a fixture that wants
     * a running turn states the started fact instead of relying on an implicit promotion.
     */
    private void claim(RunJournal.Reservation reservation) {
        assertTrue(runs.markStarted(reservation.runId()));
        assertTrue(journal.beginSend(reservation.runId()));
    }

    private RunJournal.Reservation submit(String key) {
        return submit(key, "do the thing");
    }

    private RunJournal.Reservation submit(String key, String text) {
        return reserve(projectId, conversationId, text, JSON.createObjectNode(), key,
            "agentsmaster-run-" + UUID.randomUUID());
    }

    // This is a storage fixture, not a real Host authentication proof.
    private RunJournal.Reservation reserve(UUID project,UUID conversation,String text,tools.jackson.databind.JsonNode selection,
                                           String key,String unit) {
        UUID run=UUID.randomUUID();
        return transactions.execute(status->{
            var current=CurrentTransactionConnection.capture(source);
            var scope=ordinary.begin(current,project,authority,fixtureRef());
            return journal.admitOrdinary(current,scope,new RunJournal.Admission(run,project,conversation,text,
                selection,key,unit,null,actor.toString(),List.of()));
        });
    }

    private RunJournal.EventDraft draft(String type) {
        return new RunJournal.EventDraft(UUID.randomUUID(), type, WHEN, JSON.createObjectNode().put("text", type));
    }

    private RunJournal.EventDraft text(String value) {
        return new RunJournal.EventDraft(UUID.randomUUID(), RunEventRepository.TEXT_DELTA, WHEN,
            JSON.createObjectNode().put("text", value));
    }

    @Test
    void aSubmitWritesOneRunAndOneUserMessageAtTheAllocatedPosition() {
        var reservation = submit("idem-1");

        assertFalse(reservation.replay());
        assertEquals(1, reservation.admissionSeq());
        var run = journal.run(reservation.runId()).orElseThrow();
        assertEquals(TaskRunRepository.QUEUED, run.state());
        assertEquals("do the thing", run.userText());

        var message = jdbc.queryForMap("select role,body,ordinal,run_revision from message where run_id=?",
            reservation.runId());
        assertEquals("user", message.get("role"));
        assertEquals(1L, ((Number) message.get("ordinal")).longValue());
        assertEquals(null, message.get("run_revision"), "the user message exists before any event");
    }

    /** The row a conversation is, read back by the same repository the console reads. */
    private ConversationRepository.Conversation conversation() {
        return new ConversationRepository(jdbc).find(conversationId).orElseThrow();
    }

    @Test
    void theFirstAcceptedMessageNamesTheConversationWithItsFirstTenCodePoints() {
        assertEquals(ConversationRepository.TitleSource.PLACEHOLDER, conversation().titleSource());

        submit("idem-title-1", "帮我修复这个报错并补一个回归测试");

        assertEquals("帮我修复这个报错并补", conversation().title(),
            "ten code points, no ellipsis, whitespace folded");
        assertEquals(ConversationRepository.TitleSource.AUTO, conversation().titleSource());
    }

    @Test
    void aLaterMessageNeverRenamesTheConversation() {
        submit("idem-title-1", "帮我修复这个报错并补一个回归测试");
        submit("idem-title-2", "再补一个断言");

        assertEquals("帮我修复这个报错并补", conversation().title());
    }

    @Test
    void aConversationSomebodyAlreadyNamedIsNotRenamed() {
        new ConversationRepository(jdbc).retitle(conversationId, "发布前的检查", ConversationRepository.TitleSource.MANUAL);

        submit("idem-title-1", "帮我修复这个报错并补一个回归测试");

        assertEquals("发布前的检查", conversation().title());
        assertEquals(ConversationRepository.TitleSource.MANUAL, conversation().titleSource());
    }

    @Test
    void aReplayDoesNotRenameTheConversationAgain() {
        submit("idem-title-1", "帮我修复这个报错并补一个回归测试");
        new ConversationRepository(jdbc).retitle(conversationId, "手工改过的名字", ConversationRepository.TitleSource.MANUAL);

        var replay = submit("idem-title-1", "帮我修复这个报错并补一个回归测试");

        assertTrue(replay.replay());
        assertEquals("手工改过的名字", conversation().title());
    }

    /**
     * A message that folds to nothing is refused, and the refusal leaves the placeholder untouched.
     *
     * <p>Admission refuses a turn with neither text nor a file, so this is the boundary the naming rule
     * actually has: a blank message with no attachment never reaches the title step, and a rolled-back
     * admission writes neither a run nor a name. (An attachment-only turn is admitted and named after its
     * file; that path is covered by {@code AttachmentAdmissionIT}.)
     */
    @Test
    void aBlankMessageIsRefusedAndKeepsThePlaceholder() {
        assertThrows(RepositoryException.class, () -> submit("idem-title-1", "   \n\t "));

        assertEquals("alpha chat", conversation().title(), "a refused admission renames nothing");
        assertEquals(ConversationRepository.TitleSource.PLACEHOLDER, conversation().titleSource(),
            "there is nothing to name the conversation with, so it stays unnamed");
        assertEquals(0, count("task_run"), "a refused admission writes no run");
    }

    @Test
    void aReplayOfTheSameKeyReturnsTheOriginalRunAndWritesNothing() {
        var first = submit("idem-1");
        var second = submit("idem-1");

        assertFalse(first.replay());
        assertTrue(second.replay());
        assertEquals(first.runId(), second.runId());
        assertEquals(1, count("task_run"));
        assertEquals(1, count("message"), "a replay must not append a second user message");
        assertEquals(0, count("event"));
    }

    @Test
    void sameKeyDifferentRequestConflicts() {
        var first = submit("idem-1");

        // Same key, different text.
        var differentText = assertThrows(RepositoryException.class, () ->
            reserve(projectId, conversationId, "something else", JSON.createObjectNode(), "idem-1",
                "agentsmaster-run-" + UUID.randomUUID()));
        assertEquals(ErrorCode.STATE_CONFLICT, differentText.code());

        // Same key, different execution choice: the model is a user field of the frozen request.
        var differentModel = assertThrows(RepositoryException.class, () ->
            reserve(projectId, conversationId, "do the thing",
                JSON.createObjectNode().put("model", "gpt-5-codex"), "idem-1",
                "agentsmaster-run-" + UUID.randomUUID()));
        assertEquals(ErrorCode.STATE_CONFLICT, differentModel.code());

        // Same key, different thinking effort: it is a user field too, so it cannot be answered as a replay
        // of a run that froze another effort.
        var differentEffort = assertThrows(RepositoryException.class, () ->
            reserve(projectId, conversationId, "do the thing",
                JSON.createObjectNode().put("thoughtLevel", "high"), "idem-1",
                "agentsmaster-run-" + UUID.randomUUID()));
        assertEquals(ErrorCode.STATE_CONFLICT, differentEffort.code());

        // The same request still replays: an unchanged default is not a new intent.
        var replay = reserve(projectId, conversationId, "do the thing", JSON.createObjectNode(),
            "idem-1", "agentsmaster-run-" + UUID.randomUUID());
        assertTrue(replay.replay());
        assertEquals(first.runId(), replay.runId());
        assertEquals(1, count("task_run"), "a refused conflict writes nothing");
        assertEquals(1, count("message"));
    }

    @Test
    void twoConcurrentSubmitsOfOneKeyProduceExactlyOneRun() throws Exception {
        var start = new CountDownLatch(1);
        var results = new java.util.concurrent.ConcurrentLinkedQueue<RunJournal.Reservation>();
        var failures = new java.util.concurrent.ConcurrentLinkedQueue<Throwable>();
        try (var pool = Executors.newFixedThreadPool(2)) {
            for (int index = 0; index < 2; index++) {
                pool.submit(() -> {
                    try {
                        start.await();
                        results.add(submit("idem-concurrent"));
                    } catch (Throwable failure) {
                        failures.add(failure);
                    }
                    return null;
                });
            }
            start.countDown();
            pool.shutdown();
            assertTrue(pool.awaitTermination(20, TimeUnit.SECONDS));
        }

        assertTrue(failures.isEmpty(), failures.toString());
        assertEquals(2, results.size());
        assertEquals(1, results.stream().map(RunJournal.Reservation::runId).distinct().count(),
            "the unique index decides, not the pre-check");
        assertEquals(1, count("task_run"));
        assertEquals(1, count("message"));
        assertEquals(1, results.stream().filter(RunJournal.Reservation::replay).count());
    }

    @Test
    void beginSendOnlyConfirmsAnAlreadyClaimedRun() {
        var reservation = submit("idem-1");

        assertFalse(journal.beginSend(reservation.runId()),
            "the send intent must never promote a queued run: admission is the queue's decision");
        var queued = journal.run(reservation.runId()).orElseThrow();
        assertEquals(TaskRunRepository.QUEUED, queued.state());
        assertNull(queued.startedAt());

        assertTrue(runs.markStarted(reservation.runId()));
        assertTrue(journal.beginSend(reservation.runId()));
        assertTrue(journal.beginSend(reservation.runId()), "a repeated attempt is still the same attempt");

        var run = journal.run(reservation.runId()).orElseThrow();
        assertEquals(TaskRunRepository.RUNNING, run.state());
        assertNotNull(run.startedAt());
    }

    @Test
    void beginSendRefusesARunOwnedByAStopRequest() {
        var reservation = submit("idem-stopped-before-send");
        assertTrue(runs.markStarted(reservation.runId()));
        assertTrue(runs.markStopping(reservation.runId()));

        assertFalse(journal.beginSend(reservation.runId()),
            "a run whose stop already won must never be handed to the native side");
    }

    @Test
    void nativeSessionReferenceIsWrittenToTheConversationAndTheRunTogether() {
        var reservation = reserve(projectId, conversationId, "do the thing",
            JSON.createObjectNode().put("providerId", "codex"), "idem-session",
            "agentsmaster-run-" + UUID.randomUUID());
        claim(reservation);

        assertTrue(journal.recordNativeSession(reservation.runId(), "native-7"));

        assertEquals("native-7", jdbc.queryForObject(
            "select native_session_ref #>> '{}' from conversation where conversation_id=?",
            String.class, conversationId), "the next turn of this chat resumes what this one opened");
        assertEquals("native-7", jdbc.queryForObject(
            "select native_session_ref #>> '{}' from task_run where run_id=?", String.class,
            reservation.runId()), "the run records what it actually ran against");
    }

    @Test
    void nativeSessionReferenceIsRefusedWhenTheTurnCannotOwnIt() {
        var ended = submit("idem-ended");
        claim(ended);
        journal.settle(ended.runId(), RunEndReason.COMPLETED, "turn/completed");
        assertFalse(journal.recordNativeSession(ended.runId(), "late-session"),
            "a finished turn may not rewrite the reference a later turn would resume");

        var foreign = reserve(projectId, conversationId, "other provider",
            JSON.createObjectNode().put("providerId", "different"), "idem-foreign",
            "agentsmaster-run-" + UUID.randomUUID());
        assertFalse(journal.recordNativeSession(foreign.runId(), "wrong-provider"),
            "a frozen provider that disagrees with the conversation is a data error, not a resume");
    }

    /**
     * RT-01: a terminal interleaving the native-session write used to commit the conversation half and lose
     * the run half, because both updates were guarded by a read that took no lock. The assertion is on the
     * committed rows, not on a commit log.
     *
     * <p>Two connections, two transactions. The terminal transaction holds this run's row lock and has
     * already marked it ended; the reference transaction starts while that lock is still held, so it must
     * wait. Whichever side wins, the two rows can only agree: either both carry the session or neither does.
     */
    @Test
    void nativeSessionAndTerminalInterleaveNeverCommitsHalfReference() throws Exception {
        var reservation = reserve(projectId, conversationId, "do the thing",
            JSON.createObjectNode().put("providerId", "codex"), "idem-interleave",
            "agentsmaster-run-" + UUID.randomUUID());
        claim(reservation);

        // The barrier is "the reference write reached the database", not "some statement did": the old
        // implementation reads the guards without a lock and then writes the conversation first, so the
        // terminal must commit exactly in that window for the defect to be reachable. A template that
        // reports the moment it issues the run-row write is that moment; the assertions below are still
        // read from the committed rows, never from the barrier's own bookkeeping.
        var observing = new ObservingJdbcTemplate(source);
        var observedJournal = new RunJournal(observing, new TransactionTemplate(
            new DataSourceTransactionManager(source)));
        var recorded = new java.util.concurrent.atomic.AtomicReference<Boolean>();
        var failure = new java.util.concurrent.atomic.AtomicReference<Throwable>();
        var worker = new Thread(() -> {
            try {
                recorded.set(observedJournal.recordNativeSession(reservation.runId(), "native-late"));
            } catch (Throwable thrown) {
                failure.set(thrown);
            }
        }, "native-session-interleave");
        try {
            var terminal = new TransactionTemplate(new DataSourceTransactionManager(source));
            terminal.executeWithoutResult(status -> {
                assertEquals(1, jdbc.update("""
                    update task_run set state='ENDED',end_reason='COMPLETED',native_outcome='turn/completed',
                        ended_at=now() where run_id=? and state<>'ENDED'""", reservation.runId()),
                    "the terminal marks the run ended before the reference transaction can proceed");
                worker.start();
                // Best effort, and deliberately not asserted: the old implementation reaches this write
                // while the terminal is uncommitted, which is the window the defect lives in; the fixed one
                // blocks on the row lock before it, so this wait ends by its own timeout and the commit
                // below is what releases the lock. Either way the rows asserted afterwards decide.
                observing.awaitRunReferenceWrite();
            });
        } finally {
            worker.join(20_000);
        }

        assertNull(failure.get(), String.valueOf(failure.get()));
        assertEquals(Boolean.FALSE, recorded.get(),
            "the reference must be refused, not committed against a terminal run");
        var run = journal.run(reservation.runId()).orElseThrow();
        assertEquals(TaskRunRepository.ENDED, run.state());
        assertNull(jdbc.queryForObject(
            "select native_session_ref #>> '{}' from task_run where run_id=?", String.class,
            reservation.runId()), "the ended run keeps no late session reference");
        assertNull(jdbc.queryForObject(
            "select native_session_ref #>> '{}' from conversation where conversation_id=?", String.class,
            conversationId), "the conversation must never point at a session whose run already ended");
        assertEquals(0, count("event"), "the refused reference writes nothing else either");
    }

    /** Reports the first write of this test's reference so the terminal can commit inside that window. */
    private static final class ObservingJdbcTemplate extends JdbcTemplate {
        private final CountDownLatch runReferenceWrite = new CountDownLatch(1);

        ObservingJdbcTemplate(javax.sql.DataSource source) {
            super(source);
        }

        @Override
        public int update(String sql, Object... args) {
            if (sql.contains("update task_run set native_session_ref")) runReferenceWrite.countDown();
            return super.update(sql, args);
        }

        boolean awaitRunReferenceWrite() {
            try {
                return runReferenceWrite.await(3, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    @Test
    void nativeSessionCommittedBeforeTheTerminalKeepsBothReferences() {
        var reservation = reserve(projectId, conversationId, "do the thing",
            JSON.createObjectNode().put("providerId", "codex"), "idem-session-first",
            "agentsmaster-run-" + UUID.randomUUID());
        claim(reservation);

        assertTrue(journal.recordNativeSession(reservation.runId(), "native-early"));
        assertTrue(journal.settle(reservation.runId(), RunEndReason.COMPLETED, "turn/completed").isPresent());

        assertEquals("native-early", jdbc.queryForObject(
            "select native_session_ref #>> '{}' from task_run where run_id=?", String.class,
            reservation.runId()));
        assertEquals("native-early", jdbc.queryForObject(
            "select native_session_ref #>> '{}' from conversation where conversation_id=?", String.class,
            conversationId), "the reference that won first stays readable after the terminal write");
    }

    @Test
    void aLateAckCannotBringASettledRunBack() {
        var reservation = submit("idem-1");
        claim(reservation);
        var settled = journal.settle(reservation.runId(), RunEndReason.COMPLETED, "turn/completed");

        assertTrue(settled.isPresent());
        assertFalse(journal.recordAck(reservation.runId(), JSON.createObjectNode().put("ack", "late")));

        var run = journal.run(reservation.runId()).orElseThrow();
        assertEquals(TaskRunRepository.ENDED, run.state());
        assertEquals(RunEndReason.COMPLETED, run.endReason());
        assertEquals(settled.getAsLong(), run.revision(), "a late ack adds no revision either");
    }

    @Test
    void aSecondSettleKeepsTheFirstEndReason() {
        var reservation = submit("idem-1");
        var first = journal.settle(reservation.runId(), RunEndReason.COMPLETED, "turn/completed");

        assertTrue(journal.settle(reservation.runId(), RunEndReason.FAILED, "turn/failed").isEmpty(),
            "the state predicate owns the terminal write");

        var run = journal.run(reservation.runId()).orElseThrow();
        assertEquals(RunEndReason.COMPLETED, run.endReason());
        assertEquals(first.getAsLong(), run.revision());
    }

    @Test
    void longNativeOutcomeCommits() {
        for (int length : new int[]{80, 200}) {
            var reservation = submit("idem-long-" + length);
            String outcome = "x".repeat(length);

            assertTrue(journal.settle(reservation.runId(), RunEndReason.FAILED, outcome).isPresent());

            assertEquals(outcome, journal.run(reservation.runId()).orElseThrow().nativeOutcome(),
                "native_outcome must keep the whole native outcome (" + length + " characters)");
        }
    }

    @Test
    void terminalAndIntegrityCommitAtomically() {
        var reservation = submit("idem-atomic");
        claim(reservation);
        journal.append(reservation.runId(), List.of(text("kept")));
        var decisionId = UUID.randomUUID();
        new DecisionRepository(jdbc).insert(decisionId, reservation.runId(),
            JSON.createObjectNode().put("id", "q1"), "question", "Proceed?", JSON.createArrayNode(), null);

        var integrity = new TaskRunRepository.OutputIntegrity(true, EofState.TRUNCATED, 2, false);
        // Make the terminal transaction fail after its first statement: the projection collides with an
        // existing message, so whole-transaction rollback is the only outcome that keeps the facts honest.
        var conflict = UUID.nameUUIDFromBytes(("agent:" + reservation.runId()).getBytes(StandardCharsets.UTF_8));
        new MessageRepository(jdbc).append(conflict, conversationId, reservation.runId(), MessageRepository.AGENT,
            "already there", new ConversationRepository(jdbc).allocateMessageOrdinal(conversationId), 2L);
        var before = journal.run(reservation.runId()).orElseThrow();

        assertThrows(DataIntegrityViolationException.class,
            () -> journal.settle(reservation.runId(), RunEndReason.COMPLETED, "turn/completed", integrity));

        var after = journal.run(reservation.runId()).orElseThrow();
        assertEquals(before.state(), after.state(), "a failed terminal leaves the run open");
        assertEquals(before.revision(), after.revision(), "the aborted terminal returned its revision");
        assertEquals(before.output(), after.output(),
            "output facts written in the failed transaction must roll back with it");
        assertEquals(2, count("message"), "the user message and the conflict only; no second agent reply");
        assertEquals("QUEUED", jdbc.queryForObject(
            "select delivery_state from decision where decision_id=?", String.class, decisionId),
            "a failed terminal must not expire a decision");
    }

    @Test
    void losingTerminalCannotOverwriteOutputIntegrity() {
        var reservation = submit("idem-losing");
        claim(reservation);
        assertTrue(journal.settle(reservation.runId(), RunEndReason.COMPLETED, "turn/completed",
            TaskRunRepository.OutputIntegrity.CLEAN).isPresent());
        var decisionId = UUID.randomUUID();
        new DecisionRepository(jdbc).insert(decisionId, reservation.runId(),
            JSON.createObjectNode().put("id", "q2"), "question", "Proceed?", JSON.createArrayNode(), null);

        var dirty = new TaskRunRepository.OutputIntegrity(true, EofState.TRUNCATED, 5, false);
        assertTrue(journal.settle(reservation.runId(), RunEndReason.FAILED, "turn/failed", dirty).isEmpty(),
            "the second terminal loses the compare-and-set");

        var stored = journal.run(reservation.runId()).orElseThrow();
        assertEquals(TaskRunRepository.OutputIntegrity.CLEAN, stored.output(),
            "a losing terminal must not overwrite the integrity of the committed one");
        assertEquals(RunEndReason.COMPLETED, stored.endReason());
        assertEquals("turn/completed", stored.nativeOutcome());
        assertEquals(1, count("message"), "the losing terminal wrote no reply");
        assertEquals("QUEUED", jdbc.queryForObject(
            "select delivery_state from decision where decision_id=?", String.class, decisionId),
            "the losing terminal must not expire decisions either");
    }

    @Test
    void aSettledRunProjectsItsReplyAsOneAgentMessage() {
        var reservation = submit("idem-1");
        claim(reservation);
        assertEquals(3, journal.append(reservation.runId(),
            List.of(text("hello "), text("world"), draft("run.tool"))));
        var terminal = journal.settle(reservation.runId(), RunEndReason.COMPLETED, "turn/completed");

        var reply = jdbc.queryForMap(
            "select role,body,ordinal,run_revision from message where run_id=? and role='agent'",
            reservation.runId());
        assertEquals("agent", reply.get("role"));
        assertEquals("hello world", reply.get("body"), "the deltas are joined in revision order, nothing else");
        assertEquals(2L, ((Number) reply.get("ordinal")).longValue(), "the reply follows the user's message");
        assertEquals(terminal.getAsLong(), ((Number) reply.get("run_revision")).longValue(),
            "the reply is anchored to the terminal revision");
    }

    /**
     * A run may legitimately mix text with and without a native identity, and the saved reply must still be
     * what the agent wrote.
     *
     * <p>ACP can send an unidentified chunk, then an identified one, then another unidentified one. Grouping
     * the fold by identity would save {@code ACB} for {@code A B C} — a reply the agent never wrote. This is
     * the real save path: the drafts go through {@link RunJournal#append}, the run settles, and the agent
     * message is read back from the timeline (which is what {@code projectAgentReply} wrote from
     * {@link RunEventRepository#concatenatedText}).
     */
    @Test
    void aReplyKeepsTheAgentsTextOrderWhenOnlySomeChunksCarryANativeMessageId() {
        var reservation = submit("idem-mixed");
        claim(reservation);
        journal.append(reservation.runId(), List.of(
            delta("{\"text\":\"A\"}", ""),
            delta("{\"text\":\"B\"}", "native-b"),
            delta("{\"text\":\"C\"}", "")));
        journal.settle(reservation.runId(), RunEndReason.COMPLETED, "end_turn");

        var reply = jdbc.queryForMap(
            "select role,body from message where run_id=? and role='agent'", reservation.runId());
        assertEquals("ABC", reply.get("body"), "the saved body follows the agent's order, not the grouping's");

        var events = new RunEventRepository(jdbc);
        var segments = events.segments(reservation.runId());
        assertEquals("ABC", segments.stream().map(RunEventRepository.TextSegment::text)
            .collect(java.util.stream.Collectors.joining()));
        assertEquals(3, segments.size(), "three contiguous runs: anonymous, identified, anonymous again");
        assertEquals(null, segments.get(0).nativeMessageId());
        assertEquals("native-b", segments.get(1).nativeMessageId());
        assertEquals(null, segments.get(2).nativeMessageId());
        assertEquals("rev:1", segments.get(0).segmentId());
        assertEquals("rev:2", segments.get(1).segmentId());
        assertEquals("rev:3", segments.get(2).segmentId(),
            "every key is the first text revision, so the key never depends on the native identity");
    }

    /**
     * One native message interrupted by other text is two segments, not one regrouped one: the body order is
     * the authority, and the second stretch keeps a distinct key rather than colliding with the first.
     */
    @Test
    void aNativeMessageInterruptedByOtherTextStaysInOrderWithTwoStableKeys() {
        var reservation = submit("idem-interrupted");
        claim(reservation);
        journal.append(reservation.runId(), List.of(
            delta("{\"text\":\"A\"}", "native-a"),
            delta("{\"text\":\"B\"}", "native-b"),
            delta("{\"text\":\"C\"}", "native-a")));
        journal.settle(reservation.runId(), RunEndReason.COMPLETED, "end_turn");

        assertEquals("ABC", jdbc.queryForObject(
            "select body from message where run_id=? and role='agent'", String.class, reservation.runId()));
        var segments = new RunEventRepository(jdbc).segments(reservation.runId());
        assertEquals(3, segments.size());
        assertEquals("rev:1", segments.get(0).segmentId());
        assertEquals("rev:2", segments.get(1).segmentId());
        assertEquals("rev:3", segments.get(2).segmentId(),
            "a repeated identity is two stretches with two keys, and neither key is the identity");
        assertEquals("native-a", segments.get(2).nativeMessageId());
    }

    /**
     * Two shapes the reviewer reproduced as key collisions, through the real save path.
     *
     * <p>Both are legal input. A provider may name a message {@code rev:1} — the literal text of the anonymous
     * key — and the same message may be interrupted ({@code x}, {@code x:2}, {@code x}), which a suffix rule
     * would resolve as {@code x}, {@code x:2}, {@code x:2}. Either way the client would render two stretches
     * under one React key. The key is therefore {@code rev:<first text revision>} for every segment, and the
     * native identity stays in its own field.
     */
    @Test
    void segmentKeysStayUniqueForTheCollidingIdentityShapes() {
        var literal = submit("idem-collide-literal");
        claim(literal);
        journal.append(literal.runId(), List.of(
            delta("{\"text\":\"A\"}", ""),
            // A native identity that spells the anonymous key shape itself.
            delta("{\"text\":\"B\"}", "rev:1")));
        journal.settle(literal.runId(), RunEndReason.COMPLETED, "end_turn");

        assertEquals("AB", jdbc.queryForObject(
            "select body from message where run_id=? and role='agent'", String.class, literal.runId()));
        var literalSegments = new RunEventRepository(jdbc).segments(literal.runId());
        assertEquals(List.of("rev:1", "rev:2"), literalSegments.stream()
            .map(RunEventRepository.TextSegment::segmentId).toList(), "two stretches, two distinct keys");
        assertEquals(java.util.Arrays.asList(null, "rev:1"), literalSegments.stream()
            .map(RunEventRepository.TextSegment::nativeMessageId).toList(),
            "the native identity is preserved as data, not reused as a key");

        var repeated = submit("idem-collide-suffix");
        claim(repeated);
        journal.append(repeated.runId(), List.of(
            delta("{\"text\":\"A\"}", "x"),
            delta("{\"text\":\"B\"}", "x:2"),
            delta("{\"text\":\"C\"}", "x")));
        journal.settle(repeated.runId(), RunEndReason.COMPLETED, "end_turn");

        assertEquals("ABC", jdbc.queryForObject(
            "select body from message where run_id=? and role='agent'", String.class, repeated.runId()));
        var repeatedSegments = new RunEventRepository(jdbc).segments(repeated.runId());
        assertEquals(List.of("rev:1", "rev:2", "rev:3"), repeatedSegments.stream()
            .map(RunEventRepository.TextSegment::segmentId).toList(),
            "a suffix rule would have produced x, x:2, x:2 here");
    }

    /** A late phase statement classifies its message and does not rename any segment key. */
    @Test
    void aLatePhaseMetadataEventLeavesEverySegmentKeyUnchanged() {
        var reservation = submit("idem-phase");
        claim(reservation);
        journal.append(reservation.runId(), List.of(
            delta("{\"text\":\"A\"}", "native-a"),
            delta("{\"text\":\"B\"}", "native-b"),
            delta("{\"text\":\"\",\"mode\":\"metadata\",\"phase\":\"final_answer\"}", "native-a")));
        journal.settle(reservation.runId(), RunEndReason.COMPLETED, "end_turn");

        assertEquals("AB", jdbc.queryForObject(
            "select body from message where run_id=? and role='agent'", String.class, reservation.runId()));
        var segments = new RunEventRepository(jdbc).segments(reservation.runId());
        assertEquals(2, segments.size(), "a metadata statement is not a segment of its own");
        assertEquals("A", segments.get(0).text());
        assertEquals("final_answer", segments.get(0).phase(), "the late statement classifies its message");
        assertEquals(null, segments.get(1).phase(), "another message is not classified by it");
        assertEquals(3, segments.get(0).lastRevision(), "its revision stays inside the covered range");
        assertEquals(List.of("rev:1", "rev:2"), segments.stream()
            .map(RunEventRepository.TextSegment::segmentId).toList(),
            "a late metadata revision does not become any segment's first revision");
    }

    /** One text draft with the identity and phase fields the adapter writes. */
    private RunJournal.EventDraft delta(String payload, String messageId) {
        var node = JSON.readTree(payload).asObject();
        node.put("stream", "stdout");
        if (!messageId.isEmpty()) node.put("messageId", messageId);
        return new RunJournal.EventDraft(UUID.randomUUID(), RunEventRepository.TEXT_DELTA, WHEN, node);
    }

    @Test
    void aSecondSettleAppendsNoSecondReply() {        var reservation = submit("idem-1");
        journal.append(reservation.runId(), List.of(text("only once")));

        journal.settle(reservation.runId(), RunEndReason.COMPLETED, "turn/completed");
        assertTrue(journal.settle(reservation.runId(), RunEndReason.FAILED, "turn/failed").isEmpty());

        assertEquals(2, count("message"), "one user message, one reply");
    }

    @Test
    void aTurnThatProducedNoTextWritesNoReply() {
        var reservation = submit("idem-1");

        journal.settle(reservation.runId(), RunEndReason.UNSUPPORTED, "provider_not_installed");

        assertEquals(1, count("message"), "an empty reply is not a timeline entry");
    }

    @Test
    void aCutShortTurnStillProjectsWhatItProduced() {
        var reservation = submit("idem-1");
        journal.append(reservation.runId(), List.of(text("half an ans")));

        journal.settle(reservation.runId(), RunEndReason.INTERRUPTED, "stopped_by_user");

        var reply = jdbc.queryForMap("select body from message where run_id=? and role='agent'",
            reservation.runId());
        assertEquals("half an ans", reply.get("body"), "what the agent said before the stop stays readable");
    }

    @Test
    void aLateDeltaAfterTheTerminalWriteAddsNoRevisionAndNoRow() {
        var reservation = submit("idem-1");
        claim(reservation);
        assertEquals(1, journal.append(reservation.runId(), List.of(draft("text.delta"))));
        journal.settle(reservation.runId(), RunEndReason.COMPLETED, "turn/completed");

        assertEquals(0, journal.append(reservation.runId(), List.of(draft("text.delta"))));
        assertEquals(1, count("event"), "a late frame writes no row");
        assertEquals(1, journal.committedRevision(reservation.runId()), "and no event revision");
        assertEquals(2, journal.run(reservation.runId()).orElseThrow().revision(),
            "the terminal write owns the last revision of the run");
    }

    @Test
    void aBatchTakesConsecutiveRevisionsInOneTransaction() {
        var reservation = submit("idem-1");
        assertEquals(3, journal.append(reservation.runId(),
            List.of(draft("turn.started"), draft("text.delta"), draft("tool.activity"))));

        assertEquals(List.of(1L, 2L, 3L), jdbc.queryForList(
            "select revision from event where run_id=? order by revision", Long.class, reservation.runId()));
        assertEquals(3, journal.committedRevision(reservation.runId()));
    }

    @Test
    void aRedeliveredBatchWritesNothingTwice() {
        var reservation = submit("idem-1");
        var batch = List.of(draft("text.delta"), draft("text.delta"));

        assertEquals(2, journal.append(reservation.runId(), batch));
        assertEquals(0, journal.append(reservation.runId(), batch), "same event ids, same frames");
        assertEquals(2, count("event"));
        assertEquals(2, journal.committedRevision(reservation.runId()));
    }

    @Test
    void aRolledBackWriteLeavesNoRevisionHole() {
        var reservation = submit("idem-1");
        assertEquals(1, journal.append(reservation.runId(), List.of(draft("text.delta"))));

        var tooLarge = JSON.createObjectNode().put("text", "x".repeat(40_000));
        var oversized = new RunJournal.EventDraft(UUID.randomUUID(), "text.delta", WHEN, tooLarge);
        assertThrows(DataIntegrityViolationException.class,
            () -> journal.append(reservation.runId(), List.of(oversized)),
            "the payload ceiling must reject the row");
        assertEquals(1, journal.committedRevision(reservation.runId()), "the aborted batch returned its revision");
        assertEquals(1, count("event"));

        assertEquals(1, journal.append(reservation.runId(), List.of(draft("text.delta"))));
        assertEquals(List.of(1L, 2L), jdbc.queryForList(
            "select revision from event where run_id=? order by revision", Long.class, reservation.runId()),
            "a reconnecting reader must never be sent past a revision that was never committed");
    }

    @Test
    void concurrentSubmitsOfOneProjectTakeDistinctConsecutivePositions() throws Exception {
        int submits = 10;
        var start = new CountDownLatch(1);
        var results = new java.util.concurrent.ConcurrentLinkedQueue<RunJournal.Reservation>();
        var failures = new java.util.concurrent.ConcurrentLinkedQueue<Throwable>();
        try (var pool = Executors.newFixedThreadPool(submits)) {
            for (int index = 0; index < submits; index++) {
                String key = "idem-burst-" + index;
                pool.submit(() -> {
                    try {
                        start.await();
                        results.add(submit(key));
                    } catch (Throwable failure) {
                        failures.add(failure);
                    }
                    return null;
                });
            }
            start.countDown();
            pool.shutdown();
            assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS));
        }

        assertTrue(failures.isEmpty(), failures.toString());
        assertEquals(submits, results.size());
        var positions = results.stream().map(RunJournal.Reservation::admissionSeq).sorted().toList();
        assertEquals(java.util.stream.LongStream.rangeClosed(1, submits).boxed().toList(), positions,
            "the row update hands out each position exactly once, with no max()+1 race");
        assertEquals(submits, jdbc.queryForObject(
            "select count(distinct ordinal) from message where conversation_id=?", Integer.class, conversationId));
    }

    @Test
    void aConversationFromAnotherProjectIsRejected() {
        UUID otherProject = UUID.randomUUID();
        projects.insert(otherProject, "beta", "/srv/beta", null, "codex", null);

        assertThrows(RepositoryException.class, () -> reserve(otherProject, conversationId, "wrong project",
            JSON.createObjectNode(), "idem-wrong", "agentsmaster-run-" + UUID.randomUUID()));
        assertEquals(0, count("task_run"), "a run is never filed under the wrong directory");
    }

    private static int count(String table) {
        Integer total = jdbc.queryForObject("select count(*) from " + table, Integer.class);
        return total == null ? 0 : total;
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException(name + " is required");
        return value;
    }
}
