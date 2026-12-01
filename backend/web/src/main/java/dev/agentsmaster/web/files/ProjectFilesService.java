package dev.agentsmaster.web.files;

import static dev.agentsmaster.web.files.ProjectFilesException.Code.*;

import dev.agentsmaster.web.git.ProjectDirectories;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Browses actual project files and prepares bounded, disposable downloads before sending headers. */
public final class ProjectFilesService {
    public static final int MAX_FILES = 100;
    public static final long MAX_TOTAL_BYTES = 100L * 1024 * 1024;
    public record Entry(String name, String path, String kind, Long sizeBytes, boolean downloadable) {}
    public record Limits(int maxFiles, long maxTotalBytes) {}
    public record Listing(String path, List<Entry> entries, Integer nextOffset, Limits limits) {}
    private final ProjectDirectories directories;
    // Includes prepared responses until their transfer finishes, keeping temporary disk use bounded.
    private final Semaphore downloads = new Semaphore(2);
    private final Semaphore listings = new Semaphore(2);

    public ProjectFilesService(ProjectDirectories directories) { this.directories = Objects.requireNonNull(directories); }

    public Listing list(UUID conversationId, String path, int offset, int limit) {
        String relative = WorkspacePathAccess.relative(path, true);
        if (offset < 0 || limit < 1 || limit > 200) throw new ProjectFilesException(INVALID_PATH);
        if (!listings.tryAcquire()) throw new ProjectFilesException(FILES_UNAVAILABLE);
        try (var access = new WorkspacePathAccess(directory(conversationId))) {
            var entries = access.list(relative, offset, limit);
            boolean more = entries.size() > limit;
            if (more && (long) offset + limit > Integer.MAX_VALUE) throw new ProjectFilesException(INVALID_PATH);
            return new Listing(relative, List.copyOf(entries.subList(0, Math.min(limit, entries.size()))),
                more ? offset + limit : null, new Limits(MAX_FILES, MAX_TOTAL_BYTES));
        } catch (NoSuchFileException missing) { throw new ProjectFilesException(FILES_NOT_FOUND); }
        catch (IOException | java.nio.file.DirectoryIteratorException failure) {
            throw new ProjectFilesException(FILES_UNAVAILABLE, failure);
        } finally { listings.release(); }
    }

    public Prepared prepare(UUID conversationId, List<String> selection) {
        if (selection == null || selection.isEmpty() || selection.size() > MAX_FILES)
            throw new ProjectFilesException(INVALID_SELECTION);
        var paths = selection.stream().map(path -> WorkspacePathAccess.relative(path, false)).toList();
        if (new HashSet<>(paths).size() != paths.size()) throw new ProjectFilesException(INVALID_SELECTION);
        Path directory = directory(conversationId);
        if (!downloads.tryAcquire()) throw new ProjectFilesException(FILES_UNAVAILABLE);
        Path temporary = null;
        boolean transferred = false;
        try {
            Prepared prepared;
            try (var access = new WorkspacePathAccess(directory)) {
                temporary = Files.createTempFile("agentsmaster-download-", ".tmp");
                boolean archive = paths.size() > 1;
                long total = 0;
                try (var bytes = Files.newOutputStream(temporary)) {
                    if (archive) {
                        try (var zip = new ZipOutputStream(bytes, StandardCharsets.UTF_8)) {
                            for (String path : paths) {
                                zip.putNextEntry(new ZipEntry(path));
                                total += copy(access, path, zip, MAX_TOTAL_BYTES - total);
                                zip.closeEntry();
                            }
                        }
                    } else total = copy(access, paths.getFirst(), bytes, MAX_TOTAL_BYTES);
                }
                String fileName = archive ? "workspace-files.zip" : Path.of(paths.getFirst()).getFileName().toString();
                prepared = new Prepared(temporary, fileName, archive ? "application/zip" : "application/octet-stream",
                    Files.size(temporary), downloads);
            }
            // Transfer ownership only after all input directory handles have also closed successfully.
            transferred = true;
            return prepared;
        } catch (NoSuchFileException missing) { throw new ProjectFilesException(FILES_NOT_FOUND); }
        catch (IOException failure) { throw new ProjectFilesException(FILES_UNAVAILABLE, failure); }
        finally {
            if (!transferred) {
                try { if (temporary != null) Files.deleteIfExists(temporary); }
                catch (IOException failedDelete) { System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING, "temporary download cleanup failed", failedDelete); }
                finally { downloads.release(); }
            }
        }
    }

    private static long copy(WorkspacePathAccess access, String path, OutputStream output, long remaining) throws IOException {
        try (var file = access.open(path)) {
            if (file.before.size() > remaining) throw new ProjectFilesException(DOWNLOAD_LIMIT_EXCEEDED);
            byte[] buffer = new byte[16 * 1024];
            var input = file.input();
            long copied = 0;
            for (int count; (count = input.read(buffer)) != -1;) {
                if (count > remaining - copied) throw new ProjectFilesException(DOWNLOAD_LIMIT_EXCEEDED);
                output.write(buffer, 0, count); copied += count;
            }
            file.unchanged(copied);
            return copied;
        }
    }

    private Path directory(UUID id) {
        Path directory = id == null ? null : directories.directoryOf(id);
        if (directory == null) throw new ProjectFilesException(FILES_NOT_FOUND);
        return directory;
    }

    public static final class Prepared implements AutoCloseable {
        private final Path file;
        private final String fileName;
        private final String contentType;
        private final long length;
        private final Semaphore permits;
        private final AtomicBoolean closed = new AtomicBoolean();
        Prepared(Path file, String fileName, String contentType, long length, Semaphore permits) {
            this.file = file; this.fileName = fileName; this.contentType = contentType; this.length = length; this.permits = permits;
        }
        public Path file() { return file; }
        public String fileName() { return fileName; }
        public String contentType() { return contentType; }
        public long length() { return length; }
        @Override public void close() throws IOException {
            if (closed.compareAndSet(false, true)) try { Files.deleteIfExists(file); } finally { permits.release(); }
        }
    }
}
