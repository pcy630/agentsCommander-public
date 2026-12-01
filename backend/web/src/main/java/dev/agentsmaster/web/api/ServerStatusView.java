package dev.agentsmaster.web.api;

import dev.agentsmaster.persistence.ServerStatusRepository;
import java.time.Duration;
import java.time.Instant;

/**
 * The runner's last sample, as the diagnostics drawer reads it (defect 6).
 *
 * <p>The runner has been sampling CPU, memory and the configured volumes every three seconds since V11;
 * only a read was missing. This view adds exactly two derived facts and nothing else:
 *
 * <ul>
 *   <li>{@code ageSeconds} and {@code stale} — how old the sample is, so "12% CPU" cannot be read as a
 *       live number when the runner died ten minutes ago. {@code STALE_AFTER} lives in the repository
 *       because V11's table comment already states the same ten seconds; two constants would drift.</li>
 *   <li>No storage path. The runner knows which host directory a volume is, and records it for its own
 *       logs, but the table was designed not to hold a path inventory and the gateway never publishes
 *       one.</li>
 * </ul>
 */
public final class ServerStatusView {

    private ServerStatusView() {}

    public record Cpu(Integer cores, Double usagePercent, java.util.List<Double> loadAverage) {}

    public record Memory(long totalBytes, long usedBytes, long availableBytes, Double usagePercent) {}

    /** One volume the operator configured, addressed by its logical name only. */
    public record Storage(String name, Long totalBytes, Long usedBytes, Long availableBytes, Double usagePercent,
                          String error) {}

    /** What the drawer shows. Nulls mean "not sampled", never a zero that looks measured. */
    public record View(Instant sampledAt, Long ageSeconds, boolean stale, Cpu cpu, Memory memory,
                       java.util.List<Storage> storage, Instant runnerHeartbeatAt) {}

    /** The answer before the runner ever sampled: nothing is known, and it says so. */
    public static View empty() {
        return new View(null, null, true, null, null, java.util.List.of(), null);
    }

    /**
     * Projects one stored sample.
     *
     * @param now the instant {@code stale} is judged against, passed in so a test can age a sample
     *            without sleeping
     */
    public static View of(ServerStatusRepository.Snapshot snapshot, Instant now) {
        if (snapshot == null) return empty();
        Long age = snapshot.sampledAt() == null ? null
            : Math.max(0, Duration.between(snapshot.sampledAt(), now).getSeconds());
        boolean stale = age == null || age > ServerStatusRepository.STALE_AFTER.getSeconds();
        var storage = (snapshot.storage() == null ? java.util.List.<ServerStatusRepository.StorageEntry>of()
            : snapshot.storage()).stream()
            .map(entry -> new Storage(entry.name(), entry.totalBytes(), entry.usedBytes(),
                entry.availableBytes(), entry.usagePercent(), entry.error()))
            .toList();
        return new View(snapshot.sampledAt(), age, stale,
            new Cpu(snapshot.cpuCores(), snapshot.cpuUsagePercent(), snapshot.loadAverage()),
            new Memory(snapshot.memoryTotalBytes(), snapshot.memoryUsedBytes(), snapshot.memoryAvailableBytes(),
                snapshot.memoryUsagePercent()),
            storage, snapshot.runnerHeartbeatAt());
    }
}
