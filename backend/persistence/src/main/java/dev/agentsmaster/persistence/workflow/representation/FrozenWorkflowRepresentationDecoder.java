package dev.agentsmaster.persistence.workflow.representation;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Frozen B-04 raw-to-typed decoder shared by the projection journal, the read projection and the C2
 * mailbox submit/withdraw paths.
 *
 * <p>Validation order is deliberate and must not be reordered:
 *
 * <ol>
 *   <li>raw shape: known representation/payload format, exactly one branch, bytes entity kind is
 *       exactly PROFILE, non-empty bytes, hash shape, structural ids inside the expected scope;</li>
 *   <li>exact-byte SHA-256;</li>
 *   <li>strict UTF-8 (REPORT);</li>
 *   <li>JSON parse (object only);</li>
 *   <li>frozen .4 schema/root (including U+0020-only root btrim for harness/model);</li>
 *   <li>envelope identity against the raw row and the independent expected scope;</li>
 *   <li>only then a typed success value is produced.</li>
 * </ol>
 *
 * <p>A typed value never escapes on a failure; {@code SchemaInvalid} and {@code CorruptStorage} carry
 * no bytes, no JSON tree, no default acceptance mode and no empty facts.
 */
public final class FrozenWorkflowRepresentationDecoder implements WorkflowRepresentationDecoder {
    public static final String JSONB_V1 = "JSONB_V1";
    public static final String UTF8_JSON_V1 = "UTF8_JSON_V1";

    private static final JsonMapper JSON = JsonMapper.builder()
        // Parse floating tokens as exact BigDecimal from the original text. Without this, Jackson
        // materializes DoubleNode first and a later decimalValue() cannot recover lost digits.
        .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
        .build();
    private static final String ENTITY_UPSERTED = "ENTITY_UPSERTED";
    private static final int MAX_TEXT_CODE_POINTS = 4096;
    private static final Pattern UUID_TEXT = Pattern.compile(
        "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final Set<String> PROFILE_VALUE_FIELDS = Set.of("profileSnapshotId", "harness",
        "harnessVersion", "model", "acceptanceMode", "facts", "capabilityEvidenceRefs");
    private static final Set<String> PROFILE_CONTAINER_FIELDS = Set.of("facts", "capabilityEvidenceRefs");
    private static final Set<String> RESERVED_PROFILE_FIELDS = Set.of("profileSnapshotId", "harness",
        "harnessVersion", "model", "acceptanceMode");
    private static final Set<String> PROFILE_FACT_FIELDS = Set.of("field", "requested", "observed",
        "applied", "unknown", "evidenceRefs");

    private static final Set<String> WORKFLOW_LIFECYCLES =
        Set.of("DRAFT", "READY", "ACTIVE", "CANCELLING", "ENDED");
    private static final Set<String> WORKFLOW_OUTCOMES = Set.of("COMPLETED", "FAILED", "CANCELLED");
    private static final Set<String> PHASES =
        Set.of("PREPARATION", "PLANNING", "EXECUTION", "INTEGRATION", "VALIDATION", "DELIVERY");
    private static final Set<String> RECOVERY_STATES = Set.of("NONE", "RECONCILING", "MANUAL_REQUIRED");
    private static final Set<String> TASK_LIFECYCLES =
        Set.of("DRAFT", "READY", "ACTIVE", "REVIEW_PENDING", "CANCELLING", "ENDED");
    private static final Set<String> TASK_OUTCOMES = Set.of("ACCEPTED", "FAILED", "CANCELLED", "SUPERSEDED");
    private static final Set<String> ATTEMPT_LIFECYCLES =
        Set.of("CREATED", "ADMITTED", "ACTIVE", "STOPPING", "ENDED");
    private static final Set<String> ATTEMPT_OUTCOMES =
        Set.of("COMPLETED", "FAILED", "CANCELLED", "INTERRUPTED", "SUPERSEDED");
    private static final Set<String> ROLES = Set.of("COORDINATOR", "DEVELOPER", "QA", "INTEGRATOR");
    private static final Set<String> ACCEPTANCE_MODES =
        Set.of("TOOL_ACK", "BOUNDARY_MANIFEST", "RESTRICTED_TWO_TURN");
    private static final Set<String> ACCEPTANCE_SOURCES =
        Set.of("TOOL_ACK", "BOUNDARY_MANIFEST", "RESTRICTED_RECEIVE_TURN");
    private static final Set<String> ACTIONS = Set.of("POST_MESSAGE", "PAUSE_DISPATCH", "RESUME_DISPATCH",
        "CANCEL_WORKFLOW", "ANSWER_QUESTION", "READ_CANDIDATE", "ANSWER_NATIVE_DECISION", "ACCEPT_TASK",
        "REPORT_RESULT", "REPORT_REVIEW", "ASSIGN_QA", "REQUEST_REWORK", "TAKE_OVER", "RETURN_CONTROL");
    private static final Set<String> QUEUE_STATES =
        Set.of("QUEUED", "CLAIMED", "SETTLED", "WITHDRAWN", "EXPIRED");
    private static final Set<String> REQUESTED_MODES =
        Set.of("NEXT_SAFE_BOUNDARY", "STEER_PREFERRED", "STEER_REQUIRED");
    private static final Set<String> ACTUAL_PATHS = Set.of("NEXT_TURN", "STEER");
    private static final Set<String> NATIVE_EVIDENCE = Set.of("NATIVE_ACK", "WRITTEN", "REFUSED", "UNKNOWN");
    private static final Set<String> BUSINESS_ACCEPTANCE = Set.of("PENDING", "ACCEPTED", "REJECTED");
    private static final Set<String> DISPATCH_PHASES =
        Set.of("NOT_CLAIMED", "CLAIMED", "SEND_STARTED", "EVIDENCE_RECORDED");

    @Override
    public ProfileDecodeResult decodeProfile(RawProfileStorageRow raw, ExpectedWorkflowScope scope) {
        Objects.requireNonNull(raw, "raw");
        Objects.requireNonNull(scope, "scope");
        try {
            return decodeProfileInternal(raw, scope);
        } catch (SchemaFault fault) {
            return new ProfileDecodeResult.SchemaInvalid(fault.reason);
        } catch (CorruptFault fault) {
            return new ProfileDecodeResult.CorruptStorage(fault.reason);
        } catch (RuntimeException failure) {
            return new ProfileDecodeResult.CorruptStorage(WorkflowDecodeReason.UNREADABLE);
        }
    }

    @Override
    public EventDecodeResult decodeEvent(RawEventStorageRow raw, ExpectedWorkflowScope scope) {
        Objects.requireNonNull(raw, "raw");
        Objects.requireNonNull(scope, "scope");
        try {
            return decodeEventInternal(raw, scope);
        } catch (SchemaFault fault) {
            return new EventDecodeResult.SchemaInvalid(fault.reason);
        } catch (CorruptFault fault) {
            return new EventDecodeResult.CorruptStorage(fault.reason);
        } catch (RuntimeException failure) {
            return new EventDecodeResult.CorruptStorage(WorkflowDecodeReason.UNREADABLE);
        }
    }

    // ---------------------------------------------------------------- Profile

    private ProfileDecodeResult decodeProfileInternal(RawProfileStorageRow raw, ExpectedWorkflowScope scope) {
        String representation = raw.representation();
        if (representation == null) throw corrupt(WorkflowDecodeReason.REPRESENTATION_NULL);
        return switch (representation) {
            case JSONB_V1 -> decodeJsonbProfile(raw, scope);
            case UTF8_JSON_V1 -> decodeUtf8Profile(raw, scope);
            default -> throw corrupt(WorkflowDecodeReason.REPRESENTATION_UNKNOWN);
        };
    }

    private ProfileDecodeResult decodeJsonbProfile(RawProfileStorageRow raw, ExpectedWorkflowScope scope) {
        requireNoProfileBytes(raw);
        requireProfileIdentity(raw, scope);
        if (raw.harness() == null || raw.model() == null || raw.acceptanceMode() == null
            || raw.sanitizedFactsJson() == null) {
            throw corrupt(WorkflowDecodeReason.PROFILE_LEGACY_MISSING);
        }
        JsonNode factsRoot = parseJsonObject(raw.sanitizedFactsJson());
        DecodedProfileSnapshot value = parseJsonbProfileValue(raw, factsRoot);
        return new ProfileDecodeResult.Valid(new ValidJsonbProfile(value));
    }

    private ProfileDecodeResult decodeUtf8Profile(RawProfileStorageRow raw, ExpectedWorkflowScope scope) {
        requireNoProfileLegacyColumns(raw);
        requireProfileIdentity(raw, scope);
        byte[] bytes = raw.profileBytes();
        if (bytes == null) throw corrupt(WorkflowDecodeReason.PROFILE_BYTES_MISSING);
        if (bytes.length == 0) throw corrupt(WorkflowDecodeReason.PROFILE_BYTES_EMPTY);
        requireHash(bytes, raw.profileBytesSha256());
        String json = strictUtf8(bytes);
        JsonNode root = parseJsonObject(json);
        DecodedProfileSnapshot value = parseProfileValue(root, raw.profileId());
        return new ProfileDecodeResult.Valid(new ValidUtf8Profile(value));
    }

    private static void requireNoProfileBytes(RawProfileStorageRow raw) {
        if (raw.profileBytes() != null || raw.profileBytesSha256() != null) {
            throw corrupt(WorkflowDecodeReason.PROFILE_BOTH_BRANCHES);
        }
    }

    private static void requireNoProfileLegacyColumns(RawProfileStorageRow raw) {
        if (raw.harness() != null || raw.harnessVersion() != null || raw.model() != null
            || raw.acceptanceMode() != null || raw.sanitizedFactsJson() != null) {
            throw corrupt(WorkflowDecodeReason.PROFILE_BOTH_BRANCHES);
        }
    }

    private static void requireProfileIdentity(RawProfileStorageRow raw, ExpectedWorkflowScope scope) {
        if (raw.profileId() == null) throw corrupt(WorkflowDecodeReason.PROFILE_ID_MISSING);
        if (raw.workflowId() == null || !raw.workflowId().equals(scope.expectedWorkflowId())) {
            throw corrupt(WorkflowDecodeReason.WORKFLOW_SCOPE);
        }
    }

    private static DecodedProfileSnapshot parseJsonbProfileValue(RawProfileStorageRow raw, JsonNode factsRoot) {
        String harness = columnText(raw.harness(), WorkflowDecodeReason.PROFILE_SCHEMA);
        String harnessVersion = raw.harnessVersion() == null ? null
            : columnText(raw.harnessVersion(), WorkflowDecodeReason.PROFILE_SCHEMA);
        String model = columnText(raw.model(), WorkflowDecodeReason.PROFILE_SCHEMA);
        String acceptanceMode = columnEnum(raw.acceptanceMode(), ACCEPTANCE_MODES,
            WorkflowDecodeReason.PROFILE_SCHEMA);
        requireRootBtrim(harness);
        requireRootBtrim(model);
        List<DecodedProfileSnapshot.ProfileFact> facts =
            parseFacts(array(factsRoot, "facts", WorkflowDecodeReason.PROFILE_SCHEMA));
        List<String> capabilityEvidenceRefs =
            stringArray(factsRoot, "capabilityEvidenceRefs", WorkflowDecodeReason.PROFILE_SCHEMA);
        // The legacy container is merged with column-backed structural fields. A container key that
        // repeats a structural field would otherwise let stored facts override harness/model/mode; the
        // frozen mapping rejects that collision instead of silently preferring either copy.
        for (String name : factsRoot.propertyNames()) {
            if (RESERVED_PROFILE_FIELDS.contains(name)) {
                throw schema(WorkflowDecodeReason.PROFILE_RESERVED_FIELD);
            }
        }
        Map<String, DecodedJsonValue> openContent = openProperties(factsRoot, PROFILE_CONTAINER_FIELDS);
        return new DecodedProfileSnapshot(raw.profileId(), harness, harnessVersion, model, acceptanceMode,
            facts, capabilityEvidenceRefs, openContent);
    }

    private static DecodedProfileSnapshot parseProfileValue(JsonNode value, UUID expectedProfileId) {
        String reason = WorkflowDecodeReason.PROFILE_SCHEMA;
        UUID profileId = uuid(value, "profileSnapshotId", reason);
        if (expectedProfileId != null && !profileId.equals(expectedProfileId)) {
            throw corrupt(WorkflowDecodeReason.PROFILE_ID_MISMATCH);
        }
        String harness = text(value, "harness", reason);
        String harnessVersion = nullableText(value, "harnessVersion", reason);
        String model = text(value, "model", reason);
        String acceptanceMode = enumText(value, "acceptanceMode", ACCEPTANCE_MODES, reason);
        requireRootBtrim(harness);
        requireRootBtrim(model);
        List<DecodedProfileSnapshot.ProfileFact> facts = parseFacts(array(value, "facts", reason));
        List<String> capabilityEvidenceRefs = stringArray(value, "capabilityEvidenceRefs", reason);
        Map<String, DecodedJsonValue> openContent = openProperties(value, PROFILE_VALUE_FIELDS);
        return new DecodedProfileSnapshot(profileId, harness, harnessVersion, model, acceptanceMode,
            facts, capabilityEvidenceRefs, openContent);
    }

    private static List<DecodedProfileSnapshot.ProfileFact> parseFacts(JsonNode array) {
        String reason = WorkflowDecodeReason.PROFILE_SCHEMA;
        List<DecodedProfileSnapshot.ProfileFact> facts = new ArrayList<>();
        for (JsonNode item : array) {
            if (!item.isObject()) throw schema(reason);
            String field = text(item, "field", reason);
            String requested = nullableText(item, "requested", reason);
            String observed = nullableText(item, "observed", reason);
            String applied = nullableText(item, "applied", reason);
            boolean unknown = bool(item, "unknown", reason);
            List<String> evidenceRefs = stringArray(item, "evidenceRefs", reason);
            Map<String, DecodedJsonValue> openContent = openProperties(item, PROFILE_FACT_FIELDS);
            facts.add(new DecodedProfileSnapshot.ProfileFact(field, requested, observed, applied,
                unknown, evidenceRefs, openContent));
        }
        return List.copyOf(facts);
    }

    /**
     * PostgreSQL default {@code btrim(text)} semantics: strip U+0020 from both ends only. Java
     * {@code String.trim()}/{@code isBlank()} and Unicode-whitespace rules are intentionally not used;
     * an edge TAB is preserved and keeps the value non-empty.
     */
    private static void requireRootBtrim(String value) {
        if (trimU0020(value).isEmpty()) throw schema(WorkflowDecodeReason.PROFILE_ROOT_BTRIM);
    }

    private static String trimU0020(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && value.charAt(start) == ' ') start++;
        while (end > start && value.charAt(end - 1) == ' ') end--;
        return value.substring(start, end);
    }

    // ------------------------------------------------------------------ Event

    private EventDecodeResult decodeEventInternal(RawEventStorageRow raw, ExpectedWorkflowScope scope) {
        String payloadFormat = raw.payloadFormat();
        if (payloadFormat == null) throw corrupt(WorkflowDecodeReason.PAYLOAD_FORMAT_NULL);
        if (raw.workflowId() == null || !raw.workflowId().equals(scope.expectedWorkflowId())) {
            throw corrupt(WorkflowDecodeReason.WORKFLOW_SCOPE);
        }
        if (raw.workflowSeq() < 1) throw corrupt(WorkflowDecodeReason.SEQ_MISMATCH);
        if (raw.eventId() == null) throw corrupt(WorkflowDecodeReason.EVENT_ID_MISMATCH);
        if (raw.occurredAt() == null) throw corrupt(WorkflowDecodeReason.OCCURRED_AT_MISMATCH);
        return switch (payloadFormat) {
            case JSONB_V1 -> decodeJsonbEvent(raw, scope);
            case UTF8_JSON_V1 -> decodeUtf8Event(raw, scope);
            default -> throw corrupt(WorkflowDecodeReason.PAYLOAD_FORMAT_UNKNOWN);
        };
    }

    private EventDecodeResult decodeJsonbEvent(RawEventStorageRow raw, ExpectedWorkflowScope scope) {
        if (raw.eventJson() == null) throw corrupt(WorkflowDecodeReason.EVENT_JSON_MISSING);
        if (raw.eventBytes() != null || raw.eventBytesSha256() != null) {
            throw corrupt(WorkflowDecodeReason.EVENT_BOTH_BRANCHES);
        }
        if (raw.payloadEntityKind() != null) throw corrupt(WorkflowDecodeReason.KIND_NOT_NULL);
        JsonNode root = parseJsonObject(raw.eventJson());
        DecodedWorkflowEvent event = validateEnvelope(root, raw, scope, false);
        return new EventDecodeResult.Valid(new ValidJsonbEvent(event));
    }

    private EventDecodeResult decodeUtf8Event(RawEventStorageRow raw, ExpectedWorkflowScope scope) {
        if (raw.eventJson() != null) throw corrupt(WorkflowDecodeReason.EVENT_BOTH_BRANCHES);
        if (raw.payloadEntityKind() == null) throw corrupt(WorkflowDecodeReason.KIND_NULL);
        if (!"PROFILE".equals(raw.payloadEntityKind())) {
            throw corrupt(WorkflowDecodeReason.KIND_NOT_PROFILE);
        }
        byte[] bytes = raw.eventBytes();
        if (bytes == null) throw corrupt(WorkflowDecodeReason.EVENT_BYTES_MISSING);
        if (bytes.length == 0) throw corrupt(WorkflowDecodeReason.EVENT_BYTES_EMPTY);
        requireHash(bytes, raw.eventBytesSha256());
        String json = strictUtf8(bytes);
        JsonNode root = parseJsonObject(json);
        DecodedWorkflowEvent event = validateEnvelope(root, raw, scope, true);
        return new EventDecodeResult.Valid(new ValidProfileUtf8Event(event));
    }

    private static DecodedWorkflowEvent validateEnvelope(JsonNode root, RawEventStorageRow raw,
                                                         ExpectedWorkflowScope scope, boolean bytesBranch) {
        // 1. Frozen .4 envelope schema. An unsupported version/type is a storage/format defect rather
        //    than a decodable value we may partially apply.
        JsonNode schemaVersion = root.get("schemaVersion");
        // Frozen schema uses const 1: JSON numbers are compared by exact numeric value, so 1.0 is legal.
        if (schemaVersion == null || !schemaVersion.isNumber()
            || schemaVersion.decimalValue().compareTo(BigDecimal.ONE) != 0) {
            throw corrupt(WorkflowDecodeReason.SCHEMA_VERSION);
        }
        UUID eventId = uuid(root, "eventId", WorkflowDecodeReason.EVENT_SCHEMA);
        UUID hostId = uuid(root, "hostId", WorkflowDecodeReason.EVENT_SCHEMA);
        UUID workflowId = uuid(root, "workflowId", WorkflowDecodeReason.EVENT_SCHEMA);
        long workflowSeq = seq(root, "workflowSeq", WorkflowDecodeReason.EVENT_SCHEMA);
        UUID causationId = nullableUuid(root, "causationId", WorkflowDecodeReason.EVENT_SCHEMA);
        Instant occurredAt = instant(root, "occurredAt", WorkflowDecodeReason.EVENT_SCHEMA);
        String type = text(root, "type", WorkflowDecodeReason.EVENT_SCHEMA);
        JsonNode entity = object(root, "entity", WorkflowDecodeReason.EVENT_SCHEMA);
        String kind = text(entity, "kind", WorkflowDecodeReason.EVENT_SCHEMA);
        JsonNode value = object(entity, "value", WorkflowDecodeReason.EVENT_SCHEMA);

        // 2. Envelope identity is checked against the raw row and independent expected scope, never
        //    against values carried by the envelope itself.
        if (!eventId.equals(raw.eventId())) throw corrupt(WorkflowDecodeReason.EVENT_ID_MISMATCH);
        if (workflowSeq != raw.workflowSeq()) throw corrupt(WorkflowDecodeReason.SEQ_MISMATCH);
        if (!hostId.equals(scope.expectedHostId())) throw corrupt(WorkflowDecodeReason.HOST_SCOPE);
        if (!workflowId.equals(scope.expectedWorkflowId())) throw corrupt(WorkflowDecodeReason.WORKFLOW_SCOPE);
        if (!Objects.equals(causationId, raw.causationId())) {
            throw corrupt(WorkflowDecodeReason.CAUSATION_MISMATCH);
        }
        boolean legacyCreateRounding = workflowSeq == 1 && "WORKFLOW".equals(kind) && causationId != null
            && occurredAt.plusNanos(500).truncatedTo(ChronoUnit.MICROS).equals(raw.occurredAt());
        if (!legacyCreateRounding && !occurredAt.truncatedTo(ChronoUnit.MILLIS)
            .equals(raw.occurredAt().truncatedTo(ChronoUnit.MILLIS))) {
            throw corrupt(WorkflowDecodeReason.OCCURRED_AT_MISMATCH);
        }
        if (!ENTITY_UPSERTED.equals(type)) throw corrupt(WorkflowDecodeReason.TYPE_UNSUPPORTED);
        if (bytesBranch && !"PROFILE".equals(kind)) {
            throw corrupt(WorkflowDecodeReason.KIND_NOT_PROFILE);
        }

        DecodedSnapshotEntity decoded = switch (kind) {
            case "WORKFLOW" -> parseWorkflowEntity(value, scope);
            case "TASK" -> parseTaskEntity(value, scope);
            case "ATTEMPT" -> parseAttemptEntity(value);
            case "BINDING" -> parseBindingEntity(value);
            case "PROFILE" -> new DecodedSnapshotEntity.Profile(parseProfileValue(value, null));
            case "CANDIDATE" -> parseCandidate(value);
            case "REVIEW" -> parseReview(value);
            case "DELIVERY" -> parseDeliveryEntity(value);
            case "WORKSPACE" -> parseWorkspaceEntity(value,scope);
            case "TURN" -> new DecodedSnapshotEntity.Turn(uuid(value,"turnId",WorkflowDecodeReason.ATTEMPT_SCHEMA),uuid(value,"attemptId",WorkflowDecodeReason.ATTEMPT_SCHEMA),nullableUuid(value,"runId",WorkflowDecodeReason.ATTEMPT_SCHEMA),enumText(value,"turnPurpose",Set.of("RECEIVE","EXECUTE","RECEIVE_AND_EXECUTE"),WorkflowDecodeReason.ATTEMPT_SCHEMA),seq(value,"entityRevision",WorkflowDecodeReason.ATTEMPT_SCHEMA));
            default -> throw corrupt(WorkflowDecodeReason.KIND_UNKNOWN);
        };
        return new DecodedWorkflowEvent(1, eventId, hostId, workflowId, workflowSeq, causationId, occurredAt,
            ENTITY_UPSERTED, decoded);
    }

    // ------------------------------------------------------------- .4 entities

    private static DecodedSnapshotEntity.Candidate parseCandidate(JsonNode node) {
        String reason="CANDIDATE_SCHEMA";
        return new DecodedSnapshotEntity.Candidate(uuid(node,"resultId",reason),seq(node,"candidateRevision",reason),
            uuid(node,"taskId",reason),uuid(node,"attemptId",reason),uuid(node,"executionContextId",reason),
            digest(node,"manifestDigest",reason),text(node,"sourceRevision",reason),digest(node,"environmentDigest",reason),
            bool(node,"complete",reason));
    }

    private static DecodedSnapshotEntity.Review parseReview(JsonNode node) {
        String reason="REVIEW_SCHEMA";
        String status=enumText(node,"status",Set.of("PENDING","ACCEPTED","REJECTED","STALE"),reason);
        String disposition=nullableEnumText(node,"acceptanceDisposition",Set.of("PASSED"),reason);
        String closeout=enumText(node,"executionCloseout",Set.of("CONFIRMED","UNCONFIRMED"),reason);
        Set<String> validity=Set.of("VERIFIED","INVALID","UNKNOWN");
        String integrity=enumText(node,"candidateIntegrity",validity,reason);
        String identity=enumText(node,"reviewerIdentity",validity,reason);
        var checks=new java.util.ArrayList<DecodedSnapshotEntity.ReviewCheck>();
        var ids=new java.util.HashSet<UUID>();
        for (JsonNode check : array(node,"checks",reason)) {
            UUID id=uuid(check,"checkId",reason);
            if (!ids.add(id) || !check.path("waiver").isNull()) throw schema(reason);
            checks.add(new DecodedSnapshotEntity.ReviewCheck(id,text(check,"name",reason),bool(check,"required",reason),
                enumText(check,"status",Set.of("PASS","FAIL","SKIPPED","UNKNOWN","NOT_APPLICABLE"),reason),
                nullableText(check,"evidenceRef",reason)));
        }
        if ("ACCEPTED".equals(status) && (!"PASSED".equals(disposition) || !"CONFIRMED".equals(closeout)
            || !"VERIFIED".equals(integrity) || !"VERIFIED".equals(identity)
            || checks.stream().noneMatch(DecodedSnapshotEntity.ReviewCheck::required)
            || checks.stream().anyMatch(c -> c.required() && (!"PASS".equals(c.status()) || c.evidenceRef()==null
                || c.evidenceRef().isBlank())))) throw schema(reason);
        return new DecodedSnapshotEntity.Review(uuid(node,"reviewTaskId",reason),uuid(node,"reviewAttemptId",reason),
            uuid(node,"reviewTargetTaskId",reason),uuid(node,"resultId",reason),seq(node,"candidateRevision",reason),
            digest(node,"acceptanceDigest",reason),digest(node,"environmentDigest",reason),uuid(node,"reviewerBindingId",reason),
            checks,status,disposition,closeout,integrity,identity);
    }

    private static DecodedSnapshotEntity parseWorkflowEntity(JsonNode value, ExpectedWorkflowScope scope) {
        String reason = WorkflowDecodeReason.WORKFLOW_SCHEMA;
        UUID workflowId = uuid(value, "workflowId", reason);
        UUID projectId = uuid(value, "projectId", reason);
        UUID hostId = uuid(value, "hostId", reason);
        String lifecycle = enumText(value, "lifecycle", WORKFLOW_LIFECYCLES, reason);
        String outcome = nullableEnumText(value, "outcome", WORKFLOW_OUTCOMES, reason);
        String phase = enumText(value, "phase", PHASES, reason);
        String displayStatus = text(value, "displayStatus", reason);
        long entityRevision = seq(value, "entityRevision", reason);
        boolean dispatchPaused = bool(value, "dispatchPaused", reason);
        int activeCount = nonNegativeInt(value, "activeCount", reason);
        String recoveryState = enumText(value, "recoveryState", RECOVERY_STATES, reason);
        List<DecodedSnapshotEntity.Blocker> blockers = parseBlockers(array(value, "blockers", reason), reason);
        List<DecodedSnapshotEntity.AllowedAction> actions =
            parseAllowedActions(array(value, "allowedActions", reason), reason);
        if ("ENDED".equals(lifecycle) != (outcome != null)) throw schema(reason);
        if (!workflowId.equals(scope.expectedWorkflowId())) throw corrupt(WorkflowDecodeReason.WORKFLOW_SCOPE);
        if (!projectId.equals(scope.expectedProjectId())) throw corrupt(WorkflowDecodeReason.PROJECT_SCOPE);
        if (!hostId.equals(scope.expectedHostId())) throw corrupt(WorkflowDecodeReason.HOST_SCOPE);
        return new DecodedSnapshotEntity.Workflow(workflowId, projectId, hostId, lifecycle, outcome, phase,
            displayStatus, entityRevision, dispatchPaused, activeCount, recoveryState, blockers, actions);
    }

    private static DecodedSnapshotEntity parseTaskEntity(JsonNode value, ExpectedWorkflowScope scope) {
        String reason = WorkflowDecodeReason.TASK_SCHEMA;
        UUID taskId = uuid(value, "taskId", reason);
        UUID workflowId = uuid(value, "workflowId", reason);
        String lifecycle = enumText(value, "lifecycle", TASK_LIFECYCLES, reason);
        String outcome = nullableEnumText(value, "outcome", TASK_OUTCOMES, reason);
        long entityRevision = seq(value, "entityRevision", reason);
        long contractRevision = seq(value, "contractRevision", reason);
        UUID currentAttemptId = nullableUuid(value, "currentAttemptId", reason);
        String displayStatus = text(value, "displayStatus", reason);
        List<DecodedSnapshotEntity.Blocker> blockers = parseBlockers(array(value, "blockers", reason), reason);
        List<DecodedSnapshotEntity.AllowedAction> actions =
            parseAllowedActions(array(value, "allowedActions", reason), reason);
        if ("ENDED".equals(lifecycle) != (outcome != null)) throw schema(reason);
        if (!workflowId.equals(scope.expectedWorkflowId())) throw corrupt(WorkflowDecodeReason.WORKFLOW_SCOPE);
        return new DecodedSnapshotEntity.Task(taskId, workflowId, lifecycle, outcome, entityRevision,
            contractRevision, currentAttemptId, displayStatus, blockers, actions);
    }

    private static DecodedSnapshotEntity parseAttemptEntity(JsonNode value) {
        String reason = WorkflowDecodeReason.ATTEMPT_SCHEMA;
        UUID attemptId = uuid(value, "attemptId", reason);
        UUID taskId = uuid(value, "taskId", reason);
        String lifecycle = enumText(value, "lifecycle", ATTEMPT_LIFECYCLES, reason);
        String outcome = nullableEnumText(value, "outcome", ATTEMPT_OUTCOMES, reason);
        long entityRevision = seq(value, "entityRevision", reason);
        UUID bindingId = uuid(value, "bindingId", reason);
        long bindingGeneration = seq(value, "bindingGeneration", reason);
        UUID currentTurnId = nullableUuid(value, "currentTurnId", reason);
        boolean superseding = bool(value, "superseding", reason);
        UUID resultId = nullableUuid(value, "resultId", reason);
        DecodedSnapshotEntity.AcceptanceReceipt receipt = nullableAcceptanceReceipt(value, reason);
        if ("ENDED".equals(lifecycle) != (outcome != null)) throw schema(reason);
        return new DecodedSnapshotEntity.Attempt(attemptId, taskId, lifecycle, outcome, entityRevision,
            bindingId, bindingGeneration, currentTurnId, superseding, resultId, receipt);
    }

    private static DecodedSnapshotEntity parseWorkspaceEntity(JsonNode value,ExpectedWorkflowScope scope) {
        String reason=WorkflowDecodeReason.WORKSPACE_SCHEMA;
        UUID host=uuid(value,"hostId",reason);if(!host.equals(scope.expectedHostId()))throw corrupt(WorkflowDecodeReason.HOST_SCOPE);
        return new DecodedSnapshotEntity.Workspace(uuid(value,"workspaceId",reason),host,uuid(value,"attemptId",reason),uuid(value,"executionContextId",reason),
            seq(value,"bindingGeneration",reason),digest(value,"pathIdentityDigest",reason),text(value,"repository",reason),text(value,"canonicalPath",reason),text(value,"actualCwd",reason),text(value,"baseRevision",reason),
            digest(value,"inputDigest",reason),enumText(value,"state",Set.of("REQUESTED","READY","OCCUPIED","STOP_UNCONFIRMED","RELEASED"),reason),seq(value,"entityRevision",reason));
    }

    private static DecodedSnapshotEntity parseBindingEntity(JsonNode value) {
        String reason = WorkflowDecodeReason.BINDING_SCHEMA;
        UUID bindingId = uuid(value, "bindingId", reason);
        long generation = seq(value, "generation", reason);
        String role = enumText(value, "role", ROLES, reason);
        UUID profileSnapshotId = uuid(value, "profileSnapshotId", reason);
        UUID conversationId = nullableUuid(value, "conversationId", reason);
        UUID workspaceId = nullableUuid(value, "workspaceId", reason);
        UUID executionContextId = nullableUuid(value, "executionContextId", reason);
        return new DecodedSnapshotEntity.Binding(bindingId, generation, role, profileSnapshotId,
            conversationId, workspaceId, executionContextId);
    }

    private static DecodedSnapshotEntity parseDeliveryEntity(JsonNode value) {
        String reason = WorkflowDecodeReason.DELIVERY_SCHEMA;
        UUID queueItemId = uuid(value, "queueItemId", reason);
        UUID logicalMessageId = uuid(value, "logicalMessageId", reason);
        UUID messageId = uuid(value, "messageId", reason);
        long messageRevision = seq(value, "messageRevision", reason);
        long queueRevision = seq(value, "queueRevision", reason);
        long mailboxSeq = seq(value, "mailboxSeq", reason);
        UUID dispatchId = nullableUuid(value, "dispatchId", reason);
        String queueState = enumText(value, "queueState", QUEUE_STATES, reason);
        String requestedMode = enumText(value, "requestedMode", REQUESTED_MODES, reason);
        String actualPath = nullableEnumText(value, "actualPath", ACTUAL_PATHS, reason);
        UUID targetTurnId = nullableUuid(value, "targetTurnId", reason);
        String fallbackReason = nullableText(value, "fallbackReason", reason);
        String nativeEvidence = nullableEnumText(value, "nativeEvidence", NATIVE_EVIDENCE, reason);
        String businessAcceptance = enumText(value, "businessAcceptance", BUSINESS_ACCEPTANCE, reason);
        DecodedSnapshotEntity.BusinessRejectionReason rejection=null;
        if(value.has("businessRejectionReason")){
            if(!"REJECTED".equals(businessAcceptance))throw schema(reason);
            String code=text(value,"businessRejectionReason",reason);
            try { rejection=DecodedSnapshotEntity.BusinessRejectionReason.valueOf(code); }
            catch(IllegalArgumentException unknown){throw schema(reason);}
        }
        DecodedSnapshotEntity.AcceptanceReceipt receipt = nullableAcceptanceReceipt(value, reason);
        String acceptanceMode = enumText(value, "acceptanceMode", ACCEPTANCE_MODES, reason);
        String evidenceRef = nullableText(value, "evidenceRef", reason);
        Instant observedAt = nullableInstant(value, "observedAt", reason);
        String dispatchPhase = enumText(value, "dispatchPhase", DISPATCH_PHASES, reason);
        Instant sendStartedAt = nullableInstant(value, "sendStartedAt", reason);

        boolean accepted = "ACCEPTED".equals(businessAcceptance);
        if (accepted) {
            if (receipt == null || dispatchId == null) throw schema(reason);
            if (!"SEND_STARTED".equals(dispatchPhase) && !"EVIDENCE_RECORDED".equals(dispatchPhase)) {
                throw schema(reason);
            }
            String expectedSource = switch (acceptanceMode) {
                case "TOOL_ACK" -> "TOOL_ACK";
                case "BOUNDARY_MANIFEST" -> "BOUNDARY_MANIFEST";
                case "RESTRICTED_TWO_TURN" -> "RESTRICTED_RECEIVE_TURN";
                default -> throw schema(reason);
            };
            if (!expectedSource.equals(receipt.source())) throw schema(reason);
        } else if (receipt != null) {
            throw schema(reason);
        }
        if ("NOT_CLAIMED".equals(dispatchPhase) || "CLAIMED".equals(dispatchPhase)) {
            if (sendStartedAt != null || nativeEvidence != null) throw schema(reason);
        } else if (sendStartedAt == null) {
            throw schema(reason);
        }
        if ("SEND_STARTED".equals(dispatchPhase) && nativeEvidence != null) throw schema(reason);
        if ("EVIDENCE_RECORDED".equals(dispatchPhase) && nativeEvidence == null) throw schema(reason);

        return new DecodedSnapshotEntity.Delivery(queueItemId, logicalMessageId, messageId, messageRevision,
            queueRevision, mailboxSeq, dispatchId, queueState, requestedMode, actualPath, targetTurnId,
            fallbackReason, nativeEvidence, businessAcceptance, rejection, receipt, acceptanceMode, evidenceRef,
            observedAt, dispatchPhase, sendStartedAt);
    }

    private static List<DecodedSnapshotEntity.Blocker> parseBlockers(JsonNode array, String reason) {
        List<DecodedSnapshotEntity.Blocker> blockers = new ArrayList<>();
        for (JsonNode item : array) {
            if (!item.isObject()) throw schema(reason);
            blockers.add(new DecodedSnapshotEntity.Blocker(
                text(item, "kind", reason),
                nullableText(item, "owner", reason),
                text(item, "scope", reason),
                nullableText(item, "reference", reason)));
        }
        return List.copyOf(blockers);
    }

    private static List<DecodedSnapshotEntity.AllowedAction> parseAllowedActions(JsonNode array, String reason) {
        List<DecodedSnapshotEntity.AllowedAction> actions = new ArrayList<>();
        for (JsonNode item : array) {
            if (!item.isObject()) throw schema(reason);
            String action = enumText(item, "action", ACTIONS, reason);
            boolean enabled = bool(item, "enabled", reason);
            String reasonCode = nullableText(item, "reasonCode", reason);
            long expectedRevision = seq(item, "expectedEntityRevision", reason);
            if (enabled && reasonCode != null) throw schema(reason);
            if (!enabled && reasonCode == null) throw schema(reason);
            actions.add(new DecodedSnapshotEntity.AllowedAction(action, enabled, reasonCode, expectedRevision));
        }
        return List.copyOf(actions);
    }

    private static DecodedSnapshotEntity.AcceptanceReceipt nullableAcceptanceReceipt(JsonNode parent,
                                                                                     String reason) {
        JsonNode value = required(parent, "acceptanceReceipt", reason);
        if (value.isNull()) return null;
        if (!value.isObject()) throw schema(reason);
        UUID messageId = uuid(value, "messageId", reason);
        long messageRevision = seq(value, "messageRevision", reason);
        UUID taskId = uuid(value, "taskId", reason);
        UUID attemptId = uuid(value, "attemptId", reason);
        long contractRevision = seq(value, "contractRevision", reason);
        String inputDigest = digest(value, "inputDigest", reason);
        long bindingGeneration = seq(value, "bindingGeneration", reason);
        Instant receivedAt = instant(value, "receivedAt", reason);
        String source = enumText(value, "source", ACCEPTANCE_SOURCES, reason);
        return new DecodedSnapshotEntity.AcceptanceReceipt(messageId, messageRevision, taskId, attemptId,
            contractRevision, inputDigest, bindingGeneration, receivedAt, source);
    }

    // --------------------------------------------------------------- Primitives

    private static void requireHash(byte[] bytes, String sha256) {
        requireHashShape(sha256);
        byte[] expected;
        try {
            expected = HexFormat.of().parseHex(sha256);
        } catch (IllegalArgumentException invalid) {
            throw corrupt(WorkflowDecodeReason.HASH_SHAPE);
        }
        byte[] actual;
        try {
            actual = MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException missing) {
            throw corrupt(WorkflowDecodeReason.UNREADABLE);
        }
        if (!MessageDigest.isEqual(expected, actual)) throw corrupt(WorkflowDecodeReason.HASH_MISMATCH);
    }

    private static void requireHashShape(String sha256) {
        if (sha256 == null || !sha256.matches("[0-9a-f]{64}")) {
            throw corrupt(WorkflowDecodeReason.HASH_SHAPE);
        }
    }

    private static String strictUtf8(byte[] bytes) {
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            return decoder.decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException invalid) {
            throw corrupt(WorkflowDecodeReason.UTF8_INVALID);
        }
    }

    private static JsonNode parseJsonObject(String json) {
        JsonNode root;
        try {
            root = JSON.readTree(json);
        } catch (RuntimeException invalid) {
            throw corrupt(WorkflowDecodeReason.JSON_INVALID);
        }
        if (root == null || !root.isObject()) throw corrupt(WorkflowDecodeReason.NOT_OBJECT);
        return root;
    }

    private static JsonNode required(JsonNode parent, String field, String reason) {
        JsonNode value = parent.get(field);
        if (value == null) throw schema(reason);
        return value;
    }

    private static JsonNode object(JsonNode parent, String field, String reason) {
        JsonNode value = required(parent, field, reason);
        if (!value.isObject()) throw schema(reason);
        return value;
    }

    private static JsonNode array(JsonNode parent, String field, String reason) {
        JsonNode value = required(parent, field, reason);
        if (!value.isArray()) throw schema(reason);
        return value;
    }

    private static String text(JsonNode parent, String field, String reason) {
        JsonNode value = required(parent, field, reason);
        if (!value.isString()) throw schema(reason);
        return textValue(value.asString(), reason);
    }

    private static String nullableText(JsonNode parent, String field, String reason) {
        JsonNode value = required(parent, field, reason);
        if (value.isNull()) return null;
        if (!value.isString()) throw schema(reason);
        return textValue(value.asString(), reason);
    }

    private static String enumText(JsonNode parent, String field, Set<String> allowed, String reason) {
        String value = text(parent, field, reason);
        if (!allowed.contains(value)) throw schema(reason);
        return value;
    }

    private static String nullableEnumText(JsonNode parent, String field, Set<String> allowed, String reason) {
        String value = nullableText(parent, field, reason);
        if (value != null && !allowed.contains(value)) throw schema(reason);
        return value;
    }

    private static UUID uuid(JsonNode parent, String field, String reason) {
        String value = text(parent, field, reason);
        return uuidValue(value, reason);
    }

    private static UUID nullableUuid(JsonNode parent, String field, String reason) {
        String value = nullableText(parent, field, reason);
        return value == null ? null : uuidValue(value, reason);
    }

    /**
     * Frozen {@code format: uuid} is the exact 8-4-4-4-12 textual form. JDK {@code UUID.fromString}
     * accepts shortened groups (for example {@code 1-1-1-1-1}); that normalization is not accepted here.
     * Uppercase and lowercase spellings remain equivalent once the structure is exact.
     */
    private static UUID uuidValue(String value, String reason) {
        if (!UUID_TEXT.matcher(value).matches()) throw schema(reason);
        UUID parsed = UUID.fromString(value);
        if (!parsed.toString().equalsIgnoreCase(value)) throw schema(reason);
        return parsed;
    }

    private static long seq(JsonNode parent, String field, String reason) {
        JsonNode value = required(parent, field, reason);
        if (!value.isString()) throw schema(reason);
        return seqValue(value.asString(), reason);
    }

    private static long seqValue(String value, String reason) {
        if (!value.matches("0|[1-9][0-9]{0,18}")) throw schema(reason);
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException overflow) {
            throw schema(reason);
        }
    }

    private static Instant instant(JsonNode parent, String field, String reason) {
        String value = text(parent, field, reason);
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException invalid) {
            throw schema(reason);
        }
    }

    private static Instant nullableInstant(JsonNode parent, String field, String reason) {
        String value = nullableText(parent, field, reason);
        if (value == null) return null;
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException invalid) {
            throw schema(reason);
        }
    }

    private static boolean bool(JsonNode parent, String field, String reason) {
        JsonNode value = required(parent, field, reason);
        if (!value.isBoolean()) throw schema(reason);
        return value.booleanValue();
    }

    private static int nonNegativeInt(JsonNode parent, String field, String reason) {
        JsonNode value = required(parent, field, reason);
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < 0) throw schema(reason);
        return value.intValue();
    }

    private static List<String> stringArray(JsonNode parent, String field, String reason) {
        JsonNode value = array(parent, field, reason);
        List<String> values = new ArrayList<>();
        for (JsonNode item : value) {
            if (!item.isString()) throw schema(reason);
            values.add(textValue(item.asString(), reason));
        }
        return List.copyOf(values);
    }

    private static Map<String, DecodedJsonValue> openProperties(JsonNode object, Set<String> knownFields) {
        Map<String, DecodedJsonValue> open = new LinkedHashMap<>();
        for (String name : object.propertyNames()) {
            if (!knownFields.contains(name)) open.put(name, DecodedJsonValue.of(object.get(name)));
        }
        return open;
    }

    private static String digest(JsonNode parent, String field, String reason) {
        String value = text(parent, field, reason);
        if (!value.matches("sha256:[0-9a-f]{64}")) throw schema(reason);
        return value;
    }

    private static String textValue(String value, String reason) {
        int codePoints = value.codePointCount(0, value.length());
        if (codePoints < 1 || codePoints > MAX_TEXT_CODE_POINTS) throw schema(reason);
        return value;
    }

    private static String columnText(String value, String reason) {
        return textValue(value, reason);
    }

    private static String columnEnum(String value, Set<String> allowed, String reason) {
        String checked = textValue(value, reason);
        if (!allowed.contains(checked)) throw schema(reason);
        return checked;
    }

    private static SchemaFault schema(String reason) {
        return new SchemaFault(reason);
    }

    private static CorruptFault corrupt(String reason) {
        return new CorruptFault(reason);
    }

    private static final class SchemaFault extends RuntimeException {
        private final String reason;

        SchemaFault(String reason) {
            super(reason, null, false, false);
            this.reason = reason;
        }
    }

    private static final class CorruptFault extends RuntimeException {
        private final String reason;

        CorruptFault(String reason) {
            super(reason, null, false, false);
            this.reason = reason;
        }
    }
}
