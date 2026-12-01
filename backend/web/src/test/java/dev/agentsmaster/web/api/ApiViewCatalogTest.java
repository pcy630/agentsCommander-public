package dev.agentsmaster.web.api;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class ApiViewCatalogTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test void unobservedEffortsStayAbsentWhileConfirmedEmptyStaysEmpty() {
        var body = JSON.readTree("""
            {"models":[{"id":"unknown","default":false},{"id":"none","default":true,"thoughtLevels":[]}],"thoughtLevels":[]}
            """);
        var view = ApiView.ProviderCatalogView.observed("codex", "READY", false, null,
            null, "1", "session", null, body);
        var wire = JSON.readTree(JSON.writeValueAsString(view));
        assertFalse(wire.path("models").get(0).has("thoughtLevels"));
        assertTrue(wire.path("models").get(1).path("thoughtLevels").isArray());
        assertTrue(wire.path("models").get(1).path("thoughtLevels").isEmpty());
        assertTrue(wire.path("models").get(1).path("isDefault").asBoolean());
    }
}
