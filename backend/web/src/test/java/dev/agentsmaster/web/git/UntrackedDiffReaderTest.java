package dev.agentsmaster.web.git;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Proof of {@link UntrackedDiffReader} against real files, because the patch it writes is what the panel
 * shows and a synthetic byte array would not prove the UTF-8 boundary, the no-newline marker or the
 * symlink mode.
 *
 * <p>Names Windows cannot create (TAB, LF, {@code *}, {@code :}) are declared unsupported there; on Linux
 * they are created for real.
 */
class UntrackedDiffReaderTest {

    private static final int BUDGET = 512 * 1024;
    private static final boolean WINDOWS =
        System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).startsWith("windows");

    private final UntrackedDiffReader reader = new UntrackedDiffReader();
    private Path repo;

    @BeforeAll static void requireGit() {
        assumeTrue(gitAvailable(), "git is not available on this machine");
    }

    @BeforeEach void createRepository() throws IOException {
        repo = Files.createTempDirectory("untracked-diff-reader-");
        git("init", "-q", ".");
        git("config", "user.email", "reader@example.com");
        git("config", "user.name", "Reader");
        git("config", "commit.gpgsign", "false");
        git("config", "core.autocrlf", "false");
    }

    @AfterEach void removeRepository() throws IOException {
        deleteTree(repo);
    }

    /** A new text file is a complete added-file patch: header, source, hunk and one '+' per line. */
    @Test void plainTextIsAnAddedPatch() throws IOException {
        write("new.txt", "one\ntwo\n");
        var indexBefore = gitOutput("ls-files", "-s");

        var result = reader.read(repo, "new.txt", BUDGET);

        assertTrue(result.text().contains("diff --git a/new.txt b/new.txt"), result.text());
        assertTrue(result.text().contains("new file mode 100644"), result.text());
        assertTrue(result.text().contains("--- /dev/null"), result.text());
        assertTrue(result.text().contains("+++ b/new.txt"), result.text());
        assertTrue(result.text().contains("@@ -0,0 +1,2 @@"), result.text());
        assertTrue(result.text().contains("+one\n+two\n"), result.text());
        assertFalse(result.binary());
        assertFalse(result.truncated());
        // Reading a patch must not stage the file or touch the index.
        assertEquals(indexBefore, gitOutput("ls-files", "-s"));
        assertEquals("", gitOutput("diff", "--cached", "--name-only"));
        assertEquals("?? new.txt\n", gitOutput("status", "--porcelain=v1", "--untracked-files=all"));
    }

    /** An empty new file has no hunk, but the added-file header must still be visible. */
    @Test void emptyFileStillHasItsHeader() throws IOException {
        write("empty.txt", "");

        var result = reader.read(repo, "empty.txt", BUDGET);

        assertTrue(result.text().startsWith("diff --git a/empty.txt b/empty.txt\n"), result.text());
        assertTrue(result.text().contains("new file mode 100644"), result.text());
        assertFalse(result.text().contains("@@"), result.text());
        assertFalse(result.binary());
        assertFalse(result.truncated());
    }

    /** A file without a final LF keeps git's marker instead of inventing a trailing line. */
    @Test void missingTrailingNewlineIsMarked() throws IOException {
        write("tail.txt", "one\ntwo");

        var result = reader.read(repo, "tail.txt", BUDGET);

        assertTrue(result.text().contains("@@ -0,0 +1,2 @@"), result.text());
        assertTrue(result.text().contains("+two\n\\ No newline at end of file"), result.text());
    }

    /** CRLF is content, not a line ending to normalise: the added lines keep their carriage returns. */
    @Test void crlfIsKeptInAddedLines() throws IOException {
        Files.write(repo.resolve("crlf.txt"), "one\r\ntwo\r\n".getBytes(StandardCharsets.UTF_8));

        var result = reader.read(repo, "crlf.txt", BUDGET);

        assertTrue(result.text().contains("+one\r\n+two\r\n"), result.text());
        assertFalse(result.text().contains("\\ No newline at end of file"), result.text());
    }

    /** The budget cuts at a complete line and never splits a UTF-8 character. */
    @Test void oversizedFileIsCutAtTheLastCompleteLine() throws IOException {
        var builder = new StringBuilder();
        for (int i = 0; i < 400; i++) builder.append("行 ").append(i).append(" content\n");
        write("big.txt", builder.toString());

        var result = reader.read(repo, "big.txt", 300);

        assertTrue(result.truncated());
        assertFalse(result.binary());
        assertTrue(result.text().getBytes(StandardCharsets.UTF_8).length <= 300, result.text());
        assertTrue(result.text().endsWith("\n"), result.text());
        assertFalse(result.text().contains("\uFFFD"), result.text());
        assertTrue(result.text().startsWith("diff --git"), result.text());
    }

    /** A NUL byte makes the file binary: a flag and no text, never control bytes in the panel. */
    @Test void binaryFileIsFlaggedWithNoText() throws IOException {
        Files.write(repo.resolve("blob.bin"), new byte[] {0, 1, 2, 3, 4});

        var result = reader.read(repo, "blob.bin", BUDGET);

        assertTrue(result.binary());
        assertEquals("", result.text());
        assertFalse(result.truncated());
    }

    /** A symlink is the link text at mode 120000; its target's bytes must never be read. */
    @Test void symlinkIsAddedWithMode120000WithoutFollowingIt() throws IOException {
        write("target.txt", "secret\n");
        var link = repo.resolve("link.txt");
        try {
            Files.createSymbolicLink(link, Path.of("target.txt"));
        } catch (IOException | UnsupportedOperationException denied) {
            if (!WINDOWS) throw new AssertionError("symlinks must work on this host", denied);
            assumeTrue(false, "host does not permit symlink creation: " + denied.getMessage());
            return;
        }

        var result = reader.read(repo, "link.txt", BUDGET);

        assertTrue(result.text().contains("new file mode 120000"), result.text());
        assertTrue(result.text().contains("+target.txt"), result.text());
        assertFalse(result.text().contains("secret"), result.text());
    }

    /**
     * An ancestor directory that is a symlink would make {@code out/secret.txt} resolve outside the project.
     * A display read must refuse that path instead of rendering another directory's file.
     */
    @Test void ancestorSymlinkCannotEscapeTheWorkTree() throws IOException {
        var outside = Files.createTempDirectory("untracked-outside-");
        var link = repo.resolve("out");
        try {
            Files.writeString(outside.resolve("secret.txt"), "outside\n", StandardCharsets.UTF_8);
            try {
                Files.createSymbolicLink(link, outside);
            } catch (IOException | UnsupportedOperationException denied) {
                if (!WINDOWS) throw new AssertionError("directory symlinks must work on this host", denied);
                assumeTrue(false, "host does not permit directory symlinks: " + denied.getMessage());
                return;
            }

            assertCode(ProjectGitException.Code.INVALID_PATH, () -> reader.read(repo, "out/secret.txt", BUDGET));
        } finally {
            try {
                Files.deleteIfExists(link);
            } catch (IOException ignored) {
                // Best effort; deleteTree below removes it on hosts that allow unlinking links.
            }
            deleteTree(outside);
        }
    }

    /**
     * On a POSIX host a newly created executable script is mode 100755, as git records it. Windows has no
     * POSIX mode bits, so the case is declared unsupported there rather than guessed from its executable
     * approximation.
     */
    @Test void executableScriptIsMode100755OnPosixHosts() throws IOException {
        var script = repo.resolve("run.sh");
        Files.writeString(script, "#!/bin/sh\necho hi\n", StandardCharsets.UTF_8);
        try {
            Files.setPosixFilePermissions(script,
                java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"));
        } catch (UnsupportedOperationException notPosix) {
            assumeTrue(false, "host has no POSIX mode bits");
            return;
        }

        var result = reader.read(repo, "run.sh", BUDGET);

        assertTrue(result.text().contains("new file mode 100755"), result.text());
        assertTrue(result.text().contains("+#!/bin/sh"), result.text());
    }

    /** A name with TAB is real on Linux; the header quotes it so the patch keeps its line structure. */
    @Test void tabInNameIsQuotedInTheHeader() throws IOException {
        assumeFalse(WINDOWS, "Windows cannot create a TAB in a file name");
        write("tab\tname.txt", "one\n");

        var result = reader.read(repo, "tab\tname.txt", BUDGET);

        assertTrue(result.text().contains("tab\\tname.txt"), result.text());
        assertTrue(result.text().contains("+one"), result.text());
    }

    /** A file deleted between selection and read yields no content at all, not a fabricated patch. */
    @Test void fileRemovedDuringReadIsReported() throws IOException {
        write("gone.txt", "created\n");
        Files.delete(repo.resolve("gone.txt"));

        var result = reader.read(repo, "gone.txt", BUDGET);

        assertEquals("", result.text());
        assertFalse(result.binary());
        assertFalse(result.truncated());
        assertFalse(Files.exists(repo.resolve("gone.txt")));
    }

    /** The reader shares the diff path rules: nothing may escape the work tree or be NUL. */
    @Test void escapingAndNulPathsAreRejected() {
        var reader = this.reader;
        assertCode(ProjectGitException.Code.INVALID_PATH, () -> reader.read(repo, "", BUDGET));
        assertCode(ProjectGitException.Code.INVALID_PATH, () -> reader.read(repo, "../escape.txt", BUDGET));
        assertCode(ProjectGitException.Code.INVALID_PATH, () -> reader.read(repo, "a\u0000b.txt", BUDGET));
        assertCode(ProjectGitException.Code.INVALID_PATH, () -> reader.read(repo, "/etc/passwd", BUDGET));
    }

    private void assertCode(ProjectGitException.Code expected, Runnable call) {
        var thrown = assertThrows(ProjectGitException.class, call::run);
        assertEquals(expected, thrown.code(), thrown.getMessage());
    }

    private void write(String name, String content) throws IOException {
        Files.writeString(repo.resolve(name), content, StandardCharsets.UTF_8);
    }

    private String gitOutput(String... arguments) {
        var argv = new ArrayList<String>();
        argv.add("git");
        argv.add("-C");
        argv.add(repo.toString());
        argv.addAll(List.of(arguments));
        try {
            var process = new ProcessBuilder(argv).redirectErrorStream(true).start();
            var output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (!process.waitFor(30, TimeUnit.SECONDS) || process.exitValue() != 0) {
                throw new IllegalStateException("git " + List.of(arguments) + " failed: " + output);
            }
            return output;
        } catch (IOException e) {
            throw new IllegalStateException("cannot run git", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while running git", e);
        }
    }

    private void git(String... arguments) {
        gitOutput(arguments);
    }

    private static boolean gitAvailable() {
        try {
            var process = new ProcessBuilder("git", "--version").redirectErrorStream(true).start();
            process.getInputStream().readAllBytes();
            return process.waitFor(10, TimeUnit.SECONDS) && process.exitValue() == 0;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static void deleteTree(Path root) {
        if (root == null || !Files.exists(root)) return;
        try (var walk = Files.walk(root)) {
            for (var path : walk.sorted(Comparator.reverseOrder()).toList()) {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException denied) {
                    if (path.toFile().setWritable(true)) {
                        try {
                            Files.deleteIfExists(path);
                        } catch (IOException ignored) {
                            // Best effort: a leftover temp directory must not fail a green test.
                        }
                    }
                }
            }
        } catch (IOException ignored) {
            // Best effort, as above.
        }
    }
}
