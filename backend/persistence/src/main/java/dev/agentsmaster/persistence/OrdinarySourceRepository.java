package dev.agentsmaster.persistence;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.persistence.workflow.authority.AuthenticatedServerSessionRef;
import dev.agentsmaster.persistence.workflow.authority.CurrentTransactionConnection;
import dev.agentsmaster.persistence.workflow.authority.HostSessionAuthority;
import dev.agentsmaster.persistence.workflow.authority.HostAuthorityFailure;
import dev.agentsmaster.persistence.workflow.authority.VerifiedHostAuthority;
import java.sql.Connection;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;

/**
 * Transaction-bound entry to the new host-created ordinary conversation path.
 * S1 also attaches today's explicitly authorized future-admission source to a
 * receipt-free existing conversation. It never classifies historical runs.
 */
public final class OrdinarySourceRepository {
    private static final AtomicLong NEXT_MARKER = new AtomicLong(ThreadLocalRandom.current().nextLong());
    private final JdbcTemplate jdbc;
    private final DataSource dataSource;
    private final ConversationRepository conversations;

    public OrdinarySourceRepository(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.dataSource = Objects.requireNonNull(jdbc.getDataSource(), "dataSource");
        this.conversations = new ConversationRepository(jdbc);
    }

    /** Opaque capability: lifecycle, authority and installation locks precede its marker. */
    public static final class Scope {
        private final DataSource dataSource;
        private final Connection connection;
        private final CurrentTransactionConnection current;
        private final VerifiedHostAuthority authority;
        private final UUID projectId;
        private final UUID hostId;
        private final long marker;
        private boolean active = true;
        private boolean used;

        private Scope(DataSource dataSource, CurrentTransactionConnection current, VerifiedHostAuthority authority,
                      UUID projectId, UUID hostId, long marker) {
            this.dataSource=dataSource; this.connection=current.connection(); this.current=current;
            this.authority=authority; this.projectId=projectId; this.hostId=hostId; this.marker=marker;
        }
    }

    /**
     * Call inside a real bound transaction, before any project/conversation row lock.
     * This acquires project lifecycle, verifies the actual server session, then locks
     * the installation. It invokes no callbacks other than the trusted verifier.
     */
    public Scope begin(CurrentTransactionConnection current, UUID projectId, HostSessionAuthority verifier,
                       AuthenticatedServerSessionRef session) {
        try {
            return beginInternal(current,projectId,verifier,session);
        } catch (RuntimeException failure) {
            markRollbackOnly();
            throw failure;
        }
    }

    private Scope beginInternal(CurrentTransactionConnection current, UUID projectId, HostSessionAuthority verifier,
                                AuthenticatedServerSessionRef session) {
        Objects.requireNonNull(projectId, "projectId");
        Objects.requireNonNull(verifier, "verifier");
        Objects.requireNonNull(session, "session");
        requireCurrent(current);
        for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations())
            if (synchronization instanceof ScopeSynchronization s && s.scope.connection==current.connection())
                throw new IllegalStateException("ORDINARY_MULTIPLE_OPERATIONS_UNSUPPORTED");
        conversations.shareProjectLifecycle(projectId);
        VerifiedHostAuthority authority = Objects.requireNonNull(verifier.verify(current, session), "authority");
        requireCurrent(current);
        authority.requireActiveIn(current);
        var hosts = jdbc.query("select wf_lock_ordinary_installation()",
            (r, n) -> r.getObject(1, UUID.class));
        if (hosts.size()!=1 || hosts.getFirst()==null) throw new IllegalStateException("ORDINARY_INSTALLATION_UNAVAILABLE");
        long marker=NEXT_MARKER.getAndIncrement();
        jdbc.query("select pg_advisory_xact_lock_shared(?,?)",
            (org.springframework.jdbc.core.ResultSetExtractor<Void>) rs -> null,
            (int)(marker >>> 32), (int)marker);
        Scope scope=new Scope(dataSource,current,authority,projectId,hosts.getFirst(),marker);
        TransactionSynchronizationManager.registerSynchronization(new ScopeSynchronization(scope));
        return scope;
    }

    private static final class ScopeSynchronization implements TransactionSynchronization {
        private final Scope scope;
        private ScopeSynchronization(Scope scope) { this.scope=scope; }
        @Override public void afterCompletion(int status) { scope.active=false; }
    }

    /**
     * Inserts the conversation itself before recording provenance. It cannot attach
     * ordinary provenance to an already existing or imported conversation.
     */
    public void createConversation(CurrentTransactionConnection current, Scope scope, UUID conversationId,
                                   String providerId, String title, String titleSource, JsonNode recoveryConfig) {
        try {
            requireScope(current,scope);
            beginOperation(scope);
            RequestLimits.id(conversationId);
            RequestLimits.text(providerId,100);
            RequestLimits.text(title,400);
            ConversationRepository.TitleSource.require(titleSource);
            jdbc.query("select wf_create_ordinary_conversation(?,?,?,?,?,cast(? as jsonb),?,?,?,?)",
                (org.springframework.jdbc.core.ResultSetExtractor<Void>) rs -> null,
                conversationId,scope.projectId,providerId,title,titleSource,Jsonb.text(recoveryConfig),
                UUID.randomUUID(),scope.hostId,
                scope.authority.actorId(),scope.authority.currentCredentialGeneration());
            requireScope(current,scope);
        } catch (RuntimeException failure) {
            markRollbackOnly();
            throw failure;
        }
    }

    public record FutureAdmissionGrant(UUID activationId, UUID projectId, UUID conversationId,
                                       long expectedExecutionRevision, java.time.Instant grantedAt,
                                       java.time.Instant revokedAt) {}

    public FutureAdmissionGrant attachFutureAdmission(CurrentTransactionConnection current, Scope scope,
            UUID conversationId, long expectedExecutionRevision, UUID activationId) {
        try {
            requireScope(current,scope); beginOperation(scope);
            RequestLimits.id(conversationId); RequestLimits.id(activationId);
            lockTarget(scope,conversationId);
            var existing=futureGrant(scope,conversationId);
            if (existing!=null) {
                if (!existing.activationId().equals(activationId)
                    || existing.expectedExecutionRevision()!=expectedExecutionRevision)
                    throw new RepositoryException(ErrorCode.STATE_CONFLICT);
                requireScope(current,scope);
                return existing;
            }
            // Without S2, every source-less historic key blocks *this attach*,
            // not every old conversation. A zero-key target is a success path.
            if (expectedExecutionRevision<0 || Boolean.TRUE.equals(jdbc.queryForObject("""
                    select exists(select 1 from task_run where conversation_id=?)
                      or exists(select 1 from wf_conversation_guard where conversation_id=?)
                      or exists(select 1 from wf_claim_reservation where conversation_id=?)""",
                    Boolean.class,conversationId,conversationId,conversationId)))
                throw new RepositoryException(ErrorCode.STATE_CONFLICT);
            Long revision=jdbc.queryForObject("select execution_revision from conversation where conversation_id=?",Long.class,conversationId);
            if (revision==null || revision!=expectedExecutionRevision)
                throw new RepositoryException(ErrorCode.STATE_CONFLICT);
            jdbc.query("select wf_attach_future_ordinary(?,?,?,?,?,?,?,?)",
                (org.springframework.jdbc.core.ResultSetExtractor<Void>) rs->null,
                activationId,UUID.randomUUID(),scope.hostId,scope.projectId,conversationId,
                scope.authority.actorId(),scope.authority.currentCredentialGeneration(),expectedExecutionRevision);
            requireScope(current,scope);
            return Objects.requireNonNull(futureGrant(scope,conversationId));
        } catch (org.springframework.dao.DuplicateKeyException conflict) {
            markRollbackOnly(); throw new RepositoryException(ErrorCode.STATE_CONFLICT);
        } catch (RuntimeException failure) { markRollbackOnly(); throw failure; }
    }

    public FutureAdmissionGrant revokeFutureAdmission(CurrentTransactionConnection current, Scope scope,
            UUID conversationId, UUID activationId) {
        try {
            requireScope(current,scope); beginOperation(scope); lockTarget(scope,conversationId);
            FutureAdmissionGrant grant=futureGrant(scope,conversationId);
            if (grant==null || !grant.activationId().equals(activationId))
                throw new RepositoryException(ErrorCode.NOT_FOUND);
            UUID provenance=lockGuard(scope,conversationId);
            jdbc.query("select wf_revoke_future_ordinary(?,?)",
                (org.springframework.jdbc.core.ResultSetExtractor<Void>) rs->null,activationId,provenance);
            requireScope(current,scope);
            return Objects.requireNonNull(futureGrant(scope,conversationId));
        } catch (RuntimeException failure) { markRollbackOnly(); throw failure; }
    }

    private void lockTarget(Scope scope,UUID conversation) {
        var rows=jdbc.query("select project_id,deleted_at from conversation where conversation_id=? for update",
            (r,n)->new Object[]{r.getObject(1,UUID.class),r.getTimestamp(2)},conversation);
        if (rows.isEmpty() || rows.getFirst()[1]!=null || !scope.projectId.equals(rows.getFirst()[0]))
            throw new RepositoryException(ErrorCode.NOT_FOUND);
    }

    private FutureAdmissionGrant futureGrant(Scope scope,UUID conversation) {
        var rows=jdbc.query("""
            select f.activation_id,p.project_id,p.conversation_id,f.expected_execution_revision,f.granted_at,f.revoked_at
              from wf_ordinary_future_grant f join wf_conversation_provenance p on p.provenance_id=f.provenance_id
              where p.host_installation_id=? and p.project_id=? and p.conversation_id=?""",
            (r,n)->new FutureAdmissionGrant(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getObject(3,UUID.class),
                r.getLong(4),Jsonb.instant(r.getTimestamp(5)),Jsonb.instant(r.getTimestamp(6))),scope.hostId,scope.projectId,conversation);
        return rows.isEmpty()?null:rows.getFirst();
    }

    void requireFutureAdmissionActive(Scope scope,UUID conversation) {
        FutureAdmissionGrant grant=futureGrant(scope,conversation);
        if (grant!=null && grant.revokedAt()!=null) throw new RepositoryException(ErrorCode.STATE_CONFLICT);
    }

    void requireScope(CurrentTransactionConnection current, Scope scope) {
        requireCurrent(current);
        if (scope==null || !scope.active || scope.dataSource!=dataSource
            || scope.current!=current || scope.connection!=current.connection() || !markerHeld(scope.marker))
            throw new HostAuthorityFailure.TransactionIntegrityFailure("ORDINARY_SCOPE_EXPIRED");
        scope.authority.requireActiveIn(current);
    }

    void requireAdmission(CurrentTransactionConnection current, Scope scope, RunJournal.Admission admission) {
        requireScope(current,scope);
        if (!scope.projectId.equals(admission.projectId())
            || !scope.authority.actorId().toString().equals(admission.actorId()))
            throw new RepositoryException(ErrorCode.INVALID_REQUEST);
    }

    void beginOperation(Scope scope) {
        if (scope.used) throw new IllegalStateException("ORDINARY_SCOPE_ALREADY_USED");
        scope.used=true;
    }

    void lockIdempotency(String key) {
        RequestLimits.key(key);
        jdbc.query("select pg_advisory_xact_lock(hashtextextended(?,0))",
            (org.springframework.jdbc.core.ResultSetExtractor<Void>) rs -> null, "ordinary-admission:" + key);
    }

    UUID lockGuard(Scope scope, UUID conversationId) {
        var rows=jdbc.query("select wf_lock_ordinary_guard(?,?,?)", (r,n)->r.getObject(1,UUID.class),
             scope.hostId,scope.projectId,conversationId);
        if (rows.size()!=1 || rows.getFirst()==null) throw new IllegalStateException("ORDINARY_PROVENANCE_UNAVAILABLE");
        return rows.getFirst();
    }

    void requireReplaySource(Scope scope, UUID provenance, UUID conversation, UUID run) {
        if (!Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists(select 1 from wf_run_legacy_source s join wf_run_identity i
              on i.run_id=s.run_id and i.identity_kind=s.identity_kind
              where s.run_id=? and s.provenance_id=? and s.host_installation_id=?
                and s.project_id=? and s.conversation_id=? and s.source_epoch=1)""",
            Boolean.class,run,provenance,scope.hostId,scope.projectId,conversation)))
            throw new IllegalStateException("ORDINARY_REPLAY_SOURCE_UNAVAILABLE");
    }

    void sign(Scope scope, UUID provenance, UUID conversationId, UUID runId) {
        jdbc.query("select wf_sign_ordinary_run(?,?,?,?,?)",
            (org.springframework.jdbc.core.ResultSetExtractor<Void>) rs -> null,
            runId,provenance,scope.hostId,scope.projectId,conversationId);
    }

    private void requireCurrent(CurrentTransactionConnection current) {
        if (current==null || !current.boundTo(dataSource))
            throw new HostAuthorityFailure.TransactionIntegrityFailure("ORDINARY_TRANSACTION_REQUIRED");
    }

    private boolean markerHeld(long marker) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists(select 1 from pg_catalog.pg_locks
              where locktype='advisory' and pid=pg_backend_pid() and granted and mode='ShareLock'
                and objsubid=2 and classid::bigint=? and objid::bigint=?)""",
            Boolean.class,Integer.toUnsignedLong((int)(marker >>> 32)),Integer.toUnsignedLong((int)marker)));
    }

    void markRollbackOnly() {
        Object holder=TransactionSynchronizationManager.getResource(dataSource);
        if (holder instanceof ConnectionHolder connection) connection.setRollbackOnly();
    }
}
