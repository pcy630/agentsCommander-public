package dev.agentsmaster.web.imports;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * Runs one child process with both of its costs bounded: total time and total output.
 *
 * <p>{@code readAllBytes()} followed by {@code waitFor} is not a timeout. The read owns the calling
 * thread, so a child that keeps its standard output open — a stalled network helper, a credential prompt
 * that slipped past the environment — never reaches the deadline, and one import blocks the single import
 * thread forever. It is also unbounded in memory: git's chatter is read into one array before anybody
 * looks at its size.
 *
 * <p>Here a drain thread consumes the merged stream into a fixed-size buffer while the caller waits with a
 * deadline. Past the deadline the child is asked to exit, then forced, and the drain is joined with a
 * bound of its own, because a pipe inherited by a grandchild can outlive the process that started it.
 * Beyond the buffer the drain keeps reading and discarding: a full pipe would block the child and turn a
 * truncated diagnosis into a timeout.
 */
final class BoundedProcess {

    /** How the child is started; a test replaces it so the bound needs no cooperating executable. */
    @FunctionalInterface
    interface Starter {
        Process start(ProcessBuilder builder) throws IOException;
    }

    /**
     * What one command produced.
     *
     * @param timedOut  the deadline passed and the child was destroyed
     * @param exitCode  the exit status, or {@code -1} when it timed out
     * @param output    the merged stdout/stderr, truncated to the configured limit
     * @param truncated whether bytes were discarded
     */
    record Outcome(boolean timedOut, int exitCode, String output, boolean truncated) {}

    /** How long the child gets after {@code destroy()} before it is killed. */
    private static final Duration DESTROY_GRACE = Duration.ofSeconds(2);

    /** How long the drain may still hold the caller after the child is gone. */
    private static final long DRAIN_JOIN_MILLIS = 5_000;

    private static final int READ_BUFFER = 8 * 1024;

    private BoundedProcess() {}

    static Outcome run(ProcessBuilder builder, Duration timeout, int outputLimit, Starter starter)
            throws IOException, InterruptedException {
        Process process = starter.start(builder);
        var sink = new Sink(outputLimit);
        InputStream stream = process.getInputStream();
        Thread drain = Thread.ofVirtual().name("project-import-drain").start(() -> {
            try (stream) {
                byte[] buffer = new byte[READ_BUFFER];
                int read;
                while ((read = stream.read(buffer)) >= 0) sink.append(buffer, read);
            } catch (IOException ignored) {
                // The child was destroyed or the pipe was closed under us; the bytes read so far still
                // say why, and the outcome already reports the timeout.
            }
        });

        if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
            process.destroy();
            if (!process.waitFor(DESTROY_GRACE.toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                // Wait for the exit, so the caller can rely on the pid being gone when this returns.
                process.waitFor(DESTROY_GRACE.toMillis(), TimeUnit.MILLISECONDS);
            }
            settle(process, drain, stream);
            return new Outcome(true, -1, sink.text(), sink.truncated());
        }
        settle(process, drain, stream);
        return new Outcome(false, process.exitValue(), sink.text(), sink.truncated());
    }

    /**
     * A bounded wait for the drain. The child has exited, so its pipe is normally closed already; a
     * grandchild that inherited the pipe is the case this bound exists for.
     */
    private static void settle(Process process, Thread drain, InputStream stream)
            throws InterruptedException {
        drain.join(Duration.ofMillis(DRAIN_JOIN_MILLIS));
        if (!drain.isAlive()) return;
        try {
            stream.close();
        } catch (IOException ignored) {
            // Closing an already closed pipe is the expected case.
        }
        drain.join(Duration.ofSeconds(1));
        if (drain.isAlive()) process.destroyForcibly();
    }

    /** A fixed-size buffer that reports what it dropped instead of growing. */
    private static final class Sink {
        private final int limit;
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private boolean truncated;

        private Sink(int limit) { this.limit = limit; }

        synchronized void append(byte[] buffer, int length) {
            int room = limit - bytes.size();
            if (room <= 0) {
                truncated = true;
                return;
            }
            if (length > room) {
                bytes.write(buffer, 0, room);
                truncated = true;
                return;
            }
            bytes.write(buffer, 0, length);
        }

        synchronized String text() { return bytes.toString(StandardCharsets.UTF_8); }

        synchronized boolean truncated() { return truncated; }
    }
}
