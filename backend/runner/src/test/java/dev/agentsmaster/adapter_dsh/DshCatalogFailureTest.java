package dev.agentsmaster.adapter_dsh;

import static org.junit.jupiter.api.Assertions.*;

import dev.agentsmaster.adapter_api.driver.*;
import dev.agentsmaster.persistence.ProviderCatalogRepository;
import dev.agentsmaster.runner.catalog.*;
import dev.agentsmaster.runtime.RuntimeIo;
import dev.agentsmaster.runtime.process.*;
import dev.agentsmaster.runtime.provider.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Real Driver -> process probe -> discovery, with synthetic streams, supervisor and storage. */
class DshCatalogFailureTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String MARKER = "SYNTHETIC-PRIVATE-CATALOG-ONLY";
    private static final UUID PROJECT = UUID.fromString("12345678-0000-0000-0000-000000000001");
    private static final Path CWD = Path.of(".").toAbsolutePath().normalize();

    @Test void initializeIoIsSafeThroughTheActualCatalogConsumers() throws Exception { ioScenario("initialize"); }
    @Test void newSessionIoIsSafeThroughTheActualCatalogConsumers() throws Exception { ioScenario("session/new"); }
    @Test void modelSelectionIoIsSafeThroughTheActualCatalogConsumers() throws Exception { ioScenario("session/set_config_option"); }

    @Test void anUnknownProbeFailureKeepsTheOldCatalogAndReturnsItsPermit() throws Exception {
        Store store = new Store();
        var previous = store.stored;
        AtomicInteger probes = new AtomicInteger();
        try (var service = service(store, (p, cwd, model, budget) -> {
            if (probes.incrementAndGet() == 1)
                throw new IllegalStateException(MARKER, new IOException(MARKER));
            return catalog();
        })) {
            service.read("codex", PROJECT, null);
            assertEquals(0, probes.get());
            service.refresh("codex", PROJECT, null);
            var failed = await(service, "codex", null, ProviderCatalogDiscoveryService.State.FAILED);
            safeReading(failed, "catalog_discovery_failed");
            assertSame(previous, failed.catalog(), "failure must not erase the old successful catalog");
            service.refresh("codex", PROJECT, "second");
            await(service, "codex", "second", ProviderCatalogDiscoveryService.State.READY);
            assertEquals(2, probes.get(), "a failed discovery must return the global probe permit");
        }
    }

    @Test void anUnknownStoreFailureIsSafeAndDoesNotEraseTheOldCatalog() throws Exception {
        Store store = new Store();
        var previous = store.stored;
        store.failure = new IllegalStateException(MARKER, new IOException(MARKER));
        AtomicInteger probes = new AtomicInteger();
        try (var service = service(store, (p, cwd, model, budget) -> { probes.incrementAndGet(); return catalog(); })) {
            service.refresh("codebuddy", PROJECT, null);
            var failed = await(service, "codebuddy", null, ProviderCatalogDiscoveryService.State.FAILED);
            safeReading(failed, "catalog_discovery_failed");
            assertSame(previous, failed.catalog());
            store.failure = null;
            service.refresh("codebuddy", PROJECT, "second");
            await(service, "codebuddy", "second", ProviderCatalogDiscoveryService.State.READY);
            assertEquals(2, probes.get());
        }
    }

    @Test void knownCodesSurviveButMessagesCannotAppendPrivateText() throws Exception {
        for (String code : List.of("project_directory_missing", "catalog_not_reported", "catalog_discovery_timed_out",
                "catalog_discovery_busy", "catalog_discovery_cancelled", "provider_not_installed",
                "execution_admission_blocked", "execution_admission_unavailable", "cli_not_logged_in",
                "native_rpc_error:-32603", "local_io_error:IOException")) {
            try (var service = service(new Store(), (p, cwd, model, budget) -> { throw new IllegalStateException(code); })) {
                service.refresh("codex", PROJECT, null);
                safeReading(await(service, "codex", null, ProviderCatalogDiscoveryService.State.FAILED), code);
            }
            try (var service = service(new Store(), (p, cwd, model, budget) -> {
                throw new IllegalStateException(code + " " + MARKER);
            })) {
                service.refresh("codex", PROJECT, null);
                safeReading(await(service, "codex", null, ProviderCatalogDiscoveryService.State.FAILED), "catalog_discovery_failed");
            }
        }
    }

    @Test void anUnknownDriverFailureCannotEscapeTheProbeInItsCauseGraph() {
        Supervisor supervisor = new Supervisor("initialize", true);
        try {
            var probe = new ProcessCatalogProbe(new ProviderRegistry(List.of(new TestProvider(supervisor))), supervisor);
            var failure = assertThrows(IllegalStateException.class,
                () -> probe.probe("dsh", CWD, null, Duration.ofSeconds(3)));
            assertEquals("catalog_discovery_failed", failure.getMessage());
            Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
            ArrayDeque<Throwable> queue = new ArrayDeque<>();
            queue.add(failure);
            while (!queue.isEmpty()) {
                Throwable current = queue.removeFirst();
                if (!seen.add(current)) continue;
                assertFalse(String.valueOf(current.getMessage()).contains(MARKER), "probe error retained private text");
                if (current.getCause() != null) queue.add(current.getCause());
                Collections.addAll(queue, current.getSuppressed());
            }
            assertEquals(1, supervisor.stops.get());
            assertEquals(1, supervisor.releases.get());
        } finally { supervisor.closeInputs(); }
    }

    @Test void invalidRpcCodesCannotBecomeUnboundedPublicMessages() throws Exception {
        for (String text : List.of("native_rpc_error:999999999999999999999999999", "native_rpc_error:-32603\n" + MARKER,
                "ACP frame was not written: local_io_error:IOException " + MARKER, "local_io_error:" + MARKER)) {
            try (var service = service(new Store(), (p, cwd, model, budget) -> { throw new IllegalStateException(text); })) {
                service.refresh("codex", PROJECT, null);
                safeReading(await(service, "codex", null, ProviderCatalogDiscoveryService.State.FAILED), "catalog_discovery_failed");
            }
        }
    }

    private static void ioScenario(String method) throws Exception {
        Supervisor supervisor = new Supervisor(method, false);
        var probe = new ProcessCatalogProbe(new ProviderRegistry(List.of(new TestProvider(supervisor))), supervisor);
        try (var service = service(new Store(), probe)) {
            service.read("dsh", PROJECT, "model-a");
            assertEquals(0, supervisor.launches.get(), "GET must not launch a CLI");
            for (String model : List.of("model-a", "model-b")) {
                service.refresh("dsh", PROJECT, model);
                var reading = await(service, "dsh", model, ProviderCatalogDiscoveryService.State.FAILED);
                assertNotNull(reading.error());
                assertFalse(reading.error().contains(MARKER), "Reading.error retained private text");
                assertFalse(JSON.writeValueAsString(reading).contains(MARKER), "serialized Reading retained private text");
                assertTrue(reading.error().contains("local_io_error:"), "the local failure keeps a stable classification");
                Wire wire = supervisor.wires.getLast();
                assertTrue(wire.methods.contains(method), "the target control stage was not reached");
                assertEquals(1, wire.failures.get(), "a failed write must not be retried");
            }
            assertEquals(2, supervisor.launches.get());
            assertEquals(2, supervisor.stops.get());
            assertEquals(2, supervisor.releases.get());
            service.read("dsh", PROJECT, "model-a");
            assertEquals(2, supervisor.launches.get(), "reading failure must not launch another CLI");
        } finally { supervisor.closeInputs(); }
    }

    private static void safeReading(ProviderCatalogDiscoveryService.Reading reading, String expected) {
        assertNotNull(reading.error());
        assertFalse(reading.error().contains(MARKER), "Reading.error retained synthetic private text");
        assertFalse(JSON.writeValueAsString(reading).contains(MARKER), "serialized Reading retained private text");
        assertEquals(expected, reading.error());
    }

    private static ProviderCatalogDiscoveryService service(Store store, ProviderCatalogDiscoveryService.CatalogProbe probe) {
        return new ProviderCatalogDiscoveryService(store, probe, Clock.systemUTC(), Duration.ofMinutes(1), Duration.ofSeconds(6));
    }

    private static ProviderCatalogDiscoveryService.Reading await(ProviderCatalogDiscoveryService service, String provider,
            String model, ProviderCatalogDiscoveryService.State expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        do {
            var reading = service.read(provider, PROJECT, model);
            if (reading.state() == expected) return reading;
            TimeUnit.MILLISECONDS.sleep(5);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("discovery did not reach " + expected);
    }

    private static DriverSession.Catalog catalog() {
        var body = JSON.createObjectNode();
        body.putArray("models").addObject().put("id", "kept-model");
        body.putArray("thoughtLevels");
        return new DriverSession.Catalog("session-receipt", "synthetic", body);
    }

    private static final class Store implements ProviderCatalogDiscoveryService.CatalogStore {
        volatile RuntimeException failure;
        volatile ProviderCatalogRepository.Catalog stored = new ProviderCatalogRepository.Catalog(
            "synthetic", "synthetic", "session-receipt", DshCatalogFailureTest.catalog().body(), Instant.now());
        public Optional<ProviderCatalogRepository.Catalog> catalog(String p, String c) { return Optional.of(stored); }
        public void record(String p, String c, DriverSession.Catalog value) {
            if (failure != null) throw failure;
            stored = new ProviderCatalogRepository.Catalog(p, value.cliVersion(), value.source(), value.body(), Instant.now());
        }
        public Optional<Path> projectDirectory(UUID id) { return Optional.of(CWD); }
        public boolean projectBusy(UUID id) { return false; }
    }

    private static final class QuietInput extends InputStream {
        final CountDownLatch closed = new CountDownLatch(1);
        public int read() { try { closed.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } return -1; }
        public void close() { closed.countDown(); }
    }

    private static final class Wire extends OutputStream {
        final String failAt;
        final boolean runtimeFailure;
        final QuietInput input = new QuietInput();
        final List<String> methods = new CopyOnWriteArrayList<>();
        final AtomicInteger failures = new AtomicInteger();
        volatile DshDriver driver;
        Wire(String failAt, boolean runtimeFailure) { this.failAt = failAt; this.runtimeFailure = runtimeFailure; }
        public void write(int value) throws IOException { write(new byte[] {(byte)value}); }
        public void write(byte[] bytes, int offset, int length) throws IOException {
            JsonNode frame = JSON.readTree(new String(bytes, offset, length, StandardCharsets.UTF_8));
            String method = frame.path("method").asString("");
            methods.add(method);
            if (method.equals(failAt)) {
                failures.incrementAndGet();
                if (runtimeFailure) throw new IllegalStateException(MARKER, new IOException(MARKER));
                throw new IOException(MARKER);
            }
            JsonNode result = switch (method) {
                case "initialize" -> JSON.readTree("{\"protocolVersion\":1}");
                case "session/new" -> JSON.readTree("{\"sessionId\":\"synthetic-session\",\"configOptions\":[]}");
                case "session/close" -> JSON.createObjectNode();
                default -> null;
            };
            if (result != null) driver.receive(JSON.createObjectNode().put("jsonrpc", "2.0")
                .set("id", frame.path("id")).set("result", result).toString());
        }
    }

    private static final class Supervisor implements ProcessSupervisor {
        final String failAt;
        final boolean runtimeFailure;
        final AtomicInteger launches = new AtomicInteger(), stops = new AtomicInteger(), releases = new AtomicInteger();
        final List<Wire> wires = new CopyOnWriteArrayList<>();
        volatile Wire current;
        Supervisor(String failAt, boolean runtimeFailure) { this.failAt = failAt; this.runtimeFailure = runtimeFailure; }
        public RunHandle launch(String id, LaunchSpec spec) {
            launches.incrementAndGet(); current = new Wire(failAt, runtimeFailure); wires.add(current);
            return new RunHandle(id, "synthetic", Instant.now(), null);
        }
        public RuntimeIo io(String id) {
            Wire wire = current;
            return new RuntimeIo() {
                public InputStream stdout() { return wire.input; }
                public InputStream stderr() { return InputStream.nullInputStream(); }
                public OutputStream stdin() { return wire; }
            };
        }
        public StopOutcome stop(String id) { stops.incrementAndGet(); return StopOutcome.stopped(StopOutcome.Method.TERMINATE); }
        public EndFacts endFacts(String id) { return EndFacts.unknown(); }
        public void release(String id) { releases.incrementAndGet(); }
        void closeInputs() { for (Wire wire : wires) wire.input.close(); }
    }

    private static final class TestProvider implements Provider {
        final Supervisor supervisor;
        TestProvider(Supervisor supervisor) { this.supervisor = supervisor; }
        public ProviderDescriptor descriptor() { return new ProviderDescriptor("dsh", "dsh", "synthetic", "synthetic", List.of()); }
        public LaunchSpec launchSpec(LaunchRequest request) {
            return new LaunchSpec("synthetic", List.of(), request.workingDirectory(), Map.of(), Duration.ofSeconds(2));
        }
        public AgentDriver createDriver(RuntimeIo io, AgentSignalSink sink) {
            var driver = new DshDriver(io, sink); supervisor.current.driver = driver; return driver;
        }
    }
}
