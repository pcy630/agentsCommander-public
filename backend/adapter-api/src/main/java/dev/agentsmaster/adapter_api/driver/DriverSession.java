package dev.agentsmaster.adapter_api.driver;

/**
 * The native session that was opened, plus what the receipt actually said about the configuration.
 *
 * <p>{@link Applied} keeps {@code null} for every value the receipt did not carry. A missing value is
 * recorded as unobserved rather than back-filled from the request: "we asked for this model" and "the
 * receipt confirmed this model" are different facts, and only the second one may be shown as verified.
 */
public record DriverSession(String nativeSessionId, Applied applied, Catalog catalog) {

    public DriverSession {
        if (nativeSessionId == null || nativeSessionId.isBlank())
            throw new IllegalArgumentException("A native session id is required");
        applied = applied == null ? Applied.UNOBSERVED : applied;
    }

    /** A session that observed no catalog (the pre-catalog form). */
    public DriverSession(String nativeSessionId, Applied applied) { this(nativeSessionId, applied, null); }

    /** What the native receipt said; every field may be null, meaning "not reported". */
    public record Applied(String model, String approvalPolicy, String sandbox, boolean verified,
                          String thoughtLevel) {
        public static final Applied UNOBSERVED = new Applied(null, null, null, false, null);

        /** The pre-effort form. */
        public Applied(String model, String approvalPolicy, String sandbox, boolean verified) {
            this(model, approvalPolicy, sandbox, verified, null);
        }

        /** True when the receipt named at least one value and every named value matched the request. */
        public boolean anyObserved() {
            return model != null || approvalPolicy != null || sandbox != null || thoughtLevel != null;
        }
    }

    /**
     * The models and thinking levels this provider's protocol enumerated, in the shape the catalog stores.
     *
     * <p>{@code source} names which native answer produced it ({@code session} or {@code model-list}) so the
     * console can say how it knows; a session that observed nothing carries null rather than an empty
     * catalog, because "no row" and "the CLI offers nothing" are different facts.
     */
    public record Catalog(String source, String cliVersion, tools.jackson.databind.JsonNode body) {
        /** The session receipt enumerated it (ACP {@code configOptions}). */
        public static final String SOURCE_SESSION = "session";
        /** A protocol-level model list enumerated it (Codex {@code model/list}). */
        public static final String SOURCE_MODEL_LIST = "model-list";

        public Catalog {
            if (source == null || source.isBlank()) throw new IllegalArgumentException("catalog source is required");
            if (body == null || !body.isObject()) throw new IllegalArgumentException("catalog body must be an object");
        }
    }
}
