package dev.agentsmaster.persistence;

import dev.agentsmaster.adapter_api.*;
import dev.agentsmaster.domain.*;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Durable approvals. Every mutation locks session, task, then request, before the shared event clock. */
public final class PendingRequestRepository {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    public record Request(UUID requestId,UUID taskId,long runtimeEpoch,String kind,String status,JsonNode payload){}
    public record Incoming(UUID actorId,UUID sessionId,UUID taskId,UUID runtimeId,long epoch,String thread,String turn,String nativeId,String kind,JsonNode payload,boolean supported){}
    public record Delivery(UUID requestId,UUID commandId,UUID actorId,UUID sessionId,UUID taskId,UUID runtimeId,long epoch,String nativeId,JsonNode answer){}
    private final JdbcTemplate jdbc;private final TransactionTemplate tx;private final EventWriter events;
    public PendingRequestRepository(JdbcTemplate jdbc,TransactionTemplate tx,EventWriter events){this.jdbc=jdbc;this.tx=tx;this.events=events;}
    public UUID register(Incoming input){
        return register(input,null);
    }
    /**
     * Registers one pending request, optionally carrying the dispatch attempt's frozen turn correlation.
     * A NATIVE_TURN correlation is stored as the bare native token; a CLIENT_JSON_RPC correlation (a
     * T06 producer) must arrive already JSON-encoded so the number {@code 0} and the string {@code "0"}
     * stay distinct at rest. The correlation is never merged across origins; a null correlation is the
     * pre-T05 shape and stays legal.
     *
     * <p>The schema-legacy NOT NULL {@code native_turn_id} column stores the row's <em>effective</em>
     * turn token: the native turn id for a native transport, and — because ACP has no native turn id —
     * the same JSON-encoded correlation as {@code turn_correlation_id} for a client-correlated one.
     * The origin is never merged into either column; it stays on the owning dispatch attempt, and every
     * liveness check compares through {@code coalesce(native_turn_id, turn_correlation_id)} — the same
     * rule {@code claimCancellation} already applies to dispatch attempts.</p>
     */
    public UUID register(Incoming input, TurnIdentity turnIdentity){
        if(input.nativeId()==null||input.nativeId().length()>202||input.kind()==null||input.kind().length()>200||JSON.writeValueAsBytes(input.payload()).length>24000)throw new IllegalArgumentException("Request budget exceeded");
        JsonNode id=JSON.readTree(input.nativeId());if(!id.isString()&&!id.isIntegralNumber())throw new IllegalArgumentException("Invalid native ID");
        String effectiveTurn=turnIdentity==null?input.turn():turnIdentity.correlationId();
        // The effective turn token is stored in a bounded column; an unbounded one is refused here instead
        // of surfacing as a database error halfway through the registration transaction.
        if(effectiveTurn!=null&&(effectiveTurn.isBlank()||effectiveTurn.length()>200))throw new IllegalArgumentException("Request budget exceeded");
        String origin=turnIdentity==null?null:turnIdentity.origin().name();
        String correlation=turnIdentity==null?null:turnIdentity.correlationId();
        return tx.execute(s->{
            lock(input.actorId(),input.sessionId(),input.taskId());
            if(jdbc.queryForObject("select count(*) from runtime_bindings where runtime_id=? and actor_id=? and session_id=? and task_id=? and epoch=?",Integer.class,input.runtimeId(),input.actorId(),input.sessionId(),input.taskId(),input.epoch())!=1)throw new RepositoryException(ErrorCode.STALE_RUNTIME_EPOCH);
            if(!live(input.runtimeId(),input.epoch(),input.taskId(),input.thread(),effectiveTurn,origin,correlation))throw new RepositoryException(ErrorCode.STALE_RUNTIME_EPOCH);
            var prior=jdbc.query("select request_id from pending_requests where runtime_id=? and runtime_epoch=? and native_request_id=?",(rs,n)->rs.getObject(1,UUID.class),input.runtimeId(),input.epoch(),input.nativeId());
            if(!prior.isEmpty())return prior.getFirst();
            if(jdbc.queryForObject("select count(*) from pending_requests where runtime_id=? and status in ('pending','unsupported','response_queued','dispatching','unknown')",Integer.class,input.runtimeId())>=32)throw new IllegalStateException("Pending request budget exceeded");
            UUID request=UUID.randomUUID();String status=input.supported()?"pending":"unsupported";
            jdbc.update("insert into pending_requests(request_id,actor_id,session_id,task_id,runtime_id,runtime_epoch,native_request_id,native_thread_id,native_turn_id,kind,payload,status,turn_correlation_id) values (?,?,?,?,?,?,?,?,?,?,?::jsonb,?,?)",request,input.actorId(),input.sessionId(),input.taskId(),input.runtimeId(),input.epoch(),input.nativeId(),input.thread(),effectiveTurn,input.kind(),input.payload().toString(),status,correlation);
            var task=new TaskRepository(jdbc).get(input.actorId(),input.taskId());
            if(task.state()==TaskState.RUNNING)new TaskRepository(jdbc).transition(input.actorId(),input.taskId(),new TaskSignal(SignalType.WAIT,input.epoch(),null),events);
            event(input.sessionId(),input.taskId(),request,null,status);
            return request;
        });
    }
    public List<Request> list(EventScope scope){
        JdbcEventReader.authorize(jdbc,scope);
        return owned(jdbc,scope);
    }
    /** Caller may use its existing repeatable-read snapshot transaction. */
    public static List<Request> owned(JdbcTemplate jdbc,EventScope scope){
        String filter=scope.sessionId()==null?"actor_id=?":"actor_id=? and session_id=?";
        Object[] args=scope.sessionId()==null?new Object[]{scope.actorId()}:new Object[]{scope.actorId(),scope.sessionId()};
        return jdbc.query("select request_id,task_id,runtime_epoch,kind,status,payload from pending_requests where "+filter+" and status not in ('responded','stale','expired') and runtime_id in (select runtime_id from runtime_bindings where status<>'STOPPED') order by created_at,request_id",(rs,n)->new Request(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),rs.getLong(3),rs.getString(4),rs.getString(5),JSON.readTree(rs.getString(6))),args);
    }
    public CommandReceipt answer(UUID actor,UUID request,long epoch,String key,JsonNode answer){
        RequestLimits.id(actor);RequestLimits.id(request);RequestLimits.key(key);
        if(answer==null||!answer.isObject()||JSON.writeValueAsBytes(answer).length>16000)throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        String canonical=CommandIdempotency.json(List.of("answer-v1",request.toString(),epoch,canonical(answer)));
        String hash=CommandIdempotency.hash(canonical);
        return tx.execute(s->{
            var identity=identity(actor,request);lock(actor,identity[0],identity[1]);
            jdbc.query("select request_id from pending_requests where request_id=? for update",rs->{},request);
            var existing=CommandIdempotency.lockAndFind(jdbc,actor,"answer",key,hash);
            if(existing!=null)return new CommandReceipt(existing.commandId(),existing.status());
            var row=jdbc.queryForMap("select * from pending_requests where request_id=? and actor_id=?",request,actor);
            if(row.get("answer_command_id")!=null){
                if(!hash.equals(row.get("answer_hash")))throw new RepositoryException(ErrorCode.IDEMPOTENCY_CONFLICT);
                UUID command=(UUID)row.get("answer_command_id");CommandIdempotency.alias(jdbc,actor,"answer",key,command,hash);return receipt(command);
            }
            if(epoch!=((Number)row.get("runtime_epoch")).longValue()||!row.get("status").equals("pending")&&!row.get("status").equals("unsupported")||!live((UUID)row.get("runtime_id"),epoch,identity[1],(String)row.get("native_thread_id"),(String)row.get("native_turn_id"),null,(String)row.get("turn_correlation_id")))throw new RepositoryException(ErrorCode.STALE_RUNTIME_EPOCH);
            if(row.get("status").equals("unsupported"))throw new RepositoryException(ErrorCode.STATE_CONFLICT);
            validateAnswer((String)row.get("kind"),JSON.readTree(row.get("payload").toString()),answer);
            UUID command=UUID.randomUUID();
            CommandIdempotency.insert(jdbc,command,actor,"answer",key,canonical,identity[1],null);
            if(jdbc.update("update pending_requests set status='response_queued',answer_command_id=?,answer_hash=? where request_id=? and status='pending' and answer_command_id is null",command,hash,request)!=1)throw new RepositoryException(ErrorCode.STATE_CONFLICT);
            event(identity[0],identity[1],request,command,"response_queued");return new CommandReceipt(command,"queued");
        });
    }
    public Optional<Delivery> claim(){
        var candidates=jdbc.query("select request_id,actor_id from pending_requests where status='response_queued' order by created_at,request_id limit 32",(rs,n)->new UUID[]{rs.getObject(1,UUID.class),rs.getObject(2,UUID.class)});
        for(var ids:candidates){var result=tx.execute(s->{
            var identity=identity(ids[1],ids[0]);lock(ids[1],identity[0],identity[1]);
            var rows=jdbc.query("select p.*,c.payload answer from pending_requests p join runtime_bindings r on r.runtime_id=p.runtime_id join commands c on c.command_id=p.answer_command_id where p.request_id=? and p.status='response_queued' for update of p,c",(rs,n)->new Delivery(ids[0],rs.getObject("answer_command_id",UUID.class),ids[1],identity[0],identity[1],rs.getObject("runtime_id",UUID.class),rs.getLong("runtime_epoch"),rs.getString("native_request_id"),JSON.readTree(rs.getString("answer")).get(3)),ids[0]);
            if(rows.isEmpty())return null;var d=rows.getFirst();
            if(!live(d.runtimeId(),d.epoch(),d.taskId(),null,null,null,null)){invalidateRuntime(d.runtimeId());return null;}
            jdbc.update("update pending_requests set status='dispatching' where request_id=?",d.requestId());
            jdbc.update("update commands set status='unknown' where command_id=?",d.commandId());
            event(d.sessionId(),d.taskId(),d.requestId(),d.commandId(),"dispatching");return d;
        });if(result!=null)return Optional.of(result);}
        return Optional.empty();
    }
    public void finish(Delivery d,boolean delivered){tx.executeWithoutResult(s->{
        lock(d.actorId(),d.sessionId(),d.taskId());
        // A cancellation/reconciliation may already have fenced this attempted response.
        boolean valid=live(d.runtimeId(),d.epoch(),d.taskId(),null,null,null,null);
        String status=delivered&&valid?"responded":"unknown";
        if(jdbc.update("update pending_requests set status=? where request_id=? and answer_command_id=? and runtime_id=? and runtime_epoch=? and status='dispatching'",status,d.requestId(),d.commandId(),d.runtimeId(),d.epoch())!=1)return;
        jdbc.update("update commands set status=? where command_id=?",status.equals("responded")?"delivered":"unknown",d.commandId());
        if(status.equals("responded")&&jdbc.queryForObject("select count(*) from pending_requests where task_id=? and status in ('pending','unsupported','response_queued','dispatching','unknown')",Integer.class,d.taskId())==0&&new TaskRepository(jdbc).get(d.actorId(),d.taskId()).state()==TaskState.WAITING_USER)
            new TaskRepository(jdbc).transition(d.actorId(),d.taskId(),new TaskSignal(SignalType.RESUME,d.epoch(),null),events);
        event(d.sessionId(),d.taskId(),d.requestId(),d.commandId(),status);
    });}
    /** Caller holds the session/task lock and transaction, including recovery/terminal transitions. */
    public void invalidateRuntime(UUID runtime){
        if(!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("Request invalidation needs transaction");
        var rows=jdbc.query("select request_id,session_id,task_id,answer_command_id,status from pending_requests where runtime_id=? and status in ('pending','unsupported','response_queued','dispatching') for update",(rs,n)->new Object[]{rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),rs.getObject(3,UUID.class),rs.getObject(4,UUID.class),rs.getString(5)},runtime);
        for(var row:rows){String next=row[4].equals("dispatching")?"unknown":"stale";
            jdbc.update("update pending_requests set status=? where request_id=?",next,row[0]);
            if(row[3]!=null)jdbc.update("update commands set status='unknown' where command_id=?",row[3]);
            event((UUID)row[1],(UUID)row[2],(UUID)row[0],(UUID)row[3],next);
        }
    }
    private UUID[] identity(UUID actor,UUID request){var rows=jdbc.query("select session_id,task_id from pending_requests where request_id=? and actor_id=?",(rs,n)->new UUID[]{rs.getObject(1,UUID.class),rs.getObject(2,UUID.class)},request,actor);if(rows.isEmpty())throw new RepositoryException(ErrorCode.NOT_FOUND);return rows.getFirst();}
    private void lock(UUID actor,UUID session,UUID task){jdbc.query("select session_id from sessions where session_id=? and actor_id=? for update",rs->{},session,actor);jdbc.query("select task_id from tasks where task_id=? and actor_id=? for update",rs->{},task,actor);}
    /**
     * The liveness decision for one pending request against its exact acknowledged attempt. The turn
     * token is compared through the attempt's <em>effective</em> correlation — {@code coalesce(native
     * turn id, frozen correlation)} — so a client-correlated transport matches its JSON-encoded request
     * id even though it has no native turn id at all; a non-null correlation additionally requires the
     * attempt's frozen correlation to agree, and a non-null origin requires the attempt's own origin to
     * be that exact one. Nothing is merged across origins and a null argument skips only its own check.
     */
    private boolean live(UUID runtime,long epoch,UUID task,String thread,String turn,String origin,String correlation){return jdbc.queryForObject("""
        select count(*) from runtime_bindings r join tasks t on t.task_id=r.task_id join sessions s on s.session_id=r.session_id join dispatch_attempts d on d.runtime_id=r.runtime_id
        where r.runtime_id=? and r.epoch=? and r.task_id=? and t.runtime_epoch=r.epoch and r.status='RUNNING' and d.status='ACKNOWLEDGED'
          and t.actor_id=r.actor_id and t.session_id=r.session_id and t.workspace_copy_id=r.workspace_copy_id and t.state_namespace_id=r.state_namespace_id
          and s.actor_id=r.actor_id and s.agent_id=r.agent_id and s.workspace_copy_id=r.workspace_copy_id and s.state_namespace_id=r.state_namespace_id
          and t.state in ('running','waiting_user')
          and (?::text is null or s.native_session_id=?)
          and (?::text is null or coalesce(d.native_turn_id,d.turn_correlation_id)=?)
          and (?::text is null or d.turn_correlation_id=?)
          and (?::text is null or d.turn_identity_origin=?)
        """,Integer.class,runtime,epoch,task,thread,thread,turn,turn,correlation,correlation,origin,origin)==1;}
    private CommandReceipt receipt(UUID command){return jdbc.queryForObject("select status from commands where command_id=?",(rs,n)->new CommandReceipt(command,rs.getString(1)),command);}
    private void event(UUID session,UUID task,UUID request,UUID command,String status){var payload=JSON.createObjectNode().put("requestId",request.toString()).put("status",status);if(command!=null)payload.put("commandId",command.toString());events.append(new EventDraft(UUID.randomUUID(),null,null,session,task,"request.state",Instant.now(),1,"server",payload));}
    private static JsonNode canonical(JsonNode node){if(node.isObject()){var result=JSON.createObjectNode();node.propertyNames().stream().sorted().forEach(k->result.set(k,canonical(node.get(k))));return result;}if(node.isArray()){var result=JSON.createArrayNode();node.forEach(n->result.add(canonical(n)));return result;}return node;}
    private static void validateAnswer(String kind,JsonNode payload,JsonNode answer){
        boolean valid=false;
        if(kind.equals("item/commandExecution/requestApproval")||kind.equals("item/fileChange/requestApproval")){
            valid=answer.size()==1&&answer.path("decision").isString()&&Set.of("accept","acceptForSession","decline","cancel").contains(answer.path("decision").asString());
        }else if(kind.equals("item/tool/requestUserInput")){
            var answers=answer.path("answers");var questions=payload.path("questions");valid=answer.size()==1&&answers.isObject()&&answers.size()==questions.size();
            for(var question:questions){var value=answers.path(question.path("id").asString());valid&=value.isObject()&&value.size()==1&&value.path("answers").isArray()&&value.path("answers").size()<=16;
                Set<String> options=new HashSet<>();for(var option:question.path("options"))options.add(option.path("label").asString());
                for(var text:value.path("answers"))valid&=text.isString()&&!text.asString().isBlank()&&text.asString().length()<=4000&&(options.isEmpty()||question.path("isOther").asBoolean(false)||options.contains(text.asString()));
            }
        }else if(kind.equals("session/request_permission")){
            // The answer selects exactly one of the options this very request offered. Nothing is mapped
            // to accept/decline vocabulary and no option — least of all a permanent allow — is ever
            // chosen for the user; the wire carries the native optionId verbatim.
            var optionId=answer.path("optionId");
            valid=answer.size()==1&&optionId.isString()&&!optionId.asString().isBlank()
                &&optionId.asString().length()<=200&&offeredOptionIds(payload).contains(optionId.asString());
        }
        if(!valid)throw new RepositoryException(ErrorCode.INVALID_REQUEST);
    }
    /** The bounded option ids a projected request actually offered; never an invented or mapped list. */
    private static Set<String> offeredOptionIds(JsonNode payload){
        var ids=new HashSet<String>();
        JsonNode options=payload.path("options");
        if(options.isArray()&&options.size()<=16)for(JsonNode option:options){
            JsonNode id=option.path("optionId");
            if(id.isString()&&!id.asString().isBlank()&&id.asString().length()<=200)ids.add(id.asString());
        }
        return ids;
    }
}
