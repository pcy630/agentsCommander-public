package dev.agentsmaster.web;

import dev.agentsmaster.persistence.release.ReleaseManifest;
import dev.agentsmaster.persistence.release.ReleaseSchemaGate;
import dev.agentsmaster.persistence.release.SchemaReady;
import java.io.IOException;
import java.nio.file.Path;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/**
 * Owns the schema gate alone so it stays acyclic: PersistenceConfiguration and SecurityConfiguration
 * depend on this bean, but nothing this bean needs depends on them. Web never creates tables.
 */
@Configuration(proxyBeanMethods = false)
public class ReleaseConfiguration {
    @Bean
    public SchemaReady schemaReady(DataSource source, @Value("${agentsmaster.release.manifest:}") String manifestPath,
            @Value("${agentsmaster.release.expected-schema-version:}") Integer override) {
        int expected;
        if (!manifestPath.isBlank()) {
            expected = ReleaseManifest.load(Path.of(manifestPath)).expectedSchemaVersion();
        } else {
            expected = override == null ? packagedSchemaVersion() : override;
        }
        ReleaseSchemaGate.verify(source,expected);
        return new SchemaReady(expected);
    }

    private static int packagedSchemaVersion() {
        try (var resource = ReleaseConfiguration.class.getResourceAsStream("/contracts/release-contract.json")) {
            if (resource == null) throw new IllegalStateException("release_contract_missing");
            var version = JsonMapper.builder().build().readTree(resource).path("expectedSchemaVersion");
            if (!version.isIntegralNumber() || !version.canConvertToInt() || version.intValue() < 1)
                throw new IllegalStateException("release_contract_schema_version_invalid");
            return version.intValue();
        } catch (IOException failure) {
            throw new IllegalStateException("release_contract_unreadable", failure);
        }
    }
}
