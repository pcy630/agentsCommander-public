package dev.agentsmaster.persistence.workflow.representation;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Immutable representation-neutral JSON value for frozen-schema {@code additionalProperties}.
 *
 * <p>The decoder validates known fields and keeps every legal open field in this value so a writer can
 * generate both the Profile bytes and the complete PROFILE event from the same validated object. It is
 * never the raw JSON/bytes authority and cannot be mutated after decoding; string content (including
 * NUL and legal whitespace) is preserved exactly. Object member order is preserved as encountered.
 */
public sealed interface DecodedJsonValue {
    record ObjectValue(Map<String, DecodedJsonValue> fields) implements DecodedJsonValue {
        public ObjectValue {
            fields = Collections.unmodifiableMap(new LinkedHashMap<>(fields));
        }
    }

    record ArrayValue(List<DecodedJsonValue> items) implements DecodedJsonValue {
        public ArrayValue {
            items = List.copyOf(items);
        }
    }

    record TextValue(String value) implements DecodedJsonValue {
        public TextValue {
            java.util.Objects.requireNonNull(value, "value");
        }
    }

    record NumberValue(BigDecimal value) implements DecodedJsonValue {
        public NumberValue {
            java.util.Objects.requireNonNull(value, "value");
        }
    }

    record BooleanValue(boolean value) implements DecodedJsonValue { }

    record NullValue() implements DecodedJsonValue {
        public static final NullValue INSTANCE = new NullValue();
    }

    default void writeTo(ObjectNode parent, String field) {
        switch (this) {
            case ObjectValue object -> {
                ObjectNode child = parent.putObject(field);
                object.fields().forEach((name, value) -> value.writeTo(child, name));
            }
            case ArrayValue array -> {
                ArrayNode child = parent.putArray(field);
                array.items().forEach(value -> value.writeTo(child));
            }
            case TextValue text -> parent.put(field, text.value());
            case NumberValue number -> parent.put(field, number.value());
            case BooleanValue bool -> parent.put(field, bool.value());
            case NullValue ignored -> parent.putNull(field);
        }
    }

    default void writeTo(ArrayNode parent) {
        switch (this) {
            case ObjectValue object -> {
                ObjectNode child = parent.addObject();
                object.fields().forEach((name, value) -> value.writeTo(child, name));
            }
            case ArrayValue array -> {
                ArrayNode child = parent.addArray();
                array.items().forEach(value -> value.writeTo(child));
            }
            case TextValue text -> parent.add(text.value());
            case NumberValue number -> parent.add(number.value());
            case BooleanValue bool -> parent.add(bool.value());
            case NullValue ignored -> parent.addNull();
        }
    }

    /** Converts an arbitrary parsed JSON node into the immutable open-content representation. */
    static DecodedJsonValue of(tools.jackson.databind.JsonNode node) {
        if (node.isObject()) {
            Map<String, DecodedJsonValue> fields = new LinkedHashMap<>();
            for (String name : node.propertyNames()) fields.put(name, of(node.get(name)));
            return new ObjectValue(fields);
        }
        if (node.isArray()) {
            List<DecodedJsonValue> items = new ArrayList<>();
            for (tools.jackson.databind.JsonNode item : node) items.add(of(item));
            return new ArrayValue(items);
        }
        if (node.isString()) return new TextValue(node.asString());
        if (node.isNumber()) return new NumberValue(node.decimalValue());
        if (node.isBoolean()) return new BooleanValue(node.booleanValue());
        if (node.isNull()) return NullValue.INSTANCE;
        throw new IllegalArgumentException("unsupported JSON node kind");
    }
}
