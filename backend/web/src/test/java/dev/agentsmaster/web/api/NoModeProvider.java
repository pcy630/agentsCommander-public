package dev.agentsmaster.web.api;

import dev.agentsmaster.adapter_api.driver.AgentDriver;
import dev.agentsmaster.adapter_api.driver.AgentSignalSink;
import dev.agentsmaster.runtime.RuntimeIo;
import dev.agentsmaster.runtime.process.LaunchSpec;
import dev.agentsmaster.runtime.provider.LaunchRequest;
import dev.agentsmaster.runtime.provider.Provider;
import dev.agentsmaster.runtime.provider.ProviderDescriptor;
import java.util.List;

/**
 * A provider that declares no product approval mode and names no native template.
 *
 * <p>It stands in for the class of provider whose protocol has no approval surface at all (the pinned DSH
 * ACP profile is one). Its only job is to prove admission refuses an explicit mode instead of freezing a
 * null native pair; it never launches and never drives, so those methods refuse loudly.
 */
final class NoModeProvider implements Provider {

    static final String ID = "no-mode";

    @Override public ProviderDescriptor descriptor() {
        return new ProviderDescriptor(ID, "No Mode", "test-1.0", "no-mode-cli", List.of());
    }

    @Override public LaunchSpec launchSpec(LaunchRequest request) {
        throw new UnsupportedOperationException("a descriptor-only test provider never launches");
    }

    @Override public AgentDriver createDriver(RuntimeIo io, AgentSignalSink sink) {
        throw new UnsupportedOperationException("a descriptor-only test provider never drives");
    }
}
