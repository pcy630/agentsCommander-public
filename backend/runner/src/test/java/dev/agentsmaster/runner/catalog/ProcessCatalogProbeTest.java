package dev.agentsmaster.runner.catalog;

import static org.junit.jupiter.api.Assertions.*;

import dev.agentsmaster.adapter_api.driver.AgentDriver;
import dev.agentsmaster.adapter_api.driver.AgentSignalSink;
import dev.agentsmaster.adapter_api.driver.DeliveryEvidence;
import dev.agentsmaster.adapter_api.driver.DriverHandshake;
import dev.agentsmaster.adapter_api.driver.DriverSession;
import dev.agentsmaster.adapter_api.driver.InterruptResult;
import dev.agentsmaster.adapter_api.driver.SessionRequest;
import dev.agentsmaster.adapter_api.driver.TurnIntent;
import dev.agentsmaster.runtime.RuntimeIo;
import dev.agentsmaster.runtime.process.EndFacts;
import dev.agentsmaster.runtime.process.LinePump;
import dev.agentsmaster.runtime.process.LocalProcessSupervisor;
import dev.agentsmaster.runtime.process.LaunchSpec;
import dev.agentsmaster.runtime.process.ProcessSupervisor;
import dev.agentsmaster.runtime.process.RunHandle;
import dev.agentsmaster.runtime.process.StopOutcome;
import dev.agentsmaster.runtime.provider.LaunchRequest;
import dev.agentsmaster.runtime.provider.Provider;
import dev.agentsmaster.runtime.provider.ProviderDescriptor;
import dev.agentsmaster.runtime.provider.ProviderRegistry;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The production probe over a fake provider and supervisor: what it asks the CLI, and what it leaves behind.
 *
 * <p>The point of this test is the boundary the plan calls "no user turn": the probe must reuse the run's
 * driver, and it must never call {@code submit}. Everything else here — the launch, the stop, the release —
 * exists so a failed observation cannot leave a CLI attached to a project directory.
 */
class ProcessCatalogProbeTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Path CWD = Path.of("").toAbsolutePath().normalize();

    /** A driver that answers instead of speaking a protocol, and counts what was asked of it. */
    private static final class CountingDriver implements AgentDriver {
        private final DriverSession.Catalog listed;
        private final DriverSession.Catalog sessionCatalog;
        private final AtomicInteger initializes = new AtomicInteger();
        private final AtomicInteger sessions = new AtomicInteger();
        private final AtomicInteger submits = new AtomicInteger();
        private final AtomicInteger closes = new AtomicInteger();
        private volatile SessionRequest opened = null;
        private volatile boolean failHandshake;
        private Runnable closeAction = () -> {};

        CountingDriver(DriverSession.Catalog listed, DriverSession.Catalog sessionCatalog) {
            this.listed = listed;
            this.sessionCatalog = sessionCatalog;
        }

        @Override public CompletionStage<DriverHandshake> initialize() {
            initializes.incrementAndGet();
            if (failHandshake)
                return CompletableFuture.failedFuture(new IllegalStateException("handshake_failed"));
            return CompletableFuture.completedFuture(
                new DriverHandshake("fake", "1", "1.0.0", List.of(), null));
        }

        @Override public CompletionStage<DriverSession.Catalog> catalog() {
            return CompletableFuture.completedFuture(listed);
        }

        @Override public CompletionStage<DriverSession> openSession(SessionRequest request) {
            sessions.incrementAndGet();
            opened = request;
            return CompletableFuture.completedFuture(
                new DriverSession("native-probe", DriverSession.Applied.UNOBSERVED, sessionCatalog));
        }

        @Override public CompletionStage<DeliveryEvidence> submit(TurnIntent intent) {
            submits.incrementAndGet();
            return CompletableFuture.completedFuture(DeliveryEvidence.nativeAck("never"));
        }

        @Override public CompletionStage<DeliveryEvidence> answer(JsonNode nativeRef, JsonNode answer) {
            throw new UnsupportedOperationException("a probe answers no question");
        }

        @Override public CompletionStage<Void> reject(JsonNode nativeRef, String code, String message) {
            throw new UnsupportedOperationException("a probe refuses nothing");
        }

        @Override public CompletionStage<InterruptResult> interrupt() {
            return CompletableFuture.completedFuture(InterruptResult.unsupported("no turn"));
        }

        @Override public void close() { closes.incrementAndGet(); closeAction.run(); }
    }

    /** A provider that hands out one driver and records the launch request it was given. */
    private static final class FakeProvider implements Provider {
        private final String providerId;
        private final AgentDriver driver;
        private volatile LaunchRequest launched;

        FakeProvider(String providerId, AgentDriver driver) {
            this.providerId = providerId;
            this.driver = driver;
        }

        @Override public ProviderDescriptor descriptor() {
            return new ProviderDescriptor(providerId, providerId, "fake", "fake", List.of());
        }

        @Override public LaunchSpec launchSpec(LaunchRequest request) {
            launched = request;
            return new LaunchSpec("fake", List.of("probe"), request.workingDirectory(), Map.of(),
                Duration.ofSeconds(5));
        }

        @Override public AgentDriver createDriver(RuntimeIo io, AgentSignalSink sink) {
            return driver;
        }
    }

    /** Records the process-group lifecycle instead of owning one. */
    private static final class RecordingSupervisor implements ProcessSupervisor {
        private final List<String> launched = new CopyOnWriteArrayList<>();
        private final List<String> stopped = new CopyOnWriteArrayList<>();
        private final List<String> released = new CopyOnWriteArrayList<>();
        private boolean unconfirmed;
        private boolean launchAmbiguous;

        @Override public RunHandle launch(String runId, LaunchSpec spec) {
            launched.add(runId);
            if (launchAmbiguous) throw new IllegalStateException("lost_launch_ack");
            return new RunHandle(runId, "unit-" + runId, Instant.now(), null);
        }

        @Override public StopOutcome stop(String runId) {
            stopped.add(runId);
            return unconfirmed ? StopOutcome.unconfirmed("still running") : StopOutcome.stopped(StopOutcome.Method.TERMINATE);
        }

        @Override public EndFacts endFacts(String runId) { return EndFacts.unknown(); }

        @Override public RuntimeIo io(String runId) {
            return new RuntimeIo() {
                @Override public OutputStream stdin() { return new ByteArrayOutputStream(); }
                @Override public InputStream stdout() { return new ByteArrayInputStream(new byte[0]); }
                @Override public InputStream stderr() { return new ByteArrayInputStream(new byte[0]); }
            };
        }

        @Override public void release(String runId) { released.add(runId); }
    }

    private static DriverSession.Catalog catalog(String model) {
        ObjectNode body = JSON.createObjectNode();
        body.putArray("models").addObject().put("id", model).put("label", model).put("default", true);
        body.putArray("thoughtLevels").addObject().put("id", "medium").put("label", "medium")
            .put("default", true);
        return new DriverSession.Catalog(DriverSession.Catalog.SOURCE_MODEL_LIST, "1.0.0", body);
    }

    @Test void blockedAndUnknownGateNeverLaunchAndRemainDistinguishable() {
        var driver = new CountingDriver(catalog("gpt-5"), null);
        var supervisor = new RecordingSupervisor();
        var providers = new ProviderRegistry(List.of(new FakeProvider("codex", driver)));
        var known = new ProcessCatalogProbe(providers, supervisor, () -> false, () -> true);
        var unknown = new ProcessCatalogProbe(providers, supervisor, () -> false, () -> false);
        assertEquals("execution_admission_blocked", assertThrows(IllegalStateException.class,
            () -> known.probe("codex", CWD, null, Duration.ofSeconds(1))).getMessage());
        assertEquals("execution_admission_unavailable", assertThrows(IllegalStateException.class,
            () -> unknown.probe("codex", CWD, null, Duration.ofSeconds(1))).getMessage());
        assertTrue(supervisor.launched.isEmpty());
    }

    public static final class HoldingPipes {
        public static void main(String[] ignored) throws Exception {
            System.out.println("ready"); System.out.flush(); Thread.sleep(4000);
        }
    }

    @Test void ambiguousLaunchWithoutHandleRetainsCleanupUntilPositiveStop() throws Exception {
        var driver = new CountingDriver(catalog("gpt-5"), null);
        var supervisor = new RecordingSupervisor();
        supervisor.launchAmbiguous = true;
        supervisor.unconfirmed = true;
        var probe = new ProcessCatalogProbe(new ProviderRegistry(List.of(new FakeProvider("codex", driver))), supervisor);
        var pending = assertThrows(PendingProbeCleanup.class,
            () -> probe.probe("codex", CWD, null, Duration.ofSeconds(2)));
        assertTrue(supervisor.released.isEmpty());
        supervisor.unconfirmed = false;
        assertTrue(pending.reconcile());
        assertEquals(supervisor.launched, supervisor.released);
        assertEquals(0, driver.initializes.get());
    }

    @Test void aRealBlockedPipeIsStoppedBeforeTheDriverClosesIt() throws Exception {
        var supervisor = new LocalProcessSupervisor();
        var driver = new CountingDriver(catalog("gpt-5"), null);
        var ready = new java.util.concurrent.CountDownLatch(1);
        var id = new java.util.concurrent.atomic.AtomicReference<String>();
        var pid = new java.util.concurrent.atomic.AtomicLong();
        Provider provider = new Provider() {
            public ProviderDescriptor descriptor() { return new FakeProvider("codex", driver).descriptor(); }
            public LaunchSpec launchSpec(LaunchRequest request) {
                String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
                return new LaunchSpec(java, List.of("-cp", System.getProperty("java.class.path"), HoldingPipes.class.getName()),
                    CWD, Map.of(), Duration.ofSeconds(2));
            }
            public AgentDriver createDriver(RuntimeIo io, AgentSignalSink sink) {
                var pump = new LinePump(io.stdout(), "catalog-regression-pipe", line -> ready.countDown());
                driver.closeAction = pump::close;
                pump.start();
                try {
                    assertTrue(ready.await(3, java.util.concurrent.TimeUnit.SECONDS));
                    Thread.sleep(80);
                } catch (InterruptedException interrupted) { throw new IllegalStateException(interrupted); }
                return driver;
            }
        };
        ProcessSupervisor tracked = new ProcessSupervisor() {
            public RunHandle launch(String run, LaunchSpec spec) {
                id.set(run); var handle = supervisor.launch(run, spec); pid.set(handle.pid()); return handle;
            }
            public StopOutcome stop(String run) { return supervisor.stop(run); }
            public RuntimeIo io(String run) { return supervisor.io(run); }
            public EndFacts endFacts(String run) { return supervisor.endFacts(run); }
            public void release(String run) { supervisor.release(run); }
        };
        try {
            var probe = new ProcessCatalogProbe(new ProviderRegistry(List.of(provider)), tracked);
            assertTimeoutPreemptively(Duration.ofSeconds(2), () -> probe.probe("codex", CWD, null, Duration.ofSeconds(3)));
            assertEquals(1, driver.closes.get());
            assertFalse(ProcessHandle.of(pid.get()).map(ProcessHandle::isAlive).orElse(false),
                "the real child must already be gone when discovery returns");
        } finally { if (id.get() != null) supervisor.stop(id.get()); }
    }

    @Test void aModelListIsObservedWithoutOpeningASessionOrSendingAPrompt() throws Exception {
        var driver = new CountingDriver(catalog("gpt-5"), null);
        var provider = new FakeProvider("codex", driver);
        var supervisor = new RecordingSupervisor();
        var probe = new ProcessCatalogProbe(new ProviderRegistry(List.of(provider)), supervisor);

        var observed = probe.probe("codex", CWD, "gpt-5", Duration.ofSeconds(5));

        assertEquals("gpt-5", observed.body().path("models").get(0).path("id").asString());
        assertEquals(1, driver.initializes.get());
        assertEquals(0, driver.sessions.get(), "a protocol that lists models needs no native thread");
        assertEquals(0, driver.submits.get(), "a probe never sends a prompt");
        assertEquals(CWD, provider.launched.workingDirectory(), "the CLI runs in the project directory itself");
        assertEquals("gpt-5", provider.launched.model());
        assertEquals(1, supervisor.launched.size());
        assertTrue(supervisor.launched.get(0).startsWith("catalog-"),
            "a discovery is recognizable as one and is never a task_run id");
        assertEquals(supervisor.launched, supervisor.stopped, "the process group is stopped, not abandoned");
        assertEquals(supervisor.launched, supervisor.released, "its bookkeeping is released too");
        assertEquals(1, driver.closes.get());
    }

    @Test void aSessionReceiptAnswersWhenTheProtocolListsNothing() throws Exception {
        var driver = new CountingDriver(null, catalog("hy4-preview"));
        var provider = new FakeProvider("codebuddy", driver);
        var supervisor = new RecordingSupervisor();
        var probe = new ProcessCatalogProbe(new ProviderRegistry(List.of(provider)), supervisor);

        var observed = probe.probe("codebuddy", CWD, "hy4-preview", Duration.ofSeconds(5));

        assertEquals("hy4-preview", observed.body().path("models").get(0).path("id").asString());
        assertEquals(1, driver.sessions.get(), "the receipt is the only catalogue ACP reports");
        assertEquals("hy4-preview", driver.opened.model());
        assertFalse(driver.opened.resume(), "a discovery opens a fresh session, never a user's history");
        assertEquals(0, driver.submits.get());
        assertEquals(supervisor.launched, supervisor.stopped);
    }

    @Test void aFailedHandshakeStillStopsAndReleasesTheProcessGroup() {
        var driver = new CountingDriver(catalog("gpt-5"), null);
        driver.failHandshake = true;
        var provider = new FakeProvider("codex", driver);
        var supervisor = new RecordingSupervisor();
        var probe = new ProcessCatalogProbe(new ProviderRegistry(List.of(provider)), supervisor);

        assertThrows(IllegalStateException.class,
            () -> probe.probe("codex", CWD, null, Duration.ofSeconds(5)));
        assertEquals(supervisor.launched, supervisor.stopped);
        assertEquals(supervisor.launched, supervisor.released);
        assertEquals(1, driver.closes.get());
        assertEquals(0, driver.submits.get(), "a failed handshake never becomes a turn");
    }

    @Test void anUnconfirmedStopFailsAndRetainsTheSupervisorsProcessRecord() {
        var driver = new CountingDriver(catalog("gpt-5"), null);
        var supervisor = new RecordingSupervisor();
        supervisor.unconfirmed = true;
        var probe = new ProcessCatalogProbe(new ProviderRegistry(List.of(new FakeProvider("codex", driver))), supervisor);
        var failure = assertThrows(IllegalStateException.class,
            () -> probe.probe("codex", CWD, null, Duration.ofSeconds(3)));
        assertTrue(failure.getMessage().contains("stop_unconfirmed"));
        assertTrue(supervisor.released.isEmpty(), "an unproven stop still owns its process record");
        var pending = assertInstanceOf(PendingProbeCleanup.class, failure);
        assertFalse(pending.reconcile());
        supervisor.unconfirmed = false;
        assertTrue(pending.reconcile());
        assertEquals(supervisor.launched, supervisor.released);
    }

    @Test void aDriverCloseThatDoesNotReturnCannotBlockTheProbe() {
        var driver = new CountingDriver(catalog("gpt-5"), null);
        var release = new java.util.concurrent.CountDownLatch(1);
        driver.closeAction = () -> {
            try { release.await(4, java.util.concurrent.TimeUnit.SECONDS); }
            catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        };
        var supervisor = new RecordingSupervisor();
        var probe = new ProcessCatalogProbe(new ProviderRegistry(List.of(new FakeProvider("codex", driver))), supervisor);
        try {
            assertTimeoutPreemptively(Duration.ofMillis(1800),
                () -> probe.probe("codex", CWD, null, Duration.ofSeconds(3)));
            assertEquals(supervisor.launched, supervisor.stopped);
            assertEquals(supervisor.launched, supervisor.released);
        } finally { release.countDown(); }
    }

    @Test void anUnknownProviderIsRefusedBeforeAnythingIsLaunched() {
        var supervisor = new RecordingSupervisor();
        var probe = new ProcessCatalogProbe(new ProviderRegistry(List.of()), supervisor);

        assertThrows(IllegalStateException.class,
            () -> probe.probe("missing", CWD, null, Duration.ofSeconds(5)));
        assertTrue(supervisor.launched.isEmpty());
    }

    @Test void aZeroBudgetIsAFailedDiscoveryRatherThanAnUnboundedWait() {
        var driver = new CountingDriver(catalog("gpt-5"), null);
        var provider = new FakeProvider("codex", driver);
        var supervisor = new RecordingSupervisor();
        var probe = new ProcessCatalogProbe(new ProviderRegistry(List.of(provider)), supervisor);

        assertThrows(IllegalStateException.class,
            () -> probe.probe("codex", CWD, null, Duration.ZERO));
        assertEquals(supervisor.launched, supervisor.stopped);
    }

    @Test void theProbeReportsWhatTheDriverObservedWithoutRenamingIt() throws Exception {
        var body = catalog("gpt-5");
        var driver = new CountingDriver(body, null);
        var provider = new FakeProvider("codex", driver);
        var probe = new ProcessCatalogProbe(new ProviderRegistry(List.of(provider)), new RecordingSupervisor());

        var observed = probe.probe("codex", CWD, null, Duration.ofSeconds(5));

        assertEquals(body, observed, "the probe adds no field and drops none");
        assertEquals(List.of("models", "thoughtLevels"),
            observed.body().properties().stream().map(entry -> entry.getKey()).toList());
    }
}
