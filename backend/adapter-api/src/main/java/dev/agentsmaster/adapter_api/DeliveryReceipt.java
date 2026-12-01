package dev.agentsmaster.adapter_api;

import java.util.*;
import java.time.Instant;
import tools.jackson.databind.JsonNode;
import dev.agentsmaster.domain.TaskState;
public record DeliveryReceipt(String nativeRequestId, DeliveryStatus status) {
    public DeliveryReceipt {
        Objects.requireNonNull(nativeRequestId,"nativeRequestId");
        if(nativeRequestId.isBlank()) throw new IllegalArgumentException("nativeRequestId must not be blank");
        Objects.requireNonNull(status,"status");
    }
}
