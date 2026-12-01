package dev.agentsmaster.adapter_codebuddy;

import java.util.Objects;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Exact pinned ACP request projections: {@code session/new}, {@code session/load}, {@code session/prompt}
 * and {@code session/cancel}. Only the observed fields are emitted — a fixed empty {@code mcpServers}
 * list and one frozen {@code text} prompt item; no host path, tool or credential ever reaches a frame.
 */
public final class CodeBuddyTurnPayload {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    static final long MAX_FRAME_BYTES=8L*1024*1024;
    private static final int MAX_ID_CHARS=200;
    private static final String MAX_REQUEST_ID="9000000000000000000";

    private CodeBuddyTurnPayload() {}

    /** {@code session/new} params: {@code { cwd, mcpServers: [] }} (acp-session-new.json request). */
    public static ObjectNode sessionNewParams(String cwd) {
        requireText(cwd,"cwd");
        return JSON.createObjectNode().put("cwd",cwd).set("mcpServers",JSON.createArrayNode());
    }

    /** {@code session/load} params: {@code { sessionId, cwd, mcpServers: [] }} (acp-session-load.json request). */
    public static ObjectNode sessionLoadParams(String sessionId,String cwd) {
        requireSessionId(sessionId);
        requireText(cwd,"cwd");
        return JSON.createObjectNode().put("sessionId",sessionId).put("cwd",cwd).set("mcpServers",JSON.createArrayNode());
    }

    /** {@code session/prompt} params: {@code { sessionId, prompt: [{ type:"text", text }] }} (acp-session-prompt.json request). */
    public static ObjectNode promptParams(String sessionId,String promptText) {
        requireSessionId(sessionId);
        requireText(promptText,"promptText");
        ArrayNode prompt=JSON.createArrayNode().add(JSON.createObjectNode().put("type","text").put("text",promptText));
        return JSON.createObjectNode().put("sessionId",sessionId).set("prompt",prompt);
    }

    /** {@code session/cancel} params: {@code { sessionId }} (acp-cancel.json notification). */
    public static ObjectNode cancelParams(String sessionId) {
        requireSessionId(sessionId);
        return JSON.createObjectNode().put("sessionId",sessionId);
    }

    /** {@code session/set_config_option} params: {@code { sessionId, configId, value }} (acp-set-config-mode-*.json). */
    public static ObjectNode setConfigOptionParams(String sessionId,String configId,String value) {
        requireSessionId(sessionId);
        requireControlValue(configId,"configId");
        requireControlValue(value,"value");
        return JSON.createObjectNode().put("sessionId",sessionId).put("configId",configId).put("value",value);
    }

    /**
     * Native-free upper bound of the whole JSON-RPC prompt envelope before sending. Uses the same builder
     * as {@link #promptParams} with the longest accepted session id and a 19-digit request id, then
     * measures the UTF-8 JSON bytes (quoting and control escapes included). No frame is sent.
     */
    public static void validateProjected(String promptText) {
        requireText(promptText,"promptText");
        ObjectNode params=promptParams("s".repeat(MAX_ID_CHARS),promptText);
        ObjectNode envelope=JSON.createObjectNode()
            .put("jsonrpc","2.0")
            .put("id",Long.parseLong(MAX_REQUEST_ID))
            .put("method","session/prompt")
            .set("params",params);
        byte[] bytes=JSON.writeValueAsBytes(envelope);
        if(bytes.length>MAX_FRAME_BYTES)
            throw new IllegalArgumentException("PAYLOAD_TOO_LARGE: projected native prompt frame exceeds the fixed 8MiB limit");
    }

    private static void requireText(String value,String name) {
        if(value==null||value.isBlank())throw new IllegalArgumentException(name+" must not be blank");
    }

    private static void requireSessionId(String sessionId) {
        requireText(sessionId,"sessionId");
        if(sessionId.indexOf('\n')>=0||sessionId.indexOf('\r')>=0||sessionId.indexOf('\0')>=0)
            throw new IllegalArgumentException("sessionId must not contain CR, LF or NUL");
    }

    /** A bounded control value: non-blank, no frame-breaking control character, at most the id bound. */
    private static void requireControlValue(String value,String name) {
        requireText(value,name);
        if(value.length()>MAX_ID_CHARS)throw new IllegalArgumentException(name+" must not exceed "+MAX_ID_CHARS+" characters");
        if(value.indexOf('\n')>=0||value.indexOf('\r')>=0||value.indexOf('\0')>=0)
            throw new IllegalArgumentException(name+" must not contain CR, LF or NUL");
    }
}
