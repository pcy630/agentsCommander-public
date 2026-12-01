package dev.agentsmaster.web.workflow;

import dev.agentsmaster.persistence.workflow.representation.ExpectedWorkflowScope;
import dev.agentsmaster.persistence.workflow.representation.RawEventStorageRow;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

/** Fixed schema-v1 event fixtures for the six supported full-entity kinds and conservative rejects. */
class WorkflowReadEventDecoderTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final UUID HOST = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID PROJECT = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final UUID WORKFLOW = UUID.fromString("33333333-3333-4333-8333-333333333333");

    @Test
    void decodesAllSixSupportedKindsFromFixedPayloads() {
        Map<String, String> files = Map.of(
            "WORKFLOW", "valid-workflow.json",
            "TASK", "valid-task.json",
            "ATTEMPT", "valid-attempt.json",
            "BINDING", "valid-binding.json",
            "PROFILE", "valid-profile.json",
            "DELIVERY", "valid-delivery.json");
        for (Map.Entry<String, String> entry : files.entrySet()) {
            JsonNode root = fixture(entry.getValue());
            WorkflowDtos.WorkflowEvent event = WorkflowEventDecoder.decode(eventRow(root), scope());
            assertEquals(1, event.schemaVersion());
            assertEquals(HOST, event.hostId());
            assertEquals(WORKFLOW, event.workflowId());
            assertEquals(root.path("eventId").asString(), event.eventId().toString());
            assertEquals(root.path("workflowSeq").asString(), event.workflowSeq().value());
            assertEquals(entry.getKey(), event.entity().kind());
        }
    }

    @Test
    void acceptsSchemaLegalEdgeTabAndOpenProfileExtensions() {
        JsonNode root = fixture("valid-profile-schema-extension.json");
        WorkflowDtos.WorkflowEvent event = WorkflowEventDecoder.decode(eventRow(root), scope());
        WorkflowDtos.ProfileSnapshot profile = ((WorkflowDtos.ProfileEntity) event.entity()).value();
        assertEquals("\t", profile.harness());
        assertEquals(" ", profile.harnessVersion());
        assertEquals("\t", profile.model());
        assertEquals(" ", profile.facts().getFirst().field());
        assertEquals(" ", profile.capabilityEvidenceRefs().getFirst());
    }

    @Test
    void onlySpaceRootIsSchemaInvalidRatherThanSilentlyTrimmed() {
        JsonNode root = fixture("valid-profile-schema-extension.json");
        JsonNode value = root.path("entity").path("value");
        ((tools.jackson.databind.node.ObjectNode) value).put("harness", " ");
        RawEventStorageRow row = new RawEventStorageRow(WORKFLOW, 18L,
            UUID.fromString(root.path("eventId").asString()),
            UUID.fromString(root.path("causationId").asString()),
            Instant.parse(root.path("occurredAt").asString()), "JSONB_V1", null, root.toString(), null, null);
        assertThrows(WorkflowReadService.StorageFailure.class, () -> WorkflowEventDecoder.decode(row, scope()));
    }

    @Test
    void preservesPersistedDeliveryAcceptanceInsteadOfDefaultingToPending() {
        JsonNode root = fixture("valid-delivery-accepted.json");
        WorkflowDtos.WorkflowEvent event = WorkflowEventDecoder.decode(eventRow(root), scope());
        WorkflowDtos.Delivery delivery = ((WorkflowDtos.DeliveryEntity) event.entity()).value();
        assertEquals(WorkflowDtos.BusinessAcceptance.ACCEPTED, delivery.businessAcceptance());
        assertEquals(WorkflowDtos.DispatchPhase.EVIDENCE_RECORDED, delivery.dispatchPhase());
        assertEquals(WorkflowDtos.NativeEvidence.NATIVE_ACK, delivery.nativeEvidence());
        assertEquals(UUID.fromString("dddddddd-dddd-4ddd-8ddd-dddddddddddd"), delivery.dispatchId());
        assertNotNull(delivery.acceptanceReceipt());
        assertEquals(WorkflowDtos.AcceptanceSource.TOOL_ACK, delivery.acceptanceReceipt().source());
        assertEquals("0", delivery.messageRevision().value());
    }

    @Test
    void deliveryWirePreservesLegacyShapeAndOnlyPublishesRecordedRejections() {
        JsonNode root=fixture("valid-delivery-accepted.json");
        var value=(tools.jackson.databind.node.ObjectNode)root.path("entity").path("value");
        var visible=WorkflowEventDecoder.decode(eventRow(root),scope());
        assertFalse(JSON.readTree(JSON.writeValueAsBytes(visible)).path("entity").path("value").has("businessRejectionReason"));
        value.put("businessRejectionReason","ARTIFACT_FILE_MISSING");
        assertThrows(WorkflowReadService.StorageFailure.class,()->WorkflowEventDecoder.decode(eventRow(root),scope()));
        value.put("businessAcceptance","REJECTED").putNull("acceptanceReceipt");
        visible=WorkflowEventDecoder.decode(eventRow(root),scope());
        var wire=JSON.readTree(JSON.writeValueAsBytes(visible)).path("entity").path("value");
        assertEquals("ARTIFACT_FILE_MISSING",wire.path("businessRejectionReason").stringValue());
        assertEquals("NATIVE_ACK",wire.path("nativeEvidence").stringValue());
        value.put("businessRejectionReason","UNRECOGNIZED");
        assertThrows(WorkflowReadService.StorageFailure.class,()->WorkflowEventDecoder.decode(eventRow(root),scope()));
    }

    @Test
    void decodesStrictUtf8BytesProfileEventThroughTheSameEntry() {
        JsonNode root = fixture("valid-profile.json");
        byte[] bytes = root.toString().getBytes(StandardCharsets.UTF_8);
        RawEventStorageRow row = new RawEventStorageRow(WORKFLOW, 14L,
            UUID.fromString(root.path("eventId").asString()),
            UUID.fromString(root.path("causationId").asString()),
            Instant.parse(root.path("occurredAt").asString()), "UTF8_JSON_V1", "PROFILE", null,
            bytes, hash(bytes));

        WorkflowDtos.WorkflowEvent event = WorkflowEventDecoder.decode(row, scope());
        WorkflowDtos.ProfileSnapshot profile = ((WorkflowDtos.ProfileEntity) event.entity()).value();
        assertEquals("fixture", profile.harness());
        assertEquals(WorkflowDtos.AcceptanceMode.TOOL_ACK, profile.acceptanceMode());
    }

    @Test
    void rejectsIdentityMismatchAndUnknownSchemaWithoutApplyingTheEvent() {
        assertRejected("invalid-event-id.json", identityRow("invalid-event-id.json", "valid-delivery.json"));
        assertRejected("invalid-causation-id.json", identityRow("invalid-causation-id.json", "valid-delivery.json"));
        assertRejected("invalid-occurred-at.json", identityRow("invalid-occurred-at.json", "valid-profile.json"));
        assertRejected("invalid-sequence.json", identityRow("invalid-sequence.json", "valid-binding.json"));
        assertRejected("invalid-task-scope.json", identityRow("invalid-task-scope.json", "valid-task.json"));
        assertRejected("invalid-workflow-project-scope.json", identityRow("invalid-workflow-project-scope.json", "valid-workflow.json"));
        assertRejected("invalid-schema-version.json", identityRow("invalid-schema-version.json", "valid-workflow.json"));
        assertRejected("invalid-event-type.json", identityRow("invalid-event-type.json", "valid-workflow.json"));
        assertRejected("invalid-missing-entity.json", identityRow("invalid-missing-entity.json", "valid-workflow.json"));
        assertRejected("invalid-unknown-kind.json", identityRow("invalid-unknown-kind.json", "valid-workflow.json"));
        assertRejected("invalid-seq-number.json", identityRow("invalid-seq-number.json", "valid-delivery.json"));
    }

    @Test
    void supportsNullAndUuidTurnAndWritesRequiredNullMember() {
        var root=fixture("unsupported-turn.json");
        var event=WorkflowEventDecoder.decode(eventRow(root),scope());
        var turn=assertInstanceOf(WorkflowDtos.TurnEntity.class,event.entity()).value();
        assertNull(turn.runId());
        var wire=JSON.readTree(JSON.writeValueAsBytes(event));
        var value=wire.path("entity").path("value");
        assertTrue(value.has("runId"));
        assertTrue(value.path("runId").isNull());
        var id=UUID.randomUUID();
        ((tools.jackson.databind.node.ObjectNode)root.path("entity").path("value")).put("runId",id.toString());
        var withRun=WorkflowEventDecoder.decode(eventRow(root),scope());
        assertEquals(id,assertInstanceOf(WorkflowDtos.TurnEntity.class,withRun.entity()).value().runId());
        assertEquals(id.toString(),JSON.readTree(JSON.writeValueAsBytes(withRun)).path("entity").path("value").path("runId").asString());
    }

    @Test
    void distinguishesIllegalKnownTurnAndUnknownKindAtReadBoundary() {
        for (String invalid : List.of("missing","number","malformed","empty")) {
            var root=fixture("unsupported-turn.json");
            var v=(tools.jackson.databind.node.ObjectNode)root.path("entity").path("value");
            switch (invalid) {
                case "missing" -> v.remove("runId");
                case "number" -> v.put("runId",1);
                case "malformed" -> v.put("runId","1-2-3-4-5");
                case "empty" -> ((tools.jackson.databind.node.ObjectNode)root.path("entity")).set("value",JSON.createObjectNode());
            }
            assertTrue(assertThrows(WorkflowReadService.StorageFailure.class,
                ()->WorkflowEventDecoder.decode(eventRow(root),scope()),invalid).getMessage().endsWith("ATTEMPT_SCHEMA"));
        }
        var unknown=fixture("unsupported-turn.json");
        ((tools.jackson.databind.node.ObjectNode)unknown.path("entity")).put("kind","UNKNOWN_ENTITY");
        assertTrue(assertThrows(WorkflowReadService.StorageFailure.class,
            ()->WorkflowEventDecoder.decode(eventRow(unknown),scope())).getMessage().endsWith("KIND_UNKNOWN"));
    }

    private static void assertRejected(String fixture, RawEventStorageRow row) {
        WorkflowReadService.StorageFailure failure = assertThrows(WorkflowReadService.StorageFailure.class,
            () -> WorkflowEventDecoder.decode(row, scope()), fixture);
        assertFalse(failure.getMessage().isBlank(), fixture);
    }

    private static ExpectedWorkflowScope scope() {
        return new ExpectedWorkflowScope(HOST, PROJECT, WORKFLOW);
    }

    private static RawEventStorageRow baseRow(String fixture) {
        return eventRow(fixture(fixture));
    }

    private static RawEventStorageRow identityRow(String payloadFixture, String identityFixture) {
        JsonNode payload = fixture(payloadFixture);
        JsonNode identity = fixture(identityFixture);
        UUID causation = identity.path("causationId").isNull() ? null
            : UUID.fromString(identity.path("causationId").asString());
        return new RawEventStorageRow(WORKFLOW, Long.parseLong(identity.path("workflowSeq").asString()),
            UUID.fromString(identity.path("eventId").asString()), causation, Instant.parse(identity.path("occurredAt").asString()),
            "JSONB_V1", null, payload.toString(), null, null);
    }

    private static RawEventStorageRow eventRow(JsonNode root) {
        UUID causation = root.path("causationId").isNull() ? null
            : UUID.fromString(root.path("causationId").asString());
        return new RawEventStorageRow(WORKFLOW, Long.parseLong(root.path("workflowSeq").asString()),
            UUID.fromString(root.path("eventId").asString()), causation, Instant.parse(root.path("occurredAt").asString()),
            "JSONB_V1", null, root.toString(), null, null);
    }

    private static JsonNode fixture(String name) {
        String path = "/be110-read-v2/events/" + name;
        try (InputStream input = WorkflowReadEventDecoderTest.class.getResourceAsStream(path)) {
            assertNotNull(input, path);
            return JSON.readTree(new String(input.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException failure) {
            throw new AssertionError("cannot read " + path, failure);
        }
    }

    private static String hash(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception failure) {
            throw new AssertionError(failure);
        }
    }
}
