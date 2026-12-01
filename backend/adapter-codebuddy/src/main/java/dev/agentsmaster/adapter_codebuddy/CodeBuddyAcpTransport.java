package dev.agentsmaster.adapter_codebuddy;

import java.io.IOException;
import java.io.OutputStream;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * ACP over NDJSON: a JSON-RPC 2.0 client transport on the child stdin/stdout. stderr is a separate,
 * never-parsed channel. Native numeric ids and string ids are kept apart so a reply echoes exactly
 * the id the agent sent.
 *
 * <p>The transport owns two response lifetimes. A {@code CONTROL} request (handshake, session setup,
 * cancel) keeps a fixed short response deadline. A {@code TURN} request writes under the same bounded
 * admission, but its <em>result</em> has no fixed response deadline at all: a turn can legitimately
 * run far longer than any control deadline, and for ACP the prompt result is the turn's own terminal.
 * A turn result is therefore only ever terminated by the matching response frame, by a failed write
 * (admission was never proven) or by closing the transport — never by a unified timeout.</p>
 */
public final class CodeBuddyAcpTransport implements AutoCloseable {
    /** Fixed response deadline for control requests, or the turn's own lifecycle for a turn. */
    public enum ResponseLifetime { CONTROL, TURN }

    /**
     * One admissible request. {@code rpcId} is the raw JSON-RPC id this client chose — the client, not
     * the agent, owns request ids, and its JSON value is the turn's client-side correlation.
     * {@code written} completes when the frame bytes are fully written (bounded by the admission
     * deadline). {@code result} is the agent's response, under the lifetime's rule.
     */
    public record AcpRequest(JsonNode rpcId,CompletionStage<Void> written,CompletionStage<JsonNode> result) {
        public AcpRequest {
            if(rpcId==null||!(rpcId.isString()||rpcId.isIntegralNumber()))throw new IllegalArgumentException("Invalid ACP request id");
            if(written==null||result==null)throw new IllegalArgumentException("An admitted request carries both stages");
        }
    }

    private static final JsonMapper JSON=JsonMapper.builder().build();
    private static final int CAPACITY=32;
    /**
     * The largest single frame this transport will write, and the ceiling for what may be queued.
     *
     * <p>Package-visible so the driver can refuse an oversized prompt before admission with a reason
     * of its own, instead of leaving "no prompt was written" to this class's exception.
     */
    static final long BYTE_BUDGET=8L*1024*1024;
    private static final int STDERR_TAIL_CHARS=65536;
    private final OutputStream output;
    private final Consumer<JsonNode> inbound;
    private final Duration timeout;
    private final AtomicLong ids=new AtomicLong();
    private final Map<String,CompletableFuture<JsonNode>> pending=new ConcurrentHashMap<>();
    private final Map<String,JsonNode> nativeRequests=new ConcurrentHashMap<>();
    private final Deque<String> stderr=new ArrayDeque<>();
    private int stderrChars;
    private record Outbound(byte[] bytes,CompletableFuture<?> active,CompletableFuture<Void> written) {}
    private final BlockingQueue<Outbound> outbound=new ArrayBlockingQueue<>(CAPACITY);
    private final Thread writer;
    private volatile Outbound inFlight;
    private long queuedBytes;
    private volatile boolean closed;

    public CodeBuddyAcpTransport(OutputStream output,Consumer<JsonNode> inbound,Duration timeout) {
        if(timeout.isNegative()||timeout.isZero()||timeout.compareTo(Duration.ofSeconds(30))>0)throw new IllegalArgumentException("Invalid timeout");
        this.output=output;this.inbound=inbound;this.timeout=timeout;
        // A blocked child stdin must not occupy a caller thread; the writer is its own daemon.
        writer=Thread.ofPlatform().daemon(true).name("codebuddy-acp-stdout").start(this::writeLoop);
    }

    /** Sends a fixed-deadline control request and yields the JSON-RPC {@code result}. */
    public CompletableFuture<JsonNode> request(String method,JsonNode params) {
        try{return beginRequest(method,params,ResponseLifetime.CONTROL).result().toCompletableFuture();}
        catch(RuntimeException unavailable){return CompletableFuture.failedFuture(unavailable);}
    }

    /**
     * Admits one request under an explicit response lifetime. Capacity, budget and closed-transport
     * rejections are reported on the returned stages rather than thrown, so a caller always learns that
     * the frame was never written and never mistakes it for a written-but-unanswered request.
     */
    public synchronized AcpRequest beginRequest(String method,JsonNode params,ResponseLifetime lifetime) {
        if(lifetime==null)throw new IllegalArgumentException("A response lifetime is required");
        if(method==null||method.isBlank()||params==null)throw new IllegalArgumentException("An ACP request needs a method and params");
        if(closed||pending.size()>=CAPACITY)return rejected(new IllegalStateException("ACP request unavailable"));
        long id=ids.incrementAndGet();String key=numericKey(id);
        var result=new CompletableFuture<JsonNode>();pending.put(key,result);
        if(lifetime==ResponseLifetime.CONTROL)
            result.orTimeout(timeout.toMillis(),TimeUnit.MILLISECONDS).whenComplete((v,e)->pending.remove(key,result));
        var envelope=JSON.createObjectNode().put("jsonrpc","2.0").put("id",id).put("method",method).set("params",params);
        CompletableFuture<Void> written;
        try{
            written=enqueue(envelope,result);
        }catch(RuntimeException failure){
            pending.remove(key);result.completeExceptionally(failure);
            return new AcpRequest(envelope.get("id"),CompletableFuture.failedFuture(failure),result);
        }
        // A failed or expired write is never an unanswered request: the bytes were not proven written.
        written.whenComplete((v,failure)->{if(failure!=null)result.completeExceptionally(failure);});
        return new AcpRequest(envelope.get("id"),written,result);
    }

    private static AcpRequest rejected(RuntimeException failure) {
        return new AcpRequest(JSON.readTree("0"),
            CompletableFuture.failedFuture(failure),CompletableFuture.failedFuture(failure));
    }

    public CompletableFuture<Void> notify(String method,JsonNode params) {
        return enqueue(JSON.createObjectNode().put("jsonrpc","2.0").put("method",method).set("params",params),null);
    }

    /** Replies to a server request; the native id is consumed only on successful admission. */
    public synchronized CompletableFuture<Void> reply(JsonNode nativeId,JsonNode result) {
        JsonNode original=nativeRequests.get(idKey(nativeId));
        if(original==null)throw new IllegalArgumentException("Unknown or consumed ACP request");
        var admitted=enqueue(JSON.createObjectNode().put("jsonrpc","2.0").set("id",original).set("result",result),null);
        nativeRequests.remove(idKey(original),original);return admitted;
    }

    /**
     * Fails a server request with a JSON-RPC error. ACP requires every request to be answered: a client
     * that only drops an unsupported one leaves the agent waiting for an answer that will never come.
     * Admission works exactly like {@link #reply}: the native id is consumed only once the frame is queued,
     * so a refused write can still be answered later.
     */
    public synchronized CompletableFuture<Void> replyError(JsonNode nativeId,int code,String message) {
        if(nativeId==null||message==null)throw new IllegalArgumentException("A JSON-RPC error needs an id and a message");
        JsonNode original=nativeRequests.get(idKey(nativeId));
        if(original==null)throw new IllegalArgumentException("Unknown or consumed ACP request");
        var error=JSON.createObjectNode().put("code",code).put("message",message);
        var admitted=enqueue(JSON.createObjectNode().put("jsonrpc","2.0").set("id",original).set("error",error),null);
        nativeRequests.remove(idKey(original),original);return admitted;
    }

    /** Dispatches one stdout line: response, server request, or notification. */
    public void receive(String line) {
        JsonNode message;
        try{message=JSON.readTree(line);}catch(RuntimeException malformed){throw new IllegalArgumentException("Invalid ACP frame",malformed);}
        if(!message.isObject())throw new IllegalArgumentException("Invalid ACP envelope");
        JsonNode id=message.get("id");boolean method=message.path("method").isString();
        if(id!=null&&!(id.isString()||id.isIntegralNumber()))throw new IllegalArgumentException("Invalid ACP id");
        if(method) {
            if(id!=null&&(nativeRequests.size()>=CAPACITY||nativeRequests.putIfAbsent(idKey(id),id)!=null))throw new IllegalStateException("ACP request capacity or duplicate id");
            inbound.accept(message);return;
        }
        if(id==null)throw new IllegalArgumentException("Invalid ACP envelope");
        if(!message.has("error")&&!message.has("result"))throw new IllegalArgumentException("Invalid ACP response");
        // A late, foreign, or already-consumed id is ignored and never becomes an event. This applies to
        // a turn result exactly as to a control result: a replayed frame never completes a turn twice.
        var future=pending.remove(idKey(id));
        if(future==null)return;
        if(message.has("error"))future.completeExceptionally(error(message.get("error")));
        else future.complete(message.get("result"));
    }

    /** stderr is a side channel: it only ever lands in the bounded tail. */
    public void stderrLine(String line) {
        String value=line.length()>STDERR_TAIL_CHARS?line.substring(line.length()-STDERR_TAIL_CHARS):line;
        synchronized(stderr) {
            stderr.addLast(value);stderrChars+=value.length();
            while(stderrChars>STDERR_TAIL_CHARS)stderrChars-=stderr.removeFirst().length();
        }
    }

    public List<String> stderrTail() {
        synchronized(stderr){return List.copyOf(stderr);}
    }

    static String idKey(JsonNode id){return (id.isString()?"s:":"n:")+id.asString();}
    /** The JSON encoding of a native id: the number {@code 0} becomes {@code 0}, the string {@code "0"} becomes {@code "0"}. */
    static String jsonId(JsonNode id){return JSON.writeValueAsString(id);}
    private static String numericKey(long id){return "n:"+id;}
    private static CodeBuddyProtocolException error(JsonNode frame) {
        int code=frame.path("code").isIntegralNumber()?frame.path("code").intValue():0;
        String message=frame.path("message").isString()?frame.path("message").asString():null;
        JsonNode category=frame.path("data").path("category");
        return new CodeBuddyProtocolException(code,message,category.isString()?category.asString():null);
    }
    private synchronized CompletableFuture<Void> enqueue(JsonNode message,CompletableFuture<?> active) {
        if(closed)throw new IllegalStateException("ACP transport closed");
        byte[] bytes=JSON.writeValueAsBytes(message);
        if(bytes.length>BYTE_BUDGET||queuedBytes+bytes.length>BYTE_BUDGET)throw new IllegalArgumentException("ACP write budget exceeded");
        var written=new CompletableFuture<Void>();written.orTimeout(timeout.toMillis(),TimeUnit.MILLISECONDS);
        if(!outbound.offer(new Outbound(bytes,active==null?written:active,written)))throw new IllegalStateException("ACP write queue full");
        queuedBytes+=bytes.length;return written;
    }
    private void writeLoop() {
        try {
            while(!closed) {
                var message=outbound.take();synchronized(this){queuedBytes-=message.bytes().length;}
                // A frame whose outcome is already unknown (timed out while queued) is never sent or retried.
                if(message.active().isDone()){message.written().completeExceptionally(new TimeoutException("ACP write expired"));continue;}
                inFlight=message;
                if(closed){message.written().completeExceptionally(new IllegalStateException("ACP transport closed"));break;}
                try{output.write(message.bytes());output.write('\n');output.flush();message.written().complete(null);}
                catch(IOException failure){message.written().completeExceptionally(new IllegalStateException("ACP write outcome unknown"));close();}
                finally{inFlight=null;}
            }
        }catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
    }
    @Override public void close() {
        if(closed)return;closed=true;
        writer.interrupt();
        var active=inFlight;if(active!=null)active.written().completeExceptionally(new IllegalStateException("ACP transport closed"));
        Outbound message;while((message=outbound.poll())!=null)message.written().completeExceptionally(new IllegalStateException("ACP transport closed"));
        // Closing is the only other way an unanswered turn ends: the runtime is gone and the outcome is
        // unknown, so reconciliation — never a resend — owns it.
        pending.values().forEach(f->f.completeExceptionally(new IllegalStateException("ACP transport closed")));
        pending.clear();nativeRequests.clear();
    }
}
