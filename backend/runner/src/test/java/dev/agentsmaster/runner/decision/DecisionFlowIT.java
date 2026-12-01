package dev.agentsmaster.runner.decision;

import dev.agentsmaster.persistence.testkit.OrdinaryRunFixture;
import dev.agentsmaster.adapter_api.AgentSignal;
import dev.agentsmaster.adapter_api.AgentSignalType;
import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.adapter_api.driver.DeliveryEvidence;
import dev.agentsmaster.adapter_api.driver.DriverSignal;
import dev.agentsmaster.adapter_api.driver.SessionRequest;
import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.DecisionRepository;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.RepositoryException;
import dev.agentsmaster.persistence.RunJournal;
import dev.agentsmaster.persistence.TaskRunRepository;
import dev.agentsmaster.adapter_codex.CodexDriver;
import dev.agentsmaster.runner.exec.DecisionRecorder;
import dev.agentsmaster.runtime.RuntimeIo;
import dev.agentsmaster.runner.run.RunControlGate;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The decision path across its real boundaries: persisted form → normalizer → claim transaction (real
 * PostgreSQL row lock) → one native write → stored result.
 *
 * <p>The driver is a spy rather than a CLI: what this suite proves is the ordering and the durable facts,
 * which is exactly what a fake driver cannot accidentally make true.
 */
class DecisionFlowIT {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private JdbcTemplate admin;
    private JdbcTemplate jdbc;
    private String schema;
    private DriverManagerDataSource source;
    private static final Instant WHEN = Instant.parse("2026-10-22T03:00:00Z");

    private static final String QUESTIONS = """
        [{"id":"scope","header":"Scope","question":"Which part?",
          "options":[{"id":"0","label":"backend"},{"id":"1","label":"frontend"}],"allowText":false},
         {"id":"notes","question":"Anything else?","options":[],"allowText":true}]""";

    private RunJournal journal;
    private TaskRunRepository runs;
    private DecisionRepository decisions;
    private RunControlGate gate;
    private UUID projectId;
    private UUID conversationId;
    private UUID runId;
    @TempDir Path workspace;
    private final List<JsonNode> written = new CopyOnWriteArrayList<>();
    private final List<String> cleanup = new CopyOnWriteArrayList<>();

    private void database() {
        String url = required("AGENTSMASTER_TEST_JDBC_URL");
        String user = required("AGENTSMASTER_TEST_JDBC_USER");
        String password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        schema = "decisionflow_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + schema);
        source = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema,
            user, password);
        jdbc = new JdbcTemplate(source);
        Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
    }

    @AfterEach
    void cleanupSchema() {
        if (schema != null) admin.execute("drop schema " + schema + " cascade");
    }

    @BeforeEach
    void fixture() {
        database();
        journal = new RunJournal(jdbc, new TransactionTemplate(new DataSourceTransactionManager(source)));
        runs = new TaskRunRepository(jdbc);
        decisions = new DecisionRepository(jdbc);
        gate = new RunControlGate();
        written.clear();
        cleanup.clear();
        var projects = new ProjectRepository(jdbc);
        projectId = UUID.randomUUID();
        projects.insert(projectId, "alpha", "/srv/alpha", null, "codex", null);
        conversationId = UUID.randomUUID();
        new OrdinaryRunFixture(jdbc).conversation(conversationId, projectId, "codex", "alpha chat", null);
        jdbc.update("update conversation set execution_state='LEGACY' where conversation_id=?", conversationId);
        var reservation = new OrdinaryRunFixture(jdbc).reserve(journal, projectId, conversationId, "do the thing", JSON.createObjectNode(),
            "idem-" + UUID.randomUUID(), "agentsmaster-run-" + UUID.randomUUID());
        runId = reservation.runId();
        assertTrue(runs.markStarted(runId));
        assertTrue(journal.beginSend(runId));
    }

    private DecisionService service() {
        return new DecisionService(new JdbcDecisions(decisions), (id, nativeRef, answer) -> {
            written.add(answer);
            return CompletableFuture.completedFuture(DeliveryEvidence.written("correlation"));
        }, gate, (id, nativeOutcome) -> {
            assertEquals(runId, id);
            cleanup.add(nativeOutcome);
        });
    }

    /** The production recorder writes exactly what the driver published, form included. */
    private UUID recordForm(String nativeId) {
        var recorder = DecisionRecorder.of(decisions);
        var payload = JSON.createObjectNode();
        payload.set("nativeRef", JSON.readTree("\"" + nativeId + "\""));
        payload.put("kind", "question");
        payload.put("question", "Two questions");
        payload.set("options", JSON.createArrayNode());
        payload.set("questions", JSON.readTree(QUESTIONS));
        int rows = count();
        recorder.record(runId, payload);
        assertEquals(rows + 1, count(), "the recorder persists one row");
        return decisions.listOpen(runId).getLast().decisionId();
    }

    private int count() {
        return jdbc.queryForObject("select count(*) from decision where run_id=?", Integer.class, runId);
    }

    @Test
    void oneFormIsOneWriteAndOneDeliveredRow() {
        UUID decisionId = recordForm("req-1");
        var receipt = service().answer(decisionId, JSON.readTree("""
            {"answers":{"scope":{"optionId":"1"},"notes":{"text":"keep the login flow"}}}"""));

        assertTrue(receipt.deliveredNow());
        assertEquals(1, written.size());
        assertEquals("{\"kind\":\"questions\",\"answers\":{\"scope\":[\"frontend\"],\"notes\":[\"keep the login flow\"]}}",
            written.getFirst().toString());
        var stored = decisions.find(decisionId).orElseThrow();
        assertEquals(DecisionRepository.DELIVERED, stored.deliveryState());
        assertEquals(written.getFirst(), stored.answer(), "the stored answer is the canonical one, not the input");
        assertTrue(cleanup.isEmpty(), "a delivered answer needs no cleanup");
    }

    @Test
    void aRepeatedFormReplaysAcrossServiceInstances() {
        UUID decisionId = recordForm("req-2");
        var body = JSON.readTree("{\"answers\":{\"scope\":{\"optionId\":\"0\"},\"notes\":{\"text\":\"none\"}}}");
        assertTrue(service().answer(decisionId, body).deliveredNow());
        var replay = service().answer(decisionId, body);
        assertFalse(replay.deliveredNow());
        assertEquals(DecisionRepository.DELIVERED, replay.state());
        assertEquals(1, written.size(), "the second service instance must not write again");
    }

    @Test
    void stopWinsBeforeAnswerWrite() {
        UUID decisionId = recordForm("req-3");
        assertTrue(runs.requestStop(runId).isPresent());
        var failure = assertThrows(RepositoryException.class, () -> service().answer(decisionId,
            JSON.readTree("{\"answers\":{\"scope\":{\"optionId\":\"0\"},\"notes\":{\"text\":\"x\"}}}")));
        assertEquals(ErrorCode.STATE_CONFLICT, failure.code());
        assertTrue(written.isEmpty(), "a stopping run must not receive an answer");
        assertEquals(DecisionRepository.QUEUED, decisions.find(decisionId).orElseThrow().deliveryState());
    }

    @Test
    void recorderNeverInsertsForAStoppingOrEndedRun() {
        assertTrue(runs.requestStop(runId).isPresent());
        var recorder = DecisionRecorder.of(decisions);
        var payload = JSON.createObjectNode();
        payload.set("nativeRef", JSON.readTree("\"stopping\""));
        payload.put("kind", "question");
        payload.put("question", "Too late?");
        payload.set("questions", JSON.readTree(QUESTIONS));
        recorder.record(runId, payload);
        assertEquals(0, count(), "a stopping run must not gain an answerable question");
    }

    @Test
    void lateDecisionCannotAppearAfterTerminal() {
        assertTrue(journal.settle(runId, dev.agentsmaster.domain.RunEndReason.COMPLETED, "turn/completed",
            TaskRunRepository.OutputIntegrity.CLEAN).isPresent());
        var recorder = DecisionRecorder.of(decisions);
        var payload = JSON.createObjectNode();
        payload.set("nativeRef", JSON.readTree("\"late\""));
        payload.put("kind", "question");
        payload.put("question", "Too late?");
        payload.set("questions", JSON.readTree(QUESTIONS));
        recorder.record(runId, payload);
        assertEquals(0, count(), "a terminal run cannot gain a new answerable question");
    }

    /**
     * A written answer whose DELIVERED row cannot be committed is not reported as delivered: the native
     * write happened once, the run is handed to cleanup, and the row keeps saying SENDING for the terminal
     * transaction to expire — never a second write.
     */
    @Test
    void writtenButUnrecordedAnswerRegistersCleanupWithoutResending() {
        UUID decisionId = recordForm("req-4");
        jdbc.execute("""
            create or replace function decision_fail_delivered() returns trigger language plpgsql as $$
            begin
              if NEW.delivery_state = 'DELIVERED' and OLD.delivery_state = 'SENDING' then
                raise exception 'injected delivered write failure';
              end if;
              return NEW;
            end $$""");
        jdbc.execute("""
            create trigger decision_fail_delivered before update on decision
            for each row execute function decision_fail_delivered()""");
        try {
            assertThrows(RuntimeException.class, () -> service().answer(decisionId,
                JSON.readTree("{\"answers\":{\"scope\":{\"optionId\":\"0\"},\"notes\":{\"text\":\"x\"}}}")));
            assertEquals(1, written.size(), "the write is never repeated");
            assertEquals(List.of(DecisionService.WRITTEN_UNRECORDED), cleanup);
            assertEquals(DecisionRepository.SENDING, decisions.find(decisionId).orElseThrow().deliveryState(),
                "the row keeps the uncommitted transition, so the terminal transaction expires it");
            assertTrue(journal.settle(runId, dev.agentsmaster.domain.RunEndReason.COMPLETED, "turn/completed",
                TaskRunRepository.OutputIntegrity.CLEAN).isPresent());
            assertEquals(DecisionRepository.EXPIRED, decisions.find(decisionId).orElseThrow().deliveryState(),
                "settling the run expires the answer that never became durable");
        } finally {
            jdbc.execute("drop trigger if exists decision_fail_delivered on decision");
            jdbc.execute("drop function if exists decision_fail_delivered()");
        }
    }

    @Test
    void unknownDeliveryExpiresAndHandsTheRunToCleanup() {
        UUID decisionId = recordForm("req-5");
        var service = new DecisionService(new JdbcDecisions(decisions), (id, nativeRef, answer) ->
            CompletableFuture.completedFuture(DeliveryEvidence.unknown("stdin closed")), gate,
            (id, nativeOutcome) -> cleanup.add(nativeOutcome));
        var receipt = service.answer(decisionId,
            JSON.readTree("{\"answers\":{\"scope\":{\"optionId\":\"0\"},\"notes\":{\"text\":\"x\"}}}"));

        assertEquals(DecisionRepository.EXPIRED, receipt.state());
        assertEquals(List.of(DecisionService.DELIVERY_UNKNOWN), cleanup);
        assertEquals(DecisionRepository.EXPIRED, decisions.find(decisionId).orElseThrow().deliveryState());
    }

    @Test
    void aPermissionAnswerKeepsItsNativeReferenceType() {
        UUID decisionId = UUID.randomUUID();
        decisions.insert(decisionId, runId, JSON.createObjectNode().put("id", 0), "permission", "Allow?",
            JSON.readTree("[{\"id\":\"accept\",\"label\":\"Accept\"}]"), null);
        service().answer(decisionId, JSON.readTree("{\"optionId\":\"accept\"}"));
        assertEquals("{\"kind\":\"permission\",\"optionId\":\"accept\"}", written.getFirst().toString());
    }

    private static <T> T await(CompletionStage<T> stage) throws Exception {
        return stage.toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException(name + " is required");
        return value;
    }
    /**
     * The whole slice: a real Codex driver on a real pipe, the persisted row it produced, the service, and
     * the frame the CLI would receive. A profile-only test cannot prove the request the driver published is
     * the same form the service validates against.
     */
    @Test
    void formAnswerTravelsThroughTheRealDriverPipe() throws Exception {
        try (var peer = new CodexPipe(workspace)) {
            await(peer.driver.initialize());
            await(peer.driver.openSession(SessionRequest.fresh(workspace.toAbsolutePath().toString())));
            assertEquals("initialize", peer.take().path("method").asString());
            assertEquals("initialized", peer.take().path("method").asString());
            assertEquals("thread/start", peer.take().path("method").asString());

            peer.write(JSON.readTree("""
                {"id":555,"method":"item/tool/requestUserInput","params":{"itemId":"call-1","isBlocking":true,
                 "questions":[
                   {"id":"scope","header":"Scope","question":"Which part?",
                    "options":[{"label":"backend"},{"label":"frontend"}]},
                   {"id":"notes","header":"Notes","question":"Anything else?"}]}}
                """.trim()));
            AgentSignal decision = peer.awaitDecision();

            var recorder = DecisionRecorder.of(decisions);
            recorder.record(runId, decision.payload());
            var stored = decisions.listOpen(runId).getLast();
            assertEquals(2, stored.questions().size(), "the driver's form is what the service validates against");

            var service = new DecisionService(new JdbcDecisions(decisions),
                (id, nativeRef, answer) -> peer.driver.answer(nativeRef, answer), gate, (id, outcome) -> { });
            var receipt = service.answer(stored.decisionId(),
                JSON.readTree("{\"answers\":{\"scope\":{\"optionId\":\"1\"},\"notes\":{\"text\":\"keep it\"}}}"));

            assertTrue(receipt.deliveredNow());
            JsonNode reply = peer.take();
            assertEquals(555, reply.path("id").asInt());
            assertEquals("frontend",
                reply.path("result").path("answers").path("scope").path("answers").get(0).asString());
            assertEquals("keep it",
                reply.path("result").path("answers").path("notes").path("answers").get(0).asString());
            assertEquals(DecisionRepository.DELIVERED, decisions.find(stored.decisionId()).orElseThrow().deliveryState());
        }
    }

    /** A minimal stdio peer: it answers the three outbound handshake requests and pushes frames in. */
    private static final class CodexPipe implements AutoCloseable {
        private final BlockingQueue<JsonNode> outbound = new LinkedBlockingQueue<>();
        private final List<DriverSignal> signals = new CopyOnWriteArrayList<>();
        private final PipedInputStream stdout = new PipedInputStream(1 << 20);
        private final PipedOutputStream nativeOut;
        private final CodexDriver driver;

        private final OutputStream stdin = new ByteArrayOutputStream() {
            @Override public synchronized void flush() {
                String frame = toString(StandardCharsets.UTF_8).trim();
                reset();
                if (frame.isEmpty()) return;
                JsonNode request = JSON.readTree(frame);
                outbound.add(request);
                if (request.path("method").isString() && request.has("id")) answer(request);
            }
        };

        CodexPipe(Path workspace) throws java.io.IOException {
            nativeOut = new PipedOutputStream(stdout);
            driver = new CodexDriver(new RuntimeIo() {
                @Override public OutputStream stdin() { return stdin; }
                @Override public InputStream stdout() { return stdout; }
                @Override public InputStream stderr() { return new ByteArrayInputStream(new byte[0]); }
            }, signals::add);
        }

        private void answer(JsonNode request) {
            var response = JSON.createObjectNode();
            response.set("id", request.get("id").deepCopy());
            switch (request.path("method").asString()) {
                case "initialize" -> response.set("result", JSON.createObjectNode().put("userAgent", "codex/0.162.1"));
                case "thread/start", "thread/resume" -> response.set("result",
                    JSON.createObjectNode().set("thread", JSON.createObjectNode().put("id", "thread-1")));
                case "turn/start" -> response.set("result",
                    JSON.createObjectNode().set("turn", JSON.createObjectNode().put("id", "turn-1")));
                default -> response.set("result", JSON.createObjectNode());
            }
            write(response);
        }

        void write(JsonNode frame) {
            try {
                nativeOut.write((frame.toString() + "\n").getBytes(StandardCharsets.UTF_8));
                nativeOut.flush();
            } catch (java.io.IOException closed) {
                throw new IllegalStateException(closed);
            }
        }

        AgentSignal awaitDecision() throws InterruptedException {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (System.nanoTime() < deadline) {
                for (DriverSignal signal : signals)
                    if (signal instanceof DriverSignal.Signal emitted
                        && emitted.signal().type() == AgentSignalType.DECISION_REQUEST) return emitted.signal();
                Thread.sleep(5);
            }
            fail("the driver published no decision");
            return null;
        }

        JsonNode take() throws InterruptedException {
            JsonNode frame = outbound.poll(5, TimeUnit.SECONDS);
            assertNotNull(frame, "the driver wrote no outbound frame");
            return frame;
        }

        @Override public void close() throws java.io.IOException {
            driver.close();
            nativeOut.close();
            stdout.close();
        }
    }


}
