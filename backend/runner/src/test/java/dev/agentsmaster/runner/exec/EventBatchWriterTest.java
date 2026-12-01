package dev.agentsmaster.runner.exec;

import dev.agentsmaster.persistence.RunJournal;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Batching and retry of the one write path (T1.6). The two properties that matter: N events leave as
 * one call (which the journal turns into one transaction and one revision reservation), and a transient
 * database outage is retried with the same event ids so a recovery never duplicates or drops a row.
 */
class EventBatchWriterTest {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private static final BooleanSupplier NEVER=()->false;

    private static RunJournal.EventDraft draft(String text){
        return new RunJournal.EventDraft(UUID.randomUUID(),"output.delta",java.time.Instant.parse("2026-10-21T03:00:00Z"),
            JSON.createObjectNode().put("text",text));
    }
    private static List<RunJournal.EventDraft> drafts(int count){
        var out=new ArrayList<RunJournal.EventDraft>(count);
        for(int i=0;i<count;i++)out.add(draft("chunk-"+i));
        return out;
    }

    @Test void oneBatchLeavesAsOneCall(){
        var calls=new AtomicInteger();
        var writer=new EventBatchWriter(batch->{calls.incrementAndGet();return batch.size();},64);
        assertEquals(5,writer.append(drafts(5),Duration.ofSeconds(1),NEVER));
        assertEquals(1,calls.get(),"a batch is one transaction at the journal, so one call here");
        assertEquals(5,writer.written());
        assertEquals(1,writer.batches());
        assertEquals(0,writer.retries());
    }

    @Test void aBatchLargerThanTheCeilingIsSplitIntoConsecutiveBatches(){
        var sizes=new ArrayList<Integer>();
        var writer=new EventBatchWriter(batch->{sizes.add(batch.size());return batch.size();},2);
        assertEquals(5,writer.append(drafts(5),Duration.ofSeconds(1),NEVER));
        assertEquals(List.of(2,2,1),sizes);
    }

    @Test void aTransientFailureRetriesTheSameEventIds(){
        var seen=new ArrayList<List<UUID>>();
        var attempt=new AtomicInteger();
        var writer=new EventBatchWriter(batch->{
            seen.add(batch.stream().map(RunJournal.EventDraft::eventId).toList());
            if(attempt.incrementAndGet()<3)throw new IllegalStateException("connection reset");
            return batch.size();
        },64);
        var input=drafts(4);
        assertEquals(4,writer.append(input,Duration.ofSeconds(5),NEVER));
        assertEquals(3,seen.size());
        assertEquals(seen.get(0),seen.get(2),"a retry reuses the ids, so the journal recognises a replay");
        assertEquals(2,writer.retries());
        assertEquals(4,writer.written());
    }

    @Test void anOutageShorterThanTheWindowRecoversWithoutDuplication(){
        var stored=new ConcurrentHashMap<UUID,RunJournal.EventDraft>();
        var downUntil=System.nanoTime()+Duration.ofMillis(300).toNanos();
        var writer=new EventBatchWriter(batch->{
            if(System.nanoTime()<downUntil)throw new IllegalStateException("database is down");
            int fresh=0;
            for(var event:batch)if(stored.putIfAbsent(event.eventId(),event)==null)fresh++;
            return fresh;
        },64);
        var input=drafts(6);
        long started=System.nanoTime();
        assertEquals(6,writer.append(input,Duration.ofSeconds(30),NEVER));
        long elapsedMillis=(System.nanoTime()-started)/1_000_000;
        assertEquals(6,stored.size(),"every event was written exactly once");
        assertTrue(writer.retries()>0,"the outage was actually exercised");
        assertTrue(elapsedMillis>=300,"the retry loop backs off until the database answers");
        assertTrue(elapsedMillis<5_000,"a recovered database is picked up promptly, not after the whole window");
    }

    @Test void anOutageBeyondTheWindowFailsTheBatchInsteadOfSpinningForever(){
        var writer=new EventBatchWriter(batch->{throw new IllegalStateException("database is down");},64);
        var failure=assertThrows(EventBatchWriter.WriteFailed.class,
            ()->writer.append(drafts(3),Duration.ofMillis(200),NEVER));
        assertEquals("database is down",failure.getCause().getMessage());
        assertEquals(0,writer.written());
        assertTrue(writer.retries()>0);
    }

    @Test void aRetryWindowTimeoutEmitsASafeDiagnosticWithoutOutputOrDatabaseDetails(){
        var logger=(Logger)LoggerFactory.getLogger(EventBatchWriter.class);
        var logs=new ListAppender<ILoggingEvent>();
        logs.start();
        logger.addAppender(logs);
        try {
            var writer=new EventBatchWriter(batch->{throw new IllegalStateException("private-database-detail");},64);
            assertThrows(EventBatchWriter.WriteFailed.class,
                ()->writer.append(List.of(draft("private-output-text")),Duration.ZERO,NEVER));
            assertEquals(1,logs.list.size());
            var event=logs.list.get(0);
            assertTrue(event.getFormattedMessage().contains("EventBatchWriter retry window exceeded"));
            assertFalse(event.getFormattedMessage().contains("private-output-text"));
            assertFalse(event.getFormattedMessage().contains("private-database-detail"));
            assertNull(event.getThrowableProxy(),"database exceptions may contain sensitive details");
        } finally {
            logger.detachAppender(logs);
            logs.stop();
        }
    }

    @Test void abandonStopsTheRetryWhenTheRunWasStoppedElsewhere(){
        var attempts=new AtomicInteger();
        var writer=new EventBatchWriter(batch->{attempts.incrementAndGet();throw new IllegalStateException("gone");},64);
        assertThrows(EventBatchWriter.WriteFailed.class,
            ()->writer.append(drafts(2),Duration.ofSeconds(30),()->attempts.get()>=2));
        assertEquals(2,attempts.get(),"the abandon signal is checked before the next sleep");
    }

    @Test void anEmptyBatchIsNotACall(){
        var calls=new AtomicInteger();
        var writer=new EventBatchWriter(batch->{calls.incrementAndGet();return batch.size();},64);
        assertEquals(0,writer.append(List.of(),Duration.ofSeconds(1),NEVER));
        assertEquals(0,calls.get());
    }

    @Test void aReplayedBatchCountsNothingNew(){
        var writer=new EventBatchWriter(batch->0,64);
        assertEquals(0,writer.append(drafts(3),Duration.ofSeconds(1),NEVER),"an already-stored batch is a replay");
        assertEquals(0,writer.written());
        assertEquals(1,writer.batches());
    }
}
