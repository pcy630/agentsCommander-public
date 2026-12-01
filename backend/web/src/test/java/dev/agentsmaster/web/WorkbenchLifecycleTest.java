package dev.agentsmaster.web;

import dev.agentsmaster.runner.queue.ProjectQueueExecutor;
import dev.agentsmaster.runner.queue.QueueEntry;
import dev.agentsmaster.runner.queue.QueueRecoveryScanner;
import dev.agentsmaster.runner.queue.RunQueue;
import dev.agentsmaster.runtime.process.EndFacts;
import dev.agentsmaster.runtime.process.LaunchSpec;
import dev.agentsmaster.runtime.process.ProcessSupervisor;
import dev.agentsmaster.runtime.process.RunHandle;
import dev.agentsmaster.runtime.process.StartupReaper;
import dev.agentsmaster.runtime.process.StopOutcome;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * What a restart is allowed to do on its own (design §3.4, F10/F18/F22).
 *
 * <p>The one rule every test here defends: <b>nothing on the startup path continues the queue</b>. Not a
 * clean sweep, not the recovery scan, not an admitted message. A restart always lands on "paused", and
 * only an explicit resume starts the first run — after the user has seen what the previous process left.
 * The second rule is the other half of the same story: a failed inventory must not be read as an empty
 * one, so it makes the queue unready and keeps the explicit resume impossible until the read works.
 */
class WorkbenchLifecycleTest {

    private static final UUID PROJECT = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID CONVERSATION = UUID.fromString("22222222-2222-4222-8222-222222222222");

    private final FakeQueue queue = new FakeQueue();
    private final FakeRunFacts facts = new FakeRunFacts();
    private final FakeSupervisor supervisor = new FakeSupervisor();
    private final CountingBoot boot = new CountingBoot();
    private final List<StartupReaper.StartedRun> registrations = new CopyOnWriteArrayList<>();
    private ProjectQueueExecutor executor;
    private QueueRecoveryScanner scanner;

    @AfterEach
    void stop() {
        if (scanner != null) scanner.close();
        if (executor != null) executor.close();
        scanner = null;
        executor = null;
    }

    /** A fresh install has nothing to clean, and still waits for the user. */
    @Test
    void freshInstallStaysPausedUntilExplicitResume() throws Exception {
        var launches = launchCounter();
        var lifecycle = lifecycle(launches);

        lifecycle.start();

        assertTrue(executor.ready(), "an empty inventory was read successfully");
        assertTrue(executor.paused(), "a restart never continues the queue by itself");
        assertEquals(0, launches.get(), "nothing is dispatched before the explicit continue");
        assertTrue(boot.importsRecovered, "import recovery happens before the console can show a project");
        assertTrue(boot.statusStarted, "the status poller starts last");

        queue.enqueue(entry(1));
        executor.wake();
        Thread.sleep(150);
        assertEquals(0, launches.get(), "a wake is not a resume");

        assertTrue(executor.resumeQueue(), "the explicit continue is accepted once the inventory is read");
        assertFalse(executor.paused());
        assertTrue(awaitLaunches(launches, 1), "the queued run starts after the explicit continue");
    }

    /** A clean restart with queued work waits too: "clean" is not the user's decision. */
    @Test
    void cleanRestartWithQueuedRunsStaysPaused() throws Exception {
        queue.enqueue(entry(2));
        queue.enqueue(entry(1));
        var launches = launchCounter();
        var lifecycle = lifecycle(launches);

        lifecycle.start();
        Thread.sleep(200);

        assertEquals(0, launches.get(), "queued work never starts on its own after a restart");
        assertEquals(2, queue.depth(PROJECT));

        assertTrue(executor.resumeQueue());
        assertTrue(awaitLaunches(launches, 2));
        assertEquals(List.of(1L, 2L), queue.claims, "explicit continue keeps the admission order");
    }

    /** Neither the recovery scan nor a new message is a user decision to continue. */
    @Test
    void scannerAndNewAdmissionDoNotResumeQueue() throws Exception {
        var launches = launchCounter();
        var lifecycle = lifecycle(launches);
        lifecycle.start();

        queue.enqueue(entry(1));
        executor.wake();
        scanner.sweep();

        Thread.sleep(200);
        assertEquals(0, launches.get(), "a scan and a wake must leave the queue paused");
        assertTrue(executor.paused());
        assertEquals(1, queue.depth(PROJECT), "the queued run is still waiting");

        assertTrue(executor.resumeQueue());
        assertTrue(awaitLaunches(launches, 1));
    }

    /** An unreadable inventory is not an empty one: no ready, no resume, and a retry that ends both. */
    @Test
    void failedInitialInventoryBlocksResumeUntilInventoryCanBeRead() throws Exception {
        facts.failNextRead = true;
        var launches = launchCounter();
        var lifecycle = lifecycle(launches);

        lifecycle.start();
        queue.enqueue(entry(1));

        assertFalse(executor.ready(), "a failed read must not be reported as an empty inventory");
        assertTrue(executor.paused());
        assertFalse(executor.resumeQueue(), "the explicit continue is refused until the inventory is known");
        Thread.sleep(150);
        assertEquals(0, launches.get());
        assertEquals(1, queue.depth(PROJECT));

        assertTrue(lifecycle.ensureReady(), "the retry reads the inventory");
        assertTrue(executor.ready());
        assertTrue(executor.paused(), "a successful retry still does not continue the queue");

        assertTrue(executor.resumeQueue());
        assertTrue(awaitLaunches(launches, 1));
    }

    /**
     * One registration failure must not drop the runs behind it, and one unprovable run must not drop the
     * runs behind <em>it</em>: the inventory is taken once, registered once, and swept item by item.
     */
    @Test
    void startupOneFailureDoesNotLoseLaterPendingRuns() {
        var first = new StartupReaper.StartedRun(UUID.randomUUID(), false, false);
        var second = new StartupReaper.StartedRun(UUID.randomUUID(), false, false);
        var third = new StartupReaper.StartedRun(UUID.randomUUID(), false, false);
        facts.rows.addAll(List.of(first, second, third));
        supervisor.unprovable.add(first.runId());
        var lifecycle = lifecycle(new AtomicInteger(), run -> {
            registrations.add(run);
            if (run.runId().equals(first.runId())) throw new IllegalStateException("cleanup store unavailable");
        });
        try {
            lifecycle.start();
        } finally {
            executor.close();
            scanner.close();
        }

        assertEquals(List.of(first, second, third), registrations,
            "every run of the inventory is registered, even after one registration failed");
        assertTrue(facts.interrupted.contains(second.runId()));
        assertTrue(facts.interrupted.contains(third.runId()),
            "the unprovable run does not stop the sweep from finishing the others");
        assertTrue(executor.paused(), "a run that could not be proven gone keeps the queue paused");
        assertTrue(executor.ready(), "the inventory itself was readable");
    }

    private WorkbenchLifecycle lifecycle(AtomicInteger launches) {
        return lifecycle(launches, registrations::add);
    }

    private WorkbenchLifecycle lifecycle(AtomicInteger launches,
                                         java.util.function.Consumer<StartupReaper.StartedRun> register) {
        executor = new ProjectQueueExecutor(queue, entry -> {
            launches.incrementAndGet();
            queue.complete(entry);
        }, 1);
        scanner = new QueueRecoveryScanner(queue, executor, Duration.ofMillis(50));
        return new WorkbenchLifecycle(executor, scanner, new StartupReaper(facts, supervisor), register, boot, false);
    }

    private AtomicInteger launchCounter() {
        return new AtomicInteger();
    }

    private static boolean awaitLaunches(AtomicInteger launches, int expected) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (launches.get() < expected && System.nanoTime() < deadline) Thread.sleep(10);
        return launches.get() == expected;
    }

    private static QueueEntry entry(long sequence) {
        return new QueueEntry(UUID.randomUUID(), PROJECT, CONVERSATION, sequence);
    }

        /** Capacity is modelled as "claimed and not yet complete"; order is the admission sequence, as in SQL. */
    private static final class FakeQueue implements RunQueue {
        private final Map<UUID, List<QueueEntry>> queued = new LinkedHashMap<>();
        private final List<Long> claims = new CopyOnWriteArrayList<>();
        private final AtomicInteger occupying = new AtomicInteger();

        void enqueue(QueueEntry entry) {
            queued.computeIfAbsent(entry.projectId(), ignored -> new ArrayList<>()).add(entry);
            queued.get(entry.projectId()).sort(java.util.Comparator.comparingLong(QueueEntry::admissionSeq));
        }

        void complete(QueueEntry entry) { occupying.decrementAndGet(); }

        int depth(UUID projectId) { return queued.getOrDefault(projectId, List.of()).size(); }

        @Override public List<UUID> projectsWithQueuedRuns() {
            return queued.entrySet().stream().filter(entry -> !entry.getValue().isEmpty())
                .map(Map.Entry::getKey).toList();
        }

        @Override public Optional<QueueEntry> claimNext(UUID projectId, int maxConcurrentRuns) {
            var runs = queued.getOrDefault(projectId, List.of());
            if (runs.isEmpty() || occupying.get() >= maxConcurrentRuns) return Optional.empty();
            var next = runs.remove(0);
            occupying.incrementAndGet();
            claims.add(next.admissionSeq());
            return Optional.of(next);
        }
    }

    private static final class FakeRunFacts implements StartupReaper.RunFacts {
        private final List<StartupReaper.StartedRun> rows = new ArrayList<>();
        private final List<UUID> interrupted = new CopyOnWriteArrayList<>();
        private boolean failNextRead;

        @Override public List<StartupReaper.StartedRun> started() {
            if (failNextRead) {
                failNextRead = false;
                throw new IllegalStateException("connection reset while reading task_run");
            }
            return List.copyOf(rows);
        }

        @Override public boolean recordStopped(UUID runId) { return true; }

        @Override public boolean interruptAtStartup(UUID runId) {
            interrupted.add(runId);
            return true;
        }
    }

    private static final class FakeSupervisor implements ProcessSupervisor {
        private final List<UUID> unprovable = new CopyOnWriteArrayList<>();

        @Override public RunHandle launch(String runId, LaunchSpec spec) {
            throw new UnsupportedOperationException("a restart never launches");
        }

        @Override public StopOutcome stop(String runId) {
            return StopOutcome.unconfirmed("startup never needed a stop");
        }

        @Override public EndFacts endFacts(String runId) { return EndFacts.unknown(); }

        @Override public Optional<Boolean> present(String runId) {
            var id = UUID.fromString(runId);
            return unprovable.contains(id) ? Optional.empty() : Optional.of(false);
        }
    }

    private static final class CountingBoot implements WorkbenchLifecycle.Boot {
        private volatile boolean importsRecovered;
        private volatile boolean statusStarted;

        @Override public void recoverImports() { importsRecovered = true; }

        @Override public void startStatus() { statusStarted = true; }
    }
}
