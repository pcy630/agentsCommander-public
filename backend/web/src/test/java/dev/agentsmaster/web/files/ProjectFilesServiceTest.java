package dev.agentsmaster.web.files;

import static dev.agentsmaster.web.files.ProjectFilesException.Code.*;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProjectFilesServiceTest {
    @TempDir Path root;
    @TempDir Path outside;
    final UUID chat = UUID.randomUUID();
    ProjectFilesService service() { return new ProjectFilesService(id -> chat.equals(id) ? root : null); }

    @Test void preparedResponseKeepsItsBytesAndDeletesTheTemporaryFileWhenClosed() throws Exception {
        Files.writeString(root.resolve("a.txt"), "snapshot");
        var prepared = service().prepare(chat, List.of("a.txt"));
        Path temporary = prepared.file();
        assertFalse(temporary.startsWith(root));
        assertEquals("snapshot", Files.readString(temporary));
        Files.writeString(root.resolve("a.txt"), "new disk bytes");
        assertEquals("snapshot", Files.readString(temporary));
        prepared.close(); prepared.close();
        assertFalse(Files.exists(temporary));
    }

    @Test void preparedDownloadsRetainCapacityUntilTheyAreClosed() throws Exception {
        Files.writeString(root.resolve("a.txt"), "a");
        var service = service();
        try (var first = service.prepare(chat, List.of("a.txt")); var second = service.prepare(chat, List.of("a.txt"))) {
            assertEquals(FILES_UNAVAILABLE, assertThrows(ProjectFilesException.class,
                () -> service.prepare(chat, List.of("a.txt"))).code());
            first.close();
            try (var replacement = service.prepare(chat, List.of("a.txt"))) {
                assertEquals("a", Files.readString(replacement.file()));
            }
        }
    }

    @Test void failureOfALaterZipEntryDeletesTemporaryOutputAndReturnsCapacity() throws Exception {
        Files.writeString(root.resolve("a.txt"), "a");
        var service = service();
        var before = temporaryFiles();
        assertEquals(FILES_NOT_FOUND, assertThrows(ProjectFilesException.class,
            () -> service.prepare(chat, List.of("a.txt", "missing.txt"))).code());
        assertEquals(before, temporaryFiles());
        try (var first = service.prepare(chat, List.of("a.txt")); var second = service.prepare(chat, List.of("a.txt"))) {
            assertTrue(Files.exists(first.file())); assertTrue(Files.exists(second.file()));
        }
    }

    @Test void combinedOriginalByteLimitAppliesEvenWhenZipWouldCompressTheFiles() throws Exception {
        for (String name : List.of("one.bin", "two.bin")) {
            try (var channel = FileChannel.open(root.resolve(name), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                channel.position(52_428_800); channel.write(ByteBuffer.wrap(new byte[]{0}));
            }
        }
        var before = temporaryFiles();
        assertEquals(DOWNLOAD_LIMIT_EXCEEDED, assertThrows(ProjectFilesException.class,
            () -> service().prepare(chat, List.of("one.bin", "two.bin"))).code());
        assertEquals(before, temporaryFiles());
    }

    @Test void removedFileAndAChangedOpenFileAreNeverDeclaredSuccessful() throws Exception {
        Files.writeString(root.resolve("a.txt"), "before");
        try (var access = new WorkspacePathAccess(root); var file = access.open("a.txt")) {
            Files.writeString(root.resolve("a.txt"), "changed and longer");
            assertEquals(FILES_CHANGED, assertThrows(ProjectFilesException.class,
                () -> file.unchanged(6)).code());
        }
    }

    @Test void linkedDirectoryCannotBeBrowsedOrDownloadedEvenWhenItsTargetIsInsideTheProject() throws Exception {
        Path target = Files.createDirectory(root.resolve("target"));
        Files.writeString(target.resolve("secret.txt"), "inside target");
        Path link = root.resolve("link");
        createDirectoryLink(link, target);
        try {
            var service = service();
            var entry = service.list(chat, "", 0, 200).entries().stream().filter(item -> item.name().equals("link")).findFirst().orElseThrow();
            assertEquals("UNAVAILABLE", entry.kind());
            assertFalse(entry.downloadable());
            assertThrows(ProjectFilesException.class, () -> service.list(chat, "link", 0, 200));
            assertThrows(ProjectFilesException.class, () -> service.prepare(chat, List.of("link/secret.txt")));
        } finally { Files.delete(link); }
    }

    @Test void linkedDirectoryCannotReachAnotherDirectoryOutsideTheProject() throws Exception {
        Files.writeString(outside.resolve("secret.txt"), "outside");
        Path link = root.resolve("outside");
        createDirectoryLink(link, outside);
        try {
            assertThrows(ProjectFilesException.class, () -> service().prepare(chat, List.of("outside/secret.txt")));
            assertThrows(ProjectFilesException.class, () -> service().list(chat, "outside", 0, 200));
        } finally { Files.delete(link); }
    }

    @Test void directoryReplacedAfterListingCannotExportItsNewLinkedTarget() throws Exception {
        Path sub = Files.createDirectory(root.resolve("sub"));
        Files.writeString(sub.resolve("a.txt"), "inside");
        Files.writeString(outside.resolve("a.txt"), "outside");
        var service = service();
        assertEquals("sub/a.txt", service.list(chat, "sub", 0, 200).entries().getFirst().path());
        Files.delete(sub.resolve("a.txt")); Files.delete(sub);
        createDirectoryLink(sub, outside);
        try { assertThrows(ProjectFilesException.class, () -> service.prepare(chat, List.of("sub/a.txt"))); }
        finally { Files.delete(sub); }
    }

    @Test void literalDotGitComponentsAndAlternativePathSpellingsAreRejected() {
        for (String value : List.of(".git/config", "a/.git/index", "a/../b", "a//b", "./a", "a\\b", "a\0b")) {
            assertEquals(INVALID_PATH, assertThrows(ProjectFilesException.class,
                () -> service().prepare(chat, List.of(value))).code());
        }
    }

    @Test void clientDisconnectStillDeletesPreparedOutputAndReturnsItsCapacity() throws Exception {
        Files.writeString(root.resolve("a.txt"), "bytes");
        var service = service();
        var response = new org.springframework.mock.web.MockHttpServletResponse() {
            @Override public jakarta.servlet.ServletOutputStream getOutputStream() {
                return new jakarta.servlet.ServletOutputStream() {
                    @Override public boolean isReady() { return true; }
                    @Override public void setWriteListener(jakarta.servlet.WriteListener listener) {}
                    @Override public void write(int value) throws IOException { throw new IOException("client disconnected"); }
                };
            }
        };
        var before = temporaryFiles();
        assertThrows(IOException.class, () -> new ConversationFilesController(service).download(chat,
            new ConversationFilesController.DownloadRequest(List.of("a.txt")), response));
        assertEquals(before, temporaryFiles());
        try (var one = service.prepare(chat, List.of("a.txt")); var two = service.prepare(chat, List.of("a.txt"))) {
            assertEquals(5, one.length()); assertEquals(5, two.length());
        }
    }

    private static java.util.Set<Path> temporaryFiles() throws IOException {
        try (var files = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
            return files.filter(path -> path.getFileName().toString().startsWith("agentsmaster-download-"))
                .collect(java.util.stream.Collectors.toSet());
        }
    }

    private static void createDirectoryLink(Path link, Path target) throws Exception {
        if (System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("win")) {
            // Junctions do not require Developer Mode and exercise Windows' non-symbolic reparse point.
            var process = new ProcessBuilder("cmd.exe", "/c", "mklink", "/J", link.toString(), target.toString())
                .redirectErrorStream(true).start();
            assertTrue(process.waitFor(10, TimeUnit.SECONDS));
            assertEquals(0, process.exitValue(), new String(process.getInputStream().readAllBytes()));
        } else Files.createSymbolicLink(link, target);
    }
}
