package dev.agentsmaster.web;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.persistence.RepositoryException;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/** Failed attempts commit their rate bucket; credential use and replay counter commit atomically. */
public final class AuthenticationStore {
    private final JdbcTemplate jdbc;private final TransactionTemplate tx;private final TotpService totp;
    private final String dummy=TotpService.passwordHash("timing-only-dummy-password".toCharArray());
    public AuthenticationStore(JdbcTemplate jdbc,TransactionTemplate tx,TotpService totp){this.jdbc=jdbc;this.tx=tx;this.totp=totp;}
    public UUID authenticate(String password,String code,String recovery,String remote){
        var authenticated=authenticateWithGeneration(password,code,recovery,remote);
        return authenticated==null?null:authenticated.actorId();
    }
    public record AuthenticatedAdministrator(UUID actorId,long generation){}
    public AuthenticatedAdministrator authenticateWithGeneration(String password,String code,String recovery,String remote){
        if(password==null||password.length()>1024||(code==null)==(recovery==null)||recovery!=null&&recovery.length()>128)throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        boolean admitted=tx.execute(s->{
            jdbc.update("delete from console_login_limits where window_start < now()-interval '2 minutes'");
            int global=bucket("global"),client=bucket("ip:"+TotpService.recoveryHash(remote));return global<=20&&client<=5;
        });
        if(!admitted)throw new RepositoryException(ErrorCode.RATE_LIMITED);
        return tx.execute(s->{
            var rows=jdbc.query("select actor_id,password_hash,totp_ciphertext,last_totp_counter,credential_generation from console_administrator where singleton=true and enabled=true for update",(rs,n)->new Credentials(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),rs.getLong(4),rs.getLong(5)));
            char[] clear=password.toCharArray();boolean matched;
            try{matched=TotpService.passwordMatches(clear,rows.isEmpty()?dummy:rows.getFirst().hash());}finally{Arrays.fill(clear,'\0');}
            if(!matched||rows.isEmpty())return null;
            var row=rows.getFirst();
            if(recovery!=null){
                if(!recovery.matches("[A-Za-z0-9_-]{32,128}"))return null;
                return jdbc.update("update console_recovery_codes set used_at=now() where actor_id=? and code_hash=? and used_at is null",row.actor(),TotpService.recoveryHash(recovery))==1?new AuthenticatedAdministrator(row.actor(),row.generation()):null;
            }
            long counter=totp.acceptedCounter(row.actor(),row.encrypted(),code,row.counter());if(counter<0)return null;
            jdbc.update("update console_administrator set last_totp_counter=? where singleton=true",counter);return new AuthenticatedAdministrator(row.actor(),row.generation());
        });
    }
    private int bucket(String key){return jdbc.queryForObject("insert into console_login_limits(bucket,window_start,attempts) values (?,now(),1) on conflict(bucket) do update set attempts=case when console_login_limits.window_start < now()-interval '1 minute' then 1 else console_login_limits.attempts+1 end,window_start=case when console_login_limits.window_start < now()-interval '1 minute' then now() else console_login_limits.window_start end returning attempts",Integer.class,key);}
    public boolean enabled(UUID actor){return Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from console_administrator where actor_id=? and enabled=true)",Boolean.class,actor));}
    public boolean enabled(UUID actor,long generation){return Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from console_administrator where actor_id=? and enabled=true and credential_generation=?)",Boolean.class,actor,generation));}
    private record Credentials(UUID actor,String hash,String encrypted,long counter,long generation){}
}
