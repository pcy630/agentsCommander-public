package dev.agentsmaster.adapter_codebuddy;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

/** Pinned request projections: the exact bytes the ACP agent observed, nothing more. */
class CodeBuddyTurnPayloadTest {
    private static final JsonMapper JSON=JsonMapper.builder().build();

    @Test void promptFrameIsExactlyTheObservedShape() {
        // session/prompt { sessionId, prompt:[{type:"text",text}] } (acp-session-prompt.json request).
        assertEquals("{\"sessionId\":\"s\",\"prompt\":[{\"type\":\"text\",\"text\":\"hi\"}]}",
            JSON.writeValueAsString(CodeBuddyTurnPayload.promptParams("s","hi")));
    }
    @Test void sessionNewAndLoadCarryAnEmptyMcpServerList() {
        // session/new { cwd, mcpServers:[] } (acp-session-new.json request).
        assertEquals("{\"cwd\":\"/w\",\"mcpServers\":[]}",JSON.writeValueAsString(CodeBuddyTurnPayload.sessionNewParams("/w")));
        // session/load { sessionId, cwd, mcpServers:[] } (acp-session-load.json request).
        assertEquals("{\"sessionId\":\"s\",\"cwd\":\"/w\",\"mcpServers\":[]}",JSON.writeValueAsString(CodeBuddyTurnPayload.sessionLoadParams("s","/w")));
        assertTrue(CodeBuddyTurnPayload.sessionNewParams("/w").path("mcpServers").isArray());
        assertEquals(0,CodeBuddyTurnPayload.sessionNewParams("/w").path("mcpServers").size());
    }
    @Test void cancelIsSessionIdOnly() {
        // session/cancel { sessionId } (acp-cancel.json notification).
        assertEquals("{\"sessionId\":\"s\"}",JSON.writeValueAsString(CodeBuddyTurnPayload.cancelParams("s")));
    }
    @Test void setConfigOptionCarriesOnlyTheThreePinnedFields() {
        // session/set_config_option { sessionId, configId, value } (acp-set-config-mode-default.json request).
        assertEquals("{\"sessionId\":\"s\",\"configId\":\"mode\",\"value\":\"fullAccess\"}",
            JSON.writeValueAsString(CodeBuddyTurnPayload.setConfigOptionParams("s","mode","fullAccess")));
        assertEquals("{\"sessionId\":\"s\",\"configId\":\"model\",\"value\":\"hy3\"}",
            JSON.writeValueAsString(CodeBuddyTurnPayload.setConfigOptionParams("s","model","hy3")));
    }
    @Test void setConfigOptionRejectsBlankFrameBreakingOrUnboundedValues() {
        assertThrows(IllegalArgumentException.class,()->CodeBuddyTurnPayload.setConfigOptionParams("s","mode",""));
        assertThrows(IllegalArgumentException.class,()->CodeBuddyTurnPayload.setConfigOptionParams("s","mode",null));
        assertThrows(IllegalArgumentException.class,()->CodeBuddyTurnPayload.setConfigOptionParams("s","","fullAccess"));
        assertThrows(IllegalArgumentException.class,()->CodeBuddyTurnPayload.setConfigOptionParams("s",null,"fullAccess"));
        assertThrows(IllegalArgumentException.class,()->CodeBuddyTurnPayload.setConfigOptionParams(null,"mode","fullAccess"));
        assertThrows(IllegalArgumentException.class,()->CodeBuddyTurnPayload.setConfigOptionParams("s","mode","a\nb"));
        assertThrows(IllegalArgumentException.class,()->CodeBuddyTurnPayload.setConfigOptionParams("s","mode","a\rb"));
        assertThrows(IllegalArgumentException.class,()->CodeBuddyTurnPayload.setConfigOptionParams("s","mode","a\0b"));
        assertThrows(IllegalArgumentException.class,()->CodeBuddyTurnPayload.setConfigOptionParams("s","a\rb","fullAccess"));
        assertThrows(IllegalArgumentException.class,()->CodeBuddyTurnPayload.setConfigOptionParams("s","m".repeat(201),"fullAccess"));
        assertThrows(IllegalArgumentException.class,()->CodeBuddyTurnPayload.setConfigOptionParams("s","mode","v".repeat(201)));
    }
    @Test void blankOrNullInputsAreRejected() {
        assertThrows(IllegalArgumentException.class,()->CodeBuddyTurnPayload.sessionNewParams(" "));
        assertThrows(IllegalArgumentException.class,()->CodeBuddyTurnPayload.sessionNewParams(null));
        assertThrows(IllegalArgumentException.class,()->CodeBuddyTurnPayload.sessionLoadParams(null,"/w"));
        assertThrows(IllegalArgumentException.class,()->CodeBuddyTurnPayload.sessionLoadParams("s",""));
        assertThrows(IllegalArgumentException.class,()->CodeBuddyTurnPayload.sessionLoadParams("s",null));
        assertThrows(IllegalArgumentException.class,()->CodeBuddyTurnPayload.promptParams("s"," "));
        assertThrows(IllegalArgumentException.class,()->CodeBuddyTurnPayload.promptParams("s",null));
        assertThrows(IllegalArgumentException.class,()->CodeBuddyTurnPayload.promptParams("","hi"));
        assertThrows(IllegalArgumentException.class,()->CodeBuddyTurnPayload.cancelParams(""));
        assertThrows(IllegalArgumentException.class,()->CodeBuddyTurnPayload.cancelParams(null));
        assertThrows(IllegalArgumentException.class,()->CodeBuddyTurnPayload.validateProjected(null));
        assertThrows(IllegalArgumentException.class,()->CodeBuddyTurnPayload.validateProjected(" "));
    }
    @Test void sessionIdRejectsFrameBreakingControlCharacters() {
        assertThrows(IllegalArgumentException.class,()->CodeBuddyTurnPayload.cancelParams("a\nb"));
        assertThrows(IllegalArgumentException.class,()->CodeBuddyTurnPayload.cancelParams("a\rb"));
        assertThrows(IllegalArgumentException.class,()->CodeBuddyTurnPayload.cancelParams("a\0b"));
        assertThrows(IllegalArgumentException.class,()->CodeBuddyTurnPayload.sessionLoadParams("a\nb","/w"));
        assertThrows(IllegalArgumentException.class,()->CodeBuddyTurnPayload.promptParams("a\0b","hi"));
    }
    @Test void validateProjectedSendsNothingAndRejectsOnlyAboveTheFixedEightMiBLimit() {
        // A normal prompt is accepted and (like every projection) nothing is sent from this method.
        CodeBuddyTurnPayload.validateProjected("a normal prompt");
        var error=assertThrows(IllegalArgumentException.class,
            ()->CodeBuddyTurnPayload.validateProjected("x".repeat((int)CodeBuddyTurnPayload.MAX_FRAME_BYTES+1)));
        assertEquals("PAYLOAD_TOO_LARGE: projected native prompt frame exceeds the fixed 8MiB limit",error.getMessage());
    }
}
