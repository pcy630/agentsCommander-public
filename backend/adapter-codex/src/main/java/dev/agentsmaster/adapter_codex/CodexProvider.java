package dev.agentsmaster.adapter_codex;

import dev.agentsmaster.adapter_api.driver.AgentDriver;
import dev.agentsmaster.adapter_api.driver.AgentSignalSink;
import dev.agentsmaster.runtime.RuntimeIo;
import dev.agentsmaster.runtime.process.LaunchSpec;
import dev.agentsmaster.runtime.process.LaunchRefusedException;
import java.nio.file.Path;
import java.util.Map;
import dev.agentsmaster.runtime.provider.LaunchRequest;
import dev.agentsmaster.runtime.provider.Provider;
import dev.agentsmaster.runtime.provider.ProviderDescriptor;
import java.util.Objects;

/**
 * Codex, as the runtime sees it: a descriptor, one argv, and a driver factory.
 *
 * <p>It is the whole surface a new provider has to implement. The protocol knowledge stays in
 * {@link CodexProfile} so this class has no branch on a mode, a model or a frame.
 */
public final class CodexProvider implements Provider {

    private final CodexProfile profile;

    public CodexProvider() { this(false); }

    public CodexProvider(boolean containerOnlyFullAccess) { profile = new CodexProfile(containerOnlyFullAccess); }

    @Override public ProviderDescriptor descriptor() { return profile.descriptor(); }

    @Override public void validateExecution(String approvalPolicy, String sandbox) {
        profile.validateExecution(approvalPolicy, sandbox);
    }

    @Override public LaunchSpec launchSpec(LaunchRequest request) {
        if (!profile.containerOnlyFullAccess()) return profile.launchSpec(request);
        try { return profile.launchSpec(request); }
        catch (IllegalArgumentException invalid) {
            throw new LaunchRefusedException(LaunchRefusedException.Reason.INVALID_LAUNCH_CONFIGURATION,
                "execution_configuration_not_supported");
        }
    }

    @Override public LaunchSpec catalogLaunchSpec(Path cwd, String model) {
        return launchSpec(new LaunchRequest(cwd, model,
            profile.containerOnlyFullAccess() ? "never" : null,
            profile.containerOnlyFullAccess() ? "danger-full-access" : null, Map.of()));
    }

    @Override public AgentDriver createDriver(RuntimeIo io, AgentSignalSink sink) {
        return new CodexDriver(Objects.requireNonNull(io, "io"), Objects.requireNonNull(sink, "sink"), profile);
    }
}
