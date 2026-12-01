package dev.agentsmaster.domain;

/**
 * The closed vocabulary for how a run ended (SOP D6). A terminal run must carry exactly one of these
 * values; a non-terminal run must carry none. The nine values cover every existing settle branch and
 * can also say "the outcome is unknown", so no second recovery vocabulary is needed.
 *
 * <p>Persisted verbatim in {@code task_run.end_reason} (uppercase name, CHECK constrained). The adapter
 * contract mirrors this list as {@code adapter_api.EndReason}; {@code EndReasonVocabularyTest} keeps the
 * two from drifting.
 */
public enum RunEndReason {
    /** The native protocol reported a successful end of turn. */
    COMPLETED,
    /** The native protocol reported an error end of turn, or the process failed after sending. */
    FAILED,
    /** A user cancellation was requested and confirmed by the process supervisor. */
    CANCELLED,
    /** The process group ended without a native terminal (or was reaped at startup). */
    INTERRUPTED,
    /** The process group died unexpectedly (signal, launcher failure) before a native terminal. */
    CRASHED,
    /** The run settled but its output has a gap: the outcome is known, the text is not complete. */
    OUTPUT_LOST,
    /** The frozen selection could not be satisfied by the real CLI configuration. */
    CONFIG_MISMATCH,
    /** The native protocol requires an interaction this provider cannot answer. */
    UNSUPPORTED,
    /** No evidence can decide the outcome. Displayed as unknown, never as success. */
    UNKNOWN
}
