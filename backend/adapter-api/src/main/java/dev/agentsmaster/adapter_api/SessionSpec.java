package dev.agentsmaster.adapter_api;

import java.util.*;
import java.time.Instant;
import tools.jackson.databind.JsonNode;
import dev.agentsmaster.domain.TaskState;
/**
 * The task's frozen session expectations. {@code model}, {@code nativeApprovalPolicy} and
 * {@code nativeSandbox} are the legacy Codex-shaped fields (a template that has no such concept keeps
 * them null); {@code nativeConfig} is the template-frozen native configuration itself (T05), which a
 * template-aware adapter applies to its own session surface and against which it verifies its own
 * receipt. A null {@code nativeConfig} is the legacy shape and is never back-filled.
 */
public record SessionSpec(UUID sessionId, String nativeSessionId, String model, String nativeApprovalPolicy, String nativeSandbox, NativeExecutionConfig nativeConfig) {
    public SessionSpec {
        Objects.requireNonNull(sessionId,"sessionId");
    }
    /** Compatibility form: a legacy task keeps the adapter's documented native default. */
    public SessionSpec(UUID sessionId, String nativeSessionId, String model) { this(sessionId, nativeSessionId, model, null, null, null); }
    /** Compatibility form: the pre-T07 Codex-shaped spec carries no template-frozen config. */
    public SessionSpec(UUID sessionId, String nativeSessionId, String model, String nativeApprovalPolicy, String nativeSandbox) { this(sessionId, nativeSessionId, model, nativeApprovalPolicy, nativeSandbox, null); }
}
