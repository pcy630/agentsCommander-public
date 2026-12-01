package dev.agentsmaster.adapter_codebuddy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import dev.agentsmaster.adapter_api.TurnCompletion;
import dev.agentsmaster.adapter_api.TurnIdentity;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

/** Turn terminal state is read from public synthetic session/prompt result examples. */
class CodeBuddyTurnOutcomeTest {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private static JsonNode fixture(String name) throws Exception {
        var path=Path.of("../../protocols/public/fixtures/codebuddy/"+name+".json");
        if(!Files.exists(path))path=Path.of("protocols/public/fixtures/codebuddy/"+name+".json");
        return JSON.readTree(Files.readString(path));
    }
    /** The JSON-RPC result object of the recorded session/prompt response (identified by its stopReason). */
    private static JsonNode resultOf(String name) throws Exception {
        for(JsonNode frame:fixture(name).path("frames")) {
            JsonNode result=frame.path("message").path("result");
            if(result.has("stopReason"))return result;
        }
        throw new IllegalStateException("no session/prompt result frame in "+name);
    }

    @Test void realTurnResultFramesClassifyToTheirTerminalState() throws Exception {
        assertEquals(new CodeBuddyTurnOutcome.Classified(CodeBuddyTurnOutcome.Outcome.SUCCEEDED,"succeeded",null),
            CodeBuddyTurnOutcome.classify(resultOf("acp-session-prompt")));
        assertEquals(new CodeBuddyTurnOutcome.Classified(CodeBuddyTurnOutcome.Outcome.CANCELLED,"cancelled",null),
            CodeBuddyTurnOutcome.classify(resultOf("acp-cancel")));
        assertEquals(new CodeBuddyTurnOutcome.Classified(CodeBuddyTurnOutcome.Outcome.PERMISSION_DENIED,"failed","permission_denied"),
            CodeBuddyTurnOutcome.classify(resultOf("acp-permission-reject")));
    }

    @Test void missingOrNonStringStopReasonIsUnknownNotTerminal() throws Exception {
        var unknown=new CodeBuddyTurnOutcome.Classified(CodeBuddyTurnOutcome.Outcome.UNKNOWN,null,null);
        assertEquals(unknown,CodeBuddyTurnOutcome.classify(JSON.createObjectNode()));
        assertEquals(unknown,CodeBuddyTurnOutcome.classify(JSON.createObjectNode().set("_meta",JSON.createObjectNode().put("codebuddy.ai/outcome","SUCCESS"))));
        assertEquals(unknown,CodeBuddyTurnOutcome.classify(JSON.createObjectNode().put("stopReason",7)));
        assertEquals(unknown,CodeBuddyTurnOutcome.classify(null));
        assertEquals(CodeBuddyTurnOutcome.Outcome.UNKNOWN,CodeBuddyTurnOutcome.classify(JSON.readTree("[1]")).outcome());
    }

    @Test void knownStopReasonsMapToFailedAndUndeclaredOnesAreNeverTerminal() throws Exception {
        for(String reason:List.of("max_tokens","max_turn_requests","refusal"))
            assertEquals(new CodeBuddyTurnOutcome.Classified(CodeBuddyTurnOutcome.Outcome.FAILED,"failed",reason),
                CodeBuddyTurnOutcome.classify(JSON.createObjectNode().put("stopReason",reason)));
        // A reason outside the declared StopReason set is unrecognised, so T06 requires it to reach
        // reconciliation rather than be laundered into a terminal failure. The bounded detail survives.
        var undeclared="boom-".repeat(100); // 500 chars, longer than the 200-char detail bound
        var classified=CodeBuddyTurnOutcome.classify(JSON.createObjectNode().put("stopReason",undeclared));
        assertEquals(CodeBuddyTurnOutcome.Outcome.UNKNOWN,classified.outcome());
        assertNull(classified.taskState());
        assertEquals(undeclared.substring(0,200),classified.detail());
        assertEquals(200,classified.detail().length());
    }

    @Test void promptResultsNormalizeIntoProtocolAgnosticTerminals() throws Exception {
        var identity=new TurnIdentity("7",TurnIdentity.Origin.CLIENT_JSON_RPC);
        assertEquals(new TurnCompletion(identity,TurnCompletion.Outcome.SUCCEEDED,null),
            CodeBuddyTurnOutcome.completion(identity,resultOf("acp-session-prompt")));
        assertEquals(TurnCompletion.Outcome.CANCELLED,
            CodeBuddyTurnOutcome.completion(identity,resultOf("acp-cancel")).outcome());
        assertEquals(new TurnCompletion(identity,TurnCompletion.Outcome.FAILED,"permission_denied"),
            CodeBuddyTurnOutcome.completion(identity,resultOf("acp-permission-reject")));
        // No result at all (EOF / closed transport) is reconciliation, never a success and never a resend.
        assertEquals(new TurnCompletion(identity,TurnCompletion.Outcome.UNKNOWN,"no_prompt_result"),
            CodeBuddyTurnOutcome.completion(identity,null));
        assertEquals(new TurnCompletion(identity,TurnCompletion.Outcome.UNKNOWN,"runtime_closed"),
            CodeBuddyTurnOutcome.unavailable(identity,"runtime_closed"));
    }
}
