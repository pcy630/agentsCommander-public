package dev.agentsmaster.web;

import dev.agentsmaster.persistence.container.ContainerExecutionGate.LocalBinding;
import dev.agentsmaster.persistence.container.ContainerGateControl.Installation;
import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.HashSet;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Fixed installation metadata and the PID1-created immutable local binding. No DB identity inference. */
public final class ContainerInstallation {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Set<String> IDENTITIES = Set.of("installation.id", "deployment.id", "storage.id", "restore.epoch", "install.operation");
    private static final Set<String> PATHS = Set.of("install.marker", "trust.public-key", "evidence.root", "live.identity", "helper.executable", "helper.script", "helper.state-root", "helper.socket-root");
    private static final Set<PosixFilePermission> PRIVATE_FILE = PosixFilePermissions.fromString("rw-------");
    private static final Set<PosixFilePermission> PRIVATE_DIRECTORY = PosixFilePermissions.fromString("rwx------");
    private static final Set<String> LIVE_FIELDS = Set.of("version", "installationId", "deploymentId", "storageId", "restoreEpoch", "installOperation", "incarnation", "pid", "processStart", "bootId");
    private ContainerInstallation() {}

    public record Config(Installation installation, Path marker, Path publicKey, Path evidenceRoot,
                         Path liveIdentity, Path helperExecutable, Path helperScript, Path stateRoot, Path socketRoot) {}

    /** Absent unbound signing trust is allowed. The independently provisioned install marker is required. */
    public static Config load(Path path) {
        Properties values = properties(absolute(path), 32768);
        var keys = new HashSet<>(IDENTITIES); keys.addAll(PATHS);
        if (!values.stringPropertyNames().equals(keys)) throw invalid("INSTALL_CONFIG_KEYS_INVALID");
        Installation installation = installation(values);
        Path marker = configuredPath(values, "install.marker");
        Properties recorded = properties(marker, 8192);
        if (!recorded.stringPropertyNames().equals(IDENTITIES) || !installation.equals(installation(recorded)))
            throw invalid("INSTALL_MARKER_MISMATCH");
        return new Config(installation, marker, configuredPath(values, "trust.public-key"), configuredPath(values, "evidence.root"),
            configuredPath(values, "live.identity"), configuredPath(values, "helper.executable"), configuredPath(values, "helper.script"),
            configuredPath(values, "helper.state-root"), configuredPath(values, "helper.socket-root"));
    }

    private static Installation installation(Properties values) {
        return new Installation(id(values, "installation.id"), id(values, "deployment.id"), id(values, "storage.id"),
            digest(values, "restore.epoch"), digest(values, "install.operation"));
    }
    private static String id(Properties values, String key) {
        String value = values.getProperty(key);
        if (value == null || !value.matches("[A-Za-z0-9][A-Za-z0-9_.:-]{0,511}")) throw invalid("INSTALL_ID_INVALID");
        return value;
    }
    private static String digest(Properties values, String key) {
        String value = values.getProperty(key);
        if (value == null || !value.matches("[0-9a-f]{64}")) throw invalid("INSTALL_DIGEST_INVALID");
        return value;
    }
    private static Path configuredPath(Properties values, String key) {
        String value = values.getProperty(key);
        if (value == null || value.isBlank() || value.length() > 4096) throw invalid("INSTALL_PATH_INVALID");
        return absolute(Path.of(value));
    }
    static Path absolute(Path path) {
        if (path == null || !path.isAbsolute() || !path.normalize().equals(path)) throw invalid("ABSOLUTE_PATH_REQUIRED");
        return path;
    }
    private static Properties properties(Path path, int limit) {
        var values = new Properties() {
            @Override public synchronized Object put(Object key, Object value) {
                if (containsKey(key)) throw invalid("INSTALL_CONFIG_DUPLICATE_KEY");
                return super.put(key, value);
            }
        };
        try { values.load(new StringReader(StandardCharsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT).decode(ByteBuffer.wrap(read(path, limit))).toString())); }
        catch (IOException failure) { throw invalid("INSTALL_CONFIG_UNREADABLE"); }
        return values;
    }
    private static byte[] read(Path path, int limit) {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw invalid("INSTALL_FILE_MISSING");
        try (var channel = Files.newByteChannel(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            var bytes = ByteBuffer.allocate(limit + 1);
            while (bytes.hasRemaining() && channel.read(bytes) != -1) { }
            if (bytes.position() > limit) throw invalid("INSTALL_FILE_TOO_LARGE");
            return java.util.Arrays.copyOf(bytes.array(), bytes.position());
        } catch (IOException failure) { throw invalid("INSTALL_FILE_UNREADABLE"); }
    }

    /** Only the actual application PID1 may create this file. Existing identities are never replaced. */
    public static LocalBinding capture(Config config) {
        linux();
        if (ProcessHandle.current().pid() != 1) throw invalid("CONTAINER_PID1_REQUIRED");
        Installation installation = config.installation();
        String incarnation = UUID.randomUUID().toString();
        var body = JSON.createObjectNode().put("version", 1).put("installationId", installation.installationId())
            .put("deploymentId", installation.deploymentId()).put("storageId", installation.storageId())
            .put("restoreEpoch", installation.restoreEpoch()).put("installOperation", installation.operationId())
            .put("incarnation", incarnation).put("pid", 1).put("processStart", processStart()).put("bootId", bootId());
        try {
            Path parent = config.liveIdentity().getParent();
            Files.createDirectories(parent, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            if (!parent.toRealPath().equals(parent) || !Files.getOwner(parent).equals(Files.getOwner(Path.of("/proc/1")))
                    || !Files.getPosixFilePermissions(parent).equals(PRIVATE_DIRECTORY))
                throw invalid("LIVE_IDENTITY_DIRECTORY_INVALID");
            byte[] bytes = JSON.writeValueAsBytes(body);
            try (var channel = FileChannel.open(config.liveIdentity(), Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS),
                    PosixFilePermissions.asFileAttribute(PRIVATE_FILE))) {
                var buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            try (var directory = FileChannel.open(parent, StandardOpenOption.READ)) { directory.force(true); }
        } catch (IOException failure) { throw invalid("LIVE_IDENTITY_CREATE_REFUSED"); }
        return binding(config, incarnation);
    }

    /** Attach to PID1's existing immutable record; the caller's JVM identity is never a replacement. */
    public static LocalBinding attach(Config config) {
        linux();
        Path path = config.liveIdentity();
        try {
            if (!path.getParent().toRealPath().equals(path.getParent())
                    || !Files.getOwner(path.getParent()).equals(Files.getOwner(Path.of("/proc/1")))
                    || !Files.getPosixFilePermissions(path.getParent()).equals(PRIVATE_DIRECTORY)
                    || !Files.getOwner(path, LinkOption.NOFOLLOW_LINKS).equals(Files.getOwner(Path.of("/proc/1")))
                    || !Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS).equals(PRIVATE_FILE))
                throw invalid("LIVE_IDENTITY_FILE_INVALID");
            JsonNode body = JSON.readTree(read(path, 8192));
            if (body == null || !body.isObject() || !new HashSet<>(body.propertyNames()).equals(LIVE_FIELDS)
                    || !body.path("version").isIntegralNumber() || !"1".equals(body.path("version").toString())
                    || !body.path("pid").isIntegralNumber() || !"1".equals(body.path("pid").toString()))
                throw invalid("LIVE_IDENTITY_INVALID");
            Installation i = config.installation();
            if (!i.installationId().equals(text(body, "installationId")) || !i.deploymentId().equals(text(body, "deploymentId"))
                    || !i.storageId().equals(text(body, "storageId")) || !i.restoreEpoch().equals(text(body, "restoreEpoch"))
                    || !i.operationId().equals(text(body, "installOperation")) || !processStart().equals(text(body, "processStart"))
                    || !bootId().equals(text(body, "bootId"))) throw invalid("LIVE_IDENTITY_MISMATCH");
            String incarnation = text(body, "incarnation");
            if (!UUID.fromString(incarnation).toString().equals(incarnation)) throw invalid("LIVE_IDENTITY_INVALID");
            return binding(config, incarnation);
        } catch (IOException failure) { throw invalid("LIVE_IDENTITY_UNAVAILABLE"); }
    }
    private static String text(JsonNode body, String name) {
        JsonNode value = body.get(name);
        if (value == null || !value.isString()) throw invalid("LIVE_IDENTITY_INVALID");
        return value.asString();
    }
    private static LocalBinding binding(Config c, String incarnation) {
        Installation i = c.installation();
        return new LocalBinding(i.installationId(), i.deploymentId(), i.storageId(), i.restoreEpoch(), incarnation);
    }
    private static void linux() {
        if (!System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("linux"))
            throw invalid("CONTAINER_LINUX_REQUIRED");
    }
    private static String processStart() {
        return ProcessHandle.of(1).filter(ProcessHandle::isAlive).flatMap(p -> p.info().startInstant())
            .map(Instant::toString).orElseThrow(() -> invalid("CONTAINER_PID1_UNAVAILABLE"));
    }
    private static String bootId() {
        try {
            String value = Files.readString(Path.of("/proc/sys/kernel/random/boot_id"), StandardCharsets.US_ASCII).strip();
            if (!UUID.fromString(value).toString().equals(value)) throw invalid("CONTAINER_BOOT_ID_INVALID");
            return value;
        } catch (IOException failure) { throw invalid("CONTAINER_BOOT_ID_UNAVAILABLE"); }
    }
    private static IllegalArgumentException invalid(String reason) { return new IllegalArgumentException(reason); }
}
