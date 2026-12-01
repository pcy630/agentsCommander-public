package dev.agentsmaster.runner.queue;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The durable queue the executor reads. The database is the queue; memory is only an index over it.
 *
 * <p>Every method is a read of committed state except {@link #claimNext(UUID, int)}, which is the single
 * admission decision: capacity, conversation occupancy, FIFO choice and the queued-to-running transition all
 * happen in one short transaction. Keeping this a narrow port has two consequences that matter: the
 * executor holds no second copy of the queue, and the ordering rules can be tested without a database.
 */
public interface RunQueue {

    /**
     * Projects that currently have at least one queued run, ordered by their earliest admission
     * sequence. A project appears once no matter how many runs it has queued.
     */
    List<UUID> projectsWithQueuedRuns();

    /**
     * The next run this project may execute, already moved from queued to running, or empty when the
     * project has no eligible queued conversation or no global capacity is free.
     * An occupied conversation is skipped; other conversations in its project can run concurrently.
     *
     * @param maxConcurrentRuns the global cap read from durable occupancy; a historical overlap above
     *                          the cap admits nothing
     */
    Optional<QueueEntry> claimNext(UUID projectId, int maxConcurrentRuns);
}
