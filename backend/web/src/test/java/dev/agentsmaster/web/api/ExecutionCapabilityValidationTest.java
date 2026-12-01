package dev.agentsmaster.web.api;

import static org.junit.jupiter.api.Assertions.*;
import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.adapter_codebuddy.AcpProvider;
import dev.agentsmaster.adapter_codex.CodexProvider;
import dev.agentsmaster.persistence.RepositoryException;
import dev.agentsmaster.runtime.provider.ProviderRegistry;
import java.util.List;
import org.junit.jupiter.api.Test;

class ExecutionCapabilityValidationTest {
    @Test void containerAdmissionRejectsUnsupportedAndAbsentModeWithoutRewritingIt() {
        var providers = new ProviderRegistry(List.of(new CodexProvider(true)));
        for(String mode:java.util.Arrays.asList(null,"read-only","on-request")) {
            var selection=AdmissionSelection.freeze(providers,"codex","model",mode);
            var original=selection.deepCopy();
            var refusal=assertThrows(RepositoryException.class,()->ExecutionCapabilityValidation.requireSupported(providers,selection));
            assertEquals(mode==null?ErrorCode.EXECUTION_CONFIG_REQUIRED:ErrorCode.EXECUTION_MODE_NOT_DECLARED,refusal.code());
            assertEquals(original,selection,"validation never upgrades a saved or client-supplied choice");
        }
        assertDoesNotThrow(()->ExecutionCapabilityValidation.requireSupported(providers,AdmissionSelection.freeze(providers,"codex","model","full-access")));
    }
    @Test void localCodexRetainsEveryModeAndNativeDefault() {
        var providers = new ProviderRegistry(List.of(new CodexProvider()));
        for(String mode:java.util.Arrays.asList(null,"read-only","on-request","full-access"))
            assertDoesNotThrow(()->ExecutionCapabilityValidation.requireSupported(providers,AdmissionSelection.freeze(providers,"codex","model",mode)));
    }

    /**
     * C1 at the HTTP admission boundary: a provider that declares no product mode accepts no explicit one.
     *
     * <p>Before this rule the condition required a non-empty declaration, so an empty list let all three
     * modes through and the run inherited the native configuration while still recording the user's choice.
     */
    @Test void aProviderWithoutAnyDeclaredModeRefusesEveryExplicitMode() {
        var providers = new ProviderRegistry(List.of(new NoModeProvider()));
        for (String mode : List.of("on-request", "read-only", "full-access")) {
            var selection = AdmissionSelection.freeze(providers, NoModeProvider.ID, "model", null);
            selection.put("approvalMode", mode);
            var refusal = assertThrows(RepositoryException.class,
                () -> ExecutionCapabilityValidation.requireSupported(providers, selection));
            assertEquals(ErrorCode.EXECUTION_MODE_NOT_DECLARED, refusal.code());
        }
        assertDoesNotThrow(() -> ExecutionCapabilityValidation.requireSupported(providers,
            AdmissionSelection.freeze(providers, NoModeProvider.ID, "model", null)),
            "the native default stays available on a provider with no product mode");
    }
}
