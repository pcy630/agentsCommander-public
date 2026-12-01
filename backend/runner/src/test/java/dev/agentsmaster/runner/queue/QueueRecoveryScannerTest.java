package dev.agentsmaster.runner.queue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The sweep that covers "the submit transaction committed but the wake-up never arrived".
 *
 * <p>The point of every assertion here is that the sweep alone — no wake from the submit path — is
 * enough to get a queued run admitted, and that repeating it admits nothing twice.
 */
class QueueRecoveryScannerTest {

    private static final UUID PROJECT = UUID.fromString("44444444-4444-4444-8444-444444444444");
    private static final UUID CONVERSATION = UUID.fromString("55555555-5555-4555-8555-555555555555");

    private final FakeRunQueue queue = new FakeRunQueue();
    private ProjectQueueExecutor executor;
    private QueueRecoveryScanner scanner;

    @AfterEach
    void stop() {
        if (scanner != null) scanner.close();
        if (executor != null) executor.close();
        scanner = null;
        executor = null;
    }

    private static QueueEntry run(long sequence) {
        return new QueueEntry(UUID.randomUUID(), PROJECT, CONVERSATION, sequence);
    }

    @Test
    void theSweepAloneAdmitsARunNobodyWokeTheExecutorFor() throws Exception {
        var started = new CountDownLatch(1);
        executor = new ProjectQueueExecutor(queue, entry -> {
            queue.complete(entry.runId());
            started.countDown();
        });
        scanner = new QueueRecoveryScanner(queue, executor);
        executor.start();
        executor.markReady();
        executor.resumeQueue();
        Thread.sleep(100);

        // No wake() on purpose: this is the window the sweep exists for.
        queue.enqueue(run(1));
        assertEquals(1, scanner.sweep());

        // The loop's own idle poll is five seconds away, so a fast admission can only come from the sweep.
        assertTrue(started.await(2, TimeUnit.SECONDS));
        assertEquals(1, scanner.sweeps());
    }

    @Test
    void repeatingTheSweepNeverAdmitsTheSameRunTwice() throws Exception {
        var admitted = new AtomicInteger();
        var twoDone = new CountDownLatch(2);
        executor = new ProjectQueueExecutor(queue, entry -> {
            admitted.incrementAndGet();
            queue.complete(entry.runId());
            twoDone.countDown();
        });
        scanner = new QueueRecoveryScanner(queue, executor);
        queue.enqueue(run(1));
        queue.enqueue(run(2));
        executor.start();
        executor.markReady();
        executor.resumeQueue();

        scanner.sweep();
        scanner.sweep();
        scanner.sweep();

        assertTrue(twoDone.await(5, TimeUnit.SECONDS));
        assertEquals(2, admitted.get());
        assertEquals(0, queue.depth(PROJECT));
    }

    @Test
    void anEmptyQueueSweepsToZeroWithoutWaking() {
        executor = new ProjectQueueExecutor(queue, entry -> {
            throw new AssertionError("nothing is queued, nothing may run");
        });
        scanner = new QueueRecoveryScanner(queue, executor);

        assertEquals(0, scanner.sweep());
        assertEquals(0, scanner.lastPending());
    }

    @Test
    void everySweepRetriesPendingCleanupEvenWithAnEmptyQueue() {
        var retries = new AtomicInteger();
        executor = new ProjectQueueExecutor(queue, entry -> { });
        scanner = new QueueRecoveryScanner(queue, executor, Duration.ofSeconds(30), retries::incrementAndGet);

        assertEquals(0, scanner.sweep());
        assertEquals(0, scanner.sweep());

        assertEquals(2, retries.get(), "the same tick owns both cleanup retry and the queue wake");
    }

    @Test
    void theDefaultIntervalIsThirtySeconds() {
        assertEquals(Duration.ofSeconds(30), QueueRecoveryScanner.DEFAULT_INTERVAL);
        executor = new ProjectQueueExecutor(queue, entry -> { });
        assertEquals(Duration.ofSeconds(30), new QueueRecoveryScanner(queue, executor).interval());
    }

    @Test
    void startSchedulesRepeatedSweeps() throws Exception {
        executor = new ProjectQueueExecutor(queue, entry -> { });
        scanner = new QueueRecoveryScanner(queue, executor, Duration.ofMillis(50));
        scanner.start();

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (scanner.sweeps() < 2 && System.nanoTime() < deadline) Thread.sleep(20);
        assertTrue(scanner.sweeps() >= 2, "the scanner must keep sweeping on its interval");
    }
}
