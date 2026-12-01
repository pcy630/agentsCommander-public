package dev.agentsmaster.adapter_codex;

import java.io.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Pinned app-server RPC without a JSON-RPC version field. IDs preserve native string/integer types. */
public final class CodexRequestRouter implements AutoCloseable {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private final OutputStream output;
    private final Consumer<JsonNode> inbound;
    private final Duration timeout;
    private final AtomicLong ids=new AtomicLong();
    private final Map<String,CompletableFuture<JsonNode>> pending=new ConcurrentHashMap<>();
    private final Map<String,JsonNode> nativeRequests=new ConcurrentHashMap<>();
    private record Outbound(byte[] bytes,CompletableFuture<?> active,CompletableFuture<Void> written) {}
    private final BlockingQueue<Outbound> outbound=new ArrayBlockingQueue<>(32);
    private final Thread writer;
    private volatile Outbound inFlight;
    private long queuedBytes;
    private volatile boolean closed;
    public CodexRequestRouter(OutputStream output,Consumer<JsonNode> inbound,Duration timeout) {
        if(timeout.isNegative()||timeout.isZero()||timeout.compareTo(Duration.ofSeconds(30))>0)throw new IllegalArgumentException("Invalid timeout");
        this.output=output;this.inbound=inbound;this.timeout=timeout;
        // A blocked process stdin must not occupy a virtual-thread carrier needed by other work.
        writer=Thread.ofPlatform().daemon(true).name("codex-stdin").start(this::writeLoop);
    }
    public synchronized CompletableFuture<JsonNode> request(String method,JsonNode params) {
        if(closed||pending.size()>=32)return CompletableFuture.failedFuture(new IllegalStateException("Native request unavailable"));
        long id=ids.incrementAndGet();String key=Long.toString(id);
        var result=new CompletableFuture<JsonNode>();pending.put(key,result);
        result.orTimeout(timeout.toMillis(),TimeUnit.MILLISECONDS).whenComplete((v,e)->pending.remove(key,result));
        try{enqueue(JSON.createObjectNode().put("id",id).put("method",method).set("params",params),result)
            .whenComplete((v,e)->{if(e!=null)result.completeExceptionally(e);});}
        catch(RuntimeException e){pending.remove(key);result.completeExceptionally(e);}
        return result;
    }
    public CompletableFuture<Void> notify(String method) {return enqueue(JSON.createObjectNode().put("method",method),null);}
    public void receive(String line) {
        JsonNode message=JSON.readTree(line);
        if(!message.isObject())throw new IllegalArgumentException("Invalid native envelope");
        JsonNode id=message.get("id");boolean method=message.path("method").isString();
        if(id!=null&&!(id.isString()||id.isIntegralNumber()))throw new IllegalArgumentException("Invalid native ID");
        if(method) {
            if(id!=null) {
                if(id.toString().length()>202||nativeRequests.size()>=32||nativeRequests.putIfAbsent(id.toString(),id)!=null)throw new IllegalStateException("Native request capacity or duplicate ID");
            }
            inbound.accept(message);return;
        }
        if(id==null)throw new IllegalArgumentException("Missing native response ID");
        var future=pending.remove(id.toString());
        if(future==null)return; // Late or foreign response never becomes an event.
        if(message.has("error"))future.completeExceptionally(new Refused("Native request rejected"));
        else if(message.has("result"))future.complete(message.get("result"));
        else future.completeExceptionally(new IllegalStateException("Invalid native response"));
    }
    public synchronized CompletableFuture<Void> reply(String id,JsonNode answer) {
        JsonNode nativeId=nativeRequests.get(id);
        if(nativeId==null)throw new IllegalArgumentException("Unknown or consumed native request");
        var admitted=enqueue(JSON.createObjectNode().set("id",nativeId).set("result",answer),null);
        // Only successful admission consumes the ID. Once admitted, timeout remains an unknown outcome.
        nativeRequests.remove(id,nativeId);return admitted;
    }
    /**
     * Refuses one native request with an explicit JSON-RPC error.
     *
     * <p>An unsupported interaction must be answered, not ignored: the CLI then ends the turn with a stated
     * reason instead of waiting for an answer that will never arrive. Admission discipline is identical to
     * {@link #reply} — the native id is consumed only after the frame was accepted for writing.
     */
    public synchronized CompletableFuture<Void> replyError(String id,String code,String message) {
        JsonNode nativeId=nativeRequests.get(id);
        if(nativeId==null)throw new IllegalArgumentException("Unknown or consumed native request");
        if(message==null||message.isBlank())throw new IllegalArgumentException("An error message is required");
        var error=JSON.createObjectNode().put("code",errorCode(code)).put("message",message);
        var admitted=enqueue(JSON.createObjectNode().set("id",nativeId).set("error",error),null);
        nativeRequests.remove(id,nativeId);return admitted;
    }
    private static int errorCode(String code) {
        if(code==null)throw new IllegalArgumentException("An error code is required");
        try{return Integer.parseInt(code.strip());}
        catch(NumberFormatException notAnInteger){throw new IllegalArgumentException("An error code must be an integer: "+code);}
    }
    /** The CLI answered a request with an explicit error: a refusal that is known, not a transport failure. */
    public static final class Refused extends IllegalStateException {
        Refused(String message){super(message);}
    }
    private synchronized CompletableFuture<Void> enqueue(JsonNode message,CompletableFuture<?> active) {
        if(closed)throw new IllegalStateException("Native transport closed");
        byte[] bytes=JSON.writeValueAsBytes(message);
        if(bytes.length>8*1024*1024||queuedBytes+bytes.length>8*1024*1024)throw new IllegalArgumentException("Native write budget exceeded");
        var written=new CompletableFuture<Void>();written.orTimeout(timeout.toMillis(),TimeUnit.MILLISECONDS);
        if(!outbound.offer(new Outbound(bytes,active==null?written:active,written)))throw new IllegalStateException("Native write queue full");
        queuedBytes+=bytes.length;return written;
    }
    private void writeLoop() {
        try {
            while(!closed) {
                var message=outbound.take();synchronized(this){queuedBytes-=message.bytes().length;}
                // A timeout has an unknown outcome; expired queued work is never sent or retried.
                if(message.active().isDone()){message.written().completeExceptionally(new TimeoutException("Native write expired"));continue;}
                inFlight=message;
                if(closed){message.written().completeExceptionally(new IllegalStateException("Native transport closed"));break;}
                try{output.write(message.bytes());output.write('\n');output.flush();message.written().complete(null);}
                catch(IOException failure){message.written().completeExceptionally(new IllegalStateException("Native write outcome unknown"));close();}
                // A runtime failure in the sink (a closed pipe wrapper, a broken stream implementation) is
                // still a write that did not happen: it must fail the frame instead of killing this thread
                // and leaving every caller waiting on a future that can never complete.
                catch(RuntimeException failure){message.written().completeExceptionally(new IllegalStateException("Native write failed",failure));close();}
                finally{inFlight=null;}
            }
        }catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
    }
    @Override public void close() {
        if(closed)return;closed=true;
        writer.interrupt();
        var active=inFlight;if(active!=null)active.written().completeExceptionally(new IllegalStateException("Native transport closed"));
        Outbound message;while((message=outbound.poll())!=null)message.written().completeExceptionally(new IllegalStateException("Native transport closed"));
        pending.values().forEach(f->f.completeExceptionally(new IllegalStateException("Native transport closed")));
        pending.clear();nativeRequests.clear();
    }
}
