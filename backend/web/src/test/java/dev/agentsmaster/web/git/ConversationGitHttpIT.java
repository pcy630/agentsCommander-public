package dev.agentsmaster.web.git;

import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.web.ContractErrorAdvice;
import dev.agentsmaster.web.TrustedActor;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Wire proof for the changes surface: a conversation resolves to a real directory and git is read there.
 *
 * <p>The repository is created with real commits and real edits, because the parser's edge cases (a
 * partially staged file, a path that looks like an option) only exist in a real index. Nothing here
 * asserts on a job or an artifact: those must not be created at all.
 */
class ConversationGitHttpIT {

    private static final boolean WINDOWS =
        System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).startsWith("windows");

    static JdbcTemplate admin;
    static javax.sql.DataSource source;
    static String schema;
    static Path repository;

    JdbcTemplate jdbc;
    ProjectRepository projects;
    ConversationRepository conversations;
    MockMvc mvc;
    UUID actor;
    UUID conversationId;
    UUID projectId;

    @BeforeAll static void database() throws Exception {
        String url = required("AGENTSMASTER_TEST_JDBC_URL"), user = required("AGENTSMASTER_TEST_JDBC_USER"),
            password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        assertEquals("180006", admin.queryForObject("show server_version_num", String.class));
        schema = "t22git_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + schema);
        source = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema, user, password);
        Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
        repository = Files.createTempDirectory("t22-git-http");
        git(repository, "init", "-q");
        git(repository, "config", "user.email", "t@example.test");
        git(repository, "config", "user.name", "t");
        Files.writeString(repository.resolve("a.txt"), "one\n");
        Files.writeString(repository.resolve("[a].txt"), "bracket\n");
        git(repository, "add", "-A");
        git(repository, "commit", "-q", "-m", "first");
        Files.writeString(repository.resolve("a.txt"), "one\ntwo\n");
        Files.writeString(repository.resolve("[a].txt"), "bracket\nchanged\n");
        Files.writeString(repository.resolve("--weird.txt"), "odd name\n");
        Files.writeString(repository.resolve("新文件.txt"), "中文\n");
    }

    @AfterAll static void clean() throws IOException {
        if (schema != null) admin.execute("drop schema " + schema + " cascade");
        deleteQuietly(repository);
    }

    @BeforeEach void fixture() {
        jdbc = new JdbcTemplate(source);
        projects = new ProjectRepository(jdbc);
        conversations = new ConversationRepository(jdbc);
        jdbc.execute("delete from task_run");
        jdbc.execute("delete from conversation");
        jdbc.execute("delete from project");
        actor = UUID.randomUUID();
        projectId = UUID.randomUUID();
        conversationId = UUID.randomUUID();
        projects.insert(projectId, "demo", repository.toString(), "local", null, null);
        conversations.insert(conversationId, projectId, "codex", "demo", null);
        var builder = JsonMapper.builder().findAndAddModules();
        // A long TTL makes the status-cache invalidation observable: without it the entry would simply
        // expire during the test.
        var git = new ProjectGitService(new ConversationDirectories(conversations, projects),
            java.time.Duration.ofHours(1));
        mvc = MockMvcBuilders.standaloneSetup(new ConversationGitController(git, conversations))
            .setControllerAdvice(new ContractErrorAdvice())
            .setMessageConverters(new JacksonJsonHttpMessageConverter(builder.build())).build();
    }

    @Test void statusReadsTheRealWorkingDirectory() throws Exception {
        mvc.perform(get("/api/conversations/{id}/git/status", conversationId).requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.head").isString())
            .andExpect(jsonPath("$.revision").value(1))
            .andExpect(jsonPath("$.truncated").value(false))
            .andExpect(jsonPath("$.changes[?(@.path=='a.txt')].kind").value("MODIFIED"))
            .andExpect(jsonPath("$.changes[?(@.path=='[a].txt')].kind").value("MODIFIED"))
            .andExpect(jsonPath("$.changes[?(@.path=='--weird.txt')].kind").value("UNTRACKED"))
            .andExpect(jsonPath("$.changes[?(@.path=='新文件.txt')].kind").value("UNTRACKED"));
    }

    @Test void onePatchIsReadPerFileAndAnOptionShapedPathIsLiteral() throws Exception {
        mvc.perform(get("/api/conversations/{id}/git/diff", conversationId)
                .param("path", "a.txt").param("staged", "false").requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.path").value("a.txt"))
            .andExpect(jsonPath("$.staged").value(false))
            .andExpect(jsonPath("$.binary").value(false))
            .andExpect(jsonPath("$.truncated").value(false))
            .andExpect(jsonPath("$.text").value(containsString("+two")));
        mvc.perform(get("/api/conversations/{id}/git/diff", conversationId)
                .param("path", "--weird.txt").requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.text").value(containsString("+odd name")));
    }

    /** A file the index does not own is answered with an added-file patch, not an empty box. */
    @Test void untrackedFileIsAnAddedPatch() throws Exception {
        var before = gitOutput("status", "--porcelain=v1", "-z", "--untracked-files=all");

        mvc.perform(get("/api/conversations/{id}/git/diff", conversationId)
                .param("path", "新文件.txt").param("staged", "false")
                .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.path").value("新文件.txt"))
            .andExpect(jsonPath("$.staged").value(false))
            .andExpect(jsonPath("$.binary").value(false))
            .andExpect(jsonPath("$.truncated").value(false))
            .andExpect(jsonPath("$.text").value(containsString("new file mode 100644")))
            .andExpect(jsonPath("$.text").value(containsString("+中文")))
            .andExpect(jsonPath("$.text").value(not(containsString("a/a.txt"))));

        // Reading a patch must not stage, unstage or otherwise rewrite the repository.
        assertEquals(before, gitOutput("status", "--porcelain=v1", "-z", "--untracked-files=all"));
    }

    /** Untracked has no index side; the staged tab answers empty instead of inventing one. */
    @Test void untrackedFileHasNoStagedPatch() throws Exception {
        mvc.perform(get("/api/conversations/{id}/git/diff", conversationId)
                .param("path", "新文件.txt").param("staged", "true")
                .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.staged").value(true))
            .andExpect(jsonPath("$.text").value(""))
            .andExpect(jsonPath("$.binary").value(false));
    }

    /** Brackets are a glob in a default pathspec; the selected name must be the only patch returned. */
    @Test void literalBracketPathDoesNotReadItsSibling() throws Exception {
        mvc.perform(get("/api/conversations/{id}/git/diff", conversationId)
                .param("path", "[a].txt").requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.text").value(containsString("b/[a].txt")))
            .andExpect(jsonPath("$.text").value(containsString("+changed")))
            .andExpect(jsonPath("$.text").value(not(containsString("diff --git a/a.txt b/a.txt"))));
    }

    /**
     * A file removed after a status snapshot answers with no content, and the next status read is fresh
     * rather than the cached listing that still contains it.
     */
    @Test void fileRemovedAfterStatusIsTheCurrentFact() throws Exception {
        var name = "临时删除.txt";
        var file = repository.resolve(name);
        Files.writeString(file, "here\n", StandardCharsets.UTF_8);
        try {
            mvc.perform(get("/api/conversations/{id}/git/status", conversationId)
                    .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.changes[?(@.path=='" + name + "')].kind").value("UNTRACKED"));
            Files.delete(file);

            mvc.perform(get("/api/conversations/{id}/git/diff", conversationId)
                    .param("path", name).requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.text").value(""))
                .andExpect(jsonPath("$.binary").value(false))
                .andExpect(jsonPath("$.truncated").value(false));

            mvc.perform(get("/api/conversations/{id}/git/status", conversationId)
                    .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.changes[?(@.path=='" + name + "')]").isEmpty());
        } finally {
            Files.deleteIfExists(file);
        }
    }

    /**
     * LF and TAB are real file-name characters on Linux; the request parameter must carry them through the
     * wire without trimming or rejecting. Windows cannot create such names, so the case is declared
     * unsupported there.
     */
    @Test void controlCharacterNamesSurviveHttpEncodingOnLinux() throws Exception {
        assumeFalse(WINDOWS, "Windows cannot create LF/TAB file names");
        var names = java.util.List.of("http\tname.txt", "http\nname.txt");
        try {
            for (var name : names) Files.writeString(repository.resolve(name), "内容\n", StandardCharsets.UTF_8);
            for (var name : names) {
                mvc.perform(get("/api/conversations/{id}/git/diff", conversationId)
                        .param("path", name).requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.text").value(containsString("+内容")));
            }
        } finally {
            for (var name : names) Files.deleteIfExists(repository.resolve(name));
        }
    }

    @Test void aPathOutsideTheProjectIsRefusedBeforeGitRuns() throws Exception {
        mvc.perform(get("/api/conversations/{id}/git/diff", conversationId)
                .param("path", "../../etc/passwd").requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_PATH"))
            .andExpect(jsonPath("$.retryable").value(false));
    }

    /**
     * A project registered on a subdirectory of its repository: the panel sends back the path status gave
     * it, and the diff route has to read that same file. Without one path vocabulary the request would be
     * answered with an empty patch instead of the edit, and a sibling outside the directory would be listed
     * as if it belonged to the project.
     */
    @Test void aSubdirectoryProjectRoundTripsStatusPathsThroughTheDiffRoute() throws Exception {
        Path checkout = Files.createTempDirectory("t22-git-subdir");
        try {
            var sub = Files.createDirectory(checkout.resolve("sub"));
            git(checkout, "init", "-q");
            git(checkout, "config", "user.email", "t@example.test");
            git(checkout, "config", "user.name", "t");
            Files.writeString(sub.resolve("a.txt"), "one\n");
            Files.writeString(checkout.resolve("root-only.txt"), "root\n");
            git(checkout, "add", "-A");
            git(checkout, "commit", "-q", "-m", "first");
            Files.writeString(sub.resolve("a.txt"), "one\ntwo\n");
            Files.writeString(checkout.resolve("root-only.txt"), "root\nchanged\n");
            jdbc.update("update project set canonical_directory=? where project_id=?", sub.toString(), projectId);

            mvc.perform(get("/api/conversations/{id}/git/status", conversationId)
                    .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.changes[?(@.path=='a.txt')].kind").value("MODIFIED"))
                .andExpect(jsonPath("$.changes[?(@.path=='sub/a.txt')]").isEmpty())
                .andExpect(jsonPath("$.changes[?(@.path=='root-only.txt')]").isEmpty());

            mvc.perform(get("/api/conversations/{id}/git/diff", conversationId)
                    .param("path", "a.txt").requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.path").value("a.txt"))
                .andExpect(jsonPath("$.text").value(containsString("+two")))
                .andExpect(jsonPath("$.text").value(containsString("b/sub/a.txt")))
                .andExpect(jsonPath("$.text").value(not(containsString("root-only.txt"))));
        } finally {
            deleteQuietly(checkout);
        }
    }

    @Test void aDirectoryWithoutGitReportsThatInsteadOfFailingLater() throws Exception {
        Path plain = Files.createTempDirectory("t22-plain");
        try {
            jdbc.update("update project set canonical_directory=? where project_id=?", plain.toString(), projectId);
            mvc.perform(get("/api/conversations/{id}/git/status", conversationId).requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NOT_A_REPOSITORY"));
        } finally {
            deleteQuietly(plain);
        }
    }

    @Test void anUnknownConversationIsAbsentRatherThanAnEmptyTree() throws Exception {
        // The conversation is the visibility boundary: an unknown or trashed conversation is 404, while a
        // known conversation whose directory is gone stays the 409 NOT_A_REPOSITORY asserted above.
        mvc.perform(get("/api/conversations/{id}/git/status", UUID.randomUUID()).requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException(name + " is required");
        return value;
    }

    private static void git(Path directory, String... args) throws Exception {
        var command = new java.util.ArrayList<String>();
        command.add("git");
        command.add("-C");
        command.add(directory.toString());
        command.addAll(java.util.List.of(args));
        var process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(process.waitFor(30, TimeUnit.SECONDS), "git did not finish: " + output);
        assertEquals(0, process.exitValue(), output);
    }

    private static String gitOutput(String... args) throws Exception {
        var command = new java.util.ArrayList<String>();
        command.add("git");
        command.add("-C");
        command.add(repository.toString());
        command.addAll(java.util.List.of(args));
        var process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(process.waitFor(30, TimeUnit.SECONDS), "git did not finish: " + output);
        assertEquals(0, process.exitValue(), output);
        return output;
    }

    /** Windows keeps loose objects read-only; a failed cleanup must not turn a green test red. */
    private static void deleteQuietly(Path root) {
        if (root == null) return;
        try (var paths = Files.walk(root)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    path.toFile().setWritable(true);
                    Files.deleteIfExists(path);
                } catch (IOException ignored) { /* best effort */ }
            });
        } catch (IOException ignored) { /* best effort */ }
    }
}
