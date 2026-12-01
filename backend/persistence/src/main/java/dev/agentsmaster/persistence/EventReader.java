package dev.agentsmaster.persistence;

import java.util.List;
public interface EventReader { List<StoredEvent> readAfter(long cursor, int limit, EventScope scope); }
