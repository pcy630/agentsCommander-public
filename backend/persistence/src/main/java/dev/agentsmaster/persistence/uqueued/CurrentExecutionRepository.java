package dev.agentsmaster.persistence.uqueued;

import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.workflow.authority.*;
import java.sql.Connection;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.*;
import tools.jackson.databind.JsonNode;

/** Transaction-prefix authority and one-process, one-winner execution capabilities. */
public final class CurrentExecutionRepository {
    private final JdbcTemplate jdbc; private final DataSource ds; private final UUID executor=UUID.randomUUID();
    private final Map<UUID,ClaimHandle> handles=new ConcurrentHashMap<>();
    public CurrentExecutionRepository(JdbcTemplate jdbc){this.jdbc=Objects.requireNonNull(jdbc);ds=Objects.requireNonNull(jdbc.getDataSource());}
    public static final class Prefix {
        private final CurrentExecutionRepository owner; private final CurrentTransactionConnection tx;
        private final UUID project,actor,host; private final UUID marker=UUID.randomUUID(); private final long generation; private final VerifiedHostAuthority authority;
        private boolean active=true;
        private Prefix(CurrentExecutionRepository owner,CurrentTransactionConnection tx,UUID project,UUID actor,long generation,UUID host,VerifiedHostAuthority authority){
            this.owner=owner;this.tx=tx;this.project=project;this.actor=actor;this.generation=generation;this.host=host;this.authority=authority;
        }
    }
    public static final class ClaimHandle {
        private final CurrentExecutionRepository owner; private final UUID run,project,conversation,authorization,token,executor;
        private final long seq; private final AtomicBoolean dispatch=new AtomicBoolean(),launch=new AtomicBoolean(),send=new AtomicBoolean();
        private volatile boolean committed,failed,published;
        private ClaimHandle(CurrentExecutionRepository owner,UUID run,UUID project,UUID conversation,long seq,UUID authorization,UUID token){
            this.owner=owner;this.run=run;this.project=project;this.conversation=conversation;this.seq=seq;this.authorization=authorization;this.token=token;this.executor=owner.executor;
        }
        public UUID runId(){return run;} public UUID projectId(){return project;} public UUID conversationId(){return conversation;}
        public long admissionSeq(){return seq;}
        @Override public String toString(){return "CurrentExecutionClaim[opaque]";}
    }
    public enum ActionReservation { ACQUIRED_THIS_CALL,ALREADY_ACQUIRED,REVOKED_OR_INELIGIBLE,COMMIT_UNKNOWN }
    public record Receipt(UUID authorizationId,UUID runId,UUID projectId,UUID conversationId,Instant issuedAt,Instant revokedAt,String state,String requestSha256){}
    public Prefix beginRequest(CurrentTransactionConnection tx,UUID project,HostSessionAuthority verifier,AuthenticatedServerSessionRef session){
        return begin(tx,project,Objects.requireNonNull(verifier),Objects.requireNonNull(session));
    }
    public Prefix beginBackground(CurrentTransactionConnection tx,UUID project){return begin(tx,project,null,null);}
    private Prefix begin(CurrentTransactionConnection tx,UUID project,HostSessionAuthority verifier,AuthenticatedServerSessionRef session){
        if(!tx.boundTo(ds))throw failure(503,"UQ_FOREIGN_TRANSACTION");
        new ConversationRepository(jdbc).lockProjectLifecycle(project);
        VerifiedHostAuthority auth=null; UUID actor;long gen;
        if(verifier!=null){auth=verifier.verify(tx,session);auth.requireActiveIn(tx);actor=auth.actorId();gen=auth.currentCredentialGeneration();}
        else {
            var admins=jdbc.query("select actor_id,credential_generation from console_administrator where singleton for share",(r,n)->new Object[]{r.getObject(1,UUID.class),r.getLong(2)});
            if(admins.size()!=1)throw failure(503,"UQ_ADMIN_UNAVAILABLE");actor=(UUID)admins.getFirst()[0];gen=(Long)admins.getFirst()[1];
        }
        UUID host=jdbc.queryForObject("select wf_lock_ordinary_installation()",UUID.class);
        if(host==null)throw failure(503,"UQ_INSTALLATION_UNAVAILABLE");
        Prefix prefix=new Prefix(this,tx,project,actor,gen,host,auth);
        jdbc.query("select pg_advisory_xact_lock(hashtextextended(?,48))",(org.springframework.jdbc.core.ResultSetExtractor<Void>)r->null,"uq-prefix:"+prefix.marker);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){@Override public void afterCompletion(int status){prefix.active=false;}});
        return prefix;
    }
    private void require(Prefix p){
        if(p==null||p.owner!=this||!p.active||!p.tx.boundTo(ds)||CurrentTransactionConnection.capture(ds).connection()!=p.tx.connection())throw failure(503,"UQ_PREFIX_INACTIVE");
        if(!Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from pg_locks where pid=pg_backend_pid() and locktype='advisory' and granted and objsubid=1 and classid=((hashtextextended(?,48)>>32)&4294967295)::oid and objid=(hashtextextended(?,48)&4294967295)::oid)",Boolean.class,"uq-prefix:"+p.marker,"uq-prefix:"+p.marker)))
            throw new HostAuthorityFailure.TransactionIntegrityFailure("UQ_PREFIX_LOCK_RELEASED");
        if(p.authority!=null)p.authority.requireActiveIn(p.tx);
    }
    public UUID projectOf(UUID run){
        var rows=jdbc.queryForList("select project_id from task_run where run_id=?",UUID.class,run);
        if(rows.size()!=1)throw failure(404,"UQ_RUN_NOT_FOUND");return rows.getFirst();
    }
    private void lock(Prefix p,UUID run){
        require(p);
        var rows=jdbc.query("select conversation_id from task_run where run_id=? and project_id=? for update",(r,n)->r.getObject(1,UUID.class),run,p.project);
        if(rows.size()!=1)throw failure(404,"UQ_RUN_NOT_FOUND");
        var conv=jdbc.queryForList("select conversation_id from conversation where conversation_id=? and project_id=? and deleted_at is null and not archived for update",UUID.class,rows.getFirst(),p.project);
        if(conv.size()!=1)throw failure(404,"UQ_CONVERSATION_NOT_VISIBLE");
    }
    public Receipt issue(Prefix p,UUID run,UUID authorization,long revision,String requestSha,FixedQueuedRecordVerifier.Prepared prepared){
        require(p);if(p.authority==null)throw failure(503,"UQ_REAL_REQUEST_AUTHORITY_REQUIRED");lock(p,run);
        if(revision!=0||requestSha==null)throw failure(409,"UQ_REQUEST_CONFIRMATION_MISMATCH");
        var existing=find(run);
        if(existing.isPresent()){
            Receipt old=existing.get();if(!old.authorizationId().equals(authorization)||!old.requestSha256().equals(requestSha))throw failure(409,"UQ_REISSUE_FORBIDDEN");
            if(!Boolean.TRUE.equals(jdbc.queryForObject("select actor_id=? and credential_generation=? and host_id=? from wf_uq_grant where run_id=?",Boolean.class,p.actor,p.generation,p.host,run)))throw failure(409,"UQ_ISSUER_CHANGED");
            return old;
        }
        if(prepared==null||!run.equals(prepared.runId())||!prepared.requestSha256().equals(requestSha))throw failure(409,"UQ_REQUEST_CONFIRMATION_MISMATCH");
        jdbc.query("select wf_uq_issue(?,?,?,?,?,cast(? as jsonb),?,cast(? as jsonb))",(org.springframework.jdbc.core.ResultSetExtractor<Void>)r->null,
            run,Objects.requireNonNull(authorization),p.actor,p.generation,p.host,prepared.binding().toString(),requestSha,prepared.evidence().toString());
        require(p);return find(run).orElseThrow();
    }
    public Receipt revoke(Prefix p,UUID run,UUID authorization){
        require(p);if(p.authority==null)throw failure(503,"UQ_REAL_REQUEST_AUTHORITY_REQUIRED");lock(p,run);
        Receipt old=find(run).orElseThrow(()->failure(404,"UQ_AUTHORIZATION_NOT_FOUND"));
        if(!old.authorizationId().equals(authorization))throw failure(404,"UQ_AUTHORIZATION_NOT_FOUND");
        if("SEND_COMMITTED".equals(old.state()))throw failure(409,"UQ_ALREADY_SEND_COMMITTED");
        jdbc.query("select wf_uq_revoke(?,?)",(org.springframework.jdbc.core.ResultSetExtractor<Void>)r->null,run,authorization);require(p);return find(run).orElseThrow();
    }
    public Optional<Receipt> find(UUID run){return jdbc.query("select authorization_id,run_id,project_id,conversation_id,issued_at,revoked_at,case when send_committed_at is not null then 'SEND_COMMITTED' when revoked_at is not null then 'REVOKED' when launch_committed_at is not null then 'LAUNCH_COMMITTED' when claimed_at is not null then 'CLAIMED' else 'ISSUED' end,request_sha256 from wf_uq_grant where run_id=?",
        (r,n)->new Receipt(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getObject(3,UUID.class),r.getObject(4,UUID.class),r.getTimestamp(5).toInstant(),r.getTimestamp(6)==null?null:r.getTimestamp(6).toInstant(),r.getString(7),r.getString(8)),run).stream().findFirst();}
    public boolean hasGrant(UUID run){return Boolean.TRUE.equals(jdbc.queryForObject("select wf_uq_requires_handle(?)",Boolean.class,run));}
    /** Queue must already own ClaimGuard, task table and exact next-head scan under this prefix. */
    public ClaimHandle consume(Prefix p,UUID run,UUID authorization,FixedQueuedRecordVerifier.Prepared prepared){
        lock(p,run);if(!run.equals(prepared.runId()))throw failure(409,"UQ_PREPARED_RUN_MISMATCH");
        UUID token=jdbc.queryForObject("select wf_uq_claim(?,?,?,cast(? as jsonb))",UUID.class,run,authorization,executor,prepared.binding().toString());
        if(token==null)return null;
        JsonNode b=prepared.binding();ClaimHandle h=new ClaimHandle(this,run,p.project,UUID.fromString(b.path("conversationId").asString()),b.path("admissionSeq").asLong(),authorization,token);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
            @Override public void afterCommit(){h.committed=true;if(handles.putIfAbsent(run,h)!=null){h.failed=true;throw new IllegalStateException("UQ_DUPLICATE_PROCESS_CLAIM");}}
            @Override public void afterCompletion(int status){if(status!=STATUS_COMMITTED)h.failed=true;}
        });return h;
    }
    public boolean owns(ClaimHandle h){return h!=null&&h.owner==this&&h.executor.equals(executor)&&h.committed&&!h.failed&&handles.get(h.run)==h;}
    public void publishForRun(UUID run){ClaimHandle h=handles.get(run);if(h!=null&&!h.published)publish(h);}
    public void publish(ClaimHandle h){if(!owns(h))throw failure(503,"UQ_CLAIM_NOT_KNOWN_COMMITTED");h.published=true;}
    public void abandonUnpublished(UUID run){ClaimHandle h=handles.get(run);if(h!=null&&!h.published){h.failed=true;handles.remove(run,h);}}
    public boolean tryOwnDispatch(ClaimHandle h,UUID run,UUID project,UUID conversation,long seq){
        return owns(h)&&h.published&&h.run.equals(run)&&h.project.equals(project)&&h.conversation.equals(conversation)&&h.seq==seq&&h.dispatch.compareAndSet(false,true);
    }
    public void invalidate(ClaimHandle h){if(h!=null&&h.owner==this)h.failed=true;}
    public ActionReservation reserveLaunch(ClaimHandle h,FixedQueuedRecordVerifier.Prepared p){return reserve(h,p,false);}
    public ActionReservation reserveSend(ClaimHandle h,FixedQueuedRecordVerifier.Prepared p){return reserve(h,p,true);}
    private ActionReservation reserve(ClaimHandle h,FixedQueuedRecordVerifier.Prepared p,boolean send){
        if(!owns(h)||!h.dispatch.get())return ActionReservation.REVOKED_OR_INELIGIBLE;
        if(!(send?h.send:h.launch).compareAndSet(false,true))return ActionReservation.ALREADY_ACQUIRED;
        Prefix prefix=beginBackground(CurrentTransactionConnection.capture(ds),h.project);lock(prefix,h.run);
        String result=jdbc.queryForObject("select wf_uq_reserve(?,?,?, ?,cast(? as jsonb))",String.class,h.run,h.token,h.executor,send?"SEND":"LAUNCH",p.binding().toString());
        ActionReservation reservation=ActionReservation.valueOf(result);
        if(reservation!=ActionReservation.ACQUIRED_THIS_CALL)h.failed=true;return reservation;
    }
    public boolean recordNativeSession(ClaimHandle h,String nativeRef){
        if(!owns(h)||nativeRef==null||nativeRef.isBlank()||nativeRef.length()>400)return false;
        Prefix p=beginBackground(CurrentTransactionConnection.capture(ds),h.project);lock(p,h.run);
        String json=tools.jackson.databind.node.JsonNodeFactory.instance.textNode(nativeRef).toString();
        return Boolean.TRUE.equals(jdbc.queryForObject("select wf_uq_session(?,?,?,cast(? as jsonb))",Boolean.class,h.run,h.token,h.executor,json));
    }
    public boolean canAnswer(ClaimHandle h){
        if(!owns(h))return false;Prefix p=beginBackground(CurrentTransactionConnection.capture(ds),h.project);lock(p,h.run);
        return Boolean.TRUE.equals(jdbc.queryForObject("select wf_uq_can_answer(?,?,?)",Boolean.class,h.run,h.token,h.executor));
    }
    public void recordQuestion(ClaimHandle h,Runnable insertion){
        if(!canAnswer(h))return;insertion.run();decision(h,false);
    }
    public boolean decision(ClaimHandle h,boolean resume){
        if(!owns(h))return false;Prefix p=beginBackground(CurrentTransactionConnection.capture(ds),h.project);lock(p,h.run);
        return Boolean.TRUE.equals(jdbc.queryForObject("select wf_uq_decision(?,?,?,?)",Boolean.class,h.run,h.token,h.executor,resume));
    }
    public Optional<ClaimHandle> liveHandle(UUID run){ClaimHandle h=handles.get(run);return owns(h)?Optional.of(h):Optional.empty();}
    public List<UUID> orphanedClaimed(){return jdbc.queryForList("select g.run_id from wf_uq_grant g join task_run t on t.run_id=g.run_id where g.claimed_at is not null and (t.state<>'ENDED' or t.stopped_at is null)",UUID.class).stream().filter(id->{ClaimHandle h=handles.get(id);return h==null||!h.published;}).toList();}
    public void retireStopped(){handles.entrySet().removeIf(e->Boolean.TRUE.equals(jdbc.queryForObject("select not exists(select 1 from task_run where run_id=? and (state<>'ENDED' or stopped_at is null))",Boolean.class,e.getKey())));}
    public static void deleteForProjectInCurrentTransaction(JdbcTemplate jdbc,UUID project){jdbc.query("select wf_uq_delete_project(?)",(org.springframework.jdbc.core.ResultSetExtractor<Void>)r->null,project);}
    private static CurrentExecutionFailure failure(int status,String why){return new CurrentExecutionFailure(status,why);}
}
