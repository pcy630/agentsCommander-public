package dev.agentsmaster.persistence;

import dev.agentsmaster.persistence.workflow.authority.*;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.core.serializer.support.SerializingConverter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

/** Disabled suites' SQL/session fixture; uses the actual production A03 decoder, not a fake verifier. */
abstract class CompatibilityDatabaseFixture {
    DriverManagerDataSource source;
    JdbcTemplate admin,jdbc;
    TransactionTemplate tx;
    JdbcSessionHostSessionAuthority verifier;
    AuthenticatedServerSessionRef ref;
    UUID actor;
    String schema,session,primary;
    @BeforeEach void setup(){
        String url=System.getenv("AGENTSMASTER_TEST_JDBC_URL"),user=System.getenv("AGENTSMASTER_TEST_JDBC_USER");
        assertNotNull(url);assertNotNull(user);
        String password=System.getenv("AGENTSMASTER_TEST_JDBC_PASSWORD");assertNotNull(password);
        admin=new JdbcTemplate(new DriverManagerDataSource(url,user,password));
        schema="r6compat_"+UUID.randomUUID().toString().replace("-","");
        admin.execute("create schema "+schema);
        source=new DriverManagerDataSource(url+(url.contains("?")?"&":"?")+"currentSchema="+schema,user,password);
        jdbc=new JdbcTemplate(source);tx=new TransactionTemplate(new DataSourceTransactionManager(source));
        Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
        actor=UUID.randomUUID();jdbc.update("insert into console_administrator(singleton,actor_id,password_hash,totp_ciphertext,enabled) values(true,?,'fixture','fixture',true)",actor);
        verifier=new JdbcSessionHostSessionAuthority(jdbc);session(0);
    }
    void session(long generation){
        jdbc.update("delete from spring_session");long now=System.currentTimeMillis(),expires=now+3_600_000;
        primary=UUID.randomUUID().toString();session=UUID.randomUUID().toString();
        jdbc.update("insert into spring_session(primary_id,session_id,creation_time,last_access_time,max_inactive_interval,expiry_time,principal_name) values(?,?,?,?,3600,?,?)",
            primary,session,now,now,expires,actor.toString());
        attribute(ServerSessionAttributes.ACTOR,actor);attribute(ServerSessionAttributes.GENERATION,generation);attribute(ServerSessionAttributes.EXPIRES,expires);
        ref=new Ref(actor,generation,session,expires);
    }
    private void attribute(String name,Object value){jdbc.update("insert into spring_session_attributes(session_primary_id,attribute_name,attribute_bytes) values(?,?,?)",primary,name,new SerializingConverter().convert(value));}
    private record Ref(UUID actorId,long credentialGeneration,String sessionId,long expiresAtEpochMillis)implements AuthenticatedServerSessionRef{}
    CurrentTransactionConnection current(){return CurrentTransactionConnection.capture(source);}
    int count(String table){return jdbc.queryForObject("select count(*) from "+table,Integer.class);}
    UUID project(){UUID id=UUID.randomUUID();new ProjectRepository(jdbc).insert(id,"fixture","/r6/"+id,null,"codex",null);return id;}
    UUID conversation(UUID project){UUID id=UUID.randomUUID();jdbc.update("insert into conversation(conversation_id,project_id,provider_id,title,execution_state) values(?,?,'codex','old','LEGACY')",id,project);return id;}
    @AfterEach void cleanup(){if(admin!=null&&schema!=null&&schema.matches("r6compat_[0-9a-f]{32}"))admin.execute("drop schema "+schema+" cascade");}
}
