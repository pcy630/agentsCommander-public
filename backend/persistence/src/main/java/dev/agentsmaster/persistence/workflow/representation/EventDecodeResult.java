package dev.agentsmaster.persistence.workflow.representation;

/**
 * Result of decoding one raw workflow event row. Same three-way classification as
 * {@link ProfileDecodeResult}; neither {@code SchemaInvalid} nor {@code CorruptStorage} exposes a typed
 * event, a cursor-worthy value or raw stored content.
 */
public sealed interface EventDecodeResult {
    record Valid(ValidEventValue value) implements EventDecodeResult {
        public Valid {
            java.util.Objects.requireNonNull(value, "value");
        }
    }

    record SchemaInvalid(String reason) implements EventDecodeResult {
        public SchemaInvalid {
            java.util.Objects.requireNonNull(reason, "reason");
        }
    }

    record CorruptStorage(String reason) implements EventDecodeResult {
        public CorruptStorage {
            java.util.Objects.requireNonNull(reason, "reason");
        }
    }
}
