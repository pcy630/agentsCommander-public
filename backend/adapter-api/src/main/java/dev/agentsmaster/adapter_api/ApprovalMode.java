package dev.agentsmaster.adapter_api;

import java.util.Locale;
import java.util.Optional;

/**
 * The user-facing approval choice, expressed only as its product wire token. Since T05 the native
 * strategy is <b>not</b> carried here: each pinned template maps a mode through its own whitelist in
 * {@link ExecutionPolicyMappings}, because the same product mode legitimately means different native
 * values on different templates (the Codex sandbox triple versus the CodeBuddy measured ACP modes).
 * Keeping the wire value alone is what makes the mapping per-template instead of a second hard-coded
 * Codex dialect.
 *
 * <p>The one shared comparison helper, {@link #normalizeSandbox(String)}, survives here: adapters
 * still need to compare a requested mode string with the receipt's policy {@code type} of the same
 * mode, and the normalization is a documented wire fact, not a mapping decision.</p>
 */
public enum ApprovalMode {
    ON_REQUEST("on-request"),
    READ_ONLY("read-only"),
    FULL_ACCESS("full-access");

    private final String wire;

    ApprovalMode(String wire) { this.wire = wire; }

    /** The user-facing wire token: {@code on-request | read-only | full-access}. */
    public String wire() { return wire; }

    /** Only an exact wire token resolves; anything else is empty rather than a silent default. */
    public static Optional<ApprovalMode> fromWire(String wire) {
        if (wire == null) return Optional.empty();
        for (ApprovalMode mode : values()) if (mode.wire.equals(wire)) return Optional.of(mode);
        return Optional.empty();
    }

    /**
     * Normalises a sandbox token so the mode string and the policy {@code type} of the same mode
     * compare equal. Null is preserved as null (an absent native field is never "verified").
     */
    public static String normalizeSandbox(String token) {
        return token == null ? null : token.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }
}
