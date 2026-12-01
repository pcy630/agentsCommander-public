package dev.agentsmaster.web.files;

import static dev.agentsmaster.web.files.ProjectFilesException.Code.*;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;

/** A workspace session whose native helper retains the root handle until close. */
final class WorkspacePathAccess implements AutoCloseable {
    private final NativeWorkspace nativeAccess;

    WorkspacePathAccess(Path directory) throws IOException {
        nativeAccess = new NativeWorkspace(directory.toAbsolutePath().normalize());
    }

    static String relative(String value, boolean allowRoot) {
        if (value == null || value.length() > 4096 || value.indexOf('\0') >= 0 || value.indexOf('\\') >= 0
            || value.startsWith("/") || value.matches("^[A-Za-z]:.*")) throw new ProjectFilesException(INVALID_PATH);
        if (value.isEmpty()) {
            if (allowRoot) return "";
            throw new ProjectFilesException(INVALID_PATH);
        }
        boolean windows = System.getProperty("os.name").startsWith("Windows");
        for (String component : value.split("/", -1)) {
            if (component.isEmpty() || component.equals(".") || component.equals("..")
                || component.equalsIgnoreCase(".git")
                || (windows && (component.indexOf(':') >= 0 || component.endsWith(".") || component.endsWith(" "))))
                throw new ProjectFilesException(INVALID_PATH);
        }
        try {
            if (Path.of(value).isAbsolute()) throw new ProjectFilesException(INVALID_PATH);
        } catch (java.nio.file.InvalidPathException invalid) { throw new ProjectFilesException(INVALID_PATH); }
        return value;
    }

    List<ProjectFilesService.Entry> list(String relative, int offset, int limit) throws IOException {
        try (var listing = nativeAccess.list(relative)) {
            return collect(listing, ignored -> nativeAccess.entryAttributes(), relative, offset, limit);
        }
    }

    OpenFile open(String relative) throws IOException { return nativeAccess.open(relative); }

    private interface AttributeReader { BasicFileAttributes read(Path path) throws IOException; }
    private static List<ProjectFilesService.Entry> collect(DirectoryStream<Path> listing, AttributeReader reader,
            String relative, int offset, int limit) {
        // Offset counts visible entries in filesystem enumeration order. Only the returned page is retained.
        // Concurrent directory mutations can shift pages; clients should restart at zero to refresh.
        var page = new ArrayList<ProjectFilesService.Entry>(limit + 1);
        long skipped = 0;
        for (var path : listing) {
            String name = path.getFileName().toString();
            if (name.equalsIgnoreCase(".git")) continue;
            if (skipped++ < offset) continue;
            String target = relative.isEmpty() ? name : relative + "/" + name;
            var entry = new ProjectFilesService.Entry(name, target, "UNAVAILABLE", null, false);
            try {
                relative(target, false);
                var attributes = reader.read(path);
                if (attributes.isDirectory()) entry = new ProjectFilesService.Entry(name, target, "DIRECTORY", null, false);
                else if (attributes.isRegularFile()) entry = new ProjectFilesService.Entry(name, target, "FILE", attributes.size(), true);
            } catch (IOException | ProjectFilesException unreadable) { /* Keep unavailable entries visible. */ }
            page.add(entry);
            if (page.size() == limit + 1) break;
        }
        return page;
    }

    @Override public void close() throws IOException { nativeAccess.close(); }

    static final class OpenFile implements AutoCloseable {
        final BasicFileAttributes before;
        private final NativeWorkspace owner;
        private InputStream input;
        private boolean complete;
        OpenFile(NativeWorkspace owner, long size) {
            this.owner = owner;
            this.before = new NativeWorkspace.Attributes("FILE", size);
        }
        InputStream input() throws IOException {
            if (input == null) input = owner.copyStream();
            return input;
        }
        void unchanged(long bytes) throws IOException {
            input().transferTo(java.io.OutputStream.nullOutputStream());
            owner.expect("DONE");
            complete = true;
            if (bytes != before.size()) throw new ProjectFilesException(FILES_CHANGED);
        }
        @Override public void close() throws IOException {
            if (!complete) owner.close();
        }
    }
}
