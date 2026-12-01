package dev.agentsmaster.persistence.workflow.representation;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Producer unit matrix for the frozen B-04 raw decoder. No PG/HTTP is exercised here; the independent
 * runtime QA is a separate tester deliverable.
 *
 * <p>Every failure assertion fixes the exact result type (SchemaInvalid vs CorruptStorage) and the
 * reason code; a generic "some failure" check would not prove the caller-mapping split.
 */
class FrozenWorkflowRepresentationDecoderTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    /** Independent exact oracle: parses from the original text, never from a decoded DoubleNode. */
    private static final JsonMapper EXACT = JsonMapper.builder()
        .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
    private static final UUID HOST = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID PROJECT = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final UUID WORKFLOW = UUID.fromString("33333333-3333-4333-8333-333333333333");
    private static final UUID PROFILE = UUID.fromString("77777777-7777-4777-8777-777777777777");
    private static final UUID HEX_PROFILE = UUID.fromString("abcdef01-2345-4abc-8def-0123456789ab");
    private static final UUID EVENT_15 = UUID.fromString("e0000000-0000-4000-8000-000000000015");
    private static final UUID EVENT_16 = UUID.fromString("e0000000-0000-4000-8000-000000000016");
    private static final UUID EVENT_17 = UUID.fromString("e0000000-0000-4000-8000-000000000017");
    private static final UUID EVENT_18 = UUID.fromString("e0000000-0000-4000-8000-000000000018");
    private static final UUID CAUSE_15 = UUID.fromString("c0000000-0000-4000-8000-000000000015");
    private static final UUID CAUSE_16 = UUID.fromString("c0000000-0000-4000-8000-000000000016");
    private static final UUID CAUSE_17 = UUID.fromString("c0000000-0000-4000-8000-000000000017");
    private static final UUID CAUSE_18 = UUID.fromString("c0000000-0000-4000-8000-000000000018");
    private static final Instant AT = Instant.parse("2026-11-07T10:00:00Z");

    private final FrozenWorkflowRepresentationDecoder decoder = new FrozenWorkflowRepresentationDecoder();

    // -------------------------------------------------------------- Profile JSONB

    @Test
    void jsonbProfileAcceptsLegalEdgeTabAndNullHarnessVersion() {
        RawProfileStorageRow row = new RawProfileStorageRow(PROFILE, WORKFLOW, "JSONB_V1",
            "\t", null, "\tmodel", "TOOL_ACK", factsJson(), null, null);

        ProfileDecodeResult.Valid valid = assertInstanceOf(ProfileDecodeResult.Valid.class,
            decoder.decodeProfile(row, scope()));
        ValidJsonbProfile value = assertInstanceOf(ValidJsonbProfile.class, valid.value());
        assertEquals("JSONB_V1", value.representation());
        assertEquals("\t", value.value().harness());
        assertNull(value.value().harnessVersion());
        assertEquals("\tmodel", value.value().model());
        assertEquals("TOOL_ACK", value.value().acceptanceMode());
        assertEquals(1, value.value().facts().size());
    }

    @Test
    void jsonbProfileRejectsSpaceOnlyRootButKeepsEmbeddedValues() {
        RawProfileStorageRow harness = new RawProfileStorageRow(PROFILE, WORKFLOW, "JSONB_V1",
            " ", null, "model", "TOOL_ACK", factsJson(), null, null);
        RawProfileStorageRow model = new RawProfileStorageRow(PROFILE, WORKFLOW, "JSONB_V1",
            "harness", null, " ", "TOOL_ACK", factsJson(), null, null);

        assertSchemaInvalid(WorkflowDecodeReason.PROFILE_ROOT_BTRIM,
            decoder.decodeProfile(harness, scope()));
        assertSchemaInvalid(WorkflowDecodeReason.PROFILE_ROOT_BTRIM,
            decoder.decodeProfile(model, scope()));
    }

    @Test
    void jsonbProfileRejectsSchemaInvalidDecodableJson() {
        RawProfileStorageRow missingFacts = new RawProfileStorageRow(PROFILE, WORKFLOW, "JSONB_V1",
            "h", null, "m", "TOOL_ACK", "{\"capabilityEvidenceRefs\":[]}", null, null);
        RawProfileStorageRow badMode = new RawProfileStorageRow(PROFILE, WORKFLOW, "JSONB_V1",
            "h", null, "m", "BOGUS", factsJson(), null, null);

        assertSchemaInvalid(WorkflowDecodeReason.PROFILE_SCHEMA,
            decoder.decodeProfile(missingFacts, scope()));
        assertSchemaInvalid(WorkflowDecodeReason.PROFILE_SCHEMA,
            decoder.decodeProfile(badMode, scope()));
    }

    @Test
    void jsonbProfileRejectsBothBranchesAndMalformedFacts() {
        RawProfileStorageRow both = new RawProfileStorageRow(PROFILE, WORKFLOW, "JSONB_V1",
            "h", null, "m", "TOOL_ACK", factsJson(), new byte[]{1}, hash(new byte[]{1}));
        RawProfileStorageRow malformed = new RawProfileStorageRow(PROFILE, WORKFLOW, "JSONB_V1",
            "h", null, "m", "TOOL_ACK", "{not json", null, null);

        assertCorrupt(WorkflowDecodeReason.PROFILE_BOTH_BRANCHES, decoder.decodeProfile(both, scope()));
        assertCorrupt(WorkflowDecodeReason.JSON_INVALID, decoder.decodeProfile(malformed, scope()));
    }

    // --------------------------------------------------------------- Profile UTF8

    @Test
    void utf8ProfilePreservesEmbeddedNul() {
        String json = profileValue("\t", null, "m" + (char) 0 + "odel");
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        RawProfileStorageRow row = new RawProfileStorageRow(PROFILE, WORKFLOW, "UTF8_JSON_V1",
            null, null, null, null, null, bytes, hash(bytes));

        ProfileDecodeResult.Valid valid = assertInstanceOf(ProfileDecodeResult.Valid.class,
            decoder.decodeProfile(row, scope()));
        ValidUtf8Profile value = assertInstanceOf(ValidUtf8Profile.class, valid.value());
        assertEquals("UTF8_JSON_V1", value.representation());
        assertEquals("m" + (char) 0 + "odel", value.value().model());
        assertEquals("\t", value.value().harness());
        assertEquals("f" + (char) 0, value.value().facts().getFirst().field());
    }

    @Test
    void utf8ProfileRejectsExactByteDefects() {
        String json = profileValue("h", null, "m");
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        RawProfileStorageRow wrongHash = new RawProfileStorageRow(PROFILE, WORKFLOW, "UTF8_JSON_V1",
            null, null, null, null, null, bytes, hash(new byte[]{1}));
        RawProfileStorageRow malformed = new RawProfileStorageRow(PROFILE, WORKFLOW, "UTF8_JSON_V1",
            null, null, null, null, null, new byte[]{(byte) 0xC3, 0x28}, hash(new byte[]{(byte) 0xC3, 0x28}));
        RawProfileStorageRow uppercase = new RawProfileStorageRow(PROFILE, WORKFLOW, "UTF8_JSON_V1",
            null, null, null, null, null, bytes, hash(bytes).toUpperCase());
        RawProfileStorageRow empty = new RawProfileStorageRow(PROFILE, WORKFLOW, "UTF8_JSON_V1",
            null, null, null, null, null, new byte[0], hash(new byte[0]));
        RawProfileStorageRow both = new RawProfileStorageRow(PROFILE, WORKFLOW, "UTF8_JSON_V1",
            "h", null, null, null, null, bytes, hash(bytes));

        assertCorrupt(WorkflowDecodeReason.HASH_MISMATCH, decoder.decodeProfile(wrongHash, scope()));
        assertCorrupt(WorkflowDecodeReason.UTF8_INVALID, decoder.decodeProfile(malformed, scope()));
        assertCorrupt(WorkflowDecodeReason.HASH_SHAPE, decoder.decodeProfile(uppercase, scope()));
        assertCorrupt(WorkflowDecodeReason.PROFILE_BYTES_EMPTY, decoder.decodeProfile(empty, scope()));
        assertCorrupt(WorkflowDecodeReason.PROFILE_BOTH_BRANCHES, decoder.decodeProfile(both, scope()));
    }

    @Test
    void utf8ProfileRejectsStructuralIdMismatchAsCorruptNotSchema() {
        String json = profileValue("h", null, "m").replace(PROFILE.toString(),
            "99999999-9999-4999-8999-999999999999");
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        RawProfileStorageRow row = new RawProfileStorageRow(PROFILE, WORKFLOW, "UTF8_JSON_V1",
            null, null, null, null, null, bytes, hash(bytes));

        assertCorrupt(WorkflowDecodeReason.PROFILE_ID_MISMATCH, decoder.decodeProfile(row, scope()));
    }

    // ------------------------------------------------------------ Open content

    @Test
    void validProfileCarriesCompleteOpenContentForWriterGeneration() {
        String facts = """
            {"facts":[{"field":"f","requested":null,"observed":null,"applied":null,"unknown":false,
                       "evidenceRefs":["e"],
                       "factExtension":{"nested":["x\\u0000y",null,1],"flag":true}}],
             "capabilityEvidenceRefs":["e"],
             "snapshotExtension":{"openNul":"a\\u0000b","openWhitespace":" \\t ","n":1.0,
                                  "nested":{"empty":[]}}}
            """;
        RawProfileStorageRow row = new RawProfileStorageRow(PROFILE, WORKFLOW, "JSONB_V1",
            "harness", null, "model", "TOOL_ACK", facts, null, null);

        ProfileDecodeResult.Valid valid = assertInstanceOf(ProfileDecodeResult.Valid.class,
            decoder.decodeProfile(row, scope()));
        DecodedProfileSnapshot profile = valid.value().value();

        DecodedJsonValue.ObjectValue rootExtension = assertInstanceOf(DecodedJsonValue.ObjectValue.class,
            profile.additionalProperties().get("snapshotExtension"));
        assertEquals("a" + (char) 0 + "b",
            assertInstanceOf(DecodedJsonValue.TextValue.class, rootExtension.fields().get("openNul")).value());
        assertEquals(" \t ",
            assertInstanceOf(DecodedJsonValue.TextValue.class,
                rootExtension.fields().get("openWhitespace")).value());

        DecodedJsonValue.ObjectValue factExtension = assertInstanceOf(DecodedJsonValue.ObjectValue.class,
            profile.facts().getFirst().additionalProperties().get("factExtension"));
        DecodedJsonValue.ArrayValue nested = assertInstanceOf(DecodedJsonValue.ArrayValue.class,
            factExtension.fields().get("nested"));
        assertEquals("x" + (char) 0 + "y",
            assertInstanceOf(DecodedJsonValue.TextValue.class, nested.items().getFirst()).value());
        assertInstanceOf(DecodedJsonValue.NullValue.class, nested.items().get(1));

        // The same validated value generates the complete ProfileSnapshot JSON, including NUL content.
        String generated = profile.toProfileJson();
        JsonNode parsed = JSON.readTree(generated);
        assertEquals("a" + (char) 0 + "b", parsed.path("snapshotExtension").path("openNul").asString());
        assertEquals(" \t ", parsed.path("snapshotExtension").path("openWhitespace").asString());
        assertEquals("x" + (char) 0 + "y",
            parsed.path("facts").get(0).path("factExtension").path("nested").get(0).asString());

        // Bytes generated from that same value decode back to an equal neutral profile.
        byte[] generatedBytes = generated.getBytes(StandardCharsets.UTF_8);
        RawProfileStorageRow bytesRow = new RawProfileStorageRow(PROFILE, WORKFLOW, "UTF8_JSON_V1",
            null, null, null, null, null, generatedBytes, hash(generatedBytes));
        ProfileDecodeResult.Valid bytesValid = assertInstanceOf(ProfileDecodeResult.Valid.class,
            decoder.decodeProfile(bytesRow, scope()));
        assertEquals(profile, bytesValid.value().value());

        // The legacy container regenerated from the same value also round-trips losslessly.
        RawProfileStorageRow legacy = new RawProfileStorageRow(PROFILE, WORKFLOW, "JSONB_V1",
            "harness", null, "model", "TOOL_ACK", profile.sanitizedFactsJson(), null, null);
        ProfileDecodeResult.Valid legacyValid = assertInstanceOf(ProfileDecodeResult.Valid.class,
            decoder.decodeProfile(legacy, scope()));
        assertEquals(profile, legacyValid.value().value());

        // A complete PROFILE event carries the same open content through the shared event entry.
        String event = envelope(EVENT_18, HOST, WORKFLOW, 18, CAUSE_18, AT, "PROFILE", generated);
        EventDecodeResult.Valid eventValid = assertInstanceOf(EventDecodeResult.Valid.class,
            decoder.decodeEvent(jsonbRow(18, EVENT_18, CAUSE_18, AT, event), scope()));
        DecodedSnapshotEntity.Profile eventProfile = assertInstanceOf(DecodedSnapshotEntity.Profile.class,
            eventValid.value().value().entity());
        assertEquals(profile, eventProfile.value());
    }

    @Test
    void legacyContainerCannotShadowStructuralFields() {
        for (String reserved : new String[]{"profileSnapshotId", "harness", "harnessVersion", "model",
            "acceptanceMode"}) {
            String facts = """
                {"facts":[],"capabilityEvidenceRefs":[],"%s":"override"}
                """.formatted(reserved);
            RawProfileStorageRow row = new RawProfileStorageRow(PROFILE, WORKFLOW, "JSONB_V1",
                "real-harness", null, "real-model", "TOOL_ACK", facts, null, null);
            assertSchemaInvalid(WorkflowDecodeReason.PROFILE_RESERVED_FIELD,
                decoder.decodeProfile(row, scope()));
        }
    }

    @Test
    void openDecimalContentKeepsOriginalTokenPrecision() {
        String facts = """
            {"facts":[{"field":"f","requested":null,"observed":null,"applied":null,"unknown":false,
                       "evidenceRefs":[],"factExtension":{"nested":{"values":[1.00000000000000002,2]}}}],
             "capabilityEvidenceRefs":[],
             "rootExtension":{"amount":1.00000000000000001}}
            """;
        RawProfileStorageRow row = new RawProfileStorageRow(PROFILE, WORKFLOW, "JSONB_V1",
            "h", null, "m", "TOOL_ACK", facts, null, null);
        ProfileDecodeResult.Valid valid = assertInstanceOf(ProfileDecodeResult.Valid.class,
            decoder.decodeProfile(row, scope()));
        DecodedProfileSnapshot profile = valid.value().value();

        DecodedJsonValue.ObjectValue root = assertInstanceOf(DecodedJsonValue.ObjectValue.class,
            profile.additionalProperties().get("rootExtension"));
        DecodedJsonValue.NumberValue amount = assertInstanceOf(DecodedJsonValue.NumberValue.class,
            root.fields().get("amount"));
        assertEquals(0, amount.value().compareTo(new BigDecimal("1.00000000000000001")));
        assertTrue(amount.value().compareTo(new BigDecimal("1.0")) != 0, "must not round to 1.0");

        DecodedJsonValue.ObjectValue factExtension = assertInstanceOf(DecodedJsonValue.ObjectValue.class,
            profile.facts().getFirst().additionalProperties().get("factExtension"));
        DecodedJsonValue.ObjectValue nested = assertInstanceOf(DecodedJsonValue.ObjectValue.class,
            factExtension.fields().get("nested"));
        DecodedJsonValue.ArrayValue values = assertInstanceOf(DecodedJsonValue.ArrayValue.class,
            nested.fields().get("values"));
        assertEquals(0, ((DecodedJsonValue.NumberValue) values.items().getFirst()).value()
            .compareTo(new BigDecimal("1.00000000000000002")));

        // Independent exact oracle parses the generated JSON text; no already-rounded decoded value is used.
        JsonNode generated = EXACT.readTree(profile.toProfileJson());
        assertEquals(0, generated.path("rootExtension").path("amount").decimalValue()
            .compareTo(new BigDecimal("1.00000000000000001")));
        assertTrue(generated.path("rootExtension").path("amount").decimalValue()
            .compareTo(new BigDecimal("1.0")) != 0);
        assertEquals(0, generated.path("facts").get(0).path("factExtension").path("nested")
            .path("values").get(0).decimalValue().compareTo(new BigDecimal("1.00000000000000002")));
        JsonNode generatedContainer = EXACT.readTree(profile.sanitizedFactsJson());
        assertEquals(0, generatedContainer.path("rootExtension").path("amount").decimalValue()
            .compareTo(new BigDecimal("1.00000000000000001")));
    }

    // ------------------------------------------------------------------- Events

    @Test
    void jsonbDeliveryEventIsAValidPositive() {
        String json = envelope(EVENT_15, HOST, WORKFLOW, 15, CAUSE_15, AT, "DELIVERY", pendingDelivery());
        EventDecodeResult.Valid valid = assertInstanceOf(EventDecodeResult.Valid.class,
            decoder.decodeEvent(jsonbRow(15, EVENT_15, CAUSE_15, AT, json), scope()));
        ValidJsonbEvent value = assertInstanceOf(ValidJsonbEvent.class, valid.value());
        assertEquals("JSONB_V1", value.payloadFormat());
        assertNull(value.payloadEntityKind());
        DecodedSnapshotEntity.Delivery delivery = assertInstanceOf(DecodedSnapshotEntity.Delivery.class,
            value.value().entity());
        assertEquals("PENDING", delivery.businessAcceptance());
        assertNull(delivery.acceptanceReceipt());
        assertEquals(15, value.value().workflowSeq());
    }

    @Test
    void rejectedDeliveryReadsItsFrozenReasonAndKeepsLegacyAbsence() {
        String original=pendingDelivery().replace("PENDING","REJECTED");
        for(var reason:DecodedSnapshotEntity.BusinessRejectionReason.values()){
            String field="\"businessRejectionReason\":\""+reason.name()+"\",";
            String json=envelope(EVENT_15,HOST,WORKFLOW,15,CAUSE_15,AT,"DELIVERY",original.replace("{","{"+field));
            var valid=assertInstanceOf(EventDecodeResult.Valid.class,decoder.decodeEvent(jsonbRow(15,EVENT_15,CAUSE_15,AT,json),scope()));
            var delivery=assertInstanceOf(DecodedSnapshotEntity.Delivery.class,valid.value().value().entity());
            assertEquals(reason,delivery.businessRejectionReason());
            assertNull(delivery.acceptanceReceipt());
        }
        String json=envelope(EVENT_15,HOST,WORKFLOW,15,CAUSE_15,AT,"DELIVERY",original);
        var legacy=assertInstanceOf(EventDecodeResult.Valid.class,decoder.decodeEvent(jsonbRow(15,EVENT_15,CAUSE_15,AT,json),scope()));
        assertNull(assertInstanceOf(DecodedSnapshotEntity.Delivery.class,legacy.value().value().entity()).businessRejectionReason());
    }

    @Test
    void jsonbAcceptedDeliveryKeepsPersistedAcceptanceReceipt() {
        String json = envelope(EVENT_17, HOST, WORKFLOW, 17, CAUSE_17, AT, "DELIVERY", acceptedDelivery());
        EventDecodeResult.Valid valid = assertInstanceOf(EventDecodeResult.Valid.class,
            decoder.decodeEvent(jsonbRow(17, EVENT_17, CAUSE_17, AT, json), scope()));
        DecodedSnapshotEntity.Delivery delivery = assertInstanceOf(DecodedSnapshotEntity.Delivery.class,
            valid.value().value().entity());
        assertEquals("ACCEPTED", delivery.businessAcceptance());
        assertEquals("TOOL_ACK", delivery.acceptanceMode());
        assertEquals("EVIDENCE_RECORDED", delivery.dispatchPhase());
        assertEquals("NATIVE_ACK", delivery.nativeEvidence());
        assertEquals("TOOL_ACK", delivery.acceptanceReceipt().source());
        assertEquals(0, delivery.messageRevision());
    }

    @Test
    void bytesProfileEventIsAValidPositiveAndPreservesNul() {
        String json = envelope(EVENT_16, HOST, WORKFLOW, 16, CAUSE_16, AT, "PROFILE",
            profileValueFor(PROFILE.toString(), "\t", null, "m" + (char) 0 + "odel"));
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        RawEventStorageRow row = new RawEventStorageRow(WORKFLOW, 16, EVENT_16, CAUSE_16, AT,
            "UTF8_JSON_V1", "PROFILE", null, bytes, hash(bytes));

        EventDecodeResult.Valid valid = assertInstanceOf(EventDecodeResult.Valid.class,
            decoder.decodeEvent(row, scope()));
        ValidProfileUtf8Event value = assertInstanceOf(ValidProfileUtf8Event.class, valid.value());
        assertEquals("UTF8_JSON_V1", value.payloadFormat());
        assertEquals("PROFILE", value.payloadEntityKind());
        DecodedSnapshotEntity.Profile profile = assertInstanceOf(DecodedSnapshotEntity.Profile.class,
            value.value().entity());
        assertEquals("m" + (char) 0 + "odel", profile.value().model());
        assertNotNull(profile.value().toProfileJson());
    }

    @Test
    void eventRawBranchShapeIsRejectedBeforeTypedValues() {
        String json = envelope(EVENT_16, HOST, WORKFLOW, 16, CAUSE_16, AT, "PROFILE",
            profileValueFor(PROFILE.toString(), "h", null, "m"));
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);

        assertCorrupt(WorkflowDecodeReason.KIND_NOT_NULL,
            decoder.decodeEvent(new RawEventStorageRow(WORKFLOW, 16, EVENT_16, CAUSE_16, AT,
                "JSONB_V1", "PROFILE", json, null, null), scope()));
        assertCorrupt(WorkflowDecodeReason.KIND_NULL,
            decoder.decodeEvent(new RawEventStorageRow(WORKFLOW, 16, EVENT_16, CAUSE_16, AT,
                "UTF8_JSON_V1", null, null, bytes, hash(bytes)), scope()));
        assertCorrupt(WorkflowDecodeReason.KIND_NOT_PROFILE,
            decoder.decodeEvent(new RawEventStorageRow(WORKFLOW, 16, EVENT_16, CAUSE_16, AT,
                "UTF8_JSON_V1", "DELIVERY", null, bytes, hash(bytes)), scope()));
        assertCorrupt(WorkflowDecodeReason.EVENT_BOTH_BRANCHES,
            decoder.decodeEvent(new RawEventStorageRow(WORKFLOW, 16, EVENT_16, CAUSE_16, AT,
                "JSONB_V1", null, json, bytes, hash(bytes)), scope()));
        assertCorrupt(WorkflowDecodeReason.PAYLOAD_FORMAT_UNKNOWN,
            decoder.decodeEvent(new RawEventStorageRow(WORKFLOW, 16, EVENT_16, CAUSE_16, AT,
                "OTHER", null, json, null, null), scope()));
    }

    @Test
    void eventEnvelopeIdentityIsCheckedAgainstRawRowAndExpectedScope() {
        String json = envelope(EVENT_16, HOST, WORKFLOW, 16, CAUSE_16, AT, "PROFILE",
            profileValueFor(PROFILE.toString(), "h", null, "m"));

        assertCorrupt(WorkflowDecodeReason.HOST_SCOPE,
            decoder.decodeEvent(jsonbRow(16, EVENT_16, CAUSE_16, AT, json),
                new ExpectedWorkflowScope(UUID.randomUUID(), PROJECT, WORKFLOW)));
        assertCorrupt(WorkflowDecodeReason.WORKFLOW_SCOPE,
            decoder.decodeEvent(jsonbRow(16, EVENT_16, CAUSE_16, AT, json),
                new ExpectedWorkflowScope(HOST, PROJECT, UUID.randomUUID())));
        assertCorrupt(WorkflowDecodeReason.EVENT_ID_MISMATCH,
            decoder.decodeEvent(jsonbRow(16, EVENT_18, CAUSE_16, AT, json), scope()));
        assertCorrupt(WorkflowDecodeReason.SEQ_MISMATCH,
            decoder.decodeEvent(jsonbRow(15, EVENT_16, CAUSE_16, AT, json), scope()));
        assertCorrupt(WorkflowDecodeReason.CAUSATION_MISMATCH,
            decoder.decodeEvent(jsonbRow(16, EVENT_16, CAUSE_18, AT, json), scope()));
        assertCorrupt(WorkflowDecodeReason.OCCURRED_AT_MISMATCH,
            decoder.decodeEvent(jsonbRow(16, EVENT_16, CAUSE_16, AT.plusSeconds(1), json), scope()));
    }

    @Test
    void eventEnvelopeAndProfileSchemaFailuresAreTyped() {
        String spaceRoot = envelope(EVENT_18, HOST, WORKFLOW, 18, CAUSE_18, AT, "PROFILE",
            profileValueFor(PROFILE.toString(), " ", null, "m"));
        String unknownKind = envelope(EVENT_18, HOST, WORKFLOW, 18, CAUSE_18, AT, "UNKNOWN_ENTITY", "{}");
        String wrongVersion = envelope(EVENT_18, HOST, WORKFLOW, 18, CAUSE_18, AT, "PROFILE",
            profileValueFor(PROFILE.toString(), "h", null, "m")).replace("\"schemaVersion\":1",
            "\"schemaVersion\":2");
        String wrongType = envelope(EVENT_18, HOST, WORKFLOW, 18, CAUSE_18, AT, "PROFILE",
            profileValueFor(PROFILE.toString(), "h", null, "m")).replace("ENTITY_UPSERTED", "OTHER");
        String missingValue = """
            {"schemaVersion":1,"eventId":"%s","hostId":"%s","workflowId":"%s","workflowSeq":"18",
             "causationId":"%s","occurredAt":"%s","type":"ENTITY_UPSERTED","entity":{"kind":"PROFILE"}}
            """.formatted(EVENT_18, HOST, WORKFLOW, CAUSE_18, AT);

        assertSchemaInvalid(WorkflowDecodeReason.PROFILE_ROOT_BTRIM,
            decoder.decodeEvent(jsonbRow(18, EVENT_18, CAUSE_18, AT, spaceRoot), scope()));
        assertCorrupt(WorkflowDecodeReason.KIND_UNKNOWN,
            decoder.decodeEvent(jsonbRow(18, EVENT_18, CAUSE_18, AT, unknownKind), scope()));
        assertCorrupt(WorkflowDecodeReason.SCHEMA_VERSION,
            decoder.decodeEvent(jsonbRow(18, EVENT_18, CAUSE_18, AT, wrongVersion), scope()));
        assertCorrupt(WorkflowDecodeReason.TYPE_UNSUPPORTED,
            decoder.decodeEvent(jsonbRow(18, EVENT_18, CAUSE_18, AT, wrongType), scope()));
        assertSchemaInvalid(WorkflowDecodeReason.EVENT_SCHEMA,
            decoder.decodeEvent(jsonbRow(18, EVENT_18, CAUSE_18, AT, missingValue), scope()));
    }

    @Test
    void jsonbTurnDistinguishesMalformedMissingRunIdAndInvalidUuid() {
        assertSchemaInvalid(WorkflowDecodeReason.ATTEMPT_SCHEMA, decodeJsonbTurn("{}"));
        assertSchemaInvalid(WorkflowDecodeReason.ATTEMPT_SCHEMA, decodeJsonbTurn(turnValue("")));
        assertSchemaInvalid(WorkflowDecodeReason.ATTEMPT_SCHEMA,
            decodeJsonbTurn(turnValue("\"runId\":\"1-2-3-4-5\",")));
    }

    @Test
    void jsonbTurnDecodesCompleteUuid() {
        var decoded = assertInstanceOf(EventDecodeResult.Valid.class,
            decodeJsonbTurn(turnValue("\"runId\":\"" + PROFILE + "\",")));
        var turn = assertInstanceOf(DecodedSnapshotEntity.Turn.class, decoded.value().value().entity());
        assertEquals(PROFILE, turn.runId());
    }

    @Test
    void jsonbTurnAcceptsExplicitNullRunId() {
        var decoded = assertInstanceOf(EventDecodeResult.Valid.class,
            decodeJsonbTurn(turnValue("\"runId\":null,")));
        var turn = assertInstanceOf(DecodedSnapshotEntity.Turn.class, decoded.value().value().entity());
        assertNull(turn.runId());
    }

    private EventDecodeResult decodeJsonbTurn(String value) {
        String event = envelope(EVENT_18, HOST, WORKFLOW, 18, CAUSE_18, AT, "TURN", value);
        return decoder.decodeEvent(jsonbRow(18, EVENT_18, CAUSE_18, AT, event), scope());
    }

    private static String turnValue(String runIdMember) {
        return """
            {"turnId":"%s","attemptId":"%s",%s"turnPurpose":"EXECUTE","entityRevision":"18"}
            """.formatted(EVENT_18, CAUSE_18, runIdMember);
    }

    @Test
    void bytesEventRejectsMalformedJsonAndHashDefects() {
        String json = envelope(EVENT_16, HOST, WORKFLOW, 16, CAUSE_16, AT, "PROFILE",
            profileValueFor(PROFILE.toString(), "h", null, "m"));
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        byte[] broken = "{not json".getBytes(StandardCharsets.UTF_8);

        assertCorrupt(WorkflowDecodeReason.HASH_MISMATCH,
            decoder.decodeEvent(new RawEventStorageRow(WORKFLOW, 16, EVENT_16, CAUSE_16, AT,
                "UTF8_JSON_V1", "PROFILE", null, bytes, hash(new byte[]{1})), scope()));
        assertCorrupt(WorkflowDecodeReason.JSON_INVALID,
            decoder.decodeEvent(new RawEventStorageRow(WORKFLOW, 16, EVENT_16, CAUSE_16, AT,
                "UTF8_JSON_V1", "PROFILE", null, broken, hash(broken)), scope()));
        assertCorrupt(WorkflowDecodeReason.NOT_OBJECT,
            decoder.decodeEvent(new RawEventStorageRow(WORKFLOW, 16, EVENT_16, CAUSE_16, AT,
                "JSONB_V1", null, "[]", null, null), scope()));
    }

    @Test
    void workflowEntityCrossChecksIndependentProjectAndHostScope() {
        String value = """
            {"workflowId":"%s","projectId":"%s","hostId":"%s","lifecycle":"ACTIVE","outcome":null,
             "phase":"EXECUTION","displayStatus":"running","entityRevision":"3","dispatchPaused":false,
             "activeCount":0,"recoveryState":"NONE","blockers":[],"allowedActions":[]}
            """.formatted(WORKFLOW, UUID.randomUUID(), HOST);
        String json = envelope(EVENT_18, HOST, WORKFLOW, 18, CAUSE_18, AT, "WORKFLOW", value);

        assertCorrupt(WorkflowDecodeReason.PROJECT_SCOPE,
            decoder.decodeEvent(jsonbRow(18, EVENT_18, CAUSE_18, AT, json), scope()));
    }

    // ------------------------------------------------------- Wire-format fixes

    @Test
    void uuidTextRequiresExactFrozenWireStructure() {
        String shortProfileId = profileValueFor("1-1-1-1-1", "h", null, "m");
        byte[] profileBytes = shortProfileId.getBytes(StandardCharsets.UTF_8);
        assertSchemaInvalid(WorkflowDecodeReason.PROFILE_SCHEMA,
            decoder.decodeProfile(new RawProfileStorageRow(PROFILE, WORKFLOW, "UTF8_JSON_V1",
                null, null, null, null, null, profileBytes, hash(profileBytes)), scope()));

        String shortDelivery = envelope(EVENT_15, HOST, WORKFLOW, 15, CAUSE_15, AT, "DELIVERY",
            pendingDelivery().replace("99999999-9999-4999-8999-999999999999", "1-1-1-1-1"));
        assertSchemaInvalid(WorkflowDecodeReason.DELIVERY_SCHEMA,
            decoder.decodeEvent(jsonbRow(15, EVENT_15, CAUSE_15, AT, shortDelivery), scope()));

        // Uppercase is a legal equivalent spelling once the structure is exact; this UUID really has a-f.
        String upperProfileId = profileValueFor(HEX_PROFILE.toString().toUpperCase(), "h", null, "m");
        byte[] upperBytes = upperProfileId.getBytes(StandardCharsets.UTF_8);
        ProfileDecodeResult.Valid valid = assertInstanceOf(ProfileDecodeResult.Valid.class,
            decoder.decodeProfile(new RawProfileStorageRow(HEX_PROFILE, WORKFLOW, "UTF8_JSON_V1",
                null, null, null, null, null, upperBytes, hash(upperBytes)), scope()));
        assertEquals(HEX_PROFILE, valid.value().value().profileSnapshotId());
    }

    @Test
    void schemaVersionUsesExactNumericConstValue() {
        String json = envelope(EVENT_18, HOST, WORKFLOW, 18, CAUSE_18, AT, "PROFILE",
            profileValueFor(PROFILE.toString(), "h", null, "m"));
        String onePointZero = json.replace("\"schemaVersion\":1", "\"schemaVersion\":1.0");
        String oneExponent = json.replace("\"schemaVersion\":1", "\"schemaVersion\":1e0");
        String nearOne = json.replace("\"schemaVersion\":1",
            "\"schemaVersion\":1.00000000000000001");
        String onePointFive = json.replace("\"schemaVersion\":1", "\"schemaVersion\":1.5");
        String stringOne = json.replace("\"schemaVersion\":1", "\"schemaVersion\":\"1\"");

        assertInstanceOf(EventDecodeResult.Valid.class,
            decoder.decodeEvent(jsonbRow(18, EVENT_18, CAUSE_18, AT, onePointZero), scope()));
        assertInstanceOf(EventDecodeResult.Valid.class,
            decoder.decodeEvent(jsonbRow(18, EVENT_18, CAUSE_18, AT, oneExponent), scope()));
        assertCorrupt(WorkflowDecodeReason.SCHEMA_VERSION,
            decoder.decodeEvent(jsonbRow(18, EVENT_18, CAUSE_18, AT, nearOne), scope()));
        assertCorrupt(WorkflowDecodeReason.SCHEMA_VERSION,
            decoder.decodeEvent(jsonbRow(18, EVENT_18, CAUSE_18, AT, onePointFive), scope()));
        assertCorrupt(WorkflowDecodeReason.SCHEMA_VERSION,
            decoder.decodeEvent(jsonbRow(18, EVENT_18, CAUSE_18, AT, stringOne), scope()));
    }

    // ----------------------------------------------------------------- Helpers

    private ExpectedWorkflowScope scope() {
        return new ExpectedWorkflowScope(HOST, PROJECT, WORKFLOW);
    }

    private RawEventStorageRow jsonbRow(long seq, UUID eventId, UUID causation, Instant at, String json) {
        return new RawEventStorageRow(WORKFLOW, seq, eventId, causation, at, "JSONB_V1", null, json, null, null);
    }

    private static void assertSchemaInvalid(String expected, ProfileDecodeResult result) {
        if (result instanceof ProfileDecodeResult.SchemaInvalid invalid) assertEquals(expected, invalid.reason());
        else fail("expected SchemaInvalid " + expected + " but got " + result);
    }

    private static void assertCorrupt(String expected, ProfileDecodeResult result) {
        if (result instanceof ProfileDecodeResult.CorruptStorage corrupt) assertEquals(expected, corrupt.reason());
        else fail("expected CorruptStorage " + expected + " but got " + result);
    }

    private static void assertSchemaInvalid(String expected, EventDecodeResult result) {
        if (result instanceof EventDecodeResult.SchemaInvalid invalid) assertEquals(expected, invalid.reason());
        else fail("expected SchemaInvalid " + expected + " but got " + result);
    }

    private static void assertCorrupt(String expected, EventDecodeResult result) {
        if (result instanceof EventDecodeResult.CorruptStorage corrupt) assertEquals(expected, corrupt.reason());
        else fail("expected CorruptStorage " + expected + " but got " + result);
    }

    private static String factsJson() {
        return """
            {"facts":[{"field":"field","requested":null,"observed":null,"applied":null,
                       "unknown":true,"evidenceRefs":["e"]}],
             "capabilityEvidenceRefs":["e"],"extension":1}
            """;
    }

    private static String profileValue(String harness, String harnessVersion, String model) {
        return profileValueFor(PROFILE.toString(), harness, harnessVersion, model);
    }

    private static String profileValueFor(String profileId, String harness, String harnessVersion,
                                          String model) {
        return """
            {"profileSnapshotId":"%s","harness":%s,"harnessVersion":%s,"model":%s,
             "acceptanceMode":"TOOL_ACK",
             "facts":[{"field":"f\\u0000","requested":null,"observed":null,"applied":null,
                       "unknown":false,"evidenceRefs":["e"]}],
             "capabilityEvidenceRefs":["e"],"snapshotExtension":"kept-open"}
            """.formatted(profileId, quote(harness),
            harnessVersion == null ? "null" : quote(harnessVersion), quote(model));
    }

    private static String quote(String value) {
        StringBuilder out = new StringBuilder("\"");
        for (int index = 0; index < value.length(); index++) {
            char current = value.charAt(index);
            switch (current) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (current < 0x20) out.append(String.format("\\u%04x", (int) current));
                    else out.append(current);
                }
            }
        }
        return out.append('"').toString();
    }

    private static String envelope(UUID eventId, UUID hostId, UUID workflowId, long seq, UUID causation,
                                   Instant occurredAt, String kind, String valueJson) {
        return """
            {"schemaVersion":1,"eventId":"%s","hostId":"%s","workflowId":"%s","workflowSeq":"%d",
             "causationId":"%s","occurredAt":"%s","type":"ENTITY_UPSERTED",
             "entity":{"kind":"%s","value":%s}}
            """.formatted(eventId, hostId, workflowId, seq, causation, occurredAt, kind, valueJson);
    }

    private static String pendingDelivery() {
        return """
            {"queueItemId":"99999999-9999-4999-8999-999999999999",
             "logicalMessageId":"aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
             "messageId":"bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
             "messageRevision":"0","queueRevision":"0","mailboxSeq":"1","dispatchId":null,
             "queueState":"QUEUED","requestedMode":"NEXT_SAFE_BOUNDARY","actualPath":null,
             "targetTurnId":null,"fallbackReason":null,"nativeEvidence":null,
             "businessAcceptance":"PENDING","acceptanceReceipt":null,"acceptanceMode":"TOOL_ACK",
             "evidenceRef":null,"observedAt":null,"dispatchPhase":"NOT_CLAIMED","sendStartedAt":null}
            """;
    }

    private static String acceptedDelivery() {
        return """
            {"queueItemId":"99999999-9999-4999-8999-999999999999",
             "logicalMessageId":"aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
             "messageId":"bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
             "messageRevision":"0","queueRevision":"1","mailboxSeq":"1",
             "dispatchId":"dddddddd-dddd-4ddd-8ddd-dddddddddddd","queueState":"SETTLED",
             "requestedMode":"NEXT_SAFE_BOUNDARY","actualPath":"NEXT_TURN",
             "targetTurnId":"88888888-8888-4888-8888-888888888888","fallbackReason":null,
             "nativeEvidence":"NATIVE_ACK","businessAcceptance":"ACCEPTED",
             "acceptanceReceipt":{"messageId":"bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
               "messageRevision":"0","taskId":"44444444-4444-4444-8444-444444444444",
               "attemptId":"55555555-5555-4555-8555-555555555555","contractRevision":"2",
               "inputDigest":"sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
               "bindingGeneration":"1","receivedAt":"2026-11-07T10:00:00Z","source":"TOOL_ACK"},
             "acceptanceMode":"TOOL_ACK","evidenceRef":"evidence:delivery",
             "observedAt":"2026-11-07T10:00:00Z","dispatchPhase":"EVIDENCE_RECORDED",
             "sendStartedAt":"2026-11-07T09:59:59Z"}
            """;
    }

    private static String hash(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception failure) {
            throw new AssertionError(failure);
        }
    }
}
