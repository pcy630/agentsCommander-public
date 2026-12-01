package dev.agentsmaster.runner.queue;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * In-memory {@link RunQueue} with the same semantics as {@code JdbcRunQueue}: a project's list is kept
 * sorted by admission sequence, a claim removes the run from the queue, and the claim stays occupying
 * until the test reports that both durable facts exist through {@link #complete(UUID)}.
 *
 * <p>It exists so the ordering rules can be asserted without a database. It is not a second production
 * queue: nothing outside tests constructs it.
 */
final class FakeRunQueue implements RunQueue {

    private final Map<UUID, List<QueueEntry>> queued = new LinkedHashMap<>();
    private final Map<UUID, UUID> occupying = new HashMap<>();
    private final AtomicInteger refuseClaimsFor = new AtomicInteger();

    synchronized void enqueue(QueueEntry entry) {
        var list = queued.computeIfAbsent(entry.projectId(), ignored -> new ArrayList<>());
        list.add(entry);
        list.sort(Comparator.comparingLong(QueueEntry::admissionSeq));
    }

    /**
     * Makes the next {@code count} claims lose the race to another executor. A lost claim is a run that
     * really started elsewhere, so this fake records it as occupying; only {@link #complete(UUID)} frees
     * that slot, exactly like the real ENDED + stopped_at pair.
     */
    void refuseClaims(int count) {
        refuseClaimsFor.set(count);
    }

    synchronized int depth(UUID projectId) {
        var list = queued.get(projectId);
        return list == null ? 0 : list.size();
    }

    /** Models the committed ENDED + stopped_at pair that finally frees a claimed run's capacity. */
    synchronized void complete(UUID runId) {
        occupying.remove(runId);
    }

    synchronized boolean isOccupying(UUID runId) {
        return occupying.containsKey(runId);
    }

    synchronized int occupyingCount() {
        return occupying.size();
    }

    @Override
    public synchronized List<UUID> projectsWithQueuedRuns() {
        return queued.entrySet().stream()
            .filter(entry -> !entry.getValue().isEmpty())
            .sorted(Comparator.comparingLong(entry -> entry.getValue().getFirst().admissionSeq()))
            .map(Map.Entry::getKey)
            .toList();
    }

    @Override
    public synchronized Optional<QueueEntry> claimNext(UUID projectId, int maxConcurrentRuns) {
        if (maxConcurrentRuns < 1) throw new IllegalArgumentException("maxConcurrentRuns must be at least 1");
        var list = queued.get(projectId);
        if (list == null || list.isEmpty()) return Optional.empty();
        if (occupying.size() >= maxConcurrentRuns) return Optional.empty();

        var head = list.stream()
            .filter(entry -> !occupying.containsValue(entry.conversationId()))
            .findFirst();
        if (head.isEmpty()) return Optional.empty();
        var eligible = head.orElseThrow();
        list.remove(eligible);
        // A refused claim models the other executor winning: the run leaves this queue and starts
        // occupying capacity in the other executor, so this fake must record it as occupying too.
        boolean refused = refuseClaimsFor.getAndUpdate(remaining -> remaining > 0 ? remaining - 1 : 0) > 0;
        occupying.put(eligible.runId(), eligible.conversationId());
        return refused ? Optional.empty() : Optional.of(eligible);
    }
}
