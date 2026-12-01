package dev.agentsmaster.persistence;
import java.util.UUID;
import java.time.Instant;
import tools.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class EventJsonCodecTest {
    @Test void eventCursorIsDecimalStringAndEnvelopeIncludesExplicitNullBindings() {
        var payload=JsonMapper.builder().build().createObjectNode();
        var draft=new EventDraft(UUID.fromString("00000000-0000-0000-0000-000000000001"),null,null,null,null,"task.queued",Instant.parse("2026-10-10T12:00:00Z"),1,"domain",payload);
        var json=EventJsonCodec.toWire(new StoredEvent(9007199254740993L,draft));
        assertTrue(json.get("seq").isString()); assertEquals("9007199254740993",json.get("seq").asString()); assertEquals(11,json.size());
        for(String key:new String[]{"runtimeId","runtimeEpoch","sessionId","taskId"}) { assertTrue(json.has(key)); assertTrue(json.get(key).isNull()); }
        assertEquals("2026-10-10T12:00:00Z",json.get("occurredAt").asString());
    }
}
