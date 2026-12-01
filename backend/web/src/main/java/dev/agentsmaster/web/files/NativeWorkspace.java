package dev.agentsmaster.web.files;

import static dev.agentsmaster.web.files.ProjectFilesException.Code.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.*;
import java.util.concurrent.*;

/** Framed protocol to existing host primitives. No shell or user-supplied executable is used. */
final class NativeWorkspace implements AutoCloseable {
    private static final ScheduledThreadPoolExecutor DEADLINES = new ScheduledThreadPoolExecutor(1, r -> {
        Thread thread = new Thread(r, "workspace-files-deadlines"); thread.setDaemon(true); return thread;
    });
    static { DEADLINES.setRemoveOnCancelPolicy(true); }
    private static Path executable;
    private final Process process;
    private final DataInputStream input;
    private final OutputStream output;
    private final ScheduledFuture<?> deadline;
    private String[] entryFields;

    NativeWorkspace(Path root) throws IOException {
        boolean windows = System.getProperty("os.name").startsWith("Windows");
        Path helper = helper(windows);
        var command = windows ? List.of(helper.toString(), encode(root.toString()))
            : List.of("python3", "-I", "-u", helper.toString(), encode(root.toString()));
        process = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        input = new DataInputStream(new BufferedInputStream(process.getInputStream(), 16 * 1024));
        output = process.getOutputStream();
        deadline = DEADLINES.schedule(process::destroyForcibly, 30, TimeUnit.SECONDS);
        try { expect("READY"); } catch (IOException | RuntimeException failure) { close(); throw failure; }
    }

    private static synchronized Path helper(boolean windows) throws IOException {
        if (executable != null) return executable;
        Path directory = Files.createTempDirectory("agentsmaster-files-runtime-");
        String resource = windows ? "workspace-files.cs" : "workspace-files.py";
        Path source = directory.resolve(resource);
        Path binary = directory.resolve("workspace-files.exe");
        try {
        try (var stream = NativeWorkspace.class.getResourceAsStream(resource)) {
            if (stream == null) throw new IOException("Missing secure workspace helper");
            Files.copy(stream, source);
        }
        if (!windows) {
            if (!System.getProperty("os.name").equals("Linux")) throw new IOException("Unsupported secure workspace platform");
            executable = source;
            directory.toFile().deleteOnExit(); source.toFile().deleteOnExit();
            return source;
        }
        Path compiler = Path.of(System.getenv("SystemRoot"), "Microsoft.NET", "Framework64", "v4.0.30319", "csc.exe");
        var compile = new ProcessBuilder(compiler.toString(), "/nologo", "/target:exe", "/out:" + binary, source.toString())
            .redirectError(ProcessBuilder.Redirect.DISCARD).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        try {
            if (!compile.waitFor(30, TimeUnit.SECONDS) || compile.exitValue() != 0) {
                compile.destroyForcibly(); compile.waitFor(2, TimeUnit.SECONDS);
                throw new IOException("Secure workspace helper compiler unavailable");
            }
        } catch (InterruptedException interrupted) {
            compile.destroyForcibly(); Thread.currentThread().interrupt(); throw new IOException(interrupted);
        }
        directory.toFile().deleteOnExit(); source.toFile().deleteOnExit(); binary.toFile().deleteOnExit();
        executable = binary;
        return binary;
        } finally {
            if (executable == null) {
                Files.deleteIfExists(binary); Files.deleteIfExists(source); Files.deleteIfExists(directory);
            }
        }
    }

    DirectoryStream<Path> list(String relative) throws IOException {
        send("LIST\t" + encode(relative));
        return new DirectoryStream<>() {
            @Override public Iterator<Path> iterator() {
                return new Iterator<>() {
                    String[] pending;
                    boolean ended;
                    @Override public boolean hasNext() {
                        if (pending != null) return true;
                        if (ended) return false;
                        try {
                            String line = line();
                            if (line.equals("DONE")) { ended = true; return false; }
                            pending = line.split("\t", -1);
                            if (pending.length != 4 || !pending[0].equals("ENTRY")) throw new IOException("Invalid listing frame");
                            return true;
                        } catch (IOException failure) { throw new DirectoryIteratorException(failure); }
                    }
                    @Override public Path next() {
                        if (!hasNext()) throw new NoSuchElementException();
                        var current = pending; pending = null;
                        entryFields = current;
                        return Path.of(new String(Base64.getDecoder().decode(current[1]), StandardCharsets.UTF_8));
                    }
                };
            }
            @Override public void close() { /* Session close terminates an unfinished enumeration. */ }
        };
    }
    BasicFileAttributes entryAttributes() { return new Attributes(entryFields[2], Long.parseLong(entryFields[3])); }

    WorkspacePathAccess.OpenFile open(String relative) throws IOException {
        send("OPEN\t" + encode(relative));
        String header = line();
        if (!header.startsWith("FILE\t")) throw new IOException("Invalid file frame");
        return new WorkspacePathAccess.OpenFile(this, Long.parseLong(header.substring(5)));
    }

    InputStream copyStream() throws IOException {
        send("COPY");
        return new InputStream() {
            int remaining;
            boolean ended;
            @Override public int read() throws IOException {
                byte[] one = new byte[1]; return read(one, 0, 1) == -1 ? -1 : one[0] & 255;
            }
            @Override public int read(byte[] bytes, int offset, int length) throws IOException {
                Objects.checkFromIndexSize(offset, length, bytes.length);
                if (length == 0) return 0;
                if (ended) return -1;
                if (remaining == 0) {
                    remaining = input.readInt();
                    if (remaining == 0) { ended = true; return -1; }
                    if (remaining < 0 || remaining > 16384) throw new IOException("Invalid content frame");
                }
                int count = input.read(bytes, offset, Math.min(length, remaining));
                if (count < 0) throw new EOFException("Incomplete secure file read");
                remaining -= count;
                return count;
            }
        };
    }

    private void send(String command) throws IOException {
        output.write((command + "\n").getBytes(StandardCharsets.US_ASCII)); output.flush();
    }
    void expect(String expected) throws IOException {
        if (!line().equals(expected)) throw new IOException("Invalid helper response");
    }
    private String line() throws IOException {
        var bytes = new ByteArrayOutputStream();
        for (int value; (value = input.read()) != '\n';) {
            if (value < 0) throw new EOFException("Secure workspace helper unavailable");
            if (bytes.size() >= 32768) throw new IOException("Oversized helper response");
            bytes.write(value);
        }
        String result = bytes.toString(StandardCharsets.US_ASCII);
        if (result.startsWith("ERR\t")) {
            try { throw new ProjectFilesException(ProjectFilesException.Code.valueOf(result.substring(4))); }
            catch (IllegalArgumentException invalid) { throw new IOException("Unknown helper error", invalid); }
        }
        return result;
    }
    private static String encode(String value) { return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8)); }

    @Override public void close() throws IOException {
        deadline.cancel(false);
        try { output.close(); } finally {
            try {
                // EOF lets native finally blocks close their handles before process termination is signalled.
                // An unfinished large listing may be blocked writing; terminate that bounded fallback.
                if (!process.waitFor(200, TimeUnit.MILLISECONDS)) process.destroyForcibly();
                if (!process.waitFor(2, TimeUnit.SECONDS)) throw new IOException("Secure workspace helper did not terminate");
            } catch (InterruptedException interrupted) {
                process.destroyForcibly(); Thread.currentThread().interrupt(); throw new IOException(interrupted);
            }
            finally { input.close(); }
        }
    }

    record Attributes(String kind, long size) implements BasicFileAttributes {
        public FileTime lastModifiedTime() { return FileTime.fromMillis(0); }
        public FileTime lastAccessTime() { return lastModifiedTime(); }
        public FileTime creationTime() { return lastModifiedTime(); }
        public boolean isRegularFile() { return kind.equals("FILE"); }
        public boolean isDirectory() { return kind.equals("DIRECTORY"); }
        public boolean isSymbolicLink() { return false; }
        public boolean isOther() { return !isRegularFile() && !isDirectory(); }
        public Object fileKey() { return null; }
    }
}
