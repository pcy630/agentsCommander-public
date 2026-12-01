package dev.agentsmaster.runtime.process;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Objects;

/**
 * Reads the recursive membership of a systemd unit's cgroup v2 subtree.
 *
 * <p>The unit state systemd reports is a claim about the unit; this class is how the supervisor checks the
 * claim against the kernel. A unit can be {@code inactive} while a process it started is still alive — the
 * cgroup is the only place that fact is visible — so "settled" is never enough on its own.
 *
 * <p>Reading is three-valued on purpose: a subtree with no pid anywhere is empty, a subtree with at least
 * one pid is live, and a subtree that cannot be walked (permission, an interface file that is not readable,
 * a control group path outside the root) is unknown. Turning an unreadable directory into "empty" is the
 * mistake this class exists to prevent.
 *
 * <p>The root is injectable because the tree is a filesystem fact: production points at
 * {@code /sys/fs/cgroup}, a test at a temporary directory with the same shape.
 */
final class CgroupGroupReader {

    private static final Path DEFAULT_ROOT = Path.of("/sys/fs/cgroup");
    private static final String PROCS = "cgroup.procs";

    private final Path root;

    CgroupGroupReader() { this(DEFAULT_ROOT); }

    CgroupGroupReader(Path root) {
        this.root = Objects.requireNonNull(root, "root").toAbsolutePath().normalize();
    }

    /**
     * @param controlGroup the unit's {@code ControlGroup} property, an absolute path below the cgroup root;
     *     null/blank when the unit has no cgroup to inspect, which is not the same as an unreadable one
     */
    GroupState state(String controlGroup) {
        Path unit = resolve(controlGroup);
        if (unit == null) return GroupState.UNKNOWN;
        if (!Files.exists(unit)) return GroupState.ABSENT;
        if (!Files.isDirectory(unit)) return GroupState.UNKNOWN;
        var procs = new Procs();
        try {
            Files.walkFileTree(unit, procs);
            return procs.live() ? GroupState.LIVE : GroupState.EMPTY;
        } catch (NoSuchFileException vanished) {
            // The tree shrank while it was being read: only an authoritative absence is a verdict.
            return Files.exists(unit) ? GroupState.UNKNOWN : GroupState.ABSENT;
        } catch (IOException | UnreadableGroup unreadable) {
            return GroupState.UNKNOWN;
        }
    }

    /**
     * The directory a {@code ControlGroup} names, or null when it cannot name one.
     *
     * <p>{@code /} means "the whole hierarchy", not "this unit's group": scanning it would answer about every
     * process on the host. A path that normalises out of the injected root is refused for the same reason —
     * a malformed answer must not become a global query.
     */
    private Path resolve(String controlGroup) {
        if (controlGroup == null) return null;
        String relative = controlGroup.strip();
        while (relative.startsWith("/")) relative = relative.substring(1);
        if (relative.isEmpty()) return null;
        try {
            Path candidate = root.resolve(relative).normalize();
            return candidate.startsWith(root) && !candidate.equals(root) ? candidate : null;
        } catch (InvalidPathException malformed) {
            return null;
        }
    }

    /**
     * One directory at a time: every cgroup carries {@code cgroup.procs}, and any pid in it means the group
     * is live. Stopping at the first pid keeps a large tree cheap, and a missing interface file means the
     * tree is not the cgroup this reader understands.
     */
    private static final class Procs extends SimpleFileVisitor<Path> {
        private boolean live;

        @Override public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes)
                throws IOException {
            Path procs = directory.resolve(PROCS);
            if (!Files.isRegularFile(procs)) throw new UnreadableGroup(directory);
            for (String line : Files.readAllLines(procs)) {
                if (!line.isBlank()) {
                    live = true;
                    return FileVisitResult.TERMINATE;
                }
            }
            return FileVisitResult.CONTINUE;
        }

        boolean live() { return live; }
    }

    /** A subtree that cannot be read as a cgroup; never a reason to call the group empty. */
    private static final class UnreadableGroup extends RuntimeException {
        UnreadableGroup(Path directory) {
            super("not a readable cgroup: " + directory, null, false, false);
        }
    }
}
