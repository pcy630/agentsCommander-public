package dev.agentsmaster.web.api;

import dev.agentsmaster.runtime.provider.ProviderRegistry;
import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.persistence.RepositoryException;
import tools.jackson.databind.JsonNode;

/** Admission checks the installed provider's actual execution capability, independently of the UI. */
final class ExecutionCapabilityValidation {
    private ExecutionCapabilityValidation() {}

    /**
     * Refuses a product mode the provider did not declare.
     *
     * <p>The declared list is the whole answer: an <b>empty</b> list means this provider declares no
     * product mode at all, so every explicit mode is refused. The pre-C1 form tested
     * {@code !offered.isEmpty() && !offered.contains(mode)}, which let an empty declaration accept all
     * three modes and then froze a null native pair — the choice was recorded and silently ignored.
     * {@code null} stays "the CLI's own configuration" and is not a mode.
     *
     * <p>The one historical exception is preserved: a deployment that declares exactly {@code full-access}
     * (the container Codex capability) requires an explicit choice instead of inheriting the native
     * configuration, because inheriting it there would run with a policy nobody selected.
     */
    static void requireSupported(ProviderRegistry providers, JsonNode selection) {
        var provider = providers.find(selection.path("providerId").asString(""))
            .orElseThrow(() -> new RepositoryException(ErrorCode.INVALID_REQUEST));
        String mode = selection.path("approvalMode").asString(null);
        var offered = provider.descriptor().supportedApprovalModes();
        if (mode == null && offered.equals(java.util.List.of("full-access")))
            throw new RepositoryException(ErrorCode.EXECUTION_CONFIG_REQUIRED);
        if (mode != null && !offered.contains(mode))
            throw new RepositoryException(ErrorCode.EXECUTION_MODE_NOT_DECLARED);
        try {
            provider.validateExecution(selection.path("approvalPolicy").asString(null), selection.path("sandbox").asString(null));
        } catch (IllegalArgumentException unsupported) {
            throw new RepositoryException(ErrorCode.EXECUTION_MODE_NOT_DECLARED);
        }
    }
}
