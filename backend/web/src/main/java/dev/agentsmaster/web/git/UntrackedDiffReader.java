package dev.agentsmaster.web.git;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Locale;
import java.util.Set;

/**
 * Builds the added-file patch for a path the index does not own.
 *
 * <p>The patch is generated here instead of through {@code git diff --no-index} on purpose: the null device
 * and the "differences found" exit code differ per host, and a display read must not depend on that. What
 * the panel needs is small and fixed: a {@code diff --git} header, {@code new file mode}, {@code /dev/null}
 * as the source, and one {@code +} per line. A symlink is its link text with mode 120000, never the
 * target's bytes.
 *
 * <p>Reading is bounded on the way in: at most the budget plus the one byte that proves there is more, so a
 * huge file is never held in memory and then cut. The budget is applied to the finished patch at a complete
 * line, so a multi-byte character is never split.
 */
public final class UntrackedDiffReader {

    private static final int BINARY_SNIFF_BYTES = 8_000;
    private static final String FILE_MODE = "100644";
    private static final String EXECUTABLE_MODE = "100755";
    private static final String SYMLINK_MODE = "120000";
    private static final boolean WINDOWS =
        System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
    private static final GitDiffReader.Result EMPTY = new GitDiffReader.Result("", false, false);

    /**
     * Reads one untracked path.
     *
     * @param workTree the directory the path is relative to
     * @param path     a relative path inside the work tree
     * @param maxBytes the budget for the patch text
     * @throws ProjectGitException {@code INVALID_PATH} for an unusable path, {@code UNAVAILABLE} when the
     *                             file exists but cannot be read
     */
    public GitDiffReader.Result read(Path workTree, String path, int maxBytes) {
        if (maxBytes <= 0) throw new IllegalArgumentException("maxBytes must be positive");
        GitDiffReader.requireRelative(path);
        try {
            var file = resolveLeaf(workTree, path);
            if (file == null) return EMPTY;
            if (Files.isSymbolicLink(file)) {
                var target = Files.readSymbolicLink(file);
                var bytes = target.toString().getBytes(StandardCharsets.UTF_8);
                return render(path, SYMLINK_MODE, bytes, false, maxBytes);
            }
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return EMPTY;
            var content = readBounded(file, maxBytes);
            if (looksBinary(content.bytes())) return new GitDiffReader.Result("", true, false);
            return render(path, modeOf(file), content.bytes(), content.overflow(), maxBytes);
        } catch (NoSuchFileException removed) {
            // The file was deleted between selection and read: report the current fact, not stale content.
            return EMPTY;
        } catch (IOException failure) {
            throw new ProjectGitException(ProjectGitException.Code.UNAVAILABLE,
                "untracked file could not be read", failure);
        }
    }

    /**
     * Resolves the leaf without walking through a symlinked directory. Git never descends into a symlinked
     * directory when it lists or diffs a work tree, and a display read must not hand the panel a file from
     * outside the project. The leaf itself may be a symlink: that is read as link text elsewhere.
     *
     * @return the leaf path, or {@code null} when an ancestor is absent or is not a directory
     */
    private static Path resolveLeaf(Path workTree, String path) throws IOException {
        Path rootReal = workTree.toRealPath();
        var parts = path.split(WINDOWS ? "[/\\\\]" : "/");
        Path current = workTree;
        for (int i = 0; i < parts.length - 1; i++) {
            var part = parts[i];
            if (part.isEmpty() || part.equals(".")) continue;
            current = current.resolve(part);
            if (Files.isSymbolicLink(current)) throw escapes();
            if (!Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)) return null;
            // toRealPath also resolves junctions, which isSymbolicLink does not report on Windows.
            if (!current.toRealPath().startsWith(rootReal)) throw escapes();
        }
        var leaf = current.resolve(parts[parts.length - 1]);
        if (!Files.isSymbolicLink(leaf) && Files.exists(leaf, LinkOption.NOFOLLOW_LINKS)
            && !leaf.toRealPath().startsWith(rootReal)) {
            throw escapes();
        }
        return leaf;
    }

    private static ProjectGitException escapes() {
        return new ProjectGitException(ProjectGitException.Code.INVALID_PATH,
            "path traverses a symbolic link outside the work tree");
    }

    /**
     * Git's added-file mode. On a POSIX host the owner execute bit is what git records as 100755; Windows
     * has no such bit, so it cannot infer one from its executable approximation and stays at 100644.
     */
    private static String modeOf(Path file) throws IOException {
        try {
            var permissions = Files.getPosixFilePermissions(file, LinkOption.NOFOLLOW_LINKS);
            return permissions.contains(PosixFilePermission.OWNER_EXECUTE) ? EXECUTABLE_MODE : FILE_MODE;
        } catch (UnsupportedOperationException notPosix) {
            return FILE_MODE;
        }
    }

    /** Reads at most {@code maxBytes + 1} bytes: enough to build the patch and to know it was cut. */
    private static Content readBounded(Path file, int maxBytes) throws IOException {
        int limit = maxBytes == Integer.MAX_VALUE ? maxBytes : maxBytes + 1;
        var out = new ByteArrayOutputStream(Math.min(limit, 8192));
        var chunk = new byte[8192];
        boolean overflow = false;
        // NOFOLLOW: a regular file swapped for a symlink mid-read must not leak the target's bytes.
        try (var channel = Files.newByteChannel(file,
            Set.<OpenOption>of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS))) {
            while (true) {
                int read = channel.read(ByteBuffer.wrap(chunk));
                if (read < 0) break;
                int room = limit - out.size();
                if (room <= 0) {
                    overflow = true;
                    break;
                }
                int keep = Math.min(room, read);
                out.write(chunk, 0, keep);
                if (keep < read) {
                    overflow = true;
                    break;
                }
            }
        }
        return new Content(out.toByteArray(), overflow);
    }

    private static GitDiffReader.Result render(String path, String mode, byte[] content, boolean overflow,
                                               int maxBytes) {
        var patch = new StringBuilder();
        patch.append("diff --git ").append(quote("a/" + path)).append(' ')
            .append(quote("b/" + path)).append('\n');
        patch.append("new file mode ").append(mode).append('\n');
        if (content.length > 0) {
            var text = new String(content, StandardCharsets.UTF_8);
            var lines = text.split("\n", -1);
            boolean noNewline = !text.endsWith("\n");
            int count = noNewline ? lines.length : lines.length - 1;
            patch.append("--- /dev/null\n");
            patch.append("+++ ").append(quote("b/" + path)).append('\n');
            patch.append("@@ -0,0 +1");
            if (count != 1) patch.append(',').append(count);
            patch.append(" @@\n");
            for (int i = 0; i < count; i++) patch.append('+').append(lines[i]).append('\n');
            if (noNewline) patch.append("\\ No newline at end of file\n");
        }
        byte[] bytes = patch.toString().getBytes(StandardCharsets.UTF_8);
        if (!overflow && bytes.length <= maxBytes) return new GitDiffReader.Result(patch.toString(), false, false);
        int cut = lastCompleteLine(bytes, maxBytes);
        return new GitDiffReader.Result(new String(bytes, 0, cut, StandardCharsets.UTF_8), false, true);
    }

    /** The slice up to and including the last newline inside the budget, never inside a UTF-8 character. */
    private static int lastCompleteLine(byte[] bytes, int upTo) {
        for (int i = Math.min(upTo, bytes.length) - 1; i >= 0; i--) {
            if (bytes[i] == '\n') return i + 1;
        }
        int cut = Math.min(upTo, bytes.length);
        while (cut > 0 && cut < bytes.length && (bytes[cut] & 0xC0) == 0x80) cut--;
        return cut;
    }

    private static boolean looksBinary(byte[] bytes) {
        int sniff = Math.min(bytes.length, BINARY_SNIFF_BYTES);
        for (int i = 0; i < sniff; i++) {
            if (bytes[i] == 0) return true;
        }
        return false;
    }

    /**
     * Git's C-style quoting for a header path. Only names that would break the header's line structure (or
     * the quotes themselves) are quoted; non-ASCII stays literal, matching the {@code core.quotepath=false}
     * used for tracked patches.
     */
    private static String quote(String path) {
        boolean plain = true;
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c < 0x20 || c == 0x7f || c == '"' || c == '\\') {
                plain = false;
                break;
            }
        }
        if (plain) return path;
        var out = new StringBuilder(path.length() + 8).append('"');
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            switch (c) {
                case '\u0007' -> out.append("\\a");
                case '\b' -> out.append("\\b");
                case '\t' -> out.append("\\t");
                case '\n' -> out.append("\\n");
                case '\u000b' -> out.append("\\v");
                case '\f' -> out.append("\\f");
                case '\r' -> out.append("\\r");
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                default -> {
                    if (c < 0x20 || c == 0x7f) out.append(String.format(Locale.ROOT, "\\%03o", (int) c));
                    else out.append(c);
                }
            }
        }
        return out.append('"').toString();
    }

    private record Content(byte[] bytes, boolean overflow) {}
}
