package dev.agentsmaster.adapter_codebuddy;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Display/persistence subset of a native {@code session/request_permission} frame. The router answers a
 * request; this projection is what may be durably shown, so only bounded ids, the tool-call label and
 * the options the agent itself offered survive. Tool input, commands, file paths, descriptions and tool
 * results are never part of it, and no accept/decline meaning is invented for an option — the offered
 * order is preserved exactly and nothing is selected, injected or reordered.
 */
public final class CodeBuddyRequestProjection {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private static final int MAX_ID_CHARS=200;
    private static final int MAX_OPTION_CHARS=200;
    private static final int MAX_OPTIONS=16;
    private static final int MAX_PAYLOAD_BYTES=24000;
    private static final String UNSUPPORTED_REASON="Native permission request is unsupported";

    private CodeBuddyRequestProjection() {}
    public record Projection(String nativeId,String kind,JsonNode payload,boolean supported){}

    /**
     * Projects one raw {@code session/request_permission} JSON-RPC frame. Only an invalid native id, or
     * an id whose JSON encoding is unbounded, is refused outright; anything else that cannot be shown
     * safely is reported as an unsupported projection with a bounded reason instead of being guessed.
     */
    public static Projection project(JsonNode envelope) {
        JsonNode id=envelope.path("id");
        if(!(id.isString()||id.isIntegralNumber())||id.toString().length()>202)throw new IllegalArgumentException("Invalid request");
        String kind=envelope.path("method").asString("");
        JsonNode params=envelope.path("params");
        var payload=JSON.createObjectNode();
        boolean supported=false;
        if(params.isObject()) {
            String sessionId=bounded(params.path("sessionId"));
            if(sessionId!=null)payload.put("sessionId",sessionId);
            JsonNode toolCall=params.path("toolCall");
            String toolCallId=bounded(toolCall.path("toolCallId"));
            if(toolCallId!=null)payload.put("toolCallId",toolCallId);
            // The pinned tool name lives in the request's _meta; the title is the only documented fallback.
            String toolName=bounded(toolCall.path("_meta").path("codebuddy.ai/toolName"));
            if(toolName==null)toolName=bounded(toolCall.path("title"));
            if(toolName!=null)payload.put("toolName",toolName);
            var source=params.path("options");
            if(source.isArray()) {
                var options=JSON.createArrayNode();
                for(JsonNode option:source) {
                    if(options.size()>=MAX_OPTIONS)break;
                    String optionId=bounded(option.path("optionId"));
                    if(optionId==null)continue;
                    var safe=JSON.createObjectNode().put("optionId",optionId);
                    String name=bounded(option.path("name"));
                    if(name!=null)safe.put("name",name);
                    String optionKind=bounded(option.path("kind"));
                    if(optionKind!=null)safe.put("kind",optionKind);
                    options.add(safe);
                }
                if(!options.isEmpty()){payload.set("options",options);supported=true;}
            }
        }
        if(!supported)payload.put("reason",UNSUPPORTED_REASON);
        if(JSON.writeValueAsBytes(payload).length>MAX_PAYLOAD_BYTES)throw new IllegalArgumentException("Request projection budget exceeded");
        return new Projection(CodeBuddyAcpTransport.jsonId(id),kind,payload,supported);
    }

    /** A non-blank string no longer than the field bound, or null: an unbounded value is never carried. */
    private static String bounded(JsonNode node) {
        if(node==null||!node.isString())return null;
        String value=node.asString();
        return value.isBlank()||value.length()>MAX_OPTION_CHARS?null:value;
    }
}
