package dev.agentsmaster.adapter_dsh;

import dev.agentsmaster.adapter_api.driver.AgentDriver;
import dev.agentsmaster.adapter_api.driver.AgentSignalSink;
import dev.agentsmaster.runtime.RuntimeIo;
import dev.agentsmaster.runtime.process.LaunchSpec;
import dev.agentsmaster.runtime.provider.LaunchRequest;
import dev.agentsmaster.runtime.provider.Provider;
import dev.agentsmaster.runtime.provider.ProviderDescriptor;
import java.util.Objects;

/**
 * DeepSeek Harness as one installed provider: a descriptor, a launch, and a driver.
 *
 * <p>Protocol behavior and launches delegate to {@link DshProfile}; optional package declarations
 * are prepared from the caller's frozen launch spec and verified against the accepted entry.
 *
 * <p>{@link #validateExecution} refuses any native approval value. This dialect has no approval or sandbox
 * surface, so a non-null value could only have come from a hand-built selection that bypassed admission;
 * accepting it would let a run believe a policy it never had.
 */
public final class DshProvider implements Provider {

    private final DshProfile profile;

    public DshProvider() { this(new DshProfile()); }

    public DshProvider(DshProfile profile) { this.profile = Objects.requireNonNull(profile, "profile"); }

    @Override public ProviderDescriptor descriptor() { return profile.descriptor(); }

    @Override public LaunchSpec launchSpec(LaunchRequest request) { return profile.launchSpec(request); }

    @Override public PreparedCatalogMetadata prepareCatalogMetadata(LaunchSpec spec) {
        if (spec == null) return acceptedEntry -> java.util.Optional.empty();
        var prepared = DshPackageMetadata.prepare(spec.executable());
        return acceptedEntry -> prepared.flatMap(value -> value.verify(acceptedEntry))
            .map(observed -> new CatalogMetadata(observed.version(), observed.entryPath()));
    }

    @Override public void validateExecution(String approvalPolicy, String sandbox) {
        if (approvalPolicy != null || sandbox != null)
            throw new IllegalArgumentException("dsh_has_no_native_execution_mode");
    }

    @Override public AgentDriver createDriver(RuntimeIo io, AgentSignalSink sink) {
        return new DshDriver(io, sink, profile);
    }
}
