package dev.agentsmaster.runner;

import dev.agentsmaster.persistence.ServerStatusRepository;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Samples the host every ~3 s on a daemon thread and upserts the single latest snapshot. CPU usage is
 * derived from {@code /proc/stat} counter deltas and stays null on the first sample; memory is real
 * machine memory (never JVM heap); storage reports only the configured business volumes by logical
 * name. The host probe is a {@link Sampler} seam so tests never depend on {@code /proc}.
 */
public final class ServerStatusService implements AutoCloseable {
    private static final System.Logger LOG = System.getLogger(ServerStatusService.class.getName());
    /** A heartbeat older than this marks the sample stale. */
    public static final Duration STALE_AFTER = Duration.ofSeconds(10);
    private static final Duration SAMPLE_PERIOD = Duration.ofSeconds(3);

    /** Raw, per-call host reading. CPU counters are absolute; deltas are computed by the service. */
    @FunctionalInterface public interface Sampler { RawSample sample(); }

    /** Where the latest snapshot goes. Keeps this service free of persistence wiring in tests. */
    @FunctionalInterface public interface Sink { void write(ServerStatusRepository.Snapshot snapshot); }

    public record RawSample(int cpuCores, long cpuTotalJiffies, long cpuIdleJiffies, List<Double> loadAverage,
                            long memoryTotalBytes, long memoryAvailableBytes,
                            List<ServerStatusRepository.StorageEntry> storage) {}

    private final Sampler sampler;
    private final Sink sink;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
        var thread = new Thread(runnable, "runner-server-status");
        thread.setDaemon(true);
        return thread;
    });
    private RawSample previous;
    private ServerStatusRepository.Snapshot lastWritten;
    private boolean started;

    public ServerStatusService(Sampler sampler, Sink sink) {
        this.sampler = Objects.requireNonNull(sampler, "sampler");
        this.sink = Objects.requireNonNull(sink, "sink");
    }

    /** Sample immediately, then every {@value #SAMPLE_PERIOD} seconds until {@link #close()}. */
    public void start() {
        if (started) return;
        started = true;
        scheduler.scheduleWithFixedDelay(this::sampleSafely, 0, SAMPLE_PERIOD.toMillis(), TimeUnit.MILLISECONDS);
    }

    private void sampleSafely() {
        try { sampleOnce(); }
        catch (RuntimeException failure) { LOG.log(System.Logger.Level.WARNING, "server status sampling failed", failure); }
    }

    /** One sampling cycle: compute the derived metrics and publish the latest snapshot. */
    public void sampleOnce() {
        Instant now = Instant.now();
        RawSample current;
        try {
            current = sampler.sample();
        } catch (RuntimeException failure) {
            LOG.log(System.Logger.Level.WARNING, "host probe failed; keeping the runner heartbeat alive", failure);
            publishHeartbeat(now);
            return;
        }
        Double usagePercent = cpuUsage(previous, current);
        previous = current;
        long usedBytes = Math.max(0, current.memoryTotalBytes() - current.memoryAvailableBytes());
        Double memoryUsagePercent = current.memoryTotalBytes() > 0 ? round(100.0 * usedBytes / current.memoryTotalBytes()) : null;
        lastWritten = new ServerStatusRepository.Snapshot(now, "host", current.cpuCores(), usagePercent, current.loadAverage(),
            "host", current.memoryTotalBytes(), usedBytes, current.memoryAvailableBytes(), memoryUsagePercent, current.storage(), now);
        sink.write(lastWritten);
    }

    /** A failed probe must never look like a dead runner: refresh liveness, keep the last honest sample. */
    private void publishHeartbeat(Instant now) {
        lastWritten = lastWritten == null
            ? new ServerStatusRepository.Snapshot(null, "host", null, null, null, "host", 0L, 0L, 0L, null, List.of(), now)
            : new ServerStatusRepository.Snapshot(lastWritten.sampledAt(), lastWritten.sourceScope(), lastWritten.cpuCores(),
                lastWritten.cpuUsagePercent(), lastWritten.loadAverage(), lastWritten.memoryScope(), lastWritten.memoryTotalBytes(),
                lastWritten.memoryUsedBytes(), lastWritten.memoryAvailableBytes(), lastWritten.memoryUsagePercent(), lastWritten.storage(), now);
        sink.write(lastWritten);
    }

    /** {@code null} without a previous baseline; {@code null} for a nonsensical delta instead of a lie. */
    static Double cpuUsage(RawSample previous, RawSample current) {
        if (previous == null) return null;
        long total = current.cpuTotalJiffies() - previous.cpuTotalJiffies();
        long idle = current.cpuIdleJiffies() - previous.cpuIdleJiffies();
        if (total <= 0 || idle < 0 || idle > total) return null;
        return round(100.0 * (1 - (double) idle / total));
    }

    private static double round(double value) { return Math.round(value * 10.0) / 10.0; }

    @Override public void close() {
        scheduler.shutdownNow();
        try { scheduler.awaitTermination(5, TimeUnit.SECONDS); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
    }

    /** Parse {@code name:path[,name:path...]}; a malformed entry is refused rather than silently dropped. */
    public static List<Volume> parseVolumes(String configured) {
        var volumes = new ArrayList<Volume>();
        for (String entry : configured.split(",")) {
            String trimmed = entry.trim();
            if (trimmed.isEmpty()) continue;
            int separator = trimmed.indexOf(':');
            if (separator <= 0 || separator == trimmed.length() - 1) throw new IllegalArgumentException("Invalid status volume entry: " + trimmed);
            volumes.add(new Volume(trimmed.substring(0, separator).trim(), trimmed.substring(separator + 1).trim()));
        }
        if (volumes.isEmpty()) throw new IllegalArgumentException("At least one status volume must be configured");
        return List.copyOf(volumes);
    }

    /** A logical business volume; the path is used only to read capacity and is never persisted verbatim except as display. */
    public record Volume(String name, String path) {}

    /**
     * Real host probe. Linux {@code /proc} plus {@link FileStore}. A missing load average (non-Linux)
     * is reported as null; an unreadable volume is reported with its error. A missing CPU/memory source
     * fails the whole probe so the service falls back to an honest heartbeat-only snapshot.
     */
    public static final class HostProbe implements Sampler {
        private static final Path PROC_STAT = Path.of("/proc/stat");
        private static final Path PROC_MEMINFO = Path.of("/proc/meminfo");
        private static final Path PROC_LOADAVG = Path.of("/proc/loadavg");
        private final List<Volume> volumes;

        public HostProbe(List<Volume> volumes) { this.volumes = List.copyOf(volumes); }

        @Override public RawSample sample() {
            try {
                var cpu = readCpu();
                long[] memory = readMemory();
                return new RawSample(cpu.cores(), cpu.totalJiffies(), cpu.idleJiffies(), readLoadAverage(), memory[0], memory[1], probeStorage());
            } catch (IOException failure) {
                throw new IllegalStateException("host metrics unavailable: " + failure.getMessage(), failure);
            }
        }

        private Cpu readCpu() throws IOException {
            int cores = 0;
            long total = 0, idle = 0;
            for (String line : Files.readAllLines(PROC_STAT, StandardCharsets.UTF_8)) {
                if (!line.startsWith("cpu")) continue;
                String[] parts = line.trim().split("\\s+");
                if (parts[0].equals("cpu")) {
                    for (int index = 1; index < parts.length; index++) total += Long.parseLong(parts[index]);
                    idle = Long.parseLong(parts[4]) + Long.parseLong(parts[5]); // idle + iowait
                } else {
                    cores++;
                }
            }
            if (cores == 0 || total <= 0) throw new IOException("no usable /proc/stat cpu line");
            return new Cpu(cores, total, idle);
        }

        private long[] readMemory() throws IOException {
            long totalKiB = -1, availableKiB = -1;
            for (String line : Files.readAllLines(PROC_MEMINFO, StandardCharsets.UTF_8)) {
                if (line.startsWith("MemTotal:")) totalKiB = valueKiB(line);
                else if (line.startsWith("MemAvailable:")) availableKiB = valueKiB(line);
                if (totalKiB >= 0 && availableKiB >= 0) break;
            }
            if (totalKiB < 0 || availableKiB < 0) throw new IOException("no usable /proc/meminfo memory totals");
            return new long[]{totalKiB * 1024, Math.min(totalKiB, availableKiB) * 1024};
        }

        private static long valueKiB(String line) {
            return Long.parseLong(line.replaceAll("[^0-9]", ""));
        }

        /** Load averages are optional: a platform without /proc/loadavg reports null, not zero. */
        private List<Double> readLoadAverage() {
            try {
                String[] parts = Files.readString(PROC_LOADAVG, StandardCharsets.UTF_8).trim().split("\\s+");
                if (parts.length < 3) return null;
                return List.of(Double.parseDouble(parts[0]), Double.parseDouble(parts[1]), Double.parseDouble(parts[2]));
            } catch (IOException | NumberFormatException unavailable) {
                return null;
            }
        }

        private List<ServerStatusRepository.StorageEntry> probeStorage() {
            var entries = new ArrayList<ServerStatusRepository.StorageEntry>();
            for (Volume volume : volumes) {
                try {
                    FileStore store = Files.getFileStore(Path.of(volume.path()));
                    long total = store.getTotalSpace();
                    long available = store.getUsableSpace();
                    long used = Math.max(0, total - store.getUnallocatedSpace());
                    Double percent = total > 0 ? round(100.0 * used / total) : null;
                    entries.add(new ServerStatusRepository.StorageEntry(volume.name(), volume.path(), total, used, available, percent, null));
                } catch (IOException | RuntimeException failure) {
                    entries.add(new ServerStatusRepository.StorageEntry(volume.name(), volume.path(), null, null, null, null,
                        "无法读取该目录所在文件系统的容量。"));
                }
            }
            return entries;
        }

        private record Cpu(int cores, long totalJiffies, long idleJiffies) {}
    }
}
