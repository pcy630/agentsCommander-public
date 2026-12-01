package dev.agentsmaster.runtime.process;

import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Read-only evidence tying a transient invocation to the kernel's current main task and executable. */
final class SystemdLaunchEntry {
    private static final Path PROC = Path.of("/proc");
    private static final int MAX_PROC_BYTES = 8192;
    private static final Pattern INVOCATION = Pattern.compile("[a-f0-9]{32}");
    private static final Set<String> DEAD_STATES = Set.of("Z", "X", "x");

    /**
     * The transient unit admits at most one ExecStartPre to the workload path. Its manager
     * supplies INVOCATION_ID to the helper before ExecStart. The proof is independent of the
     * first systemctl lookup, which might otherwise see a later activation of the same unit.
     */
    record Activation(Path directory) {
        static Activation reserve(Map<String, String> environment) {
            if (environment.keySet().stream().anyMatch(key -> key.equals("INVOCATION_ID")
                || key.equals("ENV") || key.equals("BASH_ENV") || key.equals("SHELLOPTS") || key.equals("BASHOPTS")
                || key.startsWith("BASH_FUNC_") || key.startsWith("LD_"))) return null;
            try {
                if (!Files.isExecutable(Path.of("/bin/sh")) || !Files.isExecutable(Path.of("/usr/bin/mkdir")))
                    return null;
                return new Activation(Files.createTempDirectory(Path.of("/tmp"), "agentsmaster-entry-",
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))));
            } catch (IOException | RuntimeException unavailable) {
                return null;
            }
        }

        String startPre() {
            // The path has a fixed /tmp prefix and a JDK-generated numeric suffix. The colon
            // suppresses systemd's variable expansion; the shell reads the manager's environment.
            return "ExecStartPre=:/bin/sh -c 'exec </dev/null >/dev/null 2>&1; umask 077; /usr/bin/mkdir "
                + directory.resolve("claim") + " && echo \"$INVOCATION_ID\" > " + proof(directory) + "'";
        }

        String invocation() throws IOException {
            var file = proof(directory);
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null;
            try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                byte[] bytes = input.readNBytes(34);
                if (bytes.length != 33 || bytes[32] != '\n') return null;
                String value = new String(bytes, 0, 32, StandardCharsets.US_ASCII);
                return INVOCATION.matcher(value).matches() && !value.equals("0".repeat(32)) ? value : null;
            }
        }

        void retire() {
            // Detach the whole reservation before removing the claim. A loaded, old unit
            // can never regain an empty claim directory during cleanup.
            Path retired = directory.resolveSibling(directory.getFileName() + "-retired");
            try {
                Files.move(directory, retired, StandardCopyOption.ATOMIC_MOVE);
                Files.deleteIfExists(proof(retired));
                Files.deleteIfExists(retired.resolve("claim"));
                Files.deleteIfExists(retired);
            } catch (IOException | RuntimeException unavailable) {
                // Keep a possible occupied claim intact when reservation removal is unproven.
            }
        }

        private static Path proof(Path root) { return root.resolve("claim").resolve("invocation"); }
    }

    record Unit(String invocation, long pid, long mainStart, String group) {
        static Unit read(Map<String, String> state, String unit, String description, long launcherPid) {
            if (!unit.equals(state.get("Id")) || !description.equals(state.get("Description"))
                || !"loaded".equals(state.get("LoadState")) || !"yes".equals(state.get("Transient"))
                || !"exec".equals(state.get("Type")) || !"no".equals(state.get("Restart"))
                || !"1".equals(state.get("StartLimitBurst"))
                || !Set.of("infinity", "18446744073709551615").contains(state.getOrDefault("StartLimitIntervalUSec", ""))
                || !"active".equals(state.get("ActiveState")) || !"running".equals(state.get("SubState"))) {
                return null;
            }
            String invocation = state.getOrDefault("InvocationID", "");
            String group = state.getOrDefault("ControlGroup", "");
            long pid = positive(state.get("MainPID"));
            long mainStart = positive(state.get("ExecMainStartTimestampMonotonic"));
            if (!INVOCATION.matcher(invocation).matches() || invocation.equals("0".repeat(32))
                || pid <= 1 || pid == launcherPid || pid != positive(state.get("ExecMainPID"))
                || mainStart == 0 || !group.startsWith("/") || group.equals("/")) return null;
            return new Unit(invocation, pid, mainStart, group);
        }
    }

    record ProcessIdentity(Object directoryKey, long startTicks, long codeStart, long codeEnd,
                           long stackStart, long dataStart, long argStart) { }

    record Observation(Unit unit, ProcessIdentity process) { }

    static Observation observe(Unit before, LaunchEntry expected, java.util.function.Supplier<Unit> unitAgain)
            throws IOException {
        // Keeping the proc directory open pins this lookup to that task. A numeric PID reopened
        // after exit could resolve to a different task even inside the same lookup.
        try (var directories = Files.newDirectoryStream(PROC)) {
            if (!(directories instanceof SecureDirectoryStream<Path> proc)
                || !"proc".equals(Files.getFileStore(PROC).type())) return null;
            try (var task = proc.newDirectoryStream(Path.of(Long.toString(before.pid())), LinkOption.NOFOLLOW_LINKS)) {
                var first = process(task, before, expected);
                if (first == null || !before.equals(unitAgain.get())) return null;
                var second = process(task, before, expected);
                return first.equals(second) && expected.unchanged() ? new Observation(before, first) : null;
            }
        }
    }

    private static ProcessIdentity process(SecureDirectoryStream<Path> task, Unit unit, LaunchEntry expected)
            throws IOException {
        var attributes = task.getFileAttributeView(BasicFileAttributeView.class).readAttributes();
        if (attributes.fileKey() == null) return null;
        var before = stat(read(task, "stat"), unit.pid(), attributes.fileKey());
        if (before == null || !read(task, "cgroup").lines().anyMatch(("0::" + unit.group())::equals)) return null;
        // Following procfs's exe link stats the kernel-held executable, including a deleted
        // object. Comparing its identity with the captured target rejects scripts/wrappers
        // that resolve to a different image, and rejects replacement of the launch path.
        var exe = task.getFileAttributeView(Path.of("exe"), BasicFileAttributeView.class).readAttributes();
        if (!expected.matchesTarget(exe) || !elf(task)) return null;
        return before.equals(stat(read(task, "stat"), unit.pid(), attributes.fileKey()))
            && read(task, "cgroup").lines().anyMatch(("0::" + unit.group())::equals) ? before : null;
    }

    private static boolean elf(SecureDirectoryStream<Path> task) throws IOException {
        try (var channel = task.newByteChannel(Path.of("exe"), Set.of(java.nio.file.StandardOpenOption.READ));
             var input = Channels.newInputStream(channel)) {
            byte[] head = input.readNBytes(4);
            return head.length == 4 && head[0] == 0x7f && head[1] == 'E' && head[2] == 'L' && head[3] == 'F';
        }
    }

    private static ProcessIdentity stat(String contents, long pid, Object directoryKey) {
        // comm is parenthesized and may itself contain spaces or right parentheses.
        int end = contents.lastIndexOf(')');
        if (!contents.startsWith(pid + " (") || end < 0 || end + 2 >= contents.length()) return null;
        String[] fields = contents.substring(end + 2).stripTrailing().split(" +");
        // fields[0] is /proc/PID/stat field 3. Start time survives exec; memory layout gives
        // an additional change signal when the same task execs another image.
        if (fields.length < 46 || fields[0].length() != 1 || DEAD_STATES.contains(fields[0])) return null;
        long ticks = positive(fields[19]), codeStart = positive(fields[23]), codeEnd = positive(fields[24]),
            stack = positive(fields[25]), data = positive(fields[42]), args = positive(fields[45]);
        if (ticks == 0 || codeStart <= 1 || codeEnd <= codeStart || stack == 0 || data == 0 || args == 0) return null;
        return new ProcessIdentity(directoryKey, ticks, codeStart, codeEnd, stack, data, args);
    }

    private static String read(SecureDirectoryStream<Path> task, String name) throws IOException {
        try (var channel = task.newByteChannel(Path.of(name), Set.of(LinkOption.NOFOLLOW_LINKS));
             var input = Channels.newInputStream(channel)) {
            byte[] bytes = input.readNBytes(MAX_PROC_BYTES + 1);
            if (bytes.length > MAX_PROC_BYTES) throw new IOException("Oversized procfs entry: " + name);
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    private static long positive(String value) {
        if (value == null) return 0;
        try { return Math.max(0, Long.parseLong(value)); }
        catch (NumberFormatException invalid) { return 0; }
    }
}
