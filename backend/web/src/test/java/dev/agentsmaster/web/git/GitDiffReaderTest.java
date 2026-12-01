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
 * Proof of {@link GitDiffReader} against a real repository, because the thing under test is git's own output
 * and a stubbed stream would prove nothing about {@code --no-ext-diff}, {@code --} handling or binary
 * detection.
 *
 * <p>The suite skips itself when git is absent instead of failing: these are development-machine tests, and a
 * build host without git should not turn a missing tool into a red build.
 */
class GitDiffReaderTest {

    private static final int BUDGET = 512 * 1024;
    /** The host decides which names exist at all; assertions for the other OS are recorded, not faked. */
    private static final boolean WINDOWS =
        System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).startsWith("windows");

    private final GitDiffReader reader = new GitDiffReader();
    private Path repo;

    @BeforeAll static void requireGit() {
        assumeTrue(gitAvailable(), "git is not available on this machine");
    }

    @BeforeEach void createRepository() throws IOException {
        repo = Files.createTempDirectory("git-diff-reader-");
        git("init", "-q", ".");
        git("config", "user.email", "reader@example.com");
        git("config", "user.name", "Reader");
        git("config", "commit.gpgsign", "false");
        // Without this a Windows checkout would convert the fixtures and the patch text would not match.
        git("config", "core.autocrlf", "false");
    }

    @AfterEach void removeRepository() throws IOException {
        deleteTree(repo);
    }

    /** A one-line edit produces a patch whose body carries the new content. */
    @Test void workTreeModificationIsAPatch() throws IOException {
        write("notes.txt", "one\n");
        commit("initial");
        write("notes.txt", "one\ntwo\n");

        var result = reader.read(repo, "notes.txt", false, BUDGET);

        assertTrue(result.text().contains("diff --git a/notes.txt b/notes.txt"), result.text());
        assertTrue(result.text().contains("+two"), result.text());
        assertFalse(result.binary());
        assertFalse(result.truncated());
    }

    /**
     * {@code staged} selects the index diff. The same edit must show up when staged and disappear from the
     * work tree diff, otherwise the two tabs of the panel would show the same patch.
     */
    @Test void stagedSelectsTheIndexDiff() throws IOException {
        write("notes.txt", "one\n");
        commit("initial");
        write("notes.txt", "one\ntwo\n");
        git("add", "notes.txt");

        var staged = reader.read(repo, "notes.txt", true, BUDGET);
        var unstaged = reader.read(repo, "notes.txt", false, BUDGET);

        assertTrue(staged.text().contains("+two"), staged.text());
        assertEquals("", unstaged.text());
        assertFalse(unstaged.binary());
    }

    /** No change means no patch and no flags; the parent shows "no diff" rather than an empty box. */
    @Test void unchangedFileIsAnEmptyResult() throws IOException {
        write("notes.txt", "one\n");
        commit("initial");

        var result = reader.read(repo, "notes.txt", false, BUDGET);

        assertEquals("", result.text());
        assertFalse(result.binary());
        assertFalse(result.truncated());
    }

    /** A binary file is reported as a flag with no text, never as a patch full of control bytes. */
    @Test void binaryFileIsFlaggedAndTextIsEmpty() throws IOException {
        Files.write(repo.resolve("blob.bin"), new byte[] {0, 1, 2, 3, 4, 5});
        commit("binary");
        Files.write(repo.resolve("blob.bin"), new byte[] {0, 9, 9, 9, 4, 5});

        var result = reader.read(repo, "blob.bin", false, BUDGET);

        assertTrue(result.binary(), "git should call this binary");
        assertEquals("", result.text());
        assertFalse(result.truncated());
    }

    /**
     * The cut lands on the last complete line: a byte budget that lands mid-line must not hand the panel a
     * half line, and a multi-byte character must not become a replacement glyph.
     */
    @Test void oversizedPatchIsCutAtTheLastCompleteLine() throws IOException {
        write("big.txt", "line 0\n");
        commit("initial");
        var builder = new StringBuilder();
        for (int i = 0; i < 400; i++) builder.append("行 ").append(i).append(" content\n");
        write("big.txt", builder.toString());

        var result = reader.read(repo, "big.txt", false, 300);

        assertTrue(result.truncated());
        assertFalse(result.binary());
        assertTrue(result.text().length() <= 300, "cut must stay inside the budget");
        assertTrue(result.text().endsWith("\n"), "cut must end on a line boundary");
        assertFalse(result.text().contains("\uFFFD"), "cut must not split a UTF-8 character");
        assertTrue(result.text().startsWith("diff --git"));
    }

    /** A budget larger than the patch reports nothing missing. */
    @Test void patchInsideTheBudgetIsNotTruncated() throws IOException {
        write("notes.txt", "one\n");
        commit("initial");
        write("notes.txt", "one\ntwo\n");

        var result = reader.read(repo, "notes.txt", false, 4096);

        assertFalse(result.truncated());
        assertTrue(result.text().contains("+two"));
    }

    /**
     * The path goes after {@code --}, so a file whose name starts with a dash is a path and not a flag. Without
     * that separator git would read it as an option and the request would fail.
     */
    @Test void dashPrefixedPathIsPassedAfterTheSeparator() throws IOException {
        write("--weird.txt", "one\n");
        commit("initial");
        write("--weird.txt", "one\ntwo\n");

        var result = reader.read(repo, "--weird.txt", false, BUDGET);

        assertFalse(result.binary());
        assertTrue(result.text().contains("+two"), result.text());
        assertTrue(result.text().contains("--weird.txt"), result.text());
    }

    /** {@code core.quotepath=false}: a non-ASCII path appears as itself, so the panel can match it by name. */
    @Test void nonAsciiPathIsNotQuoted() throws IOException {
        write("说明 文档.txt", "一\n");
        commit("initial");
        write("说明 文档.txt", "一\n二\n");

        var result = reader.read(repo, "说明 文档.txt", false, BUDGET);

        assertTrue(result.text().contains("说明 文档.txt"), result.text());
        assertTrue(result.text().contains("+二"), result.text());
    }

    /**
     * A path that could escape the work tree is refused before a process is even started. NUL is the one
     * character no host accepts. What counts as absolute follows the host: {@code C:/windows} is a drive
     * path on Windows and an ordinary relative name with a colon on Linux; {@code /etc/passwd} is rooted on
     * both.
     */
    @Test void escapingOrAbsolutePathsAreRejectedByHostRules() {
        assertCode(ProjectGitException.Code.INVALID_PATH, () -> reader.read(repo, "", false, BUDGET));
        assertCode(ProjectGitException.Code.INVALID_PATH, () -> reader.read(repo, "../escape.txt", false, BUDGET));
        assertCode(ProjectGitException.Code.INVALID_PATH, () -> reader.read(repo, "a/../../b.txt", false, BUDGET));
        assertCode(ProjectGitException.Code.INVALID_PATH, () -> reader.read(repo, "a\u0000b.txt", false, BUDGET));
        assertCode(ProjectGitException.Code.INVALID_PATH, () -> reader.read(repo, "/etc/passwd", false, BUDGET));
        if (WINDOWS) {
            assertCode(ProjectGitException.Code.INVALID_PATH, () -> reader.read(repo, "C:/windows", false, BUDGET));
            assertCode(ProjectGitException.Code.INVALID_PATH, () -> reader.read(repo, "\\\\server\\share\\x", false, BUDGET));
            assertCode(ProjectGitException.Code.INVALID_PATH, () -> reader.read(repo, "\\root\\x", false, BUDGET));
        } else {
            assertEquals("", reader.read(repo, "C:/windows", false, BUDGET).text());
        }
    }

    /**
     * Names the host itself cannot represent are rejected there, not silently treated as missing: Windows
     * disallows TAB, LF, {@code *} and {@code :} in a name, while Linux keeps them as real characters.
     */
    @Test void hostIllegalNamesAreRejectedWhereTheOsForbidsThem() {
        if (WINDOWS) {
            assertCode(ProjectGitException.Code.INVALID_PATH, () -> reader.read(repo, "tab\tname.txt", false, BUDGET));
            assertCode(ProjectGitException.Code.INVALID_PATH, () -> reader.read(repo, "line\nbreak.txt", false, BUDGET));
            assertCode(ProjectGitException.Code.INVALID_PATH, () -> reader.read(repo, "*.txt", false, BUDGET));
            assertCode(ProjectGitException.Code.INVALID_PATH, () -> reader.read(repo, ":(glob)*", false, BUDGET));
            assertCode(ProjectGitException.Code.INVALID_PATH, () -> reader.read(repo, ":(exclude)a.txt", false, BUDGET));
        } else {
            // Legal characters, no such file: nothing to show, but not a path error.
            assertEquals("", reader.read(repo, "tab\tname.txt", false, BUDGET).text());
            assertEquals("", reader.read(repo, "line\nbreak.txt", false, BUDGET).text());
        }
    }

    /**
     * Brackets are a glob in git's default pathspec language: selecting {@code [a].txt} used to return the
     * patch of {@code a.txt} and never the selected file. The literal pathspec makes the name a name.
     */
    @Test void literalBracketsDoNotMatchOtherFile() throws IOException {
        write("a.txt", "plain\n");
        write("[a].txt", "bracket\n");
        commit("initial");
        write("a.txt", "plain\nchanged\n");
        write("[a].txt", "bracket\nchanged\n");

        var bracket = reader.read(repo, "[a].txt", false, BUDGET);
        var plain = reader.read(repo, "a.txt", false, BUDGET);

        assertTrue(bracket.text().contains("b/[a].txt"), bracket.text());
        assertFalse(bracket.text().contains("diff --git a/a.txt b/a.txt"), bracket.text());
        assertEquals(1, occurrences(bracket.text(), "diff --git"), bracket.text());
        assertTrue(plain.text().contains("b/a.txt"), plain.text());
        assertFalse(plain.text().contains("[a].txt"), plain.text());
    }

    /**
     * Linux has real files whose names are globs, magic prefixes, or contain control characters. Each must
     * be read as itself. Windows cannot create these names, so the case is declared unsupported there
     * rather than replaced by a name that does not exercise the literal pathspec.
     */
    @Test void literalSpecialNamesStayLiteralOnLinux() throws IOException {
        assumeFalse(WINDOWS, "Windows cannot create '*', ':', LF or TAB in a file name");

        var star = "*.txt";
        var magic = ":(glob)*";
        var colon = ":colon.txt";
        var tab = "tab\tname.txt";
        var lf = "line\nbreak.txt";
        var names = List.of(star, magic, colon, tab, lf);
        write("a.txt", "plain\n");
        for (var name : names) write(name, "one\n");
        commit("initial");
        write("a.txt", "plain\nchanged\n");
        for (var name : names) write(name, "one\ntwo\n");

        for (var name : names) {
            var result = reader.read(repo, name, false, BUDGET);
            assertEquals(1, occurrences(result.text(), "diff --git"), name + ": " + result.text());
            assertFalse(result.text().contains("a/a.txt"), name + ": " + result.text());
            assertTrue(result.text().contains("+two"), name + ": " + result.text());
        }
    }

    /** A name with a leading space is a different file; no layer may trim the request. */
    @Test void pathIsNotTrimmed() throws IOException {
        write(" leading.txt", "one\n");
        commit("initial");
        write(" leading.txt", "one\ntwo\n");

        var result = reader.read(repo, " leading.txt", false, BUDGET);

        assertTrue(result.text().contains("+two"), result.text());
        assertTrue(result.text().contains("b/ leading.txt"), result.text());
    }

    /**
     * Classification is the index's answer, not the panel's guess: a deletion is still tracked, a new file
     * is untracked, and a name nobody knows is missing.
     */
    @Test void classificationFollowsTheIndex() throws IOException {
        write("tracked.txt", "one\n");
        commit("initial");
        write("new.txt", "created\n");
        Files.delete(repo.resolve("tracked.txt"));

        assertEquals(GitDiffReader.FileKind.TRACKED, reader.classify(repo, "tracked.txt"));
        assertEquals(GitDiffReader.FileKind.UNTRACKED, reader.classify(repo, "new.txt"));
        assertEquals(GitDiffReader.FileKind.MISSING, reader.classify(repo, "absent.txt"));
        assertFalse(reader.read(repo, "new.txt", false, BUDGET).text().isEmpty());
        assertEquals("", reader.read(repo, "absent.txt", false, BUDGET).text());
    }

    /** A tracked deletion still goes through git diff, not the untracked reader. */
    @Test void trackedDeletionStillShowsDiff() throws IOException {
        write("gone.txt", "one\n");
        commit("initial");
        Files.delete(repo.resolve("gone.txt"));

        var result = reader.read(repo, "gone.txt", false, BUDGET);

        assertEquals(GitDiffReader.FileKind.TRACKED, reader.classify(repo, "gone.txt"));
        assertTrue(result.text().contains("deleted file mode 100644"), result.text());
        assertTrue(result.text().contains("-one"), result.text());
        assertFalse(result.binary());
    }

    /**
     * {@code git rm} removes the path from the index and the work tree, but the staged diff still exists
     * between HEAD and the index. The staged side therefore cannot be decided from current existence.
     */
    @Test void stagedDeletionStillShowsDiff() throws IOException {
        write("removed.txt", "one\n");
        commit("initial");
        git("rm", "--", "removed.txt");

        var staged = reader.read(repo, "removed.txt", true, BUDGET);
        var worktree = reader.read(repo, "removed.txt", false, BUDGET);

        assertEquals(GitDiffReader.FileKind.MISSING, reader.classify(repo, "removed.txt"));
        assertTrue(staged.text().contains("deleted file mode 100644"), staged.text());
        assertTrue(staged.text().contains("-one"), staged.text());
        assertEquals("", worktree.text());
    }

    /** An untracked file has no index side, so the staged tab must stay empty for it. */
    @Test void untrackedStagedIsEmpty() throws IOException {
        write("new.txt", "created\n");

        var worktree = reader.read(repo, "new.txt", false, BUDGET);
        var staged = reader.read(repo, "new.txt", true, BUDGET);

        assertTrue(worktree.text().contains("+created"), worktree.text());
        assertEquals("", staged.text());
        assertFalse(staged.binary());
        assertFalse(staged.truncated());
    }

    /** git itself failing is UNAVAILABLE: the caller cannot fix it, but it must not look like "no change". */
    @Test void gitFailureIsUnavailable() throws IOException {
        // No repository at all: `git diff` exits non-zero with "not a git repository".
        var plain = Files.createTempDirectory("git-diff-reader-plain-");
        try {
            assertCode(ProjectGitException.Code.UNAVAILABLE, () -> reader.read(plain, "notes.txt", false, BUDGET));
        } finally {
            deleteTree(plain);
        }
    }

    private void assertCode(ProjectGitException.Code expected, Runnable call) {
        var thrown = assertThrows(ProjectGitException.class, call::run);
        assertEquals(expected, thrown.code(), thrown.getMessage());
    }

    private static int occurrences(String haystack, String needle) {
        int count = 0;
        for (int at = haystack.indexOf(needle); at >= 0; at = haystack.indexOf(needle, at + needle.length())) {
            count++;
        }
        return count;
    }

    private void write(String name, String content) throws IOException {
        Files.writeString(repo.resolve(name), content, StandardCharsets.UTF_8);
    }

    private void commit(String message) {
        git("add", "-A");
        git("commit", "-q", "-m", message);
    }

    private void git(String... arguments) {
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
        } catch (IOException e) {
            throw new IllegalStateException("cannot run git", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while running git", e);
        }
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
                    // Windows keeps loose git objects read-only, and a read-only file cannot be unlinked.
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
