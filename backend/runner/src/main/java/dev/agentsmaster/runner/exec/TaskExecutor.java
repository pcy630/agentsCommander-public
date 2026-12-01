package dev.agentsmaster.runner.exec;

import dev.agentsmaster.adapter_api.AgentEventSink;
import dev.agentsmaster.adapter_api.EofState;
import dev.agentsmaster.adapter_api.RawAgentEvent;
import dev.agentsmaster.domain.RunEndReason;
import dev.agentsmaster.persistence.RunJournal;
import dev.agentsmaster.persistence.TaskRunRepository;
import dev.agentsmaster.runner.OutputSettlement;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The single event pipeline of a run (T1.6), replacing the two per-provider workers.
 *
 * <p>The pipeline itself has no vendor in it: a {@link Policy} decides what a frame means, a
 * {@link RunPort} owns the run's durable facts, and {@link EventBatchWriter} owns the write. What is
 * shared — and therefore only implemented once — is the part that used to be copied into both providers:
 *
 * <ul>
 *   <li><b>Admission is cheap and never touches the database.</b> {@link #accept} only classifies and
 *       queues; a native reader thread therefore cannot be blocked by a slow commit.</li>
 *   <li><b>Batches leave as batches.</b> Frames handed out by the queue are normalized together and
 *       written in one call, which the journal turns into one transaction and one revision reservation.</li>
 *   <li><b>The terminal is the outcome, the close is the EOF.</b> Neither is inferred from a timeout:
 *       a terminal sets the end reason, a close carries the {@link EofState}. A terminal also ends the
 *       turn, so a missing close leaves the EOF unobserved, not a finished turn a gap.</li>
 *   <li><b>A gate is a gap, not a crash.</b> When the queue stops admitting text, the executor keeps
 *       writing what it already holds, still accepts the terminal and the close, and settles with
 *       {@code output_complete=false}. Text may be lost; the outcome is not.</li>
 * </ul>
 *
 * <p>Three independent facts are written, never merged into one status: the end reason
 * ({@link Policy#endReason}), the output integrity ({@link TaskRunRepository.OutputIntegrity}) and the
 * process group's own stop (the caller's concern, signalled through {@link RunPort#terminate}).
 */
public final class TaskExecutor implements AgentEventSink, OutputSettlement, AutoCloseable {
    /** The five counters the SOP asks for; {@code written} is the writer's, the rest are the queue's. */
    public record Counters(long enqueued, long merged, long written, long dropped, long timedOut) {
        public long lost() { return dropped + timedOut; }
    }

    /**
     * The vendor seam. Everything here is protocol knowledge and nothing here is scheduling, storage or
     * retry policy — a new provider supplies a policy, it does not modify this class.
     */
    public interface Policy {
        /** Whether this frame belongs to this run at all (identity, epoch, credential-free allow-list). */
        boolean accept(RawAgentEvent frame);
        /** The frame that carries the turn's outcome. */
        boolean terminal(RawAgentEvent frame);
        /** The frame that carries the transport's EOF and its {@link EofState} fact. */
        boolean endOfStream(RawAgentEvent frame);
        /** A native request the user must answer; retained in its own slot, never squeezed out by text. */
        boolean decision(RawAgentEvent frame);
        /** Replaces the queue tail with one merged frame, or {@code null} when the two cannot merge. */
        RawAgentEvent merge(RawAgentEvent tail, RawAgentEvent incoming);
        /** One native frame to zero or one durable event; empty means "known non-public, not persisted". */
        Optional<RunJournal.EventDraft> normalize(RawAgentEvent frame);
        /** The end reason the protocol itself states, empty when it does not state one. */
        Optional<RunEndReason> endReason(RawAgentEvent frame);
        /** The native wording of the outcome, as evidence; never a state. */
        default String nativeOutcome(RawAgentEvent frame) { return null; }
        /** The EOF fact carried by an end-of-stream frame; unobserved stays {@link EofState#UNKNOWN}. */
        default EofState eofState(RawAgentEvent frame) { return EofState.UNKNOWN; }
    }

    /**
     * The run's durable facts, so the pipeline owns no SQL and no state vocabulary.
     *
     * <p>{@link #active()} is polled while the run is executing and must be cheap; an implementation is
     * expected to cache a database read rather than query per poll.
     */
    public interface RunPort {
        /** The persisted end of this run; empty means the row cannot be read (including "missing"). */
        record PersistedEnd(String state, boolean terminal, boolean outputComplete) {}
        /** False once the run ended elsewhere (cancelled, settled by a supervisor, deleted). */
        boolean active();
        /**
         * Reads the committed row back. A terminal here is the only proof that lets an abandoned or
         * compare-and-set-losing executor complete normally; a missing or unreadable row proves nothing.
         */
        Optional<PersistedEnd> persistedEnd();
        /** Surfaces a decision request; the queue already guaranteed it was not dropped. */
        default void onDecision(RawAgentEvent frame) {}
        /**
         * Commits the terminal row and its output facts in one transaction; empty when the run was
         * already settled. A failure must be thrown, never reported as a completed settlement.
         */
        OptionalLong settle(RunEndReason reason, String nativeOutcome,
                            TaskRunRepository.OutputIntegrity output);
        /** Distinguishes a real native terminal, including one whose outcome is UNKNOWN. */
        default OptionalLong settle(RunEndReason reason, String nativeOutcome,
                                    TaskRunRepository.OutputIntegrity output, boolean nativeTerminalObserved) {
            return settle(reason, nativeOutcome, output);
        }
        /** Stops the process group after a gate tripped. The driver owns the mechanism, not this class. */
        default void terminate() {}
    }

    private static final int MAX_BATCH_FRAMES = 64;
    /** How long one batch may keep failing before its text is declared lost. Matches the SOP's 30 s. */
    private static final Duration WRITE_WINDOW = Duration.ofSeconds(30);
    /** A terminal without a close is a gap, but the close may legitimately be a few milliseconds late. */
    private static final Duration TERMINAL_GRACE = Duration.ofSeconds(5);
    private static final Duration IDLE_PARK = Duration.ofMillis(5);

    private final UUID runId;
    private final Policy policy;
    private final RunPort port;
    private final EventBatchWriter writer;
    private final NativeFrameQueue queue;
    private final Clock clock;
    private final Duration writeWindow;
    private final Duration terminalGrace;
    private final CompletableFuture<Boolean> settlement = new CompletableFuture<>();
    private final Thread thread;
    /**
     * The first native terminal observed on the receive side. It is captured before the frame is queued, so
     * a close, a STOPPING read or a failed event write can no longer hide an outcome that already arrived.
     */
    private final AtomicReference<TerminalFacts> terminalFacts = new AtomicReference<>();
    /**
     * The dispatcher's known failure, used only when no native terminal was observed. It is a candidate,
     * never a synthesized native frame: the executor's own output facts still decide integrity.
     */
    private final AtomicReference<TerminalFacts> dispatcherFailure = new AtomicReference<>();
    private volatile boolean closing;
    private volatile SettlementIntent finalIntent;

    private record TerminalFacts(RunEndReason reason, String nativeOutcome) {}

    public TaskExecutor(UUID runId, Policy policy, RunPort port, EventBatchWriter.Sink sink, Clock clock) {
        this(runId, policy, port, sink, clock, NativeFrameQueue.MAX_UNWRITTEN_BYTES, WRITE_WINDOW, TERMINAL_GRACE);
    }

    /** Visible for tests that need compressed budgets instead of the production 10 MiB / 30 s / 5 s. */
    TaskExecutor(UUID runId, Policy policy, RunPort port, EventBatchWriter.Sink sink, Clock clock,
                 long byteBudget, Duration writeWindow, Duration terminalGrace) {
        this.runId = Objects.requireNonNull(runId, "runId");
        this.policy = Objects.requireNonNull(policy, "policy");
        this.port = Objects.requireNonNull(port, "port");
        this.writer = new EventBatchWriter(sink, MAX_BATCH_FRAMES);
        this.clock = Objects.requireNonNull(clock, "clock");
        this.writeWindow = Objects.requireNonNull(writeWindow, "writeWindow");
        this.terminalGrace = Objects.requireNonNull(terminalGrace, "terminalGrace");
        this.queue = new NativeFrameQueue(policy::terminal, policy::endOfStream, policy::decision,
            frame -> frame.payload().toString().length(), policy::merge, clock, byteBudget);
        this.thread = Thread.ofVirtual().name("run-executor-" + runId).unstarted(this::runGuarded);
    }

    /** Starts the reader. Nothing else in this class runs on the caller's thread. */
    public void start() { thread.start(); }

    /**
     * Closing protocol for a dispatcher that already knows why the turn cannot continue.
     *
     * <p>The candidate is used only when this executor has observed no native terminal. A real terminal
     * (including one whose protocol reason is {@code UNKNOWN} with no detail) always wins. The output
     * integrity is computed by the executor; the candidate contributes only reason and native detail.
     */
    public void closeWith(RunEndReason reason, String nativeOutcome) {
        Objects.requireNonNull(reason, "reason");
        dispatcherFailure.compareAndSet(null, new TerminalFacts(reason, nativeOutcome));
        close();
    }

    @Override public void accept(RawAgentEvent frame) {
        if (closing) return;
        if (!policy.accept(frame)) return;
        if (policy.terminal(frame)) {
            terminalFacts.compareAndSet(null, new TerminalFacts(
                policy.endReason(frame).orElse(RunEndReason.UNKNOWN), policy.nativeOutcome(frame)));
        }
        queue.offer(frame);
    }

    @Override public CompletionStage<Boolean> settled() { return settlement; }

    public Counters counters() {
        return new Counters(queue.enqueued(), queue.merged(), writer.written(), queue.dropped(), queue.timedOut());
    }

    /** Reports unexpected thread exits if the JVM can still allocate and execute this handler. */
    private void runGuarded() {
        try {
            run();
        } catch (Error fatal) {
            // A JVM-level failure must still reach the runtime after the settlement recorded what the
            // thread knew; swallowing it here would hide an OOM or a stack overflow.
            failUnexpected(fatal);
            throw fatal;
        } catch (RuntimeException failure) {
            failUnexpected(failure);
        } finally {
            if (!settlement.isDone()) failUnexpected(new IllegalStateException("executor exited without a settlement"));
        }
    }

    private void failUnexpected(Throwable failure) {
        if (settlement.isDone()) return;
        var candidate = finalIntent;
        if (candidate == null) {
            var nativeTerminal = terminalFacts.get();
            candidate = new SettlementIntent(nativeTerminal == null ? RunEndReason.UNKNOWN : nativeTerminal.reason(),
                nativeTerminal == null ? null : nativeTerminal.nativeOutcome(),
                new TaskRunRepository.OutputIntegrity(true, EofState.UNKNOWN, queue.dropped(), false), nativeTerminal != null);
        }
        settlement.completeExceptionally(new SettlementFailed(candidate, failure));
    }

    private void run() {
        EofState eof = EofState.UNKNOWN;
        boolean truncated = false, abandoned = false;
        RunEndReason reason = RunEndReason.UNKNOWN;
        String outcome = null;
        Error fatal = null;
        java.time.Instant terminalAt = null;
        try {
            while (!closing) {
                if (!port.active()) {
                    // Someone else settled this run (cancellation, supervisor). Writing a second outcome
                    // or a second integrity verdict here would overwrite the real one.
                    abandoned = true;
                    return;
                }
                if (queue.expireIfStale(clock.instant())) {
                    truncated = true;
                    port.terminate();
                }
                // The byte gate is a truncation too: text was refused, so the output is not complete even
                // when the native terminal and a clean close both arrive afterwards.
                if (queue.state() != NativeFrameQueue.State.OPEN) truncated = true;
                if (writeBatch()) continue;
                // A close that already arrived is a fact about the stream, whatever else is pending: it is
                // read before the grace below can decide that the EOF will never be observed. On a slow
                // write the terminal can take longer than the grace to persist, and breaking first would
                // record a stream that closed cleanly as one whose EOF was never seen.
                var close = queue.pollClose();
                if (close != null) {
                    eof = policy.eofState(close);
                    if (eof == EofState.TRUNCATED) truncated = true;
                    break;
                }
                if (terminalAt == null) {
                    var terminal = queue.pollTerminal();
                    if (terminal != null) {
                        // Capture before the write: a failed event write must not discard the outcome.
                        var facts = terminalFacts.get();
                        reason = facts != null
                            ? facts.reason()
                            : policy.endReason(terminal).orElse(RunEndReason.UNKNOWN);
                        outcome = facts != null ? facts.nativeOutcome() : policy.nativeOutcome(terminal);
                        terminalAt = clock.instant();
                        writeOne(terminal);
                        continue;
                    }
                } else if (Duration.between(terminalAt, clock.instant()).compareTo(terminalGrace) > 0) {
                    // The turn is over and no close was ever handed over; the CLI merely stays alive. What
                    // is unobserved is the EOF, not the text.
                    break;
                }
                if (!queue.isEmptyOfText()) continue;
                if (terminalAt == null && queue.state() != NativeFrameQueue.State.OPEN) {
                    // A gate stopped the turn and nothing is left: the ending is an interruption, and the
                    // omitted text is the gap. This is never reported as a completed turn.
                    truncated = true;
                    reason = RunEndReason.INTERRUPTED;
                    port.terminate();
                    break;
                }
                park();
            }
        } catch (RuntimeException failure) {
            truncated = true;
            // A native terminal that already arrived stays the outcome; only a turn with no terminal at all
            // becomes OUTPUT_LOST because its text could not be persisted.
            if (terminalFacts.get() == null) reason = RunEndReason.OUTPUT_LOST;
        } catch (Error failure) {
            truncated = true;
            if (terminalFacts.get() == null) reason = RunEndReason.OUTPUT_LOST;
            // A JVM-level failure still has to reach the runtime: the settlement below records what the
            // thread knew, then the error is rethrown so it is not swallowed.
            fatal = failure;
        } finally {
            finalizeRun(abandoned, reason, outcome, eof, truncated, terminalAt != null, fatal);
        }
        if (fatal != null) throw fatal;
    }

    /** One batch of frames out of the queue, normalized and committed together. */
    private boolean writeBatch() {
        var batch = queue.pollBatch(MAX_BATCH_FRAMES);
        if (batch.isEmpty()) return false;
        var drafts = new ArrayList<RunJournal.EventDraft>(batch.size());
        for (var frame : batch) {
            if (policy.decision(frame)) port.onDecision(frame);
            policy.normalize(frame).ifPresent(drafts::add);
        }
        write(drafts);
        return true;
    }

    private void writeOne(RawAgentEvent frame) {
        policy.normalize(frame).ifPresent(draft -> write(List.of(draft)));
    }

    private void write(List<RunJournal.EventDraft> drafts) {
        if (drafts.isEmpty()) return;
        try {
            writer.append(drafts, writeWindow, () -> !port.active());
        } catch (EventBatchWriter.WriteFailed failed) {
            // The native outcome may still be known; the text is not. Both facts are recorded separately.
            throw new OutputLost(failed);
        }
    }

    /**
     * The one place that completes {@link #settled()}. A normal completion means a terminal row was
     * committed (by this attempt or an earlier one); an absent, unreadable or merely STOPPING row is an
     * exceptional outcome that still carries the intent this thread knows.
     */
    private void finalizeRun(boolean abandoned, RunEndReason reason, String outcome, EofState eof,
                             boolean truncated, boolean turnEnded, Error fatal) {
        closing = true;
        queue.seal();
        long dropped = queue.dropped();
        // Only refused text, a broken stream and dropped frames prove loss. An unobserved EOF is stored
        // as the fact it is; a turn that reached its terminal has nothing after it to lose (Q7 / D-1).
        boolean complete = !truncated && dropped == 0 && (eof.clean() || turnEnded);
        var integrity = new TaskRunRepository.OutputIntegrity(truncated, eof, dropped, complete);
        // The receive-side native candidate is the authority when it exists; otherwise the dispatcher's
        // known failure explains why this turn cannot continue. Output facts always stay the executor's.
        var observedTerminal = terminalFacts.get();
        var candidate = observedTerminal != null ? observedTerminal : dispatcherFailure.get();
        if (candidate != null) {
            reason = candidate.reason();
            outcome = candidate.nativeOutcome();
        }
        var intent = new SettlementIntent(reason, outcome, integrity, observedTerminal != null);
        finalIntent = intent;
        if (fatal != null) {
            settlement.completeExceptionally(new SettlementFailed(intent, fatal));
            return;
        }
        if (abandoned) {
            // Somebody else owns the ending (stop, supervisor). The native terminal this thread may
            // already hold stays in the intent for a cleanup retry; only a persisted terminal lets
            // this executor report a normal verdict.
            completeFromPersistedEnd(intent, "run ended elsewhere");
            return;
        }
        try {
            OptionalLong revision = port.settle(reason, outcome, integrity, observedTerminal != null);
            if (revision.isPresent()) {
                settlement.complete(complete);
                return;
            }
            // Empty is not proof of a terminal: the compare-and-set also matches a row that vanished.
            completeFromPersistedEnd(intent, "settle wrote nothing");
        } catch (RuntimeException failure) {
            // The intent keeps the known outcome and integrity for a cleanup retry instead of letting
            // a transient database failure downgrade them to UNKNOWN.
            settlement.completeExceptionally(new SettlementFailed(intent, failure));
        }
    }

    /**
     * Reads the committed row back and completes from it. A terminal is the only normal completion; a
     * missing row, an unreadable row and STOPPING all throw a {@link SettlementFailed} that carries the
     * intent, so no known reason or native outcome is lost on the failure path.
     */
    private void completeFromPersistedEnd(SettlementIntent intent, String why) {
        Optional<RunPort.PersistedEnd> stored;
        try {
            stored = port.persistedEnd();
        } catch (RuntimeException unreadable) {
            settlement.completeExceptionally(new SettlementFailed(intent, unreadable));
            return;
        }
        if (stored.isPresent() && stored.get().terminal()) {
            settlement.complete(stored.get().outputComplete());
            return;
        }
        settlement.completeExceptionally(new SettlementFailed(intent, new IllegalStateException(
            why + " without a persisted terminal (state=" + stateOf(stored) + ")")));
    }

    private static String stateOf(Optional<RunPort.PersistedEnd> stored) {
        return stored.map(RunPort.PersistedEnd::state).orElse("<unreadable>");
    }

    private void park() {
        try { Thread.sleep(IDLE_PARK.toMillis()); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); closing = true; }
    }

    @Override public void close() {
        closing = true;
        queue.seal();
        // The reader thread is the only one allowed to answer for a run it started: it always finalizes
        // in its finally block. Only a reader that never started has no path to a verdict.
        if (!thread.isAlive() && !settlement.isDone()) {
            settlement.completeExceptionally(new IllegalStateException(
                "executor closed before run " + runId + " reached a terminal"));
        }
        thread.interrupt();
    }

    /** A failed write is lost output, not an unknown turn: the terminal may still be in hand. */
    private static final class OutputLost extends RuntimeException {
        OutputLost(Throwable cause) { super("Event batch could not be written", cause); }
    }
}
