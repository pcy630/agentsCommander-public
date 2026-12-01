package dev.agentsmaster.web.git;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The git surface of one conversation's project: its status and one file's patch.
 *
 * <p>Reads are cached for a short TTL because the changes panel polls, and every poll would otherwise spawn
 * four git processes per open conversation. The cache holds <em>status only</em>: a diff is fetched on demand
 * and never cached, because showing a stale patch is worse than paying for a fresh one. {@link #invalidate}
 * exists for the moments the caller knows better than the clock — after the agent wrote files, after a
 * commit, when a task ended — and it drops that conversation's status entry (a diff has nothing to drop).
 *
 * <p><b>Path vocabulary.</b> Both reads speak paths relative to the directory the project was registered
 * on. That directory may be a subdirectory of the repository, while git names everything from the work tree
 * root, so the translation happens in {@link Registration} on the way in and out of every call. Without it
 * the panel would send back the path status gave it and get an empty patch, because the same string would
 * name a second, nested directory.
 *
 * <p>Nothing here creates a job, a row or a file: the whole class is a thin, bounded shell around git, so a
 * conversation with a broken repository reports that instead of blocking the panel.
 */
public final class ProjectGitService {

    /** Where the changes panel stops listing; beyond this the snapshot is marked truncated, never clean. */
    private static final int MAX_STATUS_BYTES = 8 * 1024 * 1024;
    private static final int MAX_STATUS_CHANGES = 2_000;
    private static final int MAX_DIFF_BYTES = 512 * 1024;
    private static final Duration STATUS_TIMEOUT = Duration.ofSeconds(10);
    /** Metadata commands only read a ref, so they get a shorter rope than a full status walk. */
    private static final Duration METADATA_TIMEOUT = Duration.ofSeconds(5);
    private static final int METADATA_LIMIT = 8 * 1024;

    private final ProjectDirectories directories;
    private final GitDiffReader diffReader;
    private final Duration cacheTtl;
    private final Clock clock;
    private final ConcurrentHashMap<UUID, Cached> cache = new ConcurrentHashMap<>();

    /** Production wiring: status is reused for one second, which absorbs a poll without hiding a write. */
    public ProjectGitService(ProjectDirectories directories) {
        this(directories, Duration.ofSeconds(1));
    }

    public ProjectGitService(ProjectDirectories directories, Duration cacheTtl) {
        this(directories, cacheTtl, Clock.systemUTC());
    }

    /** Visible for tests that need a frozen clock instead of the wall clock. */
    public ProjectGitService(ProjectDirectories directories, Duration cacheTtl, Clock clock) {
        this.directories = Objects.requireNonNull(directories, "directories");
        this.cacheTtl = Objects.requireNonNull(cacheTtl, "cacheTtl");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.diffReader = new GitDiffReader();
    }

    /**
     * The work tree's status, from cache when the entry is younger than the TTL.
     *
     * @throws ProjectGitException {@code NOT_A_REPOSITORY} when the conversation has no directory, the
     *                             directory is gone, or it is not inside a git repository; {@code TIMEOUT}
     *                             when git had to be killed; {@code UNAVAILABLE} when git failed
     */
    public GitStatus status(UUID conversationId) {
        Objects.requireNonNull(conversationId, "conversationId");
        var now = clock.instant();
        var cached = cache.get(conversationId);
        // Strictly before: a TTL of zero therefore means "never reuse", which is what an exact-freshness
        // caller asks for without needing a second constructor.
        if (cached != null && now.isBefore(cached.cachedAt().plus(cacheTtl))) return cached.status();
        var status = load(conversationId, now);
        cache.put(conversationId, new Cached(status, now));
        return status;
    }

    /**
     * One file's patch. Never cached: the directory is validated first so a deleted project, or one that lost
     * its repository, reports the same code here as it does for {@link #status}.
     *
     * @param path a path relative to the registered directory, in the same vocabulary {@link #status} uses
     */
    public GitDiff diff(UUID conversationId, String path, boolean staged) {
        Objects.requireNonNull(conversationId, "conversationId");
        // The caller's own vocabulary is validated before any translation: a path that cannot name a file
        // must not become a prefixed one that merely looks usable.
        GitDiffReader.requireRelative(path);
        var registration = requireRepository(conversationId);
        var result = diffReader.read(registration.root(), registration.toRoot(path), staged, MAX_DIFF_BYTES);
        // Empty text with no binary flag means there is nothing to show, including a file removed since
        // the status snapshot was cached. Drop that snapshot so the next status read is the current fact.
        if (result.text().isEmpty() && !result.binary()) invalidate(conversationId);
        return new GitDiff(path, staged, result.text(), result.binary(), result.truncated());
    }

    /** Drops one conversation's cached status. Cheap enough to call after every write. */
    public void invalidate(UUID conversationId) {
        if (conversationId != null) cache.remove(conversationId);
    }

    /** Drops every entry, for the moments the whole repository moved (checkout, clone, migration). */
    public void invalidateAll() {
        cache.clear();
    }

    private GitStatus load(UUID conversationId, Instant observedAt) {
        var registration = requireRepository(conversationId);
        var root = registration.root();
        // An unborn repository has no HEAD and no revision, which is a normal state for a freshly initialised
        // project — not a failure, and not something to hold a conversation hostage over.
        String head = readHead(root);
        long revision = head == null ? 0 : readRevision(root);

        var exec = GitDiffReader.run(root,
            List.of("-c", "core.quotepath=false", "status", "--porcelain=v2", "-z", "--untracked-files=all"),
            MAX_STATUS_BYTES, STATUS_TIMEOUT);
        if (exec.exitCode() != 0) {
            throw new ProjectGitException(ProjectGitException.Code.UNAVAILABLE,
                "git status failed with exit code " + exec.exitCode());
        }
        byte[] raw = exec.out();
        boolean truncated = exec.overflowed();
        // A cap in the middle of a record would hand the parser a half path; cut at the last NUL instead.
        if (truncated) raw = cutAtRecordEnd(raw);
        var status = GitStatusParser.parse(head, revision, observedAt, truncated,
            new String(raw, StandardCharsets.UTF_8));
        var scoped = registration.scope(status);
        if (scoped.changes().size() <= MAX_STATUS_CHANGES) return scoped;
        return new GitStatus(scoped.head(), scoped.revision(), observedAt, true,
            scoped.changes().subList(0, MAX_STATUS_CHANGES));
    }

    private String readHead(Path directory) {
        var exec = GitDiffReader.run(directory, List.of("rev-parse", "--verify", "--quiet", "HEAD"),
            METADATA_LIMIT, METADATA_TIMEOUT);
        if (exec.exitCode() != 0) return null;
        var head = new String(exec.out(), StandardCharsets.UTF_8).trim();
        return head.isEmpty() ? null : head;
    }

    private long readRevision(Path directory) {
        var exec = GitDiffReader.run(directory, List.of("rev-list", "--count", "HEAD"),
            METADATA_LIMIT, METADATA_TIMEOUT);
        if (exec.exitCode() != 0) return 0;
        try {
            return Long.parseLong(new String(exec.out(), StandardCharsets.UTF_8).trim());
        } catch (NumberFormatException notANumber) {
            // The status itself is still usable without a revision; it is a display detail, not a fact.
            return 0;
        }
    }

    /**
     * Resolves the conversation's directory and proves git agrees it is a work tree. Both reads go through
     * here so "this project has no repository" is one answer instead of a 404 on status and a 503 on diff.
     *
     * <p>Resolved per call rather than cached: the prefix is two short metadata reads next to the status
     * walk that dominates the request, and a project moved or re-registered one level deeper is then seen
     * at once instead of after a TTL.
     */
    private Registration requireRepository(UUID conversationId) {
        var directory = directories.directoryOf(conversationId);
        if (directory == null) {
            throw new ProjectGitException(ProjectGitException.Code.NOT_A_REPOSITORY,
                "conversation has no project directory");
        }
        if (!Files.isDirectory(directory)) {
            throw new ProjectGitException(ProjectGitException.Code.NOT_A_REPOSITORY,
                "project directory does not exist");
        }
        var toplevel = GitDiffReader.run(directory, List.of("rev-parse", "--show-toplevel"),
            METADATA_LIMIT, METADATA_TIMEOUT);
        if (toplevel.exitCode() != 0) {
            throw new ProjectGitException(ProjectGitException.Code.NOT_A_REPOSITORY,
                "project directory is not inside a git repository");
        }
        // git's own answer to "how deep is this directory", so a case-insensitive or symlinked path needs no
        // comparison of our own: it already names the directory the way the status paths will name it.
        var prefix = GitDiffReader.run(directory, List.of("rev-parse", "--show-prefix"),
            METADATA_LIMIT, METADATA_TIMEOUT);
        if (prefix.exitCode() != 0) {
            throw new ProjectGitException(ProjectGitException.Code.NOT_A_REPOSITORY,
                "project directory is not inside a git work tree");
        }
        Path root;
        try {
            root = Path.of(line(toplevel.out()));
        } catch (InvalidPathException malformed) {
            throw new ProjectGitException(ProjectGitException.Code.UNAVAILABLE,
                "git reported a work tree root the host cannot use", malformed);
        }
        return new Registration(root, line(prefix.out()));
    }

    /** One metadata line without its terminator: git adds exactly one, and a name may contain more. */
    private static String line(byte[] out) {
        int end = out.length;
        if (end > 0 && out[end - 1] == '\n') end--;
        if (end > 0 && out[end - 1] == '\r') end--;
        return new String(out, 0, end, StandardCharsets.UTF_8);
    }

    private static byte[] cutAtRecordEnd(byte[] raw) {
        for (int i = raw.length - 1; i >= 0; i--) {
            if (raw[i] == 0) return Arrays.copyOf(raw, i + 1);
        }
        return new byte[0];
    }

    /**
     * The conversation's repository seen from the directory the project was registered on.
     *
     * <p>git speaks one vocabulary internally: every path it prints or accepts is relative to the work tree
     * root. The changes panel speaks another: every path is relative to the registered directory, which may
     * be a subdirectory of that root. Neither side can be asked to change — the wire contract is fixed and
     * git's naming is not negotiable — so the translation lives here, at the single boundary both reads go
     * through. Reading it per call is what keeps a prefix out of the status cache, because the cache is
     * keyed by conversation and would otherwise outlive a project that was re-registered a level deeper.
     *
     * @param root   the work tree root, the only directory git is ever run in
     * @param prefix the registered directory relative to {@code root}: empty at the root, otherwise a
     *               forward-slash path ending in {@code /}, exactly git's own {@code --show-prefix} form
     */
    private record Registration(Path root, String prefix) {

        /** The root-relative path git needs for a path the caller named the way the panel names it. */
        String toRoot(String path) {
            return prefix.isEmpty() ? path : prefix + path;
        }

        /** The registered-directory path for a root-relative one, or {@code null} when it lies outside. */
        String fromRoot(String path) {
            if (prefix.isEmpty()) return path;
            return path.startsWith(prefix) && path.length() > prefix.length()
                ? path.substring(prefix.length()) : null;
        }

        /**
         * Rewrites a snapshot into the registered directory's vocabulary and drops what lies outside it.
         *
         * <p>git lists the whole work tree even when it is run in a subdirectory, so narrowing is not
         * optional: a sibling's change would reach the panel as a path this project cannot diff. The old
         * name of a rename is translated too; when it points outside the directory it becomes {@code null}
         * rather than a root-relative leftover, because a file this project does not contain has no name in
         * its vocabulary.
         */
        GitStatus scope(GitStatus status) {
            if (prefix.isEmpty()) return status;
            var changes = new ArrayList<GitChange>(status.changes().size());
            for (var change : status.changes()) {
                var path = fromRoot(change.path());
                if (path == null) continue;
                var original = change.originalPath() == null ? null : fromRoot(change.originalPath());
                changes.add(new GitChange(path, original, change.staged(), change.unstaged(), change.kind()));
            }
            return new GitStatus(status.head(), status.revision(), status.observedAt(), status.truncated(),
                changes);
        }
    }

    private record Cached(GitStatus status, Instant cachedAt) {}
}
