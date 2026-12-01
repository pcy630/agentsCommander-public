package dev.agentsmaster.web.files;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Base64;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Instrument only trusted copies of helper source, retaining the real platform opens and handles. */
class NativeWorkspaceBoundaryTest {
    @TempDir Path temporary;

    @Test void windowsAncestorSwapAndRestoreAtFileOpenCannotExportOutsideBytes() throws Exception {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        Path root = Files.createDirectory(temporary.resolve("project"));
        Path sub = Files.createDirectory(root.resolve("sub"));
        Path leaf = Files.writeString(sub.resolve("a.txt"), "inside");
        Path outside = Files.createDirectory(temporary.resolve("outside"));
        Files.writeString(outside.resolve("a.txt"), "secret");
        Path saved = root.resolve("saved");
        try (var helper = windowsHelper(root, leaf)) {
            assertEquals("READY", helper.line());
            helper.send("OPEN\t" + encode("sub/a.txt"));
            assertEquals("BEFORE_OPEN", helper.line());
            Files.move(sub, saved);
            junction(sub, outside);
            assertEquals("secret", Files.readString(sub.resolve("a.txt")));
            helper.send("CONTINUE");
            assertEquals("FILE\t6", helper.line());
            Files.delete(sub);
            // Windows prevents restoring this parent while its original child file handle is open.
            // The anchored read must still return original bytes, then restoration succeeds after close.
            assertThrows(IOException.class, () -> Files.move(saved, sub));
            helper.send("COPY");
            assertEquals("inside", helper.content());
            assertEquals("DONE", helper.line());
        } finally {
            if (Files.exists(saved)) { Files.deleteIfExists(sub); Files.move(saved, sub); }
        }
    }

    @Test void windowsRootAncestorReplacementDuringAcquisitionIsRejected() throws Exception {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        Path ancestor = Files.createDirectory(temporary.resolve("ancestor"));
        Path root = Files.createDirectory(ancestor.resolve("project"));
        Path outside = Files.createDirectories(temporary.resolve("outside/project"));
        Files.writeString(outside.resolve("secret.txt"), "secret");
        Path saved = temporary.resolve("saved");
        try (var helper = windowsHelper(root, ancestor)) {
            assertEquals("BEFORE_OPEN", helper.line());
            Files.move(ancestor, saved);
            junction(ancestor, outside.getParent());
            helper.send("CONTINUE");
            assertEquals("ERR\tINVALID_PATH", helper.line());
        } finally {
            if (Files.exists(saved)) { Files.deleteIfExists(ancestor); Files.move(saved, ancestor); }
        }
    }

    @Test void aRootReachedThroughAnExistingLinkedAncestorIsRejected() throws Exception {
        Path outside = Files.createDirectories(temporary.resolve("outside/project"));
        Files.writeString(outside.resolve("secret.txt"), "outside");
        Path link = temporary.resolve("linked-ancestor");
        if (System.getProperty("os.name").startsWith("Windows")) junction(link, outside.getParent());
        else Files.createSymbolicLink(link, outside.getParent());
        try {
            assertEquals(ProjectFilesException.Code.INVALID_PATH,
                assertThrows(ProjectFilesException.class, () -> new WorkspacePathAccess(link.resolve("project"))).code());
        } finally { Files.delete(link); }
    }

    @Test void windowsRetainedDirectoryChangedToAReparsePointCannotExportItsTarget() throws Exception {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        Path root = Files.createDirectory(temporary.resolve("project"));
        Path sub = Files.createDirectory(root.resolve("sub"));
        Path outside = Files.createDirectory(temporary.resolve("outside"));
        Files.writeString(outside.resolve("a.txt"), "secret");
        String methods;
        try (var resource = getClass().getResourceAsStream("workspace-reparse-mutation.cs")) {
            methods = new String(resource.readAllBytes(), StandardCharsets.UTF_8);
        }
        String mutation = "MutateDirectory(Decode(\"" + encode(sub.toString()) + "\"), Decode(\""
            + encode(outside.toString()) + "\")); Text(\"MUTATED\");";
        try (var helper = windowsHelper(root, sub.resolve("a.txt"), methods, mutation)) {
            assertEquals("READY", helper.line());
            helper.send("OPEN\t" + encode("sub/a.txt"));
            assertEquals("BEFORE_OPEN", helper.line());
            helper.send("CONTINUE");
            assertEquals("MUTATED", helper.line(), "Real FSCTL_SET_REPARSE_POINT must succeed to exercise this schedule");
            assertEquals("secret", Files.readString(sub.resolve("a.txt")));
            String response = helper.line();
            assertTrue(java.util.Set.of("ERR\tINVALID_PATH", "ERR\tFILES_NOT_FOUND").contains(response),
                "Opening relative to the retained parent must never follow its new reparse target: " + response);
        } finally { Files.delete(sub); }
    }

    @Test void linuxRootAndLeafRacesUseRealNoFollowNonblockingOpens() throws Exception {
        assumeTrue(System.getProperty("os.name").equals("Linux"), "Requires Linux dir_fd/O_NONBLOCK/FIFO primitives");
        Path source = temporary.resolve("workspace-files.py");
        try (var resource = NativeWorkspace.class.getResourceAsStream("workspace-files.py")) { Files.copy(resource, source); }
        Path script = temporary.resolve("races.py");
        try (var resource = getClass().getResourceAsStream("workspace-native-races.py")) { Files.copy(resource, script); }
        var process = new ProcessBuilder("python3", "-I", script.toString(), source.toString(), temporary.toString())
            .redirectErrorStream(true).start();
        try {
            assertTrue(process.waitFor(10, TimeUnit.SECONDS), "FIFO race must not block");
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertEquals(0, process.exitValue(), output);
            assertTrue(output.contains("3 real Linux race schedules passed"), output);
        } finally { process.destroyForcibly(); }
    }

    @Test void linuxFifoSwapReturnsBothDownloadPermitsAndDeletesTemporaryOutputs() throws Exception {
        assumeTrue(System.getProperty("os.name").equals("Linux"), "Requires Linux FIFO primitives");
        Path root = Files.createDirectory(temporary.resolve("project"));
        Files.writeString(root.resolve("safe.txt"), "safe");
        // Initialize the real helper cache, then substitute only a trusted instrumented copy in this test.
        try (var ignored = new WorkspacePathAccess(root)) {}
        var executable = NativeWorkspace.class.getDeclaredField("executable");
        executable.setAccessible(true);
        Path original = (Path) executable.get(null);
        String source = Files.readString(original);
        source = source.replace("file = os.open(names[-1], FILE_FLAGS, dir_fd=directory)",
            "if names[-1] == 'fifo.txt':\n"
            + "            os.unlink(names[-1], dir_fd=directory)\n"
            + "            os.mkfifo(names[-1], dir_fd=directory)\n"
            + "        file = os.open(names[-1], FILE_FLAGS, dir_fd=directory)");
        Path instrumented = temporary.resolve("fifo-reader.py");
        Files.writeString(instrumented, source);
        var id = java.util.UUID.randomUUID();
        var service = new ProjectFilesService(ignored -> root);
        var before = downloadTemporaries();
        executable.set(null, instrumented);
        try {
            for (int attempt = 0; attempt < 2; attempt++) {
                Files.writeString(root.resolve("fifo.txt"), "regular at validation");
                assertTimeoutPreemptively(java.time.Duration.ofSeconds(5), () -> {
                    assertEquals(ProjectFilesException.Code.INVALID_PATH,
                        assertThrows(ProjectFilesException.class, () -> service.prepare(id, java.util.List.of("fifo.txt"))).code());
                });
                Files.delete(root.resolve("fifo.txt"));
            }
            assertEquals(before, downloadTemporaries());
            try (var first = service.prepare(id, java.util.List.of("safe.txt"));
                 var second = service.prepare(id, java.util.List.of("safe.txt"))) {
                assertEquals("safe", Files.readString(first.file()));
                assertEquals("safe", Files.readString(second.file()));
            }
        } finally { executable.set(null, original); }
    }

    private static java.util.Set<Path> downloadTemporaries() throws IOException {
        try (var paths = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
            return paths.filter(path -> path.getFileName().toString().startsWith("agentsmaster-download-"))
                .collect(java.util.stream.Collectors.toSet());
        }
    }

    private Helper windowsHelper(Path root, Path boundary) throws Exception {
        return windowsHelper(root, boundary, "", "");
    }
    private Helper windowsHelper(Path root, Path boundary, String methods, String afterBarrier) throws Exception {
        Path directory = Files.createTempDirectory(temporary, "native-test-");
        String source;
        try (var resource = NativeWorkspace.class.getResourceAsStream("workspace-files.cs")) {
            source = new String(resource.readAllBytes(), StandardCharsets.UTF_8);
        }
        // This barrier exists only in a test copy. Production has no test switches or injected commands.
        source = source.replace("int status = NtCreateFile(",
            "if (name == Decode(\"" + encode(boundary.getFileName().toString()) + "\")) { Text(\"BEFORE_OPEN\"); Input.ReadLine(); " + afterBarrier + " }\n"
            + "            int status = NtCreateFile(");
        source = source.replace("static int Main(string[] args)", methods + "\n    static int Main(string[] args)");
        Path sourceFile = directory.resolve("helper.cs");
        Files.writeString(sourceFile, source);
        Path executable = directory.resolve("helper.exe");
        Path compiler = Path.of(System.getenv("SystemRoot"), "Microsoft.NET", "Framework64", "v4.0.30319", "csc.exe");
        var compile = new ProcessBuilder(compiler.toString(), "/nologo", "/out:" + executable, sourceFile.toString())
            .redirectErrorStream(true).start();
        try {
            assertTrue(compile.waitFor(10, TimeUnit.SECONDS));
            assertEquals(0, compile.exitValue(), new String(compile.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
        } finally { compile.destroyForcibly(); }
        return new Helper(new ProcessBuilder(executable.toString(), encode(root.toString())).start());
    }
    private static String encode(String text) { return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8)); }
    private static void junction(Path link, Path target) throws Exception {
        var process = new ProcessBuilder("cmd.exe", "/c", "mklink", "/J", link.toString(), target.toString()).redirectErrorStream(true).start();
        assertTrue(process.waitFor(5, TimeUnit.SECONDS));
        assertEquals(0, process.exitValue(), new String(process.getInputStream().readAllBytes()));
    }
    private static final class Helper implements AutoCloseable {
        final Process process;
        final DataInputStream input;
        final java.util.concurrent.ScheduledExecutorService watchdog = java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
        Helper(Process process) {
            this.process = process; input = new DataInputStream(process.getInputStream());
            watchdog.schedule(process::destroyForcibly, 10, TimeUnit.SECONDS);
        }
        void send(String value) throws IOException {
            process.getOutputStream().write((value + "\n").getBytes(StandardCharsets.US_ASCII)); process.getOutputStream().flush();
        }
        String line() throws IOException {
            var result = new ByteArrayOutputStream();
            for (int value; (value = input.read()) != '\n';) {
                if (value < 0) throw new EOFException(); result.write(value);
            }
            return result.toString(StandardCharsets.US_ASCII);
        }
        String content() throws IOException {
            var result = new ByteArrayOutputStream();
            for (int size; (size = input.readInt()) != 0;) result.write(input.readNBytes(size));
            return result.toString(StandardCharsets.UTF_8);
        }
        public void close() throws Exception {
            process.getOutputStream().close();
            if (!process.waitFor(200, TimeUnit.MILLISECONDS)) process.destroyForcibly();
            assertTrue(process.waitFor(2, TimeUnit.SECONDS)); watchdog.shutdownNow();
        }
    }
}
