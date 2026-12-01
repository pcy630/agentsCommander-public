package dev.agentsmaster.runner.queue;

import dev.agentsmaster.persistence.testkit.OrdinaryRunFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.agentsmaster.domain.RunEndReason;
import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.RunJournal;
import dev.agentsmaster.persistence.TaskRunRepository;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Durable admission against the real schema: the queue may hand out execution only while both the
 * project slot and the global cap are free. The four quadrants of the capacity predicate are the
 * contract; the two-connection cases are the reason this suite cannot use a fake queue.
 *
 * <p>Until the production claim transaction exists, this suite observes capacity through real SQL of
 * its own instead of calling a repository method that the baseline does not have.
 */
class RunAdmissionIT {

    private JdbcTemplate admin;
    private JdbcTemplate jdbc;
    private String schema;
    private String url;
    private String user;
    private String password;
    private DriverManagerDataSource source;

    private ProjectRepository projects;
    private ConversationRepository conversations;
    private TaskRunRepository runs;
    private RunJournal journal;
    private JdbcRunQueue queue;

    private void database() {
        url = required("AGENTSMASTER_TEST_JDBC_URL");
        user = required("AGENTSMASTER_TEST_JDBC_USER");
        password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        assertEquals("180006", admin.queryForObject("show server_version_num", String.class));
        schema = "admission_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + schema);
        source = new DriverManagerDataSource(withSchema(url, schema), user, password);
        jdbc = new JdbcTemplate(source);
        Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
    }

    @AfterEach
    void cleanup() {
        if (schema != null) admin.execute("drop schema " + schema + " cascade");
    }

    @BeforeEach
    void fixture() {
        database();
        projects = new ProjectRepository(jdbc);
        conversations = new ConversationRepository(jdbc);
        runs = new TaskRunRepository(jdbc);
        journal = new RunJournal(jdbc, new TransactionTemplate(new DataSourceTransactionManager(source)));
        queue = new JdbcRunQueue(jdbc, runs,
            new TransactionTemplate(new DataSourceTransactionManager(source)));
    }

    @Test
    void sameProjectWaitsForBothTerminalAndStopFact() {
        var unsettled = slot("unsettled");
        var endedAndStopped = slot("ended-stopped");
        var endedOnly = slot("ended-only");
        var stoppedOnly = slot("stopped-only");

        // The predicate is evaluated per project, so this test needs headroom above one global slot.
        int cap = 4;
        assertTrue(queue.claimNext(unsettled.projectId(), cap).isPresent());
        assertTrue(queue.claimNext(endedAndStopped.projectId(), cap).isPresent());
        assertTrue(queue.claimNext(endedOnly.projectId(), cap).isPresent());
        assertTrue(queue.claimNext(stoppedOnly.projectId(), cap).isPresent());
        assertEquals(4, occupying(), "four claimed runs are the starting occupants");

        assertTrue(journal.settle(endedAndStopped.claimed(), RunEndReason.COMPLETED, "done").isPresent());
        assertTrue(runs.recordStopped(endedAndStopped.claimed()));
        assertTrue(journal.settle(endedOnly.claimed(), RunEndReason.COMPLETED, "done").isPresent());
        assertTrue(runs.recordStopped(stoppedOnly.claimed()));

        assertEquals(3, occupying(), "only ENDED with a stop fact leaves the capacity set");

        assertFalse(queue.claimNext(unsettled.projectId(), cap).isPresent(),
            "a run with neither fact still owns its project slot");
        assertFalse(queue.claimNext(endedOnly.projectId(), cap).isPresent(),
            "a terminal ending alone does not release the slot");
        assertFalse(queue.claimNext(stoppedOnly.projectId(), cap).isPresent(),
            "a stop fact alone does not release a run that has no ending");
        assertQueued(endedOnly.next());
        assertQueued(stoppedOnly.next());
        assertQueued(unsettled.next());

        assertTrue(queue.claimNext(endedAndStopped.projectId(), cap).isPresent(),
            "both facts committed is the only state that admits the next run");
        assertEquals(4, occupying(), "the admitted successor now owns the fourth slot");
    }

    @Test
    void twoQueueInstancesCannotExceedGlobalCapacity() throws Exception {
        var first = slot("first");
        var second = slot("second");
        var firstSource = new DriverManagerDataSource(bounded(withSchema(url, schema)), user, password);
        var secondSource = new DriverManagerDataSource(bounded(withSchema(url, schema)), user, password);
        var firstJdbc = new JdbcTemplate(firstSource);
        var secondJdbc = new JdbcTemplate(secondSource);
        var firstQueue = new JdbcRunQueue(firstJdbc, new TaskRunRepository(firstJdbc),
            new TransactionTemplate(new DataSourceTransactionManager(firstSource)));
        var secondQueue = new JdbcRunQueue(secondJdbc, new TaskRunRepository(secondJdbc),
            new TransactionTemplate(new DataSourceTransactionManager(secondSource)));

        var start = new CountDownLatch(1);
        var winners = new AtomicInteger();
        var pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> left = pool.submit(() -> {
                start.await();
                if (firstQueue.claimNext(first.projectId(), 1).isPresent()) winners.incrementAndGet();
                return null;
            });
            Future<?> right = pool.submit(() -> {
                start.await();
                if (secondQueue.claimNext(second.projectId(), 1).isPresent()) winners.incrementAndGet();
                return null;
            });
            start.countDown();
            left.get(15, TimeUnit.SECONDS);
            right.get(15, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS), "claim workers must terminate");
        }

        assertEquals(1, winners.get(),
            "one global permit means exactly one of two connections may start a run");
        assertEquals(1, occupying());
    }

    @Test
    void existingOverlappingOccupantsPreventFurtherAdmission() {
        var historyA = newProject("history-a");
        var historyB = newProject("history-b");
        var waiting = newProject("waiting");
        var firstRun = enqueue(historyA, "old attempt a");
        var secondRun = enqueue(historyB, "old attempt b");
        var waitingRun = enqueue(waiting, "waiting");

        // Two real starts under a previous limit of two remain occupants after the configured limit drops.
        assertEquals(firstRun, queue.claimNext(historyA, 2).orElseThrow().runId());
        assertEquals(secondRun, queue.claimNext(historyB, 2).orElseThrow().runId());
        assertTrue(journal.settle(secondRun, RunEndReason.FAILED, "old_attempt").isPresent());
        assertEquals(2, occupying(), "an ended row without a stop fact still occupies");

        assertFalse(queue.claimNext(waiting, 1).isPresent(),
            "a historical overlap above the global cap blocks every new admission");
        assertEquals(1, queuedRuns(), "the blocked run is not consumed");
        var stored = runs.find(waitingRun).orElseThrow();
        assertEquals(TaskRunRepository.QUEUED, stored.state());
        assertNull(stored.startedAt(), "a refused admission never writes a start fact");

        assertTrue(runs.recordStopped(secondRun));
        assertFalse(queue.claimNext(waiting, 1).isPresent(),
            "one historical occupant still fills the single global slot");
        assertTrue(journal.settle(firstRun, RunEndReason.INTERRUPTED, "repaired").isPresent());
        assertTrue(runs.recordStopped(firstRun));
        assertTrue(queue.claimNext(waiting, 1).isPresent(),
            "after both historical facts are repaired the queue admits the waiting run again");
    }

    private Slot slot(String name) {
        var projectId = newProject(name);
        var first = enqueue(projectId, name);
        var next = enqueue(projectId, name + " next");
        return new Slot(projectId, first, next);
    }

    private UUID newProject(String name) {
        UUID projectId = UUID.randomUUID();
        projects.insert(projectId, name, "/srv/" + name, null, "codex", null);
        UUID conversation = UUID.randomUUID();
        new OrdinaryRunFixture(jdbc).conversation(conversation, projectId, "codex", name + " chat", null);
        jdbc.update("update conversation set execution_state='LEGACY' where conversation_id=?", conversation);
        return projectId;
    }

    private UUID enqueue(UUID projectId, String text) {
        UUID conversationId = conversations.listByProject(projectId).getFirst().conversationId();
        UUID runId = UUID.randomUUID();
        new OrdinaryRunFixture(jdbc).reserve(journal, runId, projectId, conversationId, text,
            tools.jackson.databind.json.JsonMapper.builder().build().createObjectNode(), "idem-" + runId,
            "agentsmaster-run-" + runId);
        return runId;
    }

    private long occupying() {
        return jdbc.queryForObject(
            "select count(*) from task_run where started_at is not null and (state <> 'ENDED' or stopped_at is null)",
            Long.class);
    }

    private int queuedRuns() {
        return jdbc.queryForObject("select count(*) from task_run where state='QUEUED'", Integer.class);
    }

    private void assertQueued(UUID runId) {
        var stored = runs.find(runId).orElseThrow();
        assertEquals(TaskRunRepository.QUEUED, stored.state());
        assertNull(stored.startedAt());
    }

    private static String withSchema(String base, String schema) {
        return base + (base.contains("?") ? "&" : "?") + "currentSchema=" + schema;
    }

    private static String bounded(String base) {
        return base + (base.contains("?") ? "&" : "?")
            + "options=-c%20lock_timeout%3D5000%20-c%20statement_timeout%3D15000";
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException(name + " is required for ITs");
        return value;
    }

    private record Slot(UUID projectId, UUID claimed, UUID next) {}
}
