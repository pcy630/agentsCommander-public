package dev.agentsmaster.runtime.provider;

import dev.agentsmaster.adapter_api.driver.AgentDriver;
import dev.agentsmaster.adapter_api.driver.AgentSignalSink;
import dev.agentsmaster.runtime.RuntimeIo;
import dev.agentsmaster.runtime.process.LaunchSpec;
import dev.agentsmaster.runtime.process.LaunchEntry;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;

/**
 * One installed agent CLI, as the workbench sees it.
 *
 * <p>Three primary operations with different lifetimes: the descriptor is static, the launch spec is computed for
 * one run, and the driver lives as long as the process group. Everything a new provider needs to supply
 * is on this interface, which is why adding one does not touch the executor, the queue or the persistence
 * layer (design §8.4).
 */
public interface Provider {

    ProviderDescriptor descriptor();

    /**
     * The exact argv and environment to start this CLI.
     *
     * <p>The arguments are an array, never a shell string, and the cwd is the real project directory: a
     * path with spaces stays one argument, and the CLI sees the repository the user is actually working
     * in.
     */
    LaunchSpec launchSpec(LaunchRequest request);

    /** Reject unsupported native choices without changing or defaulting them; legacy providers accept them. */
    default void validateExecution(String approvalPolicy, String sandbox) {}

    /** A prompt-free catalog may use a provider-specific explicit configuration. */
    default LaunchSpec catalogLaunchSpec(Path cwd, String model) {
        return launchSpec(new LaunchRequest(cwd, model, null, null, Map.of()));
    }

    /**
     * Prepares an optional package declaration for this exact frozen launch spec, before launch.
     * This operation launches nothing and exposes no version. Unsupported providers stay unknown;
     * their existing protocol-reported catalog versions keep their separate behavior.
     */
    default PreparedCatalogMetadata prepareCatalogMetadata(LaunchSpec spec) {
        return acceptedEntry -> Optional.empty();
    }

    /** The caller supplies the same run's supervisor.startedEntry, never a static preflight capture. */
    @FunctionalInterface
    interface PreparedCatalogMetadata {
        Optional<CatalogMetadata> verify(LaunchEntry acceptedEntry);
    }

    /** A verified package declaration, not --version output, code authenticity or an interpreter path. */
    record CatalogMetadata(String version, Path entryPath) {
        public CatalogMetadata {
            if (version == null || version.isBlank()) throw new IllegalArgumentException("package version is required");
            if (entryPath == null || !entryPath.isAbsolute()) throw new IllegalArgumentException("absolute entry path is required");
        }
    }

    /**
     * Creates the protocol driver over pipes the supervisor already owns.
     *
     * @param io   the run's stdin/stdout/stderr, attached by {@link dev.agentsmaster.runtime.process.ProcessSupervisor}
     * @param sink where understood signals go; it must be cheap and never block the reader
     */
    AgentDriver createDriver(RuntimeIo io, AgentSignalSink sink);
}
