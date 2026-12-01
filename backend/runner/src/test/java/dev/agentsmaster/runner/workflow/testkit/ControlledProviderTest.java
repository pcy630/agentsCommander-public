package dev.agentsmaster.runner.workflow.testkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.agentsmaster.runtime.process.LaunchSpec;
import dev.agentsmaster.runtime.provider.LaunchRequest;
import dev.agentsmaster.runtime.provider.ProviderRegistry;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ControlledProviderTest {

    @TempDir Path directory;

    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-07T00:00:00Z"));
    private final FaultController faults = new FaultController(clock, Duration.ofSeconds(2));

    @Test
    void descriptorIsAcceptedByTheProviderRegistry() {
        var provider = new ControlledProvider("controlled-test",
            (io, sink) -> new ControlledDriver(io, sink, faults, clock));
        var registry = new ProviderRegistry(List.of(provider));

        assertTrue(registry.find("controlled-test").isPresent());
        assertEquals("controlled", provider.descriptor().protocol());
        assertEquals("controlled-fixture-1", provider.descriptor().capabilityBaselineVersion());
    }

    @Test
    void launchSpecUsesTheRealRequestDirectory() {
        var provider = new ControlledProvider("controlled-test",
            (io, sink) -> new ControlledDriver(io, sink, faults, clock));
        LaunchRequest request = LaunchRequest.of(directory);

        LaunchSpec spec = provider.launchSpec(request);

        assertEquals(directory, spec.workingDirectory());
        assertEquals("controlled-cli", spec.executable());
        assertSame(request, provider.lastRequest().orElseThrow());
    }

    @Test
    void driverFactoryReceivesTheOpenPipeAndSink() throws Exception {
        var provider = new ControlledProvider("controlled-test",
            (io, sink) -> new ControlledDriver(io, sink, faults, clock));
        var sink = new TestSupport.RecordingSink();

        var driver = (ControlledDriver) provider.createDriver(new TestSupport.NullIo(), sink);

        assertSame(driver, provider.lastDriver().orElseThrow());
        driver.submitEvidence(dev.agentsmaster.adapter_api.driver.DeliveryEvidence.nativeAck("turn-1"));
        driver.submit(new dev.agentsmaster.adapter_api.driver.TurnIntent("controlled-session-1", "hello"))
            .toCompletableFuture().get(2, TimeUnit.SECONDS);
        assertEquals(1, driver.submitCount());
        assertTrue(sink.types().contains(dev.agentsmaster.adapter_api.AgentSignalType.TURN_STARTED));
    }
}
