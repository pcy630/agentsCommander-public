package dev.agentsmaster.domain;
import java.util.UUID;
import java.util.Objects;
public record TaskSnapshot(UUID taskId, TaskState state, long version, long runtimeEpoch) {
    public TaskSnapshot { Objects.requireNonNull(taskId,"taskId"); Objects.requireNonNull(state,"state"); if(version<0 || runtimeEpoch<0) throw new IllegalArgumentException("Version and runtime epoch must be nonnegative"); }
}
