package dev.agentsmaster.adapter_codebuddy;

import dev.agentsmaster.adapter_api.RawAgentEvent;
import dev.agentsmaster.persistence.EventDraft;
import dev.agentsmaster.persistence.EventPayloadPolicy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

/** Frame projection uses public synthetic examples; every fixture frame is fed through map(). */
class CodeBuddyEventMapperTest {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    /** The documented payload allowlists (mirrors EventPayloadPolicy for the two projected types). */
    private static final Map<String,Set<String>> ALLOWLISTS=Map.of(
        "tool.activity",Set.of("itemId","kind","text"),
        "output.delta",Set.of("text","stream","messageId"));

    private static JsonNode fixture(String name) throws Exception {
        var path=Path.of("../../protocols/public/fixtures/codebuddy/"+name+".json");
        if(!Files.exists(path))path=Path.of("protocols/public/fixtures/codebuddy/"+name+".json");
        return JSON.readTree(Files.readString(path));
    }
    /** Feeds each fixture frame's message through map(), using the recorded JSON-RPC method as sourceType. */
    private static List<EventDraft> mapFrames(String name) throws Exception {
        var mapper=new CodeBuddyEventMapper(UUID.randomUUID(),UUID.randomUUID());
        var mapped=new ArrayList<EventDraft>();
        for(JsonNode frame:fixture(name).path("frames")) {
            JsonNode message=frame.path("message");
            // Only frames that carry a JSON-RPC method reach the mapper (a RawAgentEvent needs a non-blank source).
            if(!message.path("method").isString())continue;
            var raw=new RawAgentEvent(UUID.randomUUID(),1,"native-session","native-turn",message.path("method").asString(),Instant.now(),message);
            mapper.map(raw,2).ifPresent(mapped::add);
        }
        return mapped;
    }
    private static String deltas(List<EventDraft> mapped) {
        var text=new StringBuilder();
        for(EventDraft draft:mapped)if(draft.type().equals("output.delta"))text.append(draft.payload().path("text").asString());
        return text.toString();
    }
    /** Concatenates the fixture's own agent_message_chunk texts without consulting the mapper. */
    private static String recordedAssistantText(String name) throws Exception {
        var text=new StringBuilder();
        for(JsonNode frame:fixture(name).path("frames")) {
            JsonNode update=frame.path("message").path("params").path("update");
            if("agent_message_chunk".equals(update.path("sessionUpdate").asString()))
                text.append(update.path("content").path("text").asString());
        }
        return text.toString();
    }
    private static RawAgentEvent raw(String sourceType,JsonNode message) {
        return new RawAgentEvent(UUID.randomUUID(),1,"native-session","native-turn",sourceType,Instant.now(),message);
    }
    private RawAgentEvent chunk(String text,String messageId) {
        var update=JSON.createObjectNode().put("sessionUpdate","agent_message_chunk")
            .set("content",JSON.createObjectNode().put("type","text").put("text",text));
        if(messageId!=null)update.put("messageId",messageId);
        var message=JSON.createObjectNode().put("jsonrpc","2.0").put("method","session/update")
            .set("params",JSON.createObjectNode().put("sessionId","s").set("update",update));
        return raw("session/update",message);
    }

    @Test void concatenatedDeltasReproduceRecordedAssistantText() throws Exception {
        for(String name:List.of("acp-session-prompt","acp-command","acp-tool-call"))
            assertEquals(recordedAssistantText(name),deltas(mapFrames(name)),name);
        assertEquals("D",deltas(mapFrames("acp-tool-call")));
        assertEquals("PONG-p",deltas(mapFrames("acp-session-prompt")));
        // Two synthetic text chunks must concatenate exactly; raw command arguments stay suppressed.
        assertEquals("CMDPROOF-command",deltas(mapFrames("acp-command")));
    }

    @Test void toolCallFramesProducePublicActivityOnly() throws Exception {
        var command=mapFrames("acp-command").stream().filter(d->d.type().equals("tool.activity")).toList();
        assertEquals(1,command.size());
        assertEquals("Bash: started",command.getFirst().payload().path("text").asString());
        assertEquals("Bash",command.getFirst().payload().path("kind").asString());
        assertFalse(command.getFirst().payload().path("itemId").asString().isBlank());

        var toolCall=mapFrames("acp-tool-call").stream().filter(d->d.type().equals("tool.activity")).toList();
        // Only tool_call(status=in_progress) qualifies; the two tool_call_update frames carry no status and yield nothing.
        assertEquals(1,toolCall.size());
        assertEquals("Write: started",toolCall.getFirst().payload().path("text").asString());
        assertEquals("Write",toolCall.getFirst().payload().path("kind").asString());
    }

    @Test void everyPayloadIsAllowlistedAndNeverLeaksRawCommandsPathsOrResults() throws Exception {
        int drafts=0;
        for(String name:List.of("acp-session-prompt","acp-command","acp-tool-call")) {
            for(EventDraft draft:mapFrames(name)) {
                drafts++;
                var names=new HashSet<String>();
                draft.payload().propertyNames().forEach(names::add);
                assertTrue(ALLOWLISTS.get(draft.type()).containsAll(names),name+":"+draft.type()+" "+names);
                // sanitize keeps only the allowlisted string/number/boolean fields; equal payloads ⇒ subset.
                assertEquals(draft.payload(),EventPayloadPolicy.sanitize(draft).payload(),name+":"+draft.type());
                String json=JSON.writeValueAsString(draft.payload());
                assertFalse(json.contains("echo "),json);
                assertFalse(json.contains("file_path"),json);
                assertFalse(json.contains("CX-file-"),json);
                assertFalse(json.contains("rawInput"),json);
            }
        }
        assertEquals(6,drafts,"the fixture loop must actually project drafts");
    }

    @Test void thoughtAndHistoryReplayAreNeverPublished() throws Exception {
        var mapper=new CodeBuddyEventMapper(UUID.randomUUID(),UUID.randomUUID());
        JsonNode replay=null;
        for(JsonNode frame:fixture("acp-session-load").path("frames"))
            if("user_message_chunk".equals(frame.path("message").path("params").path("update").path("sessionUpdate").asString()))
                replay=frame.path("message");
        assertNotNull(replay,"acp-session-load.json must contain the recorded history replay frame");
        // user_message_chunk is session/load history replay, never published as model output.
        assertTrue(mapper.map(raw("session/update",replay),2).isEmpty());
        // Minimal agent_thought_chunk envelope with the recorded params.sessionId/update nesting
        // (the fixtures trim reasoning text, so this frame is reconstructed to the same shape);
        // reasoning is not public and must never be persisted.
        var thought=JSON.readTree("{\"jsonrpc\":\"2.0\",\"method\":\"session/update\",\"params\":{\"sessionId\":\"s\",\"update\":{\"sessionUpdate\":\"agent_thought_chunk\",\"content\":{\"type\":\"text\",\"text\":\"SECRET reasoning\"}}}}");
        assertTrue(mapper.map(raw("session/update",thought),2).isEmpty());
        // Non session/update sources never project.
        assertTrue(mapper.map(raw("session/cancel",JSON.createObjectNode()),2).isEmpty());
    }

    @Test void ingressDecisionMatchesTheMapperForEveryUpdateShape() throws Exception {
        var mapper=new CodeBuddyEventMapper(UUID.randomUUID(),UUID.randomUUID());

        // Actual public text and public tool lifecycle.
        assertDecision(mapper,chunk("actual text",null),true);
        assertDecision(mapper,chunk("",null),true);
        assertDecision(mapper,chunk("text","  "),true);
        assertDecision(mapper,chunk("text","x".repeat(201)),true);
        assertDecision(mapper,toolCall("tool-1","Bash","in_progress"),true);
        assertDecision(mapper,toolCallUpdate("tool-1","Bash","completed"),true);
        assertDecision(mapper,toolCallUpdate("tool-1","Bash","failed"),true);

        // Malformed or unpublishable text.
        assertDecision(mapper,update(JSON.readTree(
            "{\"sessionUpdate\":\"agent_message_chunk\",\"content\":{\"type\":\"text\"}}")),false);
        assertDecision(mapper,update(JSON.readTree(
            "{\"sessionUpdate\":\"agent_message_chunk\",\"content\":{\"type\":\"text\",\"text\":7}}")),false);

        // Reasoning is never public.
        assertDecision(mapper,update(JSON.readTree(
            "{\"sessionUpdate\":\"agent_thought_chunk\",\"content\":{\"type\":\"text\",\"text\":\"SECRET\"}}")),false);

        // History replay is never public, whatever its update type.
        assertDecision(mapper,update(JSON.readTree(
            "{\"sessionUpdate\":\"agent_message_chunk\",\"content\":{\"type\":\"text\",\"text\":\"HISTORY\"},"
                +"\"_meta\":{\"codebuddy.ai\":{\"mode\":\"history\"}}}")),false);
        assertDecision(mapper,update(JSON.readTree(
            "{\"sessionUpdate\":\"tool_call\",\"toolCallId\":\"c\",\"status\":\"in_progress\","
                +"\"_meta\":{\"codebuddy.ai\":{\"mode\":\"history\"}}}")),false);
        assertDecision(mapper,update(JSON.readTree(
            "{\"sessionUpdate\":\"user_message_chunk\",\"content\":{\"type\":\"text\",\"text\":\"HISTORY\"}}")),false);

        // Other metadata and unknown updates are never public.
        for(String type:List.of("config_option_update","session_info_update","usage_update",
            "available_commands_update","future_unknown_update"))
            assertDecision(mapper,update(JSON.createObjectNode().put("sessionUpdate",type)),false);

        // Tool argument frames and non-terminal tool identities are never public.
        assertDecision(mapper,toolCall("tool-1","Bash","pending"),false);
        assertDecision(mapper,toolCall("tool-1","Bash","completed"),false);
        assertDecision(mapper,toolCall("","Bash","in_progress"),false);
        assertDecision(mapper,toolCall("tool-1","x".repeat(201),"in_progress"),false);
        assertDecision(mapper,toolCallUpdate("tool-1","Bash",null),false);
        assertDecision(mapper,toolCallUpdate("tool-1","Bash","pending"),false);
        assertDecision(mapper,toolCallUpdate("tool-1","x".repeat(201),"completed"),false);

        // A missing params/update object can never be public.
        assertDecision(mapper,raw("session/update",JSON.createObjectNode()),false);
    }

    private static void assertDecision(CodeBuddyEventMapper mapper,RawAgentEvent raw,boolean expected) {
        assertEquals(expected,mapper.canPublishSessionUpdate(raw),
            "ingress decision drifted from the public preview for "+raw.sourceType());
        assertEquals(expected,mapper.map(raw,7).isPresent(),
            "mapper projection drifted from the ingress decision for "+raw.sourceType());
    }

    private static RawAgentEvent update(JsonNode update) {
        var message=JSON.createObjectNode().put("jsonrpc","2.0").put("method","session/update")
            .set("params",JSON.createObjectNode().put("sessionId","s").set("update",update));
        return raw("session/update",message);
    }

    @Test void textMustBeAStringAndTheMessageIdentityIsAlwaysBoundedAndStable() {
        UUID task=UUID.randomUUID();
        var mapper=new CodeBuddyEventMapper(UUID.randomUUID(),task);
        var absent=mapper.map(chunk("hi",null),2).orElseThrow();
        assertEquals("output.delta",absent.type());
        assertEquals("hi",absent.payload().path("text").asString());
        assertEquals("stdout",absent.payload().path("stream").asString());
        // No native messageId: the turn gets one stable client-internal identity so its 250 chunks aggregate.
        assertEquals("internal:"+task,absent.payload().path("messageId").asString());
        assertEquals(3,absent.payload().size());

        assertEquals("internal:"+task,mapper.map(chunk("hi","  "),2).orElseThrow().payload().path("messageId").asString());
        assertEquals("internal:"+task,mapper.map(chunk("hi","x".repeat(201)),2).orElseThrow().payload().path("messageId").asString());
        assertEquals("m-1",mapper.map(chunk("hi","m-1"),2).orElseThrow().payload().path("messageId").asString());

        // content.text missing or non-string ⇒ empty, never fabricated.
        var noText=raw("session/update",JSON.createObjectNode().put("jsonrpc","2.0").put("method","session/update")
            .set("params",JSON.createObjectNode().put("sessionId","s").set("update",JSON.createObjectNode()
                .put("sessionUpdate","agent_message_chunk").set("content",JSON.createObjectNode().put("type","text")))));
        assertTrue(mapper.map(noText,2).isEmpty());
    }

    @Test void ingressPublicTextSharesTheExactIdentityTextAndStreamOfTheProjection() {
        UUID task=UUID.randomUUID();
        var mapper=new CodeBuddyEventMapper(UUID.randomUUID(),task);
        String text="chunk-\u4e2d\u6587-\ud83d\ude00-\n";
        for(String id:new String[]{null,"","  ","x".repeat(201),"m-1"}) {
            var raw=chunk(text,id);
            var publicText=mapper.publicText(raw).orElseThrow();
            var projected=mapper.map(raw,2).orElseThrow();
            assertEquals(projected.payload().path("messageId").asString(),publicText.messageId(),String.valueOf(id));
            assertEquals(projected.payload().path("text").asString(),publicText.text(),String.valueOf(id));
            assertEquals(projected.payload().path("stream").asString(),publicText.stream(),String.valueOf(id));
        }
        var thought=update(JSON.createObjectNode().put("sessionUpdate","agent_thought_chunk")
            .set("content",JSON.createObjectNode().put("type","text").put("text","SECRET")));
        assertTrue(mapper.publicText(thought).isEmpty());
    }

    @Test void chunksWithoutANativeMessageIdShareOneStablePerTurnIdentity() {
        UUID task=UUID.randomUUID();
        var mapper=new CodeBuddyEventMapper(UUID.randomUUID(),task);
        String expected="internal:"+task;
        // 250 chunks of one turn: a chunk without a native messageId must not become 250 messages.
        assertEquals(expected,mapper.map(chunk("a",null),2).orElseThrow().payload().path("messageId").asString());
        assertEquals(expected,mapper.map(chunk("b",null),2).orElseThrow().payload().path("messageId").asString());
        assertEquals(expected,mapper.map(chunk("c",null),2).orElseThrow().payload().path("messageId").asString());
        // A native identity is carried verbatim, never rewritten into the internal one.
        assertEquals("m-9",mapper.map(chunk("d","m-9"),2).orElseThrow().payload().path("messageId").asString());
        // A different turn gets a different internal identity.
        var other=new CodeBuddyEventMapper(UUID.randomUUID(),UUID.randomUUID());
        assertNotEquals(expected,other.map(chunk("a",null),2).orElseThrow().payload().path("messageId").asString());
    }

    @Test void sessionLoadHistoryReplayIsNeverProjectedWhateverTheUpdateType() {
        var mapper=new CodeBuddyEventMapper(UUID.randomUUID(),UUID.randomUUID());
        var replayChunk=JSON.readTree("{\"jsonrpc\":\"2.0\",\"method\":\"session/update\",\"params\":{\"sessionId\":\"s\","
            +"\"update\":{\"sessionUpdate\":\"agent_message_chunk\",\"content\":{\"type\":\"text\",\"text\":\"HISTORY\"},"
            +"\"_meta\":{\"codebuddy.ai\":{\"mode\":\"history\",\"offset\":0}}}}}");
        assertTrue(mapper.map(raw("session/update",replayChunk),2).isEmpty(),"restored history is not model output");
        var replayTool=JSON.readTree("{\"jsonrpc\":\"2.0\",\"method\":\"session/update\",\"params\":{\"sessionId\":\"s\","
            +"\"update\":{\"sessionUpdate\":\"tool_call\",\"toolCallId\":\"c\",\"status\":\"in_progress\","
            +"\"_meta\":{\"codebuddy.ai\":{\"mode\":\"history\"}}}}}");
        assertTrue(mapper.map(raw("session/update",replayTool),2).isEmpty(),"a replayed tool call is not activity");
        // The same shapes without the history marker are live and project normally.
        var live=JSON.readTree("{\"jsonrpc\":\"2.0\",\"method\":\"session/update\",\"params\":{\"sessionId\":\"s\","
            +"\"update\":{\"sessionUpdate\":\"agent_message_chunk\",\"content\":{\"type\":\"text\",\"text\":\"LIVE\"}}}}");
        assertEquals("LIVE",mapper.map(raw("session/update",live),2).orElseThrow().payload().path("text").asString());
    }

    @Test void clientCorrelatedPromptResultsProjectTheTaskTerminalState() {
        var mapper=new CodeBuddyEventMapper(UUID.randomUUID(),UUID.randomUUID());
        var succeeded=mapper.map(promptResult("SUCCEEDED","7",null,"CLIENT_JSON_RPC","native-session"),4);
        assertTrue(succeeded.isPresent(),"a client-correlated SUCCEEDED result must project a task.state");
        var draft=succeeded.orElseThrow();
        assertEquals("task.state",draft.type());
        assertEquals("succeeded",draft.payload().path("state").asString());
        assertEquals(5,draft.payload().path("version").asInt(),"the version advances by exactly one");
        assertEquals("native-session",draft.payload().path("nativeThreadId").asString());
        assertEquals("7",draft.payload().path("correlationId").asString());
        assertFalse(draft.payload().has("nativeTurnId"),"ACP has no native turn id to report");
        assertFalse(draft.payload().has("detail"));
        assertPolicyClean(draft);

        var failed=mapper.map(promptResult("FAILED","8","max_tokens","CLIENT_JSON_RPC","native-session"),4);
        assertTrue(failed.isPresent(),"a client-correlated FAILED result must project a task.state");
        var failedDraft=failed.orElseThrow();
        assertEquals("failed",failedDraft.payload().path("state").asString());
        assertEquals(5,failedDraft.payload().path("version").asInt());
        assertEquals("8",failedDraft.payload().path("correlationId").asString());
        assertEquals("max_tokens",failedDraft.payload().path("detail").asString());
        assertFalse(failedDraft.payload().has("nativeTurnId"));
        assertPolicyClean(failedDraft);
    }

    @Test void promptResultsOutsideTheClientCorrelatedTerminalsAreNeverProjected() {
        var mapper=new CodeBuddyEventMapper(UUID.randomUUID(),UUID.randomUUID());
        for(String outcome:List.of("CANCELLED","UNKNOWN","WHATEVER"))
            assertTrue(mapper.map(promptResult(outcome,"7",null,"CLIENT_JSON_RPC","native-session"),4).isEmpty(),outcome);
        assertTrue(mapper.map(promptResult("SUCCEEDED",null,null,"CLIENT_JSON_RPC","native-session"),4).isEmpty(),"a missing correlation is not ours");
        assertTrue(mapper.map(promptResult("SUCCEEDED","",null,"CLIENT_JSON_RPC","native-session"),4).isEmpty());
        assertTrue(mapper.map(promptResult("SUCCEEDED","x".repeat(201),null,"CLIENT_JSON_RPC","native-session"),4).isEmpty());
        assertTrue(mapper.map(promptResult("SUCCEEDED","7",null,"NATIVE","native-session"),4).isEmpty(),"only a client-correlated origin is ours");
        assertTrue(mapper.map(promptResult("SUCCEEDED","7",null,"CLIENT_JSON_RPC",null),4).isEmpty(),"no native session ⇒ no terminal");
    }

    private static RawAgentEvent promptResult(String outcome,String correlationId,String detail,String origin,String nativeSession) {
        var payload=JSON.createObjectNode().put("outcome",outcome).put("origin",origin);
        if(correlationId!=null)payload.put("correlationId",correlationId);
        if(detail!=null)payload.put("nativeReason",detail);
        return new RawAgentEvent(UUID.randomUUID(),1,nativeSession,"native-turn","session/prompt/result",Instant.now(),payload);
    }
    /** The emitted projection must be accepted unchanged by the persistence allowlist. */
    private static void assertPolicyClean(EventDraft draft) {
        assertEquals(draft.payload(),EventPayloadPolicy.sanitize(draft).payload(),
            "payload keys must all be allowlisted for "+draft.type());
    }

    @Test void invalidToolIdentityOrKindYieldsNothing() {
        var mapper=new CodeBuddyEventMapper(UUID.randomUUID(),UUID.randomUUID());
        assertTrue(mapper.map(toolCall("", "Bash", "in_progress"),2).isEmpty());
        assertTrue(mapper.map(toolCall("id","x".repeat(201),"in_progress"),2).isEmpty());
        assertTrue(mapper.map(toolCall("x".repeat(201),"Bash","in_progress"),2).isEmpty());
        assertTrue(mapper.map(toolCall("id","  ","in_progress"),2).isEmpty());
        // kind falls back to the literal "tool" when neither _meta toolName nor title is a usable string.
        assertEquals("tool: started",mapper.map(toolCallNoName("id"),2).orElseThrow().payload().path("text").asString());
        // tool_call_update without a completed/failed status yields nothing (the recorded argument frames).
        assertTrue(mapper.map(toolCallUpdate("id","Bash",null),2).isEmpty());
        assertTrue(mapper.map(toolCallUpdate("id","Bash","pending"),2).isEmpty());
        var failed=mapper.map(toolCallUpdate("id","Bash","failed"),2).orElseThrow();
        assertEquals("tool.activity",failed.type());
        assertEquals("Bash: completed",failed.payload().path("text").asString());
    }
    private RawAgentEvent toolCall(String toolCallId,String toolName,String status) {
        var update=JSON.createObjectNode().put("sessionUpdate","tool_call").put("toolCallId",toolCallId)
            .put("status",status).set("_meta",JSON.createObjectNode().put("codebuddy.ai/toolName",toolName));
        return raw("session/update",JSON.createObjectNode().put("jsonrpc","2.0").put("method","session/update")
            .set("params",JSON.createObjectNode().put("sessionId","s").set("update",update)));
    }
    private RawAgentEvent toolCallNoName(String toolCallId) {
        var update=JSON.createObjectNode().put("sessionUpdate","tool_call").put("toolCallId",toolCallId).put("status","in_progress");
        return raw("session/update",JSON.createObjectNode().put("jsonrpc","2.0").put("method","session/update")
            .set("params",JSON.createObjectNode().put("sessionId","s").set("update",update)));
    }
    private RawAgentEvent toolCallUpdate(String toolCallId,String toolName,String status) {
        var meta=JSON.createObjectNode().put("codebuddy.ai/toolName",toolName);
        var update=JSON.createObjectNode().put("sessionUpdate","tool_call_update").put("toolCallId",toolCallId).set("_meta",meta);
        if(status!=null)update.put("status",status);
        return raw("session/update",JSON.createObjectNode().put("jsonrpc","2.0").put("method","session/update")
            .set("params",JSON.createObjectNode().put("sessionId","s").set("update",update)));
    }
}
