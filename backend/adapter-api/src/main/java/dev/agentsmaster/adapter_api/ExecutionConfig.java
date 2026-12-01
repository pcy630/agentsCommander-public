package dev.agentsmaster.adapter_api;

import java.util.Objects;

/**
 * One task's execution preferences, frozen at enqueue.
 *
 * <p>A submit request carries only the user's choice ({@code requestedModelId} + {@code approvalMode});
 * the server resolves and freezes the remaining values ({@code resolvedModel},
 * {@code nativeApprovalPolicy}, {@code nativeSandbox}, {@code capabilityRevision}) inside the enqueue
 * transaction. The client never decides {@code resolvedModel} or the native policy.</p>
 *
 * <p>{@code requestedModelId} and {@code approvalMode} are mandatory and validated; the four resolved
 * fields are populated only when the server freezes the task, so they are optional on an inbound
 * request but must be non-blank whenever present. Nothing is fabricated: a value the server could not
 * determine is rejected at submit time, never silently defaulted.</p>
 */
public record ExecutionConfig(String requestedModelId, String resolvedModel, String approvalMode,
                              String nativeApprovalPolicy, String nativeSandbox, String capabilityRevision,
                              NativeExecutionConfig nativeConfig) {
    public ExecutionConfig {
        requestedModelId = requireText(requestedModelId, "requestedModelId");
        approvalMode = requireText(approvalMode, "approvalMode");
        if (ApprovalMode.fromWire(approvalMode).isEmpty())
            throw new IllegalArgumentException("approvalMode must be one of on-request|read-only|full-access");
        resolvedModel = optionalText(resolvedModel, "resolvedModel");
        nativeApprovalPolicy = optionalText(nativeApprovalPolicy, "nativeApprovalPolicy");
        nativeSandbox = optionalText(nativeSandbox, "nativeSandbox");
        capabilityRevision = optionalText(capabilityRevision, "capabilityRevision");
        // nativeConfig is server-frozen only. A hostile body could still carry the field (record
        // deserialization has no per-field guard), but every submit re-freezes the config inside the
        // enqueue transaction and the idempotency digest never reads it, so a client-supplied value
        // can never reach a frozen task.
    }

    /** Legacy six-field form for frozen Codex rows that predate the template config columns. */
    public ExecutionConfig(String requestedModelId, String resolvedModel, String approvalMode,
                           String nativeApprovalPolicy, String nativeSandbox, String capabilityRevision) {
        this(requestedModelId, resolvedModel, approvalMode, nativeApprovalPolicy, nativeSandbox, capabilityRevision, null);
    }

    /** The inbound request form: the user's model choice plus approval mode, nothing server-resolved. */
    public ExecutionConfig(String requestedModelId, String approvalMode) {
        this(requestedModelId, null, approvalMode, null, null, null);
    }

    /** True when every value the server must freeze was resolved; the native config is the authority. */
    public boolean frozen() {
        return resolvedModel != null && capabilityRevision != null && nativeConfig != null;
    }

    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field);
        if (value.isBlank()) throw new IllegalArgumentException(field + " must not be blank");
        if (value.indexOf('\0') >= 0) throw new IllegalArgumentException(field + " must not contain NUL");
        return value;
    }

    private static String optionalText(String value, String field) {
        if (value == null) return null;
        return requireText(value, field);
    }
}
