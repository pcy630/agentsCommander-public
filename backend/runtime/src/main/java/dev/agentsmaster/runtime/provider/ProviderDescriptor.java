package dev.agentsmaster.runtime.provider;

import dev.agentsmaster.adapter_api.Capability;
import dev.agentsmaster.adapter_api.CapabilitySupport;
import java.util.List;
import java.util.Map;

/**
 * What one provider is, in terms a console may show without starting a process.
 *
 * <p>{@code models} is deliberately absent: a model list is an observation from a running CLI, not a
 * declaration, so a provider that cannot enumerate them says so by staying empty at handshake time rather
 * than publishing a fabricated catalog.
 *
 * <p>{@code nativeTemplateId} is the pinned execution template this provider speaks, or null when the
 * provider has no native approval pair at all (a dialect whose protocol carries no such surface). It is the
 * single home of the provider-to-template table: admission reads it from the registered descriptor instead
 * of keeping a second static map, so a provider cannot declare approval modes without saying which template
 * expresses them.
 *
 * <p>{@code capabilities} is the adapter's own declaration keyed by the shared {@link Capability} vocabulary;
 * {@code capabilityBaselineVersion} names the baseline those statements were made against (the pinned CLI
 * version). A missing key is unknown, not unsupported. It is a declaration, never a promise about the
 * current account or the current run.
 */
public record ProviderDescriptor(String providerId, String displayName, String protocol, String executable,
                                 List<String> supportedApprovalModes, String nativeTemplateId,
                                 Map<Capability, CapabilitySupport> capabilities,
                                 String capabilityBaselineVersion) {

    public ProviderDescriptor {
        if (providerId == null || providerId.isBlank()) throw new IllegalArgumentException("providerId is required");
        if (displayName == null || displayName.isBlank()) throw new IllegalArgumentException("displayName is required");
        if (protocol == null || protocol.isBlank()) throw new IllegalArgumentException("protocol is required");
        if (executable == null || executable.isBlank()) throw new IllegalArgumentException("executable is required");
        supportedApprovalModes = supportedApprovalModes == null ? List.of() : List.copyOf(supportedApprovalModes);
        if (nativeTemplateId != null && nativeTemplateId.isBlank()) nativeTemplateId = null;
        capabilities = capabilities == null ? Map.of() : Map.copyOf(capabilities);
        if (capabilityBaselineVersion != null && capabilityBaselineVersion.isBlank()) capabilityBaselineVersion = null;
    }

    /** A provider with no native execution template and no capability declaration. */
    public ProviderDescriptor(String providerId, String displayName, String protocol, String executable,
                              List<String> supportedApprovalModes) {
        this(providerId, displayName, protocol, executable, supportedApprovalModes, null, Map.of(), null);
    }
}
