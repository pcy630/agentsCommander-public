package dev.agentsmaster.runtime.process;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.Optional;

/**
 * A metadata snapshot of an explicitly named absolute launch entry, including its link target.
 * Capture alone does not establish a launch; only a supervisor can associate it with an accepted run.
 * This does not identify an interpreter, read file contents, or prove atomically loaded bytes.
 */
public final class LaunchEntry {
    private final Path path;
    private final Path realPath;
    private final Stamp named;
    private final Stamp target;

    private LaunchEntry(Path path, Path realPath, Stamp named, Stamp target) {
        this.path = path;
        this.realPath = realPath;
        this.named = named;
        this.target = target;
    }

    /** The original absolute entry, without normalizing away links or meaningful parent segments. */
    public Path path() { return path; }
    public Path realPath() { return realPath; }

    /**
     * Uses a finite number of filesystem metadata reads, with no file-content read or directory scan.
     * Unsupported identity, an unstable read, or unavailable metadata contributes no observation.
     * Filesystem calls themselves do not acquire a hard execution-time guarantee from this method.
     */
    public static Optional<LaunchEntry> capture(String executable) {
        if (executable == null) return Optional.empty();
        try {
            Path path = Path.of(executable);
            if (!path.isAbsolute()) return Optional.empty();
            var named = attributes(path);
            if (!named.isRegularFile() && !named.isSymbolicLink()) return Optional.empty();
            Path real = path.toRealPath();
            var target = attributes(real);
            if (!target.isRegularFile() || named.fileKey() == null || target.fileKey() == null)
                return Optional.empty();
            var result = new LaunchEntry(path, real, Stamp.of(named), Stamp.of(target));
            if (!path.toRealPath().equals(real) || !result.named.equals(Stamp.of(attributes(path)))
                || !result.target.equals(Stamp.of(attributes(real)))) return Optional.empty();
            return Optional.of(result);
        } catch (IOException | RuntimeException unavailable) {
            return Optional.empty();
        }
    }

    /** All observed identity fields must still agree; neither basename nor OS PID is an identity. */
    public boolean matches(LaunchEntry other) {
        return other != null && path.equals(other.path) && realPath.equals(other.realPath)
            && named.equals(other.named) && target.equals(other.target);
    }

    boolean matchesTarget(BasicFileAttributes observed) {
        return observed.isRegularFile() && target.equals(Stamp.of(observed));
    }

    public boolean unchanged() {
        return capture(path.toString()).filter(this::matches).isPresent();
    }

    private static BasicFileAttributes attributes(Path path) throws IOException {
        return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    }

    // The filesystem's opaque key stays private; callers cannot mutate or publish its implementation.
    private record Stamp(Object fileKey, long size, FileTime modified, FileTime created,
                         boolean regular, boolean symbolic) {
        static Stamp of(BasicFileAttributes value) {
            return new Stamp(value.fileKey(), value.size(), value.lastModifiedTime(), value.creationTime(),
                value.isRegularFile(), value.isSymbolicLink());
        }
    }
}
