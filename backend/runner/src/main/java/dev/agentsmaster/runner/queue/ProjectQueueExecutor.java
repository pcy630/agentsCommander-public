package dev.agentsmaster.runner.queue;

import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.BooleanSupplier;

/**
 * Dispatches queued runs in project order, with one live run per conversation.
 *
 * <p>The database is the queue. Different conversations of the same project may execute concurrently
 * in the project's actual shared directory; an occupied conversation's queued followups do not block
 * other conversations. The queue admits the earliest eligible run by project admission sequence.
 *
 * <p>The executor holds no capacity semaphore and no set of active conversations. Both capacity and
 * conversation occupancy are decided from committed rows by {@link RunQueue#claimNext}. A handler
 * returning cannot release an unproven process stop; only ENDED plus stopped_at frees a started run.
 * The wake semaphore is only a signal, never an execution permit.
 *
 * <p>Restart rule (design §3.4): a fresh process starts <em>paused</em>, and it is not even
 * <em>ready</em> until the startup inventory of the previous process's runs has been read. Queued work is
 * not dispatched until {@link #resumeQueue()} is called explicitly and succeeds, because the first run in
 * a project may be the one that was interrupted by the previous shutdown and the user must see that
 * before the next one starts. Nothing on the startup path calls resume: not the sweep, not the recovery
 * scan, not a new message.
 *
 * <p>The executor never writes run state itself. {@link RunQueue#claimNext} performs the only admission
 * transition it causes, and everything after that belongs to the handler, including settling the run and
 * proving its process group is gone.
 */
public final class ProjectQueueExecutor implements AutoCloseable {

    /** The default global business-run cap; explicit deployment configuration can lower it. */
    public static final int DEFAULT_MAX_CONCURRENT = 4;

    /** Safety poll while idle. The explicit recovery sweep runs on its own, slower interval. */
    static final Duration IDLE_WAIT = Duration.ofSeconds(5);

    /** Short pause after a dispatch so a completion can hand its slot to the next run promptly. */
    static final Duration BUSY_WAIT = Duration.ofMillis(50);

    /** A run in flight. The handler owns everything after admission, including stopping the process. */
    @FunctionalInterface
    public interface RunHandler {
        void run(QueueEntry entry) throws Exception;
    }

    private final RunQueue queue;
    private final RunHandler handler;
    private final int maxConcurrentRuns;
    private final Consumer<QueueEntry> rejectedSubmission;
    private final ExecutorService workers;
    private final BooleanSupplier admissionAllowed;
    private final Semaphore signal = new Semaphore(0);
    private final AtomicLong dispatchedTotal = new AtomicLong();

    private volatile boolean paused = true;
    private volatile boolean ready;
    private volatile boolean draining;
    private volatile boolean closed;
    private Thread loop;

    public ProjectQueueExecutor(RunQueue queue, RunHandler handler) {
        this(queue, handler, DEFAULT_MAX_CONCURRENT);
    }

    public ProjectQueueExecutor(RunQueue queue, RunHandler handler, int maxConcurrentRuns) {
        this(queue, handler, maxConcurrentRuns, entry -> { });
    }

    /**
     * @param rejectedSubmission called when the worker pool refuses a run that was already claimed; the
     *                           run then owns capacity until its cleanup proves otherwise
     */
    public ProjectQueueExecutor(RunQueue queue, RunHandler handler, int maxConcurrentRuns,
                                Consumer<QueueEntry> rejectedSubmission) {
        this(queue, handler, maxConcurrentRuns, rejectedSubmission, () -> true);
    }

    public ProjectQueueExecutor(RunQueue queue, RunHandler handler, int maxConcurrentRuns,
                                Consumer<QueueEntry> rejectedSubmission, BooleanSupplier admissionAllowed) {
        this(queue, handler, maxConcurrentRuns, rejectedSubmission, Executors.newVirtualThreadPerTaskExecutor(), admissionAllowed);
    }

    /** Visible for tests that need a worker pool which is already shut down. */
    ProjectQueueExecutor(RunQueue queue, RunHandler handler, int maxConcurrentRuns,
                         Consumer<QueueEntry> rejectedSubmission, ExecutorService workers) {
        this(queue, handler, maxConcurrentRuns, rejectedSubmission, workers, () -> true);
    }

    ProjectQueueExecutor(RunQueue queue, RunHandler handler, int maxConcurrentRuns,
                         Consumer<QueueEntry> rejectedSubmission, ExecutorService workers, BooleanSupplier admissionAllowed) {
        this.admissionAllowed = Objects.requireNonNull(admissionAllowed, "admissionAllowed");
        this.queue = Objects.requireNonNull(queue, "queue");
        this.handler = Objects.requireNonNull(handler, "handler");
        if (maxConcurrentRuns < 1) throw new IllegalArgumentException("maxConcurrentRuns must be at least 1");
        this.maxConcurrentRuns = maxConcurrentRuns;
        this.rejectedSubmission = Objects.requireNonNull(rejectedSubmission, "rejectedSubmission");
        this.workers = Objects.requireNonNull(workers, "workers");
    }

    /** Starts the dispatch loop. Dispatch stays paused until {@link #resumeQueue()}. */
    public synchronized void start() {
        if (loop != null || closed) throw new IllegalStateException("queue executor already started or closed");
        loop = new Thread(this::runLoop, "agentsmaster-project-queue");
        loop.setDaemon(true);
        loop.start();
    }

    /**
     * Explicit "continue the queue" after a restart. Deliberately a separate call from {@link #start()}:
     * resuming is a user decision, not a side effect of booting.
     *
     * <p>It is refused while the startup inventory is unreadable and while this process was started to
     * drain: in both cases "continue" would mean dispatching work whose predecessor may still be running.
     *
     * @return whether the queue is now unpaused; {@code false} means the request changed nothing
     */
    public boolean resumeQueue() {
        if (!executionAllowed()) return false;
        if (draining) {
            System.getLogger(ProjectQueueExecutor.class.getName()).log(System.Logger.Level.INFO,
                "queue resume refused: this process was started to drain");
            return false;
        }
        if (!ready) {
            System.getLogger(ProjectQueueExecutor.class.getName()).log(System.Logger.Level.INFO,
                "queue resume refused: the startup inventory of previous runs has not been read");
            return false;
        }
        paused = false;
        wake();
        return true;
    }

    /**
     * The startup inventory of the previous process's runs has been read. Called once, by the lifecycle,
     * after {@code StartupReaper.inventory()} returned; it says nothing about whether the user resumed.
     */
    public void markReady() {
        ready = true;
    }

    /** Whether the startup inventory was read. Always false before {@link #markReady()}. */
    public boolean ready() {
        return ready;
    }

    /** This process exists only to drain; no resume is possible, whatever the inventory says. */
    public void holdForDrain() {
        draining = true;
        paused = true;
    }

    public boolean draining() {
        return draining;
    }

    /** Stops admitting new runs. A run already in flight is left alone; its handler owns it. */
    public void pause() {
        paused = true;
    }

    public boolean paused() {
        return paused;
    }

    /** Runs admitted since construction; diagnostics, not a queue depth. */
    public long dispatchedTotal() {
        return dispatchedTotal.get();
    }

    /** Tells the loop that something may have become queueable. Cheap and idempotent. */
    public void wake() {
        signal.release();
    }

    /**
     * One dispatch pass.
     *
     * <p>Package-visible so a test can drive the ordering rules without racing the loop thread.
     *
     * @param admitted runs whose claim succeeded in this pass
     */
    record Pass(int admitted) {}

    synchronized Pass drain() {
        if (closed || paused || !executionAllowed()) return new Pass(0);
        int admitted = 0;
        for (UUID projectId : queue.projectsWithQueuedRuns()) {
            if (closed || paused || !executionAllowed()) break;
            var claimed = queue.claimNext(projectId, maxConcurrentRuns);
            if (claimed.isEmpty()) continue;
            var entry = claimed.get();
            if (!submit(entry)) continue;
            admitted++;
            dispatchedTotal.incrementAndGet();
        }
        return new Pass(admitted);
    }

    /** An observation only: the transactional claim and supervisor still perform authoritative checks. */
    private boolean executionAllowed() {
        try {
            if (admissionAllowed.getAsBoolean()) return true;
        } catch (RuntimeException unavailable) {
            // An unavailable gate is restrictive, just like an explicit denial.
        }
        paused = true;
        return false;
    }

    private boolean submit(QueueEntry entry) {
        try {
            workers.submit(() -> execute(entry));
            return true;
        } catch (RuntimeException rejected) {
            // The row is already RUNNING in the database. Reporting the failure is not enough: the
            // caller registers a cleanup so the claimed run cannot leak its execution capacity forever.
            System.getLogger(ProjectQueueExecutor.class.getName()).log(System.Logger.Level.ERROR,
                "queue worker refused run " + entry.runId(), rejected);
            try {
                rejectedSubmission.accept(entry);
            } catch (RuntimeException registrationFailed) {
                System.getLogger(ProjectQueueExecutor.class.getName()).log(System.Logger.Level.ERROR,
                    "could not register cleanup for refused run " + entry.runId(), registrationFailed);
            }
            return false;
        }
    }

    private void execute(QueueEntry entry) {
        try {
            handler.run(entry);
        } catch (Throwable failure) {
            // The run row keeps whatever the handler committed. It is never released here: only the
            // durable cleanup path may decide that both the ending and the stop fact exist.
            System.getLogger(ProjectQueueExecutor.class.getName())
                .log(System.Logger.Level.ERROR, "queue handler failed for run " + entry.runId(), failure);
        } finally {
            // The same project may have more queued work; ask the loop to look again.
            signal.release();
        }
    }

    private void runLoop() {
        while (!closed) {
            Pass pass = new Pass(0);
            try {
                pass = drain();
            } catch (RuntimeException failure) {
                System.getLogger(ProjectQueueExecutor.class.getName())
                    .log(System.Logger.Level.WARNING, "queue dispatch failed; retrying on the next pass", failure);
            }
            try {
                boolean busy = pass.admitted() > 0;
                signal.tryAcquire((busy ? BUSY_WAIT : IDLE_WAIT).toMillis(), TimeUnit.MILLISECONDS);
            } catch (InterruptedException interrupted) {
                if (closed) return;
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /**
     * Stops dispatching and waits for in-flight handlers.
     *
     * <p>No run is killed here: a handler owns its process group and its terminal write. Closing the
     * queue during shutdown therefore waits, then gives up and leaves the run for the startup reaper.
     */
    @Override
    public void close() {
        closed = true;
        paused = true;
        Thread running;
        synchronized (this) {
            running = loop;
            loop = null;
        }
        if (running != null) {
            running.interrupt();
            try {
                running.join(Duration.ofSeconds(5).toMillis());
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        workers.shutdown();
        try {
            if (!workers.awaitTermination(30, TimeUnit.SECONDS)) workers.shutdownNow();
        } catch (InterruptedException interrupted) {
            workers.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
