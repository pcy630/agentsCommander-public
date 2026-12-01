package dev.agentsmaster.adapter_api;

@FunctionalInterface
public interface AgentEventSink {
    /** Accept a bounded event without database or network waits on the stdout reader. */
    void accept(RawAgentEvent event);
}
