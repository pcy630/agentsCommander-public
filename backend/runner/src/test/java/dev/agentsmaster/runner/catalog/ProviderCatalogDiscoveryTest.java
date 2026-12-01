package dev.agentsmaster.runner.catalog;

import static org.junit.jupiter.api.Assertions.*;

import dev.agentsmaster.adapter_api.driver.DriverSession;
import dev.agentsmaster.persistence.ProviderCatalogRepository;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The discovery state machine without a CLI: a fake probe decides when an observation finishes, and a fake
 * store keeps the rows a database would.
 *
 * <p>What is asserted here is the contract the console depends on, not an implementation detail: a read
 * never starts work, a refresh answers a receipt immediately, one key has one probe, a failure never erases
 * the last list, and a model's observation cannot land under the project's default.
 */
class ProviderCatalogDiscoveryTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String PROVIDER = "codex";
    private static final UUID PROJECT = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final Path CWD = Path.of("").toAbsolutePath().normalize();

    /** One row per {@code provider + context}, as the database stores it. */
    private static final class FakeStore implements ProviderCatalogDiscoveryService.CatalogStore {
        private final Map<String, ProviderCatalogRepository.Catalog> rows = new ConcurrentHashMap<>();
        private final List<String> writtenContexts = new CopyOnWriteArrayList<>();
        private final Clock clock;
        private volatile boolean busy;
        private volatile boolean directoryPresent = true;

        FakeStore(Clock clock) { this.clock = clock; }

        @Override public Optional<ProviderCatalogRepository.Catalog> catalog(String providerId, String contextKey) {
            return Optional.ofNullable(rows.get(providerId + "\u0000" + contextKey));
        }

        @Override public void record(String providerId, String contextKey, DriverSession.Catalog catalog) {
            writtenContexts.add(contextKey);
            rows.put(providerId + "\u0000" + contextKey, new ProviderCatalogRepository.Catalog(providerId,
                catalog.cliVersion(), catalog.source(), catalog.body(), clock.instant()));
        }

        @Override public Optional<Path> projectDirectory(UUID projectId) {
            return directoryPresent ? Optional.of(CWD) : Optional.empty();
        }

        @Override public boolean projectBusy(UUID projectId) { return busy; }
    }

    /** A probe that answers a fixed body and can be held open, failed or counted. */
    private static final class FakeProbe implements ProviderCatalogDiscoveryService.CatalogProbe {
        private final AtomicInteger runs = new AtomicInteger();
        private final AtomicInteger prompts = new AtomicInteger();
        private volatile CountDownLatch gate;
        private volatile RuntimeException failure;
        private volatile String cliVersion = "0.162.1";

        @Override public DriverSession.Catalog probe(String providerId, Path cwd, String modelId, Duration timeout)
                throws InterruptedException {
            runs.incrementAndGet();
            CountDownLatch held = gate;
            if (held != null) assertTrue(held.await(5, TimeUnit.SECONDS), "the test never released the probe");
            RuntimeException failed = failure;
            if (failed != null) throw failed;
            return catalog(modelId);
        }

        /** A probe cannot send a prompt; the counter exists so the assertion names the fact explicitly. */
        int prompts() { return prompts.get(); }

        private DriverSession.Catalog catalog(String modelId) {
            ObjectNode body = JSON.createObjectNode();
            var models = body.putArray("models");
            ObjectNode model = models.addObject().put("id", modelId == null ? "gpt-5" : modelId);
            model.put("label", "GPT-5");
            model.put("default", modelId == null);
            model.putArray("thoughtLevels").addObject().put("id", "medium").put("label", "medium")
                .put("default", true);
            body.putArray("thoughtLevels").addObject().put("id", "medium").put("label", "medium")
                .put("default", true);
            return new DriverSession.Catalog(DriverSession.Catalog.SOURCE_MODEL_LIST, cliVersion, body);
        }
    }

    /** A clock the test can move forward without sleeping. */
    private static final class MovableClock extends Clock {
        private volatile Instant now = Instant.parse("2026-10-24T10:00:00Z");

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }

        void advance(Duration duration) { now = now.plus(duration); }
    }

    @Test void aReadObservesNothingAndStartsNothing() {
        var probe = new FakeProbe();
        var store = new FakeStore(Clock.systemUTC());
        try (var service = new ProviderCatalogDiscoveryService(store, probe, Clock.systemUTC())) {
            var reading = service.read(PROVIDER, PROJECT, null);

            assertEquals(ProviderCatalogDiscoveryService.State.NOT_OBSERVED, reading.state());
            assertNull(reading.catalog(), "an empty answer is not a catalog that says the CLI offers nothing");
            assertFalse(reading.stale());
            assertNull(reading.error());
            assertEquals(0, probe.runs.get(), "a read must never start a CLI probe");
        }
    }

    @Test void aRefreshGoesLoadingThenReadyAndSendsNoPrompt() throws Exception {
        var probe = new FakeProbe();
        probe.gate = new CountDownLatch(1);
        var store = new FakeStore(Clock.systemUTC());
        try (var service = new ProviderCatalogDiscoveryService(store, probe, Clock.systemUTC())) {
            var receipt = service.refresh(PROVIDER, PROJECT, null);

            assertEquals(ProviderCatalogDiscoveryService.State.LOADING, receipt.state());
            assertNotNull(receipt.discoveryId());
            assertEquals(ProviderCatalogDiscoveryService.State.LOADING, service.read(PROVIDER, PROJECT, null).state());

            probe.gate.countDown();
            var ready = awaitState(service, null, ProviderCatalogDiscoveryService.State.READY);

            assertEquals(1, ready.catalog().body().path("models").size());
            assertEquals("gpt-5", ready.catalog().body().path("models").get(0).path("id").asString());
            assertEquals(1, probe.runs.get(), "one refresh is one probe");
            assertEquals(0, probe.prompts(), "capability discovery is an observation, never a user turn");
            assertEquals(List.of(PROJECT.toString()), store.writtenContexts,
                "a model list belongs to the project's own context");
        }
    }

    @Test void aFailingProbeKeepsThePreviousListAndReportsTheFailure() throws Exception {
        var probe = new FakeProbe();
        var store = new FakeStore(Clock.systemUTC());
        try (var service = new ProviderCatalogDiscoveryService(store, probe, Clock.systemUTC())) {
            service.refresh(PROVIDER, PROJECT, null);
            awaitState(service, null, ProviderCatalogDiscoveryService.State.READY);

            probe.failure = new IllegalStateException("cli_not_logged_in");
            service.refresh(PROVIDER, PROJECT, null);
            var failed = awaitState(service, null, ProviderCatalogDiscoveryService.State.FAILED);

            assertEquals("cli_not_logged_in", failed.error());
            assertNotNull(failed.catalog(), "a CLI that failed to answer has not stopped offering its models");
            assertEquals("gpt-5", failed.catalog().body().path("models").get(0).path("id").asString());
        }
    }

    @Test void anObservationOlderThanTheTtlIsStaleButStillAnswered() throws Exception {
        var clock = new MovableClock();
        var probe = new FakeProbe();
        var store = new FakeStore(clock);
        try (var service = new ProviderCatalogDiscoveryService(store, probe, clock)) {
            service.refresh(PROVIDER, PROJECT, null);
            assertFalse(awaitState(service, null, ProviderCatalogDiscoveryService.State.READY).stale());

            clock.advance(ProviderCatalogDiscoveryService.CACHE_TTL.plusSeconds(1));

            var stale = service.read(PROVIDER, PROJECT, null);
            assertEquals(ProviderCatalogDiscoveryService.State.READY, stale.state());
            assertTrue(stale.stale(), "an old list is still the last thing the CLI said");
            assertNotNull(stale.catalog());
        }
    }

    @Test void aBusyProjectStillDiscoversCapabilitiesBeforeANewConversationsFirstTurn() throws Exception {
        var probe = new FakeProbe();
        probe.gate = new CountDownLatch(1);
        var store = new FakeStore(Clock.systemUTC());
        store.busy = true;
        try (var service = new ProviderCatalogDiscoveryService(store, probe, Clock.systemUTC())) {
            var receipt = service.refresh(PROVIDER, PROJECT, null);
            assertEquals(ProviderCatalogDiscoveryService.State.LOADING, receipt.state());
            assertNotNull(receipt.discoveryId());
            probe.gate.countDown();
            var ready = awaitState(service, null, ProviderCatalogDiscoveryService.State.READY);
            assertEquals("gpt-5", ready.catalog().body().path("models").get(0).path("id").asString());
            assertEquals(0, probe.prompts());
        } finally { probe.gate.countDown(); }
    }

    @Test void twoRefreshesOfOneKeyMergeIntoOneProbe() throws Exception {
        var probe = new FakeProbe();
        probe.gate = new CountDownLatch(1);
        var store = new FakeStore(Clock.systemUTC());
        try (var service = new ProviderCatalogDiscoveryService(store, probe, Clock.systemUTC())) {
            var first = service.refresh(PROVIDER, PROJECT, null);
            var second = service.refresh(PROVIDER, PROJECT, null);

            assertEquals(first.discoveryId(), second.discoveryId(), "a poll joins the running observation");
            assertEquals(ProviderCatalogDiscoveryService.State.LOADING, second.state());

            probe.gate.countDown();
            awaitState(service, null, ProviderCatalogDiscoveryService.State.READY);
            assertEquals(1, probe.runs.get(), "two requests for one key are one probe");
        }
    }

    @Test void aModelObservationDoesNotOverwriteTheProjectDefault() throws Exception {
        var probe = new FakeProbe();
        var store = new FakeStore(Clock.systemUTC());
        try (var service = new ProviderCatalogDiscoveryService(store, probe, Clock.systemUTC())) {
            service.refresh(PROVIDER, PROJECT, null);
            awaitState(service, null, ProviderCatalogDiscoveryService.State.READY);

            service.refresh(PROVIDER, PROJECT, "gpt-5-mini");
            awaitState(service, "gpt-5-mini", ProviderCatalogDiscoveryService.State.READY);

            assertEquals(List.of(PROJECT.toString(), PROJECT + "|gpt-5-mini"), store.writtenContexts,
                "a session receipt about one model is stored under that model, not under the project");
            assertEquals("gpt-5", service.read(PROVIDER, PROJECT, null).catalog()
                .body().path("models").get(0).path("id").asString(), "the default answer is unchanged");
            assertEquals("gpt-5-mini", service.read(PROVIDER, PROJECT, "gpt-5-mini").catalog()
                .body().path("models").get(0).path("id").asString());
        }
    }

    @Test void aModelWithoutItsOwnObservationIsNotAnsweredWithAnotherModelsLevels() throws Exception {
        var probe = new FakeProbe();
        var store = new FakeStore(Clock.systemUTC());
        try (var service = new ProviderCatalogDiscoveryService(store, probe, Clock.systemUTC())) {
            service.refresh(PROVIDER, PROJECT, null);
            awaitState(service, null, ProviderCatalogDiscoveryService.State.READY);

            var unobserved = service.read(PROVIDER, PROJECT, "gpt-5-nano");

            // The menu is known (the project listed it) but this model's own levels are not: saying READY
            // would invite the console to offer the default model's levels for it.
            assertEquals(ProviderCatalogDiscoveryService.State.NOT_OBSERVED, unobserved.state());
            assertNotNull(unobserved.catalog(), "the model list is still answered, so the menu is not empty");
            assertTrue(unobserved.catalog().body().path("thoughtLevels").isEmpty(),
                "another model's thinking levels are never attached to this one");
        }
    }

    @Test void aModelObservationReplacesTheNarrowedLevels() throws Exception {
        var probe = new FakeProbe();
        var store = new FakeStore(Clock.systemUTC());
        try (var service = new ProviderCatalogDiscoveryService(store, probe, Clock.systemUTC())) {
            service.refresh(PROVIDER, PROJECT, null);
            awaitState(service, null, ProviderCatalogDiscoveryService.State.READY);

            assertEquals("medium", service.read(PROVIDER, PROJECT, "gpt-5").catalog()
                .body().path("thoughtLevels").get(0).path("id").asString(),
                "a model that carries its own levels answers with them");
        }
    }

    @Test void closingTheServiceStopsAcceptingRefreshes() {
        var probe = new FakeProbe();
        var store = new FakeStore(Clock.systemUTC());
        var service = new ProviderCatalogDiscoveryService(store, probe, Clock.systemUTC());
        service.close();

        assertThrows(IllegalStateException.class, () -> service.refresh(PROVIDER, PROJECT, null));
    }

    @Test void aProjectWithoutADirectoryFailsWithoutStartingAProbe() throws Exception {
        var probe = new FakeProbe();
        var store = new FakeStore(Clock.systemUTC());
        store.directoryPresent = false;
        try (var service = new ProviderCatalogDiscoveryService(store, probe, Clock.systemUTC())) {
            service.refresh(PROVIDER, PROJECT, null);

            var failed = awaitState(service, null, ProviderCatalogDiscoveryService.State.FAILED);
            assertEquals("project_directory_missing", failed.error());
            assertEquals(0, probe.runs.get());
        }
    }

    @Test void anExplicitEmptyModelEffortListIsAnObservedUnsupportedSetting() {
        var store = new FakeStore(Clock.systemUTC());
        var body = JSON.createObjectNode();
        body.putArray("models").addObject().put("id", "plain").putArray("thoughtLevels");
        body.putArray("thoughtLevels");
        store.record(PROVIDER, PROJECT.toString(), new DriverSession.Catalog("session-receipt", "1", body));
        try (var service = new ProviderCatalogDiscoveryService(store, new FakeProbe(), Clock.systemUTC())) {
            assertEquals(ProviderCatalogDiscoveryService.State.READY, service.read(PROVIDER, PROJECT, "plain").state());
        }
    }

    @Test void aQueuedProbeStillStartsIfBusinessOccupancyChangesWhileItWaits() throws Exception {
        var first = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var secondStarted = new CountDownLatch(1);
        var other = UUID.randomUUID();
        var store = new FakeStore(Clock.systemUTC());
        var number = new AtomicInteger();
        try (var service = new ProviderCatalogDiscoveryService(store, (provider, cwd, model, timeout) -> {
            if (number.incrementAndGet() == 1) { first.countDown(); release.await(5, TimeUnit.SECONDS); }
            else secondStarted.countDown();
            return new FakeProbe().catalog(null);
        }, Clock.systemUTC())) {
            service.refresh(PROVIDER, PROJECT, null);
            assertTrue(first.await(3, TimeUnit.SECONDS));
            assertEquals(ProviderCatalogDiscoveryService.State.LOADING, service.refresh(PROVIDER, other, null).state());
            assertFalse(secondStarted.await(150, TimeUnit.MILLISECONDS), "only one probe may run globally");
            store.busy = true;
            release.countDown();
            assertTrue(secondStarted.await(3, TimeUnit.SECONDS), "business occupancy cannot cancel queued discovery");
        } finally { release.countDown(); }
    }

    @Test void anUnconfirmedProbeRetainsOnlyItsGlobalProbePermitUntilReconciled() throws Exception {
        var confirmStop = new java.util.concurrent.atomic.AtomicBoolean();
        var cleanupAttempt = new CountDownLatch(1);
        var otherEntered = new CountDownLatch(1);
        var first = new java.util.concurrent.atomic.AtomicBoolean(true);
        var store = new FakeStore(Clock.systemUTC());
        try (var service = new ProviderCatalogDiscoveryService(store, (provider, cwd, model, timeout) -> {
            if (first.getAndSet(false)) throw new PendingProbeCleanup(() -> {
                cleanupAttempt.countDown(); return confirmStop.get();
            });
            otherEntered.countDown();
            return new FakeProbe().catalog(null);
        }, Clock.systemUTC())) {
            service.refresh(PROVIDER, PROJECT, null);
            awaitState(service, null, ProviderCatalogDiscoveryService.State.FAILED);
            assertTrue(cleanupAttempt.await(3, TimeUnit.SECONDS));
            assertEquals(ProviderCatalogDiscoveryService.State.LOADING, service.refresh(PROVIDER, PROJECT, "gpt-5-mini").state());
            assertFalse(otherEntered.await(150, TimeUnit.MILLISECONDS), "the unconfirmed process still owns the global probe slot");
            confirmStop.set(true);
            assertTrue(otherEntered.await(3, TimeUnit.SECONDS));
        } finally { confirmStop.set(true); }
    }

    private static ProviderCatalogDiscoveryService.Reading awaitState(
            ProviderCatalogDiscoveryService service, String modelId,
            ProviderCatalogDiscoveryService.State expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        ProviderCatalogDiscoveryService.Reading last = null;
        while (System.nanoTime() < deadline) {
            last = service.read(PROVIDER, PROJECT, modelId);
            if (last.state() == expected) return last;
            Thread.sleep(5);
        }
        fail("the discovery never reached " + expected + "; last state was "
            + (last == null ? "none" : last.state() + " (" + last.error() + ")"));
        return null;
    }
}
