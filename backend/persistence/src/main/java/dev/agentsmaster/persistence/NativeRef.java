package dev.agentsmaster.persistence;

import dev.agentsmaster.adapter_api.ErrorCode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Canonical form and stable hash of a native reference (SOP T1.8: {@code decision.native_ref_hash}).
 *
 * <p>Two things matter here and nothing else does. First, type is preserved: a native request id of
 * numeric {@code 0} and the string {@code "0"} are different references, so they must hash differently
 * -- a {@code String.valueOf} on the way in would silently make them the same decision.
 *
 * <p>Second, key order is not identity: the same object emitted with its fields in another order is the
 * same reference, so object members are sorted before hashing. Array order is kept, because it is
 * meaningful in every protocol this workbench speaks.
 */
public final class NativeRef {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private NativeRef() {}

    /** Sorted-key, type-preserving JSON text of one reference. */
    public static String canonical(JsonNode reference) {
        if (reference == null || reference.isNull() || reference.isMissingNode())
            throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        StringBuilder out = new StringBuilder();
        write(reference, out);
        return out.toString();
    }

    /** Lowercase hex SHA-256 of {@link #canonical(JsonNode)}; the column is {@code char(64)}. */
    public static String hash(JsonNode reference) {
        return hashOfCanonical(canonical(reference));
    }

    /** The same digest when the caller already produced the canonical text (it needs both). */
    public static String hashOfCanonical(String canonical) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("sha-256 unavailable", impossible);
        }
    }

    private static void write(JsonNode node, StringBuilder out) {
        if (node == null || node.isNull()) {
            out.append("null");
        } else if (node.isObject()) {
            List<String> names = new ArrayList<>();
            node.properties().forEach(entry -> names.add(entry.getKey()));
            names.sort(Comparator.naturalOrder());
            out.append('{');
            for (int index = 0; index < names.size(); index++) {
                if (index > 0) out.append(',');
                out.append(JSON.writeValueAsString(names.get(index))).append(':');
                write(node.get(names.get(index)), out);
            }
            out.append('}');
        } else if (node.isArray()) {
            out.append('[');
            for (int index = 0; index < node.size(); index++) {
                if (index > 0) out.append(',');
                write(node.get(index), out);
            }
            out.append(']');
        } else if (node.isNumber() || node.isBoolean()) {
            // Written by the mapper so the literal keeps its own shape: 0 stays 0, 0.0 stays 0.0.
            out.append(JSON.writeValueAsString(node));
        } else {
            out.append(JSON.writeValueAsString(node.asString()));
        }
    }
}
