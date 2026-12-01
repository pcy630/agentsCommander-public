package dev.agentsmaster.adapter_api;

import java.util.*;
import java.time.Instant;
import tools.jackson.databind.JsonNode;
import dev.agentsmaster.domain.TaskState;
public record NativeReply(String nativeRequestId, long runtimeEpoch, JsonNode answer) {
    public NativeReply {
        Objects.requireNonNull(nativeRequestId,"nativeRequestId");
        if(nativeRequestId.isBlank()) throw new IllegalArgumentException("nativeRequestId must not be blank");
        Objects.requireNonNull(answer,"answer");
        if(runtimeEpoch<0) throw new IllegalArgumentException("Runtime epoch must be nonnegative");
    }
}
