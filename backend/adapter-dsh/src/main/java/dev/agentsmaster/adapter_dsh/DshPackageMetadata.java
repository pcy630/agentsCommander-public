package dev.agentsmaster.adapter_dsh;

import dev.agentsmaster.runtime.process.LaunchEntry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * A bounded package declaration tied to the same explicitly named launch entry before and after start.
 * Only the standard direct lib/bin.js entry (or a real link to it) is supported. External npm shims
 * are not interpreted. A package declaration is neither a --version measurement nor proof of the
 * script's authenticity, loaded bytes, interpreter identity, or dependency-tree integrity.
 */
final class DshPackageMetadata {
    private static final int MAX_BYTES = 64 * 1024;
    private static final int MAX_ANCESTORS = 4;
    private static final Path STANDARD_BIN = Path.of("lib", "bin.js");
    private static final Pattern SEMVER = Pattern.compile(
        "(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)"
        + "(?:-([0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*))?"
        + "(?:\\+([0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*))?");
    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
        .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(16)
            .maxDocumentLength(MAX_BYTES).maxStringLength(MAX_BYTES).maxNameLength(256)
            .maxNumberLength(128).build())
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    private DshPackageMetadata() {}

    /** Preparation alone exposes no version. Missing identity or unsupported layouts stay unknown. */
    static Optional<Prepared> prepare(String executable) {
        try {
            if (executable == null || wrapper(Path.of(executable))) return Optional.empty();
            var observed = LaunchEntry.capture(executable);
            if (observed.isEmpty()) return Optional.empty();
            var entry = observed.get();
            if (!entry.realPath().endsWith(STANDARD_BIN)) return Optional.empty();
            var declaration = read(entry);
            if (declaration == null || !entry.unchanged() || !declaration.equals(read(entry)))
                return Optional.empty();
            return Optional.of(new Prepared(entry, declaration));
        } catch (IOException | RuntimeException unavailable) {
            return Optional.empty();
        }
    }

    static final class Prepared {
        private final LaunchEntry before;
        private final Declaration declaration;

        private Prepared(LaunchEntry before, Declaration declaration) {
            this.before = before;
            this.declaration = declaration;
        }

        /**
         * The caller must obtain acceptedEntry from this probe's supervisor.startedEntry(runId).
         * Static capture cannot prove a launch. This helper adds metadata binding, not run ownership.
         * Filesystem operations are finite in count, not guaranteed to finish within a hard deadline.
         */
        Optional<Observed> verify(LaunchEntry acceptedEntry) {
            try {
                if (!before.matches(acceptedEntry) || !acceptedEntry.unchanged()
                    || !declaration.equals(read(acceptedEntry)) || !acceptedEntry.unchanged())
                    return Optional.empty();
                return Optional.of(new Observed(declaration.version(), acceptedEntry.realPath()));
            } catch (IOException | RuntimeException unavailable) {
                return Optional.empty();
            }
        }
    }

    record Observed(String version, Path entryPath) {}
    private record Declaration(Path root, Path manifest, String sha256, String version) {}

    private static Declaration read(LaunchEntry entry) throws IOException {
        Path directory = entry.realPath().getParent();
        for (int depth = 0; directory != null && depth < MAX_ANCESTORS; depth++, directory = directory.getParent()) {
            Path manifest = directory.resolve("package.json");
            BasicFileAttributes attributes;
            try {
                attributes = Files.readAttributes(manifest, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            } catch (NoSuchFileException absent) {
                continue;
            }
            // The nearest manifest is a package boundary, including an invalid or unreadable manifest.
            if (!attributes.isRegularFile() || attributes.size() > MAX_BYTES) return null;
            Path root = directory.toRealPath();
            if (!manifest.toRealPath().equals(root.resolve("package.json"))) return null;
            byte[] bytes;
            try (var input = Files.newInputStream(manifest, LinkOption.NOFOLLOW_LINKS)) {
                bytes = input.readNBytes(MAX_BYTES + 1);
            }
            if (bytes.length > MAX_BYTES) return null;
            var body = JSON.readTree(bytes);
            if (body == null || !body.isObject() || !body.path("name").isString()
                || !"@deepseek-ai/dsh".equals(body.path("name").asString())) return null;
            var version = body.path("version");
            if (!version.isString() || !validVersion(version.asString())) return null;
            var bin = body.path("bin");
            if (!bin.isObject() || !bin.path("dsh").isString()) return null;
            String text = bin.path("dsh").asString();
            if (text.isEmpty() || text.length() > 512 || text.indexOf('\\') >= 0 || text.indexOf(':') >= 0)
                return null;
            Path relative = Path.of(text);
            if (relative.isAbsolute() || !relative.normalize().equals(STANDARD_BIN)) return null;
            Path target = root.resolve(relative).toRealPath();
            if (!target.startsWith(root) || !target.equals(entry.realPath())) return null;
            return new Declaration(root, root.resolve("package.json"), sha256(bytes), version.asString());
        }
        return null;
    }

    private static boolean wrapper(Path entry) {
        Path filename = entry.getFileName();
        if (filename == null) return true;
        String name = filename.toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".cmd") || name.endsWith(".bat") || name.endsWith(".ps1") || name.endsWith(".sh");
    }

    private static boolean validVersion(String version) {
        if (version.length() > 128) return false;
        var matcher = SEMVER.matcher(version);
        if (!matcher.matches()) return false;
        String preRelease = matcher.group(4);
        if (preRelease != null) {
            for (String identifier : preRelease.split("\\.")) {
                boolean numeric = identifier.chars().allMatch(c -> c >= '0' && c <= '9');
                if (numeric && identifier.length() > 1 && identifier.charAt(0) == '0') return false;
            }
        }
        return true;
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }
}
