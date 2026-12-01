package dev.agentsmaster.web.workflow;

import dev.agentsmaster.persistence.workflow.WorkflowReadRepository;
import dev.agentsmaster.persistence.workflow.WorkflowReadRepository.*;
import dev.agentsmaster.persistence.workflow.representation.ExpectedWorkflowScope;
import dev.agentsmaster.persistence.workflow.representation.FrozenWorkflowRepresentationDecoder;
import dev.agentsmaster.persistence.workflow.representation.ProfileDecodeResult;
import dev.agentsmaster.persistence.workflow.representation.RawEventStorageRow;
import dev.agentsmaster.persistence.workflow.representation.RawProfileStorageRow;
import dev.agentsmaster.persistence.workflow.representation.WorkflowRepresentationDecoder;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * BE-110 fixed-contract read projection. It materializes one repeatable-read fact set per snapshot and
 * serves all pages from that immutable set. It never writes or guesses command outcomes/permissions.
 */
public final class WorkflowReadService {
    static final int MAX_PAGE_ITEMS = 100;
    static final int MAX_PAGE_BYTES = 262_144;
    static final int MAX_CACHED_SNAPSHOTS = 32;
    static final int MAX_SNAPSHOT_ITEMS = 50_000;
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final WorkflowRepresentationDecoder DECODER = new FrozenWorkflowRepresentationDecoder();
    private static final String SNAPSHOT_KIND = "s";
    private static final String EVENT_KIND = "e";

    private final WorkflowReadRepository repository;
    private final WorkflowCommandConfiguration.Policy policy;
    private final Clock clock;
    private final String configuredHostId;
    private final long cursorTtlSeconds;
    private final ConcurrentHashMap<UUID, CachedSnapshot> snapshots = new ConcurrentHashMap<>();

    private record SnapshotView(UUID hostId, UUID projectId, UUID workflowId, UUID snapshotId, long appliedWorkflowSeq,
                                List<String> coverage, List<WorkflowDtos.SnapshotEntity> items, Instant expiresAt) { }
    private record CachedSnapshot(SnapshotView view) { }

    public WorkflowReadService(WorkflowReadRepository repository, WorkflowCommandConfiguration.Policy policy,
                               Clock clock, String configuredHostId, long cursorTtlSeconds) {
        this.repository = Objects.requireNonNull(repository);
        this.policy = Objects.requireNonNull(policy);
        this.clock = Objects.requireNonNull(clock);
        this.configuredHostId = configuredHostId;
        if (cursorTtlSeconds < 1 || cursorTtlSeconds > 3600)
            throw new IllegalArgumentException("cursor ttl must be between 1 and 3600 seconds");
        this.cursorTtlSeconds = cursorTtlSeconds;
    }

    public WorkflowDtos.SnapshotPage snapshot(UUID actor, UUID projectId, UUID workflowId, String cursor, int limit) {
        Objects.requireNonNull(actor);
        validateLimit(limit);
        Instant now = clock.instant();
        SnapshotView view;
        int offset;
        if (cursor != null) {
            Cursor parsed = decodeCursor(cursor, SNAPSHOT_KIND);
            if (!parsed.expiresAt().isAfter(now)) throw new CursorExpired();
            CachedSnapshot cached = snapshots.get(parsed.id());
            if (cached == null || !cached.view().expiresAt().isAfter(now)) {
                snapshots.remove(parsed.id());
                throw new CursorExpired();
            }
            view = cached.view();
            if (!view.projectId().equals(projectId) || !view.workflowId().equals(workflowId)) throw new NotFound();
            if (repository.hasGapsAfter(projectId, workflowId, view.appliedWorkflowSeq()))
                throw new ProjectionGap("projection gap after snapshot watermark; re-fetch snapshot");
            offset = parsed.offset();
            if (offset < 0 || offset > view.items().size()) throw new InvalidRequest("invalid cursor offset");
        } else {
            view = materialize(actor, projectId, workflowId, now);
            offset = 0;
        }
        return snapshotPage(view, offset, limit, now);
    }

    public WorkflowDtos.EventPage events(UUID actor, UUID projectId, UUID workflowId, String afterSeq,
                                         String cursor, int limit) {
        Objects.requireNonNull(actor);
        validateLimit(limit);
        Instant now = clock.instant();
        long after;
        UUID requestedHost = null;
        if (cursor != null) {
            Cursor parsed = decodeCursor(cursor, EVENT_KIND);
            if (!parsed.expiresAt().isAfter(now)) throw new CursorExpired();
            if (!parsed.projectId().equals(projectId) || !parsed.workflowId().equals(workflowId))
                throw new NotFound();
            after = parseSeq(parsed.afterSeq());
            requestedHost = parsed.hostId();
        } else {
            after = parseSeq(afterSeq);
        }
        EventBatch batch = repository.readEvents(projectId, workflowId, after, limit);
        if (requestedHost != null && !requestedHost.equals(batch.hostId())) throw new NotFound();
        if (!batch.gaps().isEmpty()) {
            GapRow first = batch.gaps().getFirst();
            throw new ProjectionGap("projection gap at sequence " + first.workflowSeq()
                + " for " + first.entityKind() + "; re-fetch snapshot");
        }
        List<RawEventStorageRow> rows = batch.events();
        boolean more = rows.size() > limit;
        List<RawEventStorageRow> selected = more ? rows.subList(0, limit) : rows;
        List<WorkflowDtos.WorkflowEvent> events = new ArrayList<>();
        ExpectedWorkflowScope scope = new ExpectedWorkflowScope(batch.hostId(), projectId, workflowId);
        long expectedSequence = after + 1;
        for (RawEventStorageRow row : selected) {
            if (row.workflowSeq() != expectedSequence)
                throw new StorageFailure("workflow event sequence is missing, duplicated, or out of order");
            expectedSequence++;
            WorkflowDtos.WorkflowEvent decoded = WorkflowEventDecoder.decode(row, scope);
            if (!Set.of("BINDING", "PROFILE", "DELIVERY").contains(decoded.entity().kind()) && !batch.trustedProjectionEvents().contains(row.eventId()))
                throw new StorageFailure("workflow event kind requires trusted authority: " + decoded.entity().kind());
            events.add(decoded);
        }
        if (selected.isEmpty() && after < batch.highWater())
            throw new StorageFailure("workflow event sequence is missing before the watermark");
        if (!more && !selected.isEmpty() && expectedSequence - 1 < batch.highWater())
            throw new StorageFailure("workflow event sequence is missing before the watermark");
        return eventPage(batch.hostId(), projectId, workflowId, after, events, more, now);
    }

    public WorkflowDtos.Readiness readiness() {
        UUID hostId;
        try {
            hostId = UUID.fromString(configuredHostId);
        } catch (RuntimeException invalid) {
            throw new NotFound();
        }
        boolean featureEnabled = policy.featureEnabled();
        var qualification = policy.qualification();
        List<WorkflowDtos.Capability> capabilities = List.of(
            new WorkflowDtos.Capability("WORKFLOW_READ_SNAPSHOT", true, WorkflowDtos.Qualification.UNVERIFIED,
                false, List.of("PRODUCER_E2_ONLY", "INDEPENDENT_QA_NOT_RUN"), List.of()),
            new WorkflowDtos.Capability("WORKFLOW_READ_EVENTS", true, WorkflowDtos.Qualification.UNVERIFIED,
                false, List.of("PRODUCER_E2_ONLY", "INDEPENDENT_QA_NOT_RUN"), List.of()),
            new WorkflowDtos.Capability("WORKFLOW_COMMAND_WRITE", featureEnabled,
                WorkflowDtos.Qualification.valueOf(qualification.status().name()),
                featureEnabled && qualification.qualified(),
                qualification.reasons(), qualification.evidenceRefs())
        );
        return new WorkflowDtos.Readiness(hostId, 1, List.of(1), "M1", capabilities, clock.instant());
    }

    private SnapshotView materialize(UUID actor, UUID projectId, UUID workflowId, Instant now) {
        SnapshotData data = repository.readSnapshot(projectId, workflowId);
        WorkflowRow workflow = data.workflow();
        ExpectedWorkflowScope scope = new ExpectedWorkflowScope(workflow.hostId(), projectId, workflowId);
        List<WorkflowDtos.SnapshotEntity> items = new ArrayList<>();
        List<String> coverage = new ArrayList<>();
        Set<String> gapKinds = new HashSet<>();
        for (GapRow gap : data.gaps()) gapKinds.add(gap.entityKind());
        // The repository supplies only source-checked projections that still match current row facts.
        Map<String,List<WorkflowDtos.SnapshotEntity>> prepared=new HashMap<>();
        Map<String,Long> preparedSequence=new HashMap<>();
        for(RawEventStorageRow row:data.projectionEvents()){
            var entity=WorkflowEventDecoder.decode(row,scope).entity();
            prepared.computeIfAbsent(entity.kind(),ignored->new ArrayList<>()).add(entity);
            preparedSequence.merge(entity.kind(),row.workflowSeq(),Math::min);
        }
        for(String kind:List.of("WORKFLOW","TASK","ATTEMPT","WORKSPACE","TURN")){
            int required=switch(kind){case "WORKFLOW"->1;case "TASK"->data.tasks().size();case "ATTEMPT"->data.attempts().size();case "TURN"->data.preparedTurnCount();default->data.preparedWorkspaceCount();};
            var values=prepared.getOrDefault(kind,List.of());
            long gapSequence=data.gaps().stream().filter(g->g.entityKind().equals(kind)).mapToLong(GapRow::workflowSeq).max().orElse(0);
            if(required>0&&values.size()==required&&preparedSequence.getOrDefault(kind,0L)>gapSequence){coverage.add(kind);items.addAll(values);}
        }
        for (String kind : List.of("CANDIDATE","REVIEW")) {
            var values=prepared.getOrDefault(kind,List.of());
            int count="CANDIDATE".equals(kind)?data.candidateCount():data.reviewCount();
            long gapSequence=data.gaps().stream().filter(gap->kind.equals(gap.entityKind())).mapToLong(GapRow::workflowSeq)
                .max().orElse(0);
            if (count>0 && values.size()==count && preparedSequence.getOrDefault(kind,0L)>gapSequence) {
                coverage.add(kind);
                items.addAll(values);
            }
        }
        if (!gapKinds.contains("BINDING") && !data.bindings().isEmpty()) {
            coverage.add("BINDING");
            for (BindingRow row : data.bindings()) items.add(new WorkflowDtos.BindingEntity("BINDING", bindingDto(row)));
        }
        if (!gapKinds.contains("PROFILE") && !data.profiles().isEmpty()) {
            List<WorkflowDtos.ProfileSnapshot> profiles = new ArrayList<>();
            boolean profilesComplete = true;
            for (RawProfileStorageRow row : data.profiles()) {
                ProfileDecodeResult result = DECODER.decodeProfile(row, scope);
                if (result instanceof ProfileDecodeResult.Valid valid) {
                    profiles.add(WorkflowEventDecoder.profile(valid.value().value()));
                } else if (result instanceof ProfileDecodeResult.SchemaInvalid) {
                    // A schema-invalid Profile withdraws all PROFILE coverage, but must not stop the scan:
                    // a later CorruptStorage row is still a storage failure (503) and must not be masked.
                    profilesComplete = false;
                } else {
                    throw new StorageFailure("workflow profile storage is not readable: "
                        + ((ProfileDecodeResult.CorruptStorage) result).reason());
                }
            }
            if (profilesComplete) {
                coverage.add("PROFILE");
                for (WorkflowDtos.ProfileSnapshot profile : profiles)
                    items.add(new WorkflowDtos.ProfileEntity("PROFILE", profile));
            }
        }
        if (!gapKinds.contains("DELIVERY")) {
            Map<UUID, WorkflowDtos.Delivery> persistedDeliveries = new HashMap<>();
            for (RawEventStorageRow eventRow : data.deliveryEvents()) {
                WorkflowDtos.WorkflowEvent decoded = WorkflowEventDecoder.decode(eventRow, scope);
                if (!(decoded.entity() instanceof WorkflowDtos.DeliveryEntity deliveryEntity))
                    throw new StorageFailure("DELIVERY event did not decode to DELIVERY");
                persistedDeliveries.put(deliveryEntity.value().queueItemId(), deliveryEntity.value());
            }
            List<WorkflowDtos.Delivery> deliveries = new ArrayList<>();
            boolean deliveriesComplete = true;
            for (DeliveryRow row : data.deliveries()) {
                WorkflowDtos.Delivery delivery = persistedDeliveries.get(row.queueItemId());
                if (delivery == null || !deliveryMatches(row, delivery)) { deliveriesComplete = false; break; }
                deliveries.add(delivery);
            }
            if (deliveriesComplete && !deliveries.isEmpty()) {
                coverage.add("DELIVERY");
                for (WorkflowDtos.Delivery delivery : deliveries)
                    items.add(new WorkflowDtos.DeliveryEntity("DELIVERY", delivery));
            }
        }
        if (items.size() > MAX_SNAPSHOT_ITEMS)
            throw new PageTooLarge("snapshot exceeds the bounded in-memory fact limit");
        UUID snapshotId = UUID.randomUUID();
        SnapshotView view = new SnapshotView(workflow.hostId(), workflow.projectId(), workflow.workflowId(), snapshotId,
            workflow.workflowSeq(), List.copyOf(coverage), List.copyOf(items), now.plusSeconds(cursorTtlSeconds));
        while (snapshots.size() >= MAX_CACHED_SNAPSHOTS) evictOne();
        snapshots.put(snapshotId, new CachedSnapshot(view));
        return view;
    }

    private WorkflowDtos.Binding bindingDto(BindingRow row) {
        return new WorkflowDtos.Binding(row.bindingId(), new WorkflowDtos.Seq(Long.toString(row.generation())),
            WorkflowDtos.Role.valueOf(row.role()), row.profileId(), row.conversationId(), row.workspaceId(), row.executionContextId());
    }

    private static boolean deliveryMatches(DeliveryRow row, WorkflowDtos.Delivery delivery) {
        return row.queueItemId().equals(delivery.queueItemId())
            && row.logicalMessageId().equals(delivery.logicalMessageId())
            && row.messageId().equals(delivery.messageId())
            && Long.toString(row.messageRevision()).equals(delivery.messageRevision().value())
            && Long.toString(row.queueRevision()).equals(delivery.queueRevision().value())
            && Long.toString(row.mailboxSeq()).equals(delivery.mailboxSeq().value())
            && row.queueState().equals(delivery.queueState().name())
            && row.requestedMode().equals(delivery.requestedMode().name())
            && row.acceptanceMode().equals(delivery.acceptanceMode().name());
    }

    private WorkflowDtos.SnapshotPage snapshotPage(SnapshotView view, int offset, int limit, Instant now) {
        int count = Math.min(limit, view.items().size() - offset);
        while (true) {
            if (count == 0 && offset < view.items().size())
                throw new PageTooLarge("one snapshot entity cannot fit in a page");
            boolean hasMore = offset + count < view.items().size();
            String next = hasMore ? encodeSnapshotCursor(view, offset + count) : null;
            WorkflowDtos.SnapshotPage page = new WorkflowDtos.SnapshotPage(1, view.hostId(), view.workflowId(),
                view.snapshotId(), new WorkflowDtos.Seq(Long.toString(view.appliedWorkflowSeq())), view.coverage(),
                List.copyOf(view.items().subList(offset, offset + count)), !hasMore, next, view.expiresAt());
            if (bytes(page) <= MAX_PAGE_BYTES) return page;
            if (count == 0) throw new PageTooLarge("one snapshot entity cannot fit in a page");
            count--;
        }
    }

    private WorkflowDtos.EventPage eventPage(UUID hostId, UUID projectId, UUID workflowId, long afterSeq,
                                              List<WorkflowDtos.WorkflowEvent> events, boolean more, Instant now) {
        int count = events.size();
        while (true) {
            if (count == 0 && !events.isEmpty())
                throw new PageTooLarge("one workflow event cannot fit in a page");
            boolean hasMore = more || count < events.size();
            String next = hasMore ? encodeEventCursor(hostId, projectId, workflowId,
                parseSeq(events.get(count - 1).workflowSeq().value())) : null;
            WorkflowDtos.EventPage page = new WorkflowDtos.EventPage(1, hostId, workflowId,
                new WorkflowDtos.Seq(Long.toString(afterSeq)), List.copyOf(events.subList(0, count)), next,
                !hasMore, now.plusSeconds(cursorTtlSeconds));
            if (bytes(page) <= MAX_PAGE_BYTES) return page;
            if (count == 0) throw new PageTooLarge("one workflow event cannot fit in a page");
            count--;
        }
    }

    private static int bytes(Object value) {
        try {
            return JSON.writeValueAsBytes(value).length;
        } catch (RuntimeException failure) {
            throw new StorageFailure("workflow response could not be serialized");
        }
    }

    private String encodeSnapshotCursor(SnapshotView view, int offset) {
        ObjectNode node = JSON.createObjectNode();
        node.put("v", 1); node.put("k", SNAPSHOT_KIND); node.put("id", view.snapshotId().toString());
        node.put("o", offset); node.put("e", view.expiresAt().getEpochSecond());
        return encode(node);
    }

    private String encodeEventCursor(UUID hostId, UUID projectId, UUID workflowId, long afterSeq) {
        ObjectNode node = JSON.createObjectNode();
        node.put("v", 1); node.put("k", EVENT_KIND); node.put("h", hostId.toString());
        node.put("p", projectId.toString()); node.put("w", workflowId.toString());
        node.put("a", Long.toString(afterSeq)); node.put("e", clock.instant().plusSeconds(cursorTtlSeconds).getEpochSecond());
        return encode(node);
    }

    private static String encode(ObjectNode node) {
        try {
            String value = Base64.getUrlEncoder().withoutPadding().encodeToString(JSON.writeValueAsBytes(node));
            if (value.length() > 4096) throw new InvalidRequest("cursor is too long");
            return value;
        } catch (RuntimeException failure) {
            throw new StorageFailure("workflow cursor could not be encoded");
        }
    }

    private Cursor decodeCursor(String cursor, String expectedKind) {
        if (cursor == null || cursor.isBlank() || cursor.length() > 4096) throw new InvalidRequest("invalid cursor");
        try {
            byte[] bytes = Base64.getUrlDecoder().decode(cursor);
            JsonNode root = JSON.readTree(bytes);
            if (root == null || root.path("v").asInt() != 1 || !expectedKind.equals(root.path("k").asString()))
                throw new InvalidRequest("invalid cursor kind");
            Instant expires = Instant.ofEpochSecond(root.path("e").asLong());
            if (!expires.isAfter(clock.instant())) throw new CursorExpired();
            if (expires.getEpochSecond() > clock.instant().plusSeconds(cursorTtlSeconds + 60L).getEpochSecond())
                throw new InvalidRequest("cursor expiry is out of range");
            if (SNAPSHOT_KIND.equals(expectedKind)) {
                UUID id = UUID.fromString(root.path("id").asString());
                int offset = root.path("o").asInt(-1);
                if (offset < 0) throw new InvalidRequest("invalid cursor offset");
                return new Cursor(id, null, null, null, offset, null, expires);
            }
            UUID host = UUID.fromString(root.path("h").asString());
            UUID project = UUID.fromString(root.path("p").asString());
            UUID workflow = UUID.fromString(root.path("w").asString());
            String after = root.path("a").asString();
            parseSeq(after);
            return new Cursor(null, host, project, workflow, -1, after, expires);
        } catch (CursorExpired | NotFound | InvalidRequest failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new InvalidRequest("invalid cursor");
        }
    }

    private record Cursor(UUID id, UUID hostId, UUID projectId, UUID workflowId, int offset,
                          String afterSeq, Instant expiresAt) { }

    private static long parseSeq(String value) {
        if (value == null) throw new InvalidRequest("afterSeq is required");
        try {
            return Long.parseLong(new WorkflowDtos.Seq(value).value());
        } catch (RuntimeException failure) {
            throw new InvalidRequest("invalid workflow sequence");
        }
    }

    private void evictOne() {
        snapshots.entrySet().stream().min((a, b) -> a.getValue().view().expiresAt()
            .compareTo(b.getValue().view().expiresAt())).ifPresent(entry -> snapshots.remove(entry.getKey(), entry.getValue()));
    }

    private static void validateLimit(int limit) {
        if (limit < 1 || limit > MAX_PAGE_ITEMS) throw new InvalidRequest("limit must be between 1 and 100");
    }

    public static class ReadFailure extends RuntimeException {
        private final int status;
        private final String code;
        private final String reason;
        ReadFailure(int status, String code, String reason, String message) {
            super(message); this.status = status; this.code = code; this.reason = reason;
        }
        public int status() { return status; }
        public String code() { return code; }
        public String reasonCode() { return reason; }
    }
    public static final class InvalidRequest extends ReadFailure {
        InvalidRequest(String message) { super(400, "INVALID_REQUEST", "INVALID_REQUEST", message); }
    }
    public static final class NotFound extends ReadFailure {
        NotFound() { super(404, "NOT_FOUND", "NOT_FOUND", "workflow not found"); }
    }
    public static final class CursorExpired extends ReadFailure {
        CursorExpired() { super(410, "CURSOR_EXPIRED", "CURSOR_EXPIRED", "cursor expired"); }
    }
    public static final class ProjectionGap extends ReadFailure {
        ProjectionGap(String message) { super(410, "CURSOR_EXPIRED", "CURSOR_EXPIRED", message); }
    }
    public static final class PageTooLarge extends ReadFailure {
        PageTooLarge(String message) { super(409, "STATE_CONFLICT", "PAGE_ENTITY_TOO_LARGE", message); }
    }
    public static class StorageFailure extends ReadFailure {
        StorageFailure(String message) { super(503, "RUNTIME_UNAVAILABLE", "STORAGE_UNAVAILABLE", message); }
    }
}
