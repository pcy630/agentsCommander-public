package dev.agentsmaster.adapter_dsh;

import static org.junit.jupiter.api.Assertions.*;

import dev.agentsmaster.adapter_api.driver.AgentDriver;
import dev.agentsmaster.adapter_api.driver.AgentSignalSink;
import dev.agentsmaster.adapter_api.driver.DriverSession;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.ProviderCatalogRepository;
import dev.agentsmaster.runner.catalog.ProcessCatalogProbe;
import dev.agentsmaster.runner.catalog.ProviderCatalogDiscoveryService;
import dev.agentsmaster.runtime.RuntimeIo;
import dev.agentsmaster.runtime.process.EndFacts;
import dev.agentsmaster.runtime.process.LaunchRefusedException;
import dev.agentsmaster.runtime.process.LaunchSpec;
import dev.agentsmaster.runtime.process.ProcessSupervisor;
import dev.agentsmaster.runtime.process.RunHandle;
import dev.agentsmaster.runtime.process.StopOutcome;
import dev.agentsmaster.runtime.provider.LaunchRequest;
import dev.agentsmaster.runtime.provider.Provider;
import dev.agentsmaster.runtime.provider.ProviderDescriptor;
import dev.agentsmaster.runtime.provider.ProviderRegistry;
import dev.agentsmaster.web.api.ApiView;
import dev.agentsmaster.web.api.ProviderController;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * B4 diagnostics contract through the real DSH driver, probe, discovery and controller/Jackson.
 * Runtime IO, process supervision, project lookup and catalog storage are controlled seams.
 * No OS process, credentials, HTTP network or PostgreSQL are used.
 */
@Timeout(value = 12, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class DshCatalogDiagnosticsTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final UUID PROJECT = UUID.fromString("11111111-2222-3333-4444-555555555555");
    private static final UUID OTHER_PROJECT = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
    private static final String PRIVATE_MARKER = "B4_SYNTHETIC_PRIVATE_ONLY";
    private static final String MODEL_A = "[\"synthetic\",\"model-a\"]";
    private static final String MODEL_B = "[\"synthetic\",\"model-b\"]";

    @TempDir
    Path temporaryDirectory;

    @Test
    void unrefreshedGetIsReadOnlyAndUnknown() throws Exception {
        try (Harness h = new Harness(temporaryDirectory)) {
            var view = h.read(PROJECT, null);
            var json = publicJson(view);
            assertEquals("NOT_OBSERVED", view.state());
            assertNull(view.observedAt(), "GET must not invent an observation");
            assertEquals(0, h.supervisor.launches.get(), "GET must not launch a CLI");
            assertFalse(json.hasNonNull("diagnostics"), "never-probed diagnostics must remain unknown");
        }
    }

    @Test
    void successfulRefreshPublishesCompletedProbeFacts() throws Exception {
        try (Harness h = new Harness(temporaryDirectory)) {
            h.refresh(PROJECT, null);
            var view = h.await(PROJECT, null, "READY");
            assertEquals(1, h.supervisor.launches.get());
            assertEquals(1, h.supervisor.releases.get());
            assertEquals(2, view.models().size());
            assertTrue(view.thoughtLevels().stream().anyMatch(level -> level.id().equals("")),
                "an actual empty effort token must remain selectable");
            assertTrue(h.read(PROJECT, MODEL_A).thoughtLevels().stream()
                .anyMatch(level -> level.id().equals("")));
            assertEquals("NOT_OBSERVED", h.read(PROJECT, MODEL_B).state());
            assertTrue(h.read(PROJECT, MODEL_B).thoughtLevels().isEmpty(),
                "unobserved model B must not borrow model A's levels");
            assertEquals("NOT_OBSERVED", h.read(OTHER_PROJECT, null).state());
            assertEquals("NOT_OBSERVED", h.read(null, null).state());
            assertNull(h.service.read("other", PROJECT, null).catalog());
            assertEquals(0, h.store.busyReads.get(), "business occupancy is not a discovery gate");
            assertNull(view.cliVersion(), "DSH bridge 0.0.1 is not a CLI version");
            assertEquals(h.clock.instant(), view.observedAt());
            assertTrue(h.supervisor.wires.stream().flatMap(wire -> wire.methods.stream())
                .noneMatch("session/prompt"::equals), "refresh must send no prompt");
            assertDiagnostics(h, view, null);
        }
    }

    @Test
    void typedLaunchRefusalPublishesKnownLaunchPhase() throws Exception {
        assertPhaseFailure(Mode.LAUNCH, "provider_launch_failed", "provider_launch_failed");
    }

    @Test
    void initializeRpcFailurePublishesKnownHandshakePhase() throws Exception {
        assertPhaseFailure(Mode.INITIALIZE, "provider_handshake_failed", "native_rpc_error:-32603");
    }

    @Test
    void catalogRpcFailurePublishesKnownDiscoveryPhase() throws Exception {
        assertPhaseFailure(Mode.CATALOG, "catalog_discovery_failed", "native_rpc_error:-32603");
    }

    @Test
    void failedRefreshPreservesOldCatalogAndPublishesNewAttemptTime() throws Exception {
        try (Harness h = new Harness(temporaryDirectory)) {
            h.refresh(PROJECT, null);
            var old = h.await(PROJECT, null, "READY");
            Instant observedAt = old.observedAt();
            JsonNode oldBody = h.store.rows.values().iterator().next().body().deepCopy();
            h.clock.now = h.clock.now.plus(Duration.ofMinutes(11));
            h.supervisor.mode = Mode.INITIALIZE;

            h.refresh(PROJECT, null);
            var failed = h.await(PROJECT, null, "FAILED");
            assertEquals(observedAt, failed.observedAt());
            assertTrue(failed.stale());
            assertEquals(oldBody, h.store.rows.values().iterator().next().body());
            assertEquals(old.models(), failed.models());
            assertEquals(2, h.supervisor.launches.get());
            assertEquals(2, h.supervisor.releases.get());
            assertDiagnostics(h, failed, "provider_handshake_failed");
        }
    }

    @Test
    void explicitEmptyCatalogIsObservedAndReachesRepositoryWrite() throws Exception {
        try (Harness h = new Harness(temporaryDirectory)) {
            h.supervisor.mode = Mode.EMPTY;
            h.refresh(PROJECT, null);
            var view = h.await(PROJECT, null, "READY");
            publicJson(view);
            assertNotNull(view.observedAt());
            assertTrue(view.models().isEmpty());
            assertTrue(view.thoughtLevels().isEmpty());
            assertEquals("NOT_OBSERVED", h.read(OTHER_PROJECT, null).state());

            var writes = new AtomicInteger();
            var repository = new ProviderCatalogRepository(new JdbcTemplate() {
                @Override
                public int update(String sql, Object... args) {
                    writes.incrementAndGet();
                    return 1;
                }
            });
            var observed = h.store.rows.values().iterator().next();
            repository.upsert("dsh", PROJECT.toString(), observed.cliVersion(), observed.source(),
                observed.body());
            assertEquals(1, writes.get(),
                "production repository discards successful empty catalog instead of preserving observation");
        }
    }

    @Test
    void aBodyWithoutBothArraysIsNotAnObservationButTwoEmptyArraysAre() {
        var writes = new AtomicInteger();
        var repository = new ProviderCatalogRepository(new JdbcTemplate() {
            @Override
            public int update(String sql, Object... args) {
                writes.incrementAndGet();
                return 1;
            }
        });
        var json = tools.jackson.databind.json.JsonMapper.builder().build();

        repository.upsert("dsh", PROJECT.toString(), null, "session", json.createObjectNode());
        assertEquals(0, writes.get(), "an object without either array is not an observation");

        repository.upsert("dsh", PROJECT.toString(), null, "session",
            json.createObjectNode().set("models", json.createArrayNode()));
        assertEquals(0, writes.get(), "one missing array is still not an observation of both");

        repository.upsert("dsh", PROJECT.toString(), null, "session",
            json.createObjectNode().set("thoughtLevels", json.createArrayNode()));
        assertEquals(0, writes.get(), "the same holds when only the levels are present");

        repository.upsert("dsh", PROJECT.toString(), null, "session",
            json.createObjectNode()
                .set("models", json.createArrayNode())
                .set("thoughtLevels", json.createArrayNode()));
        assertEquals(1, writes.get(),
            "two real arrays are the CLI's own answer even when both are empty, so the row is written");
    }

    @Test
    void unconfirmedStopRetainsPermitUntilPositiveReconciliation() throws Exception {
        try (Harness h = new Harness(temporaryDirectory)) {
            h.supervisor.confirmed = false;
            h.refresh(PROJECT, null);
            var failure = h.await(PROJECT, null, "FAILED");
            assertEquals("catalog_discovery_stop_unconfirmed", failure.error());

            var field = ProviderCatalogDiscoveryService.class.getDeclaredField("oneProbe");
            field.setAccessible(true);
            Semaphore permit = (Semaphore) field.get(h.service);
            assertEquals(0, permit.availablePermits());
            assertEquals(0, h.supervisor.releases.get());
            h.refresh(OTHER_PROJECT, null);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (!permit.hasQueuedThreads() && System.nanoTime() < deadline) Thread.sleep(4);
            assertTrue(permit.hasQueuedThreads(), "a real second discovery must queue on the retained permit");
            assertEquals(1, h.supervisor.launches.get(), "an unconfirmed process must prevent the next launch");

            h.supervisor.confirmed = true;
            h.await(OTHER_PROJECT, null, "READY");
            assertEquals(2, h.supervisor.launches.get());
            assertEquals(2, h.supervisor.releases.get());
            assertDiagnostics(h, failure, "catalog_stop_unconfirmed");
        }
    }

    private void assertPhaseFailure(Mode mode, String code, String publicError) throws Exception {
        try (Harness h = new Harness(temporaryDirectory)) {
            h.supervisor.mode = mode;
            h.refresh(PROJECT, null);
            var view = h.await(PROJECT, null, "FAILED");
            publicJson(view);
            assertEquals(publicError, view.error(), "existing safe failure mapping must survive");
            assertNull(view.observedAt());
            assertTrue(view.models().isEmpty());
            if (mode == Mode.LAUNCH) {
                assertTrue(h.supervisor.wires.isEmpty());
                assertEquals(0, h.supervisor.stops.get(), "a typed launch refusal did not reach later phases");
            } else {
                assertTrue(h.supervisor.current.methods.contains("initialize"));
                assertEquals(mode == Mode.CATALOG, h.supervisor.current.methods.contains("session/new"),
                    "the real protocol must establish which phase was reached");
            }
            assertDiagnostics(h, view, code);
        }
    }

    private static JsonNode publicJson(ApiView.ProviderCatalogView view) {
        JsonNode json = JSON.readTree(JSON.writeValueAsString(view));
        assertFalse(json.toString().contains(PRIVATE_MARKER),
            "unreviewed private error reached actual Controller/Jackson");
        return json;
    }

    private static void assertDiagnostics(Harness h, ApiView.ProviderCatalogView view, String errorCode) {
        JsonNode facts = publicJson(view).path("diagnostics");
        assertTrue(facts.isObject(), "completed refresh facts absent from actual Controller/ApiView/Jackson");
        assertEquals(h.clock.instant(), Instant.parse(facts.path("checkedAt").asString("")),
            "checkedAt must describe this completed probe, not the old catalog");
        assertEquals(errorCode, facts.path("errorCode").asString(null),
            "the known phase must produce the stable diagnostic code");
        // The synthetic supervisor establishes none of these effective runtime facts.
        for (String unknown : List.of("executablePath", "cliVersionSource", "runtimeUser", "configHome",
                                     "persistenceRoot")) {
            assertFalse(facts.hasNonNull(unknown), "unknown runtime fact must remain null: " + unknown);
        }
        assertTrue(!facts.hasNonNull("profile") || "acp".equals(facts.path("profile").asString(null)),
            "the launch spec establishes only the ACP profile; no other profile may be guessed");
        assertNull(view.cliVersion(), "protocol bridge 0.0.1 must not become npm/CLI version evidence");
    }

    private enum Mode { OK, LAUNCH, INITIALIZE, CATALOG, EMPTY }

    private static final class MutableClock extends Clock {
        private volatile Instant now = Instant.parse("2026-10-31T04:00:00Z");
        @Override public Instant instant() { return now; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
    }

    private static final class QuietInput extends InputStream {
        private final CountDownLatch ended = new CountDownLatch(1);
        @Override
        public int read() {
            try { ended.await(); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            return -1;
        }
        @Override public void close() { ended.countDown(); }
    }

    /** Server responses are synthetic; request serialization and all consumer projection are real. */
    private static final class Wire extends OutputStream {
        private final Mode mode;
        private final QuietInput input = new QuietInput();
        private final List<String> methods = new CopyOnWriteArrayList<>();
        private volatile DshDriver driver;

        Wire(Mode mode) { this.mode = mode; }

        @Override
        public void write(int value) throws IOException { write(new byte[] {(byte) value}); }

        @Override
        public void write(byte[] bytes, int offset, int count) {
            JsonNode request = JSON.readTree(new String(bytes, offset, count, StandardCharsets.UTF_8));
            String method = request.path("method").asString("");
            methods.add(method);
            var reply = JSON.createObjectNode().put("jsonrpc", "2.0").set("id", request.path("id"));
            if ((mode == Mode.INITIALIZE && method.equals("initialize"))
                || (mode == Mode.CATALOG && method.equals("session/new"))) {
                reply.putObject("error").put("code", -32603).put("message", PRIVATE_MARKER)
                    .put("data", PRIVATE_MARKER);
            } else if (method.equals("initialize")) {
                var result = reply.putObject("result").put("protocolVersion", 1);
                result.putObject("agentInfo").put("name", "synthetic-bridge").put("version", "0.0.1");
            } else if (method.equals("session/new") || method.equals("session/set_config_option")) {
                reply.set("result", receipt(mode == Mode.EMPTY));
            } else if (method.equals("session/close")) {
                reply.putObject("result");
            } else {
                return;
            }
            driver.receive(reply.toString());
        }
    }

    private static JsonNode receipt(boolean empty) {
        var root = JSON.createObjectNode().put("sessionId", "synthetic-b4-session");
        var options = root.putArray("configOptions");
        var model = options.addObject().put("id", "model").put("category", "model")
            .put("type", "select").put("currentValue", MODEL_A);
        var groups = model.putArray("options");
        if (!empty) {
            var leaves = groups.addObject().put("group", "synthetic").putArray("options");
            leaves.addObject().put("value", MODEL_A).put("name", "model-a");
            leaves.addObject().put("value", MODEL_B).put("name", "model-b");
        }
        var effort = options.addObject().put("id", "reasoning_effort").put("category", "thought_level")
            .put("type", "select").put("currentValue", "");
        var levels = effort.putArray("options");
        if (!empty) {
            levels.addObject().put("value", "").put("name", "Default");
            levels.addObject().put("value", "high").put("name", "High");
        }
        return root;
    }

    private static final class Supervisor implements ProcessSupervisor {
        private volatile Mode mode = Mode.OK;
        private volatile boolean confirmed = true;
        private volatile Wire current;
        private final List<Wire> wires = new CopyOnWriteArrayList<>();
        private final AtomicInteger launches = new AtomicInteger();
        private final AtomicInteger stops = new AtomicInteger();
        private final AtomicInteger releases = new AtomicInteger();

        @Override
        public RunHandle launch(String id, LaunchSpec spec) {
            launches.incrementAndGet();
            if (mode == Mode.LAUNCH) {
                throw new LaunchRefusedException(
                    LaunchRefusedException.Reason.INVALID_LAUNCH_CONFIGURATION, PRIVATE_MARKER);
            }
            current = new Wire(mode);
            wires.add(current);
            return new RunHandle(id, "synthetic-unit", Instant.now(), null);
        }

        @Override
        public RuntimeIo io(String id) {
            Wire wire = current;
            return new RuntimeIo() {
                @Override public InputStream stdout() { return wire.input; }
                @Override public InputStream stderr() { return InputStream.nullInputStream(); }
                @Override public OutputStream stdin() { return wire; }
            };
        }

        @Override
        public StopOutcome stop(String id) {
            stops.incrementAndGet();
            return confirmed ? StopOutcome.stopped(StopOutcome.Method.TERMINATE)
                : StopOutcome.unconfirmed("synthetic stop unconfirmed");
        }

        @Override public EndFacts endFacts(String id) { return EndFacts.unknown(); }
        @Override public void release(String id) { releases.incrementAndGet(); }
    }

    private static final class Store implements ProviderCatalogDiscoveryService.CatalogStore {
        private final Map<String, ProviderCatalogRepository.Catalog> rows = new ConcurrentHashMap<>();
        private final Path cwd;
        private final MutableClock clock;
        private final AtomicInteger busyReads = new AtomicInteger();

        Store(Path cwd, MutableClock clock) { this.cwd = cwd; this.clock = clock; }

        @Override
        public Optional<ProviderCatalogRepository.Catalog> catalog(String providerId, String context) {
            return Optional.ofNullable(rows.get(providerId + "\0" + context));
        }

        @Override
        public void record(String providerId, String context, DriverSession.Catalog catalog) {
            rows.put(providerId + "\0" + context, new ProviderCatalogRepository.Catalog(providerId,
                catalog.cliVersion(), catalog.source(), catalog.body().deepCopy(), clock.instant()));
        }

        @Override
        public Optional<Path> projectDirectory(UUID project) {
            return PROJECT.equals(project) || OTHER_PROJECT.equals(project) ? Optional.of(cwd) : Optional.empty();
        }

        @Override
        public boolean projectBusy(UUID project) { busyReads.incrementAndGet(); return true; }
    }

    private static final class Harness implements AutoCloseable {
        private final Path owned;
        private final Path cwd;
        private final MutableClock clock = new MutableClock();
        private final Supervisor supervisor = new Supervisor();
        private final Store store;
        private final ProviderCatalogDiscoveryService service;
        private final ProviderController controller;

        Harness(Path owned) throws IOException {
            this.owned = owned.toAbsolutePath().normalize();
            cwd = Files.createTempDirectory(this.owned, "project-").toAbsolutePath();
            store = new Store(cwd, clock);
            DshProvider real = new DshProvider(new DshProfile(clock));
            Provider wrapped = new Provider() {
                @Override public ProviderDescriptor descriptor() { return real.descriptor(); }
                @Override public LaunchSpec launchSpec(LaunchRequest request) { return real.launchSpec(request); }
                @Override
                public AgentDriver createDriver(RuntimeIo io, AgentSignalSink sink) {
                    DshDriver driver = (DshDriver) real.createDriver(io, sink);
                    supervisor.current.driver = driver;
                    return driver;
                }
            };
            var registry = new ProviderRegistry(List.of(wrapped));
            service = new ProviderCatalogDiscoveryService(store, new ProcessCatalogProbe(registry, supervisor),
                clock, Duration.ofMinutes(10), Duration.ofSeconds(3));
            JdbcTemplate projectLookup = new JdbcTemplate() {
                @Override
                @SuppressWarnings("unchecked")
                public <T> List<T> query(String sql, RowMapper<T> mapper, Object... args) {
                    if (sql.startsWith("select * from project")
                        && (PROJECT.equals(args[0]) || OTHER_PROJECT.equals(args[0]))) {
                        return List.of((T) new ProjectRepository.Project((UUID) args[0], "synthetic",
                            cwd.toString(), null, null, null, null));
                    }
                    throw new AssertionError("unexpected project query");
                }
            };
            controller = new ProviderController(registry, new ProjectRepository(projectLookup), service);
        }

        ApiView.ProviderCatalogView read(UUID project, String model) {
            return controller.catalog("dsh", project, model);
        }

        void refresh(UUID project, String model) {
            var response = controller.refresh("dsh", "synthetic-csrf",
                new ProviderController.CatalogRefresh(project, model));
            assertEquals(202, response.getStatusCode().value());
        }

        /** Read-only reflection establishes settlement; it never changes production state. */
        ApiView.ProviderCatalogView await(UUID project, String model, String expected) throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
            do {
                var view = read(project, model);
                if (view.state().equals(expected)) {
                    var entries = ProviderCatalogDiscoveryService.class.getDeclaredField("entries");
                    entries.setAccessible(true);
                    Object entry = ((Map<?, ?>) entries.get(service))
                        .get("dsh\0" + project + (model == null ? "" : "|" + model));
                    if (entry != null) {
                        var probing = entry.getClass().getDeclaredField("probing");
                        probing.setAccessible(true);
                        synchronized (entry) {
                            if (!probing.getBoolean(entry)) return view;
                        }
                    }
                }
                Thread.sleep(4);
            } while (System.nanoTime() < deadline);
            throw new AssertionError("expected settled state " + expected);
        }

        @Override
        public void close() throws IOException {
            supervisor.confirmed = true;
            try {
                service.close();
            } finally {
                try {
                    for (Wire wire : supervisor.wires) {
                        try { if (wire.driver != null) wire.driver.close(); }
                        finally { wire.input.close(); }
                    }
                } finally {
                    Path actual = cwd.toRealPath();
                    Path root = owned.toRealPath();
                    assertTrue(actual.startsWith(root) && !actual.equals(root),
                        "cleanup outside JUnit-owned temporary directory");
                    try (var paths = Files.walk(actual)) {
                        for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
                    }
                }
            }
        }
    }
}
