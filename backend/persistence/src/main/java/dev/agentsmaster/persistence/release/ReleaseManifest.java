package dev.agentsmaster.persistence.release;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Typed read of only the deployment fields the runtime enforces. Extract fields stay in the file, unread here. */
public record ReleaseManifest(int manifestVersion, String releaseId, String sourceCommit, int expectedSchemaVersion, int helperApiVersion, String agentImageDigest, Map<String, String> agentImages, String toolImageDigest) {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String DIGEST = "sha256:[0-9a-f]{64}";
    /** The only two pinned template keys a manifest may carry; a foreign key is refused, never ignored. */
    private static final Set<String> AGENT_IMAGE_TEMPLATES = Set.of("codex-0.162.1", "codebuddy-2.164.0");
    /** Legacy alias: agentImageDigest is frozen as agentImages["codex-0.162.1"]. */
    private static final String CODEX_TEMPLATE = "codex-0.162.1";
    public static ReleaseManifest load(Path path) {
        if (path == null || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IllegalArgumentException("release_manifest_missing");
        JsonNode root;
        try { root = JSON.readTree(Files.readString(path)); }
        catch (IOException failure) { throw new IllegalArgumentException("release_manifest_unreadable"); }
        if (root == null || !root.isObject()) throw new IllegalArgumentException("release_manifest_not_object");
        JsonNode versionNode = root.get("manifestVersion");
        if (versionNode == null || !versionNode.isNumber() || versionNode.asInt() != 1) throw new IllegalArgumentException("release_manifest_version_unsupported");
        int expectedSchemaVersion = positive(root, "expectedSchemaVersion"), helperApiVersion = positive(root, "helperApiVersion");
        String releaseId = text(root, "releaseId"), sourceCommit = text(root, "sourceCommit");
        String agentImageDigest = digest(root, "agentImageDigest"), toolImageDigest = digest(root, "toolImageDigest");
        Map<String, String> agentImages = agentImages(root, agentImageDigest);
        return new ReleaseManifest(1, releaseId, sourceCommit, expectedSchemaVersion, helperApiVersion, agentImageDigest, agentImages, toolImageDigest);
    }
    private static String text(JsonNode root, String field) {
        JsonNode node = root.get(field);
        if (node == null || !node.isString() || node.asString().isBlank()) throw new IllegalArgumentException("release_manifest_" + field + "_invalid");
        return node.asString();
    }
    private static int positive(JsonNode root, String field) {
        JsonNode node = root.get(field);
        if (node == null || !node.isNumber() || node.asInt() <= 0) throw new IllegalArgumentException("release_manifest_" + field + "_invalid");
        return node.asInt();
    }
    private static String digest(JsonNode root, String field) {
        String value = text(root, field);
        if (!value.matches(DIGEST)) throw new IllegalArgumentException("release_manifest_" + field + "_invalid");
        return value;
    }
    /**
     * Per-template agent image digests. A pre-API3 single-template package has no {@code agentImages}
     * field at all and is still readable (empty map) so its identification and diagnosis keep working.
     * When present the field is strict: object-shaped, only the two pinned template keys, sha256 values,
     * and the legacy {@code agentImageDigest} must agree with the codex entry. Package-side completeness
     * (both keys present) is enforced by the packager, not by this diagnostic read.
     */
    private static Map<String, String> agentImages(JsonNode root, String agentImageDigest) {
        JsonNode node = root.get("agentImages");
        if (node == null) return Map.of();
        if (!node.isObject()) throw new IllegalArgumentException("release_manifest_agentImages_invalid");
        var images = new LinkedHashMap<String, String>();
        for (var entry : node.properties()) {
            String template = entry.getKey();
            JsonNode value = entry.getValue();
            if (!AGENT_IMAGE_TEMPLATES.contains(template)) throw new IllegalArgumentException("release_manifest_agentImages_invalid");
            if (value == null || !value.isString() || !value.asString().matches(DIGEST)) throw new IllegalArgumentException("release_manifest_agentImages_invalid");
            images.put(template, value.asString());
        }
        String codex = images.get(CODEX_TEMPLATE);
        if (codex != null && !codex.equals(agentImageDigest)) throw new IllegalArgumentException("release_manifest_agentImages_alias_mismatch");
        return Map.copyOf(images);
    }
}
