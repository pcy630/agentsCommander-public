package dev.agentsmaster.web.git;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Reads one file's patch by running git as a child process, with the output bounded on the way in.
 *
 * <p><b>Why the reader is a thread.</b> A large patch overflows the pipe buffer, the child blocks on write,
 * and a parent that waits before reading waits forever. stdout is therefore drained concurrently with the
 * process, and the cap is applied while draining: the flood is read and thrown away past the budget, so the
 * child still finishes and the answer still arrives.
 *
 * <p><b>Why the flags.</b> {@code --no-ext-diff} and {@code --no-textconv} keep a repository's own diff
 * driver from turning a read-only status page into arbitrary code execution; {@code --no-color} keeps ANSI
 * escapes out of the text the panel shows; {@code GIT_OPTIONAL_LOCKS=0} stops a read from rewriting the
 * index, which would race the agent's own git writes.
 *
 * <p>The result is a plain value: the caller decides how to render it, this class only says what git said.
 */
public final class GitDiffReader {

    /** Where git writes {@code Binary files ... differ}, so a NUL scan is not the only evidence. */
    private static final String BINARY_MARKER = "Binary files ";
    private static final int BINARY_SNIFF_BYTES = 8_000;
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final int MAX_STDERR_BYTES = 8 * 1024;
    /** Only the exit code of the index probe matters; a directory pathspec may answer with many names. */
    private static final int CLASSIFY_LIMIT = 64 * 1024;
    /** The host decides which names can exist; Linux keeps TAB/LF, Windows refuses them. */
    private static final boolean WINDOWS =
        System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");

    /**
     * The patch and the two facts that qualify it.
     *
     * @param text      the unified patch, empty when the file is binary or has no diff
     * @param binary    git treated the file as binary, or the output contained a NUL byte
     * @param truncated the patch exceeded the budget and was cut at the last complete line
     */
    public record Result(String text, boolean binary, boolean truncated) {}

    /** Where a path lives, decided by the index rather than by the caller's label. */
    enum FileKind { TRACKED, UNTRACKED, MISSING }

    private final UntrackedDiffReader untracked = new UntrackedDiffReader();

    /**
     * Answers whether the index owns this path. The index is asked literally, so {@code [a].txt} cannot
     * match {@code a.txt} and a deleted tracked file is still tracked.
     *
     * @throws ProjectGitException {@code INVALID_PATH} for an unusable path, {@code UNAVAILABLE} when git
     *                             could not answer
     */
    FileKind classify(Path workTree, String path) {
        requireRelative(path);
        var exec = run(workTree,
            List.of("--literal-pathspecs", "ls-files", "-z", "--error-unmatch", "--", path),
            CLASSIFY_LIMIT, TIMEOUT);
        if (exec.exitCode() == 0) return FileKind.TRACKED;
        if (exec.exitCode() != 1) {
            throw new ProjectGitException(ProjectGitException.Code.UNAVAILABLE,
                "git ls-files failed with exit code " + exec.exitCode());
        }
        var file = workTree.resolve(path);
        return Files.isSymbolicLink(file) || Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
            ? FileKind.UNTRACKED : FileKind.MISSING;
    }

    /**
     * The raw outcome of one git invocation, used by {@link ProjectGitService} for the short metadata
     * commands as well. The exit code is returned instead of thrown so each caller can decide what a failure
     * means: "not a repository" and "git is broken" are different answers.
     *
     * @param out        stdout, capped at the requested limit (see {@code overflowed})
     * @param exitCode   the process exit code
     * @param overflowed whether stdout exceeded the limit and the rest was discarded
     */
    record Exec(byte[] out, int exitCode, boolean overflowed) {}

    /**
     * Diffs one path. The staged side is HEAD against the index and always goes through git, because a
     * staged deletion no longer exists in either the index or the work tree. On the work-tree side the
     * index decides: tracked paths go through git, files the index does not own get an added-file patch,
     * and a path that no longer exists answers empty.
     *
     * @param workTree the directory git runs in; also the base the path is resolved against
     * @param path     a relative path inside the work tree; a leading {@code -} is allowed
     * @param staged   {@code true} for the index diff, {@code false} for the work tree diff
     * @param maxBytes the budget for the patch text
     * @throws ProjectGitException {@code INVALID_PATH} for an unusable path, {@code TIMEOUT} when git had to
     *                             be killed, {@code UNAVAILABLE} when git could not answer
     */
    public Result read(Path workTree, String path, boolean staged, int maxBytes) {
        if (maxBytes <= 0) throw new IllegalArgumentException("maxBytes must be positive");
        requireRelative(path);
        if (staged) return readTracked(workTree, path, true, maxBytes);
        return switch (classify(workTree, path)) {
            case TRACKED -> readTracked(workTree, path, false, maxBytes);
            case UNTRACKED -> untracked.read(workTree, path, maxBytes);
            case MISSING -> new Result("", false, false);
        };
    }

    private Result readTracked(Path workTree, String path, boolean staged, int maxBytes) {
        var arguments = new ArrayList<String>(11);
        arguments.add("--literal-pathspecs");
        arguments.add("-c");
        arguments.add("core.quotepath=false");
        arguments.add("diff");
        arguments.add("--no-color");
        arguments.add("--no-ext-diff");
        arguments.add("--no-textconv");
        arguments.add("--unified=3");
        if (staged) arguments.add("--cached");
        // `--` is not decoration: it is what makes a path that starts with `-` a path and not a flag.
        arguments.add("--");
        arguments.add(path);

        var exec = run(workTree, arguments, maxBytes, TIMEOUT);
        if (exec.exitCode() != 0) {
            throw new ProjectGitException(ProjectGitException.Code.UNAVAILABLE,
                "git diff failed with exit code " + exec.exitCode());
        }
        var bytes = exec.out();
        if (looksBinary(bytes)) return new Result("", true, false);
        boolean over = exec.overflowed() || bytes.length > maxBytes;
        if (!over) return new Result(new String(bytes, StandardCharsets.UTF_8), false, false);
        // The cut is the last newline so a half line never reaches the panel; the byte budget alone would
        // split a multi-byte character and leave a replacement glyph at the end of the patch.
        int cut = lastNewline(bytes, maxBytes);
        return new Result(new String(bytes, 0, cut, StandardCharsets.UTF_8), false, true);
    }

    /**
     * Runs git in {@code workTree} and returns its stdout, bounded and drained concurrently.
     *
     * @param arguments the git arguments after {@code -C <workTree>}
     * @param maxBytes  the stdout budget; the flag in {@link Exec} says whether it was hit
     * @param timeout   how long the process may live before it is killed
     */
    static Exec run(Path workTree, List<String> arguments, int maxBytes, Duration timeout) {
        int limit = checkedLimit(maxBytes);
        var argv = new ArrayList<String>(arguments.size() + 3);
        argv.add("git");
        argv.add("-C");
        argv.add(workTree.toString());
        argv.addAll(arguments);

        var builder = new ProcessBuilder(argv).redirectErrorStream(false);
        // A git started by a workbench must not inherit another git's idea of where the repository is: the
        // caller's directory is the only authority here.
        builder.environment().remove("GIT_DIR");
        builder.environment().remove("GIT_WORK_TREE");
        builder.environment().put("GIT_OPTIONAL_LOCKS", "0");
        builder.environment().put("GIT_TERMINAL_PROMPT", "0");
        builder.environment().put("GIT_PAGER", "cat");
        builder.environment().put("LC_ALL", "C.UTF-8");

        Process process;
        try {
            process = builder.start();
        } catch (IOException e) {
            throw new ProjectGitException(ProjectGitException.Code.UNAVAILABLE, "git could not be started", e);
        }
        var stdout = drain(process.getInputStream(), limit);
        var stderr = drain(process.getErrorStream(), MAX_STDERR_BYTES);
        try {
            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                throw new ProjectGitException(ProjectGitException.Code.TIMEOUT,
                    "git did not finish within " + timeout.toMillis() + " ms");
            }
            stdout.join();
            stderr.join();
        } catch (InterruptedException interrupted) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new ProjectGitException(ProjectGitException.Code.UNAVAILABLE, "git was interrupted",
                interrupted);
        }
        return new Exec(stdout.bytes(), process.exitValue(), stdout.overflowed());
    }

    /** Starts a reader that stops storing at the limit but keeps reading, so the child never blocks. */
    private static Drain drain(InputStream stream, int limit) {
        var sink = new BoundedDrain(stream, limit);
        return new Drain(Thread.ofVirtual().name("git-drain").start(sink), sink);
    }

    private static boolean looksBinary(byte[] bytes) {
        int sniff = Math.min(bytes.length, BINARY_SNIFF_BYTES);
        if (indexOfNul(bytes, sniff)) return true;
        // ISO-8859-1 maps every byte to one char, so the ASCII marker is found whatever encoding the rest of
        // the output happens to be in; the patch itself is never decoded this way.
        return new String(bytes, StandardCharsets.ISO_8859_1).contains(BINARY_MARKER);
    }

    private static int lastNewline(byte[] bytes, int upTo) {
        for (int i = Math.min(upTo, bytes.length) - 1; i >= 0; i--) {
            if (bytes[i] == '\n') return i + 1;
        }
        // A single line longer than the whole budget: give up the partial tail so the text stays valid UTF-8.
        int cut = Math.min(upTo, bytes.length);
        while (cut > 0 && (bytes[cut] & 0xC0) == 0x80) cut--;
        return cut;
    }

    private static boolean indexOfNul(byte[] bytes, int upTo) {
        for (int i = 0; i < upTo; i++) {
            if (bytes[i] == 0) return true;
        }
        return false;
    }

    private static int checkedLimit(int maxBytes) {
        if (maxBytes <= 0) throw new IllegalArgumentException("maxBytes must be positive");
        return maxBytes == Integer.MAX_VALUE ? maxBytes : maxBytes + 1;
    }

    /**
     * Rejects anything that would escape the work tree or that the host cannot represent. Deliberately not
     * a {@code Path.normalize} check: the path is never resolved, it is only ever passed after {@code --}.
     *
     * <p>Control characters are legal file-name characters on Linux, so TAB and LF stay paths there. On
     * Windows the filesystem itself disallows control characters, wildcards and the colon, so such a name
     * is invalid rather than a missing file.
     */
    static void requireRelative(String path) {
        if (path == null || path.isEmpty()) {
            throw new ProjectGitException(ProjectGitException.Code.INVALID_PATH, "path is empty");
        }
        if (path.indexOf('\u0000') >= 0) {
            throw new ProjectGitException(ProjectGitException.Code.INVALID_PATH,
                "path contains a NUL character");
        }
        boolean rooted = path.startsWith("/")
            || (WINDOWS && (path.startsWith("\\") || (path.length() > 1 && path.charAt(1) == ':')));
        if (rooted) {
            throw new ProjectGitException(ProjectGitException.Code.INVALID_PATH, "path must be relative");
        }
        if (WINDOWS) {
            for (int i = 0; i < path.length(); i++) {
                char c = path.charAt(i);
                if (c < 0x20 || c == '<' || c == '>' || c == ':' || c == '"' || c == '|' || c == '?'
                    || c == '*') {
                    throw new ProjectGitException(ProjectGitException.Code.INVALID_PATH,
                        "path contains a character the host cannot store");
                }
            }
        }
        for (var segment : path.split(WINDOWS ? "[/\\\\]" : "/")) {
            if (segment.equals("..")) {
                throw new ProjectGitException(ProjectGitException.Code.INVALID_PATH,
                    "path must not contain '..'");
            }
        }
    }

    /** A drain thread and the bytes it kept; both are read only after {@link Drain#join()}. */
    private record Drain(Thread thread, BoundedDrain sink) {
        void join() throws InterruptedException { thread.join(); }
        byte[] bytes() { return sink.bytes(); }
        boolean overflowed() { return sink.overflowed(); }
    }

    /** Accumulates up to {@code limit} bytes and counts the rest, without ever holding it. */
    private static final class BoundedDrain implements Runnable {
        private final InputStream stream;
        private final int limit;
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        private volatile boolean overflowed;

        BoundedDrain(InputStream stream, int limit) {
            this.stream = stream;
            this.limit = limit;
        }

        @Override public void run() {
            var chunk = new byte[8192];
            try (stream) {
                int read;
                while ((read = stream.read(chunk)) != -1) {
                    int room = limit - buffer.size();
                    if (room <= 0) {
                        overflowed = true;
                        continue;
                    }
                    int keep = Math.min(room, read);
                    buffer.write(chunk, 0, keep);
                    if (keep < read) overflowed = true;
                }
            } catch (IOException ignored) {
                // A destroyed process closes the pipe under us; the exit code already says what happened.
            }
        }

        byte[] bytes() {
            return buffer.toByteArray();
        }

        boolean overflowed() {
            return overflowed;
        }
    }
}
