package dev.agentsmaster.adapter_codex;

import dev.agentsmaster.adapter_api.ExecutionPolicyMappings;
import dev.agentsmaster.adapter_api.TextAttachment;
import dev.agentsmaster.adapter_api.TurnInput;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Exact pinned {@code turn/start} projection: the prompt plus one text item per owned UTF-8
 * attachment. The frozen UserInput {@code text} variant is the only shape used; no file variant is
 * forged and no host path or storage key ever reaches the frame.
 */
public final class CodexTurnPayload {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    static final long MAX_FRAME_BYTES = 8L * 1024 * 1024;
    private static final int MAX_THREAD_ID_CHARS = 200;
    private static final int MAX_MODEL_CHARS = 200;
    private static final String MAX_REQUEST_ID = "9000000000000000000";

    private CodexTurnPayload() {}

    /** The parameters of a single {@code turn/start} request carrying the prompt and attachments. */
    public static ObjectNode params(TurnInput input) {
        Objects.requireNonNull(input, "input");
        ObjectNode params = buildParams(input.nativeSessionId(), input.text(), input.attachments());
        // The turn explicitly re-applies the frozen model and the frozen SandboxPolicy object; a legacy
        // turn (nulls) sends neither and keeps relying on the thread's settings exactly as before.
        if (input.model() != null) params.put("model", input.model());
        if (input.sandboxPolicy() != null) params.set("sandboxPolicy", input.sandboxPolicy());
        return params;
    }

    /**
     * Native-free upper bound of the whole JSON envelope before sending. Uses the same builder as
     * {@link #params} with the longest accepted thread id, a 19-digit request id, the longest accepted
     * model id and a frozen sandbox policy object, then measures the UTF-8 JSON bytes (quoting,
     * backslashes and control escapes included). No request is sent.
     */
    public static void validateProjected(String prompt, List<TextAttachment> attachments) {
        Objects.requireNonNull(prompt, "prompt");
        ObjectNode projected = buildParams("t".repeat(MAX_THREAD_ID_CHARS), prompt,
            attachments == null ? List.of() : attachments);
        projected.put("model", "m".repeat(MAX_MODEL_CHARS));
        projected.set("sandboxPolicy", ExecutionPolicyMappings.codexTurnSandboxPolicyBound());
        ObjectNode envelope = JSON.createObjectNode()
            .put("id", Long.parseLong(MAX_REQUEST_ID))
            .put("method", "turn/start")
            .set("params", projected);
        byte[] bytes = JSON.writeValueAsBytes(envelope);
        if (bytes.length > MAX_FRAME_BYTES)
            throw new IllegalArgumentException("PAYLOAD_TOO_LARGE: projected native turn frame exceeds the fixed 8MiB limit");
    }

    private static ObjectNode buildParams(String nativeSessionId, String prompt, List<TextAttachment> attachments) {
        Objects.requireNonNull(nativeSessionId, "nativeSessionId");
        ObjectNode params = JSON.createObjectNode().put("threadId", nativeSessionId);
        ArrayNode input = params.putArray("input");
        input.add(textItem(prompt));
        for (TextAttachment attachment : attachments) {
            requireSafeName(attachment.displayName());
            input.add(textItem(attachmentBody(attachment)));
        }
        return params;
    }

    private static ObjectNode textItem(String text) {
        return JSON.createObjectNode().put("type", "text").put("text", text)
            .set("text_elements", JSON.createArrayNode());
    }

    private static String attachmentBody(TextAttachment attachment) {
        int utf8Bytes = attachment.utf8Text().getBytes(StandardCharsets.UTF_8).length;
        return "Attached UTF-8 text file\n"
            + "Name: " + attachment.displayName() + "\n"
            + "Artifact-ID: " + attachment.artifactId() + "\n"
            + "SHA-256: " + attachment.sha256() + "\n"
            + "UTF-8-Bytes: " + utf8Bytes + "\n"
            + "Content-BEGIN\n"
            + attachment.utf8Text() + "\n"
            + "Content-END";
    }

    private static void requireSafeName(String displayName) {
        if (displayName == null || displayName.indexOf('\n') >= 0 || displayName.indexOf('\r') >= 0
            || displayName.indexOf('\0') >= 0)
            throw new IllegalArgumentException("Attachment displayName must not contain CR, LF or NUL");
    }
}
