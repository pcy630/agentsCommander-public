package dev.agentsmaster.web;

import dev.agentsmaster.persistence.release.ReleaseManifest;
import dev.agentsmaster.persistence.release.ReleaseSchemaGate;
import dev.agentsmaster.persistence.release.SchemaReady;
import java.nio.file.Path;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Owns the schema gate alone so it stays acyclic: PersistenceConfiguration and SecurityConfiguration
 * depend on this bean, but nothing this bean needs depends on them. Web never creates tables.
 */
@Configuration(proxyBeanMethods = false)
public class ReleaseConfiguration {
    @Bean public SchemaReady schemaReady(DataSource source,@Value("${agentsmaster.release.manifest:}") String manifestPath,@Value("${agentsmaster.release.expected-schema-version:58}") int fallback){
        int expected=manifestPath==null||manifestPath.isBlank()?fallback:ReleaseManifest.load(Path.of(manifestPath)).expectedSchemaVersion();
        ReleaseSchemaGate.verify(source,expected);
        return new SchemaReady(expected);
    }
}
