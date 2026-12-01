package dev.agentsmaster.web;

import dev.agentsmaster.runner.queue.ProjectQueueExecutor;
import dev.agentsmaster.runner.queue.QueueRecoveryScanner;
import dev.agentsmaster.runtime.process.StartupReaper;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * What this process does once the context is up, in the only order that keeps a restart honest.
 *
 * <p>The order is the substance of this class:
 *
 * <ol>
 *   <li><b>Inventory, register, then sweep.</b> One read names every run the previous process left
 *       holding execution; each of them is registered with the cleanup service <em>before</em> the first
 *       stop is attempted. A run that cannot be proven stopped is therefore already on the retry list,
 *       and a single failure cannot take the rest of the list with it.</li>
 *   <li><b>Readiness, not permission.</b> A successful inventory makes the queue <em>ready</em> — able to
 *       be continued — and nothing more. The queue stays paused: the user has to see what a restart
 *       interrupted before the next run of that project starts (design §3.4).</li>
 *   <li><b>Imports before the console, status last.</b> An import that was cloning when the previous
 *       process died is either finished or reported interrupted before anyone can see a half-registered
 *       project; the status poller starts after the queue is in a known state.</li>
 * </ol>
 *
 * <p>A failed inventory is not an empty inventory: the queue stays unready and paused, and the recovery
 * scan retries that one read. A failed sweep likewise leaves the queue paused with the unfinished runs
 * registered, because "we could not prove it" is not "it is gone".
 */
final class WorkbenchLifecycle {

    /** The two boot steps this class owns besides the queue, injected so their place in the order is testable. */
    interface Boot {
        void recoverImports();
        void startStatus();
    }

    private final ProjectQueueExecutor queue;
    private final QueueRecoveryScanner scanner;
    private final StartupReaper reaper;
    private final Consumer<StartupReaper.StartedRun> registerStartup;
    private final Boot boot;
    private final boolean drain;
    private final AtomicBoolean ready = new AtomicBoolean();

    WorkbenchLifecycle(ProjectQueueExecutor queue, QueueRecoveryScanner scanner, StartupReaper reaper,
                       Consumer<StartupReaper.StartedRun> registerStartup, Boot boot, boolean drain) {
        this.queue = Objects.requireNonNull(queue, "queue");
        this.scanner = Objects.requireNonNull(scanner, "scanner");
        this.reaper = Objects.requireNonNull(reaper, "reaper");
        this.registerStartup = Objects.requireNonNull(registerStartup, "registerStartup");
        this.boot = Objects.requireNonNull(boot, "boot");
        this.drain = drain;
    }

    void start() {
        if (drain) queue.holdForDrain();
        // The scan is the retry owner for this one read, and for nothing else.
        scanner.inventoryWith(this::ensureReady);
        ensureReady();
        boot.recoverImports();
        scanner.start();
        queue.start();
        boot.startStatus();
    }

    /**
     * Reads the startup inventory once and registers every leftover run before the first stop.
     *
     * <p>Idempotent: once the inventory was read the answer is "ready" forever, so the recovery scan can
     * ask on every tick without re-reading a healthy deployment or touching a run this JVM started.
     *
     * @return whether the queue is ready; {@code false} means the read failed and must be retried
     */
    boolean ensureReady() {
        if (ready.get()) return true;
        synchronized (this) {
            if (ready.get()) return true;
            var log = System.getLogger(WorkbenchLifecycle.class.getName());
            List<StartupReaper.StartedRun> inventory;
            try {
                inventory = reaper.inventory();
            } catch (RuntimeException unreadable) {
                // An unreadable inventory says nothing about what is still running.
                log.log(System.Logger.Level.WARNING,
                    "Startup inventory could not be read; the queue stays unready and paused", unreadable);
                return false;
            }
            for (var run : inventory) register(run);
            StartupReaper.Report report = null;
            try {
                report = reaper.reap(inventory);
                log.log(System.Logger.Level.INFO, "Startup sweep: released=" + report.released()
                    + " interrupted=" + report.interrupted() + " kept=" + report.kept()
                    + " pending=" + report.pending().size());
            } catch (RuntimeException sweepFailed) {
                log.log(System.Logger.Level.WARNING,
                    "Startup sweep failed; every unfinished run stays registered for retry", sweepFailed);
            }
            ready.set(true);
            queue.markReady();
            log.log(System.Logger.Level.INFO, "Queue ready but paused: "
                + (report == null ? "the sweep failed" : report.pending().isEmpty()
                    ? "nothing is left running"
                    : report.pending().size() + " run(s) still own their slot")
                + "; POST /api/queue/resume continues it in admission order");
            return true;
        }
    }

    /** One registration is independent of the others: a failure must not drop the following runs. */
    private void register(StartupReaper.StartedRun run) {
        try {
            registerStartup.accept(run);
        } catch (RuntimeException registrationFailed) {
            System.getLogger(WorkbenchLifecycle.class.getName()).log(System.Logger.Level.WARNING,
                "could not register startup cleanup for run " + run.runId(), registrationFailed);
        }
    }
}
