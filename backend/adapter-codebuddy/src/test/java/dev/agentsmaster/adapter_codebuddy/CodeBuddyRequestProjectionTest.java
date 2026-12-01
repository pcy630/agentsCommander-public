package dev.agentsmaster.adapter_codebuddy;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The durable display projection of a native permission request. Only a bounded, safe subset of the
 * recorded frame may be persisted; the option list is carried in the agent's own order with no
 * accept/decline meaning invented for it.
 */
class CodeBuddyRequestProjectionTest {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    /** Verbatim params of the real acp-permission-allow.json frame. */
    private static final String REAL_PARAMS="{\"sessionId\":\"01a13a2b\",\"options\":["
        +"{\"kind\":\"allow_always\",\"name\":\"Always Allow\",\"optionId\":\"allow_always\"},"
        +"{\"kind\":\"allow_once\",\"name\":\"Allow\",\"optionId\":\"allow\"},"
        +"{\"kind\":\"reject_once\",\"name\":\"Reject\",\"optionId\":\"reject\"}],"
        +"\"toolCall\":{\"toolCallId\":\"chatcmpl\",\"rawInput\":{\"command\":\"echo CMDPROOF-command-16220\","
        +"\"description\":\"Echo the proof string\"},\"_meta\":{\"codebuddy.ai/toolName\":\"Bash\"}},"
        +"\"_meta\":{\"codebuddy.ai/requestId\":\"01a13a2b\"}}";

    private static JsonNode frame(String id,String params) {
        return JSON.readTree("{\"jsonrpc\":\"2.0\",\"id\":"+id+",\"method\":\"session/request_permission\",\"params\":"+params+"}");
    }
    private static List<String> optionIds(JsonNode payload) {
        var ids=new ArrayList<String>();
        for(JsonNode option:payload.path("options"))ids.add(option.path("optionId").asString());
        return ids;
    }

    @Test void numericAndStringIdsEncodeDistinctly() {
        var numeric=CodeBuddyRequestProjection.project(frame("0",REAL_PARAMS));
        var textual=CodeBuddyRequestProjection.project(frame("\"0\"",REAL_PARAMS));
        assertEquals("0",numeric.nativeId());
        assertEquals("\"0\"",textual.nativeId());
        assertNotEquals(numeric.nativeId(),textual.nativeId(),"the number 0 and the string \"0\" stay apart");
        assertEquals("session/request_permission",numeric.kind());
    }

    @Test void optionsKeepTheAgentsOwnOrderAndFields() {
        var projection=CodeBuddyRequestProjection.project(frame("0",REAL_PARAMS));
        assertTrue(projection.supported());
        assertEquals(List.of("allow_always","allow","reject"),optionIds(projection.payload()));
        var first=projection.payload().path("options").get(0);
        assertEquals("allow_always",first.path("kind").asString());
        assertEquals("Always Allow",first.path("name").asString());
        assertEquals("01a13a2b",projection.payload().path("sessionId").asString());
        assertEquals("chatcmpl",projection.payload().path("toolCallId").asString());
        assertEquals("Bash",projection.payload().path("toolName").asString());
        // Nothing is injected: no chosen option, no default, no accept/decline mapping.
        assertFalse(projection.payload().has("chosen"));
        assertFalse(projection.payload().has("default"));
        assertFalse(JSON.writeValueAsString(projection.payload()).contains("selected"));
    }

    @Test void missingOrUnusableOptionsMakeTheRequestUnsupportedWithABoundedReason() {
        var noOptions=CodeBuddyRequestProjection.project(frame("0","{\"sessionId\":\"s\",\"toolCall\":{\"toolCallId\":\"c\"}}"));
        assertFalse(noOptions.supported());
        assertFalse(noOptions.payload().path("reason").asString().isBlank());
        var emptyOptionIds=CodeBuddyRequestProjection.project(frame("0","{\"sessionId\":\"s\",\"options\":[{\"name\":\"x\"},{\"optionId\":\"\"}]}"));
        assertFalse(emptyOptionIds.supported(),"an option without a usable id is not an offer");
        assertFalse(emptyOptionIds.payload().path("reason").asString().isBlank());
    }

    @Test void rawInputCommandAndToolResultsAreNeverProjected() {
        var projection=CodeBuddyRequestProjection.project(frame("0",REAL_PARAMS));
        assertTrue(projection.supported());
        String serialized=JSON.writeValueAsString(projection.payload());
        assertFalse(serialized.contains("rawInput"),serialized);
        assertFalse(serialized.contains("CMDPROOF-command"),serialized);
        assertFalse(serialized.contains("Echo the proof string"),serialized);
        assertFalse(serialized.contains("description"),serialized);
        assertFalse(projection.payload().has("rawInput"));
        assertFalse(projection.payload().has("command"));
    }

    @Test void toolNameFallsBackToTheToolCallTitleWhenTheMetaNameIsAbsent() {
        var projection=CodeBuddyRequestProjection.project(frame("0",
            "{\"sessionId\":\"s\",\"toolCall\":{\"toolCallId\":\"c\",\"title\":\"Bash\"},\"options\":[{\"optionId\":\"allow\"}]}"));
        assertEquals("Bash",projection.payload().path("toolName").asString());
    }

    @Test void anOversizedProjectionIsRejectedByTheBudget() {
        // Every field is bounded at 200 characters, but a character may cost more than one UTF-8 byte,
        // so a legal option set can still exceed the fixed 24 000-byte persistence budget.
        var options=new StringBuilder("[");
        for(int index=0;index<16;index++) {
            if(index>0)options.append(',');
            options.append("{\"kind\":\"").append("\u4e2d".repeat(200))
                .append("\",\"name\":\"").append("\u4e2d".repeat(200))
                .append("\",\"optionId\":\"").append("\u4e2d".repeat(200)).append("\"}");
        }
        options.append(']');
        var error=assertThrows(IllegalArgumentException.class,
            ()->CodeBuddyRequestProjection.project(frame("0","{\"sessionId\":\"s\",\"options\":"+options+"}")));
        assertEquals("Request projection budget exceeded",error.getMessage());
    }

    @Test void aMalformedIdIsRejected() {
        assertThrows(IllegalArgumentException.class,()->CodeBuddyRequestProjection.project(frame("true",REAL_PARAMS)),
            "a boolean is not a JSON-RPC id");
        assertThrows(IllegalArgumentException.class,()->CodeBuddyRequestProjection.project(frame("1.5",REAL_PARAMS)),
            "a fractional number is not a JSON-RPC id");
        assertThrows(IllegalArgumentException.class,()->CodeBuddyRequestProjection.project(
            JSON.readTree("{\"method\":\"session/request_permission\",\"params\":{\"options\":[{\"optionId\":\"allow\"}]}}")),
            "a missing id is not a request");
        assertThrows(IllegalArgumentException.class,()->CodeBuddyRequestProjection.project(frame("\""+"x".repeat(201)+"\"",REAL_PARAMS)),
            "an unbounded native id is rejected");
    }
}
