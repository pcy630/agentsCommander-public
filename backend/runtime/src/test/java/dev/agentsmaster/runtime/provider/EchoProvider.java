package dev.agentsmaster.runtime.provider;

import dev.agentsmaster.adapter_api.driver.AgentDriver;
import dev.agentsmaster.adapter_api.driver.AgentSignalSink;
import dev.agentsmaster.runtime.RuntimeIo;
import dev.agentsmaster.runtime.process.LaunchSpec;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The third provider (T4.3): a descriptor, one argv, one driver — the same three methods Codex and ACP
 * supply, with no branch anywhere else in the workbench.
 *
 * <p>What this class is <em>not</em> allowed to need is the point of the drill: it does not register
 * itself in a queue, does not add a column to a table, does not teach {@code TaskExecutor} its name and
 * does not appear in {@code DecisionRepository}. A card that adds a provider touches this package and
 * nothing else.
 */
public final class EchoProvider implements Provider {

    /** Stable identifier used by the run's {@code provider_id} column and by the console. */
    public static final String PROVIDER_ID = "echo";

    /** What a launch looks like: the CLI's own argv, never a shell string. */
    public static final String EXECUTABLE = "echo-agent";

    private final Clock clock;

    public EchoProvider(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override public ProviderDescriptor descriptor() {
        return new ProviderDescriptor(PROVIDER_ID, "Echo (fixture)", "echo-jsonl", EXECUTABLE,
            List.of("read-only", "never"));
    }

    /**
     * The whole vendor-specific launch surface. Values are separate arguments: a project directory with a
     * space in it stays one argument, and the explicit choices are passed only when the user made them.
     */
    @Override public LaunchSpec launchSpec(LaunchRequest request) {
        var arguments = new java.util.ArrayList<String>();
        arguments.add("--cwd");
        arguments.add(request.workingDirectory().toString());
        if (request.model() != null) { arguments.add("--model"); arguments.add(request.model()); }
        if (request.approvalPolicy() != null) {
            arguments.add("--ask-for-approval");
            arguments.add(request.approvalPolicy());
        }
        if (request.sandbox() != null) { arguments.add("--sandbox"); arguments.add(request.sandbox()); }
        var environment = new java.util.LinkedHashMap<String, String>(request.environment());
        environment.put("ECHO_AGENT_PROTOCOL", "jsonl");
        return new LaunchSpec(EXECUTABLE, arguments, request.workingDirectory(), Map.copyOf(environment),
            Duration.ofSeconds(10));
    }

    @Override public AgentDriver createDriver(RuntimeIo io, AgentSignalSink sink) {
        return new EchoDriver(Objects.requireNonNull(io, "io"), Objects.requireNonNull(sink, "sink"), clock);
    }
}
