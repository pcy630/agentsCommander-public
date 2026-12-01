package dev.agentsmaster.web.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.adapter_api.driver.AgentDriver;
import dev.agentsmaster.adapter_api.driver.AgentSignalSink;
import dev.agentsmaster.persistence.RepositoryException;
import dev.agentsmaster.runtime.RuntimeIo;
import dev.agentsmaster.runtime.process.LaunchSpec;
import dev.agentsmaster.runtime.provider.LaunchRequest;
import dev.agentsmaster.runtime.provider.Provider;
import dev.agentsmaster.runtime.provider.ProviderDescriptor;
import dev.agentsmaster.runtime.provider.ProviderRegistry;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * One resolver for the three places a provider is chosen: register, import and a new conversation
 * (design §6.1). The registry is the only authority on what is supported, and nothing here starts a CLI.
 */
class ProviderSelectionTest {

    private static final ProviderRegistry REGISTRY = new ProviderRegistry(List.of(
        provider("acp"), provider("codex")));

    @Test
    void explicitChoiceWinsOverTheProjectDefault() {
        assertEquals("acp", ProviderSelection.resolve("acp", "codex", REGISTRY));
        assertEquals("codex", ProviderSelection.resolve(" codex ", "acp", REGISTRY));
    }

    @Test
    void anAbsentChoiceFallsBackToTheProjectDefault() {
        assertEquals("codex", ProviderSelection.resolve(null, "codex", REGISTRY));
        assertEquals("codex", ProviderSelection.resolve("   ", "codex", REGISTRY));
    }

    @Test
    void havingNeitherAnExplicitChoiceNorADefaultIsAClientError() {
        assertInvalid(() -> ProviderSelection.resolve(null, null, REGISTRY));
        assertInvalid(() -> ProviderSelection.resolve("", " ", REGISTRY));
    }

    @Test
    void anUnknownExplicitProviderIsRejectedRatherThanReplacedByTheDefault() {
        assertInvalid(() -> ProviderSelection.resolve("ghost", "codex", REGISTRY));
    }

    @Test
    void aDefaultThatIsNoLongerRegisteredIsRejected() {
        assertInvalid(() -> ProviderSelection.resolve(null, "ghost", REGISTRY));
    }

    @Test
    void oneSupportedProviderIsStillNotChosenImplicitly() {
        var single = new ProviderRegistry(List.of(provider("codex")));
        assertInvalid(() -> ProviderSelection.resolve(null, null, single));
        assertEquals("codex", ProviderSelection.resolve("codex", null, single));
    }

    private static void assertInvalid(org.junit.jupiter.api.function.Executable call) {
        RepositoryException rejected = assertThrows(RepositoryException.class, call);
        assertEquals(ErrorCode.INVALID_REQUEST, rejected.code());
    }

    /** Only the descriptor is read: resolve never launches or probes a provider. */
    private static Provider provider(String providerId) {
        return new Provider() {
            @Override public ProviderDescriptor descriptor() {
                // This fixture only resolves ids; it declares one mode, so it must name the template that
                // expresses it — the registry refuses a declaration with no native home.
                return new ProviderDescriptor(providerId, providerId, "test", "true", List.of("on-request"),
                    dev.agentsmaster.adapter_api.ExecutionPolicyMappings.CODEX_TEMPLATE, java.util.Map.of(), null);
            }
            @Override public LaunchSpec launchSpec(LaunchRequest request) {
                throw new UnsupportedOperationException("resolution never launches");
            }
            @Override public AgentDriver createDriver(RuntimeIo io, AgentSignalSink sink) {
                throw new UnsupportedOperationException("resolution never starts a driver");
            }
        };
    }
}
