package dev.agentsmaster.persistence;

import dev.agentsmaster.adapter_api.ApprovalMode;
import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.adapter_api.ExecutionPolicyMappings;
import dev.agentsmaster.adapter_api.NativeExecutionConfig;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Freezes a task's native execution configuration from the request alone (refactor card T1.7).
 *
 * <p>It replaces the enqueue-time read of a measured capability snapshot. That snapshot answered "may
 * this model be sent at all", and its answer depended on an observation having succeeded recently — which
 * meant an unreachable catalog blocked a perfectly good CLI, and a stale proof made a working model look
 * unavailable. The new rule (design §8.3) is the opposite: the user's explicit choice is frozen, and a
 * model that does not work fails at the CLI with the CLI's own reason.
 *
 * <p>What survives from the old path is the part that was about data integrity rather than capability:
 * the template must be one this server declares, the workspace must belong to the actor, and the approval
 * mode must be one of the three product tokens. An explicit model id is passed through as the native
 * model — the workbench no longer translates ids through a catalog it measured, so it also no longer
 * pretends to know a different native name.
 */
public final class FrozenExecutionResolver {

    /** The reserved request token that means "let the CLI use its own configured model". */
    public static final String NATIVE_DEFAULT = "native-default";

    /**
     * One frozen execution. {@code nativeModel} is null exactly when the request asked for the native
     * default; {@code capabilityRevision} is the frozen mapping's own version, not a measured snapshot.
     */
    public record Resolution(String templateId, String nativeModel, String capabilityRevision,
                             NativeExecutionConfig nativeConfig) {}

    private final JdbcTemplate jdbc;

    public FrozenExecutionResolver(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public Optional<Resolution> resolve(UUID actorId, UUID agentId, UUID copyId, String requestedModelId,
                                        String approvalMode) {
        RequestLimits.id(actorId); RequestLimits.id(agentId); RequestLimits.id(copyId);
        if (requestedModelId == null || requestedModelId.isBlank() || requestedModelId.length() > 200)
            return Optional.empty();
        ApprovalMode mode = ApprovalMode.fromWire(approvalMode)
            .orElseThrow(() -> new RepositoryException(ErrorCode.INVALID_REQUEST));
        String templateId = templateOf(actorId, agentId);
        requireOwnedCopy(actorId, copyId);
        boolean nativeDefault = NATIVE_DEFAULT.equals(requestedModelId);
        NativeExecutionConfig config;
        try {
            config = nativeDefault
                ? ExecutionPolicyMappings.freezeForNativeDefault(templateId, mode)
                : ExecutionPolicyMappings.freeze(templateId, mode, requestedModelId);
        } catch (IllegalArgumentException undeclaredTemplate) {
            // A template this server cannot freeze is a client error, never a 500 and never an unfrozen task.
            throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        }
        return Optional.of(new Resolution(templateId, nativeDefault ? null : requestedModelId,
            Integer.toString(config.mappingVersion()), config));
    }

    private String templateOf(UUID actorId, UUID agentId) {
        List<String> templates = jdbc.query("select template_id from agents where agent_id=? and actor_id=?",
            (rs, index) -> rs.getString(1), agentId, actorId);
        if (templates.isEmpty()) throw new RepositoryException(ErrorCode.NOT_FOUND);
        return templates.getFirst();
    }

    private void requireOwnedCopy(UUID actorId, UUID copyId) {
        Long owned = jdbc.queryForObject(
            "select count(*) from workspace_copies where workspace_copy_id=? and actor_id=?",
            Long.class, copyId, actorId);
        if (owned == null || owned != 1L) throw new RepositoryException(ErrorCode.NOT_FOUND);
    }
}
