package dev.agentsmaster.persistence;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import dev.agentsmaster.adapter_api.ErrorCode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.support.TransactionTemplate;

/** Internal registration helpers; HTTP authentication and runtime launch are separate tasks. */
public final class SessionRepository {
    public record Agent(UUID agentId, UUID stateNamespaceId) {}
    /**
     * One owned session as the console reads it. {@code title} is null until the first prompt is accepted
     * (the console shows "新会话"); {@code createdAt} and {@code lastUsedAt} are server-authoritative UTC
     * instants, never empty strings and never the browser's clock.
     */
    public record Session(UUID sessionId, UUID agentId, UUID workspaceCopyId, String nativeSessionId, String model,
                          String title, Instant createdAt, Instant lastUsedAt) {}
    /** The one projection every session reader uses, so list/get/snapshot never drift apart. */
    static final String COLUMNS = "session_id,agent_id,workspace_copy_id,native_session_id,model,title,created_at,last_used_at";
    static final RowMapper<Session> ROW = (rs, index) -> new Session(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
        rs.getObject(3, UUID.class), rs.getString(4), rs.getString(5), rs.getString(6),
        rs.getTimestamp(7).toInstant(), rs.getTimestamp(8).toInstant());
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    public SessionRepository(JdbcTemplate jdbc, TransactionTemplate transactions) { this.jdbc = jdbc; this.transactions = transactions; }
    public Agent registerAgent(UUID actorId, String templateId) {
        RequestLimits.id(actorId); RequestLimits.text(templateId, 200);
        return transactions.execute(status -> {
            UUID agent = UUID.randomUUID(), namespace = UUID.randomUUID();
            jdbc.update("insert into state_namespaces(state_namespace_id,actor_id) values (?,?)", namespace, actorId);
            jdbc.update("insert into agents(agent_id,actor_id,state_namespace_id,template_id) values (?,?,?,?)", agent, actorId, namespace, templateId);
            return new Agent(agent, namespace);
        });
    }
    /** Internal helper; public session creation and its idempotency boundary are owned by a later web task. */
    public Session create(UUID actorId, UUID agentId, UUID copyId, String model) {
        RequestLimits.id(actorId); RequestLimits.id(agentId); RequestLimits.id(copyId);
        if (model != null) RequestLimits.text(model, 200);
        return transactions.execute(status -> {
            new WorkspaceRepository(jdbc, transactions).get(actorId, copyId);
            var namespaces = jdbc.query("select state_namespace_id from agents where actor_id=? and agent_id=?", (rs, index) -> rs.getObject(1, UUID.class), actorId, agentId);
            if (namespaces.isEmpty()) throw new RepositoryException(ErrorCode.NOT_FOUND);
            UUID session = UUID.randomUUID();
            jdbc.update("insert into sessions(session_id,actor_id,agent_id,workspace_copy_id,state_namespace_id,model) values (?,?,?,?,?,?)", session, actorId, agentId, copyId, namespaces.getFirst(), model);
            // Read the row back so the caller receives the instants the server actually stored.
            return get(actorId, session);
        });
    }
    /** Authenticated HTTP idempotency, persisted together with the new session. */
    public Session create(UUID actorId,UUID agentId,UUID copyId,String model,String key){
        RequestLimits.key(key);getAgent(actorId,agentId);new WorkspaceRepository(jdbc,transactions).get(actorId,copyId);
        String canonical=CommandIdempotency.json(java.util.Arrays.asList("create-session-v1",agentId.toString(),copyId.toString(),model));
        return transactions.execute(status->{
            var existing=CommandIdempotency.lockAndFind(jdbc,actorId,"create_session",key,CommandIdempotency.hash(canonical));
            if(existing!=null){UUID id=jdbc.queryForObject("select session_id from commands where command_id=?",UUID.class,existing.commandId());return get(actorId,id);}
            Session session=create(actorId,agentId,copyId,model);UUID command=UUID.randomUUID();
            CommandIdempotency.insert(jdbc,command,actorId,"create_session",key,canonical,null,copyId);
            jdbc.update("update commands set session_id=?,status='completed' where command_id=?",session.sessionId(),command);return session;
        });
    }
    private void getAgent(UUID actor,UUID agent){if(jdbc.queryForObject("select count(*) from agents where actor_id=? and agent_id=?",Integer.class,actor,agent)!=1)throw new RepositoryException(ErrorCode.NOT_FOUND);}
    /** The console's history: most recently used first, then newest created, then a stable identifier. */
    public List<Session> list(UUID actor,int limit){
        RequestLimits.id(actor);RequestLimits.page(limit);
        return jdbc.query("select " + COLUMNS + " from sessions where actor_id=? order by last_used_at desc,created_at desc,session_id limit ?",ROW,actor,limit);
    }
    public Session get(UUID actorId, UUID sessionId) {
        RequestLimits.id(actorId); RequestLimits.id(sessionId);
        var rows = jdbc.query("select " + COLUMNS + " from sessions where actor_id=? and session_id=?", ROW, actorId, sessionId);
        if (rows.isEmpty()) throw new RepositoryException(ErrorCode.NOT_FOUND);
        return rows.getFirst();
    }
    /**
     * Opening a session records the server's own "last used" instant. Only an owned session is touched;
     * a foreign or unknown identifier is NOT_FOUND so possession of an id discloses nothing.
     */
    public Session touch(UUID actorId, UUID sessionId) {
        RequestLimits.id(actorId); RequestLimits.id(sessionId);
        if (jdbc.update("update sessions set last_used_at=greatest(last_used_at,now()) where actor_id=? and session_id=?", actorId, sessionId) != 1)
            throw new RepositoryException(ErrorCode.NOT_FOUND);
        return get(actorId, sessionId);
    }
}
