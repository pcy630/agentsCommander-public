package dev.agentsmaster.adapter_api;
/** HTTP contract codes; no endpoint implementation is implied. */
public enum ErrorCode {
    INVALID_REQUEST(400),
    /**
     * The four directory answers of the register form (defect 5a). They replace one INVALID_REQUEST that
     * could not tell a typo from a file from a permission problem.
     */
    DIRECTORY_NOT_FOUND(400), DIRECTORY_NOT_A_DIRECTORY(400), DIRECTORY_OUTSIDE_ROOT(400), DIRECTORY_UNREADABLE(403),
    /**
     * A folder name the local-project form cannot accept: a separator, an absolute path, {@code .} or
     * {@code ..}. It is deliberately separate from INVALID_REQUEST so the form can point at the field
     * instead of repeating "bad request".
     */
    DIRECTORY_NAME_INVALID(400),
    /**
     * The folder exists but no project claims it. Creating a project there would adopt files the user did
     * not name, so the server asks once and writes nothing until {@code acceptExisting} is true.
     */
    DIRECTORY_CONFIRMATION_REQUIRED(409),
    UNAUTHENTICATED(401), FORBIDDEN(403), NOT_FOUND(404), IDEMPOTENCY_CONFLICT(409), STATE_CONFLICT(409),
    /**
     * The turn asks for more files, more bytes per file, or more bytes in total than the server-owned
     * attachment policy allows. Separate from INVALID_REQUEST so the page can point at the file tray.
     */
    ATTACHMENT_LIMIT_EXCEEDED(400),
    /**
     * An attachment id belongs to another conversation, does not exist, or is not READY. The run must not
     * be admitted with a file the user cannot see.
     */
    ATTACHMENT_NOT_READY(409),
    /**
     * The conversation's first message was accepted, so its model and thinking effort are fixed. Changing
     * them (or sending a different explicit pair) is refused rather than silently ignored.
     */
    CONVERSATION_EXECUTION_LOCKED(409), EXECUTION_CONFIG_REQUIRED(400), EXECUTION_MODEL_UNAVAILABLE(409), EXECUTION_MODE_NOT_DECLARED(409),
    /** A missing catalog cannot currently be probed because the container execution gate is closed. */
    EXECUTION_ADMISSION_BLOCKED(409), STALE_RUNTIME_EPOCH(410), CURSOR_EXPIRED(410), ARTIFACT_EXPIRED(410), INSPECTION_EXPIRED(410),
    /**
     * The route existed and no longer does (API convergence, T2.1). Distinct from the four expiries
     * above: those describe a resource that aged out, this one says the endpoint itself moved and names
     * its replacement in the message.
     */
    GONE(410),
    PAYLOAD_TOO_LARGE(413), MEDIA_TYPE_UNSUPPORTED(415), RATE_LIMITED(429), RUNTIME_UNAVAILABLE(503);
    private final int httpStatus;
    ErrorCode(int httpStatus) { this.httpStatus=httpStatus; }
    public int httpStatus() { return httpStatus; }
}
