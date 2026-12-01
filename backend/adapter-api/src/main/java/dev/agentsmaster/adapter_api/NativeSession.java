package dev.agentsmaster.adapter_api;

import java.util.*;
import java.time.Instant;
import tools.jackson.databind.JsonNode;
import dev.agentsmaster.domain.TaskState;
public record NativeSession(String nativeSessionId, EffectiveExecution effective) {
    /** Compatibility form: an adapter that reports no observable execution values. */
    public NativeSession(String nativeSessionId) { this(nativeSessionId, null); }
}
