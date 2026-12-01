package dev.agentsmaster.persistence.workflow.representation;

/**
 * Non-sensitive reason codes for {@link ProfileDecodeResult} / {@link EventDecodeResult}.
 *
 * <p>Codes describe the storage or frozen-schema boundary that rejected the row. They never contain
 * raw bytes, payload text, ids, or user data, so callers may log them without leaking stored content.
 */
public final class WorkflowDecodeReason {
    private WorkflowDecodeReason() { }

    // Raw representation / branch shape (CorruptStorage).
    public static final String REPRESENTATION_NULL = "REPRESENTATION_NULL";
    public static final String REPRESENTATION_UNKNOWN = "REPRESENTATION_UNKNOWN";
    public static final String PROFILE_BOTH_BRANCHES = "PROFILE_BOTH_BRANCHES";
    public static final String PROFILE_LEGACY_MISSING = "PROFILE_LEGACY_MISSING";
    public static final String PROFILE_BYTES_MISSING = "PROFILE_BYTES_MISSING";
    public static final String PROFILE_BYTES_EMPTY = "PROFILE_BYTES_EMPTY";
    public static final String PROFILE_ID_MISSING = "PROFILE_ID_MISSING";
    public static final String PROFILE_ID_MISMATCH = "PROFILE_ID_MISMATCH";

    public static final String PAYLOAD_FORMAT_NULL = "PAYLOAD_FORMAT_NULL";
    public static final String PAYLOAD_FORMAT_UNKNOWN = "PAYLOAD_FORMAT_UNKNOWN";
    public static final String EVENT_BOTH_BRANCHES = "EVENT_BOTH_BRANCHES";
    public static final String EVENT_JSON_MISSING = "EVENT_JSON_MISSING";
    public static final String EVENT_BYTES_MISSING = "EVENT_BYTES_MISSING";
    public static final String EVENT_BYTES_EMPTY = "EVENT_BYTES_EMPTY";
    public static final String KIND_NULL = "KIND_NULL";
    public static final String KIND_NOT_NULL = "KIND_NOT_NULL";
    public static final String KIND_NOT_PROFILE = "KIND_NOT_PROFILE";
    public static final String KIND_UNKNOWN = "KIND_UNKNOWN";

    public static final String HASH_SHAPE = "HASH_SHAPE";
    public static final String HASH_MISMATCH = "HASH_MISMATCH";
    public static final String UTF8_INVALID = "UTF8_INVALID";
    public static final String JSON_INVALID = "JSON_INVALID";
    public static final String NOT_OBJECT = "NOT_OBJECT";

    // Envelope / structural identity (CorruptStorage).
    public static final String SCHEMA_VERSION = "SCHEMA_VERSION";
    public static final String SEQ_MISMATCH = "SEQ_MISMATCH";
    public static final String EVENT_ID_MISMATCH = "EVENT_ID_MISMATCH";
    public static final String HOST_SCOPE = "HOST_SCOPE";
    public static final String PROJECT_SCOPE = "PROJECT_SCOPE";
    public static final String WORKFLOW_SCOPE = "WORKFLOW_SCOPE";
    public static final String CAUSATION_MISMATCH = "CAUSATION_MISMATCH";
    public static final String OCCURRED_AT_MISMATCH = "OCCURRED_AT_MISMATCH";
    public static final String TYPE_UNSUPPORTED = "TYPE_UNSUPPORTED";
    public static final String UNREADABLE = "UNREADABLE";

    // Frozen .4 schema/root (SchemaInvalid).
    public static final String PROFILE_SCHEMA = "PROFILE_SCHEMA";
    public static final String PROFILE_ROOT_BTRIM = "PROFILE_ROOT_BTRIM";
    public static final String PROFILE_RESERVED_FIELD = "PROFILE_RESERVED_FIELD";
    public static final String EVENT_SCHEMA = "EVENT_SCHEMA";
    public static final String WORKFLOW_SCHEMA = "WORKFLOW_SCHEMA";
    public static final String TASK_SCHEMA = "TASK_SCHEMA";
    public static final String ATTEMPT_SCHEMA = "ATTEMPT_SCHEMA";
    public static final String BINDING_SCHEMA = "BINDING_SCHEMA";
    public static final String WORKSPACE_SCHEMA = "WORKSPACE_SCHEMA";
    public static final String DELIVERY_SCHEMA = "DELIVERY_SCHEMA";
}
