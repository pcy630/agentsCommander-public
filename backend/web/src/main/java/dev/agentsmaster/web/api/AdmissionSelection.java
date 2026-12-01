package dev.agentsmaster.web.api;

import dev.agentsmaster.adapter_api.ApprovalMode;
import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.adapter_api.ExecutionPolicyMappings;
import dev.agentsmaster.adapter_api.NativeExecutionConfig;
import dev.agentsmaster.persistence.RepositoryException;
import dev.agentsmaster.persistence.RequestLimits;
import dev.agentsmaster.runtime.provider.Provider;
import dev.agentsmaster.runtime.provider.ProviderDescriptor;
import dev.agentsmaster.runtime.provider.ProviderRegistry;
import java.util.Optional;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * What one submit freezes about how the run will be started (design §8.3).
 *
 * <p>The document is written once, at admission, and read by the dispatcher through
 * {@code RunSelection}. Every field is nullable on purpose: null means "the CLI's own configuration",
 * and filling a default here would create the second mapping the design forbids.
 *
 * <p>The native approval pair is not computed here — {@link ExecutionPolicyMappings} owns the
 * per-template whitelist. This class asks the <em>registered descriptor</em> which template the provider
 * speaks, so the provider-to-template table has exactly one home and a provider cannot declare product
 * modes without naming a template that expresses them (the registry refuses that at startup).
 *
 * <p><b>An explicit product mode is never silently dropped.</b> Two independent refusals protect that:
 * the earlier capability check ({@link ExecutionCapabilityValidation}) refuses a mode the provider did not
 * declare, and this method refuses an explicit mode when the provider has no native template to carry it.
 * Without the second check a caller reaching admission without the HTTP validation (a test, a fixture, a
 * future internal path) would freeze {@code approvalMode=read-only} beside {@code approvalPolicy=null} —
 * the user's choice recorded and then ignored.
 */
public final class AdmissionSelection {

    /** The reserved request token that means "let the CLI use its own configured model". */
    public static final String NATIVE_DEFAULT = "native-default";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private AdmissionSelection() {}

    /**
     * Builds the frozen selection for one run.
     *
     * @param providers       the installed providers, or null when the caller has none (then every explicit
     *                        mode is refused: nothing is known about what the provider can express)
     * @param providerId      the installed provider the run will use
     * @param requestedModel  an explicit native model id, or {@code native-default}, or null
     * @param approvalMode    one of the three product wire tokens, or null for the CLI's own default
     *
     * <p>The native session pointer is not frozen here: it is not a user choice, and a turn queued before
     * the previous one returned would otherwise carry a stale (or missing) reference. The dispatcher reads
     * it from the conversation when it takes the slot (design §4.1).
     */
    public static ObjectNode freeze(ProviderRegistry providers, String providerId, String requestedModel,
                                    String approvalMode) {
        return freeze(providers, providerId, requestedModel, approvalMode, null);
    }

    /**
     * Builds the frozen selection, including the thinking effort.
     *
     * <p>The effort is stored verbatim under {@code thoughtLevel} and never mapped: each provider speaks
     * its own vocabulary, and a product-level low/medium/high would be a second opinion the CLI never
     * confirms. It is nullable exactly like the model, and null means "the provider's default" — while an
     * <b>empty string is a real token</b> some dialects offer ("provider default" as a selectable value), so
     * it is preserved rather than folded into null.
     */
    public static ObjectNode freeze(ProviderRegistry providers, String providerId, String requestedModel,
                                    String approvalMode, String thoughtLevel) {
        text(providerId, "providerId", 100);
        String model = model(requestedModel);
        ApprovalMode mode = approvalMode == null || approvalMode.isBlank()
            ? null
            : ApprovalMode.fromWire(approvalMode)
                .orElseThrow(() -> new RepositoryException(ErrorCode.INVALID_REQUEST));
        String effort = thoughtLevel == null ? null : thoughtLevel;
        // "" is a real token ("provider default" may be selectable); whitespace-only is not a token any
        // receipt names, and null stays "not specified".
        if (effort != null && !effort.isEmpty() && effort.isBlank())
            throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        if (effort != null) RequestLimits.textAllowEmpty(effort, 40);

        ProviderDescriptor descriptor = providers == null ? null
            : providers.find(providerId).map(Provider::descriptor).orElse(null);
        String templateId = descriptor == null ? null : descriptor.nativeTemplateId();

        // C1: an explicit choice with nothing to carry it is refused, not downgraded to "the CLI's own".
        if (mode != null && templateId == null)
            throw new RepositoryException(ErrorCode.EXECUTION_MODE_NOT_DECLARED);

        ObjectNode selection = JSON.createObjectNode();
        selection.put("providerId", providerId);
        putNullable(selection, "model", model);
        putNullable(selection, "approvalMode", mode == null ? null : mode.wire());
        putNullable(selection, "thoughtLevel", effort);

        if (templateId != null) {
            NativeExecutionConfig config = mode == null ? null
                : model == null
                    ? ExecutionPolicyMappings.freezeForNativeDefault(templateId, mode)
                    : ExecutionPolicyMappings.freeze(templateId, mode, model);
            Optional<NativeExecutionConfig> resolved = Optional.ofNullable(config);
            putNullable(selection, "approvalPolicy",
                resolved.flatMap(ExecutionPolicyMappings::nativeApprovalPolicy).orElse(null));
            putNullable(selection, "sandbox", resolved.flatMap(ExecutionPolicyMappings::nativeSandbox).orElse(null));
            // A template's explicit adapter-enforcement flag travels beside the native values. It is
            // frozen only when the template actually states it; absence is the CLI's own behaviour.
            if (resolved.map(ExecutionPolicyMappings::nativeReadOnly).orElse(false))
                selection.putObject("extra").put("readOnly", "true");
        } else {
            selection.putNull("approvalPolicy");
            selection.putNull("sandbox");
        }
        return selection;
    }

    private static String model(String requestedModel) {
        if (requestedModel == null || requestedModel.isBlank() || NATIVE_DEFAULT.equals(requestedModel)) return null;
        text(requestedModel, "requestedModelId", 200);
        return requestedModel;
    }

    private static void text(String value, String field, int maximum) {
        if (value == null || value.isBlank()) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        if (value.length() > maximum || value.indexOf('\0') >= 0)
            throw new RepositoryException(ErrorCode.INVALID_REQUEST);
    }

    private static void putNullable(ObjectNode node, String field, String value) {
        if (value == null) node.putNull(field);
        else node.put(field, value);
    }
}
