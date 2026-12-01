package dev.agentsmaster.adapter_codex;

import dev.agentsmaster.adapter_api.RawAgentEvent;
import dev.agentsmaster.persistence.EventDraft;
import java.util.*;
import tools.jackson.databind.json.JsonMapper;

/** Explicit public projection. Reasoning, tool results, unknown notifications and raw errors are excluded. */
public final class CodexEventMapper {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private final UUID session,task;
    public CodexEventMapper(UUID session,UUID task){this.session=session;this.task=task;}
    public Optional<EventDraft> map(RawAgentEvent raw,long currentVersion) {
        var params=raw.payload().path("params");String type;var payload=JSON.createObjectNode();
        switch(raw.sourceType()) {
            case "item/started","item/completed" -> {
                var item=params.path("item");String kind=item.path("type").asString("");String id=item.path("id").asString("");
                if(kind.equals("agentMessage")) {
                    // Pinned lifecycle identity only: the completed item's native text body is never persisted.
                    if(id.isBlank()||id.length()>200)return Optional.empty();
                    type=raw.sourceType().equals("item/started")?"output.message.started":"output.message.completed";
                    payload.put("messageId",id).put("stream","stdout");
                    return Optional.of(new EventDraft(UUID.randomUUID(),raw.runtimeId(),raw.epoch(),session,task,type,raw.occurredAt(),1,"adapter",payload));
                }
                if(!Set.of("commandExecution","fileChange","mcpToolCall").contains(kind)||id.isBlank()||id.length()>200)return Optional.empty();
                // Lifecycle only: never publish command arguments, environment or tool result bodies.
                type="tool.activity";payload.put("itemId",id).put("kind",kind).put("text",kind+": "+(raw.sourceType().equals("item/started")?"started":"completed"));
            }
            case "item/agentMessage/delta" -> {
                if(!params.path("delta").isString())return Optional.empty();
                String text=params.path("delta").asString();
                type="output.delta";payload.put("text",text).put("stream","stdout");
                // Pinned AgentMessageDeltaNotification.params.itemId identifies the native message.
                var itemId=params.path("itemId");
                if(itemId.isString()&&!itemId.asString().isBlank()&&itemId.asString().length()<=200)payload.put("messageId",itemId.asString());
            }
            case "turn/completed" -> {
                String status=params.path("turn").path("status").asString("");
                String next=switch(status){case "completed"->"succeeded";case "failed"->"failed";default->null;};
                if(next==null)return Optional.empty();
                type="task.state";payload.put("state",next).put("version",Math.incrementExact(currentVersion)).put("nativeThreadId",raw.nativeSessionId()).put("nativeTurnId",raw.nativeTurnId());
            }
            default -> {return Optional.empty();}
        }
        return Optional.of(new EventDraft(UUID.randomUUID(),raw.runtimeId(),raw.epoch(),session,task,type,raw.occurredAt(),1,"adapter",payload));
    }
}
