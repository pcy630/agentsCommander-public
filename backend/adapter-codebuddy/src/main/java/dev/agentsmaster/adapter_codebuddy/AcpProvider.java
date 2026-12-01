package dev.agentsmaster.adapter_codebuddy;

import dev.agentsmaster.adapter_api.driver.AgentDriver;
import dev.agentsmaster.adapter_api.driver.AgentSignalSink;
import dev.agentsmaster.runtime.RuntimeIo;
import dev.agentsmaster.runtime.process.LaunchSpec;
import dev.agentsmaster.runtime.provider.LaunchRequest;
import dev.agentsmaster.runtime.provider.Provider;
import dev.agentsmaster.runtime.provider.ProviderDescriptor;
import java.util.Objects;

/**
 * CodeBuddy as one installed provider: a descriptor, a launch, and a driver.
 *
 * <p>Everything provider-specific is delegated to {@link AcpProfile}, so this class stays the three-line
 * adapter the {@link Provider} seam exists for: adding a provider must not require editing the executor,
 * the queue or the persistence layer.
 */
public final class AcpProvider implements Provider {

    private final AcpProfile profile;

    public AcpProvider() { this(new AcpProfile()); }

    public AcpProvider(AcpProfile profile) { this.profile = Objects.requireNonNull(profile, "profile"); }

    @Override public ProviderDescriptor descriptor() { return profile.descriptor(); }

    @Override public LaunchSpec launchSpec(LaunchRequest request) { return profile.launchSpec(request); }

    @Override public AgentDriver createDriver(RuntimeIo io, AgentSignalSink sink) {
        return new AcpDriver(io, sink, profile);
    }
}
