package dev.agentsmaster.web;

import com.zaxxer.hikari.HikariDataSource;
import dev.agentsmaster.persistence.workflow.WorkflowFormatMaintenance;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Properties;
import javax.sql.DataSource;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods = false)
class WorkflowFormatDataSourceConfiguration {
    static final Path MOUNT=Path.of("/run/agentsmaster-format");
    private static final Path PIN=Path.of("/etc/agentsmaster/format-mount.properties");
    @Bean
    static BeanPostProcessor installedComposeDataSource(Environment environment) throws IOException {
        String file=environment.getProperty("agentsmaster.workflow.format-maintenance.config");
        var config=file==null?null:checkedConfig(Path.of(file));
        if((config==null || !config.compose()) && Files.exists(PIN,LinkOption.NOFOLLOW_LINKS))
            throw new IllegalStateException("FORMAT_COMPOSE_CONFIG_REQUIRED");
        return new BeanPostProcessor() {
            @Override public Object postProcessBeforeInitialization(Object bean,String name) {
                if(config!=null && config.compose() && bean instanceof DataSource) {
                    if(!(bean instanceof HikariDataSource pool)
                        || !("jdbc:postgresql://db:5432/"+config.database()+"?currentSchema="+config.schema()).equals(pool.getJdbcUrl())
                        || !config.runtimeRole().equals(pool.getUsername()))
                        throw new IllegalStateException("FORMAT_COMPOSE_DATASOURCE_MISMATCH");
                    // The installation inputs have already been strictly parsed. Check every physical
                    // connection, including reconnects, before any startup or business SQL can use it.
                    pool.setConnectionInitSql("""
                        do $format$
                        begin
                          if not coalesce((select session_user='%s' and current_user='%s'
                            and current_database()='%s' and current_schema()='%s'
                            and current_setting('cluster_name',true)='%s'
                            and inet_server_addr()='%s'::inet and inet_server_port()=5432
                            and system_identifier::text='%s' from pg_catalog.pg_control_system()),false) then
                            raise sqlstate '28000' using message='FORMAT_DATABASE_INSTANCE_MISMATCH';
                          end if;
                        end $format$
                        """.formatted(config.runtimeRole(),config.runtimeRole(),config.database(),config.schema(),
                            config.cluster(),config.bridgeAddress(),config.systemId()));
                }
                return bean;
            }
        };
    }

    static WorkflowFormatMaintenance.Config checkedConfig(Path path) throws IOException {
        var config=WorkflowFormatMaintenance.Config.load(path);
        if(!config.compose()) return config;
        if(!MOUNT.equals(path.getParent()) || !MOUNT.equals(config.ledger())
            || !MOUNT.resolve("trust.pem").equals(config.publicKey())
            || !Files.getFileStore(MOUNT).isReadOnly() || !Files.isRegularFile(PIN,LinkOption.NOFOLLOW_LINKS))
            throw new IllegalStateException("FORMAT_COMPOSE_CONFIG_LOCATION");
        var props=new Properties();
        try(var input=Files.newInputStream(PIN,LinkOption.NOFOLLOW_LINKS)) {
            props.load(new java.io.ByteArrayInputStream(input.readNBytes(8193)));
        }
        var info=Files.readAttributes(MOUNT,"unix:dev,ino,uid,gid",LinkOption.NOFOLLOW_LINKS);
        boolean match=props.stringPropertyNames().equals(java.util.Set.of("device","inode","identity","public-key-sha256"))
            && info.get("dev").toString().equals(props.getProperty("device"))
            && info.get("ino").toString().equals(props.getProperty("inode"))
            && Integer.valueOf(0).equals(info.get("uid")) && Integer.valueOf(10001).equals(info.get("gid"))
            && Files.readString(MOUNT.resolve("ledger-id")).trim().equals(props.getProperty("identity"))
            && dev.agentsmaster.persistence.container.ContainerProofCodec.sha256(Files.readAllBytes(config.publicKey()))
                .equals(props.getProperty("public-key-sha256"));
        if(!match) throw new IllegalStateException("FORMAT_COMPOSE_MOUNT_IDENTITY");
        return config;
    }
}
