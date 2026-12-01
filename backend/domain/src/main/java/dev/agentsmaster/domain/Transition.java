package dev.agentsmaster.domain;

public record Transition(TaskState nextState, boolean retainLease, String eventType) {}
