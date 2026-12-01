package dev.agentsmaster.persistence;

import dev.agentsmaster.adapter_api.ErrorCode;
import java.util.UUID;

/**
 * Safe contract error; database details must never be sent to clients.
 *
 * <p>{@code runId} is optional and only set where the failure is about one run the client already knows
 * about, so the error body can name it instead of forcing the caller to guess which run the code refers
 * to. It is never inferred: a null means "this error is not about a single run".
 */
public final class RepositoryException extends RuntimeException {
    private final ErrorCode code;
    private final UUID runId;

    public RepositoryException(ErrorCode code) { this(code, null); }

    public RepositoryException(ErrorCode code, UUID runId) {
        super(code.name());
        this.code = code;
        this.runId = runId;
    }

    public ErrorCode code() { return code; }

    public UUID runId() { return runId; }
}
