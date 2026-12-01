package dev.agentsmaster.runner.catalog;

import dev.agentsmaster.adapter_api.driver.AgentDriver;
import dev.agentsmaster.adapter_api.driver.AgentSignalSink;
import dev.agentsmaster.adapter_api.driver.DriverSession;
import dev.agentsmaster.adapter_api.driver.SessionRequest;
import dev.agentsmaster.runner.catalog.ProviderCatalogDiscoveryService.CatalogProbe;
import dev.agentsmaster.runner.catalog.ProviderCatalogDiscoveryService.ProbeObservation;
import dev.agentsmaster.runner.catalog.ProviderCatalogDiscoveryService.ProbeFailure;
import dev.agentsmaster.runtime.RuntimeIo;
import dev.agentsmaster.runtime.process.ProcessSupervisor;
import dev.agentsmaster.runtime.process.LaunchRefusedException;
import java.util.function.BooleanSupplier;
import dev.agentsmaster.runtime.process.StopOutcome;
import dev.agentsmaster.runtime.provider.Provider;
import dev.agentsmaster.runtime.provider.ProviderRegistry;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * One prompt-free observation of an installed CLI, using the same launch and driver a run would.
 *
 * <p>It is deliberately a copy of the run's opening sequence minus the prompt: handshake, then the protocol's
 * own enumeration, then nothing. A discovery that re-implemented the protocol would be a second, unverified
 * dialect; this one reuses the provider's launch spec and driver, so what it reports is exactly what a run
 * would see.
 *
 * <p>Order matters and is the same for both protocols. The handshake first, because a driver may only learn
 * its CLI version there (Codex puts it in the user agent) and because a model list is only meaningful from a
 * process that accepted us. Then {@link AgentDriver#catalog()} — Codex answers with {@code model/list}. A
 * provider whose catalogue lives in the session receipt (ACP {@code configOptions}) returns nothing there, so
 * a session is opened and its receipt is the answer. A session is opened only when the simpler question
 * returned nothing: Codex does not need a thread to list models, and creating one would write native state
 * for a conversation the user has not started.
 *
 * <p><b>No prompt is ever sent.</b> Nothing in this class calls {@link AgentDriver#submit}; the probe's only
 * output is the {@link DriverSession.Catalog} it returns. Every signal the driver publishes on the way is
 * dropped, because a discovery is not a turn and has no timeline.
 *
 * <p>The driver is closed and the process group is stopped on success, failure, timeout and interruption
 * alike. An unconfirmed stop fails discovery and retains its supervision record for reconciliation;
 * only a confirmed stop releases it. The probe id is recognizable as a discovery
 * ({@code catalog-...}) and is never inserted into {@code task_run}: it names a process, not a run.
 */
public final class ProcessCatalogProbe implements CatalogProbe {

    /** A discovery has no timeline, so every signal it causes is dropped at the sink. */
    private static final AgentSignalSink DISCARD = signal -> { };
    private static final Duration CLOSE_TIMEOUT = Duration.ofSeconds(1);
    /** The protocol-level close gets its own bounded stage before the process stop. */
    static final long PREPARE_CLOSE_BUDGET_MS = 5_000;

    private final ProviderRegistry providers;
    private final ProcessSupervisor supervisor;
    private final BooleanSupplier admissionAllowed;
    private final BooleanSupplier knownAdmissionBlocked;

    public ProcessCatalogProbe(ProviderRegistry providers, ProcessSupervisor supervisor) {
        this(providers, supervisor, () -> true);
    }

    public ProcessCatalogProbe(ProviderRegistry providers, ProcessSupervisor supervisor, BooleanSupplier admissionAllowed) {
        this(providers, supervisor, admissionAllowed, () -> false);
    }

    public ProcessCatalogProbe(ProviderRegistry providers, ProcessSupervisor supervisor, BooleanSupplier admissionAllowed,
                               BooleanSupplier knownAdmissionBlocked) {
        this.admissionAllowed = java.util.Objects.requireNonNull(admissionAllowed, "admissionAllowed");
        this.knownAdmissionBlocked = java.util.Objects.requireNonNull(knownAdmissionBlocked, "knownAdmissionBlocked");
        if (providers == null) throw new IllegalArgumentException("providers is required");
        if (supervisor == null) throw new IllegalArgumentException("supervisor is required");
        this.providers = providers;
        this.supervisor = supervisor;
    }

    @Override
    public DriverSession.Catalog probe(String providerId, Path cwd, String modelId, Duration timeout)
            throws InterruptedException {
        return probe(providerId, cwd, modelId, timeout, new ProbeObservation());
    }

    @Override
    public DriverSession.Catalog probe(String providerId, Path cwd, String modelId, Duration timeout,
                                       ProbeObservation observation) throws InterruptedException {
        ProbeFailure phase = ProbeFailure.DISCOVERY;
        try {
            Provider provider = providers.find(providerId)
                .orElseThrow(() -> {
                    observation.failed(ProbeFailure.NOT_INSTALLED);
                    return new IllegalStateException("provider_not_installed");
                });
            if (!admissionAllowed.getAsBoolean()) {
                boolean blocked;
                try { blocked = knownAdmissionBlocked.getAsBoolean(); }
                catch (RuntimeException unavailable) { blocked = false; }
                throw new IllegalStateException(blocked ? "execution_admission_blocked" : "execution_admission_unavailable");
            }
            long deadline = System.nanoTime() + timeout.toNanos();
            String probeId = "catalog-" + UUID.randomUUID();
            phase = ProbeFailure.LAUNCH;
            var spec = provider.catalogLaunchSpec(cwd, modelId);
            remaining(deadline, observation);
            Provider.PreparedCatalogMetadata prepared = accepted -> Optional.empty();
            try {
                var candidate = provider.prepareCatalogMetadata(spec);
                if (candidate != null) prepared = candidate;
            } catch (RuntimeException unavailable) {
                // Optional metadata cannot prevent the original catalog launch.
            }
            remaining(deadline, observation);
            AgentDriver driver = null;
            boolean attempted = false;
            try {
                attempted = true;
                try { supervisor.launch(probeId, spec); }
                catch (LaunchRefusedException refused) {
                    attempted = false;
                    observation.failed(refused.reason() == LaunchRefusedException.Reason.EXECUTABLE_MISSING
                        ? ProbeFailure.NOT_INSTALLED : ProbeFailure.LAUNCH);
                    throw refused;
                }
                RuntimeIo io = supervisor.io(probeId);
                driver = provider.createDriver(io, DISCARD);
                phase = ProbeFailure.HANDSHAKE;
                await(driver.initialize(), remaining(deadline, observation), observation);
                phase = ProbeFailure.DISCOVERY;
                DriverSession.Catalog listed = await(driver.catalog(), remaining(deadline, observation), observation);
                if (listed != null) return withMetadata(listed, prepared, probeId, deadline, observation);
                DriverSession session = await(driver.openSession(new SessionRequest(
                    null, modelId, null, null, null, cwd.toString(), Map.of())), remaining(deadline, observation), observation);
                return withMetadata(session.catalog(), prepared, probeId, deadline, observation);
            } finally {
                // Windows may block close() while a pump reads the child's pipe. End the process first;
                // a driver that still cannot close has its own bound and cannot prevent the stop.
                // The protocol's own close gets a bounded chance before the process is stopped; it is a request,
                // so a refusal or a timeout is recorded and the supervisor's stop still decides the ending.
                if (driver != null)
                    dev.agentsmaster.runner.run.BoundedStage.await(driver::prepareClose, PREPARE_CLOSE_BUDGET_MS,
                        "probe prepareClose");
                boolean stopped = !attempted || stopConfirmed(probeId);
                closeBounded(driver);
                if (!stopped) {
                    observation.failed(ProbeFailure.STOP_UNCONFIRMED);
                    // The service retains its independent global probe permit for this retry.
                    var released = new AtomicBoolean();
                    throw new PendingProbeCleanup(() -> {
                        if (!stopConfirmed(probeId)) return false;
                        if (released.compareAndSet(false, true)) release(probeId);
                        return true;
                    });
                }
                if (attempted) release(probeId);
            }
        } catch (RuntimeException failure) {
            observation.failedIfUnknown(phase);
            throw failure;
        }
    }

    /** Bind optional package facts to the entry accepted for this exact catalog process. */
    private DriverSession.Catalog withMetadata(DriverSession.Catalog catalog,
                                               Provider.PreparedCatalogMetadata prepared,
                                               String probeId, long deadline,
                                               ProbeObservation observation) {
        if (catalog == null) return null;
        remaining(deadline, observation);
        Provider.CatalogMetadata metadata = null;
        try {
            var accepted = supervisor.startedEntry(probeId);
            if (accepted != null && accepted.isPresent()) {
                var verified = prepared.verify(accepted.get());
                if (verified != null) metadata = verified.orElse(null);
            }
        } catch (RuntimeException unavailable) {
            // Missing or changed identity is unknown, not a protocol failure.
        }
        // Filesystem work is finite but not interruptibly bounded; reject a late observation.
        remaining(deadline, observation);
        if (metadata == null) return catalog;
        observation.metadata(metadata);
        return new DriverSession.Catalog(catalog.source(), metadata.version(), catalog.body());
    }

    private boolean stopConfirmed(String probeId) {
        try {
            return supervisor.stop(probeId) instanceof StopOutcome.Stopped;
        } catch (RuntimeException unconfirmed) {
            return false;
        }
    }

    private void release(String probeId) {
        try { supervisor.release(probeId); }
        catch (RuntimeException ignored) { /* The process is proven gone; only bookkeeping remains. */ }
    }

    private static void closeBounded(AgentDriver driver) {
        if (driver == null) return;
        var closing = Thread.ofVirtual().name("catalog-driver-close").start(() -> {
            try { driver.close(); }
            catch (RuntimeException ignored) { /* A close failure cannot undo the process stop. */ }
        });
        try {
            closing.join(CLOSE_TIMEOUT);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /** One bounded protocol step; a timeout is a failed discovery rather than a thread waiting forever. */
    private static <T> T await(CompletionStage<T> stage, Duration timeout, ProbeObservation observation) throws InterruptedException {
        try {
            return stage.toCompletableFuture().get(Math.max(1, timeout.toMillis()), TimeUnit.MILLISECONDS);
        } catch (ExecutionException failure) {
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            if (cause instanceof TimeoutException) observation.failed(ProbeFailure.TIMEOUT);
            throw new IllegalStateException(CatalogFailures.reason(cause));
        } catch (TimeoutException timedOut) {
            observation.failed(ProbeFailure.TIMEOUT);
            throw new IllegalStateException("catalog_discovery_timed_out");
        }
    }

    private static Duration remaining(long deadline, ProbeObservation observation) {
        long left = deadline - System.nanoTime();
        if (left <= 0) {
            observation.failed(ProbeFailure.TIMEOUT);
            throw new IllegalStateException("catalog_discovery_timed_out");
        }
        return Duration.ofNanos(left);
    }

}
