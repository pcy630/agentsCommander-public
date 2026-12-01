package dev.agentsmaster.adapter_api;

import java.util.UUID;

/** Explicit acknowledgment never constitutes native stop or delivery evidence. */
public record RecoveryRequest(UUID runtimeId,long runtimeEpoch,boolean acknowledgeOutputLoss) {}
