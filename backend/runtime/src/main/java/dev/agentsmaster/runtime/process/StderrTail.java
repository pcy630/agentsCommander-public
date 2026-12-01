package dev.agentsmaster.runtime.process;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

/**
 * The bounded tail of a CLI's stderr.
 *
 * <p>stderr is never parsed: it is the only place a CLI explains a failure in its own words, and that
 * explanation belongs in the run's evidence. Keeping the last N characters bound is what makes storing it
 * safe — a CLI that loops on a warning cannot fill the heap.
 */
public final class StderrTail implements AutoCloseable {

    public static final int DEFAULT_MAX_CHARS = 65_536;

    private final InputStream source;
    private final int maxChars;
    private final Deque<String> lines = new ArrayDeque<>();
    private int chars;
    private final Thread thread;

    public StderrTail(InputStream source) { this(source, DEFAULT_MAX_CHARS); }

    public StderrTail(InputStream source, int maxChars) {
        if (source == null) throw new IllegalArgumentException("source is required");
        if (maxChars <= 0) throw new IllegalArgumentException("maxChars must be positive");
        this.source = source;
        this.maxChars = maxChars;
        this.thread = Thread.ofVirtual().name("stderr-tail").unstarted(this::drain);
    }

    public void start() { thread.start(); }

    private void drain() {
        try (var reader = new BufferedReader(new InputStreamReader(source, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) add(line);
        } catch (IOException ignored) {
            // A closed stderr pipe during shutdown is not an event.
        }
    }

    private void add(String line) {
        String value = line.length() > maxChars ? line.substring(line.length() - maxChars) : line;
        synchronized (lines) {
            lines.addLast(value);
            chars += value.length();
            while (chars > maxChars) chars -= lines.removeFirst().length();
        }
    }

    public List<String> tail() {
        synchronized (lines) { return List.copyOf(lines); }
    }

    /** The last {@code count} lines joined, for one evidence string. */
    public String joined(int count) {
        List<String> snapshot = tail();
        int from = Math.max(0, snapshot.size() - count);
        return String.join("\n", snapshot.subList(from, snapshot.size()));
    }

    @Override public void close() {
        thread.interrupt();
        try { source.close(); } catch (IOException ignored) { }
    }
}
