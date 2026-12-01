package dev.agentsmaster.persistence.workflow;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

class WorkflowCandidateFilesTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    @TempDir Path temp;
    private Path repo, frozen;
    private String base;

    @BeforeEach void prepare() throws Exception {
        repo = Files.createDirectory(temp.resolve("repo"));
        frozen = Files.createDirectory(temp.resolve("frozen"));
        git("init", "--quiet", "--template=");
        git("config", "core.autocrlf", "false");
        Files.writeString(repo.resolve("notes.txt"), "original\n", UTF_8);
        Files.write(repo.resolve("old.bin"), new byte[]{0, 2});
        git("add", "--", "notes.txt", "old.bin");
        git("-c", "user.name=fixture", "-c", "user.email=fixture@example.invalid",
                "-c", "commit.gpgsign=false", "commit", "--quiet", "-m", "base");
        base = git("rev-parse", "HEAD");
    }

    @Test void frozenPatchAndArchiveUseExactlyTheManifestAndBase() throws Exception {
        Files.writeString(repo.resolve("notes.txt"), "later commit\n", UTF_8);
        git("add", "notes.txt");
        git("-c", "user.name=fixture", "-c", "user.email=fixture@example.invalid",
                "-c", "commit.gpgsign=false", "commit", "--quiet", "-m", "later");
        Files.writeString(repo.resolve("notes.txt"), "dirty repository\n");
        Files.writeString(frozen.resolve("ignored"), "undeclared");
        byte[] text = "frozen edit\n".getBytes(UTF_8);
        byte[] added = "addition\n".getBytes(UTF_8);
        String name = "nested/new file.txt";
        var a = artifact(frozen, "notes.txt", text);
        var b = artifact(frozen, name, added);
        var c = artifact(frozen, "old.bin", new byte[]{0, 3});
        String status = git("status", "--porcelain");
        var capture = capture(JSON.createArrayNode().add(a).add(b).add(c), false);
        var again = capture(JSON.createArrayNode().add(c).add(b).add(a), false);
        assertArrayEquals(capture.archive(), again.archive());
        assertEquals(capture.diff(), again.diff());
        assertEquals(List.of("old.bin"), capture.binaryPaths());
        assertFalse(capture.truncated());
        assertTrue(capture.diff().contains("-original\n+frozen edit\n"), capture.diff());
        assertTrue(capture.diff().contains("--- /dev/null"));
        assertTrue(capture.diff().contains("+addition"));
        assertTrue(capture.diff().contains("Binary files"));
        assertFalse(capture.diff().contains("later commit"));
        assertEquals(status, git("status", "--porcelain"));
        var unpacked = new LinkedHashMap<String, byte[]>();
        try (var zip = new ZipInputStream(new ByteArrayInputStream(capture.archive()), UTF_8)) {
            for (var member = zip.getNextEntry(); member != null; member = zip.getNextEntry())
                unpacked.put(member.getName(), zip.readAllBytes());
        }
        assertEquals(List.of(name, "notes.txt", "old.bin"), List.copyOf(unpacked.keySet()));
        assertArrayEquals(text, unpacked.get("notes.txt"));
        assertArrayEquals(added, unpacked.get(name));
        assertArrayEquals(new byte[]{0, 3}, unpacked.get("old.bin"));
        assertEquals(JSON.createArrayNode().add(b).add(a).add(c).toString(), capture.artifacts().toString());
    }

    @Test void refreezeRefreshesOnlyDeclaredWorkspaceFiles() throws Exception {
        var original = artifact(frozen, "notes.txt", "old".getBytes(UTF_8));
        var manifest = JSON.createArrayNode().add(original);
        var next = artifact(repo, "notes.txt", "human edit\n".getBytes(UTF_8));
        var payload = WorkflowCandidateFiles.capture(repo, manifest, repo, base, "git", 11, true);
        assertEquals(JSON.createArrayNode().add(next).toString(), payload.artifacts().toString());
        assertEquals(3, manifest.get(0).path("size").asInt());
        assertTrue(payload.diff().contains("-original\n+human edit\n"));
        assertThrows(IllegalArgumentException.class, () ->
                WorkflowCandidateFiles.capture(repo, manifest, repo, base, "git", 10, true));
        Files.delete(repo.resolve("notes.txt"));
        assertThrows(Exception.class, () -> WorkflowCandidateFiles.capture(repo, manifest, repo, base, "git", 11, true));
    }

    @Test void mismatchesDuplicatePathsAndEscapesFailClosed() throws Exception {
        var original = artifact(frozen, "notes.txt", "abc".getBytes(UTF_8));
        for (ObjectNode bad : List.of(original.deepCopy().put("size", 9), original.deepCopy().put("sha256", "0".repeat(64)),
                original.deepCopy().put("path", "../repo/notes.txt"), original.deepCopy().put("path", "./notes.txt"),
                original.deepCopy().put("path", "/notes.txt"), original.deepCopy().put("path", ".git/HEAD"))) {
            assertThrows(Exception.class, () -> capture(JSON.createArrayNode().add(bad), false));
        }
        assertThrows(IllegalArgumentException.class, () -> capture(JSON.createArrayNode().add(original).add(original), false));
        assertThrows(Exception.class, () -> WorkflowCandidateFiles.capture(frozen, JSON.createArrayNode(), repo,
                "1".repeat(40), "git", 3, false));
        var second = artifact(frozen, "other", new byte[]{1});
        ArrayNode list = JSON.createArrayNode().add(original).add(second);
        assertThrows(IllegalArgumentException.class, () ->
                WorkflowCandidateFiles.capture(frozen, list, repo, base, "git", 3, false));
    }

    @Test void boundedUtf8DiffStillListsBinaryChangesAfterTheCut() throws Exception {
        var large = artifact(frozen, "a.txt", "\u6f22".repeat(100000).getBytes(UTF_8));
        var binary = artifact(frozen, "z.bin", new byte[]{0, 1});
        var payload = capture(JSON.createArrayNode().add(large).add(binary), false);
        assertTrue(payload.truncated());
        assertFalse(payload.diff().contains("\ufffd"));
        assertTrue(payload.diff().getBytes(UTF_8).length <= 262144);
        assertTrue(payload.diff().length() > 85000);
        assertEquals(List.of("z.bin"), payload.binaryPaths());
    }

    @Test void linkedWorktreeUsesSharedBaseObjectsAndPreservesItsIndex() throws Exception {
        Path linked = temp.resolve("linked");
        git("worktree", "add", "--detach", linked.toString(), base);
        repo = linked;
        var changed = artifact(repo, "notes.txt", "staged only\n".getBytes(UTF_8));
        git("add", "--", "notes.txt");
        String staged = git("write-tree");
        Files.writeString(repo.resolve("notes.txt"), "edited after staging\n");
        var payload = WorkflowCandidateFiles.capture(repo, JSON.createArrayNode().add(changed), repo, base,
                "git", 1024, true);
        assertEquals(staged, git("write-tree"));
        assertTrue(payload.diff().contains("-original\n+edited after staging\n"));
    }

    @Test void directoryLinkCannotSupplyADeclaredFile() throws Exception {
        Path outside = Files.createDirectory(temp.resolve("other"));
        var original = artifact(outside, "notes.txt", "external".getBytes(UTF_8)).put("path", "linked/notes.txt");
        Path linked = frozen.resolve("linked");
        if (System.getProperty("os.name").startsWith("Windows")) {
            var junction = new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J",
                    linked.toString(), outside.toString()).redirectErrorStream(true).start();
            String result = new String(junction.getInputStream().readAllBytes(), UTF_8);
            assertEquals(0, junction.waitFor(), result);
        } else {
            Files.createSymbolicLink(linked, outside);
        }
        try {
            assertThrows(Exception.class, () -> capture(JSON.createArrayNode().add(original), false));
            assertThrows(Exception.class, () -> capture(JSON.createArrayNode().add(original), true));
        } finally {
            Files.delete(linked);
        }
    }

    @Test void emptyManifestProducesAnEmptyArchiveAndNoDiff() throws Exception {
        var payload = capture(JSON.createArrayNode(), false);
        assertFalse(payload.truncated());
        assertTrue(payload.diff().isEmpty());
        assertTrue(payload.binaryPaths().isEmpty());
        try (var zip = new ZipInputStream(new ByteArrayInputStream(payload.archive()))) {
            assertNull(zip.getNextEntry());
        }
    }

    private WorkflowCandidateFiles.Payload capture(JsonNode list, boolean refreeze) throws Exception {
        return WorkflowCandidateFiles.capture(frozen, list, repo, base, "git", 400000, refreeze);
    }

    private ObjectNode artifact(Path directory, String name, byte[] data) throws Exception {
        Path file = directory.resolve(name);
        Files.createDirectories(file.getParent());
        Files.write(file, data);
        return JSON.createObjectNode().put("path", name).put("size", data.length)
                .put("sha256", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data)));
    }

    private String git(String... args) throws Exception {
        var command = new ArrayList<>(List.of("git", "-C", repo.toString()));
        command.addAll(Arrays.asList(args));
        var p = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(p.getInputStream().readAllBytes(), UTF_8).strip();
        assertEquals(0, p.waitFor(), output);
        return output;
    }
}
