package dev.agentsmaster.adapter_dsh;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Newline-delimited JSON-RPC over the child's pipes: the pinned ACP transport, and nothing else.
 *
 * <p>Three decisions are visible here:
 *
 * <ul>
 *   <li><b>Ids keep their JSON type.</b> The client assigns integral ids, but a server request may arrive
 *       with any id the agent chose, and the answer goes back with that exact node. Turning {@code 0} into
 *       {@code "0"} would answer a request nobody asked.</li>
 *   <li><b>A write is synchronous.</b> {@code submit} reports "the frame was written" only after the write
 *       returned, so a failed write is an unknown delivery rather than a turn the agent never saw.</li>
 *   <li><b>Nothing is retried.</b> A failed response leaves its caller to decide; this class has no queue
 *       of unacknowledged frames to replay.</li>
 * </ul>
 */
final class DshTransport {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int MAX_FRAME_CHARS = 4_000_000;

    private final OutputStream stdin;
    private final Consumer<JsonNode> inbound;
    private final AtomicLong sequence = new AtomicLong();
    private final Map<Long, CompletableFuture<JsonNode>> pending = new ConcurrentHashMap<>();
    private volatile boolean closed;

    /**
     * One writer thread with a small bounded queue.
     *
     * <p>A queue (rather than a zero-capacity hand-off) is what makes a write-completion callback safe to
     * re-enter: the next control frame is enqueued and the same thread picks it up after the current write
     * returns, so a fast peer answering inside the write itself never turns into a spurious "writer busy".
     * The bound keeps a stuck pipe from accumulating work that would run, late, after the process is gone.
     */
    private final java.util.concurrent.ExecutorService writer =
        new java.util.concurrent.ThreadPoolExecutor(1, 1, 30, java.util.concurrent.TimeUnit.SECONDS,
            new java.util.concurrent.ArrayBlockingQueue<>(16), runnable -> {
                Thread thread = new Thread(runnable, "dsh-acp-writer");
                thread.setDaemon(true);
                return thread;
            }, new java.util.concurrent.ThreadPoolExecutor.AbortPolicy());

    /** Frames accepted but not yet written; a close finalises them instead of waiting for the pipe. */
    private final java.util.Set<CompletableFuture<Void>> unwritten = ConcurrentHashMap.newKeySet();

    DshTransport(OutputStream stdin, Consumer<JsonNode> inbound) {
        if (stdin == null) throw new IllegalArgumentException("stdin is required");
        if (inbound == null) throw new IllegalArgumentException("inbound is required");
        this.stdin = stdin;
        this.inbound = inbound;
    }

    /**
     * Sends one request and reports its write and its response as two separate facts.
     *
     * <p>They are separate on purpose. A long-running turn's response arrives much later than its write,
     * and a caller that reported delivery only when the response came would be describing a turn the agent
     * may already be running. The write future completes as soon as the frame reached the pipe; the
     * response future completes whenever the agent answers.
     *
     * <p>A write that throws proves nothing about how many bytes left this process: the failure is reported
     * as a failed write, never as a completed one, and the caller must treat the delivery as unknown rather
     * than written.
     */
    Pending beginRequest(String method, JsonNode params) {
        return beginRequest(method, params, null);
    }

    /** As {@link #beginRequest(String, JsonNode)} but the frame may be withdrawn before the writer starts. */
    Pending beginRequest(String method, JsonNode params, StillWanted guard) {
        long id = sequence.incrementAndGet();
        CompletableFuture<JsonNode> response = new CompletableFuture<>();
        CompletableFuture<Void> written = new CompletableFuture<>();
        pending.put(id, response);
        submitWrite(request(id, method, params), guard).whenComplete((ignored, failure) -> {
            if (failure == null) {
                written.complete(null);
                return;
            }
            pending.remove(id);
            response.completeExceptionally(failure);
            written.completeExceptionally(failure);
        });
        return new Pending(written, response, id);
    }

    /** Sends one request and completes when its own response arrives. */
    CompletableFuture<JsonNode> request(String method, JsonNode params) {
        return beginRequest(method, params).response();
    }

    /** One request's two independent facts: the frame was written, and the answer came back. */
    record Pending(CompletableFuture<Void> written, CompletableFuture<JsonNode> response, long id) {}

    /**
     * A write that may still be withdrawn before the writer starts it.
     *
     * <p>It is checked by the writer when the queued frame is claimed, i.e. at the logical writer claim point.
     * That claim is not an OS first-byte guarantee, and it is not a process-stop proof: a cancel switching its
     * own state does not hold the same lock. After the claim the write runs unlocked, so the frame's outcome is
     * whatever the OS write reports, and a frame already claimed is never reclassified as withdrawn.
     */
    @FunctionalInterface
    interface StillWanted { boolean stillWanted(); }

    /** Sends one notification without blocking the caller; the protocol answers nothing. */
    CompletableFuture<Void> notify(String method, JsonNode params) {
        ObjectNode frame = JSON.createObjectNode().put("jsonrpc", "2.0").put("method", method);
        if (params != null) frame.set("params", params);
        return submitWrite(frame);
    }

    /** Answers one server request with the outcome the profile encoded, without blocking the caller. */
    CompletableFuture<Void> reply(JsonNode id, JsonNode result) {
        return reply(id, result, null);
    }

    /** As {@link #reply(JsonNode, JsonNode)} but the answer may be withdrawn before the writer starts. */
    CompletableFuture<Void> reply(JsonNode id, JsonNode result, StillWanted guard) {
        ObjectNode frame = JSON.createObjectNode().put("jsonrpc", "2.0").set("id", id.deepCopy());
        frame.set("result", result);
        return submitWrite(frame, guard);
    }

    /** Answers one server request with a JSON-RPC error, so the agent stops waiting for it. */
    CompletableFuture<Void> replyError(JsonNode id, int code, String message) {
        return replyError(id, code, message, null);
    }

    /** A permission refusal must not outlive the request instance that was claimed. */
    CompletableFuture<Void> replyError(JsonNode id, int code, String message, StillWanted guard) {
        ObjectNode frame = JSON.createObjectNode().put("jsonrpc", "2.0").set("id", id.deepCopy());
        frame.set("error", JSON.createObjectNode().put("code", code).put("message", message));
        return submitWrite(frame, guard);
    }

    /**
     * Queues one frame on the connection's writer and returns immediately.
     *
     * <p>A closed transport or a busy writer fails the returned stage instead of throwing at the call site:
     * the caller decides whether that is an unknown delivery, and never blocks inside a run gate.
     */
    private CompletableFuture<Void> submitWrite(JsonNode frame) { return submitWrite(frame, null); }

    /**
     * The public failure of a write: a reviewed category keeps its meaning, anything else becomes a fixed one.
     *
     * <p>The returned exception never carries the original instance, its message, its cause or its suppressed
     * exceptions. {@code DshProtocolException} is not in this path (it is a response, not a write failure), and
     * {@link StaleFrameException} is created here so it needs no forwarding.
     */
    static RuntimeException safeWriteFailure(RuntimeException failed) {
        if (failed instanceof StaleFrameException stale) return stale;
        if (failed instanceof LocalIoFailure safe) return safe;
        return new IllegalStateException("ACP frame write failed: local_write_failed");
    }

    private CompletableFuture<Void> submitWrite(JsonNode frame, StillWanted guard) {
        CompletableFuture<Void> written = new CompletableFuture<>();
        if (closed) {
            written.completeExceptionally(new IllegalStateException("ACP transport is closed"));
            return written;
        }
        try {
            unwritten.add(written);
            writer.execute(() -> {
                try {
                    // The one linearization point: either the frame is still wanted and is written, or it is
                    // withdrawn before any byte leaves this process.
                    if (guard != null && !guard.stillWanted()) {
                        written.completeExceptionally(new StaleFrameException(
                            "the frame was withdrawn before it was written"));
                        return;
                    }
                    write(frame);
                    written.complete(null);
                } catch (RuntimeException failed) {
                    // A write failure that is not one of the known safe kinds is rebuilt, not forwarded: the object
                    // graph of an arbitrary exception can carry the frame it failed on, and a stage that logs or
                    // rethrows it would publish the prompt. Only the category survives.
                    written.completeExceptionally(safeWriteFailure(failed));
                } finally {
                    unwritten.remove(written);
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException busy) {
            unwritten.remove(written);
            written.completeExceptionally(new IllegalStateException(
                "ACP writer queue is full: a frame has not drained", busy));
        }
        return written;
    }

    /** A queued frame whose turn ended before it was written: nothing was sent. */
    static final class StaleFrameException extends RuntimeException {
        StaleFrameException(String message) { super(message); }
    }

    /** Feeds one stdout line; a malformed frame is dropped rather than reinterpreted. */
    void receive(String line) {
        if (closed || line == null || line.isBlank()) return;
        if (line.length() > MAX_FRAME_CHARS) return;
        JsonNode frame;
        try {
            frame = JSON.readTree(line);
        } catch (RuntimeException malformed) {
            return;
        }
        if (frame == null || !frame.isObject()) return;
        if (frame.has("method") && frame.has("id")) {
            inbound.accept(frame);
            return;
        }
        JsonNode idNode = frame.get("id");
        if (idNode != null && idNode.isIntegralNumber()) {
            CompletableFuture<JsonNode> waiting = pending.remove(idNode.asLong());
            if (waiting == null) return;
            JsonNode error = frame.get("error");
            if (error != null && error.isObject())
                waiting.completeExceptionally(new DshProtocolException(
                    error.path("code").asInt(-32603), error.path("message").asString("")));
            else
                waiting.complete(frame.path("result"));
            return;
        }
        if (frame.has("method")) inbound.accept(frame);
    }

    /** Ends the transport: later writes and reads are ignored, and every waiting request fails. */
    void close() {
        closed = true;
        // Queued frames are finalised here, not after the pipe drains: a caller waiting on a write that will
        // never be attempted must learn its outcome now, and no frame may be written after this point.
        writer.shutdownNow();
        for (CompletableFuture<Void> queued : unwritten)
            queued.completeExceptionally(new IllegalStateException(
                "ACP transport closed before the frame was written"));
        unwritten.clear();
        pending.forEach((id, future) -> future.completeExceptionally(
            new IllegalStateException("ACP transport closed before the response arrived")));
        pending.clear();
    }

    private ObjectNode request(long id, String method, JsonNode params) {
        ObjectNode frame = JSON.createObjectNode().put("jsonrpc", "2.0").put("id", id).put("method", method);
        if (params != null) frame.set("params", params);
        return frame;
    }

    private synchronized void write(JsonNode frame) {
        if (closed) throw new IllegalStateException("ACP transport is closed");
        byte[] bytes = (JSON.writeValueAsString(frame) + "\n").getBytes(StandardCharsets.UTF_8);
        try {
            stdin.write(bytes);
            stdin.flush();
        } catch (IOException failed) {
            // The message of a local pipe failure can quote the frame — the user's prompt or a token — so only a
            // stable class is published, and the original is not attached as a cause. The outcome stays UNKNOWN:
            // bytes may already be in the pipe, which is why this is never turned into a protocol error.
            String kind = failed.getClass().getSimpleName();
            // Only reviewed Java IO kinds are named; any other throwable in this path is just an IO failure.
            String className = failed.getClass().getName();
            String safeKind = switch (className) {
                case "java.io.IOException" -> "IOException";
                case "java.io.UncheckedIOException" -> "UncheckedIOException";
                case "java.io.InterruptedIOException" -> "InterruptedIOException";
                default -> "IOException";
            };
            throw new LocalIoFailure("ACP frame was not written: local_io_error:" + safeKind);
        }
    }

    /**
     * A local pipe failure with a reviewed, already-safe message.
     *
     * <p>It exists so the write boundary can pass a safe failure through by type, without ever having to trust
     * an arbitrary exception's message text.
     */
    static final class LocalIoFailure extends RuntimeException {
        LocalIoFailure(String safeMessage) { super(safeMessage); }
    }

    /** The agent answered a request with a JSON-RPC error; only its numeric code is retained. */
    static final class DshProtocolException extends RuntimeException {
        private final int code;

        DshProtocolException(int code) {
            // The agent's own wording can quote paths, prompts or bearer tokens, so it is not kept anywhere:
            // not in the message, not as a cause, not as suppressed data.
            super("native_rpc_error:" + code);
            this.code = code;
        }

        /** Kept so the receive path need not change; the agent's text is deliberately discarded. */
        DshProtocolException(int code, String ignoredMessage) { this(code); }

        int code() { return code; }

        String rpcCode() { return String.format(Locale.ROOT, "%d", code); }
    }
}
