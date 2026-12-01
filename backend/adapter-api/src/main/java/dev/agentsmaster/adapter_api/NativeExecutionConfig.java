package dev.agentsmaster.adapter_api;

import java.util.Objects;
import tools.jackson.databind.JsonNode;

/**
 * The native execution configuration one pinned template freezes for a task, produced only by the
 * server through {@link ExecutionPolicyMappings}. {@code values} is the template's fixed whitelist
 * mapping of the user's product mode (and the resolved model) into native tokens; nothing in it is
 * ever accepted from the client, and no consumer may invent a value that is absent from it.
 *
 * <p>{@code protocol} names the wire protocol the values are expressed in (for example the pinned
 * Codex app-server JSON-RPC flavor or ACP over stdio), so a reader can never interpret the values
 * against the wrong dialect. {@code mappingVersion} pins the exact shape of {@code values}: a new
 * version may add or re-shape keys, but an existing version's keys are immutable once released.</p>
 */
public record NativeExecutionConfig(String templateId, String protocol, int mappingVersion, JsonNode values) {
    /** Hard upper bound for the frozen JSON payload; it mirrors the database column bound. */
    public static final int MAX_VALUES_BYTES = 4096;

    public NativeExecutionConfig {
        templateId = requireText(templateId, "templateId");
        protocol = requireText(protocol, "protocol");
        if (mappingVersion < 1) throw new IllegalArgumentException("mappingVersion must be positive");
        Objects.requireNonNull(values, "values");
        if (!values.isObject()) throw new IllegalArgumentException("values must be a JSON object");
        // Measured the same way the database measures it: UTF-8 bytes, not UTF-16 code units.
        if (values.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_VALUES_BYTES)
            throw new IllegalArgumentException("values exceed the frozen payload bound");
    }

    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field);
        if (value.isBlank()) throw new IllegalArgumentException(field + " must not be blank");
        if (value.indexOf('\0') >= 0) throw new IllegalArgumentException(field + " must not contain NUL");
        return value;
    }
}
