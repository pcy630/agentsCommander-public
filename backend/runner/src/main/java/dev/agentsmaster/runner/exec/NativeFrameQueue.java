package dev.agentsmaster.runner.exec;

import dev.agentsmaster.adapter_api.RawAgentEvent;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;

/**
 * Bounded admission of one run's native frames, shared by every provider (T1.6).
 *
 * <p>Three things decide the shape of this class.
 *
 * <p><b>Two frames may never be lost to a flood.</b> The turn's terminal is the only evidence that can
 * end the run, and a decision is the only way a parked turn can continue. Both therefore live in their
 * own slots: the terminal and the transport close have one place each, and decisions have their own
 * bounded queue. Text pressure can delay them, never evict them.
 *
 * <p><b>Text is merged, not trimmed.</b> Adjacent chunks of one message are one piece of information,
 * so the provider's merger replaces the queue tail instead of consuming another slot. A merge that cannot
 * fit is refused, never truncated: two frames beat a silently shortened answer.
 *
 * <p><b>Overflow stops the turn instead of the heap.</b> Two gates replace the old 256-frame / 2 MiB
 * pair, which could never be reconciled with a 10 MiB budget: admission refuses a text frame once the
 * retained bytes would pass {@link #MAX_UNWRITTEN_BYTES} (B), and {@link #expireIfStale} refuses the
 * whole backlog once the oldest queued frame is older than {@link #MAX_BACKLOG_AGE} (T). Both move the
 * queue to {@link State#DRAINING}: no new text, but the terminal and a decision are still accepted, and
 * everything already admitted is still handed out in order.
 *
 * <p>Ordering is text (FIFO) then decisions (FIFO), and only then the terminal and the close. A decision
 * therefore cannot overtake text that arrived before it, and the terminal is always the last thing the
 * executor sees — the same order the two former per-provider workers relied on.
 */
final class NativeFrameQueue {
    /** B: retained, not yet handed to the writer. Chosen to hold a long answer without growth past it. */
    static final long MAX_UNWRITTEN_BYTES = 10L * 1024 * 1024;
    /** T: how long a backlog may stay un-drained before the turn is stopped and marked as a gap. */
    static final Duration MAX_BACKLOG_AGE = Duration.ofSeconds(60);
    /** A single native frame above this is loss, not something to split. */
    static final int MAX_FRAME_BYTES = 30_000;
    /** Decisions are rare; this bound only exists so a hostile stream cannot grow the heap. */
    static final int MAX_CONTROL_FRAMES = 16;

    enum State {
        /** Accepting text, decisions, terminal and close. */
        OPEN,
        /** A gate tripped: text is refused, terminal, close and decisions are still admitted. */
        DRAINING,
        /** The run is over; nothing is admitted and every refusal is counted. */
        CLOSED
    }

    /** Returns the frame that replaces the queued tail, or {@code null} when the two cannot merge. */
    interface Merger { RawAgentEvent merge(RawAgentEvent tail, RawAgentEvent incoming); }

    private final ArrayDeque<RawAgentEvent> text = new ArrayDeque<>();
    private final ArrayDeque<RawAgentEvent> control = new ArrayDeque<>();
    private final Predicate<RawAgentEvent> terminal;
    private final Predicate<RawAgentEvent> endOfStream;
    private final Predicate<RawAgentEvent> decision;
    private final ToIntFunction<RawAgentEvent> weight;
    private final Merger merger;
    private final Clock clock;
    private final long byteBudget;

    private RawAgentEvent terminalFrame;
    private RawAgentEvent closedFrame;
    private long bytes;
    private long enqueued;
    private long merged;
    private long dropped;
    private long timedOut;
    private String firstRejectionBound;
    /** When the queue last became non-empty; {@code null} while it is empty, so T measures backlog age. */
    private Instant backlogSince;
    private State state = State.OPEN;

    NativeFrameQueue(Predicate<RawAgentEvent> terminal, Predicate<RawAgentEvent> endOfStream,
                     Predicate<RawAgentEvent> decision, ToIntFunction<RawAgentEvent> weight,
                     Merger merger, Clock clock) {
        this(terminal, endOfStream, decision, weight, merger, clock, MAX_UNWRITTEN_BYTES);
    }

    /** The budget is injectable so a test can exercise the gate without pushing ten megabytes through it. */
    NativeFrameQueue(Predicate<RawAgentEvent> terminal, Predicate<RawAgentEvent> endOfStream,
                     Predicate<RawAgentEvent> decision, ToIntFunction<RawAgentEvent> weight,
                     Merger merger, Clock clock, long byteBudget) {
        this.terminal = Objects.requireNonNull(terminal, "terminal");
        this.endOfStream = Objects.requireNonNull(endOfStream, "endOfStream");
        this.decision = Objects.requireNonNull(decision, "decision");
        this.weight = Objects.requireNonNull(weight, "weight");
        this.merger = merger;
        this.clock = Objects.requireNonNull(clock, "clock");
        if (byteBudget < MAX_FRAME_BYTES) throw new IllegalArgumentException("byte budget below one frame");
        this.byteBudget = byteBudget;
    }

    /**
     * Admits one frame. Returns {@code false} only when the frame was refused as real loss; a duplicate
     * terminal or close is refused without being counted, because it carries no second outcome.
     */
    synchronized boolean offer(RawAgentEvent frame) {
        Objects.requireNonNull(frame);
        int size = weight.applyAsInt(frame);
        if (state == State.CLOSED) { reject("closed"); return false; }
        if (terminal.test(frame)) {
            if (terminalFrame != null) return false;
            if (size > MAX_FRAME_BYTES) { reject("frame_bytes"); return false; }
            terminalFrame = frame; enqueued++; return true;
        }
        if (endOfStream.test(frame)) {
            if (closedFrame != null) return false;
            if (size > MAX_FRAME_BYTES) { reject("frame_bytes"); return false; }
            closedFrame = frame; enqueued++; return true;
        }
        if (decision.test(frame)) {
            if (control.size() >= MAX_CONTROL_FRAMES) { reject("control_frames"); return false; }
            control.addLast(frame); bytes += size; enqueued++; touch(); return true;
        }
        if (state != State.OPEN) { reject("draining"); return false; }
        if (size > MAX_FRAME_BYTES) { reject("frame_bytes"); return false; }
        if (merger != null && mergeTail(frame)) return true;
        if (bytes + size > byteBudget) {
            // B is about the whole backlog, so the frame that crossed it is refused and the run stops
            // admitting text. Draining what was already accepted is the writer's job, not a loss.
            reject("unwritten_bytes"); state = State.DRAINING; return false;
        }
        text.addLast(frame); bytes += size; enqueued++; touch(); return true;
    }

    /** Queue-tail merge under the queue monitor, so the tail cannot be polled between check and replace. */
    private boolean mergeTail(RawAgentEvent incoming) {
        var tail = text.peekLast();
        if (tail == null) return false;
        RawAgentEvent candidate;
        // A merger that cannot read an unrelated frame shape simply ends the merge window.
        try { candidate = merger.merge(tail, incoming); }
        catch (RuntimeException unusable) { return false; }
        if (candidate == null) return false;
        int tailSize = weight.applyAsInt(tail), mergedSize = weight.applyAsInt(candidate);
        // Text is never trimmed to fit: the two chunks stay as their own frames instead.
        if (mergedSize > MAX_FRAME_BYTES) return false;
        if (bytes - tailSize + mergedSize > byteBudget) return false;
        text.pollLast(); text.addLast(candidate); bytes = bytes - tailSize + mergedSize;
        merged++; enqueued++;
        return true;
    }

    /** Next text or decision frame in arrival order within its own class, or {@code null}. */
    synchronized RawAgentEvent poll() {
        var head = text.pollFirst();
        if (head == null) head = control.pollFirst();
        if (head == null) return null;
        bytes -= weight.applyAsInt(head);
        settledIfEmpty();
        return head;
    }

    /** Up to {@code max} text/decision frames, so one write batch is one revision reservation. */
    synchronized List<RawAgentEvent> pollBatch(int max) {
        if (max <= 0) return List.of();
        var out = new ArrayList<RawAgentEvent>(Math.min(max, 64));
        while (out.size() < max) {
            var head = text.pollFirst();
            if (head == null) head = control.pollFirst();
            if (head == null) break;
            bytes -= weight.applyAsInt(head);
            out.add(head);
        }
        settledIfEmpty();
        return out;
    }

    /**
     * The terminal, but only once every text and decision frame admitted before it was handed out. A
     * caller that cannot get it must keep draining instead of treating the turn as ended.
     */
    synchronized RawAgentEvent pollTerminal() {
        if (!text.isEmpty() || !control.isEmpty()) return null;
        var frame = terminalFrame; terminalFrame = null; return frame;
    }

    /** The transport close, only after the terminal and every queued frame. */
    synchronized RawAgentEvent pollClose() {
        if (!text.isEmpty() || !control.isEmpty() || terminalFrame != null) return null;
        var frame = closedFrame; closedFrame = null; return frame;
    }

    /**
     * Trips T exactly once: a backlog that has stayed un-drained for longer than the window means the
     * writer is not keeping up, so the run stops admitting text instead of retrying forever.
     */
    synchronized boolean expireIfStale(Instant now) {
        if (state != State.OPEN || backlogSince == null) return false;
        if (Duration.between(backlogSince, now).compareTo(MAX_BACKLOG_AGE) <= 0) return false;
        timedOut++; state = State.DRAINING; return true;
    }

    /** Ends admission for good. Called once the run is settled, so a late frame is counted, not queued. */
    synchronized void seal() { state = State.CLOSED; }

    synchronized State state() { return state; }
    synchronized boolean isEmpty() {
        return text.isEmpty() && control.isEmpty() && terminalFrame == null && closedFrame == null;
    }
    /** True when no text or decision is waiting, i.e. only the terminal/close may still be handed out. */
    synchronized boolean isEmptyOfText() { return text.isEmpty() && control.isEmpty(); }
    synchronized int queuedFrames() { return text.size() + control.size(); }
    synchronized long queuedBytes() { return bytes; }
    synchronized long enqueued() { return enqueued; }
    synchronized long merged() { return merged; }
    synchronized long dropped() { return dropped; }
    synchronized long timedOut() { return timedOut; }
    /** The first budget that refused a frame; content-free and one of the named bounds. */
    synchronized String firstRejectionBound() { return firstRejectionBound; }

    private void touch() { if (backlogSince == null) backlogSince = clock.instant(); }
    private void settledIfEmpty() { if (text.isEmpty() && control.isEmpty()) backlogSince = null; }
    private void reject(String bound) { dropped++; if (firstRejectionBound == null) firstRejectionBound = bound; }
}
