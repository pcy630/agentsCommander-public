package dev.agentsmaster.persistence.workflow;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** Admission runs under the workflow lock, before allocating a mailbox sequence or writing a command. */
public final class WorkflowInboxCapacity {
    public record Limits(long workflowCount,long workflowBytes,long recipientCount,long recipientBytes,
                         long oldestSeconds,long stopFreeBytes,long resumeFreeBytes) {
        public Limits {
            if(workflowCount<1 || workflowBytes<1 || recipientCount<1 || recipientBytes<1 ||
                    oldestSeconds<1 || stopFreeBytes<1 || resumeFreeBytes<=stopFreeBytes)
                throw new IllegalArgumentException("Invalid workflow inbox watermarks");
        }
        public static Limits defaults(){return new Limits(1000,10L<<20,250,2621440,86400,64L<<20,128L<<20);}
    }

    private static final int COUNT=1,BYTES=2,AGE=4;
    private final Limits limits;
    private final List<Path> volumes;

    public WorkflowInboxCapacity(Limits limits,List<Path> volumes) {
        this.limits=java.util.Objects.requireNonNull(limits);
        this.volumes=List.copyOf(volumes);
    }

    private record Pending(long workflowCount,long workflowBytes,long recipientCount,long recipientBytes,double oldestSeconds) {}
    private record Axis(boolean rejects,boolean deniedLatch,boolean acceptedLatch) {}

    /** A rejected oversized input cannot keep a backlog at or below low water closed. */
    private static Axis axis(long current,long addition,long high,boolean latched) {
        boolean aboveLow=current>high/2;
        boolean rejects=addition>high-current || (latched && aboveLow);
        return new Axis(rejects,rejects && aboveLow,!rejects && addition==high-current);
    }
    private static int flag(boolean condition,int bit){return condition?bit:0;}
    private static int flags(boolean admitted,Axis count,Axis bytes) {
        return flag(admitted?count.acceptedLatch():count.deniedLatch(),COUNT) |
               flag(admitted?bytes.acceptedLatch():bytes.deniedLatch(),BYTES);
    }

    boolean admit(JdbcTemplate jdbc,UUID host,UUID workflow,UUID binding,long incomingBytes) {
        // Serialize the installation's free-space observation and latch with ordinary commits across workflows.
        // Cancellation, question answers and native terminal writes never acquire this lock.
        jdbc.queryForList("select pg_advisory_xact_lock(hashtextextended(?,0))","workflow-inbox-storage:"+host);
        long usable=Long.MAX_VALUE;
        try {
            for(Path volume:volumes)usable=Math.min(usable,Files.getFileStore(volume).getUsableSpace());
        } catch(IOException | SecurityException unavailable) {
            throw new WorkflowMailboxStore.Conflict("STORAGE_UNAVAILABLE",null,null);
        }
        Map<String,Integer> old=new HashMap<>();
        jdbc.query("""
            select scope_kind,flags from wf_inbox_pressure where
              (scope_kind='WORKFLOW' and scope_id=?) or (scope_kind='RECIPIENT' and scope_id=?)
              or (scope_kind='STORAGE' and scope_id=?)
            """,rs->{old.put(rs.getString(1),rs.getInt(2));},workflow,binding,host);
        int wf=old.getOrDefault("WORKFLOW",0),recipient=old.getOrDefault("RECIPIENT",0),storage=old.getOrDefault("STORAGE",0);
        Pending used=jdbc.queryForObject("""
            select count(*),coalesce(sum(octet_length(convert_to(v.body,'UTF8'))),0),
              count(*) filter (where q.binding_id=?),
              coalesce(sum(octet_length(convert_to(v.body,'UTF8'))) filter (where q.binding_id=?),0),
              coalesce(extract(epoch from statement_timestamp()-min(l.created_at)),0)
            from wf_queue_slot q join wf_message_version v on v.message_id=q.message_id
              join wf_logical_message l on l.logical_message_id=q.logical_message_id
            where q.workflow_id=? and q.queue_state in ('QUEUED','CLAIMED')
            """,(rs,n)->new Pending(rs.getLong(1),rs.getLong(2),rs.getLong(3),rs.getLong(4),rs.getDouble(5)),binding,binding,workflow);
        Axis wc=axis(used.workflowCount(),1,limits.workflowCount(),(wf&COUNT)!=0);
        Axis wb=axis(used.workflowBytes(),incomingBytes,limits.workflowBytes(),(wf&BYTES)!=0);
        Axis rc=axis(used.recipientCount(),1,limits.recipientCount(),(recipient&COUNT)!=0);
        Axis rb=axis(used.recipientBytes(),incomingBytes,limits.recipientBytes(),(recipient&BYTES)!=0);
        boolean age=used.oldestSeconds()>=limits.oldestSeconds() || ((wf&AGE)!=0 && used.oldestSeconds()>limits.oldestSeconds()/2.0);
        boolean disk=usable<(storage==0?limits.stopFreeBytes():limits.resumeFreeBytes());
        boolean admitted=!(wc.rejects() || wb.rejects() || rc.rejects() || rb.rejects() || age || disk);
        persist(jdbc,"WORKFLOW",workflow,workflow,wf,flags(admitted,wc,wb)|flag(age,AGE));
        persist(jdbc,"RECIPIENT",binding,workflow,recipient,flags(admitted,rc,rb));
        persist(jdbc,"STORAGE",host,null,storage,flag(disk,1));
        return admitted;
    }

    private static void persist(JdbcTemplate jdbc,String kind,UUID id,UUID workflow,int previous,int next) {
        if(next==previous)return;
        if(next==0) {
            jdbc.update("delete from wf_inbox_pressure where scope_kind=? and scope_id=?",kind,id);
        } else {
            jdbc.update("""
                insert into wf_inbox_pressure(scope_kind,scope_id,workflow_id,flags) values(?,?,?,?)
                on conflict(scope_kind,scope_id) do update set flags=excluded.flags
                """,kind,id,workflow,next);
        }
    }
}
