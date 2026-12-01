package dev.agentsmaster.persistence.workflow.representation;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Fully validated frozen .4 ProfileSnapshot value, representation-neutral.
 *
 * <p>String values are preserved exactly as stored (including an embedded NUL from the strict-UTF-8
 * bytes branch and legal edge TABs). Known fields plus every legal {@code additionalProperties} entry
 * (root and per-fact) are retained in immutable {@link DecodedJsonValue} trees, so a writer can produce
 * the Profile bytes and the complete PROFILE event from this same validated value without re-reading
 * raw JSON. Web adapters map the known fields 1:1 to their wire DTO.
 */
public record DecodedProfileSnapshot(
    UUID profileSnapshotId,
    String harness,
    String harnessVersion,
    String model,
    String acceptanceMode,
    List<ProfileFact> facts,
    List<String> capabilityEvidenceRefs,
    Map<String, DecodedJsonValue> additionalProperties) {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Set<String> RESERVED_ROOT_FIELDS = Set.of("profileSnapshotId", "harness",
        "harnessVersion", "model", "acceptanceMode", "facts", "capabilityEvidenceRefs");
    private static final Set<String> RESERVED_FACT_FIELDS = Set.of("field", "requested", "observed",
        "applied", "unknown", "evidenceRefs");

    public DecodedProfileSnapshot {
        Objects.requireNonNull(profileSnapshotId, "profileSnapshotId");
        Objects.requireNonNull(harness, "harness");
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(acceptanceMode, "acceptanceMode");
        facts = List.copyOf(facts);
        capabilityEvidenceRefs = List.copyOf(capabilityEvidenceRefs);
        additionalProperties = Collections.unmodifiableMap(new LinkedHashMap<>(additionalProperties));
        // Open content can never shadow a structural field in generated Profile/event JSON.
        for (String name : additionalProperties.keySet()) {
            if (RESERVED_ROOT_FIELDS.contains(name)) {
                throw new IllegalArgumentException("reserved profile field in open content: " + name);
            }
        }
    }

    /**
     * Complete frozen .4 ProfileSnapshot JSON generated from this validated value, including open root
     * and per-fact fields. {@code \u0000} and legal whitespace are serialized by Jackson escaping, not
     * stripped. The output is deterministic for the same decoded value.
     */
    public String toProfileJson() {
        ObjectNode root = JSON.createObjectNode();
        root.put("profileSnapshotId", profileSnapshotId.toString());
        root.put("harness", harness);
        if (harnessVersion == null) root.putNull("harnessVersion");
        else root.put("harnessVersion", harnessVersion);
        root.put("model", model);
        root.put("acceptanceMode", acceptanceMode);
        ArrayNode factsNode = root.putArray("facts");
        for (ProfileFact fact : facts) {
            ObjectNode item = factsNode.addObject();
            item.put("field", fact.field());
            putNullable(item, "requested", fact.requested());
            putNullable(item, "observed", fact.observed());
            putNullable(item, "applied", fact.applied());
            item.put("unknown", fact.unknown());
            ArrayNode refs = item.putArray("evidenceRefs");
            for (String ref : fact.evidenceRefs()) refs.add(ref);
            fact.additionalProperties().forEach((name, value) -> value.writeTo(item, name));
        }
        ArrayNode evidence = root.putArray("capabilityEvidenceRefs");
        for (String ref : capabilityEvidenceRefs) evidence.add(ref);
        additionalProperties.forEach((name, value) -> value.writeTo(root, name));
        return JSON.writeValueAsString(root);
    }

    /**
     * Legacy JSONB {@code sanitized_facts} payload for this validated value: the facts array, the
     * capability evidence refs and the open root fields, without the column-backed identity fields.
     */
    public String sanitizedFactsJson() {
        ObjectNode root = JSON.createObjectNode();
        ArrayNode factsNode = root.putArray("facts");
        for (ProfileFact fact : facts) {
            ObjectNode item = factsNode.addObject();
            item.put("field", fact.field());
            putNullable(item, "requested", fact.requested());
            putNullable(item, "observed", fact.observed());
            putNullable(item, "applied", fact.applied());
            item.put("unknown", fact.unknown());
            ArrayNode refs = item.putArray("evidenceRefs");
            for (String ref : fact.evidenceRefs()) refs.add(ref);
            fact.additionalProperties().forEach((name, value) -> value.writeTo(item, name));
        }
        ArrayNode evidence = root.putArray("capabilityEvidenceRefs");
        for (String ref : capabilityEvidenceRefs) evidence.add(ref);
        additionalProperties.forEach((name, value) -> value.writeTo(root, name));
        return JSON.writeValueAsString(root);
    }

    private static void putNullable(ObjectNode node, String field, String value) {
        if (value == null) node.putNull(field);
        else node.put(field, value);
    }

    public record ProfileFact(String field, String requested, String observed, String applied,
                              boolean unknown, List<String> evidenceRefs,
                              Map<String, DecodedJsonValue> additionalProperties) {
        public ProfileFact {
            Objects.requireNonNull(field, "field");
            evidenceRefs = List.copyOf(evidenceRefs);
            additionalProperties = Collections.unmodifiableMap(new LinkedHashMap<>(additionalProperties));
            for (String name : additionalProperties.keySet()) {
                if (RESERVED_FACT_FIELDS.contains(name)) {
                    throw new IllegalArgumentException("reserved profile fact field in open content: " + name);
                }
            }
        }
    }
}
