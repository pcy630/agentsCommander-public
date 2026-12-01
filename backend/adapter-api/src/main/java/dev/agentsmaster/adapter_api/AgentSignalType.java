package dev.agentsmaster.adapter_api;

/**
 * The eight normalized signal kinds a driver may emit. Everything else a vendor frame contains is
 * either folded into one of these or dropped explicitly with a reason — there is deliberately no
 * "GAP" member here: an output gap is an output-completeness fact (truncated / eofState /
 * droppedFrames), never an agent signal.
 */
public enum AgentSignalType {
    /** A turn opened natively; the payload may carry the native turn identity. */
    TURN_STARTED,
    /** Bounded assistant text. Consecutive deltas may be merged by the event pipeline. */
    TEXT_DELTA,
    /** A tool began, progressed or finished; never carries the raw vendor item. */
    TOOL_ACTIVITY,
    /** The agent is blocked on a structured question or approval. Never merged away. */
    DECISION_REQUEST,
    /** Native success terminal. Kept in its own slot so text floods cannot displace it. */
    TURN_COMPLETED,
    /** Native failure terminal. */
    TURN_FAILED,
    /** The native protocol reported an interrupted/cancelled turn. */
    TURN_INTERRUPTED,
    /** Usage, cost, model or phase progress that does not belong on the message timeline. */
    PROGRESS
}
