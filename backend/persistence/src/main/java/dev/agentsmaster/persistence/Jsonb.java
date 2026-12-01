package dev.agentsmaster.persistence;

import java.sql.Timestamp;
import java.time.Instant;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The three conversions every new repository needs and none of them should re-invent: a JsonNode to
 * jsonb text, jsonb text back to a JsonNode, and a timestamp to an Instant.
 *
 * <p>A JSON null and an absent value both become SQL null: "no native reference yet" is one fact, and
 * storing the literal {@code null} document would make it two.
 */
final class Jsonb {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private Jsonb() {}

    static String text(JsonNode node) {
        return node == null || node.isNull() ? null : node.toString();
    }

    static JsonNode parse(String json) {
        return json == null || json.isBlank() ? null : JSON.readTree(json);
    }

    static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
