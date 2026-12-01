package dev.agentsmaster.web.files;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import dev.agentsmaster.web.git.ProjectDirectories;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.channels.FileChannel;
import java.nio.ByteBuffer;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

/** The new file surface is exercised against actual non-Git files, not a fake exporter. */
class ConversationFilesHttpTest {
    static final UUID CHAT = UUID.fromString("11111111-1111-1111-1111-111111111111");
    static final Map<UUID, Path> DIRECTORIES = new HashMap<>();
    @TempDir Path root;
    MockMvc mvc;
    final JsonMapper json = JsonMapper.builder().findAndAddModules().build();

    @BeforeEach void setup() {
        DIRECTORIES.put(CHAT, root);
        // No component-scanned test @Configuration: the full application boot tests share this classpath.
        ProjectDirectories directories = DIRECTORIES::get;
        mvc = MockMvcBuilders.standaloneSetup(new ConversationFilesController(new ProjectFilesService(directories)))
            .setMessageConverters(new JacksonJsonHttpMessageConverter(json)).build();
    }

    @AfterEach void close() { DIRECTORIES.clear(); }

    @Test void nonGitDirectoryListsFoldersAndAllOrdinaryFilesWithPagination() throws Exception {
        Files.createDirectory(root.resolve("sub"));
        Files.createDirectory(root.resolve(".git"));
        Files.writeString(root.resolve(".hidden"), "hidden");
        Files.writeString(root.resolve("ignored.txt"), "ignored");
        var first = mvc.perform(get(base()).param("limit", "2"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.path").value(""))
            .andExpect(jsonPath("$.entries.length()").value(2))
            .andExpect(jsonPath("$.nextOffset").value(2))
            .andExpect(jsonPath("$.limits.maxFiles").value(100))
            .andExpect(jsonPath("$.limits.maxTotalBytes").value(104857600)).andReturn().getResponse();
        var second = mvc.perform(get(base()).param("limit", "2").param("offset", "2"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.entries.length()").value(1))
            .andExpect(jsonPath("$.nextOffset").isEmpty()).andReturn().getResponse();
        var entries = new HashMap<String, String>();
        for (var response : List.of(first, second)) {
            for (var entry : json.readTree(response.getContentAsByteArray()).get("entries")) {
                assertNull(entries.put(entry.get("path").asText(), entry.get("kind").asText()), "Pages must not overlap");
                assertEquals(!entry.get("kind").asText().equals("DIRECTORY"), entry.get("downloadable").asBoolean());
            }
        }
        assertEquals(Map.of("sub", "DIRECTORY", ".hidden", "FILE", "ignored.txt", "FILE"), entries);
    }

    @Test void singleFilePreservesUnicodeNameAndOriginalBinaryBytes() throws Exception {
        byte[] bytes = {0, 1, 2, -1, 10};
        Files.write(root.resolve("文件 name.bin"), bytes);
        mvc.perform(post(base() + "/download").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("paths", List.of("文件 name.bin")))))
            .andExpect(status().isOk())
            .andExpect(content().contentType(MediaType.APPLICATION_OCTET_STREAM))
            .andExpect(header().string("Content-Disposition", containsString("filename*=UTF-8''%E6%96%87%E4%BB%B6%20name.bin")))
            .andExpect(header().string("X-Content-Type-Options", "nosniff"))
            .andExpect(header().string("Content-Length", "5"))
            .andExpect(content().bytes(bytes));
    }

    @Test void multipleFilesKeepRelativePathsAndDistinctSameNamedFilesInZip() throws Exception {
        Files.createDirectories(root.resolve("one"));
        Files.createDirectories(root.resolve("two"));
        Files.writeString(root.resolve("one/a.txt"), "first");
        Files.writeString(root.resolve("two/a.txt"), "second");
        var answer = mvc.perform(post(base() + "/download").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("paths", List.of("one/a.txt", "two/a.txt")))))
            .andExpect(status().isOk())
            .andExpect(content().contentType("application/zip"))
            .andExpect(header().string("Content-Disposition", containsString("workspace-files.zip")))
            .andReturn().getResponse();
        try (var zip = new ZipInputStream(new ByteArrayInputStream(answer.getContentAsByteArray()), StandardCharsets.UTF_8)) {
            assertEquals("one/a.txt", zip.getNextEntry().getName());
            assertEquals("first", new String(zip.readAllBytes(), StandardCharsets.UTF_8));
            assertEquals("two/a.txt", zip.getNextEntry().getName());
            assertEquals("second", new String(zip.readAllBytes(), StandardCharsets.UTF_8));
            assertNull(zip.getNextEntry());
        }
    }

    @Test void directoriesAreNavigableAndLiteralWhitespaceNamesAreNotTrimmed() throws Exception {
        Files.createDirectory(root.resolve("sub"));
        Files.writeString(root.resolve("sub/ leading name.txt"), "literal");
        mvc.perform(get(base()).param("path", "sub"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.entries[0].path").value("sub/ leading name.txt"));
        mvc.perform(post(base() + "/download").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("paths", List.of("sub/ leading name.txt")))))
            .andExpect(status().isOk()).andExpect(content().string("literal"));
    }

    @Test void rejectsTraversalAbsolutePathsAndGitMetadataForBothRoutes() throws Exception {
        for (String path : List.of("../secret", "sub/../../secret", "/etc/passwd", "C:/secret", "\\\\host\\share", ".git/config")) {
            mvc.perform(get(base()).param("path", path)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PATH"));
            mvc.perform(post(base() + "/download").contentType(MediaType.APPLICATION_JSON)
                    .content(json.writeValueAsBytes(Map.of("paths", List.of(path)))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PATH"));
        }
    }

    @Test void rejectsEmptyDuplicateAndOverCountSelections() throws Exception {
        for (var paths : List.of(List.<String>of(), List.of("a", "a"), java.util.stream.IntStream.range(0, 101).mapToObj(n -> "file-" + n).toList())) {
            mvc.perform(post(base() + "/download").contentType(MediaType.APPLICATION_JSON)
                    .content(json.writeValueAsBytes(Map.of("paths", paths))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_SELECTION"));
        }
    }

    @Test void missingOrRemovedFileIsAnErrorBeforeAnyDownloadHeaders() throws Exception {
        var removed = root.resolve("gone.txt");
        Files.writeString(removed, "gone");
        Files.delete(removed);
        mvc.perform(post(base() + "/download").contentType(MediaType.APPLICATION_JSON)
                .content("{\"paths\":[\"gone.txt\"]}"))
            .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("FILES_NOT_FOUND"))
            .andExpect(header().doesNotExist("Content-Disposition"));
        mvc.perform(get("/api/conversations/{id}/files", UUID.randomUUID()))
            .andExpect(status().isNotFound());
    }

    @Test void oversizedFileIsRejectedAndZeroByteFileCanBeDownloaded() throws Exception {
        try (var channel = FileChannel.open(root.resolve("large.bin"), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            channel.position(104857600L); channel.write(ByteBuffer.wrap(new byte[]{0}));
        }
        mvc.perform(post(base() + "/download").contentType(MediaType.APPLICATION_JSON)
                .content("{\"paths\":[\"large.bin\"]}"))
            .andExpect(status().isPayloadTooLarge()).andExpect(jsonPath("$.code").value("DOWNLOAD_LIMIT_EXCEEDED"));
        Files.createFile(root.resolve("empty.txt"));
        mvc.perform(post(base() + "/download").contentType(MediaType.APPLICATION_JSON)
                .content("{\"paths\":[\"empty.txt\"]}"))
            .andExpect(status().isOk()).andExpect(header().string("Content-Length", "0"))
            .andExpect(content().bytes(new byte[0]));
    }

    @Test void directoriesCannotBeSelectedAndPaginationRejectsInvalidRanges() throws Exception {
        Files.createDirectory(root.resolve("sub"));
        mvc.perform(post(base() + "/download").contentType(MediaType.APPLICATION_JSON)
                .content("{\"paths\":[\"sub\"]}"))
            .andExpect(status().isBadRequest());
        mvc.perform(get(base()).param("offset", "-1")).andExpect(status().isBadRequest());
        mvc.perform(get(base()).param("limit", "0")).andExpect(status().isBadRequest());
        mvc.perform(get(base()).param("limit", "201")).andExpect(status().isBadRequest());
    }

    String base() { return "/api/conversations/" + CHAT + "/files"; }

    @Test void windowsGitDirectoryShortAliasCannotBeBrowsedOrDownloaded() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        Path git = Files.createDirectory(root.resolve(".git"));
        Files.writeString(git.resolve("config"), "private git metadata");
        String alias = windowsShortName(git);
        mvc.perform(get(base()).param("path", alias)).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_PATH"));
        mvc.perform(post(base() + "/download").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("paths", List.of(alias + "/config")))))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PATH"))
            .andExpect(header().doesNotExist("Content-Disposition"));
    }

    @Test void windowsGitFileShortAliasCannotBeDownloaded() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        Path git = Files.writeString(root.resolve(".git"), "gitdir: private metadata");
        String alias = windowsShortName(git);
        mvc.perform(post(base() + "/download").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("paths", List.of(alias)))))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PATH"))
            .andExpect(header().doesNotExist("Content-Disposition"));
    }

    @Test void windowsOrdinaryFileShortAliasesStillDownload() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        Path file = Files.writeString(root.resolve("ordinary long filename.txt"), "ordinary bytes");
        String alias = windowsShortName(file);
        mvc.perform(post(base() + "/download").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("paths", List.of(alias)))))
            .andExpect(status().isOk()).andExpect(content().string("ordinary bytes"));
    }

    private static String windowsShortName(Path path) throws Exception {
        String script = "$fs = New-Object -ComObject Scripting.FileSystemObject; "
            + "if (Test-Path -LiteralPath $env:ALIAS_FIXTURE -PathType Container) "
            + "{ $fs.GetFolder($env:ALIAS_FIXTURE).ShortName } else { $fs.GetFile($env:ALIAS_FIXTURE).ShortName }";
        var builder = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-Command", script)
            .redirectErrorStream(true);
        builder.environment().put("ALIAS_FIXTURE", path.toString());
        var process = builder.start();
        try {
            assertTrue(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS));
            String alias = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            assertEquals(0, process.exitValue(), alias);
            org.junit.jupiter.api.Assumptions.assumeFalse(alias.equalsIgnoreCase(path.getFileName().toString()),
                "Fixture volume has no generated short-name alias");
            assertFalse(alias.isEmpty());
            return alias;
        } finally { process.destroyForcibly(); }
    }
}
