package dev.agentsmaster.web;

import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.ImportOperationRepository;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.web.session.ServerSessionRef;
import java.nio.file.Path;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Only the two legacy-selection tests: a V45 CLONED row, upgraded without any delegation. */
public final class LegacyMissingSelectionImportFixture implements AutoCloseable {
    private final JdbcTemplate admin;
    private final String schema;
    private final DriverManagerDataSource source;
    private final JdbcTemplate jdbc;
    private final UUID operationId;
    private final ImportOperationRepository operations;
    private final ProjectRepository projects;
    private final ConversationRepository conversations;
    private final ServerSessionRef session;
    private boolean schemaCreated;

    public LegacyMissingSelectionImportFixture(UUID operationId, UUID projectId, String key,
            String sourceUrl, String branch, Path target, Path attempt) {
        String url = required("AGENTSMASTER_TEST_JDBC_URL");
        String user = required("AGENTSMASTER_TEST_JDBC_USER");
        String password = System.getenv("AGENTSMASTER_TEST_JDBC_PASSWORD");
        if (password == null) throw new IllegalStateException("Missing AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        schema = "legacy_selection_" + UUID.randomUUID().toString().replace("-", "");
        source = new DriverManagerDataSource(
            url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema, user, password);
        jdbc = new JdbcTemplate(source);
        this.operationId = operationId;
        try {
            admin.execute("create schema " + schema);
            schemaCreated = true;
            Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema)
                .target("45").load().migrate();
            // This INSERT really predates V46. No trigger is disabled and no delegation is issued/deleted.
            jdbc.update("""
                insert into import_operation(operation_id,idempotency_key,project_id,source_url,branch,
                    requested_name,requested_provider_id,target_directory,attempt_directory,stage)
                values (?,?,?,?,?,null,null,?,?,'CLONED')
                """, operationId, key, projectId, sourceUrl, branch, target.toString(), attempt.toString());
            Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema)
                .target("46").load().migrate();
            operations = new ImportOperationRepository(jdbc);
            projects = new ProjectRepository(jdbc);
            conversations = new ConversationRepository(jdbc);
            // A current request after the upgrade, not a historical or background authorization.
            session = ImportAuthorityFixture.consoleSession(jdbc, UUID.randomUUID());
        } catch (RuntimeException | Error failed) {
            try { close(); } catch (RuntimeException cleanup) { failed.addSuppressed(cleanup); }
            throw failed;
        }
    }

    public DataSource source() { return source; }
    public JdbcTemplate jdbc() { return jdbc; }
    public ImportOperationRepository operations() { return operations; }
    public ProjectRepository projects() { return projects; }
    public ConversationRepository conversations() { return conversations; }
    public ServerSessionRef session() { return session; }

    public int delegationCount() {
        return jdbc.queryForObject("select count(*) from wf_import_registration_delegation where operation_id=?",
            Integer.class, operationId);
    }

    /** Poll this fixture's schema, never the enclosing class's current-schema operations repository. */
    public ImportOperationRepository.ImportOperation awaitTerminal() throws InterruptedException {
        long deadline = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < deadline) {
            var row = operations.find(operationId).orElseThrow();
            if (ImportOperationRepository.REGISTERED.equals(row.stage())
                || ImportOperationRepository.FAILED.equals(row.stage())) return row;
            Thread.sleep(50);
        }
        throw new AssertionError("legacy import did not settle: " + operations.find(operationId).orElseThrow());
    }

    @Override public void close() {
        if (schemaCreated) {
            admin.execute("drop schema " + schema + " cascade");
            schemaCreated = false;
        }
    }

    private static String required(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank())
            throw new IllegalStateException("Required integration configuration missing: " + key);
        return value;
    }
}
