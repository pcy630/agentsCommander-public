package dev.agentsmaster.adapter_api.driver;

import java.util.List;
import java.util.Optional;

/**
 * What one CLI said about itself during the handshake.
 *
 * <p>Every field is an observation, never a promise: {@code models} is empty when the protocol does not
 * enumerate them, and {@code cliVersion} is the version string the process actually reported. Nothing
 * here is persisted as a capability claim; a caller that needs "can this model be used" must start a turn
 * and read the answer.
 */
public record DriverHandshake(String providerId, String protocolVersion, String cliVersion,
                              List<String> models, String defaultModel) {

    public DriverHandshake {
        if (providerId == null || providerId.isBlank()) throw new IllegalArgumentException("providerId is required");
        models = models == null ? List.of() : List.copyOf(models);
    }

    /** Whether the handshake named any model at all. */
    public boolean enumeratesModels() { return !models.isEmpty(); }

    /** The default model only when the handshake both named one and listed it. */
    public Optional<String> resolvedDefaultModel() {
        return defaultModel != null && models.contains(defaultModel) ? Optional.of(defaultModel) : Optional.empty();
    }

    @Override public String toString() {
        return "DriverHandshake[" + providerId + " v" + cliVersion + ", models=" + models.size() + "]";
    }
}
