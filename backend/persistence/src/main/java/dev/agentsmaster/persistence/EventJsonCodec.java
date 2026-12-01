package dev.agentsmaster.persistence;
import java.util.Objects;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
/** Explicit browser envelope, with a lossless decimal cursor and all nullable bindings present. */
public final class EventJsonCodec {
    private EventJsonCodec() {}
    public static JsonNode toWire(StoredEvent stored) {
        Objects.requireNonNull(stored,"stored");
        EventDraft event=stored.event();
        var json=JsonMapper.builder().build().createObjectNode();
        json.put("eventId",event.eventId().toString());
        json.put("seq",Long.toString(stored.seq()));
        json.put("runtimeId",event.runtimeId()==null?null:event.runtimeId().toString());
        if(event.runtimeEpoch()==null) json.putNull("runtimeEpoch"); else json.put("runtimeEpoch",event.runtimeEpoch());
        json.put("sessionId",event.sessionId()==null?null:event.sessionId().toString());
        json.put("taskId",event.taskId()==null?null:event.taskId().toString());
        json.put("type",event.type()); json.put("occurredAt",event.occurredAt().toString());
        json.put("schemaVersion",event.schemaVersion()); json.put("sourceType",event.sourceType());
        json.set("payload",event.payload().deepCopy());
        return json;
    }
}
