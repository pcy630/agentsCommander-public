package dev.agentsmaster.runner.queue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The ordering contract of the project queue (SOP T1.4).
 *
 * <p>These cases guard conversation FIFO, independent conversations sharing one directory, global
 * durable capacity, and pause/recovery behavior through real dispatch with a test queue.
 *
 * <p>Capacity is now a durable fact: the fake records a claim as occupying until the test completes it,
 * so a handler that merely returns cannot make the next run admissible. Tests complete the run they own
 * explicitly, the same way the production cleanup writes ENDED + stopped_at.
 */
class ProjectQueueExecutorTest {

    private static final UUID PROJECT_A = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID PROJECT_B = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final UUID CONVERSATION = UUID.fromString("33333333-3333-4333-8333-333333333333");

    private final FakeRunQueue queue = new FakeRunQueue();
    private ProjectQueueExecutor executor;
    private ExecutorService workers;

    @AfterEach
    void stop() {
        if (executor != null) executor.close();
        if (workers != null) workers.shutdownNow();
        executor = null;
        workers = null;
    }

    private static QueueEntry run(UUID project, long sequence) {
        return new QueueEntry(UUID.randomUUID(), project, project.equals(PROJECT_A) ? CONVERSATION : project, sequence);
    }

    @Test void admissionDenialCannotResumeOrDispatchAndRegistrationDoesNotResume() {
        var allowed = new java.util.concurrent.atomic.AtomicBoolean();
        executor = new ProjectQueueExecutor(queue, entry -> {}, 1, entry -> {}, allowed::get);
        executor.markReady();
        assertFalse(executor.resumeQueue());
        assertTrue(executor.paused());
        allowed.set(true);
        assertTrue(executor.paused(), "registration only changes admission, never resumes");
        assertTrue(executor.resumeQueue());
        allowed.set(false);
        queue.enqueue(run(PROJECT_A, 1));
        assertEquals(0, executor.drain().admitted());
        assertEquals(1, queue.depth(PROJECT_A));
        assertTrue(executor.paused());
        allowed.set(true);
        assertEquals(0, executor.drain().admitted(), "registration cannot resume a previously denied queue");
        assertTrue(executor.resumeQueue());
    }

    @Test
    void oneConversationRunsStrictlyByAdmissionSequenceAndNeverInParallel() throws Exception {
        var order = new ConcurrentLinkedQueue<Long>();
        var inFlight = new AtomicInteger();
        var peak = new AtomicInteger();
        var done = new CountDownLatch(3);
        executor = new ProjectQueueExecutor(queue, entry -> {
            order.add(entry.admissionSeq());
            peak.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
            Thread.sleep(20);
            inFlight.decrementAndGet();
            queue.complete(entry.runId());
            done.countDown();
        }, 3);

        // Queued before the loop starts, in the wrong order on purpose: the sequence number decides.
        queue.enqueue(run(PROJECT_A, 3));
        queue.enqueue(run(PROJECT_A, 1));
        queue.enqueue(run(PROJECT_A, 2));
        executor.start();
        executor.markReady();
        executor.resumeQueue();

        assertTrue(done.await(10, TimeUnit.SECONDS), "all three runs should finish");
        assertEquals(List.of(1L, 2L, 3L), List.copyOf(order));
        assertEquals(1, peak.get(), "one conversation must never run two tasks at once");
    }

    @Test
    void aBusyProjectDoesNotStopAnotherProjectFromRunning() throws Exception {
        var releaseA = new CountDownLatch(1);
        var aStarted = new CountDownLatch(1);
        var bFinished = new CountDownLatch(1);
        executor = new ProjectQueueExecutor(queue, entry -> {
            if (entry.projectId().equals(PROJECT_A)) {
                aStarted.countDown();
                releaseA.await(10, TimeUnit.SECONDS);
            }
            queue.complete(entry.runId());
            if (entry.projectId().equals(PROJECT_B)) bFinished.countDown();
        }, 2);
        queue.enqueue(run(PROJECT_A, 1));
        executor.start();
        executor.markReady();
        executor.resumeQueue();
        assertTrue(aStarted.await(10, TimeUnit.SECONDS));

        queue.enqueue(run(PROJECT_B, 2));
        executor.wake();
        assertTrue(bFinished.await(5, TimeUnit.SECONDS), "project B must not wait for project A");
        releaseA.countDown();
    }

    @Test
    void theGlobalCapOfOneKeepsTheSecondProjectQueued() throws Exception {
        var releaseA = new CountDownLatch(1);
        var aStarted = new CountDownLatch(1);
        var bStarted = new CountDownLatch(1);
        var bDone = new CountDownLatch(1);
        executor = new ProjectQueueExecutor(queue, entry -> {
            if (entry.projectId().equals(PROJECT_A)) {
                aStarted.countDown();
                releaseA.await(10, TimeUnit.SECONDS);
            } else {
                bStarted.countDown();
            }
            queue.complete(entry.runId());
            if (entry.projectId().equals(PROJECT_B)) bDone.countDown();
        }, 1);
        queue.enqueue(run(PROJECT_A, 1));
        executor.start();
        executor.markReady();
        executor.resumeQueue();
        assertTrue(aStarted.await(10, TimeUnit.SECONDS));

        queue.enqueue(run(PROJECT_B, 2));
        executor.wake();
        assertFalse(bStarted.await(300, TimeUnit.MILLISECONDS), "the single global slot is still taken by A");

        releaseA.countDown();
        assertTrue(bStarted.await(5, TimeUnit.SECONDS), "the slot must be handed over when A completes");
        assertTrue(bDone.await(5, TimeUnit.SECONDS));
    }

    @Test
    void aFreshProcessStaysPausedUntilTheQueueIsExplicitlyResumed() throws Exception {
        var started = new CountDownLatch(1);
        executor = new ProjectQueueExecutor(queue, entry -> {
            queue.complete(entry.runId());
            started.countDown();
        });
        executor.start();
        assertTrue(executor.paused(), "a restart must not dispatch anything by itself");

        queue.enqueue(run(PROJECT_A, 1));
        executor.wake();
        assertFalse(started.await(500, TimeUnit.MILLISECONDS), "queued work must wait for an explicit resume");
        assertEquals(1, queue.depth(PROJECT_A));

        executor.markReady();
        executor.resumeQueue();
        assertTrue(started.await(5, TimeUnit.SECONDS));
        assertFalse(executor.paused());
    }

    @Test
    void aLostClaimDispatchesNothingAndReleasesTheSlotAfterTheWinnerCompletes() throws Exception {
        var started = new CountDownLatch(1);
        executor = new ProjectQueueExecutor(queue, entry -> {
            queue.complete(entry.runId());
            started.countDown();
        }, 1);
        executor.start();
        executor.markReady();
        executor.resumeQueue();

        // The other executor wins this run: this one must neither dispatch it nor free its slot.
        queue.refuseClaims(1);
        var contested = run(PROJECT_A, 1);
        queue.enqueue(contested);
        executor.wake();

        Thread.sleep(300);
        assertEquals(1, started.getCount());
        assertEquals(0, queue.depth(PROJECT_A));
        assertTrue(queue.isOccupying(contested.runId()), "the winner's live run still owns capacity");

        var next = run(PROJECT_B, 2);
        queue.enqueue(next);
        executor.wake();
        assertFalse(started.await(300, TimeUnit.MILLISECONDS), "an unproven claim must not admit another run");

        // The other executor eventually commits both facts; only then may this queue hand out the slot.
        queue.complete(contested.runId());
        executor.wake();
        assertTrue(started.await(5, TimeUnit.SECONDS), "the released slot must admit the next run");
    }

    @Test
    void aFailedRunKeepsCapacityUntilCleanupReleasesIt() throws Exception {
        var attempts = new AtomicInteger();
        var firstEntry = new AtomicReference<QueueEntry>();
        var firstFailed = new CountDownLatch(1);
        var secondStarted = new CountDownLatch(1);
        executor = new ProjectQueueExecutor(queue, entry -> {
            if (attempts.incrementAndGet() == 1) {
                firstEntry.set(entry);
                firstFailed.countDown();
                throw new IllegalStateException("native launch failed");
            }
            queue.complete(entry.runId());
            secondStarted.countDown();
        });
        queue.enqueue(run(PROJECT_A, 1));
        queue.enqueue(run(PROJECT_A, 2));
        executor.start();
        executor.markReady();
        executor.resumeQueue();

        assertTrue(firstFailed.await(5, TimeUnit.SECONDS));
        assertFalse(secondStarted.await(400, TimeUnit.MILLISECONDS),
            "a failed handler must not release a slot it was never proven to leave");
        assertTrue(queue.isOccupying(firstEntry.get().runId()));

        queue.complete(firstEntry.get().runId());
        executor.wake();
        assertTrue(secondStarted.await(5, TimeUnit.SECONDS),
            "cleanup proving both facts must release the conversation");
    }

    @Test
    void aWakeAfterAnIdlePeriodAdmitsACommittedRun() throws Exception {
        var started = new CountDownLatch(1);
        executor = new ProjectQueueExecutor(queue, entry -> {
            queue.complete(entry.runId());
            started.countDown();
        });
        executor.start();
        executor.markReady();
        executor.resumeQueue();
        Thread.sleep(100);

        queue.enqueue(run(PROJECT_A, 1));
        executor.wake();

        assertTrue(started.await(2, TimeUnit.SECONDS));
    }

    @Test
    void closeStopsAdmission() throws Exception {
        var started = new CountDownLatch(1);
        executor = new ProjectQueueExecutor(queue, entry -> started.countDown());
        executor.start();
        executor.markReady();
        executor.resumeQueue();
        executor.close();

        queue.enqueue(run(PROJECT_A, 1));
        assertFalse(started.await(300, TimeUnit.MILLISECONDS));
        assertEquals(1, queue.depth(PROJECT_A));
    }

    @Test
    void anotherConversationStartsWhileTheFirstAndItsFollowupAreOccupied() throws Exception {
        var release = new CountDownLatch(1);
        var firstStarted = new CountDownLatch(1);
        var otherStarted = new CountDownLatch(1);
        var followupStarted = new CountDownLatch(1);
        var first = new QueueEntry(UUID.randomUUID(), PROJECT_A, CONVERSATION, 1);
        var followup = new QueueEntry(UUID.randomUUID(), PROJECT_A, CONVERSATION, 2);
        var other = new QueueEntry(UUID.randomUUID(), PROJECT_A, UUID.randomUUID(), 3);
        executor = new ProjectQueueExecutor(queue, entry -> {
            if (entry.runId().equals(first.runId())) firstStarted.countDown();
            if (entry.runId().equals(other.runId())) otherStarted.countDown();
            if (entry.runId().equals(followup.runId())) followupStarted.countDown();
            release.await(10, TimeUnit.SECONDS);
            queue.complete(entry.runId());
        }, 4);
        queue.enqueue(first);
        queue.enqueue(followup);
        queue.enqueue(other);
        executor.start();
        executor.markReady();
        executor.resumeQueue();
        try {
            assertTrue(firstStarted.await(3, TimeUnit.SECONDS));
            assertTrue(otherStarted.await(3, TimeUnit.SECONDS), "A's queued followup must not block B in the same directory");
            assertFalse(followupStarted.await(150, TimeUnit.MILLISECONDS), "one conversation still runs in FIFO order");
        } finally { release.countDown(); }
        assertTrue(followupStarted.await(3, TimeUnit.SECONDS));
    }

    @Test
    void theDefaultAdmitsFourConversationsAndKeepsTheFifthQueued() throws Exception {
        var release = new CountDownLatch(1);
        var fourStarted = new CountDownLatch(4);
        var fifthStarted = new CountDownLatch(1);
        var entries = java.util.stream.LongStream.rangeClosed(1, 5)
            .mapToObj(seq -> new QueueEntry(UUID.randomUUID(), PROJECT_A, UUID.randomUUID(), seq)).toList();
        executor = new ProjectQueueExecutor(queue, entry -> {
            if (entry.runId().equals(entries.get(4).runId())) fifthStarted.countDown();
            else fourStarted.countDown();
            release.await(10, TimeUnit.SECONDS);
            queue.complete(entry.runId());
        });
        entries.forEach(queue::enqueue);
        executor.start();
        executor.markReady();
        executor.resumeQueue();
        try {
            assertTrue(fourStarted.await(3, TimeUnit.SECONDS), "the default capacity is four business runs");
            assertFalse(fifthStarted.await(150, TimeUnit.MILLISECONDS));
            assertEquals(4, queue.occupyingCount());
        } finally { release.countDown(); }
        assertTrue(fifthStarted.await(3, TimeUnit.SECONDS));
    }

    @Test
    void rejectedWorkerSubmissionRegistersCleanup() throws Exception {
        workers = Executors.newSingleThreadExecutor();
        workers.shutdown();
        var rejected = new AtomicReference<QueueEntry>();
        executor = new ProjectQueueExecutor(queue, entry -> {
            throw new AssertionError("a refused submission must not reach the handler");
        }, 1, rejected::set, workers);
        executor.markReady();
        executor.resumeQueue();

        var entry = run(PROJECT_A, 1);
        queue.enqueue(entry);
        var pass = executor.drain();

        assertEquals(0, pass.admitted());
        assertEquals(entry.runId(), rejected.get().runId(),
            "a claimed run whose worker was refused must be handed to cleanup, not forgotten");
        assertTrue(queue.isOccupying(entry.runId()), "the claim stays durable until cleanup resolves it");
        assertEquals(0, queue.depth(PROJECT_A));
    }
}
