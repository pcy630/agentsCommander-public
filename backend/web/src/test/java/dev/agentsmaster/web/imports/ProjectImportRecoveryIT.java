package dev.agentsmaster.web.imports;

import dev.agentsmaster.persistence.*;
import dev.agentsmaster.runtime.provider.ProviderDescriptor;
import dev.agentsmaster.runtime.provider.ProviderRegistry;
import dev.agentsmaster.web.ImportAuthorityFixture;
import dev.agentsmaster.web.LegacyMissingSelectionImportFixture;
import dev.agentsmaster.web.session.ServerSessionRef;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

/**
 * D02: an import survives a process restart, and the one correction a legacy operation may make is
 * bounded (design §6.2, §10).
 *
 * <p>Every operation in this suite is seeded directly as {@code CLONED}: that is the state where the
 * clone is a finished filesystem fact and only the registration is missing, so the test can prove the
 * service reads the selection from the row rather than from anything the process happened to hold.
 * A new service instance is built before recovery, which is the restart.
 */
class ProjectImportRecoveryIT {

    private JdbcTemplate admin;
    private javax.sql.DataSource source;
    private String schema;
    private Path temporaryRoot;
    private boolean schemaCreated;

    private JdbcTemplate jdbc;
    private Path projects;
    private Path repository;
    private ProjectImportService imports;
    private ImportOperationRepository operations;
    private ProjectRepository projectRepository;
    private ConversationRepository conversations;
    private ServerSessionRef session;

    private void database() {
        String url = required("AGENTSMASTER_TEST_JDBC_URL");
        String user = required("AGENTSMASTER_TEST_JDBC_USER");
        String password = System.getenv("AGENTSMASTER_TEST_JDBC_PASSWORD");
        if (password == null) throw new IllegalStateException("Missing AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        schema = "importrecovery_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute((org.springframework.jdbc.core.ConnectionCallback<Void>) connection -> {
            try (var statement = connection.createStatement()) {
                statement.execute("create schema " + schema);
                schemaCreated = true;
            }
            return null;
        });
        source = new DriverManagerDataSource(
            url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema, user, password);
        Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
    }

    @BeforeEach
    void fixture() throws Exception {
        try {
            database();
            jdbc = new JdbcTemplate(source);
            Path root = Path.of("target", "import-recovery-it", UUID.randomUUID().toString()).toAbsolutePath().normalize();
            temporaryRoot = root;
            Files.createDirectories(root);
            projects = root.resolve("projects");
            Files.createDirectories(projects);

            repository = root.resolve("source");
            git("init", "--initial-branch=main", repository.toString());
            Files.writeString(repository.resolve("README.md"), "hello\n");
            git("-C", repository.toString(), "add", "README.md");
            git("-C", repository.toString(), "-c", "user.email=t@example.invalid", "-c", "user.name=t",
                "commit", "-m", "first");

            operations = new ImportOperationRepository(jdbc);
            projectRepository = new ProjectRepository(jdbc);
            conversations = new ConversationRepository(jdbc);
            session = ImportAuthorityFixture.consoleSession(jdbc, UUID.randomUUID());
            imports = service();
        } catch (Exception | Error initializationFailure) {
            try { cleanup(); }
            catch (Exception | Error cleanupFailure) { initializationFailure.addSuppressed(cleanupFailure); }
            throw initializationFailure;
        }
    }

    @AfterEach
    void cleanup() throws Exception {
        // Close this method's service before removing its database or files. A setup failure calls
        // this same method; successful removals clear their flags before any resource-close failure.
        if (imports != null) {
            imports.close();
            imports = null;
        }
        Exception failure = null;
        if (schemaCreated) {
            try {
                admin.execute((org.springframework.jdbc.core.ConnectionCallback<Void>) connection -> {
                    try (var statement = connection.createStatement()) {
                        statement.execute("drop schema " + schema + " cascade");
                        schemaCreated = false;
                        schema = null;
                    }
                    return null;
                });
            } catch (RuntimeException failed) {
                failure = failed;
            }
        }
        if (temporaryRoot != null) {
            try {
                deleteTree(temporaryRoot);
                temporaryRoot = null;
            } catch (Exception failed) {
                if (failure == null) failure = failed;
                else failure.addSuppressed(failed);
            }
        }
        if (failure != null) throw failure;
    }

    @Test
    void newServiceInstanceRecoversSelectedNameAndProvider() throws Exception {
        var seeded = seedCloned("restart", "我选的名字", "codex", true);
        // A restart: nothing but the row survives. Clone count stays one because recovery only renames
        // the finished attempt and registers it.
        imports.close();
        imports = service();

        var report = imports.recover();

        assertEquals(1, report.registered(), String.valueOf(operations.find(seeded.operationId()).orElseThrow()));
        var stored = operations.find(seeded.operationId()).orElseThrow();
        assertEquals(ImportOperationRepository.REGISTERED, stored.stage());
        var project = projectRepository.find(seeded.projectId()).orElseThrow();
        assertEquals("我选的名字", project.name());
        assertEquals("codex", project.defaultProviderId());
        var conversation = conversations.listByProject(seeded.projectId());
        assertEquals(1, conversation.size());
        assertEquals("codex", conversation.getFirst().providerId());
        assertTrue(Files.isRegularFile(Path.of(stored.targetDirectory()).resolve("only-clone.txt")),
            "the recovery renamed the attempt the test cloned, it did not clone a second one");
        try (var attempts = Files.list(projects.resolve(".imports"))) {
            assertEquals(0, attempts.count(), "a second clone would have left a second attempt directory");
        }
    }

    @Test
    void registrationTransactionRollsBackAllThreeRows() throws Exception {
        var seeded = seedCloned("rollback", "事务项目", "codex", true);
        String trigger = "fail_conversation_" + UUID.randomUUID().toString().replace("-", "");
        jdbc.execute("create function " + trigger + "() returns trigger language plpgsql as $$ begin"
            + " raise exception 'injected first-conversation failure'; end $$");
        jdbc.execute("create trigger " + trigger + " before insert on conversation for each row"
            + " execute function " + trigger + "()");

        var view = imports.completeRegistration(seeded.operationId());

        assertEquals("FAILED", view.stage(), "the registration reports the failed transaction");
        assertEquals(ProjectImportService.REGISTRATION_FAILED, view.failureCode());
        assertEquals(0, count("select count(*) from project"), "no orphan project after the rollback");
        assertEquals(0, count("select count(*) from conversation"));
        var stored = operations.find(seeded.operationId()).orElseThrow();
        assertEquals(ImportOperationRepository.FAILED, stored.stage());
        assertNull(stored.conversationId(), "the REGISTERED fact rolled back with the project");

        jdbc.execute("drop trigger " + trigger + " on conversation");
        jdbc.execute("drop function " + trigger);
        imports.retry(seeded.operationId(), null, session);
        awaitRegistered(seeded.operationId());

        assertEquals(ImportOperationRepository.REGISTERED,
            operations.find(seeded.operationId()).orElseThrow().stage(), "the operation is still retryable");
        assertEquals(1, count("select count(*) from project"));
        assertEquals(1, count("select count(*) from conversation"));
    }

    @Test
    void legacyMissingSelectionFailsVisiblyThenAcceptsOneCorrection() throws Exception {
        UUID operationId = UUID.randomUUID(), projectId = UUID.randomUUID();
        Path target = projects.resolve(projectId.toString());
        Path attempt = projects.resolve(".imports").resolve(operationId + "-legacy");
        Files.createDirectories(attempt);
        git("clone", "--", repository.toString(), attempt.toString());
        Files.writeString(attempt.resolve("only-clone.txt"), "from the only clone\n");
        var registry = new ProviderRegistry(List.of(new StubProvider("codex"), new StubProvider("codebuddy")));
        try (var legacy = new LegacyMissingSelectionImportFixture(operationId, projectId, "legacy",
                repository.toUri().toASCIIString(), "main", target, attempt);
             var legacyImports = new ProjectImportService(legacy.jdbc(), legacy.source(), legacy.operations(),
                legacy.projects(), legacy.conversations(), registry, projects, "git",
                ImportAuthorityFixture.verifier(legacy.jdbc()))) {
            var upgraded = legacy.operations().find(operationId).orElseThrow();
            assertEquals(operationId, upgraded.operationId());
            assertEquals(projectId, upgraded.projectId());
            assertEquals(attempt.toString(), upgraded.attemptDirectory());
            assertEquals(ImportOperationRepository.CLONED, upgraded.stage());
            assertNull(upgraded.requestedProviderId());
            assertTrue(upgraded.hasCloneFact());
            assertEquals(attempt.toString(), upgraded.cloneCompletedAttempt());
            assertEquals(0, legacy.delegationCount(), "this is a real pre-V46 operation with no delegation");

            var report = legacyImports.recover();
            assertEquals(0, report.registered());
            var failed = legacy.operations().find(operationId).orElseThrow();
            assertEquals(ImportOperationRepository.FAILED, failed.stage());
            assertEquals(ProjectImportService.MISSING_IMPORT_SELECTION, failed.failureCode(),
                "the server must not pick a provider for a legacy row");
            assertEquals(0, legacy.jdbc().queryForObject("select count(*) from project", Integer.class));
            assertTrue(Files.isDirectory(attempt), "the clone is kept for the correction");
            assertEquals(0, legacy.delegationCount(), "recover never manufactures a request delegation");

            legacyImports.retry(operationId, new ProjectImportService.Correction("codex", "补选后的名字"), legacy.session());
            var corrected = legacy.awaitTerminal();
            assertEquals(ImportOperationRepository.REGISTERED, corrected.stage());
            assertEquals(operationId, corrected.operationId());
            assertEquals(projectId, corrected.projectId(), "the same operation and project identity");
            assertEquals("codex", corrected.requestedProviderId());
            assertEquals("补选后的名字", corrected.requestedName());
            assertEquals("补选后的名字", legacy.projects().find(projectId).orElseThrow().name());
            assertEquals(1, legacy.jdbc().queryForObject("select count(*) from project", Integer.class));
            assertEquals(1, legacy.jdbc().queryForObject("select count(*) from conversation", Integer.class));
            assertEquals(attempt.toString(), corrected.attemptDirectory(), "no fresh clone attempt was reserved");
            assertEquals(upgraded.cloneCompletedAt(), corrected.cloneCompletedAt());
            assertEquals(upgraded.cloneCompletedAttempt(), corrected.cloneCompletedAttempt());
            assertEquals("from the only clone\n", Files.readString(target.resolve("only-clone.txt")));
            assertFalse(Files.exists(attempt));
            assertEquals(1, legacy.delegationCount());

            var conflict = assertThrows(RepositoryException.class, () -> legacyImports.retry(operationId,
                new ProjectImportService.Correction("codebuddy", "另一个名字"), legacy.session()));
            assertEquals(dev.agentsmaster.adapter_api.ErrorCode.STATE_CONFLICT, conflict.code());
            assertEquals(1, legacy.delegationCount());
        }
    }

    @Test
    void directCompletionAttributesUncheckedPreparationFailureToItsActualInput() throws Exception {
        assertPreparationFailure(false);
    }

    @Test
    void startupRecoveryAttributesUncheckedPreparationFailureToItsActualInput() throws Exception {
        assertPreparationFailure(true);
    }

    private void assertPreparationFailure(boolean recovery) throws Exception {
        var seeded = seedCloned(recovery ? "prepare-recover" : "prepare-direct", "保留原阶段", "codex", true);
        var expected = operations.find(seeded.operationId()).orElseThrow();
        var registry = new ProviderRegistry(List.of(new StubProvider("codex"), new StubProvider("codebuddy")));
        try (var failing = new ProjectImportService(jdbc, source, operations, projectRepository, conversations,
                registry, projects, "git", java.time.Duration.ofSeconds(1), 1024,
                builder -> { throw new IllegalStateException("injected-registration-prepare"); },
                ImportAuthorityFixture.verifier(jdbc))) {
            // The unchecked exception originates in repositoryUsable's process starter, before any
            // consumption transaction. Both public registration entries must record the same outcome.
            if (recovery) assertEquals(0, failing.recover().registered());
            else assertEquals("FAILED", failing.completeRegistration(seeded.operationId()).stage());
            var failed = operations.find(seeded.operationId()).orElseThrow();
            assertEquals(ImportOperationRepository.FAILED, failed.stage());
            assertEquals(ProjectImportService.REGISTRATION_FAILED, failed.failureCode());
            assertTrue(failed.failureDetail().contains("injected-registration-prepare"));
            assertEquals(expected.operationRevision() + 1, failed.operationRevision());
            assertEquals(expected.attemptDirectory(), failed.attemptDirectory());
            assertEquals(expected.cloneCompletedAt(), failed.cloneCompletedAt());
            assertEquals(expected.cloneCompletedAttempt(), failed.cloneCompletedAttempt());
            assertEquals(0, count("select count(*) from project"));
            assertEquals(0, count("select count(*) from conversation"));
            assertEquals(0, count("select count(*) from wf_import_registration_delegation where consumed_at is not null"));
            assertTrue(Files.isRegularFile(Path.of(failed.targetDirectory()).resolve("only-clone.txt")),
                "preparation failure keeps the moved clone and does not manufacture registration");
            if (!recovery) {
                // A direct caller can also supply a FAILED row with a completed clone. Its exact
                // stage/revision remains the expected value; the handler must not coerce it to CLONED.
                assertEquals("FAILED", failing.completeRegistration(seeded.operationId()).stage());
                assertEquals(failed.operationRevision() + 1,
                    operations.find(seeded.operationId()).orElseThrow().operationRevision());
            }
        }
    }

    @Test
    void registeredImportCannotRetry() throws Exception {
        var view = imports.start("registered", request(repository, "已注册", "codex"), session);
        awaitTerminal(view.operationId());

        var conflict = assertThrows(RepositoryException.class, () -> imports.retry(view.operationId(), null, session));
        assertEquals(dev.agentsmaster.adapter_api.ErrorCode.STATE_CONFLICT, conflict.code());
        var corrected = assertThrows(RepositoryException.class, () -> imports.retry(view.operationId(),
            new ProjectImportService.Correction("codex", "改名"), session));
        assertEquals(dev.agentsmaster.adapter_api.ErrorCode.STATE_CONFLICT, corrected.code());
    }

    @Test
    void sameStartKeyDifferentRequestConflicts() throws Exception {
        var first = imports.start("same-key", request(repository, "第一个名字", "codex"), session);

        assertThrows(RepositoryException.class,
            () -> imports.start("same-key", request(repository, "另一个名字", "codex"), session));
        assertThrows(RepositoryException.class,
            () -> imports.start("same-key", request(repository, "第一个名字", "codebuddy"), session));
        var replay = imports.start("same-key", request(repository, "第一个名字", "codex"), session);
        assertEquals(first.operationId(), replay.operationId(), "an identical replay returns the operation");
    }

    @Test
    void retryKeepsSourceBranchAndProjectIdentity() throws Exception {
        var seeded = seedCloned("identity", "不变", "codex", true);
        var before = operations.find(seeded.operationId()).orElseThrow();

        imports.retry(seeded.operationId(), null, session);
        awaitRegistered(seeded.operationId());

        var after = operations.find(seeded.operationId()).orElseThrow();
        assertEquals(before.sourceUrl(), after.sourceUrl(), "retry never rewrites the source URL");
        assertEquals(before.branch(), after.branch());
        assertEquals(before.projectId(), after.projectId());
        assertEquals("不变", projectRepository.find(seeded.projectId()).orElseThrow().name());
    }

    /**
     * DG02: an attempt ordinal counted inside the process starts at one again after a restart, so the
     * first retry would clone into the half-clone the previous process left behind. The stored row (plus
     * what is on disk) has to be the counter, and the leftover directory stays exactly as it was.
     */
    @Test
    void retryAfterRestartDoesNotReuseX1() throws Exception {
        UUID operationId = UUID.randomUUID(), projectId = UUID.randomUUID();
        Path target = projects.resolve(projectId.toString());
        Path firstAttempt = projects.resolve(".imports").resolve(operationId + "-1");
        Files.createDirectories(firstAttempt);
        Files.writeString(firstAttempt.resolve("half-clone.txt"), "a clone that never finished\n");
        seedInsert(operationId, "restart-retry", projectId,
            repository.toUri().toASCIIString(), "main", "重启重试", "codex",
            target.toString(), firstAttempt.toString());
        seedFail(operationId, "CLONE_FAILED", "the previous process died mid-clone");

        // A restart: the row and the directory survive, the process-local counter does not.
        imports.close();
        imports = service();

        imports.retry(operationId, null, session);
        awaitTerminal(operationId);
        var settled = operations.find(operationId).orElseThrow();

        assertEquals(ImportOperationRepository.REGISTERED, settled.stage(), String.valueOf(settled));
        assertNotEquals(firstAttempt.toString(), settled.attemptDirectory(),
            "a restarted process must not count its attempts from zero");
        assertTrue(Files.isRegularFile(firstAttempt.resolve("half-clone.txt")),
            "the leftover attempt is evidence; it is kept, not reused or cleaned up");
        assertTrue(Files.isDirectory(Path.of(settled.targetDirectory()).resolve(".git")),
            "the retry cloned into its own directory, and that clone is the project");
    }

    @Test
    void aProviderThatIsNoLongerRegisteredFailsVisibly() throws Exception {
        var seeded = seedCloned("gone-provider", "旧厂商", "ghost", true);

        var report = imports.recover();

        assertEquals(0, report.registered());
        var stored = operations.find(seeded.operationId()).orElseThrow();
        assertEquals(ImportOperationRepository.FAILED, stored.stage());
        assertEquals(ProjectImportService.PROVIDER_UNAVAILABLE, stored.failureCode(),
            "the import fails instead of substituting another vendor");
        assertEquals(0, count("select count(*) from project"));
        assertTrue(Files.isDirectory(Path.of(stored.attemptDirectory())));
    }

    private ProjectImportService service() {
        var registry = new ProviderRegistry(List.of(new StubProvider("codex"), new StubProvider("codebuddy")));
        return new ProjectImportService(jdbc, source, operations, projectRepository, conversations, registry,
            projects, "git", ImportAuthorityFixture.verifier(jdbc));
    }

    private ProjectImportService.Request request(Path sourcePath, String name, String providerId) {
        return new ProjectImportService.Request(sourcePath.toUri().toASCIIString(),
            null, name, providerId);
    }

    /** A finished clone plus the row that says so; the service never started this operation. */
    private Seeded seedCloned(String key, String requestedName, String requestedProviderId, boolean marker)
            throws Exception {
        UUID operationId = UUID.randomUUID(), projectId = UUID.randomUUID();
        Path target = projects.resolve(projectId.toString());
        Path attempt = projects.resolve(".imports").resolve(operationId + "-seed");
        Files.createDirectories(attempt);
        git("clone", "--", repository.toString(), attempt.toString());
        if (marker) Files.writeString(attempt.resolve("only-clone.txt"), "from the only clone\n");
        seedInsert(operationId, key, projectId, repository.toUri().toASCIIString(),
            "main", requestedName, requestedProviderId, target.toString(), attempt.toString());
        seedAdvance(operationId, ImportOperationRepository.CLONING);
        seedAdvance(operationId, ImportOperationRepository.CLONED);
        return new Seeded(operationId, projectId);
    }

    private void awaitTerminal(UUID operationId) throws Exception {
        long deadline = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < deadline) {
            var stored = operations.find(operationId).orElseThrow();
            if (ImportOperationRepository.REGISTERED.equals(stored.stage())
                || ImportOperationRepository.FAILED.equals(stored.stage())) return;
            Thread.sleep(50);
        }
        fail("the import did not settle within 60 s");
    }

    /**
     * The registration path does not pass through an in-progress stage: a retry of a
     * {@code REGISTRATION_FAILED} row is still {@code FAILED} while the worker runs, so waiting for
     * "not in flight" would return before the registration happened.
     */
    private void awaitRegistered(UUID operationId) throws Exception {
        long deadline = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < deadline) {
            var stored = operations.find(operationId).orElseThrow();
            if (ImportOperationRepository.REGISTERED.equals(stored.stage())) return;
            Thread.sleep(50);
        }
        fail("the import was not registered within 60 s: "
            + operations.find(operationId).orElseThrow());
    }

    private static void git(String... arguments) throws Exception {
        var command = new ArrayList<String>();
        command.add("git");
        command.addAll(List.of(arguments));
        var process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(process.waitFor(60, TimeUnit.SECONDS), "git timed out: " + command);
        assertEquals(0, process.exitValue(), "git failed: " + command + "\n" + output);
    }

    private int count(String sql, Object... arguments) {
        Integer total = jdbc.queryForObject(sql, Integer.class, arguments);
        return total == null ? 0 : total;
    }

    private static void deleteTree(Path root) throws Exception {
        if (Files.notExists(root)) return;
        // Files.walk does not follow directory links. Attribute access also stays on the entry itself.
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                if (Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    var dos = Files.getFileAttributeView(path,
                        java.nio.file.attribute.DosFileAttributeView.class, java.nio.file.LinkOption.NOFOLLOW_LINKS);
                    if (dos != null && dos.readAttributes().isReadOnly()) dos.setReadOnly(false);
                }
                Files.deleteIfExists(path);
            }
        }
    }

    private static String required(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank())
            throw new IllegalStateException("Required integration configuration missing: " + key);
        return value;
    }

    private record Seeded(UUID operationId, UUID projectId) {}

    /** Only the descriptor is read here: importing never starts a provider. */
    private record StubProvider(String providerId) implements dev.agentsmaster.runtime.provider.Provider {
        @Override public ProviderDescriptor descriptor() {
            return new ProviderDescriptor(providerId, providerId, "test", "true", List.of("on-request"), dev.agentsmaster.adapter_api.ExecutionPolicyMappings.CODEX_TEMPLATE, java.util.Map.of(), null);
        }
        @Override public dev.agentsmaster.runtime.process.LaunchSpec launchSpec(
                dev.agentsmaster.runtime.provider.LaunchRequest request) {
            throw new UnsupportedOperationException("import never launches");
        }
        @Override public dev.agentsmaster.adapter_api.driver.AgentDriver createDriver(
                dev.agentsmaster.runtime.RuntimeIo io, dev.agentsmaster.adapter_api.driver.AgentSignalSink sink) {
            throw new UnsupportedOperationException("import never launches");
        }
    }

    // Seeding helpers: every production mutation is scope-bound, so the fixture opens one request or
    // background transaction per step and passes the returned snapshot to the next one.
    private void seedInsert(UUID operationId, String key, UUID projectId, String sourceUrl, String branch,
                            String name, String provider, String target, String attempt) {
        new org.springframework.transaction.support.TransactionTemplate(
            new org.springframework.jdbc.datasource.DataSourceTransactionManager(source)).executeWithoutResult(status -> {
            var current = dev.agentsmaster.persistence.workflow.authority.CurrentTransactionConnection.capture(source);
            var scope = operations.beginRequest(current, projectId, ImportAuthorityFixture.verifier(jdbc), session);
            var inserted = operations.insert(scope, operationId, key, projectId, sourceUrl, branch, name, provider, target, attempt);
            // A newly accepted import is one request transaction: the delegation that V46 requires at
            // commit is issued here, from the same verified scope, and its row is what later steps see.
            operations.issueOrReplaceRegistrationDelegation(scope, inserted);
        });
    }

    private void seedAdvance(UUID operationId, String stage) {
        new org.springframework.transaction.support.TransactionTemplate(
            new org.springframework.jdbc.datasource.DataSourceTransactionManager(source)).executeWithoutResult(status -> {
            var current = dev.agentsmaster.persistence.workflow.authority.CurrentTransactionConnection.capture(source);
            var snapshot = operations.find(operationId).orElseThrow();
            var scope = operations.beginBackground(current, snapshot);
            operations.advance(scope, operations.lock(scope, operationId), stage);
        });
    }

    private void seedFail(UUID operationId, String code, String detail) {
        new org.springframework.transaction.support.TransactionTemplate(
            new org.springframework.jdbc.datasource.DataSourceTransactionManager(source)).executeWithoutResult(status -> {
            var current = dev.agentsmaster.persistence.workflow.authority.CurrentTransactionConnection.capture(source);
            var snapshot = operations.find(operationId).orElseThrow();
            var scope = operations.beginBackground(current, snapshot);
            operations.fail(scope, operations.lock(scope, operationId), code, detail);
        });
    }

}
