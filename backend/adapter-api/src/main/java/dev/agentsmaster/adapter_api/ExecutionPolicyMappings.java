package dev.agentsmaster.adapter_api;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The fixed whitelist that maps a product approval mode (and the resolved model) into one pinned
 * template's native execution configuration. Only the server calls {@link #freeze}; the client never
 * supplies native values, and a template outside the declared set is refused instead of defaulted.
 *
 * <p>The mapping is per-template by contract: the same product mode produces a different native
 * configuration on different templates, and no consumer may read one template's keys out of
 * another's config.</p>
 *
 * <p><b>Codex 0.162.1 (mapping v1)</b> carries the pinned app-server tokens: the thread
 * {@code approvalPolicy} ({@code AskForApproval}), the thread {@code sandbox} ({@code SandboxMode}
 * mode string), the turn {@code sandboxPolicy} object (whose {@code type} discriminator is camel
 * cased) and the resolved native {@code model}. The two sandbox representations deliberately differ
 * so the receipt can be compared through {@link ApprovalMode#normalizeSandbox(String)}.</p>
 *
 * <p><b>CodeBuddy 2.164.0 (mapping v1)</b> carries only the ACP config options T01 measured on the
 * real runtime: {@code mode} is the measured {@code session/set_config_option} value
 * ({@code default} or {@code fullAccess}) and {@code model} is the resolved native model. Read-only
 * is <b>never</b> mapped to {@code plan}: T01 measured that {@code plan} does not enforce read-only,
 * so per the user ruling the read-only product mode freezes {@code mode=default} plus an explicit
 * {@code readOnly=true} enforcement flag that obliges the adapter layer to refuse write-type
 * permission requests. {@code sandbox} is not set: the measured runtime keeps
 * {@code currentValue="false"} and no client value may change it.</p>
 */
public final class ExecutionPolicyMappings {
    public static final String CODEX_TEMPLATE = "codex-0.162.1";
    public static final String CODEBUDDY_TEMPLATE = "codebuddy-2.164.0";

    /** The product modes every declared template can express; registration refuses anything else. */
    private static final java.util.List<String> TEMPLATE_MODES =
        java.util.Arrays.stream(ApprovalMode.values()).map(ApprovalMode::wire).toList();
    /** Provenance tokens for an observed execution field; nothing else may be recorded. */
    public static final String SOURCE_NATIVE_RECEIPT = "native_receipt";
    public static final String SOURCE_RUNTIME_POLICY = "runtime_policy";
    public static final String SOURCE_UNKNOWN = "unknown";

    private static final int CODEX_MAPPING_VERSION = 1;
    private static final int CODEBUDDY_MAPPING_VERSION = 1;

    private ExecutionPolicyMappings() {}

    /** True when this client knows how to express the named template natively. */
    public static boolean isDeclaredTemplate(String templateId) {
        return CODEX_TEMPLATE.equals(templateId) || CODEBUDDY_TEMPLATE.equals(templateId);
    }

    /** The product approval modes a declared template can express, in the shared wire vocabulary. */
    public static java.util.List<String> supportedModes() { return TEMPLATE_MODES; }

    /**
     * Freezes one template's native execution configuration from the user's product mode and the
     * resolved native model. Both the template and the mode come from server-side validation; the
     * model must already be resolved against the capability snapshot, never defaulted here.
     */
    public static NativeExecutionConfig freeze(String templateId, ApprovalMode mode, String resolvedModel) {
        if (templateId == null) throw new IllegalArgumentException("templateId is not a declared execution template");
        if (mode == null) throw new IllegalArgumentException("approvalMode must be one of on-request|read-only|full-access");
        if (resolvedModel == null || resolvedModel.isBlank() || resolvedModel.indexOf('\0') >= 0)
            throw new IllegalArgumentException("resolvedModel must be a non-blank native model");
        return freezeValues(templateId, mode, resolvedModel);
    }

    /**
     * Freezes a configuration that deliberately carries no model, so the CLI applies its own configured
     * default (design §8.3: "explicit model id or native default").
     *
     * <p>This is not the same request as freezing an arbitrary model: the absence of the key is the
     * statement, and a reader must not back-fill it from a mode, a catalog or another task.
     */
    public static NativeExecutionConfig freezeForNativeDefault(String templateId, ApprovalMode mode) {
        if (templateId == null) throw new IllegalArgumentException("templateId is not a declared execution template");
        if (mode == null) throw new IllegalArgumentException("approvalMode must be one of on-request|read-only|full-access");
        return freezeValues(templateId, mode, null);
    }

    private static NativeExecutionConfig freezeValues(String templateId, ApprovalMode mode, String resolvedModel) {
        return switch (templateId) {
            case CODEX_TEMPLATE -> new NativeExecutionConfig(CODEX_TEMPLATE, "codex-app-server-jsonrpc", CODEX_MAPPING_VERSION, codexValues(mode, resolvedModel));
            case CODEBUDDY_TEMPLATE -> new NativeExecutionConfig(CODEBUDDY_TEMPLATE, "acp-jsonrpc-stdio", CODEBUDDY_MAPPING_VERSION, codebuddyValues(mode, resolvedModel));
            default -> throw new IllegalArgumentException("templateId is not a declared execution template");
        };
    }

    /**
     * The Codex turn {@code sandboxPolicy} upper bound used for projection budgeting: the largest
     * policy object any frozen Codex config can carry, which is full access.
     */
    public static JsonNode codexTurnSandboxPolicyBound() {
        return codexValues(ApprovalMode.FULL_ACCESS, null).get("sandboxPolicy");
    }

    /**
     * The Codex thread {@code approvalPolicy} string inside a frozen config, or empty for a config
     * frozen by another template. Callers must not fall back to a mode-derived value.
     */
    public static java.util.Optional<String> codexApprovalPolicy(NativeExecutionConfig config) {
        return codexValue(config, "approvalPolicy");
    }

    /** The Codex thread {@code sandbox} mode string inside a frozen config, or empty for another template. */
    public static java.util.Optional<String> codexSandbox(NativeExecutionConfig config) {
        return codexValue(config, "sandbox");
    }

    /** The Codex turn {@code sandboxPolicy} object inside a frozen config, or empty for another template. */
    public static java.util.Optional<JsonNode> codexSandboxPolicy(NativeExecutionConfig config) {
        if (!isCodex(config)) return java.util.Optional.empty();
        JsonNode value = config.values().get("sandboxPolicy");
        return value == null || value.isNull() ? java.util.Optional.empty() : java.util.Optional.of(value);
    }

    private static boolean isCodex(NativeExecutionConfig config) {
        return config != null && CODEX_TEMPLATE.equals(config.templateId())
            && config.mappingVersion() == CODEX_MAPPING_VERSION;
    }

    private static boolean isCodeBuddy(NativeExecutionConfig config) {
        return config != null && CODEBUDDY_TEMPLATE.equals(config.templateId())
            && config.mappingVersion() == CODEBUDDY_MAPPING_VERSION;
    }

    private static java.util.Optional<String> codexValue(NativeExecutionConfig config, String field) {
        if (!isCodex(config)) return java.util.Optional.empty();
        return stringValue(config, field);
    }

    private static java.util.Optional<String> stringValue(NativeExecutionConfig config, String field) {
        JsonNode value = config.values().get(field);
        return value == null || !value.isString() || value.asString().isBlank()
            ? java.util.Optional.empty() : java.util.Optional.of(value.asString());
    }

    /**
     * The template's own native approval value inside a frozen config, or empty for another template.
     *
     * <p>This is the one generic reader the admission path uses: Codex speaks a thread
     * {@code approvalPolicy}, CodeBuddy speaks the measured ACP config {@code mode}, and the mapping
     * owns which key that is. A caller must never learn the vendor key or derive the value from the
     * product mode a second time.
     */
    public static java.util.Optional<String> nativeApprovalPolicy(NativeExecutionConfig config) {
        if (isCodex(config)) return codexValue(config, "approvalPolicy");
        if (isCodeBuddy(config)) return stringValue(config, "mode");
        return java.util.Optional.empty();
    }

    /** The template's own native sandbox value, or empty for a template that has none. */
    public static java.util.Optional<String> nativeSandbox(NativeExecutionConfig config) {
        return isCodex(config) ? codexValue(config, "sandbox") : java.util.Optional.empty();
    }

    /** True only when the template froze an explicit adapter-enforced read-only flag. */
    public static boolean nativeReadOnly(NativeExecutionConfig config) {
        if (!isCodeBuddy(config)) return false;
        JsonNode value = config.values().get("readOnly");
        return value != null && value.isBoolean() && value.asBoolean();
    }

    /** {@code model} stays optional here only for the projection bound; freeze always supplies it. */
    private static ObjectNode codexValues(ApprovalMode mode, String resolvedModel) {
        ObjectNode values = new tools.jackson.databind.json.JsonMapper().createObjectNode();
        if (resolvedModel != null) values.put("model", resolvedModel);
        values.put("approvalPolicy", switch (mode) {
            case ON_REQUEST -> "on-request";
            case READ_ONLY, FULL_ACCESS -> "never";
        });
        values.put("sandbox", switch (mode) {
            case ON_REQUEST -> "workspace-write";
            case READ_ONLY -> "read-only";
            case FULL_ACCESS -> "danger-full-access";
        });
        values.putObject("sandboxPolicy").put("type", switch (mode) {
            case ON_REQUEST -> "workspaceWrite";
            case READ_ONLY -> "readOnly";
            case FULL_ACCESS -> "dangerFullAccess";
        });
        return values;
    }

    private static ObjectNode codebuddyValues(ApprovalMode mode, String resolvedModel) {
        ObjectNode values = new tools.jackson.databind.json.JsonMapper().createObjectNode();
        // T01 measured modes: default, acceptEdits, plan, auto, dontAsk, bypassPermissions, fullAccess,
        // delegate. Only default and fullAccess are product-backed; plan measured non-read-only.
        values.put("mode", switch (mode) {
            case ON_REQUEST, READ_ONLY -> "default";
            case FULL_ACCESS -> "fullAccess";
        });
        // Absent, not null: "the CLI's own default" is the absence of a choice, and a reader must not
        // confuse it with a model literally named "null".
        if (resolvedModel != null) values.put("model", resolvedModel);
        if (mode == ApprovalMode.READ_ONLY) values.put("readOnly", true);
        return values;
    }
}
