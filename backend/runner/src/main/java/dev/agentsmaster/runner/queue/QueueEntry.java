package dev.agentsmaster.runner.queue;

import java.util.Objects;
import java.util.UUID;

/**
 * One queued run as the executor sees it: the project it belongs to and its position in that project's
 * FIFO. It carries no text, no selection and no state, because the executor never interprets a run — it
 * only decides <em>which</em> run may start next.
 *
 * @param admissionSeq project-scoped, allocated by the database; a burned number is harmless, only the
 *                     relative order matters
 */
public record QueueEntry(UUID runId, UUID projectId, UUID conversationId, long admissionSeq,
                         dev.agentsmaster.persistence.uqueued.CurrentExecutionRepository.ClaimHandle currentExecution,
                         dev.agentsmaster.persistence.workflow.ManagedExecutionRepository.ClaimHandle managedExecution) {

    public QueueEntry(UUID runId,UUID projectId,UUID conversationId,long admissionSeq){this(runId,projectId,conversationId,admissionSeq,null,null);}
    public QueueEntry(UUID runId,UUID projectId,UUID conversationId,long admissionSeq,dev.agentsmaster.persistence.uqueued.CurrentExecutionRepository.ClaimHandle currentExecution){this(runId,projectId,conversationId,admissionSeq,currentExecution,null);}

    public QueueEntry {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(projectId, "projectId");
        Objects.requireNonNull(conversationId, "conversationId");
        if(currentExecution!=null&&managedExecution!=null)throw new IllegalArgumentException("one execution capability per entry");
        if (admissionSeq <= 0) throw new IllegalArgumentException("admissionSeq must be positive");
    }
}
