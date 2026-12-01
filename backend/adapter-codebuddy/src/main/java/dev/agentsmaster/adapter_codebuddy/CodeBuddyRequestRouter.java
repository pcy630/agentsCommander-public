package dev.agentsmaster.adapter_codebuddy;

import java.io.OutputStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * ACP method router on top of the transport. Permission requests become typed entries that must be
 * answered with an option the agent actually offered; everything else is forwarded untouched.
 *
 * <p>A permission request's public {@code requestId} is the JSON encoding of the agent's own JSON-RPC
 * id — the number {@code 0} encodes as {@code 0} and the string {@code "0"} as {@code "0"} — so a
 * persisted id is a legal JSON value that keeps the two apart, and never a router-private key.</p>
 *
 * <p>A {@code session/prompt} is a {@link CodeBuddyAcpTransport.ResponseLifetime#TURN} request: its
 * result is the turn's terminal and is not subject to the control deadline.</p>
 */
public final class CodeBuddyRequestRouter implements AutoCloseable {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private final Consumer<JsonNode> notificationSink;
    private final Consumer<JsonNode> permissionSink;
    private final CodeBuddyAcpTransport transport;
    private final Map<String,Pending> permissions=Collections.synchronizedMap(new LinkedHashMap<>());
    private record Pending(JsonNode nativeId,PermissionRequest request) {}
    /** One option the agent offered, exactly as offered: its id, label and category, nothing mapped. */
    public record PermissionOption(String optionId,String name,String kind) {}
    /**
     * {@code requestId} is the JSON encoding of the native JSON-RPC id, ready to be persisted. The
     * offered {@code options} are carried whole so a decider can see what the agent actually named.
     */
    public record PermissionRequest(String requestId,String sessionId,String toolName,List<PermissionOption> options) {
        /** Convenience view over the offered option ids; keeps the pre-T07 callers source compatible. */
        public List<String> optionIds(){return options.stream().map(PermissionOption::optionId).toList();}
    }

    public CodeBuddyRequestRouter(OutputStream stdout,Consumer<JsonNode> notificationSink,Duration timeout) {
        this(stdout,notificationSink,ignored->{},timeout);
    }
    public CodeBuddyRequestRouter(OutputStream stdout,Consumer<JsonNode> notificationSink,Consumer<JsonNode> permissionSink,Duration timeout) {
        this.notificationSink=notificationSink;
        this.permissionSink=permissionSink;
        this.transport=new CodeBuddyAcpTransport(stdout,this::dispatch,timeout);
    }

    public CompletableFuture<JsonNode> initialize(String clientName,String clientVersion) {
        var capabilities=JSON.createObjectNode().set("fs",JSON.createObjectNode().put("readTextFile",false).put("writeTextFile",false)).put("terminal",false);
        var params=JSON.createObjectNode().put("protocolVersion",1)
            .set("clientInfo",JSON.createObjectNode().put("name",clientName).put("version",clientVersion))
            .set("clientCapabilities",capabilities);
        return transport.request("initialize",params).thenCompose(result->{
            JsonNode version=result.path("protocolVersion");
            if(!version.isIntegralNumber()||version.intValue()!=1)return CompletableFuture.<JsonNode>failedFuture(new IllegalStateException("Unsupported ACP protocol version"));
            return CompletableFuture.completedFuture(result);
        });
    }
    public CompletableFuture<JsonNode> sessionNew(String cwd) {
        return transport.request("session/new",CodeBuddyTurnPayload.sessionNewParams(cwd));
    }
    public CompletableFuture<JsonNode> sessionLoad(String sessionId,String cwd) {
        return transport.request("session/load",CodeBuddyTurnPayload.sessionLoadParams(sessionId,cwd));
    }
    /** The turn's admission, under its own lifetime: the result is the turn terminal, not a control reply. */
    public CodeBuddyAcpTransport.AcpRequest promptTurn(String sessionId,String promptText) {
        return transport.beginRequest("session/prompt",CodeBuddyTurnPayload.promptParams(sessionId,promptText),
            CodeBuddyAcpTransport.ResponseLifetime.TURN);
    }
    public CompletableFuture<JsonNode> prompt(String sessionId,String promptText) {
        return promptTurn(sessionId,promptText).result().toCompletableFuture();
    }
    public CompletableFuture<Void> cancel(String sessionId) {
        return transport.notify("session/cancel",CodeBuddyTurnPayload.cancelParams(sessionId));
    }
    /**
     * Applies one frozen config value to the live session ({@code session/set_config_option}). This is a
     * control request: it keeps the same short control deadline as the rest of session setup, and its
     * result carries the refreshed {@code configOptions} the caller re-reads as the observed value.
     */
    public CompletableFuture<JsonNode> setConfigOption(String sessionId,String configId,String value) {
        return transport.request("session/set_config_option",CodeBuddyTurnPayload.setConfigOptionParams(sessionId,configId,value));
    }
    public List<PermissionRequest> permissionRequests() {
        synchronized(permissions){return permissions.values().stream().map(Pending::request).toList();}
    }
    /** Answers with an offered option only; the native request id is consumed on successful admission. */
    public CompletableFuture<Void> replyPermission(String requestId,String optionId) {
        var pending=admitted(requestId);
        if(optionId==null||!pending.request().optionIds().contains(optionId))throw new IllegalArgumentException("Option was not offered by this request");
        return reply(requestId,pending,JSON.createObjectNode().set("outcome",JSON.createObjectNode().put("outcome","selected").put("optionId",optionId)));
    }
    /**
     * ACP requires every pending permission request to be answered with the {@code cancelled} outcome
     * once the turn is cancelled; a client that leaves one pending wedges the agent's turn.
     */
    public CompletableFuture<Void> replyPermissionCancelled(String requestId) {
        var pending=permitted(requestId);
        if(pending==null)return CompletableFuture.completedFuture(null);
        return reply(requestId,pending,JSON.createObjectNode().set("outcome",JSON.createObjectNode().put("outcome","cancelled")));
    }
    public void receive(String line){transport.receive(line);}
    @Override public void close(){transport.close();}

    private Pending admitted(String requestId) {
        var pending=permitted(requestId);
        if(pending==null)throw new IllegalArgumentException("Unknown or consumed permission request");
        return pending;
    }
    private Pending permitted(String requestId) {
        if(requestId==null||requestId.isBlank())throw new IllegalArgumentException("Unknown or consumed permission request");
        return permissions.get(requestId);
    }
    private CompletableFuture<Void> reply(String requestId,Pending pending,JsonNode outcome) {
        var admitted=transport.reply(pending.nativeId(),outcome);
        permissions.remove(requestId,pending);return admitted;
    }

    private void dispatch(JsonNode message) {
        if(message.has("id")&&"session/request_permission".equals(message.path("method").asString())) {
            JsonNode id=message.get("id");String requestId=CodeBuddyAcpTransport.jsonId(id);JsonNode params=message.path("params");
            var options=new ArrayList<PermissionOption>();
            // Every option the agent really offered is carried whole and in order; an option without a
            // usable id is not an offer and is skipped. No option name or kind is ever synthesised.
            for(JsonNode option:params.path("options")) {
                JsonNode optionId=option.path("optionId");
                if(!optionId.isString()||optionId.asString().isEmpty())continue;
                var name=option.path("name");
                var kind=option.path("kind");
                options.add(new PermissionOption(optionId.asString(),
                    name.isString()?name.asString():null,kind.isString()?kind.asString():null));
            }
            var request=new PermissionRequest(requestId,params.path("sessionId").isString()?params.path("sessionId").asString():null,toolName(params),List.copyOf(options));
            permissions.put(requestId,new Pending(id,request));permissionSink.accept(message);return;
        }
        notificationSink.accept(message);
    }
    private static String toolName(JsonNode params) {
        JsonNode call=params.path("toolCall");
        JsonNode name=call.path("_meta").path("codebuddy.ai/toolName");
        if(name.isString())return name.asString();
        return call.path("title").isString()?call.path("title").asString():null;
    }
}
