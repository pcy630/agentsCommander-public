package dev.agentsmaster.domain;
import java.util.Objects;
public record TaskSignal(SignalType type, long runtimeEpoch, String detailCode) {
    public TaskSignal { Objects.requireNonNull(type,"type"); if(runtimeEpoch<0) throw new IllegalArgumentException("Runtime epoch must be nonnegative"); }
}
