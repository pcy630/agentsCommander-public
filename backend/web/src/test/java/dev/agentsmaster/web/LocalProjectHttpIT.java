package dev.agentsmaster.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.spy;

import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.runtime.provider.ProviderDescriptor;
import dev.agentsmaster.runtime.provider.ProviderRegistry;
import dev.agentsmaster.web.api.LocalProjectController;
import dev.agentsmaster.web.api.ProjectDirectoryService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The local-project form (defect 4) against a real filesystem and PostgreSQL.
 *
 * <p>The form sends one folder name; the deployment owns the root. The cases below are the whole
 * contract: inspection writes nothing, a missing folder becomes a directory and a project, an existing
 * unregistered folder is not adopted without confirmation, an already registered folder answers the same
 * project, and nothing a client can type reaches outside the root. The directory is a real temp tree
 * because the point of this feature is what happens on disk, which a mocked filesystem would not show.
 */
class LocalProjectHttpIT {

    private static final String CSRF = "local-project-it-token";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final List<Path> temporary = new ArrayList<>();

    private JdbcTemplate admin;
    private JdbcTemplate jdbc;
    private String schema;

    private MockMvc mvc;
    private Path root;

    private void database() {
        String url = required("AGENTSMASTER_TEST_JDBC_URL");
        String user = required("AGENTSMASTER_TEST_JDBC_USER");
        String password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        schema = "local_project_" + UUID.randomUUID().toString().replace("-", "");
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
        root = Path.of("target", "local-project-it", UUID.randomUUID().toString()).toAbsolutePath().normalize();
        Files.createDirectories(root);
        temporary.add(root);

        var projects = new ProjectRepository(jdbc);
        var providers = new ProviderRegistry(List.of(new StubProvider("codex")));
        mvc = MockMvcBuilders.standaloneSetup(
                new LocalProjectController(new ProjectDirectoryService(root.toString()), projects, providers))
            .setControllerAdvice(new ContractErrorAdvice())
            .setMessageConverters(new JacksonJsonHttpMessageConverter(JsonMapper.builder().build()))
            .build();
    }

    @Test
    void inspectionOfAMissingFolderCreatesNothing() throws Exception {
        JsonNode answer = json(inspect("brand-new"), 200);

        assertEquals("MISSING", answer.path("state").asString());
        assertEquals("brand-new", answer.path("folderName").asString());
        assertTrue(answer.path("canonicalDirectory").isNull(), "the folder has no physical path yet");
        assertTrue(answer.path("projectId").isNull());
        assertFalse(Files.exists(root.resolve("brand-new")), "inspection must not create the folder");
        assertEquals(0, count("select count(*) from project"));
    }

    @Test
    void creatingAMissingFolderMakesTheDirectoryAndTheProject() throws Exception {
        assertEquals("MISSING", json(inspect("新项目 一"), 200).path("state").asString());

        JsonNode created = json(create("新项目 一", null, "codex", null), 201);

        Path folder = root.resolve("新项目 一");
        assertTrue(Files.isDirectory(folder), "the folder the form named now exists");
        assertNotNull(created.path("projectId").asString());
        assertEquals("新项目 一", created.path("name").asString(), "the folder name is the default project name");
        assertEquals(folder.toRealPath().toString(), created.path("canonicalDirectory").asString());
        assertEquals(1, count("select count(*) from project"));
        assertEquals(folder.toRealPath().toString(),
            jdbc.queryForObject("select canonical_directory from project", String.class));
        assertEquals("REGISTERED", json(inspect("新项目 一"), 200).path("state").asString());
    }

    @Test
    void anExistingFolderIsNotAdoptedWithoutConfirmation() throws Exception {
        Path folder = Files.createDirectories(root.resolve("existing"));
        Path sentinel = Files.writeString(folder.resolve("notes.txt"), "keep me");

        JsonNode refused = json(create("existing", null, "codex", null), 409);

        assertEquals("DIRECTORY_CONFIRMATION_REQUIRED", refused.path("code").asString());
        assertEquals(0, count("select count(*) from project"), "nothing may be written before the user confirms");
        assertTrue(Files.exists(sentinel), "the existing folder is untouched");
        assertEquals("keep me", Files.readString(sentinel));
    }

    @Test
    void aFolderAppearingDuringFinalCreateStillRequiresConfirmation() throws Exception {
        injectFolderAppearingDuringInspection("appeared", false);

        JsonNode refused = json(create("appeared", null, "codex", false), 409);

        assertEquals("DIRECTORY_CONFIRMATION_REQUIRED", refused.path("code").asString());
        assertEquals(0, count("select count(*) from project"));
        assertEquals("another creator", Files.readString(root.resolve("appeared/owner.txt")));
    }

    @Test
    void aProjectRegisteredDuringFinalCreateIsOpened() throws Exception {
        injectFolderAppearingDuringInspection("registered-race", true);

        JsonNode opened = json(create("registered-race", null, "codex", false), 200);

        assertEquals("racing project", opened.path("name").asString());
        assertEquals(1, count("select count(*) from project"));
    }

    private void injectFolderAppearingDuringInspection(String name, boolean register) throws Exception {
        var directories = spy(new ProjectDirectoryService(root.toString()));
        var projects = new ProjectRepository(jdbc);
        doAnswer(invocation -> {
            var missing = (ProjectDirectoryService.LocalFolder) invocation.callRealMethod();
            Path appeared = Files.createDirectory(root.resolve(name));
            Files.writeString(appeared.resolve("owner.txt"), "another creator");
            if (register) projects.insert(UUID.randomUUID(), "racing project", appeared.toRealPath().toString(),
                null, "codex", null);
            return missing;
        }).when(directories).inspectLocal(name);
        mvc = MockMvcBuilders.standaloneSetup(new LocalProjectController(directories, projects,
                new ProviderRegistry(List.of(new StubProvider("codex")))))
            .setControllerAdvice(new ContractErrorAdvice())
            .setMessageConverters(new JacksonJsonHttpMessageConverter(JsonMapper.builder().build()))
            .build();
    }

    @Test
    void confirmingAnExistingFolderAdoptsItWithoutTouchingItsContent() throws Exception {
        Path folder = Files.createDirectories(root.resolve("existing"));
        Path sentinel = Files.writeString(folder.resolve("notes.txt"), "keep me");

        JsonNode created = json(create("existing", "采用的 项目", "codex", true), 201);

        assertEquals("采用的 项目", created.path("name").asString());
        assertEquals(folder.toRealPath().toString(), created.path("canonicalDirectory").asString());
        assertEquals(1, count("select count(*) from project"));
        assertEquals("keep me", Files.readString(sentinel), "adoption must not rewrite the folder's content");
    }

    @Test
    void aRegisteredFolderAnswersTheSameProjectWithoutAProvider() throws Exception {
        String firstId = json(create("registered", null, "codex", null), 201).path("projectId").asString();

        JsonNode inspected = json(inspect("registered"), 200);
        assertEquals("REGISTERED", inspected.path("state").asString());
        assertEquals(firstId, inspected.path("projectId").asString());

        JsonNode opened = json(create("registered", null, null, null), 200);

        assertEquals(firstId, opened.path("projectId").asString(), "the project already claiming the folder is opened");
        assertEquals(1, count("select count(*) from project"));
    }

    @Test
    void namesThatAreNotOneFolderSegmentAreRefusedAndCreateNothing() throws Exception {
        List<String> refused = List.of("/absolute/path", "../escape", "a/b", "a\\b", "..", ".", "bad\0name");
        for (String name : refused) {
            JsonNode answer = json(create(name, null, "codex", null), 400);
            assertEquals("DIRECTORY_NAME_INVALID", answer.path("code").asString(), name);
        }
        assertEquals("DIRECTORY_NAME_INVALID", json(inspect("../escape"), 400).path("code").asString());
        assertEquals(0, count("select count(*) from project"));
        assertTrue(contents(root).isEmpty(), "a refused name must not leave a directory behind");
    }

    @Test
    void aRegularFileWithTheFolderNameIsNotADirectory() throws Exception {
        Path file = Files.writeString(root.resolve("notes"), "x");

        JsonNode answer = json(create("notes", null, "codex", null), 400);

        assertEquals("DIRECTORY_NOT_A_DIRECTORY", answer.path("code").asString());
        assertEquals(0, count("select count(*) from project"));
        assertEquals("x", Files.readString(file));
    }

    @Test
    void anInvalidProviderIsRefusedBeforeTheFolderIsCreated() throws Exception {
        JsonNode answer = json(create("fresh", null, "not-installed", null), 400);

        assertEquals("INVALID_REQUEST", answer.path("code").asString());
        assertFalse(Files.exists(root.resolve("fresh")), "an invalid form must not leave an empty folder");
        assertEquals(0, count("select count(*) from project"));
    }

    @Test
    void twoConcurrentCreationsOfOneFolderMakeOneProject() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CyclicBarrier start = new CyclicBarrier(2);
            Callable<MvcResult> attempt = () -> {
                start.await();
                // acceptExisting=true so both requests exercise the unique-index race instead of the
                // confirmation rule, which is about a folder that was already there when the request began.
                return create("race", null, "codex", true);
            };
            Future<MvcResult> first = pool.submit(attempt);
            Future<MvcResult> second = pool.submit(attempt);

            MvcResult a = first.get();
            MvcResult b = second.get();

            List<Integer> statuses = List.of(a.getResponse().getStatus(), b.getResponse().getStatus()).stream()
                .sorted().toList();
            assertEquals(List.of(200, 201), statuses, "one request creates the project and the other opens it");
            assertEquals(body(a).path("projectId").asString(), body(b).path("projectId").asString());
            assertEquals(1, count("select count(*) from project"));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void aLinkThatLeavesTheConfiguredRootIsRefused() throws Exception {
        Path outside = Files.createDirectories(root.getParent().resolve("outside-" + UUID.randomUUID()));
        temporary.add(outside);
        Assumptions.assumeTrue(DirectoryAlias.create(outside, root.resolve("escape")).isPresent(),
            "this host refused to create a junction/symlink; the escaping-link fixture does not exist");

        JsonNode inspected = json(inspect("escape"), 400);
        assertEquals("DIRECTORY_OUTSIDE_ROOT", inspected.path("code").asString());

        JsonNode refused = json(create("escape", null, "codex", null), 400);
        assertEquals("DIRECTORY_OUTSIDE_ROOT", refused.path("code").asString());
        assertEquals(0, count("select count(*) from project"));
    }

    private MvcResult inspect(String folderName) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("folderName", folderName);
        return postJson("/api/projects/local/inspect", body);
    }

    private MvcResult create(String folderName, String name, String providerId, Boolean acceptExisting)
            throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("folderName", folderName);
        if (name != null) body.put("name", name);
        if (providerId != null) body.put("providerId", providerId);
        if (acceptExisting != null) body.put("acceptExisting", acceptExisting);
        return postJson("/api/projects/local", body);
    }

    private MvcResult postJson(String path, Map<String, Object> body) throws Exception {
        return mvc.perform(post(path).header("X-CSRF-Token", CSRF)
                .contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(body)))
            .andReturn();
    }

    private static JsonNode json(MvcResult result, int expectedStatus) throws Exception {
        String content = result.getResponse().getContentAsString();
        assertEquals(expectedStatus, result.getResponse().getStatus(), "unexpected status; body=" + content);
        return JSON.readTree(content);
    }

    private static JsonNode body(MvcResult result) throws Exception {
        return JSON.readTree(result.getResponse().getContentAsString());
    }

    private int count(String sql, Object... arguments) {
        Integer total = jdbc.queryForObject(sql, Integer.class, arguments);
        return total == null ? 0 : total;
    }

    private static List<Path> contents(Path directory) throws Exception {
        try (var paths = Files.list(directory)) {
            return paths.toList();
        }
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

    /** Only the descriptor is read here: creating a project by folder name never starts a provider. */
    private record StubProvider(String providerId) implements dev.agentsmaster.runtime.provider.Provider {
        @Override public ProviderDescriptor descriptor() {
            return new ProviderDescriptor(providerId, providerId, "test", "true", List.of("on-request"), dev.agentsmaster.adapter_api.ExecutionPolicyMappings.CODEX_TEMPLATE, java.util.Map.of(), null);
        }
        @Override public dev.agentsmaster.runtime.process.LaunchSpec launchSpec(
                dev.agentsmaster.runtime.provider.LaunchRequest request) {
            throw new UnsupportedOperationException("creating a project never launches");
        }
        @Override public dev.agentsmaster.adapter_api.driver.AgentDriver createDriver(
                dev.agentsmaster.runtime.RuntimeIo io, dev.agentsmaster.adapter_api.driver.AgentSignalSink sink) {
            throw new UnsupportedOperationException("creating a project never launches");
        }
    }
}
