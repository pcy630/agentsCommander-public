package dev.agentsmaster.web.git;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Proof of {@link ProjectGitService} against real repositories: the service is mostly process plumbing plus a
 * cache, and both only show their seams under a real git.
 *
 * <p>The cache tests use a {@link MutableClock} instead of sleeping, so "the TTL expired" is an assertion
 * rather than a timing race.
 */
class ProjectGitServiceTest {

    private static final UUID CONVERSATION = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID OTHER = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final Instant START = Instant.parse("2026-10-21T09:00:00Z");
    /** The host decides which names exist at all; the LF case is skipped there, never passed on a no-op. */
    private static final boolean WINDOWS =
        System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).startsWith("windows");

    private final Map<UUID, Path> mapping = new HashMap<>();
    private Path repo;
    private Path plain;

    @BeforeAll static void requireGit() {
        assumeTrue(gitAvailable(), "git is not available on this machine");
    }

    @BeforeEach void createRepository() throws IOException {
        repo = Files.createTempDirectory("project-git-service-");
        plain = Files.createTempDirectory("project-git-service-plain-");
        mapping.put(CONVERSATION, repo);
        git(repo, "init", "-q", ".");
        git(repo, "config", "user.email", "service@example.com");
        git(repo, "config", "user.name", "Service");
        git(repo, "config", "commit.gpgsign", "false");
        git(repo, "config", "core.autocrlf", "false");
        write(repo, "tracked.txt", "one\n");
        commit(repo, "initial");
    }

    @AfterEach void removeDirectories() throws IOException {
        deleteTree(repo);
        deleteTree(plain);
    }

    /** A repository that matches HEAD reports nothing and says so. */
    @Test void cleanRepositoryIsClean() {
        var status = service().status(CONVERSATION);

        assertTrue(status.clean(), status.changes().toString());
        assertTrue(status.changes().isEmpty());
        assertNotNull(status.head());
        assertEquals(40, status.head().length());
        assertEquals(1, status.revision());
        assertEquals(START, status.observedAt());
    }

    /** A work tree edit and an untracked file are two entries, with the sides git reported. */
    @Test void modifiedAndUntrackedAreReported() throws IOException {
        write(repo, "tracked.txt", "one\ntwo\n");
        write(repo, "new file.txt", "hello\n");

        var status = service().status(CONVERSATION);

        assertFalse(status.clean());
        assertEquals(2, status.changes().size());
        var modified = change(status, "tracked.txt");
        assertEquals(GitChangeKind.MODIFIED, modified.kind());
        assertEquals('.', modified.staged());
        assertEquals('M', modified.unstaged());
        var untracked = change(status, "new file.txt");
        assertEquals(GitChangeKind.UNTRACKED, untracked.kind());
        assertEquals('?', untracked.staged());
    }

    /** A staged edit is 'M' on the index side and no longer in the work tree diff. */
    @Test void stagedEditMovesToTheIndexSide() throws IOException {
        write(repo, "tracked.txt", "one\nstaged\n");
        git(repo, "add", "tracked.txt");

        var change = change(service().status(CONVERSATION), "tracked.txt");

        assertEquals('M', change.staged());
        assertEquals('.', change.unstaged());
    }

    /**
     * The integration case the parser cannot prove on its own: real git really does emit the rename as a
     * type-2 record whose original path is a separate token, and a non-ASCII name really does arrive raw.
     */
    @Test void renameDeleteAndNonAsciiNamesComeFromRealGit() throws IOException {
        write(repo, "doomed.txt", "gone\n");
        commit(repo, "second");
        git(repo, "mv", "tracked.txt", "renamed.txt");
        git(repo, "rm", "-q", "doomed.txt");
        write(repo, "中文 名.txt", "内容\n");

        var status = service().status(CONVERSATION);

        var renamed = change(status, "renamed.txt");
        assertEquals(GitChangeKind.RENAMED, renamed.kind());
        assertEquals("tracked.txt", renamed.originalPath());
        assertEquals(GitChangeKind.DELETED, change(status, "doomed.txt").kind());
        assertEquals(GitChangeKind.UNTRACKED, change(status, "中文 名.txt").kind());
    }

    /** No commits yet is a normal state: no HEAD, no revision, but the status still answers. */
    @Test void unbornRepositoryHasNoHead() throws IOException {
        var unborn = Files.createTempDirectory("project-git-service-unborn-");
        try {
            git(unborn, "init", "-q", ".");
            write(unborn, "first.txt", "one\n");
            mapping.put(CONVERSATION, unborn);

            var status = service().status(CONVERSATION);

            assertNull(status.head());
            assertEquals(0, status.revision());
            assertEquals(GitChangeKind.UNTRACKED, change(status, "first.txt").kind());
            assertFalse(status.clean());
        } finally {
            deleteTree(unborn);
        }
    }

    @Test void aRepositoryBeforeItsFirstCommitStillHasARealIndex() throws IOException {
        var unborn = Files.createTempDirectory("project-git-service-index-");
        try {
            git(unborn, "init", "-q", ".");
            write(unborn, "first.txt", "staged bytes\n");
            git(unborn, "add", "first.txt");
            write(unborn, "first.txt", "different disk bytes\n");
            mapping.put(CONVERSATION, unborn);
            var service = service();
            var status = service.status(CONVERSATION);
            assertNull(status.head());
            assertEquals('A', change(status, "first.txt").staged());
            assertEquals('M', change(status, "first.txt").unstaged());
            assertTrue(service.diff(CONVERSATION, "first.txt", true).text().contains("+staged bytes"));
            assertFalse(service.diff(CONVERSATION, "first.txt", true).text().contains("+different disk bytes"));
            assertTrue(service.diff(CONVERSATION, "first.txt", false).text().contains("+different disk bytes"));
        } finally { deleteTree(unborn); }
    }

    /** A directory that is not a repository is a stated condition, not an exception leaking from git. */
    @Test void nonRepositoryDirectoryIsReported() {
        mapping.put(CONVERSATION, plain);

        assertCode(ProjectGitException.Code.NOT_A_REPOSITORY, () -> service().status(CONVERSATION));
    }

    /** A conversation without a directory, or with one that no longer exists, is the same answer. */
    @Test void missingDirectoryIsReported() {
        assertCode(ProjectGitException.Code.NOT_A_REPOSITORY, () -> service().status(OTHER));

        mapping.put(CONVERSATION, plain.resolve("does-not-exist"));
        assertCode(ProjectGitException.Code.NOT_A_REPOSITORY, () -> service().status(CONVERSATION));
    }

    /** Inside the TTL the snapshot is reused: the second call must not re-read the tree. */
    @Test void cacheServesAWarmSnapshotAndInvalidateDropsIt() throws IOException {
        var clock = new MutableClock(START);
        var service = new ProjectGitService(mapping::get, Duration.ofHours(1), clock);
        write(repo, "first.txt", "one\n");
        var first = service.status(CONVERSATION);
        assertEquals(1, first.changes().size());

        write(repo, "second.txt", "two\n");
        var second = service.status(CONVERSATION);
        assertEquals(1, second.changes().size(), "a warm cache must not see the new file");
        assertEquals(first.observedAt(), second.observedAt());

        service.invalidate(CONVERSATION);
        var third = service.status(CONVERSATION);
        assertEquals(2, third.changes().size(), "invalidate must force a re-read");
    }

    /** Past the TTL the entry is stale even without an invalidate, which is what keeps the panel live. */
    @Test void cacheExpiresAfterTheTtl() throws IOException {
        var clock = new MutableClock(START);
        var service = new ProjectGitService(mapping::get, Duration.ofSeconds(1), clock);
        write(repo, "first.txt", "one\n");
        assertEquals(1, service.status(CONVERSATION).changes().size());

        write(repo, "second.txt", "two\n");
        clock.advance(Duration.ofMillis(500));
        assertEquals(1, service.status(CONVERSATION).changes().size(), "still inside the TTL");

        clock.advance(Duration.ofSeconds(1));
        var refreshed = service.status(CONVERSATION);
        assertEquals(2, refreshed.changes().size());
        assertEquals(clock.instant(), refreshed.observedAt());
    }

    /** Two conversations on one directory share nothing; invalidateAll drops both. */
    @Test void invalidateAllDropsEveryConversation() throws IOException {
        mapping.put(OTHER, repo);
        var service = service();
        assertEquals(0, service.status(CONVERSATION).changes().size());
        assertEquals(0, service.status(OTHER).changes().size());

        write(repo, "new.txt", "one\n");
        assertEquals(0, service.status(CONVERSATION).changes().size());

        service.invalidateAll();
        assertEquals(1, service.status(CONVERSATION).changes().size());
        assertEquals(1, service.status(OTHER).changes().size());
    }

    /** The diff is not cached, so it reflects a write made after the status was read. */
    @Test void diffIsNotCached() throws IOException {
        write(repo, "tracked.txt", "one\ntwo\n");
        var service = service();
        service.status(CONVERSATION);

        write(repo, "tracked.txt", "one\ntwo\nthree\n");
        var diff = service.diff(CONVERSATION, "tracked.txt", false);

        assertEquals("tracked.txt", diff.path());
        assertFalse(diff.staged());
        assertTrue(diff.text().contains("+three"), diff.text());
        assertFalse(diff.binary());
        assertFalse(diff.truncated());
    }

    /** The staged flag reaches the command: after `git add` the work tree diff is empty. */
    @Test void diffHonoursTheStagedFlag() throws IOException {
        write(repo, "tracked.txt", "one\ntwo\n");
        git(repo, "add", "tracked.txt");
        var service = service();

        assertTrue(service.diff(CONVERSATION, "tracked.txt", true).text().contains("+two"));
        assertEquals("", service.diff(CONVERSATION, "tracked.txt", false).text());
    }

    /** diff validates the directory first, so a broken project reports the same code as status. */
    @Test void diffReportsAMissingRepository() {
        mapping.put(CONVERSATION, plain);

        assertCode(ProjectGitException.Code.NOT_A_REPOSITORY,
            () -> service().diff(CONVERSATION, "tracked.txt", false));
    }

    /** A path that could escape the repository never reaches git. */
    @Test void diffRejectsAnEscapingPath() {
        var service = service();

        assertCode(ProjectGitException.Code.INVALID_PATH,
            () -> service.diff(CONVERSATION, "../../etc/passwd", false));
        assertCode(ProjectGitException.Code.INVALID_PATH, () -> service.diff(CONVERSATION, "", false));
    }

    /**
     * A project registered on a subdirectory of its repository: git names every path from the work tree
     * root, the panel names them from the directory the user registered, and the panel feeds a status path
     * straight back into the diff route. Every class of change has to survive that round trip, and a change
     * outside the registered directory must not be shown at all.
     */
    @Test void subdirectoryStatusPathsRoundTripToDiff() throws IOException {
        var sub = Files.createDirectory(repo.resolve("sub"));
        // Seeded before the single commit, so every entry below is a change against a known baseline.
        write(sub, "tracked.txt", "one\n");
        write(sub, "staged.txt", "one\n");
        write(sub, "deleted.txt", "one\n");
        write(sub, "a.txt", "plain\n");
        write(sub, "[a].txt", "bracket\n");
        write(sub, "with space.txt", "space\n");
        write(sub, "rename-me.txt", "same\n");
        write(repo, "outside-modified.txt", "one\n");
        commit(repo, "subtree");

        // The four classes, one file each, plus the glob-collision pair, a name with a space and a rename.
        write(sub, "tracked.txt", "one\ntracked\n");
        write(sub, "staged.txt", "one\nstaged\n");
        git(repo, "add", "sub/staged.txt");
        Files.delete(sub.resolve("deleted.txt"));
        write(sub, "new untracked.txt", "untracked\n");
        write(sub, "a.txt", "plain\nplain\n");
        write(sub, "[a].txt", "bracket\nbracket\n");
        write(sub, "with space.txt", "space\nspace\n");
        git(repo, "mv", "sub/rename-me.txt", "sub/renamed.txt");
        // Outside the registered directory: a tracked and an untracked change the project must not show.
        write(repo, "outside-modified.txt", "one\noutside\n");
        write(repo, "outside-new.txt", "outside\n");

        mapping.put(CONVERSATION, sub);
        var service = service();
        var status = service.status(CONVERSATION);
        var paths = status.changes().stream().map(GitChange::path).toList();

        // Exactly the eight changes inside the directory, named the way the panel will ask for them.
        assertEquals(8, status.changes().size(), paths.toString());
        assertTrue(paths.containsAll(List.of("tracked.txt", "staged.txt", "deleted.txt", "new untracked.txt",
            "a.txt", "[a].txt", "with space.txt", "renamed.txt")), paths.toString());
        assertTrue(paths.stream().noneMatch(path -> path.startsWith("sub/")), paths.toString());
        assertEquals("rename-me.txt", change(status, "renamed.txt").originalPath(),
            "the old name of a rename belongs to the same vocabulary as the new one");

        // The round trip the defect broke: the path status returned, unchanged, is a valid diff argument.
        for (var change : status.changes()) {
            // An untracked file has no index side, so its patch is the work tree one by definition.
            var staged = change.kind() != GitChangeKind.UNTRACKED && change.staged() != '.';
            var patch = service.diff(CONVERSATION, change.path(), staged).text();
            assertFalse(patch.isEmpty(), change.path() + " returned no patch for staged=" + staged);
            assertEquals(1, occurrences(patch, "diff --git"), change.path() + ": " + patch);
            assertTrue(patch.contains(change.path()), change.path() + ": " + patch);
        }

        // Each class still answers with what it is, not merely with something.
        assertTrue(service.diff(CONVERSATION, "tracked.txt", false).text().contains("+tracked"));
        assertTrue(service.diff(CONVERSATION, "staged.txt", true).text().contains("+staged"));
        assertEquals("", service.diff(CONVERSATION, "staged.txt", false).text(),
            "a staged edit is not also a work tree edit");
        assertTrue(service.diff(CONVERSATION, "deleted.txt", false).text().contains("deleted file mode 100644"));
        assertTrue(service.diff(CONVERSATION, "new untracked.txt", false).text().contains("+untracked"));

        // A bracket is a glob by default: each of the two files must answer with its own patch only.
        var bracket = service.diff(CONVERSATION, "[a].txt", false).text();
        var plain = service.diff(CONVERSATION, "a.txt", false).text();
        assertTrue(bracket.contains("b/sub/[a].txt"), bracket);
        assertFalse(bracket.contains("b/sub/a.txt"), bracket);
        assertTrue(plain.contains("b/sub/a.txt"), plain);
        assertFalse(plain.contains("[a].txt"), plain);

        // The prefix confines the request as well: a neighbouring file, and a path that climbs out of the
        // registered directory, cannot reach the files that live there.
        assertEquals("", service.diff(CONVERSATION, "outside-modified.txt", false).text());
        assertCode(ProjectGitException.Code.INVALID_PATH,
            () -> service.diff(CONVERSATION, "../outside-modified.txt", false));
        assertCode(ProjectGitException.Code.INVALID_PATH, () -> service.diff(CONVERSATION, "", false));
    }

    /**
     * LF is a legal file-name character on Linux and has to survive both halves of the round trip. Windows
     * cannot create such a name, so the case is skipped there instead of being replaced by a name that would
     * not exercise the same parsing.
     */
    @Test void subdirectoryPathWithNewlineRoundTripsOnLinux() throws IOException {
        assumeFalse(WINDOWS, "Windows cannot create a file name containing LF");
        var sub = Files.createDirectory(repo.resolve("sub"));
        var name = "line\nbreak.txt";
        write(sub, name, "one\n");
        commit(repo, "lf name");
        write(sub, name, "one\ntwo\n");

        mapping.put(CONVERSATION, sub);
        var service = service();

        assertEquals(name, change(service.status(CONVERSATION), name).path());
        assertTrue(service.diff(CONVERSATION, name, false).text().contains("+two"));
    }

    private ProjectGitService service() {
        return new ProjectGitService(mapping::get, Duration.ofHours(1), new MutableClock(START));
    }

    private static GitChange change(GitStatus status, String path) {
        var found = status.changes().stream().filter(c -> c.path().equals(path)).findFirst();
        assertTrue(found.isPresent(), () -> "no change for " + path + " in " + status.changes());
        return found.get();
    }

    private static void assertCode(ProjectGitException.Code expected, Runnable call) {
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

    private static void write(Path root, String name, String content) throws IOException {
        Files.writeString(root.resolve(name), content, StandardCharsets.UTF_8);
    }

    private static void commit(Path root, String message) {
        git(root, "add", "-A");
        git(root, "commit", "-q", "-m", message);
    }

    private static void git(Path root, String... arguments) {
        var argv = new ArrayList<String>();
        argv.add("git");
        argv.add("-C");
        argv.add(root.toString());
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

    /** A clock the test moves by hand, so TTL expiry is deterministic instead of a sleep. */
    private static final class MutableClock extends Clock {
        private volatile Instant now;

        MutableClock(Instant start) {
            this.now = start;
        }

        void advance(Duration by) {
            now = now.plus(by);
        }

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }

        @Override public Clock withZone(ZoneId zone) { return this; }

        @Override public Instant instant() { return now; }
    }
}
