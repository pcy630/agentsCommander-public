package dev.agentsmaster.adapter_api;
import java.util.Locale;
import java.util.Objects;
import dev.agentsmaster.domain.TaskState;
import tools.jackson.core.JsonGenerator;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueSerializer;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.module.SimpleModule;
/** Register this module in HTTP and event JSON mappers; domain enums carry no JSON dependencies. */
public final class TaskStateCodec {
    private TaskStateCodec() {}
    public static String toWire(TaskState state) { return Objects.requireNonNull(state,"state").name().toLowerCase(Locale.ROOT); }
    public static TaskState fromWire(String value) {
        Objects.requireNonNull(value,"value");
        TaskState state=TaskState.valueOf(value.toUpperCase(Locale.ROOT));
        if(!toWire(state).equals(value)) throw new IllegalArgumentException("Task state must use canonical lowercase spelling");
        return state;
    }
    public static SimpleModule module() {
        return new SimpleModule("task-state-v1")
            .addSerializer(TaskState.class,new ValueSerializer<TaskState>() {
                @Override public void serialize(TaskState value,JsonGenerator gen,SerializationContext context) { gen.writeString(toWire(value)); }
            })
            .addDeserializer(TaskState.class,new ValueDeserializer<TaskState>() {
                @Override public TaskState deserialize(JsonParser parser,DeserializationContext context) { return fromWire(parser.getString()); }
            });
    }
}
