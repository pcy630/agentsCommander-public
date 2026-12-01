package dev.agentsmaster.adapter_api;

import java.util.*;
import java.time.Instant;
import tools.jackson.databind.JsonNode;
import dev.agentsmaster.domain.TaskState;
public record LaunchContext(UUID agentId, UUID workspaceCopyId, UUID stateNamespaceId, UUID runtimeId, long epoch, String templateId) {
    public LaunchContext {
        Objects.requireNonNull(agentId,"agentId");
        Objects.requireNonNull(workspaceCopyId,"workspaceCopyId");
        Objects.requireNonNull(stateNamespaceId,"stateNamespaceId");
        Objects.requireNonNull(runtimeId,"runtimeId");
        Objects.requireNonNull(templateId,"templateId");
        if(templateId.isBlank()) throw new IllegalArgumentException("templateId must not be blank");
        if(epoch<0) throw new IllegalArgumentException("Epoch must be nonnegative");
    }
}
