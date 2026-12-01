package dev.agentsmaster.adapter_codebuddy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

class CodeBuddyAcpTransportTest {
    private static final JsonMapper JSON=JsonMapper.builder().build();

    /** Every flushed line is kept verbatim so tests can assert what really went on the wire. */
    private static final class Capture extends ByteArrayOutputStream {
        final List<String> lines=new CopyOnWriteArrayList<>();
        @Override public synchronized void flush(){lines.add(toString(StandardCharsets.UTF_8));reset();}
        List<JsonNode> frames(){return lines.stream().map(line->JSON.readTree(line)).toList();}
        JsonNode awaitFrame(int index) throws InterruptedException {
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);
            while(lines.size()<=index&&System.nanoTime()<deadline)Thread.sleep(2);
            return JSON.readTree(lines.get(index));
        }
    }
    /** Blocks the writer on the first frame until released, proving bounded admission and expiry. */
    private static final class BlockingOutput extends ByteArrayOutputStream {
        private final CountDownLatch entered=new CountDownLatch(1);
        private final CountDownLatch release=new CountDownLatch(1);
        final List<String> lines=new CopyOnWriteArrayList<>();
        @Override public synchronized void write(byte[] bytes,int offset,int length){
            entered.countDown();
            try{release.await();}catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw new IllegalStateException(interrupted);}
            super.write(bytes,offset,length);
        }
        @Override public synchronized void flush(){lines.add(toString(StandardCharsets.UTF_8));reset();}
    }
    /** Builds a JSON-RPC response (or error) envelope echoing the given native id. */
    private static String response(JsonNode id,JsonNode body,boolean error){
        var frame=JSON.createObjectNode().put("jsonrpc","2.0").set("id",id);
        frame.set(error?"error":"result",body);
        return JSON.writeValueAsString(frame);
    }

    @Test void numericAndStringIdsStayDistinctAndUnknownResponsesAreNeitherCompletedNorForwarded() throws Exception {
        var output=new Capture();var events=new CopyOnWriteArrayList<JsonNode>();
        try(var transport=new CodeBuddyAcpTransport(output,events::add,Duration.ofSeconds(2))) {
            var pending=transport.request("initialize",JSON.createObjectNode());
            var id=output.awaitFrame(0).path("id");
            var asString=JSON.readTree("\""+id.asString()+"\"");
            // A response whose id is the string form of the pending numeric id is a different key and must not complete it.
            transport.receive(response(asString,JSON.createObjectNode(),false));
            assertFalse(pending.isDone(),"the string form of the pending numeric id is a different key");
            transport.receive(response(JSON.readTree("9999"),JSON.createObjectNode(),false));
            assertFalse(pending.isDone());
            assertTrue(events.isEmpty(),"a response is never forwarded as an event");
            transport.receive(response(id,JSON.createObjectNode().put("protocolVersion",1),false));
            assertEquals(1,pending.get(1,TimeUnit.SECONDS).path("protocolVersion").asInt());

            assertDoesNotThrow(()->{transport.receive("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"m\",\"params\":{}}");transport.receive("{\"jsonrpc\":\"2.0\",\"id\":\"1\",\"method\":\"m\",\"params\":{}}");});
            assertEquals(2,events.size(),"numeric 1 and string \"1\" are separate native requests");
            transport.reply(JSON.readTree("1"),JSON.createObjectNode()).get(1,TimeUnit.SECONDS);
            transport.reply(JSON.readTree("\"1\""),JSON.createObjectNode()).get(1,TimeUnit.SECONDS);
            var replies=output.frames().stream().filter(node->node.has("result")).toList();
            assertTrue(replies.get(0).path("id").isIntegralNumber());
            assertTrue(replies.get(1).path("id").isString());
        }
    }

    @Test void serverRequestAndNotificationReachConsumerAndEveryFrameCarriesJsonRpcVersion() throws Exception {
        var output=new Capture();var events=new CopyOnWriteArrayList<JsonNode>();
        try(var transport=new CodeBuddyAcpTransport(output,events::add,Duration.ofSeconds(2))) {
            transport.receive("{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"session/request_permission\",\"params\":{}}");
            transport.receive("{\"jsonrpc\":\"2.0\",\"method\":\"session/update\",\"params\":{\"update\":{\"sessionUpdate\":\"agent_message_chunk\"}}}");
            assertEquals(2,events.size());
            assertEquals(5,events.get(0).path("id").asInt());
            assertFalse(events.get(1).has("id"));
            transport.notify("session/cancel",JSON.createObjectNode().put("sessionId","s")).get(1,TimeUnit.SECONDS);
            transport.reply(JSON.readTree("5"),JSON.createObjectNode()).get(1,TimeUnit.SECONDS);
            transport.request("initialize",JSON.createObjectNode());
            transport.notify("barrier",JSON.createObjectNode()).get(1,TimeUnit.SECONDS);
            var frames=output.frames();
            assertEquals(4,frames.size());
            for(var emitted:frames)assertEquals("2.0",emitted.path("jsonrpc").asString());
        }
    }

    @Test void malformedFramesAreRejected() throws Exception {
        try(var transport=new CodeBuddyAcpTransport(new Capture(),ignored->{},Duration.ofSeconds(2))) {
            assertThrows(IllegalArgumentException.class,()->transport.receive("42"));
            assertThrows(IllegalArgumentException.class,()->transport.receive("{\"foo\":\"bar\"}"));
            assertThrows(IllegalArgumentException.class,()->transport.receive("{\"jsonrpc\":\"2.0\",\"id\":{\"a\":1},\"method\":\"m\"}"));
            assertThrows(IllegalArgumentException.class,()->transport.receive("{\"jsonrpc\":\"2.0\",\"id\":1}"));
        }
    }

    @Test void realContainerAuthErrorFrameSurfacesAsAFailure() throws Exception {
        var output=new Capture();
        try(var transport=new CodeBuddyAcpTransport(output,ignored->{},Duration.ofSeconds(2))) {
            var pending=transport.request("session/new",JSON.createObjectNode().put("cwd","/out/project"));
            var id=output.awaitFrame(0).path("id");
            var error=JSON.createObjectNode().put("code",-32000).put("message","Authentication required")
                .set("data",JSON.createObjectNode().put("category","auth"));
            transport.receive(response(id,error,true));
            var failure=assertThrows(ExecutionException.class,()->pending.get(1,TimeUnit.SECONDS));
            var cause=assertInstanceOf(CodeBuddyProtocolException.class,failure.getCause());
            assertEquals(-32000,cause.code());
            assertEquals("auth",cause.category());
            assertEquals("Authentication required",cause.rpcMessage());
        }
    }

    @Test void blockedWriterHasBoundedAdmissionAndNeverSendsExpiredQueuedFrames() throws Exception {
        var output=new BlockingOutput();
        try(var transport=new CodeBuddyAcpTransport(output,ignored->{},Duration.ofMillis(400))) {
            var requests=new ArrayList<CompletableFuture<JsonNode>>();
            requests.add(transport.request("first",JSON.createObjectNode()));
            assertTrue(output.entered.await(1,TimeUnit.SECONDS));
            for(int i=1;i<32;i++)requests.add(transport.request("queued",JSON.createObjectNode()));
            assertTrue(transport.request("over-capacity",JSON.createObjectNode()).isCompletedExceptionally());
            for(var request:requests)assertThrows(ExecutionException.class,()->request.get(2,TimeUnit.SECONDS));
            output.release.countDown();
            transport.notify("barrier",JSON.createObjectNode()).get(1,TimeUnit.SECONDS);
            assertEquals(2,output.lines.size());
            assertEquals("first",JSON.readTree(output.lines.get(0)).path("method").asString());
            assertEquals("barrier",JSON.readTree(output.lines.get(1)).path("method").asString());
        }finally{output.release.countDown();}
    }

    @Test void blockedWriterDoesNotHideRequestTimeoutAndCloseIsIdempotentAndFailsPending() throws Exception {
        var release=new CountDownLatch(1);
        var output=new OutputStream(){@Override public void write(int ignored)throws IOException {
            try{release.await();}catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw new IOException(interrupted);}
        }};
        try {
            var transport=new CodeBuddyAcpTransport(output,ignored->{},Duration.ofMillis(300));
            var first=transport.request("initialize",JSON.createObjectNode());
            assertThrows(ExecutionException.class,()->first.get(2,TimeUnit.SECONDS));
            var second=transport.request("session/new",JSON.createObjectNode());
            assertTimeoutPreemptively(Duration.ofMillis(300),transport::close);
            assertTrue(second.isCompletedExceptionally(),"close must fail the still-pending request");
            assertTimeoutPreemptively(Duration.ofMillis(100),transport::close,"close is idempotent and must not hang");
        }finally{release.countDown();}
    }

    @Test void stderrNeverMixesIntoProtocolAndTailIsBounded() throws Exception {
        var output=new Capture();
        try(var transport=new CodeBuddyAcpTransport(output,ignored->{},Duration.ofSeconds(2))) {
            transport.stderrLine("NOISE-SECRET-LINE");
            transport.notify("session/cancel",JSON.createObjectNode().put("sessionId","s")).get(1,TimeUnit.SECONDS);
            assertFalse(output.lines.getFirst().contains("NOISE-SECRET-LINE"));
            for(int i=0;i<2000;i++)transport.stderrLine("x".repeat(100));
            var tail=transport.stderrTail();
            assertFalse(tail.isEmpty());
            assertTrue(tail.stream().mapToInt(String::length).sum()<=65536,"stderr tail is bounded to the last 65536 chars");
            assertEquals("x".repeat(100),tail.getLast());
        }
    }
}
