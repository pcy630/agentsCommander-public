package dev.agentsmaster.persistence;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;
import dev.agentsmaster.adapter_api.ErrorCode;

final class CommandIdempotency {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    record Existing(UUID commandId, UUID taskId, UUID workspaceCopyId, String status) {}
    static String json(Object value) { return JSON.writeValueAsString(value); }
    static String hash(String canonicalJson) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonicalJson.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    /** Must be called inside the same transaction as insertion. Unique constraint remains authoritative. */
    static Existing lockAndFind(JdbcTemplate jdbc, UUID actor, String operation, String key, String hash) {
        RequestLimits.id(actor); RequestLimits.key(key);
        jdbc.query("select pg_advisory_xact_lock(hashtextextended(?, 0))", rs -> {}, json(java.util.List.of(actor.toString(), operation, key)));
        var rows = jdbc.query("select command_id,task_id,workspace_copy_id,status,payload_hash from commands where actor_id=? and operation=? and idempotency_key=? union all select c.command_id,c.task_id,c.workspace_copy_id,c.status,k.payload_hash from command_retry_keys k join commands c on c.command_id=k.command_id where k.actor_id=? and k.operation=? and k.idempotency_key=?", (rs, row) -> {
            if (!hash.equals(rs.getString("payload_hash"))) throw new RepositoryException(ErrorCode.IDEMPOTENCY_CONFLICT);
            return new Existing(rs.getObject("command_id", UUID.class), rs.getObject("task_id", UUID.class), rs.getObject("workspace_copy_id", UUID.class), rs.getString("status"));
        }, actor, operation, key,actor,operation,key);
        return rows.isEmpty() ? null : rows.getFirst();
    }
    static void alias(JdbcTemplate jdbc,UUID actor,String operation,String key,UUID command,String hash){
        var owned=jdbc.query("select command_id from commands where command_id=? and actor_id=? and operation=? for update",(rs,n)->rs.getObject(1,UUID.class),command,actor,operation);
        if(owned.size()!=1)throw new RepositoryException(ErrorCode.NOT_FOUND);
        if(jdbc.queryForObject("select count(*) from command_retry_keys where command_id=?",Integer.class,command)>=64)throw new RepositoryException(ErrorCode.RUNTIME_UNAVAILABLE);
        if(jdbc.update("insert into command_retry_keys(actor_id,operation,idempotency_key,command_id,payload_hash) select actor_id,operation,?,command_id,? from commands where command_id=? and actor_id=? and operation=?",key,hash,command,actor,operation)!=1)throw new IllegalStateException("Interaction alias rejected");
    }
    static void insert(JdbcTemplate jdbc, UUID id, UUID actor, String operation, String key, String canonical, UUID task, UUID workspace) {
        jdbc.update("insert into commands(command_id,actor_id,operation,idempotency_key,payload_hash,payload,task_id,workspace_copy_id) values (?,?,?,?,?,cast(? as jsonb),?,?)",
            id, actor, operation, key, hash(canonical), canonical, task, workspace);
    }
}
