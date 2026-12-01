package dev.agentsmaster.runner;

import dev.agentsmaster.persistence.ServerStatusRepository;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit proof (no /proc, no database) that the sampling service never invents a CPU percentage from a
 * single reading, derives it from counter deltas once a baseline exists, and survives a failed host
 * probe without throwing or going silent.
 */
class ServerStatusServiceTest {
    private final List<ServerStatusRepository.Snapshot> writes = new ArrayList<>();

    private ServerStatusService service(ServerStatusService.Sampler sampler) {
        return new ServerStatusService(sampler, writes::add);
    }

    private static ServerStatusService.RawSample raw(long totalJiffies, long idleJiffies, List<Double> loadAverage, long memTotal, long memFree) {
        return new ServerStatusService.RawSample(8, totalJiffies, idleJiffies, loadAverage, memTotal, memFree,
            List.of(new ServerStatusRepository.StorageEntry("workspace", "/var/lib/agentsmaster-runtime", 100L, 40L, 60L, 40.0, null)));
    }

    @Test void firstSampleHasNoCpuUsageBecauseThereIsNoBaseline() {
        var service = service(() -> raw(1_000, 900, List.of(0.1, 0.2, 0.3), 1_000, 400));
        service.sampleOnce();

        var snapshot = writes.getLast();
        assertNull(snapshot.cpuUsagePercent(), "the first sample must not invent a CPU percentage");
        assertNotNull(snapshot.sampledAt());
        assertNotNull(snapshot.runnerHeartbeatAt());
        assertEquals("host", snapshot.sourceScope());
        assertEquals("host", snapshot.memoryScope());
        assertEquals(600L, snapshot.memoryUsedBytes(), "used memory is host total minus available");
        assertEquals(60.0, snapshot.memoryUsagePercent().doubleValue());
    }

    @Test void secondSampleComputesTheCounterDeltaAndKeepsUnavailableLoadNull() {
        long[] totals = {1_000, 2_000};
        long[] idles = {900, 1_500};
        var step = new int[]{0};
        var service = service(() -> {
            int index = Math.min(step[0]++, 1);
            return raw(totals[index], idles[index], null, 1_000, 400);
        });

        service.sampleOnce();
        service.sampleOnce();

        // deltaTotal = 1000, deltaIdle = 600 -> usage = 100 * (1 - 0.6) = 40.0
        assertEquals(40.0, writes.getLast().cpuUsagePercent().doubleValue());
        assertNull(writes.getLast().loadAverage(), "an unavailable load average stays null");
        assertEquals(2, writes.size());
    }

    @Test void aFailedHostProbeIsReportedWithoutThrowingAndStillRefreshesTheHeartbeat() {
        var failing = new ServerStatusService.Sampler() {
            private int calls;
            public ServerStatusService.RawSample sample() {
                if (calls++ == 0) return raw(1_000, 900, null, 1_000, 400);
                throw new IllegalStateException("/proc is unavailable");
            }
        };
        var service = service(failing);

        service.sampleOnce();
        var sampled = writes.getLast();
        assertDoesNotThrow(service::sampleOnce, "a probe failure must never escape the sampler loop");

        assertEquals(2, writes.size(), "a failed probe still publishes a heartbeat snapshot");
        var heartbeat = writes.getLast();
        assertNotNull(heartbeat.runnerHeartbeatAt(), "the runner stays visibly alive");
        assertNotNull(heartbeat.sampledAt());

        // A failed probe refreshes liveness while keeping the last honest sample intact: the sample time
        // and every metric survive, and only the heartbeat moves forward.
        assertEquals(sampled.sampledAt(), heartbeat.sampledAt(), "a failed probe keeps the last real sample time");
        assertEquals(sampled.cpuCores(), heartbeat.cpuCores(), "a failed probe must not drop the last CPU core count");
        assertEquals(sampled.cpuUsagePercent(), heartbeat.cpuUsagePercent(), "a failed probe must not drop the last CPU usage");
        assertEquals(sampled.memoryUsagePercent(), heartbeat.memoryUsagePercent(), "a failed probe must not drop the last memory usage");
        assertEquals(sampled.storage(), heartbeat.storage(), "a failed probe must not drop the last storage reading");
        assertFalse(heartbeat.runnerHeartbeatAt().isBefore(sampled.runnerHeartbeatAt()),
            "the heartbeat must advance, never move backwards (equals allowed for coarse clocks)");
    }

    @Test void aProbeFailureBeforeAnySuccessPublishesAnHonestHeartbeatWithoutMetrics() {
        var service = service(() -> { throw new IllegalStateException("no /proc/stat"); });
        assertDoesNotThrow(service::sampleOnce);

        var heartbeat = writes.getLast();
        assertNotNull(heartbeat.runnerHeartbeatAt());
        assertNull(heartbeat.sampledAt(), "without a successful probe there is no sample time to report");
        assertNull(heartbeat.cpuUsagePercent(), "no metrics are invented when the probe never succeeded");
        assertEquals(0L, heartbeat.memoryTotalBytes());
        assertTrue(heartbeat.storage().isEmpty());
    }
}
