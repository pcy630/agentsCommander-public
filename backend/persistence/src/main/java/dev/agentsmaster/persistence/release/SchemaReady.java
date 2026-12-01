package dev.agentsmaster.persistence.release;

/** Marker bean proving the schema gate completed; every scheduler/business bean depends on it. */
public record SchemaReady(int expectedVersion) {}
