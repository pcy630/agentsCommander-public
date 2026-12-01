package dev.agentsmaster.adapter_dsh;

import dev.agentsmaster.persistence.testkit.OrdinaryRunFixture;
import static org.junit.jupiter.api.Assertions.*;

import dev.agentsmaster.adapter_api.RawAgentEvent;
import dev.agentsmaster.adapter_api.driver.DeliveryEvidence;
import dev.agentsmaster.adapter_api.driver.SessionRequest;
import dev.agentsmaster.adapter_api.driver.TurnIntent;
import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.DecisionRepository;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.RunJournal;
import dev.agentsmaster.persistence.TaskRunRepository;
import dev.agentsmaster.runner.decision.DecisionService;
import dev.agentsmaster.runner.decision.JdbcDecisions;
import dev.agentsmaster.runner.exec.DecisionRecorder;
import dev.agentsmaster.runner.exec.DriverFrames;
import dev.agentsmaster.runner.exec.JournalRunPort;
import dev.agentsmaster.runner.exec.SignalPolicy;
import dev.agentsmaster.runner.run.RunControlGate;
import dev.agentsmaster.runtime.RuntimeIo;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Real Driver -> frames -> decision/event persistence -> stored answer -> same Driver, with synthetic IO. */
@Timeout(20)
class DshDecisionPersistenceIT {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String PRIVATE = "SYNTHETIC_M5_PRIVATE_";
    private static JdbcTemplate admin;
    private static JdbcTemplate jdbc;
    private static DriverManagerDataSource source;
    private static String schema;
    @TempDir Path workspace;

    @BeforeAll static void database() {
        String url = required("AGENTSMASTER_TEST_JDBC_URL");
        String user = required("AGENTSMASTER_TEST_JDBC_USER");
        String password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        assertEquals("180006", admin.queryForObject("show server_version_num", String.class));
        schema = "dsh_decision_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + schema);
        source = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?")
            + "currentSchema=" + schema, user, password);
        jdbc = new JdbcTemplate(source);
        Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
    }

    @AfterAll static void cleanupSchema() {
        if (admin != null && schema != null) admin.execute("drop schema " + schema + " cascade");
    }

    @Test void fileTargetSurvivesDecisionAndEventReadbackAndStoredAnswer() throws Exception {
        check("fs_write", privateInput().put("path", "  ../review target.txt  "),
            List.of("fs_write", "目标：  ../review target.txt  "), false);
    }

    @Test void bashCategoryAndObservedWorkdirSurvivePersistenceWithoutArguments() throws Exception {
        check("bash", privateInput().put("command", "git status --short -- " + PRIVATE + "ARG")
                .put("workdir", "  ../command workdir  "),
            List.of("bash", "命令：git status（参数已隐藏）", "工作目录：  ../command workdir  "), false);
    }

    @Test void complexPwshRemainsHiddenThroughPersistenceAndStoredAnswer() throws Exception {
        check("pwsh", privateInput().put("command", "Get-ChildItem | " + PRIVATE + "PIPE")
                .put("workdir", "../pwsh workspace"),
            List.of("pwsh", "复杂或未识别命令（内容已隐藏）", "工作目录：../pwsh workspace"), true);
    }

    private static ObjectNode privateInput() {
        var raw = JSON.createObjectNode().put("content", PRIVATE + "CONTENT")
            .put("description", PRIVATE + "DESCRIPTION").put("body", PRIVATE + "BODY");
        raw.putObject("env").put("TOKEN", PRIVATE + "ENV");
        return raw;
    }

    private void check(String title, ObjectNode rawInput, List<String> expected, boolean complex) throws Exception {
        var journal = new RunJournal(jdbc, new TransactionTemplate(new DataSourceTransactionManager(source)));
        var runs = new TaskRunRepository(jdbc);
        var decisions = new DecisionRepository(jdbc);
        var gate = new RunControlGate();
        UUID project = UUID.randomUUID();
        UUID conversation = UUID.randomUUID();
        new ProjectRepository(jdbc).insert(project, "dsh-decision-" + project,
            workspace.resolve(project.toString()).toString(), null, "dsh", null);
        new OrdinaryRunFixture(jdbc).conversation(conversation, project, "dsh", "synthetic decision", null);
        // This fixture isolates decision/event persistence; it does not claim catalog admission coverage.
        jdbc.update("update conversation set execution_state='LEGACY' where conversation_id=?", conversation);
        UUID run = new OrdinaryRunFixture(jdbc).reserve(journal, project, conversation, "synthetic persistence request", JSON.createObjectNode(),
            "dsh-decision-" + UUID.randomUUID(), "agentsmaster-run-" + UUID.randomUUID()).runId();
        assertTrue(runs.markStarted(run));
        assertTrue(journal.beginSend(run));
        var port = new JournalRunPort(runs, journal, run, Clock.systemUTC(), gate, DecisionRecorder.of(decisions));
        var policy = new SignalPolicy();

        try (var h = new Harness(run)) {
            h.open(workspace);
            assertEquals(DeliveryEvidence.Kind.WRITTEN,
                await(h.driver.submit(new TurnIntent(h.session, "synthetic decision request"))).kind());
            assertEquals("session/prompt", h.sent().path("method").asString());
            var update = JSON.createObjectNode().put("sessionUpdate", "tool_call")
                .put("toolCallId", "observed-tool").put("title", title).put("status", "in_progress");
            update.set("rawInput", rawInput);
            var notification = JSON.createObjectNode().put("jsonrpc", "2.0").put("method", "session/update");
            notification.putObject("params").put("sessionId", h.session).set("update", update);
            h.feed(notification);
            var permission = JSON.createObjectNode().put("jsonrpc", "2.0").put("id", 0)
                .put("method", "session/request_permission");
            var params = permission.putObject("params").put("sessionId", h.session);
            params.putObject("toolCall").put("toolCallId", "observed-tool");
            var options = params.putArray("options");
            options.addObject().put("optionId", "allow-once").put("name", "Allow once").put("kind", "allow_once");
            options.addObject().put("optionId", "reject-once").put("name", "Reject").put("kind", "reject_once");
            h.feed(permission);

            var requests = h.events.stream().filter(policy::decision).toList();
            assertEquals(1, requests.size(), "the real driver must publish exactly one request");
            RawAgentEvent frame = requests.getFirst();
            assertFalse(JSON.writeValueAsString(frame.payload()).contains(PRIVATE));
            for (RawAgentEvent published : h.events)
                assertFalse(JSON.writeValueAsString(published.payload()).contains(PRIVATE));
            // The same production entry points TaskExecutor invokes, with the actual driver frame.
            port.onDecision(frame);
            var event = policy.normalize(frame).orElseThrow();
            assertEquals(1, journal.append(run, List.of(event)));

            var open = decisions.listOpenByConversation(conversation);
            assertEquals(1, open.size());
            var stored = decisions.find(open.getFirst().decisionId()).orElseThrow();
            assertEquals(DecisionRepository.QUEUED, stored.deliveryState());
            assertEquals(frame.payload().path("question").asString(), stored.question());
            for (String fragment : expected) assertTrue(stored.question().contains(fragment), fragment);
            if (complex) assertFalse(stored.question().contains("命令：Get-ChildItem"));
            // JSON roundtrip may change integer node width; compare the complete JSON value.
            assertEquals(JSON.readTree(frame.payload().path("nativeRef").toString()),
                JSON.readTree(stored.nativeRef().toString()));
            assertTrue(stored.nativeRef().path("rpcId").isIntegralNumber());
            assertEquals(0, stored.nativeRef().path("rpcId").asInt());

            String eventJson = jdbc.queryForObject("select payload::text from event where event_id=? and run_id=?",
                String.class, event.eventId(), run);
            assertNotNull(eventJson);
            JsonNode persistedEvent = JSON.readTree(eventJson);
            assertEquals(stored.question(), persistedEvent.path("question").asString());
            assertEquals(stored.nativeRef(), persistedEvent.path("nativeRef"));
            assertFalse(eventJson.contains(PRIVATE));
            assertPrivateAbsent(stored.decisionId());

            var deliveries = new AtomicInteger();
            var service = new DecisionService(new JdbcDecisions(decisions), (id, nativeRef, answer) -> {
                assertEquals(run, id);
                assertEquals(stored.nativeRef(), nativeRef);
                deliveries.incrementAndGet();
                return h.driver.answer(nativeRef, answer);
            }, gate, DecisionService.Cleanup.NONE);
            var input = JSON.createObjectNode().put("optionId", "allow-once");
            var answered = service.answer(stored.decisionId(), input);
            assertEquals(DecisionRepository.DELIVERED, answered.state());
            assertTrue(answered.deliveredNow());
            JsonNode response = h.sent();
            assertEquals(JSON.readTree("""
                {"jsonrpc":"2.0","id":0,"result":{"outcome":{"outcome":"selected","optionId":"allow-once"}}}
                """), response);
            assertTrue(response.path("id").isIntegralNumber());
            var delivered = decisions.find(stored.decisionId()).orElseThrow();
            assertEquals(DecisionRepository.DELIVERED, delivered.deliveryState());
            assertEquals(answered.answer(), delivered.answer());
            assertNotNull(delivered.answeredAt());
            assertTrue(decisions.listOpenByConversation(conversation).isEmpty());
            assertEquals(stored.question(), decisions.listClosedByConversation(conversation, 20).getFirst().question());
            var replay = service.answer(stored.decisionId(), input);
            assertEquals(DecisionRepository.DELIVERED, replay.state());
            assertFalse(replay.deliveredNow());
            assertEquals(1, deliveries.get(), "stored replay must not invoke the real driver a second time");
            assertTrue(h.out.lines.isEmpty(), "no second response frame");
            assertPrivateAbsent(stored.decisionId());
        }
    }

    private static void assertPrivateAbsent(UUID id) {
        String row = jdbc.queryForObject("select row_to_json(d)::text from decision d where decision_id=?", String.class, id);
        assertNotNull(row);
        assertFalse(row.contains(PRIVATE), "no raw private input may enter the persisted decision row");
    }

    private static <T> T await(CompletionStage<T> stage) throws Exception {
        return stage.toCompletableFuture().get(3, TimeUnit.SECONDS);
    }

    private static final class Hold extends InputStream {
        private final CountDownLatch closed = new CountDownLatch(1);
        @Override public int read() {
            try { closed.await(); } catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
            return -1;
        }
        @Override public void close() { closed.countDown(); }
    }

    private static final class Wire extends ByteArrayOutputStream {
        final BlockingQueue<String> lines = new LinkedBlockingQueue<>();
        @Override public synchronized void flush() {
            lines.add(toString(StandardCharsets.UTF_8));
            reset();
        }
    }

    private static final class Harness implements AutoCloseable {
        final String session = "synthetic-" + UUID.randomUUID();
        final Hold in = new Hold();
        final Wire out = new Wire();
        final List<RawAgentEvent> events = new CopyOnWriteArrayList<>();
        final DshDriver driver;
        Harness(UUID run) {
            var frames = new DriverFrames(run, Clock.systemUTC(), events::add);
            driver = new DshDriver(new RuntimeIo() {
                public InputStream stdout() { return in; }
                public InputStream stderr() { return InputStream.nullInputStream(); }
                public OutputStream stdin() { return out; }
            }, frames);
        }
        void feed(JsonNode frame) { driver.receive(JSON.writeValueAsString(frame)); }
        JsonNode sent() throws Exception {
            String line = out.lines.poll(3, TimeUnit.SECONDS);
            assertNotNull(line, "missing actual driver wire frame");
            return JSON.readTree(line);
        }
        void open(Path directory) throws Exception {
            var opened = driver.openSession(SessionRequest.fresh(directory.toString()));
            JsonNode request = sent();
            assertEquals("session/new", request.path("method").asString());
            var response = JSON.createObjectNode().put("jsonrpc", "2.0");
            response.set("id", request.path("id"));
            response.putObject("result").put("sessionId", session).putArray("configOptions");
            feed(response);
            assertEquals(session, await(opened).nativeSessionId());
        }
        @Override public void close() { try { driver.close(); } finally { in.close(); } }
    }

    private static String required(String name) {
        String value = System.getenv(name);
        assertNotNull(value, name + " must be configured");
        assertFalse(value.isBlank(), name + " must not be blank");
        return value;
    }
}
