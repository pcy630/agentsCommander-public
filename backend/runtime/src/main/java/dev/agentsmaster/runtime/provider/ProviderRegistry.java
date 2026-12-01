package dev.agentsmaster.runtime.provider;

import dev.agentsmaster.adapter_api.ExecutionPolicyMappings;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The installed providers, keyed by a stable id.
 *
 * <p>It exists so that the executor asks "which provider does this run use" instead of naming one, and so
 * that adding a third provider is a registration rather than an {@code if}. Duplicate ids are rejected at
 * construction: two providers claiming one id would make a run's provider ambiguous.
 *
 * <p>It also owns the one cross-field rule a descriptor cannot check alone: <b>a provider that declares
 * approval modes must name a known native template that can express them</b>. Without this check a provider
 * could publish product modes with no native mapping, and admission would silently freeze null — the exact
 * downgrade the ruling forbids. The reverse is allowed on purpose: a template with an empty declared subset
 * is a legitimate narrowing (a container deployment that only offers one mode).
 */
public final class ProviderRegistry {

    private final Map<String, Provider> byId;

    public ProviderRegistry(List<Provider> providers) {
        if (providers == null) throw new IllegalArgumentException("providers is required");
        Map<String, Provider> indexed = new LinkedHashMap<>();
        for (Provider provider : providers) {
            ProviderDescriptor descriptor = provider.descriptor();
            String id = descriptor.providerId();
            if (indexed.putIfAbsent(id, provider) != null)
                throw new IllegalArgumentException("Duplicate provider id: " + id);
            validate(id, descriptor);
        }
        this.byId = Map.copyOf(indexed);
    }

    /**
     * Rejects a descriptor whose declared modes have no native home.
     *
     * @throws IllegalArgumentException naming the provider and the offending field
     */
    static void validate(String providerId, ProviderDescriptor descriptor) {
        String template = descriptor.nativeTemplateId();
        if (template != null && !ExecutionPolicyMappings.isDeclaredTemplate(template))
            throw new IllegalArgumentException(
                "Provider " + providerId + " names an unknown native template: " + template);
        List<String> modes = descriptor.supportedApprovalModes();
        if (modes.isEmpty()) return;
        if (template == null)
            throw new IllegalArgumentException(
                "Provider " + providerId + " declares approval modes but no native template: " + modes);
        for (String mode : modes) {
            if (!ExecutionPolicyMappings.supportedModes().contains(mode))
                throw new IllegalArgumentException(
                    "Provider " + providerId + " declares an unknown approval mode: " + mode);
        }
    }

    public Optional<Provider> find(String providerId) {
        return providerId == null ? Optional.empty() : Optional.ofNullable(byId.get(providerId));
    }

    /** Every registered provider, in registration order, for diagnostics and the settings page. */
    public List<Provider> all() {
        return byId.values().stream().sorted(java.util.Comparator.comparing(p -> p.descriptor().providerId())).toList();
    }
}
