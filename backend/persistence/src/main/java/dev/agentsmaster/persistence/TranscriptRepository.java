package dev.agentsmaster.persistence;

import dev.agentsmaster.adapter_api.ErrorCode;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Authorized reverse event pages with the original task input, in one consistent read.
 * The candidate event count is bounded by the requested limit; the 1 MiB response budget is enforced
 * in Java on the exact serialized page, counting each task prompt once per page instead of once per
 * event row, so a message split across many deltas still fits and the cursor always advances.
 */
public final class TranscriptRepository {
    /** Hard response ceiling for one page, measured on the exact serialized payload. */
    static final int RESPONSE_BUDGET=1_048_576;
    public record TaskPrompt(UUID taskId,UUID sessionId,String text,Instant createdAt) {}
    public record Page(List<JsonNode> events,List<TaskPrompt> tasks,String nextBefore,String retainedAfter,String snapshotSeq) {}
    private final JdbcTemplate jdbc;private final TransactionTemplate reads;
    public TranscriptRepository(JdbcTemplate jdbc,PlatformTransactionManager manager){this.jdbc=jdbc;reads=JdbcEventReader.consistentRead(manager);}
    public Page page(EventScope scope,Long before,int limit){
        if(scope.sessionId()==null||limit<1||limit>100||before!=null&&before<0)throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        return reads.execute(status->{
            JdbcEventReader.authorize(jdbc,scope);
            var clock=jdbc.queryForMap("select last_seq,retained_after from event_clock where singleton=true");
            long last=((Number)clock.get("last_seq")).longValue(),floor=((Number)clock.get("retained_after")).longValue();
            // Query 1: a bounded, newest-first candidate slice. Prompts are never joined onto delta
            // rows here, which is exactly the per-event double count this replaces.
            var candidates=jdbc.query("""
                select * from events
                where actor_id=? and session_id=? and seq<=? and (cast(? as bigint) is null or seq<?)
                order by seq desc limit ?
                """,JdbcEventReader.ROW,scope.actorId(),scope.sessionId(),last,before,before,limit);
            // Query 2: the distinct prompts of the candidate slice, fetched once for the whole page.
            var prompts=loadPrompts(scope,candidates);
            var mapper=JsonMapper.builder().build();
            // The serialized page grows monotonically with the kept prefix (each extra event adds its
            // JSON and at most one prompt). Binary search the largest fitting prefix without touching
            // the database; the measurement substitutes the longest cursor so it never under-counts.
            int low=0,high=candidates.size();
            while(low<high){
                int mid=(low+high+1)>>>1;
                if(measure(candidates.subList(0,mid),prompts,floor,last,mapper)<=RESPONSE_BUDGET)low=mid;else high=mid-1;
            }
            // A single retained record alone over budget is a data-integrity violation, not an empty
            // page: failing loudly prevents a readable event being silently reported as history end.
            if(low==0&&!candidates.isEmpty())throw oversizedDiagnostic(scope,candidates.getFirst(),prompts);
            return assemble(scope,candidates.subList(0,low),prompts,floor,last);
        });
    }
    /** One query for the distinct prompt tasks of the candidate slice; order is first-seen newest-first. */
    private Map<UUID,TaskPrompt> loadPrompts(EventScope scope,List<StoredEvent> candidates){
        var ids=new LinkedHashSet<UUID>();
        for(StoredEvent stored:candidates)if(stored.event().taskId()!=null)ids.add(stored.event().taskId());
        var prompts=new LinkedHashMap<UUID,TaskPrompt>();
        if(ids.isEmpty())return prompts;
        var placeholders=String.join(",",Collections.nCopies(ids.size(),"?"));
        var args=new ArrayList<Object>(ids.size()+2);
        args.add(scope.actorId());args.add(scope.sessionId());args.addAll(ids);
        jdbc.query("select task_id,text,created_at from tasks where actor_id=? and session_id=? and task_id in ("+placeholders+")",
            rs->{var id=rs.getObject("task_id",UUID.class);prompts.put(id,new TaskPrompt(id,scope.sessionId(),rs.getString("text"),rs.getTimestamp("created_at").toInstant()));},
            args.toArray());
        return prompts;
    }
    /** Exact serialized size of a trial page. The real cursor is unknown while measuring, so the
     * longest possible decimal cursor is substituted instead: the measured size is then >= the final
     * response, so a prefix that fits here can never exceed the budget once the cursor is written. */
    private static int measure(List<StoredEvent> keptNewestFirst,Map<UUID,TaskPrompt> prompts,long floor,long last,JsonMapper mapper){
        return mapper.writeValueAsBytes(build(keptNewestFirst,prompts,Long.toString(Long.MAX_VALUE),floor,last)).length;
    }
    /** Final page: sizes the kept prefix already, so the cursor query runs exactly once. */
    private Page assemble(EventScope scope,List<StoredEvent> keptNewestFirst,Map<UUID,TaskPrompt> prompts,long floor,long last){
        String nextBefore=null;
        if(!keptNewestFirst.isEmpty()){
            long oldest=keptNewestFirst.getLast().seq();
            if(oldest>0&&Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from events where actor_id=? and session_id=? and seq<?)",Boolean.class,scope.actorId(),scope.sessionId(),oldest)))
                nextBefore=Long.toString(oldest);
        }
        return build(keptNewestFirst,prompts,nextBefore,floor,last);
    }
    /** Ascending events plus the deduped prompts of the kept events, in first-seen (newest) order. */
    private static Page build(List<StoredEvent> keptNewestFirst,Map<UUID,TaskPrompt> prompts,String nextBefore,long floor,long last){
        var tasks=new LinkedHashMap<UUID,TaskPrompt>();
        for(StoredEvent stored:keptNewestFirst){var id=stored.event().taskId();if(id!=null&&prompts.containsKey(id))tasks.putIfAbsent(id,prompts.get(id));}
        var events=new ArrayList<JsonNode>(keptNewestFirst.size());
        for(StoredEvent stored:keptNewestFirst)events.add(EventJsonCodec.toWire(stored));
        Collections.reverse(events);
        return new Page(List.copyOf(events),List.copyOf(tasks.values()),nextBefore,Long.toString(floor),Long.toString(last));
    }
    private IllegalStateException oversizedDiagnostic(EventScope scope,StoredEvent first,Map<UUID,TaskPrompt> prompts){
        long payloadOctets=jdbc.queryForObject("select octet_length(payload::text) from events where seq=?",Long.class,first.seq());
        int promptChars=first.event().taskId()==null?0:Optional.ofNullable(prompts.get(first.event().taskId())).map(prompt->prompt.text().length()).orElse(0);
        return new IllegalStateException("Transcript page exceeded byte budget for a single retained record: seq="
            +first.seq()+", payloadOctets="+payloadOctets+", promptChars="+promptChars+", budget="+RESPONSE_BUDGET);
    }
}
