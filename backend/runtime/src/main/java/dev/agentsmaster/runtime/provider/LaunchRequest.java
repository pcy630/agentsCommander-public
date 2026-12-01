package dev.agentsmaster.runtime.provider;

import java.nio.file.Path;
import java.util.Map;

/**
 * The vendor-neutral half of a launch: where to run, which explicit choices to apply, and nothing else.
 *
 * <p>There is no container image, no state volume and no epoch here on purpose. A run is a process group
 * in a real project directory; its identity on the machine is the unit name derived from its run id.
 *
 * <p>{@code extra} is copied verbatim from the frozen selection: template-specific launch values the
 * admission layer froze (for CodeBuddy, the read-only enforcement flag). This record never reads a key
 * from it — the provider's own profile decides which of its launch switches a value becomes.
 */
public record LaunchRequest(Path workingDirectory, String model, String approvalPolicy, String sandbox,
                            Map<String, String> environment, Map<String, String> extra) {

    public LaunchRequest {
        if (workingDirectory == null) throw new IllegalArgumentException("workingDirectory is required");
        if (!workingDirectory.isAbsolute())
            throw new IllegalArgumentException("workingDirectory must be absolute: " + workingDirectory);
        environment = environment == null ? Map.of() : Map.copyOf(environment);
        extra = extra == null ? Map.of() : Map.copyOf(extra);
    }

    /** The pinned launch shape: no template-specific values. */
    public LaunchRequest(Path workingDirectory, String model, String approvalPolicy, String sandbox,
                         Map<String, String> environment) {
        this(workingDirectory, model, approvalPolicy, sandbox, environment, Map.of());
    }

    public static LaunchRequest of(Path workingDirectory) {
        return new LaunchRequest(workingDirectory, null, null, null, Map.of());
    }
}
