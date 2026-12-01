package dev.agentsmaster.persistence;

import java.time.Instant;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import tools.jackson.databind.JsonNode;

/**
 * The per-run event log (V20 {@code event}). Revision is allocated by the writer and written in the same
 * transaction as the rows, so a committed run has a gap-free 1..N sequence and a reconnecting reader
 * cannot skip a number that was never committed (the failure mode of "allocate now, commit later").
 *
 * <p>There is no cross-run cursor here on purpose: the timeline is ordered by {@code message.ordinal},
 * so a global sequence would be a second ordering nobody reads.
 */
public final class RunEventRepository {
    /**
     * The persisted name of a text delta.
     *
     * <p>It is spelled here because the reply projection reads the event table by type, and this module
     * may not depend on the runner's {@code SignalEventTypes}. {@code SignalEventTypesTest} asserts the
     * two spellings stay equal, so a rename cannot leave the projection reading a type nobody writes.
     */
    public static final String TEXT_DELTA = "run.text.delta";

    public record StoredEvent(UUID eventId, UUID runId, long revision, String type, Instant occurredAt,
                              JsonNode payload) {}

    /**
     * One visible piece of one native assistant message.
     *
     * <p>{@code segmentId} is {@code "rev:" + firstRevision}: the revision of the first visible text this
     * stretch contributed. It is unique inside the run without depending on the provider's identifiers —
     * which may be absent, may repeat across stretches, and may even spell a value that a suffix rule would
     * collide with. {@code firstRevision} is the first <em>text</em> revision; a metadata statement never
     * occupies one, so a late phase cannot rename a segment.
     *
     * <p>{@code nativeMessageId} is the provider's own message identity, which is <em>not</em> the stored
     * {@code message.message_id} (a UUID this server invented) and is not a key: the two are never
     * interchangeable. {@code phase} is the native phase when one was declared, including a declaration that
     * arrived after the text (the completed item boundary states it). {@code firstRevision}/{@code lastRevision}
     * say which part of the run this piece covers, so a reader can tell what a stored message already contains.
     */
    public record TextSegment(String segmentId, String nativeMessageId, String phase, String text,
                              long firstRevision, long lastRevision) {}

    private static final RowMapper<StoredEvent> ROW = (rs, index) -> new StoredEvent(
        rs.getObject("event_id", UUID.class), rs.getObject("run_id", UUID.class), rs.getLong("revision"),
        rs.getString("type"), Jsonb.instant(rs.getTimestamp("occurred_at")),
        Jsonb.parse(rs.getString("payload")));

    private final JdbcTemplate jdbc;

    public RunEventRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** One batch, one transaction: the caller owns it, this method never opens its own. */
    public void appendAll(List<StoredEvent> events) {
        if (events == null || events.isEmpty()) return;
        jdbc.batchUpdate("""
            insert into event(event_id,run_id,revision,type,occurred_at,payload)
            values (?,?,?,?,?,cast(? as jsonb))""",
            events.stream().map(event -> new Object[] {
                event.eventId(), event.runId(), event.revision(), event.type(),
                java.sql.Timestamp.from(event.occurredAt()), Jsonb.text(event.payload())}).toList());
    }

    /** Everything after a committed revision, oldest first; used for replay and for SSE catch-up. */
    public List<StoredEvent> listAfter(UUID runId, long revision) {
        RequestLimits.id(runId);
        return jdbc.query("select * from event where run_id=? and revision>? order by revision", ROW, runId, revision);
    }

    /**
     * One bounded page of a run's events, oldest first.
     *
     * <p>Reading history is a query, not a subscription: the tail of a finished run used to be reachable only
     * by holding an SSE connection open, which costs one of a small per-actor budget per expanded item. A
     * page is bounded by {@code limit} and resumed by the last revision it returned, so a caller can walk a
     * long run without ever holding a stream.
     */
    public List<StoredEvent> pageAfter(UUID runId, long revision, int limit) {
        RequestLimits.id(runId);
        RequestLimits.page(limit);
        return jdbc.query("select * from event where run_id=? and revision>? order by revision limit ?",
            ROW, runId, revision, limit);
    }

    /**
     * Whether anything was committed after this revision.
     *
     * <p>This is how a caller learns that a page is the last one. A terminal event is not that answer: a
     * terminal frame can be committed while later facts (a settlement revision, a late event) still follow,
     * so "I saw the end" and "there is nothing more" are different questions.
     */
    public boolean existsAfter(UUID runId, long revision) {
        RequestLimits.id(runId);
        return Boolean.TRUE.equals(jdbc.queryForObject(
            "select exists(select 1 from event where run_id=? and revision>?)", Boolean.class, runId, revision));
    }

    /** The last committed revision, or 0 when the run has no event yet. */
    public long lastRevision(UUID runId) {
        RequestLimits.id(runId);
        Long revision = jdbc.queryForObject("select coalesce(max(revision),0) from event where run_id=?", Long.class, runId);
        return revision == null ? 0 : revision;
    }

    public long count(UUID runId) {
        RequestLimits.id(runId);
        Long total = jdbc.queryForObject("select count(*) from event where run_id=?", Long.class, runId);
        return total == null ? 0 : total;
    }

    /**
     * The run's reply: every visible text delta, folded exactly as the reader folded it while streaming.
     *
     * <p>It is the concatenation of {@link #segments(UUID)}, not a second opinion: the stored body and the
     * segments a client renders can never disagree, because both are this one fold.
     *
     * <p>Reasoning is not part of a reply. DSH publishes {@code agent_thought_chunk} as
     * {@code stream=thought}; joining every delta regardless of stream (which this method used to do) filed
     * that private reasoning into the user-visible body. Only {@code stream=stdout} text — a missing stream
     * counts as {@code stdout} — is the assistant's answer.
     */
    public String concatenatedText(UUID runId) {
        RequestLimits.id(runId);
        return segments(runId).stream().map(TextSegment::text)
            .collect(java.util.stream.Collectors.joining());
    }

    /**
     * One run's visible text, folded into contiguous segments in revision order.
     *
     * <p>Order is the point: joining the returned texts reproduces the run's visible text exactly as the
     * agent wrote it, because segments are contiguous runs and never regrouped by identity. Reasoning
     * ({@code stream=thought}) is not text; a {@code mode=metadata} update contributes no text at all and
     * only classifies the message it names.
     */
    public List<TextSegment> segments(UUID runId) {
        RequestLimits.id(runId);
        return fold(jdbc.query("select revision,payload from event where run_id=? and type=? order by revision",
            TEXT_ROW, runId, TEXT_DELTA));
    }

    /** The same fold for several runs in one query; runs with no text are absent from the map. */
    public Map<UUID, List<TextSegment>> segmentsByRun(Collection<UUID> runIds) {
        if (runIds == null || runIds.isEmpty()) return Map.of();
        var ids = runIds.stream().filter(java.util.Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) return Map.of();
        ids.forEach(RequestLimits::id);
        Map<UUID, List<TextChunk>> chunks = new java.util.LinkedHashMap<>();
        jdbc.query("select run_id,revision,payload from event where run_id = any(?) and type=? order by run_id,revision",
            rs -> {
                UUID runId = rs.getObject("run_id", UUID.class);
                chunks.computeIfAbsent(runId, ignored -> new java.util.ArrayList<>())
                    .add(new TextChunk(rs.getLong("revision"), Jsonb.parse(rs.getString("payload"))));
            }, ids.toArray(new UUID[0]), TEXT_DELTA);
        Map<UUID, List<TextSegment>> out = new java.util.LinkedHashMap<>();
        chunks.forEach((runId, list) -> {
            var folded = fold(list);
            if (!folded.isEmpty()) out.put(runId, folded);
        });
        return out;
    }

    /** One stored delta, as the fold needs it: its position in the run and its payload. */
    private record TextChunk(long revision, JsonNode payload) {}

    private static final RowMapper<TextChunk> TEXT_ROW = (rs, index) ->
        new TextChunk(rs.getLong("revision"), Jsonb.parse(rs.getString("payload")));

    /**
     * The one fold of a run's visible text: contiguous runs in revision order, with phases layered on.
     *
     * <p>Four rules, and the first one is why the body cannot be reordered:
     * <ul>
     *   <li><b>Text order is revision order, full stop.</b> A segment is one <em>contiguous</em> run of an
     *       identity: an anonymous delta, then another message's delta, then another anonymous delta is
     *       three runs, never one anonymous blob with the middle text moved to the end. Grouping by identity
     *       across the whole run would let the grouping decide the body (ABC would be saved as ACB), and the
     *       saved reply has to be what the agent sent.</li>
     *   <li>Only {@code stream=stdout} participates; reasoning is never displayed.</li>
     *   <li>{@code mode=metadata} contributes no text at all: it is a phase statement for its identity, so it
     *       can neither create a segment nor move one. Its revision still extends the last segment of that
     *       identity, so a reader's revision bound stays honest.</li>
     *   <li>The phase is resolved per identity from the last statement about it, which is what lets a phase
     *       stated at the completed boundary (or before the first delta) classify text that was already
     *       published.</li>
     * </ul>
     */
    private static List<TextSegment> fold(List<TextChunk> events) {
        var segments = new java.util.ArrayList<MutableSegment>();
        var lastByIdentity = new java.util.HashMap<String, MutableSegment>();
        var phaseByIdentity = new java.util.LinkedHashMap<String, String>();
        MutableSegment open = null;
        for (TextChunk event : events) {
            JsonNode payload = event.payload();
            if (!"stdout".equals(stream(payload))) continue;
            boolean metadata = "metadata".equals(text(payload, "mode"));
            String messageId = text(payload, "messageId");
            String phase = text(payload, "phase");
            String identity = messageId == null ? "" : messageId;
            if (phase != null) phaseByIdentity.put(identity, phase);
            if (metadata) {
                var last = lastByIdentity.get(identity);
                if (last != null) last.lastRevision = Math.max(last.lastRevision, event.revision());
                continue;
            }
            String body = payload.path("text").asString("");
            if (body.isEmpty()) continue;
            if (open == null || !open.identity.equals(identity)) {
                open = new MutableSegment(identity, messageId, event.revision());
                segments.add(open);
                lastByIdentity.put(identity, open);
            }
            open.text = open.text + body;
            open.lastRevision = event.revision();
        }
        var out = new java.util.ArrayList<TextSegment>(segments.size());
        for (MutableSegment segment : segments) {
            if (segment.text.isEmpty()) continue;
            // The key is the first text revision: unique in the run by construction, and never derived from
            // the provider's identity, whose value (absent, repeated, or literally "rev:1") cannot make it
            // collide. The identity itself stays in its own field.
            out.add(new TextSegment("rev:" + segment.firstRevision, segment.nativeMessageId,
                phaseByIdentity.get(segment.identity), segment.text, segment.firstRevision,
                segment.lastRevision));
        }
        return List.copyOf(out);
    }

    /** One contiguous run of visible text, before its phase and its stable key are resolved. */
    private static final class MutableSegment {
        private final String identity;
        private final String nativeMessageId;
        private final long firstRevision;
        private long lastRevision;
        private String text = "";

        private MutableSegment(String identity, String nativeMessageId, long firstRevision) {
            this.identity = identity;
            this.nativeMessageId = nativeMessageId;
            this.firstRevision = firstRevision;
            this.lastRevision = firstRevision;
        }
    }

    private static String text(JsonNode payload, String field) {
        JsonNode value = payload.get(field);
        return value != null && value.isString() && !value.asString().isEmpty() ? value.asString() : null;
    }

    /** An absent stream means stdout: every delta written before the field existed was answer text. */
    private static String stream(JsonNode payload) {
        String value = text(payload, "stream");
        return value == null ? "stdout" : value;
    }

    /**
     * Which of these event ids are already stored. A retry of the same batch is recognised by event id,
     * never by revision: revisions are allocated per write, so two writes of one frame would otherwise
     * both look new.
     */
    public Set<UUID> existing(Collection<UUID> eventIds) {
        if (eventIds == null || eventIds.isEmpty()) return Set.of();
        var ids = List.copyOf(eventIds);
        String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
        return new HashSet<>(jdbc.queryForList(
            "select event_id from event where event_id in (" + placeholders + ")", UUID.class, ids.toArray()));
    }
}
