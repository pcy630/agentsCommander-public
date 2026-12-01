package dev.agentsmaster.runner.exec;

import dev.agentsmaster.persistence.RunJournal;
import java.time.Duration;

import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The one write path for run events (T1.6): groups normalized drafts into batches and retries an
 * unavailable database with the same event identities.
 *
 * <p>Batching is not an optimisation here, it is the correctness boundary. {@code RunJournal.append}
 * reserves as many consecutive revisions as it inserts and writes them in one transaction, so a batch
 * of N is one revision bump and one commit — a rollback returns the numbers instead of leaving a hole a
 * reconnecting reader could skip. Keeping the batch together in this class is what makes "one
 * transaction, N events" true at the call site rather than a claim about the journal.
 *
 * <p>Retries reuse the draft objects, so every attempt carries the same {@code event_id}. A commit that
 * succeeded but was reported as failed is therefore recognised as a replay by the journal's own
 * {@code event_id} check, which is the only dedupe key that survives a lost receipt. The window is
 * bounded: once it elapses (or the caller abandons the run) the batch fails loudly, and the executor
 * records a lost output instead of pretending the text arrived.
 */
public final class EventBatchWriter {
    private static final Logger LOG = LoggerFactory.getLogger(EventBatchWriter.class);
    /**
     * One call to the journal: one transaction, one revision reservation.
     *
     * <p>Public because {@link TaskExecutor}'s production constructor accepts it: the dispatcher that owns
     * the run (T1.10) lives in another package and supplies the journal-backed sink without a second
     * factory. The writer itself, its retry policy and its failure type stay package-private.
     */
    public interface Sink { int write(List<RunJournal.EventDraft> drafts); }

    /** The database stayed unavailable for the whole window, or the caller gave up on the run. */
    static final class WriteFailed extends RuntimeException {
        WriteFailed(String message, Throwable cause) { super(message, cause); }
    }

    private static final Duration FIRST_BACKOFF = Duration.ofMillis(25);
    private static final Duration MAX_BACKOFF = Duration.ofMillis(250);

    private final Sink sink;
    private final int maxBatch;
    private long written;
    private long batches;
    private long retries;

    EventBatchWriter(Sink sink, int maxBatch) {
        this.sink = Objects.requireNonNull(sink, "sink");
        if (maxBatch < 1) throw new IllegalArgumentException("maxBatch must be positive");
        this.maxBatch = maxBatch;
    }

    /**
     * Writes every draft, in order, splitting into ceiling-sized batches.
     *
     * @param retryWindow how long one batch may keep failing before the whole call fails
     * @param abandon     polled between attempts; true stops retrying (the run ended elsewhere)
     * @return how many rows the journal actually inserted (a replay returns 0)
     */
    int append(List<RunJournal.EventDraft> drafts, Duration retryWindow, BooleanSupplier abandon) {
        if (drafts == null || drafts.isEmpty()) return 0;
        int total = 0;
        for (int from = 0; from < drafts.size(); from += maxBatch) {
            var batch = List.copyOf(drafts.subList(from, Math.min(drafts.size(), from + maxBatch)));
            total += writeBatch(batch, retryWindow, abandon);
        }
        return total;
    }

    private int writeBatch(List<RunJournal.EventDraft> batch, Duration retryWindow, BooleanSupplier abandon) {
        long deadline = System.nanoTime() + retryWindow.toNanos();
        Duration backoff = FIRST_BACKOFF;
        RuntimeException last = null;
        while (true) {
            try {
                int inserted = sink.write(batch);
                written += inserted;
                batches++;
                return inserted;
            } catch (RuntimeException failure) {
                last = failure;
                if (abandon.getAsBoolean()) throw new WriteFailed("Event batch abandoned", failure);
                if (System.nanoTime() >= deadline) {
                    // Database exceptions and event drafts can contain sensitive data; neither belongs in logs.
                    LOG.warn("EventBatchWriter retry window exceeded (batch size: {}, window: {} ms)",
                        batch.size(), retryWindow.toMillis());
                    throw new WriteFailed("Event batch retry window elapsed", failure);
                }
                if (!sleep(backoff)) throw new WriteFailed("Event batch interrupted", failure);
                retries++;
                backoff = backoff.multipliedBy(2);
                if (backoff.compareTo(MAX_BACKOFF) > 0) backoff = MAX_BACKOFF;
            }
        }
    }

    private static boolean sleep(Duration duration) {
        try { Thread.sleep(duration.toMillis()); return true; }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return false; }
    }

    /** Rows the journal actually inserted; a replayed batch contributes nothing. */
    long written() { return written; }
    long batches() { return batches; }
    long retries() { return retries; }
}
