package dev.agentsmaster.adapter_api.driver;

import java.util.Map;

/**
 * One request to open a native session.
 *
 * <p>{@code nativeSessionId} null or blank means "start a new one"; a value means "resume exactly this
 * one". Nothing here carries a container, a state namespace or an epoch — the CLI runs in the project
 * directory the workbench chose and keeps its own state under the account's HOME.
 *
 * @param model          the model the user explicitly chose, or null for the provider's native default
 * @param approvalPolicy the native approval policy, or null to leave the CLI's own configuration alone
 * @param sandbox        the native sandbox mode, or null to leave it alone
 * @param thoughtLevel   the provider's own thinking-effort token (ACP {@code thought_level}, Codex
 *                       {@code effort}), or null for the provider's default. Never normalised into
 *                       low/medium/high here: CodeBuddy's vocabulary is {@code high}/{@code enabled}
 *                       and Codex's is {@code minimal}..{@code xhigh}, so the token is passed verbatim.
 * @param cwd            the real project directory the session runs in
 */
public record SessionRequest(String nativeSessionId, String model, String approvalPolicy, String sandbox,
                             String thoughtLevel, String cwd, Map<String, String> extra) {

    public SessionRequest {
        if (cwd == null || cwd.isBlank()) throw new IllegalArgumentException("cwd is required");
        extra = extra == null ? Map.of() : Map.copyOf(extra);
    }

    /** The pre-effort form: a session that leaves the thinking level to the CLI. */
    public SessionRequest(String nativeSessionId, String model, String approvalPolicy, String sandbox,
                          String cwd, Map<String, String> extra) {
        this(nativeSessionId, model, approvalPolicy, sandbox, null, cwd, extra);
    }

    public boolean resume() { return nativeSessionId != null && !nativeSessionId.isBlank(); }

    public static SessionRequest fresh(String cwd) { return new SessionRequest(null, null, null, null, cwd, Map.of()); }
}
