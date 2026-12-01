package dev.agentsmaster.runtime.process;

import dev.agentsmaster.domain.RunEndReason;
import dev.agentsmaster.persistence.RunJournal;
import dev.agentsmaster.persistence.TaskRunRepository;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * {@link StartupReaper.RunFacts} over {@code task_run}: the only place that knows the run's state
 * vocabulary, so the sweep itself stays free of SQL and of the words {@code ENDED} or {@code INTERRUPTED}.
 */
public final class TaskRunFacts implements StartupReaper.RunFacts {
    private final TaskRunRepository runs;
    private final RunJournal journal;

    public TaskRunFacts(TaskRunRepository runs, RunJournal journal) {
        this.runs = Objects.requireNonNull(runs, "runs");
        this.journal = Objects.requireNonNull(journal, "journal");
    }

    @Override public List<StartupReaper.StartedRun> started() {
        return runs.listOccupyingStarted().stream()
            .map(run -> new StartupReaper.StartedRun(run.runId(), run.terminal(), run.stopped()))
            .toList();
    }

    @Override public boolean recordStopped(UUID runId) {
        return runs.recordStopped(runId);
    }

    /**
     * Ends the run through the journal so the terminal row, its revision, the reply projection and the
     * decision expiry commit together. A native outcome recorded before the crash is kept; the startup
     * marker only fills an absent one.
     */
    @Override public boolean interruptAtStartup(UUID runId) {
        String nativeOutcome = runs.find(runId).map(TaskRunRepository.TaskRun::nativeOutcome).orElse(null);
        String outcome = nativeOutcome == null || nativeOutcome.isBlank()
            ? "interrupted_at_startup"
            : nativeOutcome;
        return journal.settle(runId, RunEndReason.INTERRUPTED, outcome).isPresent();
    }
}
