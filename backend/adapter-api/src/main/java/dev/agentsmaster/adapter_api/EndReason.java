package dev.agentsmaster.adapter_api;

import dev.agentsmaster.domain.RunEndReason;
import java.util.Arrays;

/**
 * Adapter-facing copy of the closed end-reason vocabulary (SOP §1.3 D6). Drivers must state how a run
 * ended without depending on the persistence module, so the list is mirrored here and mapped onto
 * {@link RunEndReason}; {@code EndReasonVocabularyTest} fails if the two ever disagree.
 */
public enum EndReason {
    COMPLETED(RunEndReason.COMPLETED),
    FAILED(RunEndReason.FAILED),
    CANCELLED(RunEndReason.CANCELLED),
    INTERRUPTED(RunEndReason.INTERRUPTED),
    CRASHED(RunEndReason.CRASHED),
    OUTPUT_LOST(RunEndReason.OUTPUT_LOST),
    CONFIG_MISMATCH(RunEndReason.CONFIG_MISMATCH),
    UNSUPPORTED(RunEndReason.UNSUPPORTED),
    UNKNOWN(RunEndReason.UNKNOWN);

    private final RunEndReason persisted;

    EndReason(RunEndReason persisted) { this.persisted = persisted; }

    /** The value written to {@code task_run.end_reason}. */
    public RunEndReason persisted() { return persisted; }

    /** Inverse of {@link #persisted()}; the two vocabularies are total on each other. */
    public static EndReason of(RunEndReason reason) {
        return Arrays.stream(values()).filter(value -> value.persisted == reason).findFirst()
            .orElseThrow(() -> new IllegalArgumentException("No adapter EndReason for " + reason));
    }
}
