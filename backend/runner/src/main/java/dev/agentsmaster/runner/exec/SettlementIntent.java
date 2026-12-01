package dev.agentsmaster.runner.exec;

import dev.agentsmaster.domain.RunEndReason;
import dev.agentsmaster.persistence.TaskRunRepository;
import java.util.Objects;

/**
 * One run's whole durable ending: why it ended, what the native side said and how complete the output is.
 *
 * <p>The three facts used to be written by two calls. Keeping them in one value is what lets the journal
 * commit them as one transaction and lets a failed attempt be retried with exactly the same evidence
 * instead of downgrading a known outcome to {@code UNKNOWN}.
 */
public record SettlementIntent(RunEndReason reason, String nativeOutcome,
                               TaskRunRepository.OutputIntegrity output, boolean nativeTerminalObserved) {
    public SettlementIntent(RunEndReason reason, String nativeOutcome, TaskRunRepository.OutputIntegrity output) {
        this(reason, nativeOutcome, output, false);
    }
    public SettlementIntent {
        Objects.requireNonNull(reason, "reason");
        // output may be null: the three-argument settle keeps the already stored integrity facts.
    }
}
