package dev.agentsmaster.persistence;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.persistence.workflow.authority.AuthenticatedServerSessionRef;
import dev.agentsmaster.persistence.workflow.authority.CurrentTransactionConnection;
import dev.agentsmaster.persistence.workflow.authority.HostAuthorityFailure;
import dev.agentsmaster.persistence.workflow.authority.HostSessionAuthority;
import dev.agentsmaster.persistence.workflow.authority.VerifiedHostAuthority;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Revision-fenced import mutations. No mutation accepts scalar authentication. */
public final class ImportOperationRepository {
    public static final String REQUESTED="REQUESTED",CLONING="CLONING",CLONED="CLONED",REGISTERED="REGISTERED",FAILED="FAILED";
    public record ImportOperation(UUID operationId,String idempotencyKey,UUID projectId,String sourceUrl,
        String branch,String requestedName,String requestedProviderId,String targetDirectory,String attemptDirectory,
        String stage,String failureCode,String failureDetail,UUID conversationId,Instant createdAt,Instant updatedAt,
        long operationRevision,Instant cloneCompletedAt,String cloneCompletedAttempt) {
        public boolean hasCloneFact(){return cloneCompletedAt!=null&&attemptDirectory.equals(cloneCompletedAttempt);}
        public boolean needsRegistration(){return CLONED.equals(stage)||hasCloneFact();}
    }
    public record PreparedRegistration(UUID operationId,long operationRevision,String attemptDirectory,
        String targetDirectory,String physicalDirectory,String projectName) {}
    public static final class RegistrationFailure extends RuntimeException {
        private final String failureCode;
        private RegistrationFailure(String code){super(code);failureCode=code;}
        public String failureCode(){return failureCode;}
    }
    /** Separate from A03. Completion, suspension and rollback of its lock marker invalidate it. */
    public static final class MutationScope {
        private final ImportOperationRepository owner;
        private final CurrentTransactionConnection current;
        private final UUID project,host,actor;
        private final long generation,marker;
        private final boolean enabled;
        private final VerifiedHostAuthority authority;
        private boolean active=true;
        private MutationScope(ImportOperationRepository owner,CurrentTransactionConnection current,UUID project,
            UUID host,UUID actor,long generation,boolean enabled,VerifiedHostAuthority authority,long marker){
            this.owner=owner;this.current=current;this.project=project;this.host=host;this.actor=actor;
            this.generation=generation;this.enabled=enabled;this.authority=authority;this.marker=marker;
        }
    }
    private static final AtomicLong MARKERS=new AtomicLong(java.util.concurrent.ThreadLocalRandom.current().nextLong());
    private static final RowMapper<ImportOperation> ROW=(r,n)->new ImportOperation(r.getObject("operation_id",UUID.class),
        r.getString("idempotency_key"),r.getObject("project_id",UUID.class),r.getString("source_url"),r.getString("branch"),
        r.getString("requested_name"),r.getString("requested_provider_id"),r.getString("target_directory"),
        r.getString("attempt_directory"),r.getString("stage"),r.getString("failure_code"),r.getString("failure_detail"),
        r.getObject("conversation_id",UUID.class),Jsonb.instant(r.getTimestamp("created_at")),Jsonb.instant(r.getTimestamp("updated_at")),
        r.getLong("operation_revision"),Jsonb.instant(r.getTimestamp("clone_completed_at")),r.getString("clone_completed_attempt"));
    private final JdbcTemplate jdbc;
    private final DataSource dataSource;
    public ImportOperationRepository(JdbcTemplate jdbc){this.jdbc=Objects.requireNonNull(jdbc);dataSource=Objects.requireNonNull(jdbc.getDataSource());}

    public MutationScope beginRequest(CurrentTransactionConnection current,UUID projectId,
            HostSessionAuthority verifier,AuthenticatedServerSessionRef session){
        return checked(()->{
            requireCurrent(current);RequestLimits.id(projectId);
            new ConversationRepository(jdbc).shareProjectLifecycle(projectId);
            VerifiedHostAuthority authority=Objects.requireNonNull(verifier.verify(current,session));
            authority.requireActiveIn(current);return scope(current,projectId,authority);
        });
    }
    public MutationScope beginBackground(CurrentTransactionConnection current,ImportOperation snapshot){
        return checked(()->{
            requireCurrent(current);Objects.requireNonNull(snapshot);
            new ConversationRepository(jdbc).shareProjectLifecycle(snapshot.projectId());
            return scope(current,snapshot.projectId(),null);
        });
    }
    private MutationScope scope(CurrentTransactionConnection current,UUID project,VerifiedHostAuthority authority){
        // A locked account permits bookkeeping; it does NOT prove delegation eligibility.
        var admins=jdbc.query("select actor_id,credential_generation,enabled from console_administrator where singleton for share",
            (r,n)->new Object[]{r.getObject(1,UUID.class),r.getLong(2),r.getBoolean(3)});
        UUID actor=admins.isEmpty()?null:(UUID)admins.getFirst()[0];
        long generation=admins.isEmpty()?-1:(Long)admins.getFirst()[1];
        boolean enabled=!admins.isEmpty()&&(Boolean)admins.getFirst()[2];
        var hosts=jdbc.query("select wf_lock_ordinary_installation()",(r,n)->r.getObject(1,UUID.class));
        if(hosts.size()!=1||hosts.getFirst()==null)throw integrity("IMPORT_INSTALLATION_UNAVAILABLE");
        long marker=MARKERS.getAndIncrement();
        jdbc.query("select pg_advisory_xact_lock_shared(?,?)",(org.springframework.jdbc.core.ResultSetExtractor<Void>)r->null,
            (int)(marker>>>32),(int)marker);
        var scope=new MutationScope(this,current,project,hosts.getFirst(),actor,generation,enabled,authority,marker);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
            @Override public void afterCompletion(int status){scope.active=false;}
        });return scope;
    }
    public ImportOperation lock(MutationScope scope,UUID operationId){
        return checked(()->{
            require(scope);ImportOperation row=findForUpdate(operationId).orElseThrow(()->new RepositoryException(ErrorCode.NOT_FOUND));
            if(!scope.project.equals(row.projectId()))throw new RepositoryException(ErrorCode.STATE_CONFLICT);
            return row;
        });
    }
    public ImportOperation insert(MutationScope scope,UUID operationId,String key,UUID projectId,String sourceUrl,
            String branch,String name,String provider,String target,String attempt){
        return checked(()->{
            requireRequest(scope);RequestLimits.id(operationId);RequestLimits.key(key);RequestLimits.text(sourceUrl,4096);
            RequestLimits.text(target,4096);RequestLimits.text(attempt,4096);
            if(!scope.project.equals(projectId))throw new RepositoryException(ErrorCode.STATE_CONFLICT);
            if(blank(name)!=null)RequestLimits.text(name,200);if(blank(provider)!=null)RequestLimits.text(provider,100);
            jdbc.update("""
                insert into import_operation(operation_id,idempotency_key,project_id,source_url,branch,requested_name,
                 requested_provider_id,target_directory,attempt_directory) values (?,?,?,?,?,?,?,?,?)""",
                operationId,key,projectId,sourceUrl,blank(branch),blank(name),blank(provider),target,attempt);
            requireRequest(scope);return find(operationId).orElseThrow();
        });
    }
    public ImportOperation issueOrReplaceRegistrationDelegation(MutationScope scope,ImportOperation expected){
        return checked(()->{
            requireRequest(scope);ImportOperation row=expected(scope,expected);
            if(!REQUESTED.equals(row.stage())&&!CLONED.equals(row.stage())&&!FAILED.equals(row.stage()))
                throw new RepositoryException(ErrorCode.STATE_CONFLICT);
            var all=delegations(row.operationId());
            if(all.stream().anyMatch(d->d.consumed))throw new RegistrationFailure("STORAGE_UNAVAILABLE");
            Delegation latest=all.isEmpty()?null:all.getFirst();
            if(latest!=null&&(!latest.host.equals(scope.host)||!latest.project.equals(row.projectId())))
                throw new RegistrationFailure(!latest.host.equals(scope.host)?"INSTALLATION_CHANGED":"SCOPE_MISMATCH");
            if(latest!=null&&!latest.revoked&&latest.actor.equals(scope.actor)&&latest.generation==scope.generation)return row;
            jdbc.query("select wf_issue_import_delegation(?,?,?,?,?,?,?,?)",
                (org.springframework.jdbc.core.ResultSetExtractor<Void>)r->null,row.operationId(),row.operationRevision(),
                UUID.randomUUID(),latest==null?UUID.randomUUID():latest.conversation,scope.host,scope.actor,scope.generation,
                latest==null?0:latest.revision);
            requireRequest(scope);return find(row.operationId()).orElseThrow();
        });
    }
    public ImportOperation advance(MutationScope scope,ImportOperation expected,String stage){
        return checked(()->{
            ImportOperation row=expected(scope,expected);
            if(!(CLONING.equals(stage)&&REQUESTED.equals(row.stage()))&&!(CLONED.equals(stage)&&CLONING.equals(row.stage())))
                throw new RepositoryException(ErrorCode.STATE_CONFLICT);
            jdbc.update("""
                update import_operation set stage=?,failure_code=null,failure_detail=null,
                 clone_completed_at=case when ?='CLONED' then now() else clone_completed_at end,
                 clone_completed_attempt=case when ?='CLONED' then attempt_directory else clone_completed_attempt end,
                 operation_revision=operation_revision+1,updated_at=now() where operation_id=? and operation_revision=?""",
                stage,stage,stage,row.operationId(),row.operationRevision());
            return find(row.operationId()).orElseThrow();
        });
    }
    public ImportOperation setSelection(MutationScope scope,ImportOperation expected,String name,String provider){
        return checked(()->{
            requireRequest(scope);ImportOperation row=expected(scope,expected);RequestLimits.text(provider,100);
            if(!FAILED.equals(row.stage())||!"MISSING_IMPORT_SELECTION".equals(row.failureCode())||row.requestedProviderId()!=null)
                throw new RepositoryException(ErrorCode.STATE_CONFLICT);
            requireIssued(scope,row);if(blank(name)!=null)RequestLimits.text(name,200);
            jdbc.update("""
                update import_operation set requested_name=?,requested_provider_id=?,stage='CLONED',failure_code=null,failure_detail=null,
                 clone_completed_at=coalesce(clone_completed_at,updated_at),clone_completed_attempt=coalesce(clone_completed_attempt,attempt_directory),
                 operation_revision=operation_revision+1,updated_at=now() where operation_id=? and operation_revision=?""",
                blank(name),provider.trim(),row.operationId(),row.operationRevision());
            return find(row.operationId()).orElseThrow();
        });
    }
    public ImportOperation resume(MutationScope scope,ImportOperation expected,String attempt){
        return checked(()->{
            requireRequest(scope);ImportOperation row=expected(scope,expected);RequestLimits.text(attempt,4096);
            if(!FAILED.equals(row.stage())||cloneKnown(row)||attempt.equals(row.attemptDirectory()))
                throw new RepositoryException(ErrorCode.STATE_CONFLICT);
            requireIssued(scope,row);
            jdbc.update("""
                update import_operation set stage='CLONING',attempt_directory=?,clone_completed_at=null,clone_completed_attempt=null,
                 failure_code=null,failure_detail=null,operation_revision=operation_revision+1,updated_at=now()
                 where operation_id=? and operation_revision=?""",attempt,row.operationId(),row.operationRevision());
            return find(row.operationId()).orElseThrow();
        });
    }
    public ImportOperation resumeRegistration(MutationScope scope,ImportOperation expected){
        return checked(()->{
            requireRequest(scope);ImportOperation row=expected(scope,expected);
            if(!FAILED.equals(row.stage())||!cloneKnown(row))throw new RepositoryException(ErrorCode.STATE_CONFLICT);
            requireIssued(scope,row);
            jdbc.update("""
                update import_operation set stage='CLONED',failure_code=null,failure_detail=null,
                 clone_completed_at=coalesce(clone_completed_at,updated_at),clone_completed_attempt=coalesce(clone_completed_attempt,attempt_directory),
                 operation_revision=operation_revision+1,updated_at=now() where operation_id=? and operation_revision=?""",
                row.operationId(),row.operationRevision());
            return find(row.operationId()).orElseThrow();
        });
    }
    public boolean fail(MutationScope scope,ImportOperation expected,String code,String detail){
        return checked(()->{
            require(scope);RequestLimits.text(code,80);var present=findForUpdate(expected.operationId());
            if(present.isEmpty())return false;ImportOperation row=present.get();
            if(!scope.project.equals(row.projectId()))throw new RepositoryException(ErrorCode.STATE_CONFLICT);
            if(!matches(row,expected)||REGISTERED.equals(row.stage()))return false;
            boolean completed=cloneKnown(row);String bounded=detail==null?null:detail.substring(0,Math.min(2000,detail.length()));
            return jdbc.update("""
                update import_operation set stage='FAILED',failure_code=?,failure_detail=?,
                 clone_completed_at=case when ? then coalesce(clone_completed_at,updated_at) else clone_completed_at end,
                 clone_completed_attempt=case when ? then coalesce(clone_completed_attempt,attempt_directory) else clone_completed_attempt end,
                 operation_revision=operation_revision+1,updated_at=now()
                 where operation_id=? and operation_revision=? and stage=? and attempt_directory=?""",
                code,bounded,completed,completed,row.operationId(),row.operationRevision(),row.stage(),row.attemptDirectory())==1;
        });
    }
    public ImportOperation consumeImportRegistration(MutationScope scope,ImportOperation expected,PreparedRegistration prepared){
        return checked(()->{
            ImportOperation row=lock(scope,expected.operationId());var ds=delegations(row.operationId());
            Delegation d=ds.isEmpty()?null:ds.getFirst();
            // A terminal matching result is read before checking a spent permit.
            if(REGISTERED.equals(row.stage())){
                if(d==null||!d.consumed||!d.project.equals(row.projectId())||!d.conversation.equals(row.conversationId())
                    ||!d.host.equals(scope.host))throw new RegistrationFailure("STORAGE_UNAVAILABLE");
                if(!Boolean.TRUE.equals(jdbc.queryForObject("""
                    select exists(select 1 from project j join conversation c on c.project_id=j.project_id
                     join wf_conversation_provenance p on p.project_id=j.project_id and p.conversation_id=c.conversation_id
                     join wf_conversation_guard g on g.provenance_id=p.provenance_id
                     where j.project_id=? and c.conversation_id=? and p.host_installation_id=?
                      and p.actor_id=? and p.credential_generation=? and p.source_kind='HOST_ORDINARY_CREATE')""",
                    Boolean.class,d.project,d.conversation,d.host,d.actor,d.generation)))
                    throw new RegistrationFailure("STORAGE_UNAVAILABLE");
                return row;
            }
            if(ds.stream().anyMatch(x->x.consumed))throw new RegistrationFailure("STORAGE_UNAVAILABLE");
            if(!matches(row,expected)||!CLONED.equals(row.stage())||!row.hasCloneFact())
                throw new RepositoryException(ErrorCode.STATE_CONFLICT);
            if(!prepared.operationId().equals(row.operationId())||prepared.operationRevision()!=row.operationRevision()
                ||!prepared.attemptDirectory().equals(row.attemptDirectory())||!prepared.targetDirectory().equals(row.targetDirectory()))
                throw new RepositoryException(ErrorCode.STATE_CONFLICT);
            requireIssued(scope,row);RequestLimits.text(prepared.projectName(),200);RequestLimits.text(prepared.physicalDirectory(),4096);
            if(blank(row.requestedProviderId())==null)throw new RepositoryException(ErrorCode.INVALID_REQUEST);
            RegistrationPermit permit=new RegistrationPermit(scope,d.id,row.operationId(),row.operationRevision());
            permit.require();
            jdbc.query("select wf_complete_import_registration(?,?,?,?,?)",
                (org.springframework.jdbc.core.ResultSetExtractor<Void>)r->null,permit.operation,permit.delegation,
                permit.revision,prepared.projectName(),prepared.physicalDirectory());
            permit.require();return find(row.operationId()).orElseThrow();
        });
    }
    private final class RegistrationPermit {
        private final MutationScope scope;private final UUID delegation,operation;private final long revision;
        private RegistrationPermit(MutationScope scope,UUID delegation,UUID operation,long revision){
            this.scope=scope;this.delegation=delegation;this.operation=operation;this.revision=revision;
        }
        private void require(){ImportOperationRepository.this.require(scope);}
    }
    private record Delegation(UUID id,long revision,UUID project,UUID conversation,UUID host,UUID actor,long generation,boolean consumed,boolean revoked){}
    private List<Delegation> delegations(UUID operation){
        return jdbc.query("select * from wf_import_registration_delegation where operation_id=? order by delegation_revision desc for update",
            (r,n)->new Delegation(r.getObject("delegation_id",UUID.class),r.getLong("delegation_revision"),
                r.getObject("expected_project_id",UUID.class),r.getObject("expected_conversation_id",UUID.class),
                r.getObject("host_id",UUID.class),r.getObject("actor_id",UUID.class),r.getLong("credential_generation"),
                r.getTimestamp("consumed_at")!=null,r.getTimestamp("revoked_at")!=null),operation);
    }
    private void requireIssued(MutationScope scope,ImportOperation row){
        var ds=delegations(row.operationId());Delegation d=ds.isEmpty()?null:ds.getFirst();
        if(d!=null&&d.consumed)throw new RegistrationFailure("STORAGE_UNAVAILABLE");
        if(d!=null&&!d.host.equals(scope.host))throw new RegistrationFailure("INSTALLATION_CHANGED");
        if(d!=null&&!d.project.equals(row.projectId()))throw new RegistrationFailure("SCOPE_MISMATCH");
        if(d==null||d.revoked||!scope.enabled||!d.actor.equals(scope.actor)||d.generation!=scope.generation)
            throw new RegistrationFailure("AUTH_REQUIRED");
    }
    private ImportOperation expected(MutationScope scope,ImportOperation snapshot){
        ImportOperation row=lock(scope,snapshot.operationId());if(!matches(row,snapshot))throw new RepositoryException(ErrorCode.STATE_CONFLICT);return row;
    }
    private static boolean matches(ImportOperation a,ImportOperation b){return a.operationRevision()==b.operationRevision()&&a.stage().equals(b.stage())&&a.attemptDirectory().equals(b.attemptDirectory());}
    private static boolean cloneKnown(ImportOperation o){return o.hasCloneFact()||CLONED.equals(o.stage())||(FAILED.equals(o.stage())&&("REGISTRATION_FAILED".equals(o.failureCode())||"MISSING_IMPORT_SELECTION".equals(o.failureCode())));}
    private void requireRequest(MutationScope scope){require(scope);if(scope.authority==null)throw integrity("IMPORT_REQUEST_AUTHORITY_REQUIRED");scope.authority.requireActiveIn(scope.current);}
    private void requireCurrent(CurrentTransactionConnection current){if(current==null||!current.boundTo(dataSource))throw integrity("IMPORT_BOUND_TRANSACTION_REQUIRED");}
    private void require(MutationScope scope){
        if(scope==null||scope.owner!=this||!scope.active)throw integrity("IMPORT_SCOPE_EXPIRED");requireCurrent(scope.current);
        if(CurrentTransactionConnection.capture(dataSource).connection()!=scope.current.connection())throw integrity("IMPORT_SCOPE_FOREIGN_TRANSACTION");
        if(!Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists(select 1 from pg_locks where locktype='advisory' and pid=pg_backend_pid() and granted
             and mode='ShareLock' and objsubid=2 and classid::bigint=? and objid::bigint=?)""",Boolean.class,
            Integer.toUnsignedLong((int)(scope.marker>>>32)),Integer.toUnsignedLong((int)scope.marker))))throw integrity("IMPORT_SCOPE_LOCKS_LOST");
        if(scope.authority!=null)scope.authority.requireActiveIn(scope.current);
    }
    private static HostAuthorityFailure.TransactionIntegrityFailure integrity(String reason){return new HostAuthorityFailure.TransactionIntegrityFailure(reason);}
    private <T>T checked(Supplier<T> action){
        try{return action.get();}catch(RuntimeException failure){Object holder=TransactionSynchronizationManager.getResource(dataSource);
            if(holder instanceof ConnectionHolder c)c.setRollbackOnly();throw failure;}
    }
    public Optional<ImportOperation> find(UUID operation){RequestLimits.id(operation);return first("select * from import_operation where operation_id=?",operation);}
    public Optional<ImportOperation> findForUpdate(UUID operation){RequestLimits.id(operation);return first("select * from import_operation where operation_id=? for update",operation);}
    public Optional<ImportOperation> findByIdempotencyKey(String key){RequestLimits.key(key);return first("select * from import_operation where idempotency_key=?",key);}
    public List<ImportOperation> listUnfinished(){return jdbc.query("select * from import_operation where stage in ('REQUESTED','CLONING','CLONED') order by created_at",ROW);}
    private Optional<ImportOperation> first(String sql,Object...args){var rows=jdbc.query(sql,ROW,args);return rows.isEmpty()?Optional.empty():Optional.of(rows.getFirst());}
    private static String blank(String s){return s==null||s.isBlank()?null:s;}
}
