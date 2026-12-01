package dev.agentsmaster.web;

import dev.agentsmaster.persistence.*;
import dev.agentsmaster.runtime.provider.ProviderDescriptor;
import dev.agentsmaster.runtime.provider.ProviderRegistry;
import dev.agentsmaster.web.api.ImportOperationController;
import dev.agentsmaster.web.api.ProjectController;
import dev.agentsmaster.web.api.ProjectDeletionService;
import dev.agentsmaster.web.api.ProjectDirectoryService;
import dev.agentsmaster.web.imports.ProjectImportService;
import dev.agentsmaster.web.session.ServerSessionRef;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Git URL import against the real schema and a real {@code git} (card T2.3).
 *
 * <p>The sources are local repositories created by this suite, so the suite needs no network but still
 * runs the real clone: the argv, the environment, the classification of git's own failures and the
 * rename into place are all exercised. What a local source cannot show is a credential prompt, so the
 * authentication classification is asserted directly on {@code classify}.
 */
class ProjectImportHttpIT {

    private JdbcTemplate admin;
    private JdbcTemplate jdbc;
    private String schema;
    private javax.sql.DataSource source;
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private Path temporaryRoot;
    private boolean schemaCreated;

    private MockMvc mvc;
    private Path projects;
    private Path repository;
    private Path emptyRepository;
    private ProjectImportService imports;
    private ImportOperationRepository operations;
    private ProjectRepository projectRepository;
    private ConversationRepository conversations;
    private ProviderRegistry registry;
    private ServerSessionRef session;

    private void database() {
        String url = required("AGENTSMASTER_TEST_JDBC_URL");
        String user = required("AGENTSMASTER_TEST_JDBC_USER");
        String password = System.getenv("AGENTSMASTER_TEST_JDBC_PASSWORD");
        if (password == null) throw new IllegalStateException("Missing AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        schema = "import_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute((org.springframework.jdbc.core.ConnectionCallback<Void>) connection -> {
            try (var statement = connection.createStatement()) {
                statement.execute("create schema " + schema);
                schemaCreated = true;
            }
            return null;
        });
        source = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema,
            user, password);
        jdbc = new JdbcTemplate(source);
        Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
    }

    @BeforeEach
    void fixture() throws Exception {
        try {
            database();
            session = ImportAuthorityFixture.consoleSession(jdbc, UUID.randomUUID());
            Path root = Path.of("target", "import-it", UUID.randomUUID().toString()).toAbsolutePath().normalize();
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

            emptyRepository = root.resolve("empty");
            git("init", "--initial-branch=main", emptyRepository.toString());

            var transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
            projectRepository = new ProjectRepository(jdbc);
            conversations = new ConversationRepository(jdbc);
            operations = new ImportOperationRepository(jdbc);
            registry = new ProviderRegistry(List.of(new StubProvider("codex"), new StubProvider("codebuddy")));
            imports = new ProjectImportService(jdbc, source, operations, projectRepository, conversations,
                registry, projects, "git", ImportAuthorityFixture.verifier(jdbc));
            mvc = MockMvcBuilders.standaloneSetup(
                    new ProjectController(projectRepository, imports, registry, ProjectDirectoryService.withoutRoot(),
                        new ProjectDeletionService(jdbc, transactions,
                            new dev.agentsmaster.web.attachments.AttachmentStorage(""))),
                    new ImportOperationController(imports))
                .setControllerAdvice(new ContractErrorAdvice())
                .setMessageConverters(new JacksonJsonHttpMessageConverter(JsonMapper.builder().build()))
                .build();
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
    void anImportClonesRenamesAndRegistersTheProjectWithItsFirstConversation() throws Exception {
        var view = start("first", repository, null, null, "codex");
        var settled = awaitTerminal(view.path("operationId").asString());

        assertEquals("REGISTERED", settled.stage(), String.valueOf(settled));
        UUID projectId = settled.projectId();
        var project = new ProjectRepository(jdbc).find(projectId).orElseThrow();
        Path target = Path.of(project.canonicalDirectory());
        assertEquals(projects.resolve(projectId.toString()), target);
        assertTrue(Files.isRegularFile(target.resolve("README.md")), "the clone's content is in place");
        assertTrue(Files.isDirectory(target.resolve(".git")), "the imported directory is a repository");
        assertEquals("source", project.name(), "the name comes from the repository, not from the uuid directory");
        assertEquals(repository.toUri().toASCIIString(), project.origin());
        assertEquals("codex", project.defaultProviderId());

        var conversation = new ConversationRepository(jdbc).listByProject(projectId);
        assertEquals(1, conversation.size());
        assertEquals("codex", conversation.getFirst().providerId());
        assertFalse(Files.exists(Path.of(settled.attemptDirectory())),
            "the attempt directory was renamed, not copied");
    }

    @Test
    void theSameIdempotencyKeyYieldsOneOperationAndOneProject() throws Exception {
        var first = start("same", repository, null, null, "codex");
        var second = start("same", repository, null, null, "codex");

        assertEquals(first.path("operationId").asString(), second.path("operationId").asString());
        awaitTerminal(first.path("operationId").asString());
        assertEquals(1, count("select count(*) from import_operation"));
        assertEquals(1, count("select count(*) from project"));
    }

    /**
     * DG05 through the import route: the clone lands in the configured projects directory, so registering
     * that same directory under another spelling must answer the imported project. A second project would
     * be a second identity — and with a capacity above one, a second execution slot writing those files.
     */
    @Test
    void anAliasOfAnImportedDirectoryDoesNotRegisterASecondProject() throws Exception {
        var view = start("alias", repository, null, null, "codex");
        var settled = awaitTerminal(view.path("operationId").asString());
        assertEquals("REGISTERED", settled.stage(), String.valueOf(settled));
        Path target = Path.of(settled.targetDirectory());

        Path alias = projects.resolveSibling("projects-alias");
        Assumptions.assumeTrue(DirectoryAlias.create(projects, alias).isPresent(),
            "this host refused to create a junction/symlink; the alias fixture does not exist, so the test is"
                + " skipped and does not count as a pass");
        Path aliased = alias.resolve(target.getFileName());
        assertTrue(Files.isSameFile(aliased, target), "the fixture must be one physical directory under two names");

        var answer = mvc.perform(post("/api/projects/register")
                .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, session.actorId())
                .requestAttr(TrustedActor.ADMIN_ATTRIBUTE, true)
                .requestAttr(TrustedActor.CREDENTIAL_GENERATION_ATTRIBUTE, session.credentialGeneration())
                .requestAttr(TrustedActor.AUTH_SESSION_ATTRIBUTE, session.sessionId())
                .requestAttr(TrustedActor.AUTH_EXPIRY_ATTRIBUTE, session.expiresAtEpochMillis()).header("X-CSRF-Token", "token")
                .contentType("application/json")
                .content(JSON.writeValueAsString(Map.of("directory", aliased.toString(), "providerId", "codex"))))
            .andExpect(status().isOk())
            .andReturn();

        assertEquals(settled.projectId().toString(),
            JSON.readTree(answer.getResponse().getContentAsString()).path("projectId").asString(),
            "the alias names the directory the import already registered");
        assertEquals(1, count("select count(*) from project"));
        assertEquals(1, count("select count(*) from conversation"), "the known project keeps its one conversation");
    }

    @Test
    void anEmptyRepositoryStillBecomesAProject() throws Exception {
        var view = start("empty", emptyRepository, null, null, "codex");
        var settled = awaitTerminal(view.path("operationId").asString());

        assertEquals("REGISTERED", settled.stage(), String.valueOf(settled));
        assertEquals(1, count("select count(*) from project"));
        assertEquals(1, count("select count(*) from conversation"));
        assertTrue(Files.isDirectory(Path.of(settled.targetDirectory()).resolve(".git")));
    }

    @Test
    void aMissingBranchFailsWithItsOwnCodeAndKeepsTheAttemptDirectory() throws Exception {
        var view = start("branch", repository, "no-such-branch", null, "codex");
        var settled = awaitTerminal(view.path("operationId").asString());

        assertEquals("FAILED", settled.stage(), String.valueOf(settled));
        assertEquals("BRANCH_NOT_FOUND", settled.failureCode(), String.valueOf(settled));
        assertTrue(Files.isDirectory(Path.of(settled.attemptDirectory())),
            "a failed attempt is kept for inspection");
        assertEquals(0, count("select count(*) from project"));
    }

    @Test
    void aRetryUsesAFreshAttemptDirectory() throws Exception {
        var view = start("retry", repository, "no-such-branch", null, "codex");
        String operationId = view.path("operationId").asString();
        awaitTerminal(operationId);
        String firstAttempt = jdbc.queryForObject("select attempt_directory from import_operation where operation_id=?",
            String.class, UUID.fromString(operationId));

        mvc.perform(post("/api/import-operations/" + operationId + "/retry")
                .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, session.actorId())
                .requestAttr(TrustedActor.ADMIN_ATTRIBUTE, true)
                .requestAttr(TrustedActor.CREDENTIAL_GENERATION_ATTRIBUTE, session.credentialGeneration())
                .requestAttr(TrustedActor.AUTH_SESSION_ATTRIBUTE, session.sessionId())
                .requestAttr(TrustedActor.AUTH_EXPIRY_ATTRIBUTE, session.expiresAtEpochMillis()).header("X-CSRF-Token", "token"))
            .andExpect(status().isAccepted());
        awaitTerminal(operationId);

        String secondAttempt = jdbc.queryForObject("select attempt_directory from import_operation where operation_id=?",
            String.class, UUID.fromString(operationId));
        assertNotEquals(firstAttempt, secondAttempt, "a leftover attempt is never cloned into twice");
        assertTrue(Files.isDirectory(Path.of(firstAttempt)), "the old attempt stays where it was");
        assertEquals("FAILED", operations.find(UUID.fromString(operationId)).orElseThrow().stage());
    }

    @Test
    void aRetryWithoutABodyReusesTheStoredSelection() throws Exception {
        var view = start("retry-no-body", repository, "no-such-branch", "保留的名字", "codex");
        String operationId = view.path("operationId").asString();
        awaitTerminal(operationId);
        String firstAttempt = jdbc.queryForObject(
            "select attempt_directory from import_operation where operation_id=?", String.class,
            UUID.fromString(operationId));

        mvc.perform(post("/api/import-operations/" + operationId + "/retry")
                .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, session.actorId())
                .requestAttr(TrustedActor.ADMIN_ATTRIBUTE, true)
                .requestAttr(TrustedActor.CREDENTIAL_GENERATION_ATTRIBUTE, session.credentialGeneration())
                .requestAttr(TrustedActor.AUTH_SESSION_ATTRIBUTE, session.sessionId())
                .requestAttr(TrustedActor.AUTH_EXPIRY_ATTRIBUTE, session.expiresAtEpochMillis()).header("X-CSRF-Token", "token"))
            .andExpect(status().isAccepted())
            .andExpect(jsonPath("$.requestedName").value("保留的名字"))
            .andExpect(jsonPath("$.requestedProviderId").value("codex"));

        var settled = awaitTerminal(operationId);
        assertEquals("FAILED", settled.stage(), "the branch is still missing; the retry only re-cloned");
        assertNotEquals(firstAttempt, settled.attemptDirectory(), "a leftover attempt is never reused");
        assertEquals("保留的名字", settled.requestedName(), "the stored selection is the retry's selection");
    }

    /**
     * DG03: a retry of {@code REGISTRATION_FAILED} used to answer {@code FAILED} while the worker was
     * already finishing the registration. The console stops polling on a failure, so the eventual success
     * was never read. A PostgreSQL advisory lock holds the worker inside its insert, which makes the
     * order — durable in-progress state first, worker second, HTTP answer in between — observable.
     */
    @Test
    void registrationRetryReturnsPendingBeforeWorkerRuns() throws Exception {
        UUID operationId = UUID.randomUUID(), projectId = UUID.randomUUID();
        Path target = projects.resolve(projectId.toString());
        Path attempt = projects.resolve(".imports").resolve(operationId + "-1");
        Files.createDirectories(attempt);
        git("clone", "--", repository.toString(), attempt.toString());
        seedInsert(operationId, "registration-retry", projectId,
            repository.toUri().toASCIIString(), null, "登记重试", "codex",
            target.toString(), attempt.toString());
        seedAdvance(operationId, ImportOperationRepository.CLONING);
        seedAdvance(operationId, ImportOperationRepository.CLONED);
        seedFail(operationId, ProjectImportService.REGISTRATION_FAILED, "the rows were rejected");

        long lock = 7_000_000_000L + Math.abs(operationId.getLeastSignificantBits() % 1_000_000L);
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String function = "block_project_" + suffix;
        jdbc.execute("create function " + function + "() returns trigger language plpgsql as $$ begin"
            + " perform pg_advisory_xact_lock(" + lock + "); return new; end $$");
        jdbc.execute("create trigger " + function + " before insert on project for each row"
            + " execute function " + function + "()");

        try (var barrier = source.getConnection()) {
            barrier.setAutoCommit(true);
            try (var statement = barrier.createStatement()) {
                statement.execute("select pg_advisory_lock(" + lock + ")");
            }

            var answer = mvc.perform(post("/api/import-operations/" + operationId + "/retry")
                    .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, session.actorId())
                .requestAttr(TrustedActor.ADMIN_ATTRIBUTE, true)
                .requestAttr(TrustedActor.CREDENTIAL_GENERATION_ATTRIBUTE, session.credentialGeneration())
                .requestAttr(TrustedActor.AUTH_SESSION_ATTRIBUTE, session.sessionId())
                .requestAttr(TrustedActor.AUTH_EXPIRY_ATTRIBUTE, session.expiresAtEpochMillis()).header("X-CSRF-Token", "token"))
                .andExpect(status().isAccepted())
                .andReturn();
            var body = JSON.readTree(answer.getResponse().getContentAsString());

            assertNotEquals("FAILED", body.path("stage").asString(),
                "a retry is not answered with the failure it is repairing: " + body);
            assertEquals("CLONED", body.path("stage").asString(),
                "the worker may not have run yet, but the clone is in place and the registration is pending");
            assertEquals(0, count("select count(*) from project"), "the worker is still blocked");

            try (var statement = barrier.createStatement()) {
                statement.execute("select pg_advisory_unlock(" + lock + ")");
            }
        } finally {
            jdbc.execute("drop trigger if exists " + function + " on project");
            jdbc.execute("drop function if exists " + function + "()");
        }

        var settled = awaitTerminal(operationId.toString());
        assertEquals("REGISTERED", settled.stage(), String.valueOf(settled));
        assertEquals(1, count("select count(*) from project"));
    }

    @Test
    void aMissingSelectionIsCorrectedOnceThroughTheRetryBody() throws Exception {
        UUID operationId = UUID.randomUUID(), projectId = UUID.randomUUID();
        Path target = projects.resolve(projectId.toString());
        Path attempt = projects.resolve(".imports").resolve(operationId + "-legacy");
        Files.createDirectories(attempt);
        git("clone", "--", repository.toString(), attempt.toString());
        Files.writeString(attempt.resolve("legacy-clone-only.txt"), "the original clone\n");
        // Only this test uses a separate schema: the row exists at V45, then V46 adds clone facts.
        // No seedInsert/issue call can turn the historical input into a new accepted operation.
        try (var legacy = new LegacyMissingSelectionImportFixture(operationId, projectId, "legacy-selection",
                repository.toString(), null, target, attempt);
             var legacyImports = new ProjectImportService(legacy.jdbc(), legacy.source(), legacy.operations(),
                legacy.projects(), legacy.conversations(), registry, projects, "git",
                ImportAuthorityFixture.verifier(legacy.jdbc()))) {
            var legacySession = legacy.session();
            var legacyMvc = MockMvcBuilders.standaloneSetup(new ImportOperationController(legacyImports))
                .setControllerAdvice(new ContractErrorAdvice())
                .setMessageConverters(new JacksonJsonHttpMessageConverter(JsonMapper.builder().build()))
                .build();
            var upgraded = legacy.operations().find(operationId).orElseThrow();
            assertEquals(operationId, upgraded.operationId());
            assertEquals(projectId, upgraded.projectId());
            assertEquals(attempt.toString(), upgraded.attemptDirectory());
            assertEquals("CLONED", upgraded.stage());
            assertNull(upgraded.requestedProviderId());
            assertTrue(upgraded.hasCloneFact());
            assertEquals(attempt.toString(), upgraded.cloneCompletedAttempt());
            assertEquals(0, legacy.delegationCount(), "the upgraded old row has never been authorized");
            assertEquals(0, legacyImports.recover().registered());
            assertEquals(ProjectImportService.MISSING_IMPORT_SELECTION,
                legacy.operations().find(operationId).orElseThrow().failureCode());
            assertEquals(0, legacy.delegationCount(), "startup cannot issue the first delegation");

            legacyMvc.perform(post("/api/import-operations/" + operationId + "/retry")
                    .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, legacySession.actorId())
                    .requestAttr(TrustedActor.ADMIN_ATTRIBUTE, true)
                    .requestAttr(TrustedActor.CREDENTIAL_GENERATION_ATTRIBUTE, legacySession.credentialGeneration())
                    .requestAttr(TrustedActor.AUTH_SESSION_ATTRIBUTE, legacySession.sessionId())
                    .requestAttr(TrustedActor.AUTH_EXPIRY_ATTRIBUTE, legacySession.expiresAtEpochMillis())
                    .header("X-CSRF-Token", "token")
                    .contentType("application/json").content("{\"providerId\":\"codex\",\"name\":\"补选的名字\"}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.requestedProviderId").value("codex"))
                .andExpect(jsonPath("$.requestedName").value("补选的名字"));

            var stored = legacy.awaitTerminal();
            assertEquals("REGISTERED", stored.stage());
            assertEquals(operationId, stored.operationId());
            assertEquals(projectId, stored.projectId(), "the correction keeps the original project identity");
            assertEquals(attempt.toString(), stored.attemptDirectory(), "registration reserves no new clone attempt");
            assertEquals(upgraded.cloneCompletedAt(), stored.cloneCompletedAt());
            assertEquals(upgraded.cloneCompletedAttempt(), stored.cloneCompletedAttempt());
            assertEquals("补选的名字", legacy.projects().find(projectId).orElseThrow().name());
            assertEquals(1, legacy.jdbc().queryForObject("select count(*) from project", Integer.class));
            assertEquals(1, legacy.delegationCount(), "retry is the first real request authorization");
            assertEquals("the original clone\n", Files.readString(target.resolve("legacy-clone-only.txt")));
            assertFalse(Files.exists(attempt), "the old clone was moved, not cloned again");

            legacyMvc.perform(post("/api/import-operations/" + operationId + "/retry")
                    .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, legacySession.actorId())
                    .requestAttr(TrustedActor.ADMIN_ATTRIBUTE, true)
                    .requestAttr(TrustedActor.CREDENTIAL_GENERATION_ATTRIBUTE, legacySession.credentialGeneration())
                    .requestAttr(TrustedActor.AUTH_SESSION_ATTRIBUTE, legacySession.sessionId())
                    .requestAttr(TrustedActor.AUTH_EXPIRY_ATTRIBUTE, legacySession.expiresAtEpochMillis())
                    .header("X-CSRF-Token", "token")
                    .contentType("application/json").content("{\"providerId\":\"codebuddy\",\"name\":\"再改\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STATE_CONFLICT"));
            assertEquals(1, legacy.delegationCount());
        }
    }

    @Test
    void aRegisteredImportCannotBeRetried() throws Exception {
        var view = start("registered-retry", repository, null, null, "codex");
        String operationId = view.path("operationId").asString();
        awaitTerminal(operationId);

        mvc.perform(post("/api/import-operations/" + operationId + "/retry")
                .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, session.actorId())
                .requestAttr(TrustedActor.ADMIN_ATTRIBUTE, true)
                .requestAttr(TrustedActor.CREDENTIAL_GENERATION_ATTRIBUTE, session.credentialGeneration())
                .requestAttr(TrustedActor.AUTH_SESSION_ATTRIBUTE, session.sessionId())
                .requestAttr(TrustedActor.AUTH_EXPIRY_ATTRIBUTE, session.expiresAtEpochMillis()).header("X-CSRF-Token", "token"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("STATE_CONFLICT"));
    }

    @Test
    void theSameStartKeyWithADifferentRequestIsAConflict() throws Exception {
        start("conflict", repository, null, "第一个名字", "codex");

        mvc.perform(post("/api/projects").requestAttr(TrustedActor.ACTOR_ATTRIBUTE, session.actorId())
                .requestAttr(TrustedActor.ADMIN_ATTRIBUTE, true)
                .requestAttr(TrustedActor.CREDENTIAL_GENERATION_ATTRIBUTE, session.credentialGeneration())
                .requestAttr(TrustedActor.AUTH_SESSION_ATTRIBUTE, session.sessionId())
                .requestAttr(TrustedActor.AUTH_EXPIRY_ATTRIBUTE, session.expiresAtEpochMillis())
                .header("X-CSRF-Token", "token").header("Idempotency-Key", "conflict")
                .contentType("application/json").content(body(repository, "另一个名字", "codex")))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("STATE_CONFLICT"));
        mvc.perform(post("/api/projects").requestAttr(TrustedActor.ACTOR_ATTRIBUTE, session.actorId())
                .requestAttr(TrustedActor.ADMIN_ATTRIBUTE, true)
                .requestAttr(TrustedActor.CREDENTIAL_GENERATION_ATTRIBUTE, session.credentialGeneration())
                .requestAttr(TrustedActor.AUTH_SESSION_ATTRIBUTE, session.sessionId())
                .requestAttr(TrustedActor.AUTH_EXPIRY_ATTRIBUTE, session.expiresAtEpochMillis())
                .header("X-CSRF-Token", "token").header("Idempotency-Key", "conflict")
                .contentType("application/json").content(body(repository, "第一个名字", "codebuddy")))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("STATE_CONFLICT"));
        assertEquals(1, count("select count(*) from import_operation"));
    }

    @Test
    void aCloneThatFinishedWithoutRegistrationIsRegisteredOnRecoveryAndNotClonedAgain() throws Exception {
        var started = start("recover", repository, "no-such-branch", null, "codex");
        String operationId = started.path("operationId").asString();
        // The failed branch still recorded the provider; the clone itself is planted below.
        awaitTerminal(operationId);
        UUID operation = UUID.fromString(operationId);
        var seeded = operations.find(operation).orElseThrow();
        Path attempt = projects.resolve(".imports").resolve(operation + "-recovered");
        Files.createDirectories(attempt);
        git("clone", "--", repository.toString(), attempt.toString());
        // Not a raw state edit: V46 only accepts a next-revision transition, and a CLONED row must carry
        // the clone-complete fact. This is the same two scoped steps the product takes -- the request
        // re-issues for the reserved attempt, then the background transition records the completed clone.
        seedResume(operation, attempt.toString());
        seedAdvance(operation, ImportOperationRepository.CLONED);

        var report = imports.recover();

        assertEquals(1, report.registered());
        Path target = Path.of(seeded.targetDirectory());
        assertTrue(Files.isRegularFile(target.resolve("README.md")));
        assertEquals("REGISTERED", operations.find(operation).orElseThrow().stage());
        assertEquals(1, count("select count(*) from project where project_id=?", seeded.projectId()));
    }

    /**
     * P04 removes the implicit "first registered provider" fallback. A restart therefore cannot finish a
     * CLONED operation whose selection lived only in memory; it must say so instead of registering the
     * clone on a provider the user never chose. D02 turns this into a field-backed recovery.
     */
    @Test
    void recoveryWithoutARecordedProviderFailsVisiblyInsteadOfChoosingOne() throws Exception {
        UUID operationId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        Path target = projects.resolve(projectId.toString());
        Path attempt = projects.resolve(".imports").resolve(operationId + "-seed");
        Files.createDirectories(attempt);
        git("clone", "--", repository.toString(), attempt.toString());
        seedInsert(operationId, "restart", projectId, repository.toString(), null, null, null,
            target.toString(), attempt.toString());
        seedAdvance(operationId, ImportOperationRepository.CLONING);
        seedAdvance(operationId, ImportOperationRepository.CLONED);

        imports.close(); // a restart: the in-memory selection is gone
        imports = new ProjectImportService(jdbc, source, operations, projectRepository, conversations, registry,
            projects, "git", ImportAuthorityFixture.verifier(jdbc));

        var report = imports.recover();

        assertEquals(0, report.registered());
        var stored = operations.find(operationId).orElseThrow();
        assertEquals("FAILED", stored.stage());
        assertEquals(ProjectImportService.MISSING_IMPORT_SELECTION, stored.failureCode());
        assertEquals(0, count("select count(*) from project"));
        assertTrue(Files.isDirectory(attempt), "the finished clone is kept for the later correction");
    }

    @Test
    void anUnknownCloneStateIsReportedInsteadOfBeingRetriedOnItsOwn() throws Exception {
        UUID operationId = UUID.randomUUID();
        Path attempt = projects.resolve(".imports").resolve(operationId + "-seed");
        Files.createDirectories(attempt);
        git("init", attempt.toString()); // a .git exists, which is exactly what must not count as proof
        seedInsert(operationId, "interrupted", UUID.randomUUID(), repository.toString(), null, null, null,
            projects.resolve(UUID.randomUUID().toString()).toString(), attempt.toString());
        seedAdvance(operationId, ImportOperationRepository.CLONING);

        var report = imports.recover();

        assertEquals(1, report.interrupted());
        var stored = operations.find(operationId).orElseThrow();
        assertEquals("FAILED", stored.stage());
        assertEquals("IMPORT_INTERRUPTED", stored.failureCode());
        assertEquals(0, count("select count(*) from project"));
    }

    @Test
    void aTargetThatAlreadyExistsIsNeverOverwritten() throws Exception {
        UUID operationId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        Path target = projects.resolve(projectId.toString());
        Files.createDirectories(target);
        Files.writeString(target.resolve("keep-me.txt"), "existing\n");
        Path attempt = projects.resolve(".imports").resolve(operationId + "-seed");
        Files.createDirectories(attempt);
        git("clone", "--", repository.toString(), attempt.toString());
        seedInsert(operationId, "target", projectId, repository.toString(), null, null, null,
            target.toString(), attempt.toString());
        seedAdvance(operationId, ImportOperationRepository.CLONING);
        seedAdvance(operationId, ImportOperationRepository.CLONED);

        var report = imports.recover();

        assertEquals(0, report.registered());
        assertEquals("existing\n", Files.readString(target.resolve("keep-me.txt")));
        var stored = operations.find(operationId).orElseThrow();
        assertEquals("FAILED", stored.stage());
        assertEquals("TARGET_EXISTS", stored.failureCode());
        assertEquals(0, count("select count(*) from project"));
    }

    @Test
    void pollingAndRetryingAnUnknownOperationIsNotFound() throws Exception {
        UUID unknown = UUID.randomUUID();
        mvc.perform(get("/api/import-operations/" + unknown).requestAttr(TrustedActor.ACTOR_ATTRIBUTE, session.actorId())
                .requestAttr(TrustedActor.ADMIN_ATTRIBUTE, true)
                .requestAttr(TrustedActor.CREDENTIAL_GENERATION_ATTRIBUTE, session.credentialGeneration())
                .requestAttr(TrustedActor.AUTH_SESSION_ATTRIBUTE, session.sessionId())
                .requestAttr(TrustedActor.AUTH_EXPIRY_ATTRIBUTE, session.expiresAtEpochMillis()))
            .andExpect(status().isNotFound());
        mvc.perform(post("/api/import-operations/" + unknown + "/retry")
                .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, session.actorId())
                .requestAttr(TrustedActor.ADMIN_ATTRIBUTE, true)
                .requestAttr(TrustedActor.CREDENTIAL_GENERATION_ATTRIBUTE, session.credentialGeneration())
                .requestAttr(TrustedActor.AUTH_SESSION_ATTRIBUTE, session.sessionId())
                .requestAttr(TrustedActor.AUTH_EXPIRY_ATTRIBUTE, session.expiresAtEpochMillis()).header("X-CSRF-Token", "token"))
            .andExpect(status().isNotFound());
    }

    @Test
    void anUnshapedSourceUrlIsRejectedBeforeAnythingIsCreated() throws Exception {
        mvc.perform(post("/api/projects").requestAttr(TrustedActor.ACTOR_ATTRIBUTE, session.actorId())
                .requestAttr(TrustedActor.ADMIN_ATTRIBUTE, true)
                .requestAttr(TrustedActor.CREDENTIAL_GENERATION_ATTRIBUTE, session.credentialGeneration())
                .requestAttr(TrustedActor.AUTH_SESSION_ATTRIBUTE, session.sessionId())
                .requestAttr(TrustedActor.AUTH_EXPIRY_ATTRIBUTE, session.expiresAtEpochMillis())
                .header("X-CSRF-Token", "token").header("Idempotency-Key", "shaped")
                .contentType("application/json").content("{\"url\":\"not-a-url\",\"providerId\":\"codex\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        assertEquals(0, count("select count(*) from import_operation"));
    }

    /** The first registry entry is a diagnostic order, not a choice the server may make for the user. */
    @Test
    void missingProviderDoesNotPickFirstRegistryEntry() throws Exception {
        mvc.perform(post("/api/projects").requestAttr(TrustedActor.ACTOR_ATTRIBUTE, session.actorId())
                .requestAttr(TrustedActor.ADMIN_ATTRIBUTE, true)
                .requestAttr(TrustedActor.CREDENTIAL_GENERATION_ATTRIBUTE, session.credentialGeneration())
                .requestAttr(TrustedActor.AUTH_SESSION_ATTRIBUTE, session.sessionId())
                .requestAttr(TrustedActor.AUTH_EXPIRY_ATTRIBUTE, session.expiresAtEpochMillis())
                .header("X-CSRF-Token", "token").header("Idempotency-Key", "no-provider")
                .contentType("application/json").content("{\"url\":\"file:///"
                    + repository.toString().replace('\\', '/') + "\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        assertEquals(0, count("select count(*) from import_operation"));
    }

    @Test
    void unknownProviderRejected() throws Exception {
        mvc.perform(post("/api/projects").requestAttr(TrustedActor.ACTOR_ATTRIBUTE, session.actorId())
                .requestAttr(TrustedActor.ADMIN_ATTRIBUTE, true)
                .requestAttr(TrustedActor.CREDENTIAL_GENERATION_ATTRIBUTE, session.credentialGeneration())
                .requestAttr(TrustedActor.AUTH_SESSION_ATTRIBUTE, session.sessionId())
                .requestAttr(TrustedActor.AUTH_EXPIRY_ATTRIBUTE, session.expiresAtEpochMillis())
                .header("X-CSRF-Token", "token").header("Idempotency-Key", "unknown-provider")
                .contentType("application/json").content("{\"url\":\"file:///"
                    + repository.toString().replace('\\', '/') + "\",\"providerId\":\"ghost\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        assertEquals(0, count("select count(*) from import_operation"));
    }

    /** git's own words decide the code the user sees; this is the only part a local source cannot reach. */
    @Test
    void gitFailuresAreClassifiedByWhatTheUserWouldHaveToChange() {
        assertEquals("AUTH_REQUIRED", ProjectImportService.classify(
            "fatal: could not read Username for 'https://example.invalid': terminal prompts disabled"));
        assertEquals("AUTH_REQUIRED", ProjectImportService.classify(
            "git@example.invalid: Permission denied (publickey)."));
        assertEquals("REPOSITORY_NOT_FOUND", ProjectImportService.classify(
            "fatal: 'nope' does not appear to be a git repository"));
        assertEquals("NETWORK", ProjectImportService.classify(
            "fatal: unable to access 'https://example.invalid/x.git/': Could not resolve host: example.invalid"));
        assertEquals("NETWORK", ProjectImportService.classify("ssh: connect to host example.invalid port 22: Connection timed out"));
        assertEquals("CLONE_FAILED", ProjectImportService.classify("fatal: something nobody predicted"));
    }

    private tools.jackson.databind.JsonNode start(String key, Path source, String branch, String name,
                                                  String providerId) throws Exception {
        var body = new java.util.LinkedHashMap<String, Object>();
        body.put("url", source.toUri().toASCIIString());
        if (branch != null) body.put("branch", branch);
        if (name != null) body.put("name", name);
        if (providerId != null) body.put("providerId", providerId);
        var accepted = mvc.perform(post("/api/projects").requestAttr(TrustedActor.ACTOR_ATTRIBUTE, session.actorId())
                .requestAttr(TrustedActor.ADMIN_ATTRIBUTE, true)
                .requestAttr(TrustedActor.CREDENTIAL_GENERATION_ATTRIBUTE, session.credentialGeneration())
                .requestAttr(TrustedActor.AUTH_SESSION_ATTRIBUTE, session.sessionId())
                .requestAttr(TrustedActor.AUTH_EXPIRY_ATTRIBUTE, session.expiresAtEpochMillis())
                .header("X-CSRF-Token", "token").header("Idempotency-Key", key)
                .contentType("application/json").content(JSON.writeValueAsString(body)))
            .andExpect(status().isAccepted())
            .andReturn();
        return JSON.readTree(accepted.getResponse().getContentAsString());
    }

    private static String body(Path source, String name, String providerId) throws Exception {
        var body = new java.util.LinkedHashMap<String, Object>();
        body.put("url", source.toUri().toASCIIString());
        body.put("name", name);
        body.put("providerId", providerId);
        return JSON.writeValueAsString(body);
    }

    /** Polls the stored row until the worker settled it; the clone runs on the service's own executor. */
    private ImportOperationRepository.ImportOperation awaitTerminal(String operationId) throws Exception {
        long deadline = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < deadline) {
            var stored = operations.find(UUID.fromString(operationId)).orElseThrow();
            if (ImportOperationRepository.REGISTERED.equals(stored.stage())
                || ImportOperationRepository.FAILED.equals(stored.stage())) return stored;
            Thread.sleep(50);
        }
        fail("the import did not settle within 60 s");
        return null;
    }

    private static void git(String... arguments) throws Exception {
        var command = new ArrayList<String>();
        command.add("git");
        command.addAll(List.of(arguments));
        var process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(process.waitFor(60, java.util.concurrent.TimeUnit.SECONDS), "git timed out: " + command);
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

    static String required(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank())
            throw new IllegalStateException("Required integration configuration missing: " + key);
        return value;
    }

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

    /** The request-shaped half of a retry: issue for the reserved attempt, then resume that exact row. */
    private void seedResume(UUID operationId, String attempt) {
        new org.springframework.transaction.support.TransactionTemplate(
            new org.springframework.jdbc.datasource.DataSourceTransactionManager(source)).executeWithoutResult(status -> {
            var current = dev.agentsmaster.persistence.workflow.authority.CurrentTransactionConnection.capture(source);
            var snapshot = operations.find(operationId).orElseThrow();
            var scope = operations.beginRequest(current, snapshot.projectId(),
                ImportAuthorityFixture.verifier(jdbc), session);
            var locked = operations.lock(scope, operationId);
            var reissued = operations.issueOrReplaceRegistrationDelegation(scope, locked);
            operations.resume(scope, reissued, attempt);
        });
    }}
