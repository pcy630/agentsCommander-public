package dev.agentsmaster.web.git;

import java.time.Instant;
import java.util.List;

/**
 * A snapshot of the work tree at one moment, together with the two facts that make it interpretable:
 * which commit it was taken against, and whether it is complete.
 *
 * <p>{@link #truncated()} is part of the snapshot instead of being signalled out of band because an
 * incomplete listing must never be mistaken for a clean tree — that is the difference between "nothing
 * changed" and "we stopped looking". {@link #clean()} is the single place that knows this.
 *
 * @param head       the full commit id {@code HEAD} resolves to; {@code null} in a repository without commits
 * @param revision   how many commits {@code HEAD} has, {@code 0} when there are none or when it is unreadable
 * @param observedAt when the snapshot was taken, from the injected clock
 * @param truncated  whether the listing stopped early (byte or entry cap); such a snapshot is never clean
 * @param changes    the entries, in git's own order
 */
public record GitStatus(String head, long revision, Instant observedAt, boolean truncated, List<GitChange> changes) {

    public GitStatus {
        if (observedAt == null) throw new IllegalArgumentException("observedAt");
        changes = List.copyOf(changes);
    }

    /**
     * True only when the listing finished <em>and</em> held nothing. A truncated snapshot may have dropped
     * the very change the caller is looking for, so it cannot claim cleanliness.
     */
    public boolean clean() {
        return !truncated && changes.isEmpty();
    }
}
