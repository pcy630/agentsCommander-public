package dev.agentsmaster.runner.queue;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/**
 * Low-frequency sweep that covers the one window the dispatcher cannot see: a submit transaction that
 * committed while the in-memory wake-up was never delivered (design §9.1).
 *
 * <p>It is deliberately not a delivery log. There is no receipt table, no replay queue and no retry
 * counter — the sweep only re-reads the durable queue and pokes the executor. That is safe because
 * dispatch is idempotent: a project already running is skipped, and admission is a single-winner
 * transition in the database, so a sweep that races a normal wake-up admits nothing twice.
 *
 * <p>Since R03 the same tick also carries the one retry the startup path needs: if the very first
 * inventory read failed, the queue is not ready and the sweep asks for it again (design §3.4). Once the
 * inventory is read the owner answers "ready" from then on, so a healthy running task is never re-swept.
 * The scan never resumes the queue: a retried inventory only makes the explicit "continue" possible.
 */
public final class QueueRecoveryScanner implements AutoCloseable {

    /** Chosen to be orders of magnitude slower than the dispatch loop, which is the point. */
    public static final Duration DEFAULT_INTERVAL = Duration.ofSeconds(30);

    private final RunQueue queue;
    private final ProjectQueueExecutor executor;
    private final Duration interval;
    private final Runnable retryCleanup;
    private volatile BooleanSupplier inventoryReady;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "agentsmaster-queue-sweep");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicLong sweeps = new AtomicLong();
    private final AtomicLong lastPending = new AtomicLong();

    public QueueRecoveryScanner(RunQueue queue, ProjectQueueExecutor executor) {
        this(queue, executor, DEFAULT_INTERVAL, () -> { }, () -> true);
    }

    public QueueRecoveryScanner(RunQueue queue, ProjectQueueExecutor executor, Duration interval) {
        this(queue, executor, interval, () -> { }, () -> true);
    }

    public QueueRecoveryScanner(RunQueue queue, ProjectQueueExecutor executor, Duration interval,
                                Runnable retryCleanup) {
        this(queue, executor, interval, retryCleanup, () -> true);
    }

    /**
     * @param inventoryReady asked on every sweep until it answers true; it retries the failed startup
     *                       inventory and must not resume the queue
     */
    public QueueRecoveryScanner(RunQueue queue, ProjectQueueExecutor executor, Duration interval,
                                Runnable retryCleanup, BooleanSupplier inventoryReady) {
        this.queue = Objects.requireNonNull(queue, "queue");
        this.executor = Objects.requireNonNull(executor, "executor");
        if (interval.isNegative() || interval.isZero()) throw new IllegalArgumentException("interval must be positive");
        this.interval = interval;
        this.retryCleanup = Objects.requireNonNull(retryCleanup, "retryCleanup");
        this.inventoryReady = Objects.requireNonNull(inventoryReady, "inventoryReady");
    }

    public void start() {
        scheduler.scheduleWithFixedDelay(this::sweepQuietly, interval.toMillis(), interval.toMillis(),
            TimeUnit.MILLISECONDS);
    }

    /**
     * Binds the owner of the startup inventory, mirroring {@code RunCleanupService#wakeWith}: the scan
     * needs the executor it sweeps and the lifecycle needs the scan, so the edge is set once at startup.
     */
    public void inventoryWith(BooleanSupplier readiness) {
        this.inventoryReady = Objects.requireNonNull(readiness, "readiness");
    }

    /**
     * One sweep. Returns how many projects still had queued work; a value that stays non-zero while
     * nothing runs is the signal that admission is wedged. A sweep that could not establish the startup
     * inventory reports 0 and wakes nothing: reading the queue would be premature, not helpful.
     */
    public int sweep() {
        sweeps.incrementAndGet();
        // Cleanup first: a run whose stop fact or ending just became durable may free capacity for the
        // queue read below. A cleanup failure never prevents the queue wake-up.
        try {
            retryCleanup.run();
        } catch (RuntimeException failure) {
            System.getLogger(QueueRecoveryScanner.class.getName())
                .log(System.Logger.Level.WARNING, "cleanup retry failed during sweep", failure);
        }
        if (!inventoryReady.getAsBoolean()) {
            lastPending.set(0);
            return 0;
        }
        int pending = queue.projectsWithQueuedRuns().size();
        lastPending.set(pending);
        if (pending > 0) executor.wake();
        return pending;
    }

    /** Sweeps performed since construction. */
    public long sweeps() {
        return sweeps.get();
    }

    /** The queue depth observed by the most recent sweep. */
    public long lastPending() {
        return lastPending.get();
    }

    public Duration interval() {
        return interval;
    }

    private void sweepQuietly() {
        try {
            sweep();
        } catch (RuntimeException failure) {
            // A sweep that cannot read the queue changes nothing: the database is still the queue and the
            // next sweep retries. It must never take the dispatcher down with it.
            System.getLogger(QueueRecoveryScanner.class.getName())
                .log(System.Logger.Level.WARNING, "queue recovery sweep failed", failure);
        }
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
    }
}
