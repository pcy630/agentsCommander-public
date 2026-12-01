package dev.agentsmaster.runner;

import dev.agentsmaster.adapter_api.AgentEventSink;
import java.util.concurrent.CompletionStage;

/** Original bounded sink certifies EOF, FIFO processing and durable spool settlement. */
public interface OutputSettlement extends AgentEventSink {
    CompletionStage<Boolean> settled();
}
