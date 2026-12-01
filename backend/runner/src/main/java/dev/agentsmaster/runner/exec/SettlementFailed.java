package dev.agentsmaster.runner.exec;

import java.util.Objects;

/**
 * The terminal transaction could not be confirmed, or the executor exited unexpectedly.
 *
 * <p>It carries the intent that failed so a cleanup retry can settle the same outcome instead of
 * re-deriving one from a partial or absent read. The write may have committed despite a lost response:
 * cleanup must read the durable row and use the terminal compare-and-set before deciding anything.
 */
public final class SettlementFailed extends RuntimeException {
    private final SettlementIntent intent;

    public SettlementFailed(SettlementIntent intent, Throwable cause) {
        super("run settlement failed: " + Objects.requireNonNull(intent, "intent").reason(), cause);
        this.intent = intent;
    }

    public SettlementIntent intent() { return intent; }
}
