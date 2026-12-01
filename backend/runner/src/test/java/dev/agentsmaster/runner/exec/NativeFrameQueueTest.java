package dev.agentsmaster.runner.exec;

import dev.agentsmaster.adapter_api.RawAgentEvent;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Admission policy of one run's native frames (T1.6). Three facts are asserted without a database:
 * a terminal and a decision never share the text budget (losing either turns a finished turn into an
 * unknown one), a merged long answer stays inside the byte budget, and the two gates -- B unwritten
 * bytes, T backlog age -- stop the turn instead of letting the heap grow or the writer spin forever.
 */
class NativeFrameQueueTest {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private static final UUID RUNTIME=UUID.fromString("55555555-5555-4555-8555-555555555555");
    private static final long EPOCH=7;
    private static final Instant T0=Instant.parse("2026-10-21T03:00:00Z");

    private static Predicate<RawAgentEvent> is(String type){return e->e.sourceType().equals(type);}
    private static ToIntFunction<RawAgentEvent> weight(){return e->JSON.writeValueAsBytes(e.payload()).length;}

    /** Concatenates adjacent chunks that name the same native message. */
    private static final NativeFrameQueue.Merger TEXT=(tail,incoming)->{
        if(!tail.sourceType().equals("delta")||!incoming.sourceType().equals("delta"))return null;
        if(!Objects.equals(tail.payload().path("messageId").asString(null),incoming.payload().path("messageId").asString(null)))return null;
        var payload=(tools.jackson.databind.node.ObjectNode)tail.payload().deepCopy();
        payload.put("text",tail.payload().path("text").asString("")+incoming.payload().path("text").asString(""));
        return new RawAgentEvent(tail.runtimeId(),tail.epoch(),tail.nativeSessionId(),tail.nativeTurnId(),
            tail.sourceType(),tail.occurredAt(),payload);
    };

    private static NativeFrameQueue queue(Clock clock){
        return new NativeFrameQueue(is("turn/completed"),is("runtime.closed"),e->e.payload().has("id"),
            weight(),TEXT,clock);
    }
    private static NativeFrameQueue queue(){return queue(Clock.fixed(T0,ZoneOffset.UTC));}

    private static RawAgentEvent delta(String message,String text){
        var payload=JSON.createObjectNode().put("messageId",message).put("text",text);
        return new RawAgentEvent(RUNTIME,EPOCH,"native-session","native-turn","delta",T0,payload);
    }
    private static RawAgentEvent bulk(int textBytes){
        var payload=JSON.createObjectNode().put("text","x".repeat(textBytes));
        return new RawAgentEvent(RUNTIME,EPOCH,"native-session","native-turn","item/completed",T0,payload);
    }
    private static RawAgentEvent decision(String id){
        var payload=JSON.createObjectNode().put("id",id).put("method","item/tool/requestApproval");
        return new RawAgentEvent(RUNTIME,EPOCH,"native-session","native-turn","item/tool/requestApproval",T0,payload);
    }
    private static RawAgentEvent terminal(){
        var payload=JSON.createObjectNode().set("turn",JSON.createObjectNode().put("status","completed"));
        return new RawAgentEvent(RUNTIME,EPOCH,"native-session","native-turn","turn/completed",T0,payload);
    }
    private static RawAgentEvent closed(boolean cleanEof){
        var payload=JSON.createObjectNode().put("eofState",cleanEof?"CLEAN":"TRUNCATED");
        return new RawAgentEvent(RUNTIME,EPOCH,"native-session","native-turn","runtime.closed",T0,payload);
    }

    @Test void adjacentChunksOfOneMessageAreOneFrameAndCountedAsMerged(){
        var queue=queue();
        var expected=new StringBuilder();
        for(int i=0;i<300;i++){
            String chunk="chunk-"+i+"|";
            expected.append(chunk);
            assertTrue(queue.offer(delta("msg-1",chunk)),"every mergeable chunk must be admitted");
        }
        assertEquals(300,queue.enqueued(),"every accepted frame is counted, including the merged ones");
        assertEquals(299,queue.merged(),"each replacement of the tail is one merge");
        assertEquals(0,queue.dropped(),"merging keeps a long answer inside the byte budget");
        assertEquals(1,queue.queuedFrames());
        var only=queue.poll();
        assertNotNull(only);
        assertEquals(expected.toString(),only.payload().path("text").asString(""),"the merged frame is the exact concatenation");
        assertNull(queue.poll());
        assertTrue(queue.isEmpty());
    }

    @Test void aDifferentMessageEndsTheMergeWindow(){
        var queue=queue();
        assertTrue(queue.offer(delta("msg-1","a")));
        assertTrue(queue.offer(delta("msg-2","b")));
        assertEquals(2,queue.queuedFrames());
        assertEquals(0,queue.merged());
        assertEquals("a",queue.poll().payload().path("text").asString());
        assertEquals("b",queue.poll().payload().path("text").asString());
    }

    @Test void terminalIsAdmittedAfterTheByteGateTripsAndIsHandedOutLast(){
        var queue=queue();
        long accepted=0;
        while(queue.offer(bulk(20_000)))accepted++;
        assertTrue(accepted>0,"some frames fit before the gate");
        assertEquals(NativeFrameQueue.State.DRAINING,queue.state(),"the unwritten-byte gate stops admission");
        assertEquals(1,queue.dropped(),"the frame that crossed the gate is real loss");
        assertEquals("unwritten_bytes",queue.firstRejectionBound());
        assertTrue(queue.offer(terminal()),"the turn terminal survives the gate");
        assertTrue(queue.offer(closed(true)),"the transport close survives the gate");
        assertEquals(0,queue.timedOut(),"the byte gate is not the time gate");
        for(long i=0;i<accepted;i++)assertNotNull(queue.poll(),"queued frames stay in order before the terminal");
        assertEquals("turn/completed",queue.pollTerminal().sourceType(),"the terminal is handed out after every text frame");
        assertEquals("runtime.closed",queue.pollClose().sourceType());
        assertNull(queue.pollTerminal());
        assertTrue(queue.isEmpty());
    }

    @Test void onlyOneTerminalAndOneCloseAreRetained(){
        var queue=queue();
        assertTrue(queue.offer(terminal()));
        assertFalse(queue.offer(terminal()),"a duplicate terminal is not a second outcome");
        assertTrue(queue.offer(closed(true)));
        assertFalse(queue.offer(closed(false)));
        assertEquals(0,queue.dropped());
    }

    @Test void anOversizedFrameIsRefusedAndCountedOnce(){
        var queue=queue();
        assertTrue(queue.offer(bulk(NativeFrameQueue.MAX_FRAME_BYTES-64)));
        assertFalse(queue.offer(bulk(NativeFrameQueue.MAX_FRAME_BYTES)),"an oversized frame is real loss, never split");
        assertEquals(1,queue.dropped());
        assertEquals("frame_bytes",queue.firstRejectionBound());
        assertEquals(0,queue.timedOut());
        assertTrue(queue.offer(terminal()),"the loss does not cost the terminal");
    }

    @Test void aMergeThatWouldExceedTheSingleFrameBoundStaysTwoFrames(){
        var queue=queue();
        String half="x".repeat(NativeFrameQueue.MAX_FRAME_BYTES/2);
        assertTrue(queue.offer(delta("msg-1",half)));
        assertTrue(queue.offer(delta("msg-1",half)),"a merge that cannot fit is refused instead of trimming text");
        assertEquals(2,queue.queuedFrames(),"both chunks survive as their own frames");
        assertEquals(0,queue.dropped());
        assertEquals(0,queue.merged());
        assertEquals(half,queue.poll().payload().path("text").asString());
        assertEquals(half,queue.poll().payload().path("text").asString());
    }

    @Test void aDecisionHasItsOwnSlotAndSurvivesATextFlood(){
        var queue=queue();
        assertTrue(queue.offer(decision("req-1")),"a decision is admitted before the flood");
        while(queue.offer(bulk(20_000))){/* fill until the gate trips */}
        assertEquals(NativeFrameQueue.State.DRAINING,queue.state());
        assertTrue(queue.offer(decision("req-2")),"a decision that arrives after the gate is still retained");
        assertEquals(1,queue.dropped(),"only the text frame that crossed the gate was lost");
        var seen=new java.util.ArrayList<String>();
        RawAgentEvent frame;
        while((frame=queue.poll())!=null){
            if(frame.payload().has("id"))seen.add(frame.payload().path("id").asString());
        }
        assertEquals(java.util.List.of("req-1","req-2"),seen,"neither decision was squeezed out by the text flood");
    }

    @Test void aDecisionBeyondItsOwnSlotBudgetIsCountedAsLoss(){
        var queue=queue();
        for(int i=0;i<NativeFrameQueue.MAX_CONTROL_FRAMES;i++)assertTrue(queue.offer(decision("req-"+i)));
        assertFalse(queue.offer(decision("overflow")));
        assertEquals(1,queue.dropped());
        assertEquals("control_frames",queue.firstRejectionBound());
        assertEquals(NativeFrameQueue.MAX_CONTROL_FRAMES,queue.queuedFrames());
    }

    @Test void decisionsAreHandedOutAfterQueuedTextAndBeforeTheTerminal(){
        var queue=queue();
        assertTrue(queue.offer(delta("msg-1","a")));
        assertTrue(queue.offer(decision("req-1")));
        assertTrue(queue.offer(terminal()));
        assertEquals("delta",queue.poll().sourceType());
        assertEquals("req-1",queue.poll().payload().path("id").asString());
        assertNull(queue.poll(),"the terminal waits until every queued frame was handed out");
        assertEquals("turn/completed",queue.pollTerminal().sourceType());
    }

    @Test void anAgedBacklogTripsTheTimeGateOnce(){
        var clock=new MutableClock(T0);
        var queue=queue(clock);
        assertTrue(queue.offer(delta("msg-1","a")));
        assertFalse(queue.expireIfStale(clock.instant().plus(Duration.ofSeconds(59))),"under T the backlog is still draining");
        clock.advance(Duration.ofSeconds(61));
        assertTrue(queue.expireIfStale(clock.instant()),"a backlog older than T stops the turn");
        assertEquals(1,queue.timedOut());
        assertEquals(NativeFrameQueue.State.DRAINING,queue.state());
        assertFalse(queue.expireIfStale(clock.instant()),"the time gate fires once per run");
        assertEquals(1,queue.timedOut());
        assertTrue(queue.offer(terminal()),"the terminal is still accepted after the time gate");
    }

    @Test void aDrainedQueueRestartsTheBacklogClock(){
        var clock=new MutableClock(T0);
        var queue=queue(clock);
        assertTrue(queue.offer(delta("msg-1","a")));
        assertEquals("delta",queue.poll().sourceType());
        clock.advance(Duration.ofSeconds(120));
        assertFalse(queue.expireIfStale(clock.instant()),"an empty queue has no aged backlog");
    }

    @Test void aSealedQueueRefusesEveryFrameAndCountsIt(){
        var queue=queue();
        queue.seal();
        assertEquals(NativeFrameQueue.State.CLOSED,queue.state());
        assertFalse(queue.offer(delta("msg-1","a")));
        assertEquals(1,queue.dropped());
        assertEquals("closed",queue.firstRejectionBound());
        assertEquals(0,queue.enqueued());
    }

    @Test void aFrameRefusedAfterTheGateStaysRefusedAndDoesNotDisturbOrder(){
        var queue=queue();
        long accepted=0;
        while(queue.offer(bulk(20_000)))accepted++;
        assertTrue(queue.offer(terminal()));
        RawAgentEvent frame;
        long delivered=0;
        while((frame=queue.poll())!=null){
            assertEquals("item/completed",frame.sourceType(),"every admitted text frame is delivered in order");
            delivered++;
        }
        assertEquals(accepted,delivered,"the refusal cost exactly the frame that crossed the gate");
        assertEquals("turn/completed",queue.pollTerminal().sourceType());
        assertNull(queue.pollTerminal());
    }

    private static final class MutableClock extends Clock {
        private Instant now;
        MutableClock(Instant start){now=start;}
        void advance(Duration step){now=now.plus(step);}
        @Override public ZoneOffset getZone(){return ZoneOffset.UTC;}
        @Override public Clock withZone(java.time.ZoneId zone){return this;}
        @Override public Instant instant(){return now;}
    }
}
