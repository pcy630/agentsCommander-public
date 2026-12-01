package dev.agentsmaster.adapter_codebuddy;

import dev.agentsmaster.adapter_api.TurnCompletion;
import dev.agentsmaster.adapter_api.TurnIdentity;
import tools.jackson.databind.JsonNode;

/**
 * Classification of a {@code session/prompt} JSON-RPC {@code result} into a terminal turn state. The
 * {@code stopReason} is the primary judgement and {@code _meta["codebuddy.ai/outcome"]} the refinement;
 * a missing or non-string stop reason is UNKNOWN and never becomes a fabricated terminal state.
 *
 * <p>Only the five reasons the pinned ACP schema declares are known. A reason outside that closed set
 * is an <em>unrecognised</em> reason, so it is UNKNOWN and belongs to reconciliation instead of being
 * laundered into a failure; the same holds for a turn whose response never arrived because the
 * transport ended.</p>
 */
public final class CodeBuddyTurnOutcome {
    private static final int MAX_DETAIL_CHARS=200;

    private CodeBuddyTurnOutcome() {}

    public enum Outcome { SUCCEEDED, CANCELLED, PERMISSION_DENIED, FAILED, UNKNOWN }

    /** {@code taskState} matches the persisted TaskState names; {@code detail} is a bounded, non-native tag. */
    public record Classified(Outcome outcome,String taskState,String detail) {}

    /** Known stop reasons are exactly the ACP 1.4 {@code StopReason} values; nothing else is invented. */
    public static Classified classify(JsonNode promptResult) {
        if(promptResult==null||!promptResult.isObject())return new Classified(Outcome.UNKNOWN,null,null);
        JsonNode stopReason=promptResult.path("stopReason");
        if(!stopReason.isString())return new Classified(Outcome.UNKNOWN,null,null);
        return switch(stopReason.asString()) {
            case "end_turn" -> new Classified(Outcome.SUCCEEDED,"succeeded",null);
            // A denied approval returns stopReason=cancelled with _meta outcome PERMISSION_DENIED (acp-permission-reject.json).
            case "cancelled" -> permissionDenied(promptResult)
                ? new Classified(Outcome.PERMISSION_DENIED,"failed","permission_denied")
                : new Classified(Outcome.CANCELLED,"cancelled",null);
            case "max_tokens","max_turn_requests","refusal" -> new Classified(Outcome.FAILED,"failed",stopReason.asString());
            // A reason outside the declared set is unrecognised, never a made-up terminal.
            default -> new Classified(Outcome.UNKNOWN,null,truncate(stopReason.asString()));
        };
    }

    /**
     * Normalizes one ACP prompt outcome into the protocol-agnostic terminal. The correlation is the one
     * frozen at admission, so a terminal can never be attributed to a turn that was never admitted.
     */
    public static TurnCompletion completion(TurnIdentity identity,JsonNode promptResult) {
        if(promptResult==null||!promptResult.isObject())return unavailable(identity,"no_prompt_result");
        var classified=classify(promptResult);
        return new TurnCompletion(identity,switch(classified.outcome()) {
            case SUCCEEDED -> TurnCompletion.Outcome.SUCCEEDED;
            case CANCELLED -> TurnCompletion.Outcome.CANCELLED;
            case PERMISSION_DENIED,FAILED -> TurnCompletion.Outcome.FAILED;
            case UNKNOWN -> TurnCompletion.Outcome.UNKNOWN;
        },classified.detail());
    }

    /** A turn whose response can no longer arrive (EOF, closed transport) belongs to reconciliation. */
    public static TurnCompletion unavailable(TurnIdentity identity,String reason) {
        return new TurnCompletion(identity,TurnCompletion.Outcome.UNKNOWN,reason);
    }

    private static boolean permissionDenied(JsonNode promptResult) {
        JsonNode outcome=promptResult.path("_meta").path("codebuddy.ai/outcome");
        return outcome.isString()&&outcome.asString().equals("PERMISSION_DENIED");
    }

    private static String truncate(String value) {
        return value.length()>MAX_DETAIL_CHARS?value.substring(0,MAX_DETAIL_CHARS):value;
    }
}
