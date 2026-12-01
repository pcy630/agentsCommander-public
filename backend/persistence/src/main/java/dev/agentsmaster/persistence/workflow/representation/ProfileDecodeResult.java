package dev.agentsmaster.persistence.workflow.representation;

/**
 * Result of decoding one raw Profile row.
 *
 * <ul>
 *   <li>{@link Valid} — fully validated immutable value; only then may a caller use it.</li>
 *   <li>{@link SchemaInvalid} — decodable JSON that fails the frozen .4 schema or root btrim rule;
 *       carries no typed value.</li>
 *   <li>{@link CorruptStorage} — malformed tag/branch/kind/hash/UTF-8/JSON/envelope/scope; carries no
 *       typed value, no bytes and no reason detail beyond a non-sensitive code.</li>
 * </ul>
 */
public sealed interface ProfileDecodeResult {
    record Valid(ValidProfileValue value) implements ProfileDecodeResult {
        public Valid {
            java.util.Objects.requireNonNull(value, "value");
        }
    }

    record SchemaInvalid(String reason) implements ProfileDecodeResult {
        public SchemaInvalid {
            java.util.Objects.requireNonNull(reason, "reason");
        }
    }

    record CorruptStorage(String reason) implements ProfileDecodeResult {
        public CorruptStorage {
            java.util.Objects.requireNonNull(reason, "reason");
        }
    }
}
