package dev.agentsmaster.runtime.process;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * The stdout reader every protocol driver shares: one line at a time, and one honest report about how the
 * stream ended.
 *
 * <p>It exists because the end of a stream is a fact, not an exception. A process that exits closes its
 * pipe and the reader sees end-of-stream, which is the {@code eofState} input the executor needs; a pipe
 * that breaks mid-line is not that, and is reported as a failure so the caller can tell the two apart
 * instead of treating every ending as a clean one.
 *
 * <p>A line longer than {@link #MAX_LINE_CHARS} is not a frame any supported protocol produces, so it is
 * reported as a failure rather than buffered: an unbounded read on a chatty child is how a reader thread
 * runs out of heap.
 */
public final class LinePump implements AutoCloseable {

    /** Well above the 32 KiB payload ceiling, and still small enough that one line cannot exhaust a heap. */
    public static final int MAX_LINE_CHARS = 1 << 20;

    /** What the driver does with each line and with the ending. */
    public interface Handler {
        void line(String line);

        /** @param clean true when the stream reached a normal end of file rather than failing */
        default void ended(boolean clean) {}

        /** A malformed or oversized line: the transport is no longer trustworthy. */
        default void failed(RuntimeException failure) {}
    }

    private final InputStream source;
    private final String name;
    private final Handler handler;
    private final Thread thread;

    public LinePump(InputStream source, String name, Handler handler) {
        if (source == null) throw new IllegalArgumentException("source is required");
        this.source = source;
        this.name = name == null || name.isBlank() ? "line-pump" : name;
        this.handler = handler;
        this.thread = Thread.ofVirtual().name(this.name).unstarted(this::pump);
    }

    public void start() { thread.start(); }

    private void pump() {
        boolean clean = false;
        try (var reader = new BufferedReader(new InputStreamReader(source, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty()) continue;
                if (line.length() > MAX_LINE_CHARS) {
                    handler.failed(new IllegalArgumentException("Native frame exceeds " + MAX_LINE_CHARS + " characters"));
                    return;
                }
                handler.line(line);
            }
            clean = true;
        } catch (IOException broken) {
            clean = false;
        } catch (RuntimeException malformed) {
            handler.failed(malformed);
            return;
        } finally {
            handler.ended(clean);
        }
    }

    @Override public void close() {
        thread.interrupt();
        try { source.close(); } catch (IOException ignored) { }
    }
}
