package dev.agentsmaster.persistence;

public interface EventWriter {
    /** Join caller transaction; lock business rows before the common event_clock lock. */
    StoredEvent append(EventDraft event);
}
