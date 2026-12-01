package dev.agentsmaster.adapter_dsh;

import dev.agentsmaster.runtime.RuntimeIo;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A test double for the supervisor's pipes: captured stdin, scripted stdout.
 *
 * <p>It exists so the driver can be exercised without a process, which keeps the wire interpretation
 * (ids, receipt order, refusal rules) under test while the real CLI acceptance stays a separate,
 * explicitly-scoped activity. Nothing here reimplements protocol logic: the driver under test reads and
 * writes exactly as it does in production.
 */
final class FakeIo implements RuntimeIo, AutoCloseable {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final Captured stdin = new Captured();
    private final PipedOutputStream outbound = new PipedOutputStream();
    private final PipedInputStream stdout = new PipedInputStream(1 << 16);
    private final InputStream stderr = InputStream.nullInputStream();
    private final boolean stdinFails;

    FakeIo() { this(false); }

    private FakeIo(boolean stdinFails) { this(stdinFails, false); }

    static FakeIo empty() { return new FakeIo(false); }

    /** A pipe that accepts a few bytes and then fails: the partial-write case. */
    static FakeIo withPartialWrite() { return new FakeIo(true, true); }

    private final boolean partialWrite;

    FakeIo(boolean stdinFails, boolean partialWrite) {
        this.stdinFails = stdinFails;
        this.partialWrite = partialWrite;
        try {
            outbound.connect(stdout);
        } catch (IOException broken) {
            throw new IllegalStateException(broken);
        }
    }

    /** Installs a hook that runs inside the write, so a response can arrive before that write returns. */
    void answerInsideWrite(Runnable hook) { stdin.hook = hook; }

    /** Arms a failure for the next frame; the message is exactly what must not leak. */
    void armFailure(String message) { stdin.failure = message; }

    /** A pipe whose writes fail, standing in for a broken or half-closed child stdin. */
    static FakeIo withFailingStdin() { return new FakeIo(true); }

    @Override public OutputStream stdin() {
        if (partialWrite) return new OutputStream() {
            private int written;
            @Override public void write(int value) throws IOException {
                if (++written > 5) throw new IOException("pipe closed mid-frame");
            }
            @Override public void write(byte[] bytes, int offset, int length) throws IOException {
                if (written + length > 5) { written += 5; throw new IOException("pipe closed mid-frame"); }
                written += length;
            }
        };
        if (!stdinFails) return stdin;
        return new OutputStream() {
            @Override public void write(int value) throws IOException { throw new IOException("broken pipe"); }
            @Override public void write(byte[] bytes, int offset, int length) throws IOException {
                throw new IOException("broken pipe");
            }
        };
    }
    @Override public InputStream stdout() { return stdout; }
    @Override public InputStream stderr() { return stderr; }

    /** Feeds one stdout line to the reader, exactly as the child would have written it. */
    void feed(String line) {
        try {
            outbound.write((line + "\n").getBytes(StandardCharsets.UTF_8));
            outbound.flush();
        } catch (IOException broken) {
            throw new IllegalStateException(broken);
        }
    }

    /** Ends the child's stdout, so the reader observes end-of-stream. */
    void endStdout() {
        try {
            outbound.close();
        } catch (IOException ignored) {
            // Closing an already-closed pipe is the same end fact.
        }
    }

    /** The last frame, waiting briefly for the writer thread to produce it. */
    JsonNode awaitLastWritten() {
        for (int attempt = 0; attempt < 200; attempt++) {
            if (!stdin.lines().isEmpty()) return JSON.readTree(stdin.lines().getLast());
            sleep();
        }
        throw new AssertionError("no frame was written");
    }
    /** The last frame this driver wrote, as raw text (null when nothing was written yet). */
    String lastRawLine() {
        var lines = stdin.lines();
        return lines.isEmpty() ? null : lines.getLast();
    }

    /** The last frame this driver wrote. */
    JsonNode lastWritten() { return JSON.readTree(stdin.lines().getLast()); }

    /** The n-th frame (1-based) this driver wrote, waiting briefly for it to arrive. */
    JsonNode awaitWritten(int index) {
        for (int attempt = 0; attempt < 200; attempt++) {
            List<String> lines = stdin.lines();
            if (lines.size() >= index) return JSON.readTree(lines.get(index - 1));
            sleep();
        }
        throw new AssertionError("only " + stdin.lines().size() + " frames were written, wanted #" + index);
    }

    int writeCount() { return stdin.lines().size(); }

    private static void sleep() {
        try {
            Thread.sleep(10);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    @Override public void close() {
        try {
            outbound.close();
            stdout.close();
        } catch (IOException ignored) {
            // A closed pipe cannot fail a test that already asserted its facts.
        }
    }

    /** One recorded line per write: the driver's own newline framing decides where a frame ends. */
    private static final class Captured extends OutputStream {
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        private final List<String> completed = new ArrayList<>();
        /** Runs inside flush(): the deterministic "peer answers before the write returns" hook. */
        private volatile Runnable hook = () -> { };
        /** When set, the next flush fails with this message instead of recording the frame. */
        private volatile String failure;

        @Override public synchronized void write(int value) { buffer.write(value); }

        @Override public synchronized void write(byte[] bytes, int offset, int length) {
            buffer.write(bytes, offset, length);
        }

        @Override public synchronized void flush() throws IOException {
            String armed = failure;
            if (armed != null) {
                failure = null;
                throw new IOException(armed);
            }
            split();
            hook.run();
        }

        private void split() {
            String text = buffer.toString(StandardCharsets.UTF_8);
            int newline;
            while ((newline = text.indexOf('\n')) >= 0) {
                completed.add(text.substring(0, newline));
                text = text.substring(newline + 1);
            }
            buffer.reset();
            buffer.writeBytes(text.getBytes(StandardCharsets.UTF_8));
        }

        synchronized List<String> lines() {
            split();
            return List.copyOf(completed);
        }
    }
}
