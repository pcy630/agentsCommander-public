package dev.agentsmaster.runner.catalog;

import dev.agentsmaster.adapter_api.driver.DriverSession;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.ProviderCatalogRepository;
import dev.agentsmaster.persistence.TaskRunRepository;
import dev.agentsmaster.runtime.provider.Provider;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * What a provider's CLI can run, observed before the first message instead of after it.
 *
 * <p>The console used to learn a model list only because a run had already opened a native session and
 * written its receipt. That made the first turn of every conversation run with a guess: the user could not
 * choose a model, and the catalogue appeared only once it was too late to matter. This service splits that
 * observation out of the run: it opens the CLI in the project directory, performs the handshake and the
 * protocol's own enumeration, and sends no prompt. No message, no task run and no native turn is produced.
 *
 * <p>Two operations with deliberately different costs:
 *
 * <ul>
 *   <li>{@link #read} answers from memory plus the last stored body. It never starts a probe and never waits
 *       for a CLI, so a page render cannot be held open by a process that is logged out, slow or hung. A
 *       failed discovery leaves the previous list in place and reports the failure beside it — a CLI that
 *       stopped answering has not started offering nothing.</li>
 *   <li>{@link #refresh} returns a receipt immediately and performs the bounded probe in the background.
 *       Repeated requests for one {@code (provider, project, model)} merge into the running observation, so
 *       a poll cannot start a probe per request.</li>
 * </ul>
 *
 * <p>A prompt-free probe has its own global permit and may overlap business runs in the same actual
 * project directory. If its process stop remains unconfirmed, cleanup retains that probe permit until
 * reconciliation proves the process is gone; it never reserves a business slot or project lease.
 *
 * <p><b>State is in memory on purpose.</b> {@code LOADING} describes this JVM's in-flight probe; persisting
 * it would turn a service restart into a discovery that can never finish. After a restart the next read
 * reports the stored catalog, or {@code NOT_OBSERVED} when nothing was ever stored.
 *
 * <p>The probe is an injected seam ({@link CatalogProbe}) so the state machine can be exercised without a
 * process, and so the production probe ({@link ProcessCatalogProbe}) stays the only class that knows about
 * argv, pipes and process groups.
 */
public final class ProviderCatalogDiscoveryService implements AutoCloseable {

    /** How long a successful observation answers without being marked stale. */
    public static final Duration CACHE_TTL = Duration.ofMinutes(10);

    /** One discovery's total budget: queueing for the single global probe plus the probe itself. */
    public static final Duration DISCOVERY_TIMEOUT = Duration.ofSeconds(30);

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** The discovery states the contract publishes. */
    public enum State { NOT_OBSERVED, LOADING, READY, FAILED, WAITING }

    /**
     * What a refresh started.
     *
     * @param discoveryId the running observation; null when nothing was started ({@code WAITING}) or when
     *                    the answer came from the stored catalog without a probe
     */
    public record Receipt(String providerId, State state, UUID discoveryId) {}

    /**
     * One read: the state of the discovery plus the last successful observation, if any.
     *
     * @param catalog the stored body, already narrowed to {@code modelId} when one was asked for; null when
     *                nothing has ever been observed
     */
    public record Reading(String providerId, State state, boolean stale, String error, String modelId,
                          ProviderCatalogRepository.Catalog catalog, Diagnostics diagnostics) {
        public Reading(String providerId, State state, boolean stale, String error, String modelId,
                       ProviderCatalogRepository.Catalog catalog) {
            this(providerId, state, stale, error, modelId, catalog, null);
        }
    }

    /** Facts of the last completed probe for this exact context, not facts of an older catalog. */
    public record Diagnostics(String errorCode, Instant checkedAt, String executablePath,
                              String cliVersionSource, String runtimeUser, String configHome,
                              String profile, String persistenceRoot) {}

    /** Only controlled phase outcomes can enter the public diagnostic code. */
    enum ProbeFailure {
        NOT_INSTALLED("provider_not_installed"), LAUNCH("provider_launch_failed"),
        HANDSHAKE("provider_handshake_failed"), DISCOVERY("catalog_discovery_failed"),
        TIMEOUT("catalog_discovery_timed_out"), STOP_UNCONFIRMED("catalog_stop_unconfirmed");
        private final String code;
        ProbeFailure(String code) { this.code = code; }
    }

    /** One invocation's facts. It is owned by its discovery thread and is never reused across probes. */
    public static final class ProbeObservation {
        private ProbeFailure failure;
        private Provider.CatalogMetadata metadata;
        void metadata(Provider.CatalogMetadata verified) { metadata = verified; }
        void failed(ProbeFailure known) { failure = known; }
        void failedIfUnknown(ProbeFailure known) { if (failure == null) failure = known; }
        private Diagnostics finished(Instant checkedAt, State state) {
            String code = state == State.FAILED && failure != null ? failure.code : null;
            // Only a completed successful attempt may publish its verified package declaration.
            // Its accepted entry is not an OS interpreter, user/home or atomic loaded-byte claim.
            Provider.CatalogMetadata completed = state == State.READY ? metadata : null;
            return new Diagnostics(code, checkedAt,
                completed == null ? null : completed.entryPath().toString(),
                completed == null ? null : "package-metadata", null, null, null, null);
        }
    }

    /**
     * The prompt-free observation of one CLI context.
     *
     * <p>An implementation must return within {@code timeout} and must leave no process behind: a probe is
     * only ever an observation, so the only acceptable outputs are a catalog or a failure.
     */
    @FunctionalInterface
    public interface CatalogProbe {
        DriverSession.Catalog probe(String providerId, Path cwd, String modelId, Duration timeout)
            throws InterruptedException;

        /** Legacy implementations remain functional interfaces and contribute no invented phase facts. */
        default DriverSession.Catalog probe(String providerId, Path cwd, String modelId, Duration timeout,
                                            ProbeObservation observation) throws InterruptedException {
            return probe(providerId, cwd, modelId, timeout);
        }
    }

    /**
     * The persistence and project facts a discovery needs, as one seam.
     *
     * <p>It exists so the state machine can be tested without a database; {@link #jdbc} is the production
     * implementation, and it is exactly the three reads the service is allowed to make.
     */
    public interface CatalogStore {
        Optional<ProviderCatalogRepository.Catalog> catalog(String providerId, String contextKey);

        void record(String providerId, String contextKey, DriverSession.Catalog catalog);

        Optional<Path> projectDirectory(UUID projectId);

        /** Project occupancy diagnostics retained for callers; discovery never gates on this value. */
        boolean projectBusy(UUID projectId);

        static CatalogStore jdbc(ProviderCatalogRepository catalogs, ProjectRepository projects,
                                 TaskRunRepository runs) {
            return new CatalogStore() {
                @Override public Optional<ProviderCatalogRepository.Catalog> catalog(String providerId,
                                                                                    String contextKey) {
                    // The empty key is the deployment-wide row a pre-context observation left behind.
                    return catalogs.find(providerId, contextKey);
                }

                @Override public void record(String providerId, String contextKey,
                                             DriverSession.Catalog catalog) {
                    catalogs.upsert(providerId, contextKey, catalog.cliVersion(), catalog.source(),
                        catalog.body());
                }

                @Override public Optional<Path> projectDirectory(UUID projectId) {
                    return projects.find(projectId).map(project -> directory(project.canonicalDirectory()));
                }

                @Override public boolean projectBusy(UUID projectId) {
                    return runs.hasOccupyingRun(projectId);
                }
            };
        }
    }

    /** One key's discovery state. Every field is guarded by the entry's own monitor. */
    private static final class Entry {
        private State state;
        private String error;
        private Diagnostics diagnostics;
        private UUID discoveryId;
        private boolean probing;
    }

    private final CatalogStore store;
    private final CatalogProbe probe;
    private final Clock clock;
    private final Duration ttl;
    private final Duration timeout;
    private final Map<String, Entry> entries = new ConcurrentHashMap<>();
    /** Independent of the business cap: one prompt-free native probe at a time. */
    private final Semaphore oneProbe = new Semaphore(1);
    private final ExecutorService discoveries = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "provider-catalog-discovery");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean closed = new AtomicBoolean();

    public ProviderCatalogDiscoveryService(CatalogStore store, CatalogProbe probe, Clock clock) {
        this(store, probe, clock, CACHE_TTL, DISCOVERY_TIMEOUT);
    }

    public ProviderCatalogDiscoveryService(CatalogStore store, CatalogProbe probe, Clock clock,
                                           Duration ttl, Duration timeout) {
        if (store == null) throw new IllegalArgumentException("store is required");
        if (probe == null) throw new IllegalArgumentException("probe is required");
        if (clock == null) throw new IllegalArgumentException("clock is required");
        if (ttl == null || ttl.isNegative() || ttl.isZero()) throw new IllegalArgumentException("ttl must be positive");
        if (timeout == null || timeout.isNegative() || timeout.isZero())
            throw new IllegalArgumentException("timeout must be positive");
        this.store = store;
        this.probe = probe;
        this.clock = clock;
        this.ttl = ttl;
        this.timeout = timeout;
    }

    /**
     * The discovery state and the last successful list. Never starts a probe and never waits for one.
     *
     * <p>A requested {@code modelId} is answered from that model's own context. When no observation exists
     * for the model yet, the project's list is used for the menu and the model's own entry — if the CLI
     * attached levels to it — supplies the levels; a model whose levels were never observed is reported as
     * {@code NOT_OBSERVED} rather than with another model's levels.
     */
    public Reading read(String providerId, UUID projectId, String modelId) {
        String model = normalize(modelId);
        Entry entry = entries.get(entryKey(providerId, context(projectId, model)));
        var exact = store.catalog(providerId, context(projectId, model));
        boolean narrowedFromProject = false;
        if (exact.isEmpty() && model != null) {
            exact = store.catalog(providerId, projectContext(projectId));
            narrowedFromProject = exact.isPresent();
        }
        var catalog = exact.map(stored -> model == null ? stored : narrow(stored, model)).orElse(null);

        State state;
        EntryView observed = snapshot(entry);
        State discovered = observed.state();
        state = discovered == null ? (catalog == null ? State.NOT_OBSERVED : State.READY) : discovered;
        // A borrowed model list answers the menu, not the model's levels: callers must see that the one
        // thing they asked about is still unobserved, so they know a refresh is the next honest step.
        if (narrowedFromProject && state == State.READY
            && (catalog == null || !hasObservedLevels(catalog.body(), model)))
            state = State.NOT_OBSERVED;
        if (state == State.READY && catalog == null) state = State.NOT_OBSERVED;

        boolean stale = catalog != null && catalog.observedAt() != null
            && catalog.observedAt().isBefore(clock.instant().minus(ttl));
        return new Reading(providerId, state, stale, observed.error(), model, catalog, observed.diagnostics());
    }

    /**
     * Starts (or joins) one bounded, prompt-free observation.
     *
     * <p>The answer is a receipt, not the result: the caller polls {@link #read} for the state.
     * Business occupancy does not delay discovery; additional probes queue for the global permit.
     */
    public Receipt refresh(String providerId, UUID projectId, String modelId) {
        if (closed.get()) throw new IllegalStateException("catalog discovery is closed");
        if (projectId == null) throw new IllegalArgumentException("projectId is required to start a discovery");
        String model = normalize(modelId);
        String context = context(projectId, model);
        Entry entry = entries.computeIfAbsent(entryKey(providerId, context), key -> new Entry());
        UUID discoveryId;
        synchronized (entry) {
            if (entry.probing) {
                // Merged: a poll that arrives while one probe runs must not start a second one.
                return new Receipt(providerId, State.LOADING, entry.discoveryId);
            }
            discoveryId = UUID.randomUUID();
            entry.discoveryId = discoveryId;
            entry.state = State.LOADING;
            entry.error = null;
            entry.probing = true;
        }
        UUID started = discoveryId;
        discoveries.execute(() -> discover(providerId, projectId, model, context, entry, started));
        return new Receipt(providerId, State.LOADING, started);
    }

    /** Cancels whatever is running and waits briefly for the probes to release their processes. */
    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        discoveries.shutdownNow();
        try {
            discoveries.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * One discovery, with a single deadline for queueing and for the probe itself.
     *
     * <p>Interrupted or failed probes stop reporting {@code LOADING}. If their process stop cannot be
     * confirmed, cleanup keeps the independent probe permit until the supervisor proves it is gone.
     */
    private void discover(String providerId, UUID projectId, String modelId, String context, Entry entry,
                          UUID discoveryId) {
        long deadline = System.nanoTime() + timeout.toNanos();
        boolean globalPermit = false;
        boolean cleanupOwnsPermit = false;
        var observation = new ProbeObservation();
        try {
            long queued = deadline - System.nanoTime();
            if (queued <= 0 || !oneProbe.tryAcquire(queued, TimeUnit.NANOSECONDS)) {
                observation.failed(ProbeFailure.TIMEOUT);
                throw new IllegalStateException("catalog_discovery_busy");
            }
            globalPermit = true;
            if (Thread.interrupted()) throw new InterruptedException("catalog discovery was cancelled");
            Path cwd = store.projectDirectory(projectId)
                .orElseThrow(() -> new IllegalStateException("project_directory_missing"));
            long left = deadline - System.nanoTime();
            if (left <= 0) {
                observation.failed(ProbeFailure.TIMEOUT);
                throw new IllegalStateException("catalog_discovery_timed_out");
            }
            DriverSession.Catalog catalog = probe.probe(providerId, cwd, modelId, Duration.ofNanos(left), observation);
            if (catalog == null) throw new IllegalStateException("catalog_not_reported");
            store.record(providerId, context, catalog);
            settle(entry, discoveryId, State.READY, null, observation);
        } catch (PendingProbeCleanup pending) {
            observation.failed(ProbeFailure.STOP_UNCONFIRMED);
            settle(entry, discoveryId, State.FAILED, pending.getMessage(), observation);
            cleanupOwnsPermit = true;
            try {
                discoveries.execute(() -> reconcile(pending));
            } catch (java.util.concurrent.RejectedExecutionException closing) {
                // Shutdown cannot turn an unproven process stop into permission to launch another one.
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            observation.failedIfUnknown(ProbeFailure.DISCOVERY);
            settle(entry, discoveryId, State.FAILED, "catalog_discovery_cancelled", observation);
        } catch (RuntimeException failure) {
            observation.failedIfUnknown(ProbeFailure.DISCOVERY);
            settle(entry, discoveryId, State.FAILED, reasonOf(failure), observation);
        } finally {
            if (!cleanupOwnsPermit && globalPermit) oneProbe.release();
            synchronized (entry) {
                if (discoveryId.equals(entry.discoveryId)) entry.probing = false;
            }
        }
    }

    /** An unconfirmed probe keeps its independent permit until a process stop is proven. */
    private void reconcile(PendingProbeCleanup pending) {
        while (!closed.get()) {
            boolean stopped;
            try { stopped = pending.reconcile(); }
            catch (RuntimeException unconfirmed) { stopped = false; }
            if (stopped) {
                oneProbe.release();
                return;
            }
            try {
                TimeUnit.MILLISECONDS.sleep(250);
            } catch (InterruptedException closing) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /** Publishes one ending, unless a later refresh has already replaced this discovery. */
    private void settle(Entry entry, UUID discoveryId, State state, String error, ProbeObservation observation) {
        synchronized (entry) {
            if (!discoveryId.equals(entry.discoveryId)) return;
            entry.state = state;
            entry.error = error;
            entry.diagnostics = observation.finished(clock.instant(), state);
        }
    }

    private record EntryView(State state, String error, Diagnostics diagnostics) {}

    /** Read the three related facts together; a concurrent completion cannot mix two attempts. */
    private static EntryView snapshot(Entry entry) {
        if (entry == null) return new EntryView(null, null, null);
        synchronized (entry) {
            return new EntryView(entry.state, entry.error, entry.diagnostics);
        }
    }

    /**
     * The project list with one model's own levels promoted to the answer.
     *
     * <p>The stored body keeps every model's nested levels, so narrowing copies the list unchanged and
     * selects the requested model's array. A model that carries none keeps an empty list: its levels were
     * never observed, and repeating another model's set here is the defect this shape exists to prevent.
     */
    private static ProviderCatalogRepository.Catalog narrow(ProviderCatalogRepository.Catalog catalog,
                                                            String modelId) {
        JsonNode body = catalog.body();
        JsonNode models = body.path("models").isArray() ? body.path("models") : JSON.createArrayNode();
        JsonNode levels = null;
        for (JsonNode model : models) {
            if (!modelId.equals(model.path("id").asString(null))) continue;
            JsonNode nested = model.path("thoughtLevels");
            if (nested.isArray()) levels = nested;
        }
        ObjectNode narrowed = JSON.createObjectNode();
        narrowed.set("models", models.deepCopy());
        narrowed.set("thoughtLevels", levels == null ? JSON.createArrayNode() : levels.deepCopy());
        return new ProviderCatalogRepository.Catalog(catalog.providerId(), catalog.cliVersion(),
            catalog.source(), narrowed, catalog.observedAt());
    }

    private static boolean hasObservedLevels(JsonNode body, String modelId) {
        for (JsonNode model : body.path("models")) {
            if (modelId.equals(model.path("id").asString(null)))
                return model.path("thoughtLevels").isArray();
        }
        return false;
    }

    /**
     * The context a catalog belongs to: the project for a model list, and the project plus the model for a
     * session receipt about one model.
     *
     * <p>This is the same convention {@code RunDispatcher.catalogContext} writes, so a normal run can never
     * land its own observation under another model's key.
     */
    static String context(UUID projectId, String modelId) {
        String project = projectContext(projectId);
        return modelId == null || project.isEmpty() ? project : project + "|" + modelId;
    }

    private static String projectContext(UUID projectId) {
        return projectId == null ? "" : projectId.toString();
    }

    private static String entryKey(String providerId, String context) {
        return providerId + '\u0000' + context;
    }

    private static String normalize(String modelId) {
        if (modelId == null || modelId.isBlank()) return null;
        String trimmed = modelId.strip();
        if (trimmed.length() > 200) throw new IllegalArgumentException("modelId must not exceed 200 characters");
        return trimmed;
    }

    private static String reasonOf(Throwable failure) {
        return CatalogFailures.reason(failure);
    }

    /** The real project directory, or nothing when the row names a directory this host cannot use. */
    private static Path directory(String canonicalDirectory) {
        if (canonicalDirectory == null || canonicalDirectory.isBlank()) return null;
        try {
            Path directory = Path.of(canonicalDirectory);
            return Files.isDirectory(directory) ? directory : null;
        } catch (InvalidPathException malformed) {
            return null;
        }
    }
}
