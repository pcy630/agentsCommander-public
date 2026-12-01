package dev.agentsmaster.runner.queue;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * One process per deployment directory (refactor card T1.4).
 *
 * <p>This replaces the PostgreSQL advisory lock that used to elect a single manager: the deployment
 * directory is local disk, the lock is an OS file lock, and there is no lease to renew, no epoch to
 * compare and no advisory-lock connection kept alive just to prove liveness. A second application
 * started on the same directory is refused at startup instead of being elected as a standby that
 * periodically re-checks a lease.
 *
 * <p>The lock is exclusive on {@code <deploy>/workbench.lock}; failure to take it is a startup error,
 * not a retryable state, because two executors on one directory would both dispatch the same queued run.
 *
 * <p>Owner details live in a sidecar ({@code workbench.lock.owner}) rather than inside the locked file:
 * on Windows an exclusive byte-range lock blocks every other handle, including a read from the same
 * process, so a pid written into the locked file could never be read back by the process that needs it.
 * The sidecar can go stale after a crash, so it is reported as a hint, never as proof.
 *
 * <p>Only one channel per lock file may exist in this JVM. On Linux a record lock belongs to the
 * process and closing <em>any</em> descriptor for the file releases every lock that process holds on
 * it, so a refused acquire must not open a second channel at all. Acquisitions are serialised through
 * a registration keyed by the resolved real deployment directory (a symlink or junction shares that
 * key): a refused attempt never opens a channel, and every failed attempt closes the one it opened.
 * {@link #close()} deletes this holder's sidecar while the OS lock is still held, then releases the
 * lock and only then drops the registration, so a stale handle cannot erase the next owner's record.
 *
 * <p>Requirement inherited from the design: the deployment directory must be local disk. A file lock on
 * NFS is not reliable and nothing here can detect that — the installer owns that constraint.
 */
public final class DeploymentLock implements AutoCloseable {

    /** Fixed name so an operator can find out who holds the deployment without reading code. */
    public static final String FILE_NAME = "workbench.lock";

    /** Diagnostic sidecar; never locked, never trusted as authority. */
    public static final String OWNER_FILE_NAME = "workbench.lock.owner";

    /** The single live lock per real lock-file identity in this JVM; guarded by itself. */
    private static final Map<Path, DeploymentLock> HELD = new HashMap<>();

    private final Path identity;
    private final Path file;
    private final Path ownerFile;
    private final FileChannel channel;
    private final FileLock lock;
    private boolean closed;

    private DeploymentLock(Path identity, Path file, Path ownerFile, FileChannel channel, FileLock lock) {
        this.identity = identity;
        this.file = file;
        this.ownerFile = ownerFile;
        this.channel = channel;
        this.lock = lock;
    }

    /**
     * Takes the deployment lock, creating the directory when it does not exist yet.
     *
     * @throws Unavailable when another process (or another context in this JVM) already holds it, or
     *     when the deployment directory cannot be resolved to the real identity the registration needs
     */
    public static DeploymentLock acquire(Path deploymentDirectory) {
        Objects.requireNonNull(deploymentDirectory, "deploymentDirectory");
        Path directory = deploymentDirectory.toAbsolutePath().normalize();
        try {
            Files.createDirectories(directory);
        } catch (IOException failure) {
            throw new Unavailable("cannot create deployment directory " + directory, failure);
        }
        Path file = directory.resolve(FILE_NAME);
        Path ownerFile = directory.resolve(OWNER_FILE_NAME);
        Path identity = identityOf(directory, file);

        synchronized (HELD) {
            if (HELD.containsKey(identity)) {
                // No channel is opened for a refused attempt: closing one would drop the holder's OS
                // lock on Linux, and opening one is pointless because the owner is registered here.
                throw new Unavailable(describe(file, ownerFile));
            }
            FileChannel channel = null;
            boolean owned = false;
            try {
                channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.READ,
                    StandardOpenOption.WRITE);
                FileLock lock;
                try {
                    lock = channel.tryLock();
                } catch (OverlappingFileLockException alreadyLockedInThisJvm) {
                    throw new Unavailable(describe(file, ownerFile), alreadyLockedInThisJvm);
                }
                if (lock == null) throw new Unavailable(describe(file, ownerFile));
                var acquired = new DeploymentLock(identity, file, ownerFile, channel, lock);
                owned = true;
                HELD.put(identity, acquired);
                acquired.writeOwner();
                return acquired;
            } catch (IOException failure) {
                throw new Unavailable("cannot open deployment lock " + file, failure);
            } finally {
                // The success path hands the channel to the returned lock; every failure path closes
                // exactly the channel this attempt opened, leaving no unowned descriptor behind.
                if (!owned) closeQuietly(channel);
            }
        }
    }

    /** The locked file itself, for diagnostics and for tests. */
    public Path file() {
        return file;
    }

    /** The deployment directory this lock protects. */
    public Path directory() {
        return file.getParent();
    }

    /** Who the sidecar says holds the lock; empty when there is no readable record. */
    public static String recordedOwner(Path deploymentDirectory) {
        Path ownerFile = deploymentDirectory.toAbsolutePath().normalize().resolve(OWNER_FILE_NAME);
        try {
            return Files.readString(ownerFile, StandardCharsets.UTF_8).trim();
        } catch (IOException | RuntimeException absent) {
            return "";
        }
    }

    /**
     * Releases the lock once. A stale handle closed after the directory has been taken over is a
     * no-op: it must not release or rewrite the next owner's state.
     */
    @Override
    public void close() {
        synchronized (HELD) {
            if (closed) return;
            closed = true;
            // Remove this holder's diagnostic while the OS lock is still held. After the release a
            // new owner may already have written its own sidecar; deleting then would erase it.
            try {
                Files.deleteIfExists(ownerFile);
            } catch (IOException ignored) {
                // A leftover sidecar is only a stale diagnostic; the lock itself is already gone.
            }
            try {
                if (lock.isValid()) lock.release();
            } catch (IOException ignored) {
                // Releasing is best effort: the channel close below already drops the OS lock.
            }
            closeQuietly(channel);
            if (HELD.get(identity) == this) HELD.remove(identity);
        }
    }

    /** Startup refusal. Not retryable: the other owner has to exit first. */
    public static final class Unavailable extends IllegalStateException {
        public Unavailable(String message) {
            super(message);
        }

        public Unavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * Real identity, so a symlink or junction cannot masquerade as a second deployment. Falling back
     * to the unresolved string would silently break that premise, so an unresolvable directory is a
     * refusal instead.
     */
    private static Path identityOf(Path directory, Path file) {
        try {
            return directory.toRealPath().resolve(FILE_NAME);
        } catch (IOException unresolved) {
            throw new Unavailable("cannot resolve deployment directory " + directory
                + " to a real path; refusing to lock " + file + " without a stable identity", unresolved);
        }
    }

    private static String describe(Path file, Path ownerFile) {
        String owner = recordedOwner(file.getParent());
        return "deployment lock " + file + " is held by " + (owner.isBlank() ? "another process" : owner)
            + " (recorded in " + ownerFile.getFileName() + "); another workbench already owns this directory";
    }

    private void writeOwner() {
        String host;
        try {
            host = InetAddress.getLocalHost().getHostName();
        } catch (IOException unknownHost) {
            host = "unknown";
        }
        try {
            Files.writeString(ownerFile, "pid=" + ProcessHandle.current().pid() + " startedAt=" + Instant.now()
                + " host=" + host + System.lineSeparator(), StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            // The lock is already held; losing the diagnostic must not fail startup.
        }
    }

    private static void closeQuietly(FileChannel channel) {
        if (channel == null) return;
        try {
            channel.close();
        } catch (IOException ignored) {
            // Nothing useful can be done while a startup path is already failing.
        }
    }
}
