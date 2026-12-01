package dev.agentsmaster.persistence.workflow;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.DosFileAttributeView;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.TreeMap;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Captures only the declared files. Git reads base objects and writes exclusively to a private index/object store. */
public final class WorkflowCandidateFiles {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int MAX_DIFF_BYTES = 262144;
    private static final int MAX_FILES = 128;
    private static final int MAX_PATH_LENGTH = 4096;
    private static final LocalDateTime ZIP_TIME = LocalDateTime.of(2000, 1, 1, 0, 0);

    private WorkflowCandidateFiles() {}

    public record Payload(byte[] archive, String diff, boolean truncated, List<String> binaryPaths, JsonNode artifacts) {}

    public static Payload capture(Path directory, JsonNode artifactManifest, Path repository, String baseRevision,
                                  String git, long maximumBytes, boolean refreeze) throws Exception {
        if (maximumBytes < 0 || baseRevision == null || !baseRevision.matches("([a-fA-F0-9]{40}|[a-fA-F0-9]{64})"))
            throw new IllegalArgumentException("CANDIDATE_BASE_OR_LIMIT");
        if (artifactManifest == null || !artifactManifest.isArray() || artifactManifest.size() > MAX_FILES)
            throw new IllegalArgumentException("CANDIDATE_MANIFEST");
        if (!Files.isDirectory(directory, NOFOLLOW_LINKS)) throw new IOException("CANDIDATE_DIRECTORY");
        Path root = directory.toRealPath();
        var entries = new TreeMap<String, JsonNode>();
        for (var item : artifactManifest) {
            if (!item.isObject() || item.size() != 3 || !item.path("path").isString()
                    || !item.path("size").isIntegralNumber() || !item.path("size").canConvertToLong()
                    || item.path("size").asLong() < 0 || !item.path("sha256").isString()
                    || !item.path("sha256").asString().matches("[0-9a-f]{64}"))
                throw new IllegalArgumentException("CANDIDATE_MANIFEST");
            String name = item.path("path").asString();
            if (entries.putIfAbsent(name, item) != null) throw new IllegalArgumentException("CANDIDATE_DUPLICATE");
        }

        Path scratch = Files.createTempDirectory("workflow-candidate-");
        try {
            Path index = scratch.resolve("snapshot.git");
            Git commands = new Git(git);
            String commit = commands.line(repository, "rev-parse", "--verify", baseRevision + "^{commit}");
            if (!baseRevision.equalsIgnoreCase(commit)) throw new IOException("CANDIDATE_BASE");
            String objects = commands.line(repository, "rev-parse", "--path-format=absolute", "--git-path", "objects");
            commands.line(scratch, "init", "--quiet", "--bare", "--template=", "--object-format=" +
                    (commit.length() == 40 ? "sha1" : "sha256"), index.toString());
            if (objects.contains("\n") || objects.contains("\r")) throw new IOException("CANDIDATE_OBJECT_PATH");
            Files.writeString(index.resolve("objects/info/alternates"), objects + "\n", UTF_8);
            commands.line(index, "read-tree", commit);

            var artifacts = JSON.createArrayNode();
            var archive = new ByteArrayOutputStream();
            var seen = new HashSet<Path>();
            long remaining = maximumBytes;
            Path blob = scratch.resolve("blob");
            try (var zip = new ZipOutputStream(archive, UTF_8)) {
                for (var entry : entries.entrySet()) {
                    String name = entry.getKey();
                    JsonNode expected = entry.getValue();
                    if (!seen.add(confined(root, name).toRealPath())) throw new IllegalArgumentException("CANDIDATE_DUPLICATE");
                    var metadata = freezeFile(root, name, expected, blob, zip, remaining, refreeze);
                    remaining -= metadata.path("size").asLong();
                    artifacts.add(metadata);
                    String mode = commands.line(index, "ls-tree", "--format=%(objectmode)", commit, "--", name);
                    String oid = commands.line(index, "hash-object", "--no-filters", "-w", blob.toString());
                    // Managed metadata carries content only. Preserve the executable bit of an existing blob.
                    commands.line(index, "update-index", "--add", "--cacheinfo",
                            ("100755".equals(mode) ? "100755" : "100644") + "," + oid + "," + name);
                }
            }

            // Use numstat separately so a truncated patch still identifies later binary files.
            var options = List.of("diff", "--cached", "--no-renames", "--no-color", "--no-ext-diff", "--no-textconv");
            var statsArgs = new ArrayList<>(options);
            statsArgs.addAll(List.of("--numstat", "-z", commit, "--"));
            byte[] stats = commands.output(index, 4 * MAX_PATH_LENGTH * MAX_FILES + 16384, statsArgs);
            var binary = new ArrayList<String>();
            for (String row : new String(stats, UTF_8).split("\u0000")) {
                if (row.startsWith("-\t-\t")) binary.add(row.substring(4));
            }
            var patchArgs = new ArrayList<>(options);
            patchArgs.addAll(List.of("--patch", "--full-index", commit, "--"));
            byte[] patch = commands.output(index, MAX_DIFF_BYTES + 1, patchArgs);
            int end = Math.min(MAX_DIFF_BYTES, patch.length);
            boolean truncated = end < patch.length;
            if (truncated) {
                while (end > 0 && (patch[end] & 0xc0) == 0x80) end--;
            }
            return new Payload(archive.toByteArray(), new String(patch, 0, end, UTF_8).replace('\0', '\uFFFD'),
                    truncated, List.copyOf(binary), artifacts);
        } finally {
            try (var files = Files.walk(scratch)) {
                for (Path path : files.sorted(Comparator.reverseOrder()).toList()) {
                    var dos = Files.getFileAttributeView(path, DosFileAttributeView.class, NOFOLLOW_LINKS);
                    if (dos != null && dos.readAttributes().isReadOnly()) dos.setReadOnly(false);
                    Files.delete(path);
                }
            }
        }
    }

    private static JsonNode freezeFile(Path root, String name, JsonNode expected, Path blob, ZipOutputStream zip,
                                       long remaining, boolean refreeze) throws Exception {
        Path file = confined(root, name);
        var before = Files.readAttributes(file, BasicFileAttributes.class, NOFOLLOW_LINKS);
        if (before.size() > remaining || (!refreeze && before.size() != expected.path("size").asLong()))
            throw new IllegalArgumentException("CANDIDATE_SIZE");
        var member = new ZipEntry(name);
        member.setTimeLocal(ZIP_TIME);
        zip.putNextEntry(member);
        var digest = MessageDigest.getInstance("SHA-256");
        long size = 0;
        try (var in = Files.newInputStream(file, NOFOLLOW_LINKS); var out = Files.newOutputStream(blob)) {
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) != -1) {
                if (n > before.size() - size) throw new IllegalArgumentException("CANDIDATE_CHANGED");
                size += n;
                digest.update(buffer, 0, n);
                zip.write(buffer, 0, n);
                out.write(buffer, 0, n);
            }
        }
        zip.closeEntry();
        var after = Files.readAttributes(confined(root, name), BasicFileAttributes.class, NOFOLLOW_LINKS);
        if (size != before.size() || size != after.size() || !before.lastModifiedTime().equals(after.lastModifiedTime())
                || !java.util.Objects.equals(before.fileKey(), after.fileKey()))
            throw new IllegalArgumentException("CANDIDATE_CHANGED");
        String hash = HexFormat.of().formatHex(digest.digest());
        if (!refreeze && !expected.path("sha256").asString().equals(hash))
            throw new IllegalArgumentException("CANDIDATE_HASH");
        return JSON.createObjectNode().put("path", name).put("size", size).put("sha256", hash);
    }

    private static Path confined(Path root, String name) throws IOException {
        if (name.isBlank() || name.length() > MAX_PATH_LENGTH || name.startsWith(".workflow-result-owner")
                || name.contains("\\") || name.contains(":")) throw new IllegalArgumentException("CANDIDATE_PATH");
        Path cursor = root;
        for (String part : name.split("/", -1)) {
            if (part.isEmpty() || part.equals(".") || part.equals("..") || part.equalsIgnoreCase(".git"))
                throw new IllegalArgumentException("CANDIDATE_PATH");
            cursor = cursor.resolve(part);
            if (Files.isSymbolicLink(cursor) || !cursor.toRealPath().startsWith(root))
                throw new IllegalArgumentException("CANDIDATE_PATH");
        }
        if (!Files.isRegularFile(cursor, NOFOLLOW_LINKS)) throw new IllegalArgumentException("CANDIDATE_FILE");
        return cursor;
    }

    private record Git(String executable) {
        String line(Path cwd, String... args) throws Exception {
            byte[] bytes = output(cwd, 16385, Arrays.asList(args));
            if (bytes.length > 16384) throw new IOException("CANDIDATE_GIT_OUTPUT");
            return new String(bytes, UTF_8).replaceFirst("\\r?\\n$", "");
        }

        byte[] output(Path cwd, int limit, List<String> args) throws Exception {
            var command = new ArrayList<>(List.of(executable, "--literal-pathspecs", "-c", "core.quotepath=false",
                    "-C", cwd.toString()));
            command.addAll(args);
            var builder = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD);
            builder.environment().keySet().removeIf(key -> key.regionMatches(true, 0, "GIT_", 0, 4));
            builder.environment().put("GIT_CONFIG_NOSYSTEM", "1");
            builder.environment().put("GIT_CONFIG_GLOBAL", "/dev/null");
            builder.environment().put("GIT_ATTR_NOSYSTEM", "1");
            builder.environment().put("GIT_NO_REPLACE_OBJECTS", "1");
            var process = builder.start();
            try {
                process.getOutputStream().close();
                var read = new FutureTask<>(() -> {
                    try (var in = process.getInputStream()) {
                        byte[] kept = in.readNBytes(limit);
                        in.transferTo(java.io.OutputStream.nullOutputStream());
                        return kept;
                    }
                });
                Thread.startVirtualThread(read);
                if (!process.waitFor(30, TimeUnit.SECONDS)) throw new IOException("CANDIDATE_GIT_TIMEOUT");
                if (process.exitValue() != 0) throw new IOException("CANDIDATE_GIT_FAILED_" + args.getFirst());
                return read.get(5, TimeUnit.SECONDS);
            } finally {
                if (process.isAlive()) process.destroyForcibly().waitFor();
            }
        }
    }
}
