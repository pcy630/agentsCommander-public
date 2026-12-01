package dev.agentsmaster.runtime.process;

/**
 * What one look at a run's process group proved. Both supervisors, and therefore the startup sweep, answer
 * with this same vocabulary: a stop fact is released only by {@link #ABSENT} or {@link #EMPTY}, never by a
 * query that failed.
 *
 * <p>The four states are deliberately distinct. {@code ABSENT} and {@code EMPTY} both confirm that nothing
 * runs, but only the first one also proves the container is gone; keeping them apart is what lets a
 * supervisor say "the unit is not there at all" without pretending it checked a cgroup that no longer
 * exists, and what keeps "inactive but still populated" out of the confirmed column.
 */
enum GroupState {

    /** Neither the unit/root nor its group exists: nothing can be running under it. */
    ABSENT,

    /** The group exists and its recursive membership is empty. */
    EMPTY,

    /** At least one process (the root itself, or any descendant) is still running. */
    LIVE,

    /** The group could not be read: a failed query, an unreadable directory, an enumeration too large to trust. */
    UNKNOWN;

    /** Whether this state is enough to release a run's slot. Doubt is never a verdict. */
    boolean confirmedGone() {
        return this == ABSENT || this == EMPTY;
    }
}
