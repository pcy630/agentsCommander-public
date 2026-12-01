package dev.agentsmaster.persistence.workflow;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Selects manifest bytes without changing the reply projection. */
final class ManagedFinalItem {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String START = "run.turn.started";
    private static final String COMPLETE = "run.turn.completed";
    private static final String DELTA = "run.text.delta";
    private static final String COMMENTARY = "commentary";
    private static final String FINAL = "final_answer";

    private final String turn;
    private final String body;
    private final Map<String, Item> items = new LinkedHashMap<>();
    private int offset;
    private boolean started;
    private boolean completed;
    private boolean provenance;
    private boolean phased;
    private boolean invalid;

    ManagedFinalItem(String turn, String body) {
        this.turn = turn;
        this.body = body;
    }

    static byte[] select(JdbcTemplate jdbc, UUID run, String turn, String body) {
        var selection = new ManagedFinalItem(turn, body);
        jdbc.query("""
            select type,payload from event where run_id=? and type in
              ('run.text.delta','run.turn.started','run.turn.completed','run.turn.failed','run.turn.interrupted')
            order by revision
            """, rs -> {
                selection.accept(rs.getString("type"), JSON.readTree(rs.getString("payload")));
            }, run);
        return selection.bytes();
    }

    void accept(String type, JsonNode payload) {
        if (START.equals(type)) {
            provenance |= payload.has("manifestTurnId");
            invalid |= started || completed || !matches(payload, "nativeTurnId");
            if (provenance) invalid |= !matches(payload, "manifestTurnId");
            started = true;
        } else if (!DELTA.equals(type)) {
            invalid |= !started || completed || !COMPLETE.equals(type) || !matches(payload, "nativeTurnId");
            completed = true;
        } else {
            text(payload);
        }
    }

    private void text(JsonNode payload) {
        String stream = payload.path("stream").asString("stdout");
        if (!"stdout".equals(stream)) return;
        phased |= payload.has("phase");
        if (invalid) return;
        if (!started || completed || !matches(payload, "manifestTurnId") || !payload.path("text").isString()) {
            invalid = true;
            return;
        }
        String text = payload.path("text").asString();
        String id = payload.path("messageId").asString("");
        String mode = payload.path("mode").asString("");
        if (!payload.path("messageId").isString() || id.isBlank() || id.length() > 200
            || (payload.has("mode") && (!"metadata".equals(mode) || !text.isEmpty()))) {
            invalid = true;
            return;
        }
        if (!body.startsWith(text, offset)) {
            invalid = true;
            return;
        }
        offset += text.length();
        var item = items.computeIfAbsent(id, ignored -> new Item());
        item.text.append(text);
        if (payload.has("phase")) {
            String phase = payload.path("phase").asString("");
            if ((!COMMENTARY.equals(phase) && !FINAL.equals(phase)) || (item.phase != null && !item.phase.equals(phase)))
                invalid = true;
            item.phase = phase;
        }
    }

    private boolean matches(JsonNode payload, String field) {
        return turn != null && !turn.isBlank() && payload.path(field).isString() && turn.equals(payload.path(field).asString());
    }

    byte[] bytes() {
        // Existing rows and providers without this native provenance keep the strict full-body parser.
        if (!provenance) return body.getBytes(StandardCharsets.UTF_8);
        if (invalid || !completed || offset != body.length()) throw unproven();
        if (!phased) return body.getBytes(StandardCharsets.UTF_8);
        Item selected = null;
        for (Item item : items.values()) {
            if (FINAL.equals(item.phase)) {
                if (selected != null) throw unproven();
                selected = item;
            } else if (!COMMENTARY.equals(item.phase)) {
                throw unproven();
            }
        }
        if (selected == null || selected.text.isEmpty()) throw unproven();
        return selected.text.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static IllegalArgumentException unproven() {
        return new IllegalArgumentException("MANAGED_FINAL_ITEM_UNPROVEN");
    }

    private static final class Item {
        private String phase;
        private final StringBuilder text = new StringBuilder();
    }
}
