package dev.agentsmaster.web.api;

import static org.junit.jupiter.api.Assertions.*;

import dev.agentsmaster.persistence.ServerStatusRepository;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The two derived facts of the diagnostics read (defect 6): how old the sample is, and whether it still
 * describes the host. Both are decided against a supplied {@code now}, so no test sleeps.
 */
class ServerStatusViewTest {

    private static final Instant SAMPLED = Instant.parse("2026-10-23T12:00:00Z");

    private static ServerStatusRepository.Snapshot snapshot(Instant sampledAt, List<ServerStatusRepository.StorageEntry> storage) {
        return new ServerStatusRepository.Snapshot(sampledAt, "host", 8, 12.4, List.of(0.4, 0.3, 0.2),
            "host", 1000, 410, 590, 41.0, storage, sampledAt);
    }

    @Test
    void aFreshSampleIsNotStaleAndCarriesItsAge() {
        var view = ServerStatusView.of(snapshot(SAMPLED, List.of()), SAMPLED.plusSeconds(4));

        assertEquals(4L, view.ageSeconds());
        assertFalse(view.stale());
        assertEquals(8, view.cpu().cores());
        assertEquals(12.4, view.cpu().usagePercent());
        assertEquals(41.0, view.memory().usagePercent());
    }

    @Test
    void aSampleOlderThanTenSecondsIsStale() {
        assertFalse(ServerStatusView.of(snapshot(SAMPLED, List.of()), SAMPLED.plusSeconds(10)).stale(),
            "ten seconds is still the sample's own window");
        assertTrue(ServerStatusView.of(snapshot(SAMPLED, List.of()), SAMPLED.plusSeconds(11)).stale());
    }

    @Test
    void aClockThatWentBackwardsNeverProducesANegativeAge() {
        assertEquals(0L, ServerStatusView.of(snapshot(SAMPLED, List.of()), SAMPLED.minusSeconds(30)).ageSeconds());
    }

    @Test
    void neverSampledIsStaleWithNoNumbers() {
        var view = ServerStatusView.empty();

        assertNull(view.sampledAt());
        assertNull(view.ageSeconds());
        assertTrue(view.stale(), "an absent sample must not read as a healthy host");
        assertNull(view.cpu());
        assertNull(view.memory());
        assertTrue(view.storage().isEmpty());

        var storedWithoutTime = ServerStatusView.of(snapshot(null, List.of()), SAMPLED);
        assertTrue(storedWithoutTime.stale());
        assertNull(storedWithoutTime.ageSeconds());
    }

    @Test
    void aVolumeKeepsItsNameAndItsErrorButTheViewHasNoPathField() {
        var view = ServerStatusView.of(snapshot(SAMPLED, List.of(
            new ServerStatusRepository.StorageEntry("workspace", "/srv/agentsmaster", 100L, 42L, 58L, 42.0, null),
            new ServerStatusRepository.StorageEntry("logs", "/var/log/agentsmaster", null, null, null, null, "denied"))),
            SAMPLED);

        assertEquals(List.of("workspace", "logs"), view.storage().stream().map(ServerStatusView.Storage::name).toList());
        assertEquals(42.0, view.storage().get(0).usagePercent());
        assertEquals("denied", view.storage().get(1).error());
        assertThrows(NoSuchMethodException.class, () -> ServerStatusView.Storage.class.getMethod("path"),
            "the gateway publishes no host path: V11 stores no path inventory");
    }
}
