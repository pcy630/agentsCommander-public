package dev.agentsmaster.web.api;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.RepositoryException;
import dev.agentsmaster.persistence.RunEventRepository;
import dev.agentsmaster.persistence.TaskRunRepository;
import dev.agentsmaster.web.ContractErrorAdvice;
import dev.agentsmaster.web.TrustedActor;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.JsonNode;

/**
 * The conversation's single read: one snapshot, then a cursor tail (design §12, card T2.1).
 *
 * <p>The snapshot is the authoritative projection — conversation, project, recent runs, the timeline the
 * user reads, and the questions waiting for an answer — so the page needs no second round trip to know
 * what state it is in.
 *
 * <p>The tail is per run, not per conversation, because the schema orders events by
 * {@code (run_id, revision)} and defines no conversation-wide sequence. A cursor is therefore
 * {@code runId + revision}: a client resumes exactly the run it was watching, and a run that starts while
 * it is connected is picked up from the snapshot's {@code cursors}, not from a guessed global number.
 */
@RestController
public final class ConversationEventController implements AutoCloseable {

    /** One stored event as the wire carries it; {@code revision} is also the SSE id. */
    public record EventFrame(UUID eventId, UUID runId, long revision, String type, Instant occurredAt,
                             JsonNode payload) {}

    private static final int MAX_CONNECTIONS = 32;
    private static final int MAX_CONNECTIONS_PER_ACTOR = 4;
    private static final long POLL_MILLIS = 250;
    // Servlet disconnect detection can require a write. Check idle streams promptly so
    // closing one conversation returns its slot even when that run produces no more events.
    private static final long HEARTBEAT_NANOS = TimeUnit.SECONDS.toNanos(1);
    private static final long STREAM_TIMEOUT_MILLIS = 300_000;

    private final ConversationRepository conversations;
    private final ProjectRepository projects;
    private final TaskRunRepository runs;
    private final ConversationSnapshotReader snapshots;
    private final RunEventRepository events;

    private final ScheduledExecutorService pollers = newPollers();
    private final Set<StreamLease> streams = new HashSet<>();
    private final Map<UUID, Integer> perActor = new HashMap<>();
    private boolean closed;

    public ConversationEventController(ConversationRepository conversations, ProjectRepository projects,
                                       TaskRunRepository runs, ConversationSnapshotReader snapshots,
                                       RunEventRepository events) {
        this.conversations = conversations;
        this.projects = projects;
        this.runs = runs;
        this.snapshots = snapshots;
        this.events = events;
    }

    /**
     * Everything the conversation page renders, in one consistent read.
     *
     * <p>{@code messages} is returned oldest-first so the client can append without re-sorting, and
     * {@code runs} newest-first because the interesting run is the latest one. The read itself, and the
     * rule that keeps an active run in the page past the recent-20 window, live in
     * {@link ConversationSnapshotReader}.
     */
    @GetMapping(value = "/api/conversations/{conversationId}/events", produces = MediaType.APPLICATION_JSON_VALUE)
    public ApiView.ConversationSnapshot snapshot(@PathVariable("conversationId") UUID conversationId,
                                                 @RequestParam(value = "limit", defaultValue = "50") int limit) {
        return snapshots.read(conversationId, limit);
    }

    /**
     * One page of one run's events, as JSON.
     *
     * <p>This is the history read. The SSE endpoint above is for a run that is still producing output: it
     * holds a connection (and one of a small per-actor budget) for as long as the client keeps it open, and a
     * finished run's stream keeps polling forever. Expanding a historical run must not cost that, so it is a
     * bounded page with a cursor instead.
     *
     * <p>The run is read by id, not through the snapshot's recent page: a conversation with more than twenty
     * runs still has to be able to explain its older ones, and {@code run} in the answer is what its history
     * entry renders.
     *
     * <p>{@code complete} is not "the last frame was a terminal": it is "nothing is committed after this
     * page and the run has ended", which is the only statement that stays true if a later fact is ever
     * written.
     */
    @GetMapping(value = "/api/conversations/{conversationId}/runs/{runId}/events",
                produces = MediaType.APPLICATION_JSON_VALUE)
    public ApiView.RunEventPage runEvents(@PathVariable("conversationId") UUID conversationId,
                                          @PathVariable("runId") UUID runId,
                                          @RequestParam(value = "after", defaultValue = "0") long after,
                                          @RequestParam(value = "limit", defaultValue = "100") int limit) {
        dev.agentsmaster.persistence.RequestLimits.page(limit);
        if (after < 0) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        conversations.find(conversationId).orElseThrow(() -> new RepositoryException(ErrorCode.NOT_FOUND));
        var run = runs.find(runId).orElseThrow(() -> new RepositoryException(ErrorCode.NOT_FOUND));
        if (!run.conversationId().equals(conversationId))
            throw new RepositoryException(ErrorCode.NOT_FOUND);
        var page = events.pageAfter(runId, after, limit);
        long nextAfter = page.isEmpty() ? after : page.getLast().revision();
        boolean hasMore = events.existsAfter(runId, nextAfter);
        boolean complete = !hasMore && "ENDED".equals(run.state());
        return new ApiView.RunEventPage(conversationId, runId, ApiView.RunView.of(run), after, nextAfter,
            hasMore, complete, page.stream()
                .map(event -> new ApiView.RunEventFrame(event.eventId(), event.runId(), event.revision(),
                    event.type(), event.occurredAt(), event.payload()))
                .toList());
    }

    @ExceptionHandler(RepositoryException.class)
    public ResponseEntity<?> streamContractError(RepositoryException error) {
        // An SSE request only accepts text/event-stream. If validation fails before an emitter exists,
        // still return the standard JSON error body with an explicit type instead of letting the global
        // JSON advice produce an unacceptable representation and a second 500.
        var response = ContractErrorAdvice.responseFor(error);
        return ResponseEntity.status(response.getStatusCode())
            .contentType(MediaType.APPLICATION_JSON)
            .headers(response.getHeaders())
            .body(response.getBody());
    }

    /**
     * Tails one run's events. {@code after} (or {@code Last-Event-ID}) is the last revision the client
     * already has; every event above it is sent once, then the stream keeps polling that same run.
     */
    @GetMapping(value = "/api/conversations/{conversationId}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(HttpServletRequest request, @PathVariable("conversationId") UUID conversationId,
                             @RequestParam("runId") UUID runId,
                             @RequestParam(value = "after", defaultValue = "0") long after) {
        UUID actor = TrustedActor.actor(request);
        var session = TrustedActor.streamSession(request);
        conversations.find(conversationId).orElseThrow(() -> new RepositoryException(ErrorCode.NOT_FOUND));
        var run = runs.find(runId).orElseThrow(() -> new RepositoryException(ErrorCode.NOT_FOUND));
        if (!run.conversationId().equals(conversationId))
            throw new RepositoryException(ErrorCode.NOT_FOUND);
        if (after < 0) throw new RepositoryException(ErrorCode.INVALID_REQUEST);

        long cursor = Math.max(after, lastEventId(request, after));
        var emitter = new SseEmitter(STREAM_TIMEOUT_MILLIS);
        var lease = acquire(actor, emitter);
        emitter.onCompletion(lease::release);
        emitter.onTimeout(lease::release);
        emitter.onError(failure -> lease.release());
        var lastSent = new AtomicLong(cursor);

        // Replay before scheduling: the frames already stored are the answer to "where was I", and a
        // client that reconnects gets them without waiting one poll interval.
        try {
            for (var event : events.listAfter(runId, cursor)) {
                emitter.send(frame(event));
                lastSent.set(event.revision());
            }
            var lastContact = new AtomicLong(System.nanoTime());
            lease.attach(pollers.scheduleWithFixedDelay(() -> {
                if (lease.released.get()) return;
                if (!session.isValid()) {
                    if (lease.release()) emitter.complete();
                    return;
                }
                try {
                    boolean wrote = false;
                    for (var event : events.listAfter(runId, lastSent.get())) {
                        emitter.send(frame(event));
                        lastSent.set(event.revision());
                        wrote = true;
                    }
                    long now = System.nanoTime();
                    if (wrote || now - lastContact.get() >= HEARTBEAT_NANOS) {
                        if (!wrote) emitter.send(SseEmitter.event().comment("heartbeat"));
                        lastContact.set(now);
                    }
                } catch (Exception failure) {
                    lease.failed(failure);
                }
            }, 0, POLL_MILLIS, TimeUnit.MILLISECONDS));
        } catch (Exception failure) {
            lease.failed(failure);
        }
        return emitter;
    }

    private static SseEmitter.SseEventBuilder frame(RunEventRepository.StoredEvent event) {
        return SseEmitter.event()
            .id(Long.toString(event.revision()))
            .name(event.type())
            .data(new EventFrame(event.eventId(), event.runId(), event.revision(), event.type(),
                event.occurredAt(), event.payload()), MediaType.APPLICATION_JSON);
    }

    /** {@code Last-Event-ID} is an alias for the cursor; the larger of the two wins on reconnect. */
    private static long lastEventId(HttpServletRequest request, long fallback) {
        String header = request.getHeader("Last-Event-ID");
        if (header == null || header.isBlank()) return fallback;
        try { return Math.max(fallback, Long.parseLong(header.trim())); }
        catch (NumberFormatException malformed) { return fallback; }
    }

    private synchronized StreamLease acquire(UUID actor, SseEmitter emitter) {
        if (closed) throw new RepositoryException(ErrorCode.RUNTIME_UNAVAILABLE);
        int actorCount = perActor.getOrDefault(actor, 0);
        if (streams.size() >= MAX_CONNECTIONS || actorCount >= MAX_CONNECTIONS_PER_ACTOR) {
            throw new RepositoryException(ErrorCode.RATE_LIMITED);
        }
        var lease = new StreamLease(actor, emitter);
        streams.add(lease);
        perActor.put(actor, actorCount + 1);
        return lease;
    }

    private synchronized void remove(StreamLease lease) {
        streams.remove(lease);
        perActor.computeIfPresent(lease.actor, (actor, count) -> count == 1 ? null : count - 1);
    }

    synchronized int activeConnections() { return streams.size(); }

    @Override
    public void close() {
        List<StreamLease> active;
        synchronized (this) {
            closed = true;
            active = List.copyOf(streams);
        }
        pollers.shutdownNow();
        for (var lease : active) {
            if (lease.release()) lease.emitter.complete();
        }
    }

    private final class StreamLease {
        private final UUID actor;
        private final SseEmitter emitter;
        private final AtomicBoolean released = new AtomicBoolean();
        private final AtomicReference<ScheduledFuture<?>> poll = new AtomicReference<>();

        private StreamLease(UUID actor, SseEmitter emitter) {
            this.actor = actor;
            this.emitter = emitter;
        }

        private void attach(ScheduledFuture<?> task) {
            poll.set(task);
            if (released.get()) task.cancel(false);
        }

        private boolean release() {
            if (!released.compareAndSet(false, true)) return false;
            var task = poll.get();
            if (task != null) task.cancel(false);
            remove(this);
            return true;
        }

        private void failed(Exception failure) {
            // An I/O failure is dispatched by the Servlet container after send fails.
            if (release() && !(failure instanceof IOException)) emitter.completeWithError(failure);
        }
    }

    private static ScheduledExecutorService newPollers() {
        var executor = new ScheduledThreadPoolExecutor(2, runnable -> {
            var thread = new Thread(runnable, "conversation-events");
            thread.setDaemon(true);
            return thread;
        });
        executor.setRemoveOnCancelPolicy(true);
        return executor;
    }
}
