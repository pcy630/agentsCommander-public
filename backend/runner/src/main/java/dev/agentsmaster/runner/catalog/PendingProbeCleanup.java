package dev.agentsmaster.runner.catalog;

import java.util.Objects;
import java.util.function.BooleanSupplier;

/** A failed discovery retaining its independent global probe permit until a retry proves the stop. */
public final class PendingProbeCleanup extends IllegalStateException {
    private final BooleanSupplier retry;

    public PendingProbeCleanup(BooleanSupplier retry) {
        super("catalog_discovery_stop_unconfirmed");
        this.retry = Objects.requireNonNull(retry, "retry");
    }

    public boolean reconcile() { return retry.getAsBoolean(); }
}
