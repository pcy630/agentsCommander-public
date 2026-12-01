package dev.agentsmaster.adapter_api;

import java.time.Instant;
import java.util.Map;
import java.util.Set;

/**
 * The execution values actually observed in a native start/resume receipt.
 *
 * <p>{@code effectiveApprovalPolicy} and {@code effectiveSandbox} are the normalised observed values,
 * and are {@code null} when the native receipt did not give a usable value. {@code verified} is true
 * only when every frozen expectation was present in the receipt and equal to it. Nothing here is
 * invented: an absent native field stays null and unverified rather than being back-filled from the
 * request. {@code observedAt} is when the receipt was read.</p>
 *
 * <p>{@code templateId} names the template whose receipt was read. {@code verificationSources} gives,
 * per observed field, where the value came from — fixed to {@code native_receipt} (read from the
 * actual native receipt), {@code runtime_policy} (the owning runtime's frozen policy) or
 * {@code unknown} (no trustworthy source); a field absent from the map is unobserved. A field must
 * never be filled from a different template's policy: that would be pretending a verification that
 * did not happen.</p>
 */
public record EffectiveExecution(String effectiveModel, String effectiveApprovalPolicy, String effectiveSandbox,
                                 boolean verified, Instant observedAt, String templateId,
                                 Map<String, String> verificationSources) {
    private static final Set<String> SOURCES =
        Set.of(ExecutionPolicyMappings.SOURCE_NATIVE_RECEIPT, ExecutionPolicyMappings.SOURCE_RUNTIME_POLICY,
            ExecutionPolicyMappings.SOURCE_UNKNOWN);

    public EffectiveExecution {
        if (templateId != null && templateId.isBlank()) throw new IllegalArgumentException("templateId must not be blank");
        if (verificationSources == null) verificationSources = Map.of();
        verificationSources = Map.copyOf(verificationSources);
        for (var entry : verificationSources.entrySet()) {
            if (!SOURCES.contains(entry.getValue()))
                throw new IllegalArgumentException("verificationSources values are fixed to native_receipt|runtime_policy|unknown");
        }
    }

    /** Legacy five-field form for callers that have not adopted template attribution yet. */
    public EffectiveExecution(String effectiveModel, String effectiveApprovalPolicy, String effectiveSandbox,
                              boolean verified, Instant observedAt) {
        this(effectiveModel, effectiveApprovalPolicy, effectiveSandbox, verified, observedAt, null, Map.of());
    }
}
