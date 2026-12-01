package dev.agentsmaster.runner.queue;

import dev.agentsmaster.persistence.TaskRunRepository;
import dev.agentsmaster.persistence.container.ContainerExecutionGate.ClaimGuard;
import java.sql.Connection;
import java.sql.Savepoint;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** One independent container-gate -> task_run -> scan -> reservation/resource transaction. */
public final class JdbcRunQueue implements RunQueue {
    public enum ClaimStatus { CLAIMED, GLOBAL_CONTAINER_BUSY, GLOBAL_CAPACITY_BUSY, SCAN_MORE, ROUND_COMPLETE, NEEDS_CURRENT_EXECUTION_CLAIM }
    public record Skipped(UUID runId,String reason) { }
    private record CurrentHint(Candidate candidate,Progress progress,UUID authorization) {}
    public record ClaimResult(ClaimStatus status,QueueEntry entry,List<Skipped> skipped,CurrentHint hint) {
        public ClaimResult(ClaimStatus status,QueueEntry entry,List<Skipped> skipped){this(status,entry,skipped,null);}
        public ClaimResult { skipped=List.copyOf(skipped); }
    }
    private record Cursor(long sequence,UUID runId) { }
    private record Progress(boolean active,Cursor high,Cursor cursor,long round) { }
    private record Candidate(UUID runId,UUID projectId,UUID conversationId,long sequence,String identity) { }
    private record Reservation(UUID project,UUID conversation,UUID workflow,UUID task,UUID attempt,UUID turn,UUID binding,
        long bindingGeneration,long fenceGeneration,long contractRevision,long fenceContract,String state) { }

    /* Test fixture hook is package-private. Production constructors ALWAYS fail closed for managed
       work until the real Host/BE104 authorizer and atomic fencing protocol are implemented. */
    @FunctionalInterface interface ManagedQualification { boolean qualified(Connection c,UUID runId); }
    private final JdbcTemplate jdbc;
    private final TaskRunRepository runs;
    private final TransactionTemplate transactions;
    private final ClaimGuard claimGuard;
    private final int batchLimit;
    private final ManagedQualification qualification;
    private dev.agentsmaster.runner.uqueued.CurrentExecutionService currentExecution;
    private dev.agentsmaster.runner.workflow.ManagedClaimAuthorizer managed;
    /** Production installation is the exact Q/intent consumer, never a boolean callback. */
    public void managedClaimsWith(dev.agentsmaster.runner.workflow.ManagedClaimAuthorizer actual){if(managed!=null)throw new IllegalStateException("MANAGED_CLAIM_ALREADY_INSTALLED");managed=Objects.requireNonNull(actual);}

    public JdbcRunQueue(JdbcTemplate jdbc,TaskRunRepository runs,TransactionTemplate transactions) {
        this(jdbc,runs,transactions,ClaimGuard.none());
    }
    public JdbcRunQueue(JdbcTemplate jdbc,TaskRunRepository runs,TransactionTemplate transactions,ClaimGuard guard) {
        this(jdbc,runs,transactions,guard,64,(c,id)->false);
    }
    public JdbcRunQueue(JdbcTemplate jdbc,TaskRunRepository runs,TransactionTemplate transactions,ClaimGuard guard,
                        dev.agentsmaster.runner.uqueued.CurrentExecutionService currentExecution) {
        this(jdbc,runs,transactions,guard);
        this.currentExecution=Objects.requireNonNull(currentExecution);currentExecution.bindQueue(this);
    }
    JdbcRunQueue(JdbcTemplate jdbc,TaskRunRepository runs,TransactionTemplate transactions,ClaimGuard guard,
                 int batchLimit,ManagedQualification qualification) {
        this.jdbc=Objects.requireNonNull(jdbc);this.runs=Objects.requireNonNull(runs);
        this.claimGuard=Objects.requireNonNull(guard);this.qualification=Objects.requireNonNull(qualification);
        if(batchLimit<1 || batchLimit>1024)throw new IllegalArgumentException("batchLimit must be 1..1024");
        if(jdbc.getDataSource()==null || !runs.usesDataSource(jdbc.getDataSource()))throw new IllegalArgumentException("claim repositories must share a DataSource");
        this.batchLimit=batchLimit;
        var own=new TransactionTemplate(Objects.requireNonNull(transactions).getTransactionManager());
        own.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);this.transactions=own;
    }

    @Override public List<UUID> projectsWithQueuedRuns() {
        return jdbc.queryForList("select project_id from task_run where state='QUEUED' group by project_id order by min(admission_seq),min(created_at),project_id",UUID.class);
    }
    @Override public Optional<QueueEntry> claimNext(UUID projectId,int maxConcurrentRuns) {
        return Optional.ofNullable(claimNextDetailed(projectId,maxConcurrentRuns).entry());
    }
    public ClaimResult claimNextDetailed(UUID projectId,int maxConcurrentRuns) {
        ClaimResult result=scan(projectId,maxConcurrentRuns);
        List<Skipped> all=new ArrayList<>(result.skipped());
        for(int visited=0;result.hint()!=null && visited<batchLimit;visited++) {
            result=result.hint().authorization()==null?claimManaged(result.hint(),maxConcurrentRuns):claimCurrent(result.hint(),maxConcurrentRuns);all.addAll(result.skipped());
            if(result.status()!=ClaimStatus.SCAN_MORE)break;
            result=scan(projectId,maxConcurrentRuns);all.addAll(result.skipped());
        }
        if(result.entry()!=null&&result.entry().currentExecution()!=null)currentExecution.publish(result.entry().currentExecution());
        return new ClaimResult(result.hint()!=null?ClaimStatus.SCAN_MORE:result.status(),result.entry(),all);
    }
    private ClaimResult scan(UUID projectId,int maxConcurrentRuns) {
        Objects.requireNonNull(projectId,"projectId");
        if(maxConcurrentRuns<1)throw new IllegalArgumentException("maxConcurrentRuns must be at least 1");
        if(TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("claimNext must not be called inside an active transaction; it owns its own short claim");
        return transactions.execute(status->jdbc.execute((ConnectionCallback<ClaimResult>)c->{
            if(c.getAutoCommit() || !TransactionSynchronizationManager.hasResource(jdbc.getDataSource()))
                throw new IllegalStateException("claim requires its own bound DataSource transaction");
            if(!claimGuard.lockAndCheckClaim(c))return result(ClaimStatus.GLOBAL_CONTAINER_BUSY,null,List.of());
            runs.lockTableForClaim();
            if(runs.countOccupyingRuns()>=maxConcurrentRuns)return result(ClaimStatus.GLOBAL_CAPACITY_BUSY,null,List.of());
            Progress progress=lockProgress(projectId);
            if(!progress.active()) {
                Cursor high=highWater(projectId);
                if(high==null)return result(ClaimStatus.ROUND_COMPLETE,null,List.of());
                progress=new Progress(true,high,new Cursor(0,new UUID(0,0)),progress.round()+1);
                storeProgress(projectId,progress);
            }
            List<Skipped> skipped=new ArrayList<>();
            for(int visited=0;visited<batchLimit;visited++) {
                Candidate candidate=nextHead(projectId,progress.cursor(),progress.high());
                if(candidate==null) {
                    storeProgress(projectId,new Progress(false,progress.high(),progress.cursor(),progress.round()));
                    return result(ClaimStatus.ROUND_COMPLETE,null,skipped);
                }
                UUID authorization=currentAuthorization(candidate.runId());
                if("MANAGED".equals(candidate.identity())&&managed!=null)
                    return new ClaimResult(ClaimStatus.NEEDS_CURRENT_EXECUTION_CLAIM,null,skipped,new CurrentHint(candidate,progress,null));
                if(authorization!=null && currentExecution!=null)
                    // Exit this physical transaction without moving the cursor across this head.
                    return new ClaimResult(ClaimStatus.NEEDS_CURRENT_EXECUTION_CLAIM,null,skipped,new CurrentHint(candidate,progress,authorization));
                progress=new Progress(true,progress.high(),new Cursor(candidate.sequence(),candidate.runId()),progress.round());
                if(authorization!=null){skipped.add(new Skipped(candidate.runId(),"UQ_CONSUMER_NOT_INSTALLED"));continue;}
                storeProgress(projectId,progress);
                if("LEGACY".equals(candidate.identity()) && !hasOrdinarySource(candidate)) {
                    skipped.add(new Skipped(candidate.runId(),"LEGACY_SOURCE_MISSING"));continue;
                }
                if(!"LEGACY".equals(candidate.identity())) {
                    Savepoint point=c.setSavepoint();
                    String reason="MANAGED".equals(candidate.identity())
                        ?checkAndConsume(c,candidate):"IDENTITY_UNKNOWN";
                    if(reason!=null) {
                        c.rollback(point);c.releaseSavepoint(point);skipped.add(new Skipped(candidate.runId(),reason));continue;
                    }
                    c.releaseSavepoint(point);
                }
                int changed=jdbc.update("update task_run set state='RUNNING',started_at=now() where run_id=? and state='QUEUED' and stop_requested_at is null",candidate.runId());
                if(changed!=1)throw new IllegalStateException("CLAIM_STATE_CHANGED_UNDER_TABLE_LOCK");
                claimGuard.reserveClaim(c,candidate.runId().toString());
                if(progress.cursor().equals(progress.high()))
                    storeProgress(projectId,new Progress(false,progress.high(),progress.cursor(),progress.round()));
                return result(ClaimStatus.CLAIMED,new QueueEntry(candidate.runId(),candidate.projectId(),candidate.conversationId(),candidate.sequence()),skipped);
            }
            return result(ClaimStatus.SCAN_MORE,null,skipped);
        }));
    }
    private UUID currentAuthorization(UUID run){
        return jdbc.queryForObject("select wf_uq_authorization(?)",UUID.class,run);
    }
    private ClaimResult claimCurrent(CurrentHint hint,int maxConcurrentRuns){
        Candidate expected=hint.candidate();
        dev.agentsmaster.persistence.uqueued.FixedQueuedRecordVerifier.Prepared prepared=null;
        String rejected=null;
        try{prepared=currentExecution.prepareClaim(expected.runId());}
        catch(dev.agentsmaster.persistence.uqueued.CurrentExecutionFailure failure){rejected=failure.getMessage();}
        final var input=prepared;final String reason=rejected;
        try {
            return currentExecution.claimTransaction(expected.projectId(),expected.runId(),prefix->jdbc.execute((ConnectionCallback<ClaimResult>)c->{
                if(!claimGuard.lockAndCheckClaim(c))return result(ClaimStatus.GLOBAL_CONTAINER_BUSY,null,List.of());
                runs.lockTableForClaim();
                if(runs.countOccupyingRuns()>=maxConcurrentRuns)return result(ClaimStatus.GLOBAL_CAPACITY_BUSY,null,List.of());
                Progress progress=lockProgress(expected.projectId());
                if(!progress.equals(hint.progress()))return result(ClaimStatus.SCAN_MORE,null,List.of());
                Candidate actual=nextHead(expected.projectId(),progress.cursor(),progress.high());
                if(!expected.equals(actual)||!hint.authorization().equals(currentAuthorization(expected.runId())))
                    return result(ClaimStatus.SCAN_MORE,null,List.of());
                var handle=input==null?null:currentExecution.consume(prefix,expected.runId(),hint.authorization(),input);
                Progress advanced=new Progress(true,progress.high(),new Cursor(expected.sequence(),expected.runId()),progress.round());
                storeProgress(expected.projectId(),advanced);
                if(handle==null)return result(ClaimStatus.SCAN_MORE,null,List.of(new Skipped(expected.runId(),reason==null?"UQ_GRANT_INELIGIBLE":reason)));
                claimGuard.reserveClaim(c,expected.runId().toString());
                if(advanced.cursor().equals(advanced.high()))storeProgress(expected.projectId(),new Progress(false,advanced.high(),advanced.cursor(),advanced.round()));
                return result(ClaimStatus.CLAIMED,new QueueEntry(expected.runId(),expected.projectId(),expected.conversationId(),expected.sequence(),handle),List.of());
            }));
        }catch(RuntimeException unknown){currentExecution.abandonUnpublished(expected.runId());throw unknown;}
    }
    private static ClaimResult result(ClaimStatus s,QueueEntry e,List<Skipped> skipped){return new ClaimResult(s,e,skipped);}
    private ClaimResult claimManaged(CurrentHint hint,int maximum){
        var candidate=hint.candidate();dev.agentsmaster.runner.workflow.ManagedClaimAuthorizer.Prepared prepared=null;
        try{prepared=managed.prepare(candidate.runId());}catch(Exception unavailable){/* No IO under scan/claim locks; failure remains an unclaimed FIFO head. */}
        final var observed=prepared;
        return transactions.execute(status->{managed.claimPrefix(candidate.projectId());return jdbc.execute((ConnectionCallback<ClaimResult>)c->{
            if(!claimGuard.lockAndCheckClaim(c))return result(ClaimStatus.GLOBAL_CONTAINER_BUSY,null,List.of());
            runs.lockTableForClaim();if(runs.countOccupyingRuns()>=maximum)return result(ClaimStatus.GLOBAL_CAPACITY_BUSY,null,List.of());
            Progress progress=lockProgress(candidate.projectId());if(!progress.equals(hint.progress())||!candidate.equals(nextHead(candidate.projectId(),progress.cursor(),progress.high())))return result(ClaimStatus.SCAN_MORE,null,List.of());
            String reason;dev.agentsmaster.persistence.workflow.ManagedExecutionRepository.ClaimHandle handle=null;
            Savepoint savepoint=c.setSavepoint();
            try{reason=observed==null?"CAPABILITY_UNVERIFIED":checkAndConsume(c,candidate,observed);if(reason==null)handle=managed.consume(candidate.runId(),observed);}
            catch(dev.agentsmaster.persistence.workflow.ManagedExecutionRepository.ClaimUnavailable unavailable){c.rollback(savepoint);reason=unavailable.reason();}
            finally{c.releaseSavepoint(savepoint);}
            var next=new Progress(true,progress.high(),new Cursor(candidate.sequence(),candidate.runId()),progress.round());
            if(reason!=null){storeProgress(candidate.projectId(),next);return result(ClaimStatus.SCAN_MORE,null,List.of(new Skipped(candidate.runId(),reason)));}
            if(jdbc.update("update task_run set state='RUNNING',started_at=now() where run_id=? and state='QUEUED' and stop_requested_at is null",candidate.runId())!=1)throw new IllegalStateException("MANAGED_CLAIM_STATE_CHANGED");
            claimGuard.reserveClaim(c,candidate.runId().toString());
            storeProgress(candidate.projectId(),next.cursor().equals(next.high())?new Progress(false,next.high(),next.cursor(),next.round()):next);
            return result(ClaimStatus.CLAIMED,new QueueEntry(candidate.runId(),candidate.projectId(),candidate.conversationId(),candidate.sequence(),null,handle),List.of());
        });});
    }

    /* Plain reads under the existing task_run table lock. Source deletion requires that
       table lock and the project lifecycle lock; do not lock guard/workflow here. */
    private boolean hasOrdinarySource(Candidate c) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists(select 1 from wf_run_identity i
              join wf_run_legacy_source s on s.run_id=i.run_id and s.identity_kind=i.identity_kind
              join wf_host_installation h on h.singleton and h.host_id=s.host_installation_id
              where i.run_id=? and i.identity_kind='LEGACY' and s.project_id=?
                and s.conversation_id=? and s.source_epoch=1)""",
            Boolean.class,c.runId(),c.projectId(),c.conversationId()));
    }

    private Progress lockProgress(UUID project) {
        jdbc.update("insert into wf_claim_scan_progress(project_id) values (?) on conflict do nothing",project);
        return jdbc.queryForObject("select * from wf_claim_scan_progress where project_id=? for update",(r,n)->{
            Long h=r.getObject("high_seq",Long.class);UUID hi=r.getObject("high_run_id",UUID.class);
            return new Progress(r.getBoolean("round_active"),h==null?null:new Cursor(h,hi),
                new Cursor(r.getLong("cursor_seq"),r.getObject("cursor_run_id",UUID.class)),r.getLong("round_number"));},project);
    }
    private void storeProgress(UUID project,Progress p) {
        jdbc.update("update wf_claim_scan_progress set round_active=?,high_seq=?,high_run_id=?,cursor_seq=?,cursor_run_id=?,round_number=? where project_id=?",
            p.active(),p.high()==null?null:p.high().sequence(),p.high()==null?null:p.high().runId(),p.cursor().sequence(),p.cursor().runId(),p.round(),project);
    }
    private Cursor highWater(UUID project) {
        var rows=jdbc.query("select admission_seq,run_id from task_run where project_id=? and state='QUEUED' order by admission_seq desc,run_id desc limit 1",
            (r,n)->new Cursor(r.getLong(1),r.getObject(2,UUID.class)),project);
        return rows.isEmpty()?null:rows.getFirst();
    }
    private Candidate nextHead(UUID project,Cursor cursor,Cursor high) {
        var rows=jdbc.query("""
            select c.run_id,c.project_id,c.conversation_id,c.admission_seq,
              coalesce((select i.identity_kind from wf_run_identity i where i.run_id=c.run_id),'UNKNOWN') identity_kind
            from task_run c where c.project_id=? and c.state='QUEUED' and c.stop_requested_at is null
              and (c.admission_seq,c.run_id)>(?,?) and (c.admission_seq,c.run_id)<=(?,?)
              and not exists(select 1 from task_run h where h.conversation_id=c.conversation_id
                and (h.admission_seq,h.run_id)<(c.admission_seq,c.run_id)
                and (h.state<>'ENDED' or (h.started_at is not null and h.stopped_at is null))
                and not (h.state='STOPPING' and h.started_at is null
                  and coalesce((select i.identity_kind from wf_run_identity i where i.run_id=h.run_id),'UNKNOWN')='LEGACY'
                  and coalesce((select i.identity_kind from wf_run_identity i where i.run_id=c.run_id),'UNKNOWN')='LEGACY'))
              and not exists(select 1 from task_run h where h.conversation_id=c.conversation_id
                and h.started_at is not null and (h.state<>'ENDED' or h.stopped_at is null))
            order by c.admission_seq,c.run_id limit 1""",(r,n)->new Candidate(r.getObject(1,UUID.class),r.getObject(2,UUID.class),
                r.getObject(3,UUID.class),r.getLong(4),r.getString(5)),project,cursor.sequence(),cursor.runId(),high.sequence(),high.runId());
        return rows.isEmpty()?null:rows.getFirst();
    }

    private String checkAndConsume(Connection c,Candidate candidate) {
        return checkAndConsume(c,candidate,null);
    }
    private String checkAndConsume(Connection c,Candidate candidate,dev.agentsmaster.runner.workflow.ManagedClaimAuthorizer.Prepared prepared) {
        var rows=jdbc.query("""
            select project_id,conversation_id,workflow_id,task_id,attempt_id,turn_id,binding_id,
                   binding_generation,fence_generation,contract_revision,fence_contract_revision,state
            from wf_claim_reservation where run_id=? for update""",(r,n)->new Reservation(
                r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getObject(3,UUID.class),r.getObject(4,UUID.class),
                r.getObject(5,UUID.class),r.getObject(6,UUID.class),r.getObject(7,UUID.class),r.getLong(8),r.getLong(9),
                r.getLong(10),r.getLong(11),r.getString(12)),candidate.runId());
        if(rows.isEmpty())return "RESERVATION_MISSING";
        Reservation r=rows.getFirst();
        if(!candidate.projectId().equals(r.project()) || !candidate.conversationId().equals(r.conversation()))return "SCOPE_MISMATCH";
        if("REVOKED".equals(r.state()))return "RESERVATION_REVOKED";
        if("PENDING".equals(r.state()))return "RESERVATION_PENDING";
        if(!"RESERVED".equals(r.state()))return "RESERVATION_ALREADY_CONSUMED";
        // Re-read the wall clock after acquiring the reservation row: a transaction may
        // have waited on that row longer than the lease. Transaction-start now() is unsafe.
        if(!Boolean.TRUE.equals(jdbc.queryForObject("select expires_at>clock_timestamp() from wf_claim_reservation where run_id=?",Boolean.class,candidate.runId())))
            return "EXPIRED_BEFORE_CLAIM";
        if(r.bindingGeneration()!=r.fenceGeneration())return "STALE_GENERATION";
        if(r.contractRevision()!=r.fenceContract())return "STALE_CONTRACT";
        boolean identity=Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists(select 1 from wf_turn t join wf_attempt a on a.attempt_id=t.attempt_id
              join wf_workflow w on w.workflow_id=a.workflow_id
              where t.run_id=? and t.turn_id=? and t.attempt_id=? and a.task_id=? and a.workflow_id=?
                and a.binding_id=? and a.binding_generation=? and w.project_id=?)""",Boolean.class,
            candidate.runId(),r.turn(),r.attempt(),r.task(),r.workflow(),r.binding(),r.bindingGeneration(),r.project()));
        if(!identity)return "FIXED_RUN_IDENTITY_MISMATCH";
        if(prepared==null){if(!qualification.qualified(c,candidate.runId()))return "CAPABILITY_UNVERIFIED";}
        else managed.requireLocked(candidate.runId(),prepared);
        var resources=jdbc.queryForList("select resource_key from wf_claim_reservation_resource where run_id=? order by resource_key collate \"C\"",String.class,candidate.runId());
        for(String key:resources) {
            var holders=jdbc.query("select holder_run_id from wf_claim_resource where resource_key=? for update",(rs,n)->Optional.ofNullable(rs.getObject(1,UUID.class)),key);
            if(holders.isEmpty())return "RESOURCE_MISSING";
            if(holders.getFirst().isPresent())return "RESOURCE_BUSY";
        }
        for(String key:resources)if(jdbc.update("update wf_claim_resource set holder_run_id=?,holder_project_id=? where resource_key=? and holder_run_id is null",candidate.runId(),candidate.projectId(),key)!=1)
            throw new IllegalStateException("RESOURCE_CHANGED_UNDER_LOCK");
        if(jdbc.update("update wf_claim_reservation set state='CONSUMED',consumed_at=now() where run_id=? and state='RESERVED'",candidate.runId())!=1)
            throw new IllegalStateException("RESERVATION_CHANGED_UNDER_LOCK");
        return null;
    }
}
