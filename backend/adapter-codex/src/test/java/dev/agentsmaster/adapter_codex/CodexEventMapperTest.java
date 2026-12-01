package dev.agentsmaster.adapter_codex;

import dev.agentsmaster.adapter_api.RawAgentEvent;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

class CodexEventMapperTest {
    @Test void pinnedNotificationFixturePublishesOnlyPublicAnswerAndCompletion()throws Exception {
        var path=java.nio.file.Path.of("../../protocols/public/fixtures/codex/public-stream.jsonl");
        if(!java.nio.file.Files.exists(path))path=java.nio.file.Path.of("protocols/public/fixtures/codex/public-stream.jsonl");
        var mapper=new CodexEventMapper(UUID.randomUUID(),UUID.randomUUID());var mapped=new java.util.ArrayList<dev.agentsmaster.persistence.EventDraft>();
        for(String line:java.nio.file.Files.readAllLines(path)) {
            var node=JsonMapper.builder().build().readTree(line);
            mapper.map(new RawAgentEvent(UUID.randomUUID(),1,"thread-1","turn-1",node.path("method").asString(),Instant.now(),node),2).ifPresent(mapped::add);
        }
        assertEquals(java.util.List.of("output.delta","task.state"),mapped.stream().map(dev.agentsmaster.persistence.EventDraft::type).toList());
        assertEquals("Public answer",mapped.getFirst().payload().path("text").asString());
        assertEquals("message-1",mapped.getFirst().payload().path("messageId").asString());
    }
    @Test void onlyPublicTextAndNativeCompletionProduceCuratedEvents() {
        var mapper=new CodexEventMapper(UUID.randomUUID(),UUID.randomUUID());
        assertTrue(mapper.map(raw("item/reasoning/textDelta","{\"delta\":\"private\"}"),5).isEmpty());
        assertTrue(mapper.map(raw("turn/started","{\"turn\":{\"status\":\"inProgress\"}}"),5).isEmpty());
        var text=mapper.map(raw("item/agentMessage/delta","{\"delta\":\"hello\",\"token\":\"secret\"}"),5).orElseThrow();
        assertEquals("output.delta",text.type());assertEquals("hello",text.payload().path("text").asString());assertFalse(text.payload().has("token"));
        var done=mapper.map(raw("turn/completed","{\"turn\":{\"status\":\"completed\"}}"),5).orElseThrow();
        assertEquals("succeeded",done.payload().path("state").asString());assertEquals(6,done.payload().path("version").asLong());
    }
    @Test void mapsAgentMessageLifecycleWithExactItemId() {
        var mapper=new CodexEventMapper(UUID.randomUUID(),UUID.randomUUID());
        var started=mapper.map(raw("item/started","{\"item\":{\"id\":\"message-1\",\"type\":\"agentMessage\",\"text\":\"full native body\"},\"startedAtMs\":1,\"threadId\":\"thread-1\",\"turnId\":\"turn-1\"}"),5).orElseThrow();
        assertEquals("output.message.started",started.type());
        assertEquals("message-1",started.payload().path("messageId").asString());
        assertEquals("stdout",started.payload().path("stream").asString());
        assertEquals(2,started.payload().size());
        assertFalse(started.payload().has("text"));
        var completed=mapper.map(raw("item/completed","{\"item\":{\"id\":\"message-1\",\"type\":\"agentMessage\",\"text\":\"full native body\"},\"completedAtMs\":2,\"threadId\":\"thread-1\",\"turnId\":\"turn-1\"}"),5).orElseThrow();
        assertEquals("output.message.completed",completed.type());
        assertEquals("message-1",completed.payload().path("messageId").asString());
        assertEquals("stdout",completed.payload().path("stream").asString());
        assertEquals(2,completed.payload().size());
        assertFalse(completed.payload().has("text"));
    }
    @Test void ignoresUnsupportedAndInvalidMessageIdentity() {
        var mapper=new CodexEventMapper(UUID.randomUUID(),UUID.randomUUID());
        assertTrue(mapper.map(raw("item/started","{\"item\":{\"id\":\"\",\"type\":\"agentMessage\"}}"),5).isEmpty());
        String longId="x".repeat(201);
        assertTrue(mapper.map(raw("item/completed","{\"item\":{\"id\":\""+longId+"\",\"type\":\"agentMessage\"}}"),5).isEmpty());
        assertTrue(mapper.map(raw("item/started","{\"item\":{\"id\":\"reasoning\",\"type\":\"reasoning\"}}"),5).isEmpty());
        assertTrue(mapper.map(raw("item/completed","{\"item\":{\"id\":\"m\",\"type\":\"webSearch\"}}"),5).isEmpty());
    }
    @Test void toolLifecycleIsPublicActivityWithoutNativeArgumentsResultsOrCredentials(){
        var mapper=new CodexEventMapper(UUID.randomUUID(),UUID.randomUUID());
        var started=mapper.map(raw("item/started","{\"item\":{\"id\":\"tool-1\",\"type\":\"commandExecution\",\"command\":\"SECRET ARGUMENT\",\"aggregatedOutput\":\"SECRET OUTPUT\"}}"),5);
        assertTrue(started.isPresent());assertEquals("tool.activity",started.get().type());assertEquals("commandExecution: started",started.get().payload().path("text").asString());assertEquals(3,started.get().payload().size());
        assertTrue(mapper.map(raw("item/started","{\"item\":{\"id\":\"reasoning\",\"type\":\"reasoning\"}}"),5).isEmpty());
    }
    private RawAgentEvent raw(String method,String params) {
        return new RawAgentEvent(UUID.randomUUID(),1,"thread","turn",method,Instant.now(),JsonMapper.builder().build().readTree("{\"params\":"+params+"}"));
    }
}
