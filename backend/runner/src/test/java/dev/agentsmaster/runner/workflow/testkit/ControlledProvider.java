package dev.agentsmaster.runner.workflow.testkit;

import dev.agentsmaster.adapter_api.ExecutionPolicyMappings;
import dev.agentsmaster.adapter_api.driver.AgentDriver;
import dev.agentsmaster.adapter_api.driver.AgentSignalSink;
import dev.agentsmaster.runtime.RuntimeIo;
import dev.agentsmaster.runtime.process.LaunchSpec;
import dev.agentsmaster.runtime.provider.LaunchRequest;
import dev.agentsmaster.runtime.provider.Provider;
import dev.agentsmaster.runtime.provider.ProviderDescriptor;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Test-only provider that pairs a {@link ControlledSupervisor} with a {@link ControlledDriver}.
 *
 * <p>It gives a RunDispatcher-level test the same seams production has, without a real CLI: the
 * dispatcher still reads a real provider descriptor, builds a real LaunchSpec, asks the supervisor to
 * launch, opens a session and calls submit. Nothing here bypasses the dispatch ordering that the test is
 * trying to prove.
 */
public final class ControlledProvider implements Provider {

    @FunctionalInterface
    public interface DriverFactory {
        ControlledDriver create(RuntimeIo io, AgentSignalSink sink);
    }

    private final String providerId;
    private final DriverFactory driverFactory;
    private final AtomicReference<ControlledDriver> lastDriver = new AtomicReference<>();
    private volatile LaunchRequest lastRequest;

    public ControlledProvider(String providerId, DriverFactory driverFactory) {
        this.providerId = Objects.requireNonNull(providerId, "providerId");
        this.driverFactory = Objects.requireNonNull(driverFactory, "driverFactory");
    }

    @Override public ProviderDescriptor descriptor() {
        return new ProviderDescriptor(providerId, "Controlled fixture", "controlled", "controlled-cli",
            List.of("on-request"), ExecutionPolicyMappings.CODEX_TEMPLATE, Map.of(), "controlled-fixture-1");
    }

    @Override public LaunchSpec launchSpec(LaunchRequest request) {
        this.lastRequest = request;
        return new LaunchSpec("controlled-cli", List.of("--controlled"), request.workingDirectory(),
            Map.of(), Duration.ofSeconds(2));
    }

    @Override public AgentDriver createDriver(RuntimeIo io, AgentSignalSink sink) {
        ControlledDriver driver = driverFactory.create(io, sink);
        lastDriver.set(driver);
        return driver;
    }

    public Optional<ControlledDriver> lastDriver() { return Optional.ofNullable(lastDriver.get()); }
    public Optional<LaunchRequest> lastRequest() { return Optional.ofNullable(lastRequest); }
}
