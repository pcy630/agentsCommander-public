package dev.agentsmaster.web;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.persistence.RepositoryException;
import dev.agentsmaster.persistence.RequestLimits;
import dev.agentsmaster.persistence.TaskRunRepository;
import dev.agentsmaster.runner.queue.ProjectQueueExecutor;
import dev.agentsmaster.runner.run.RunCleanupService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * The one queue command the design requires to be explicit: "continue where we stopped" (design §3.4).
 *
 * <p>Every restart — clean or not — lands on {@code paused}, and the queue is not even {@code ready}
 * until the startup inventory of the previous process's runs has been read. This endpoint reports both
 * facts plus the durable counts a reader needs to understand what is waiting, and it is the only way to
 * continue: a scan, a wake and a newly admitted message all leave the queue exactly as it was.
 *
 * <p>It is deliberately not a scheduler control panel: there is no priority, no pause-per-project and no
 * cancel-everything here, because the queue's order is {@code admission_seq} and nothing else. A resume
 * does not clear durable occupancy or resend anything: it only lifts the human pause.
 */
@RestController
public final class QueueController {

    /**
     * What the console may show about the queue; never a per-run view (those come from their runs).
     *
     * @param ready              the startup inventory was read, so "continue" is possible at all
     * @param occupyingRuns      runs that still own capacity, by the durable predicate of design §3.1
     * @param pendingCleanupRuns runs whose ending or stop fact is not durable yet
     */
    public record QueueState(boolean paused, boolean ready, long queuedRuns, long occupyingRuns,
                             long pendingCleanupRuns, long dispatched) {}

    private final ProjectQueueExecutor queue;
    private final TaskRunRepository runs;
    private final RunCleanupService cleanup;

    public QueueController(ProjectQueueExecutor queue, TaskRunRepository runs, RunCleanupService cleanup) {
        this.queue = queue;
        this.runs = runs;
        this.cleanup = cleanup;
    }

    @GetMapping("/api/queue")
    public QueueState state() {
        return new QueueState(queue.paused(), queue.ready(), runs.countQueuedRuns(),
            runs.countOccupyingRuns(), cleanup.pendingCount(), queue.dispatchedTotal());
    }

    @PostMapping("/api/queue/resume")
    public ResponseEntity<QueueState> resume(@RequestHeader("X-CSRF-Token") String csrf) {
        RequestLimits.text(csrf, 512);
        // Startup, drain and execution admission checks all precede changing the paused state.
        if (!queue.ready() || queue.draining() || !queue.resumeQueue()) {
            throw new RepositoryException(ErrorCode.STATE_CONFLICT);
        }
        return ResponseEntity.accepted().body(state());
    }
}
