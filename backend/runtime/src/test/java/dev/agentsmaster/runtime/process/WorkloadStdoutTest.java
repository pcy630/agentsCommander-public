package dev.agentsmaster.runtime.process;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

/**
 * The stdout the driver reads is the workload's, not the helper's.
 *
 * <p>The JVM owns the pipe through {@code Process.getInputStream()} and closes it when the helper exits,
 * even though the workload inherited the same write end and may keep running for hours. Believing that
 * end would tell the run pipeline that the native stream finished while the process tree is alive — the
 * run would be settled without a stop proof and its capacity would never come back. These cases fix the
 * distinction: the helper's own end is only believed when the helper is still there to have ended it,
 * or when the workload it launched is provably gone.
 */
class WorkloadStdoutTest {

    private static final Duration SETTLE = Duration.ofSeconds(2);

    @Test void bytesBeforeTheEndAreStillDelivered() throws Exception {
        var workload = new AtomicBoolean(true);
        var stdout = new ContainerProcessSupervisor.WorkloadStdout(
            new ByteArrayInputStream("root=41\n".getBytes(StandardCharsets.UTF_8)), workload::get);
        try {
            var first = stdout.read();
            assertEquals('r', first, "the workload's own bytes are never delayed by the guard");
        } finally {
            stdout.close();
        }
    }

    @Test void anEndWhileTheWorkloadMayStillRunIsNotAnEnd() throws Exception {
        var workload = new AtomicBoolean(true);
        var stdout = new ContainerProcessSupervisor.WorkloadStdout(ended(), workload::get);
        var pending = read(stdout);
        try {
            Thread.sleep(250);
            assertFalse(pending.isDone(), "the helper's exit alone is not the workload's end");
        } finally {
            workload.set(false);
            assertEquals(-1, await(pending), "once the workload is gone the end is believed");
            close(stdout);
        }
    }

    @Test void anEndWhileTheHelperIsStillThereIsBelieved() {
        var stdout = new ContainerProcessSupervisor.WorkloadStdout(ended(), () -> false);
        try {
            assertTimeoutPreemptively(SETTLE, () ->
                assertEquals(-1, stdout.read(), "a helper that is still alive and closed the stream is a real end"));
        } finally {
            close(stdout);
        }
    }

    @Test void closingTheStreamReleasesAReaderThatWasWaiting() throws Exception {
        var workload = new AtomicBoolean(true);
        var stdout = new ContainerProcessSupervisor.WorkloadStdout(ended(), workload::get);
        var pending = read(stdout);
        Thread.sleep(150);
        assertFalse(pending.isDone(), "the reader is parked on an end it may not believe");
        stdout.close();
        assertEquals(-1, await(pending), "release or shutdown must not leave the driver thread parked");
    }

    private static InputStream ended() {
        return new ByteArrayInputStream(new byte[0]);
    }

    private static CompletableFuture<Integer> read(InputStream stream) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return stream.read();
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        });
    }

    private static int await(CompletableFuture<Integer> pending) {
        try {
            return pending.get(SETTLE.toMillis(), TimeUnit.MILLISECONDS);
        } catch (Exception failure) {
            throw new AssertionError("the reader did not observe the end", failure);
        }
    }

    private static void close(InputStream stream) {
        try {
            stream.close();
        } catch (IOException ignored) {
            // A test stream has nothing to lose.
        }
    }
}
