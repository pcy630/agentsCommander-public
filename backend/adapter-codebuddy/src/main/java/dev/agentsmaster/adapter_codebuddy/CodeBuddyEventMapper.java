package dev.agentsmaster.adapter_codebuddy;

import dev.agentsmaster.adapter_api.RawAgentEvent;
import dev.agentsmaster.persistence.EventDraft;
import java.util.Optional;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Explicit public projection of {@code session/update} notifications and of the {@code session/prompt}
 * terminal. Reasoning, history replay, tool arguments, file paths, command strings and tool results are
 * excluded; only curated text, tool lifecycle activity and the turn's own terminal become events.
 */
public final class CodeBuddyEventMapper {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private static final int MAX_TEXT_CHARS=200;
    private static final String STDOUT="stdout";
    private final UUID session,task;
    public CodeBuddyEventMapper(UUID session,UUID task){this.session=session;this.task=task;}

    /**
     * The exact publication decision for one {@code session/update}, shared with the provider's
     * bounded ingress. It is deliberately version-, session- and state-independent because the
     * existing projection is: only the update payload decides whether there is a public event.
     * Non-update sources are never this method's business and answer {@code false}.
     */
    public boolean canPublishSessionUpdate(RawAgentEvent raw) {
        return raw.sourceType().equals("session/update")
            && publicUpdate(raw.payload().path("params").path("update")).isPresent();
    }

    /**
     * The exact public text chunk used by the provider's bounded queue-tail coalescing. It returns
     * empty for every non-update, non-public, history-marked, reasoning, tool, or non-text frame.
     * The message identity and stream are exactly the values {@link #map} will persist, including
     * the bounded native-id rule and the stable {@code internal:<task>} fallback.
     */
    public Optional<PublicText> publicText(RawAgentEvent raw) {
        if(!raw.sourceType().equals("session/update"))return Optional.empty();
        JsonNode update=raw.payload().path("params").path("update");
        Optional<PublicUpdate> decision=publicUpdate(update);
        if(decision.isEmpty()||!decision.get().type().equals("output.delta"))return Optional.empty();
        return Optional.of(new PublicText(effectiveMessageId(update,task),STDOUT,
            update.path("content").path("text").asString()));
    }

    /** One publishable text chunk with the identity and stream the mapper will persist. */
    public record PublicText(String messageId,String stream,String text) {}

    public Optional<EventDraft> map(RawAgentEvent raw,long currentVersion) {
        if(raw.sourceType().equals("session/prompt/result"))return promptResult(raw,currentVersion);
        if(!raw.sourceType().equals("session/update"))return Optional.empty();
        JsonNode update=raw.payload().path("params").path("update");
        Optional<PublicUpdate> decision=publicUpdate(update);
        if(decision.isEmpty())return Optional.empty();
        String type=decision.get().type();
        var payload=JSON.createObjectNode();
        if(type.equals("output.delta")) {
            JsonNode content=update.path("content");
            payload.put("text",content.path("text").asString()).put("stream",STDOUT);
            // A short non-blank native messageId is carried verbatim. Otherwise the chunk gets a
            // client-internal identity ("internal:"+task) that is stable for the whole turn, so the
            // turn's 250 chunks stay one message — the front end aggregates by
            // (session,task,runtime,epoch,messageId,stream) and no native id is ever invented.
            payload.put("messageId",effectiveMessageId(update,task));
        } else {
            ToolItem item=item(update);
            // publicUpdate() already required this identity; this is not a second policy.
            if(item==null)throw new IllegalStateException("Public tool projection lost its identity");
            String verb=update.path("sessionUpdate").asString("").equals("tool_call")?"started":"completed";
            payload.put("itemId",item.itemId()).put("kind",item.kind()).put("text",item.kind()+": "+verb);
        }
        return Optional.of(new EventDraft(UUID.randomUUID(),raw.runtimeId(),raw.epoch(),session,task,type,raw.occurredAt(),1,"adapter",payload));
    }

    /**
     * The one publishability switch. Only frames that this returns for may ever reach the mapper
     * queue; map() separately builds the public payload from the same decision.
     */
    private record PublicUpdate(String type) {}

    private static Optional<PublicUpdate> publicUpdate(JsonNode update) {
        // session/load replays the restored conversation with update._meta["codebuddy.ai"].mode=="history".
        // Whatever its update type, restored history is never new model output and is never published.
        if("history".equals(update.path("_meta").path("codebuddy.ai").path("mode").asString(null)))return Optional.empty();
        return switch(update.path("sessionUpdate").asString("")) {
            case "agent_message_chunk" -> update.path("content").path("text").isString()
                ? Optional.of(new PublicUpdate("output.delta")):Optional.empty();
            case "agent_thought_chunk" -> {
                // Reasoning is not public: the adapter reports REASONING_PUBLIC as UNSUPPORTED.
                yield Optional.empty();
            }
            case "tool_call" -> {
                JsonNode status=update.path("status");
                yield status.isString()&&"in_progress".equals(status.asString())&&item(update)!=null
                    ? Optional.of(new PublicUpdate("tool.activity")):Optional.empty();
            }
            case "tool_call_update" -> {
                JsonNode status=update.path("status");
                String value=status.isString()?status.asString():"";
                // The recorded incremental argument frames carry no status and yield nothing.
                yield (value.equals("completed")||value.equals("failed"))&&item(update)!=null
                    ? Optional.of(new PublicUpdate("tool.activity")):Optional.empty();
            }
            case "user_message_chunk" -> {
                // session/load history replay: it is not published as model output.
                yield Optional.empty();
            }
            default -> {
                // config_option_update, session_info_update, usage_update, available_commands_update and any other update are not published.
                yield Optional.empty();
            }
        };
    }

    /**
     * The turn's own terminal, published as a {@code task.state}. Only an outcome this client itself
     * raised — a {@code CLIENT_JSON_RPC} origin with the correlation frozen at admission and a bound
     * native session — is projected; CANCELLED, UNKNOWN and any other outcome belong to the runner's
     * reconciliation and are never laundered into a terminal state here. ACP has no native turn id, so
     * the only identity that may be echoed is the client-owned correlation.
     */
    private Optional<EventDraft> promptResult(RawAgentEvent raw,long currentVersion) {
        JsonNode payload=raw.payload();
        String origin=payload.path("origin").asString(null);
        String correlationId=payload.path("correlationId").asString(null);
        String nativeSession=raw.nativeSessionId();
        if(!"CLIENT_JSON_RPC".equals(origin)||correlationId==null||correlationId.isBlank()
            ||correlationId.length()>MAX_TEXT_CHARS||nativeSession==null||nativeSession.isBlank())return Optional.empty();
        String state=switch(payload.path("outcome").asString("")){case "SUCCEEDED"->"succeeded";case "FAILED"->"failed";default->null;};
        if(state==null)return Optional.empty();
        var body=JSON.createObjectNode().put("state",state).put("version",Math.incrementExact(currentVersion))
            .put("nativeThreadId",nativeSession).put("correlationId",correlationId);
        JsonNode reason=payload.path("nativeReason");
        if(reason.isString()&&!reason.asString().isBlank()&&reason.asString().length()<=MAX_TEXT_CHARS)
            body.put("detail",reason.asString());
        return Optional.of(new EventDraft(UUID.randomUUID(),raw.runtimeId(),raw.epoch(),session,task,"task.state",raw.occurredAt(),1,"adapter",body));
    }

    /**
     * The single bounded identity rule shared by mapping and ingress coalescing. A short non-blank
     * native id is carried verbatim; every other shape uses the stable per-turn internal identity.
     */
    private static String effectiveMessageId(JsonNode update,UUID task) {
        JsonNode messageId=update.path("messageId");
        String nativeId=messageId.isString()&&!messageId.asString().isBlank()&&messageId.asString().length()<=MAX_TEXT_CHARS
            ?messageId.asString():null;
        return nativeId!=null?nativeId:"internal:"+task;
    }

    /** Pinned tool identity: a bounded id plus a bounded kind, else nothing is projected. */
    private static ToolItem item(JsonNode update) {
        JsonNode id=update.path("toolCallId");
        if(!id.isString())return null;
        String itemId=id.asString();
        if(itemId.isBlank()||itemId.length()>MAX_TEXT_CHARS)return null;
        JsonNode meta=update.path("_meta").path("codebuddy.ai/toolName");
        String kind=meta.isString()?meta.asString():(update.path("title").isString()?update.path("title").asString():"tool");
        if(kind.isBlank()||kind.length()>MAX_TEXT_CHARS)return null;
        return new ToolItem(itemId,kind);
    }

    private record ToolItem(String itemId,String kind) {}
}
