package dev.agentsmaster.runner.realcli;

import static org.junit.jupiter.api.Assertions.*;

import dev.agentsmaster.adapter_codebuddy.AcpProfile;
import dev.agentsmaster.adapter_codebuddy.AcpProvider;
import dev.agentsmaster.adapter_codex.CodexProfile;
import dev.agentsmaster.adapter_codex.CodexProvider;
import dev.agentsmaster.runner.catalog.ProcessCatalogProbe;
import dev.agentsmaster.runtime.RuntimeIo;
import dev.agentsmaster.runtime.process.*;
import dev.agentsmaster.runtime.provider.ProviderRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

/**
 * Real installed binaries, shared CWD and shared account HOME. Both processes must coexist and complete
 * their own prompt-free protocol handshake. Full user turns/session routing are separately proved by
 * RunDispatcherIT; this opt-in test never sends a prompt or claims a completed model answer.
 */
@EnabledIfEnvironmentVariable(named = "AM_REAL_CLI_ACCEPTANCE", matches = "1")
class RealCliSharedDirectoryConcurrencyIT {
    @TempDir Path directory;

    @Test @Timeout(value = 3, unit = TimeUnit.MINUTES)
    void twoCodexProcessesCanHandshakeInTheSameWorkingDirectoryAndHome() throws Exception { observe("codex"); }

    @Test @Timeout(value = 3, unit = TimeUnit.MINUTES)
    void twoCodebuddyProcessesCanHandshakeInTheSameWorkingDirectoryAndHome() throws Exception { observe("codebuddy"); }

    void observe(String provider) throws Exception {
        System.setProperty(CodexProfile.EXECUTABLE_PROPERTY,
            System.getenv().getOrDefault("AGENTSMASTER_CODEX_EXECUTABLE", "codex"));
        System.setProperty(AcpProfile.EXECUTABLE_KEY,
            System.getenv().getOrDefault("AGENTSMASTER_CODEBUDDY_EXECUTABLE", "codebuddy"));
        var supervisor = new OverlappingSupervisor();
        var registry = new ProviderRegistry(List.of(new CodexProvider(), new AcpProvider()));
        var workers = Executors.newFixedThreadPool(2);
        try {
            var first = workers.submit(() -> new ProcessCatalogProbe(registry, supervisor)
                .probe(provider, directory, null, Duration.ofSeconds(90)));
            var second = workers.submit(() -> new ProcessCatalogProbe(registry, supervisor)
                .probe(provider, directory, null, Duration.ofSeconds(90)));
            var firstCatalog = first.get(100, TimeUnit.SECONDS);
            var secondCatalog = second.get(100, TimeUnit.SECONDS);
            assertNotNull(firstCatalog); assertNotNull(secondCatalog);
            assertFalse(firstCatalog.body().path("models").isEmpty());
            assertFalse(secondCatalog.body().path("models").isEmpty());
            assertTrue(supervisor.overlapped.get(), "both real OS processes must be alive at the same time");
            assertEquals(2, supervisor.handles.size());
            for (var handle : supervisor.handles.values())
                assertFalse(ProcessHandle.of(handle.pid()).map(ProcessHandle::isAlive).orElse(false));
            Path evidence = Path.of(System.getenv().getOrDefault("AM_REAL_CLI_EVIDENCE_DIR", "target/realcli-evidence"));
            Files.createDirectories(evidence);
            var json = JsonMapper.builder().build();
            Files.writeString(evidence.resolve("shared-directory-" + provider + ".json"), json.writeValueAsString(
                java.util.Map.of("provider", provider, "sameDirectory", true, "sharedHome", true,
                    "realProcessOverlap", supervisor.overlapped.get(), "promptSent", false,
                    "processIds", supervisor.handles.values().stream().map(RunHandle::pid).toList(),
                    "versions", List.of(String.valueOf(firstCatalog.cliVersion()), String.valueOf(secondCatalog.cliVersion())))));
        } finally {
            workers.shutdownNow();
            // Cleanup also covers a launch/handshake/assertion failure.
            supervisor.handles.keySet().forEach(id -> { supervisor.stop(id); supervisor.release(id); });
            assertTrue(workers.awaitTermination(15, TimeUnit.SECONDS));
        }
    }

    private static final class OverlappingSupervisor implements ProcessSupervisor {
        final LocalProcessSupervisor delegate = new LocalProcessSupervisor();
        final ConcurrentHashMap<String, RunHandle> handles = new ConcurrentHashMap<>();
        final CountDownLatch launched = new CountDownLatch(2);
        final CountDownLatch checked = new CountDownLatch(2);
        final AtomicBoolean overlapped = new AtomicBoolean();

        @Override public RunHandle launch(String id, LaunchSpec spec) {
            var handle = delegate.launch(id, spec);
            handles.put(id, handle); launched.countDown();
            try {
                if (!launched.await(15, TimeUnit.SECONDS)) throw new IllegalStateException("second native launch did not arrive");
                if (handles.values().stream().allMatch(value -> ProcessHandle.of(value.pid()).map(ProcessHandle::isAlive).orElse(false)))
                    overlapped.set(true);
                checked.countDown();
                if (!checked.await(15, TimeUnit.SECONDS)) throw new IllegalStateException("native overlap could not be checked");
                return handle;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt(); throw new IllegalStateException(interrupted);
            }
        }
        @Override public StopOutcome stop(String id) { return delegate.stop(id); }
        @Override public EndFacts endFacts(String id) { return delegate.endFacts(id); }
        @Override public RuntimeIo io(String id) { return delegate.io(id); }
        @Override public Optional<Boolean> present(String id) { return delegate.present(id); }
        @Override public void release(String id) { delegate.release(id); }
    }
}
