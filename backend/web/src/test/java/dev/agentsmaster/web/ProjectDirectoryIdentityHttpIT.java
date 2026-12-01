package dev.agentsmaster.web;

import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.ImportOperationRepository;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.runtime.provider.ProviderDescriptor;
import dev.agentsmaster.runtime.provider.ProviderRegistry;
import dev.agentsmaster.web.api.ProjectController;
import dev.agentsmaster.web.api.ProjectDeletionService;
import dev.agentsmaster.web.api.ProjectDirectoryService;
import dev.agentsmaster.web.imports.ProjectImportService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * DG05: a project's identity is the physical directory, not the path spelling that reaches it.
 *
 * <p>Registering a directory is idempotent on its physical identity. A symbolic link or a Windows
 * junction must not create another project for the same files, even though independent conversations
 * now execute concurrently. This suite asserts two spellings resolve to one project.
 *
 * <p>The alias is created by the platform, so a host that refuses to create one skips these tests; a
 * skipped alias test is not evidence that the defect is fixed.
 */
class ProjectDirectoryIdentityHttpIT {

    private JdbcTemplate admin;
    private JdbcTemplate jdbc;
    private String schema;
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final List<Path> temporary = new ArrayList<>();

    private MockMvc mvc;
    private UUID actor;
    private Path root;

    private void database() {
        String url = required("AGENTSMASTER_TEST_JDBC_URL");
        String user = required("AGENTSMASTER_TEST_JDBC_USER");
        String password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        schema = "dir_identity_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + schema);
        var source = new DriverManagerDataSource(
            url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema, user, password);
        jdbc = new JdbcTemplate(source);
        Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
    }

    @AfterEach
    void cleanup() throws Exception {
        if (schema != null) admin.execute("drop schema " + schema + " cascade");
        for (Path path : temporary) deleteTree(path);
    }

    @BeforeEach
    void fixture() throws Exception {
        database();
        actor = UUID.randomUUID();
        root = Path.of("target", "directory-identity-it", UUID.randomUUID().toString()).toAbsolutePath().normalize();
        Files.createDirectories(root);
        temporary.add(root);

        var projects = new ProjectRepository(jdbc);
        var providers = new ProviderRegistry(List.of(new StubProvider("codex")));
        // No projects directory: this suite only registers existing directories, it never imports.
        var imports = new ProjectImportService(jdbc, jdbc.getDataSource(), new ImportOperationRepository(jdbc),
            projects, new ConversationRepository(jdbc), providers, null, "git",
            new dev.agentsmaster.persistence.workflow.authority.JdbcSessionHostSessionAuthority(jdbc));
        var transactions = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
        mvc = MockMvcBuilders.standaloneSetup(new ProjectController(projects, imports, providers,
                ProjectDirectoryService.withoutRoot(), new ProjectDeletionService(jdbc, transactions,
                    new dev.agentsmaster.web.attachments.AttachmentStorage(""))))
            .setControllerAdvice(new ContractErrorAdvice())
            .setMessageConverters(new JacksonJsonHttpMessageConverter(JsonMapper.builder().build()))
            .build();
    }

    @Test
    void twoSpellingsOfOnePhysicalDirectoryAreOneProject() throws Exception {
        Path worktree = root.resolve("worktree");
        Files.createDirectories(worktree);
        Path alias = root.resolve("worktree-alias");
        Assumptions.assumeTrue(DirectoryAlias.create(worktree, alias).isPresent(),
            "this host refused to create a junction/symlink; the alias fixture does not exist, so the test is"
                + " skipped and does not count as a pass");
        assertTrue(Files.isSameFile(alias, worktree), "the fixture must be one physical directory under two names");

        String first = register(worktree, 201);
        String second = register(alias, 200);

        assertEquals(first, second, "the second spelling of the directory is the project that already exists");
        assertEquals(1, count("select count(*) from project"),
            "one physical directory has one project identity regardless of concurrent conversations");
        assertEquals(worktree.toRealPath().toString(),
            jdbc.queryForObject("select canonical_directory from project", String.class),
            "the stored identity is the physical path, not the spelling the request used");
    }

    @Test
    void theSameDirectoryReachedThroughAnAliasIsNotAListableSecondProject() throws Exception {
        Path worktree = root.resolve("worktree");
        Files.createDirectories(worktree);
        Path alias = root.resolve("worktree-alias");
        Assumptions.assumeTrue(DirectoryAlias.create(worktree, alias).isPresent(),
            "this host refused to create a junction/symlink; the alias fixture does not exist, so the test is"
                + " skipped and does not count as a pass");

        register(worktree, 201);
        register(alias, 200);

        mvc.perform(get("/api/projects").requestAttr("agentsmaster.actorId", actor))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].canonicalDirectory").value(worktree.toRealPath().toString()));
    }

    private String register(Path directory, int expectedStatus) throws Exception {
        var body = new LinkedHashMap<String, Object>();
        body.put("directory", directory.toString());
        body.put("providerId", "codex");
        var answer = mvc.perform(post("/api/projects/register").requestAttr("agentsmaster.actorId", actor)
                .header("X-CSRF-Token", "token").contentType("application/json")
                .content(JSON.writeValueAsString(body)))
            .andExpect(status().is(expectedStatus))
            .andReturn();
        String projectId = JSON.readTree(answer.getResponse().getContentAsString()).path("projectId").asString();
        assertNotNull(projectId, "a registration answers the project it resolved to");
        return projectId;
    }

    private int count(String sql, Object... arguments) {
        Integer total = jdbc.queryForObject(sql, Integer.class, arguments);
        return total == null ? 0 : total;
    }

    private static void deleteTree(Path root) throws Exception {
        if (!Files.exists(root)) return;
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                try { Files.deleteIfExists(path); } catch (java.io.IOException ignored) { }
            }
        }
    }

    private static String required(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank())
            throw new IllegalStateException("Required integration configuration missing: " + key);
        return value;
    }

    /** Only the descriptor is read here: registering a directory never starts a provider. */
    private record StubProvider(String providerId) implements dev.agentsmaster.runtime.provider.Provider {
        @Override public ProviderDescriptor descriptor() {
            return new ProviderDescriptor(providerId, providerId, "test", "true", List.of("on-request"), dev.agentsmaster.adapter_api.ExecutionPolicyMappings.CODEX_TEMPLATE, java.util.Map.of(), null);
        }
        @Override public dev.agentsmaster.runtime.process.LaunchSpec launchSpec(
                dev.agentsmaster.runtime.provider.LaunchRequest request) {
            throw new UnsupportedOperationException("registration never launches");
        }
        @Override public dev.agentsmaster.adapter_api.driver.AgentDriver createDriver(
                dev.agentsmaster.runtime.RuntimeIo io, dev.agentsmaster.adapter_api.driver.AgentSignalSink sink) {
            throw new UnsupportedOperationException("registration never launches");
        }
    }
}
