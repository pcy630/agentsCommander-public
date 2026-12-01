package dev.agentsmaster.persistence.release;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** Frozen-key parsers consumed by packaging/deploy: strict keys, digest shape, and no credential leakage. */
class ReleaseArtifactsTest {
    @TempDir Path directory;

    @Test void databaseConfigReadsExactKeysAndRejectsOthersOrMissingConfig() throws Exception {
        Path good = write("db.properties", "url=jdbc:postgresql://127.0.0.1:55432/am\nusername=am_app\npassword=secret\nschema=public\n");
        DatabaseConfig config = DatabaseConfig.load(good);
        assertEquals("jdbc:postgresql://127.0.0.1:55432/am", config.url());
        assertEquals("am_app", config.user());
        assertEquals("public", config.schema());
        assertFalse(config.toString().contains("secret"), "toString must never leak the password");

        assertThrows(IllegalArgumentException.class, () -> DatabaseConfig.load(write("unknown.properties", "url=x\nusername=u\npassword=p\nschema=public\nextra=1\n")));
        assertThrows(IllegalArgumentException.class, () -> DatabaseConfig.load(write("missing.properties", "url=x\nusername=u\npassword=p\n")));
        assertThrows(IllegalArgumentException.class, () -> DatabaseConfig.load(write("schema.properties", "url=x\nusername=u\npassword=p\nschema=Public\n")));
        assertThrows(IllegalArgumentException.class, () -> DatabaseConfig.load(write("dashes.properties", "url=x\nusername=u\npassword=p\nschema=-bad\n")));
        assertThrows(IllegalArgumentException.class, () -> DatabaseConfig.load(directory.resolve("absent.properties")));
    }

    @Test void releaseManifestRequiresVersionAndSha256Digests() throws Exception {
        String digest = "sha256:" + "a".repeat(64);
        String codebuddy = "sha256:" + "b".repeat(64);
        Path good = write("manifest.json", manifest(1, digest, codebuddy, digest));
        ReleaseManifest manifest = ReleaseManifest.load(good);
        assertEquals(1, manifest.manifestVersion());
        assertEquals("release-1", manifest.releaseId());
        assertEquals("commit-1", manifest.sourceCommit());
        assertEquals(24, manifest.expectedSchemaVersion());
        assertEquals(3, manifest.helperApiVersion());
        assertEquals(digest, manifest.agentImageDigest());
        assertEquals(Map.of("codex-0.162.1", digest, "codebuddy-2.164.0", codebuddy), manifest.agentImages());

        assertThrows(IllegalArgumentException.class, () -> ReleaseManifest.load(write("v2.json", manifest(2, digest, codebuddy, digest))));
        assertThrows(IllegalArgumentException.class, () -> ReleaseManifest.load(write("baddigest.json", manifest(1, "sha256:" + "A".repeat(64), codebuddy, digest))));
        assertThrows(IllegalArgumentException.class, () -> ReleaseManifest.load(write("shortdigest.json", manifest(1, "sha256:abc", codebuddy, digest))));
        assertThrows(IllegalArgumentException.class, () -> ReleaseManifest.load(directory.resolve("absent.json")));
    }

    /** The legacy agentImageDigest key is a frozen alias of agentImages["codex-0.162.1"]; the two may never disagree. */
    @Test void releaseManifestRefusesAgentImageAliasMismatch() throws Exception {
        String digest = "sha256:" + "a".repeat(64);
        String codex = "sha256:" + "c".repeat(64);
        String mismatch = "{\"manifestVersion\":1,\"releaseId\":\"release-1\",\"sourceCommit\":\"commit-1\",\"expectedSchemaVersion\":24,\"helperApiVersion\":3,"
            + "\"agentImageDigest\":\"" + digest + "\",\"agentImages\":{\"codex-0.162.1\":\"" + codex + "\"},\"toolImageDigest\":\"" + digest + "\",\"files\":[],\"protocolPins\":{}}";
        var failure = assertThrows(IllegalArgumentException.class, () -> ReleaseManifest.load(write("alias.json", mismatch)));
        assertTrue(failure.getMessage().contains("release_manifest_agentImages_alias_mismatch"), failure.getMessage());
    }

    /** Only the two pinned template keys exist; a foreign key or a non-sha256 value is refused, not silently dropped. */
    @Test void releaseManifestRefusesUnknownTemplatesOrBadDigests() throws Exception {
        String digest = "sha256:" + "a".repeat(64);
        String unknown = "{\"manifestVersion\":1,\"releaseId\":\"release-1\",\"sourceCommit\":\"commit-1\",\"expectedSchemaVersion\":24,\"helperApiVersion\":3,"
            + "\"agentImageDigest\":\"" + digest + "\",\"agentImages\":{\"dsh\":\"" + digest + "\"},\"toolImageDigest\":\"" + digest + "\",\"files\":[],\"protocolPins\":{}}";
        var unknownFailure = assertThrows(IllegalArgumentException.class, () -> ReleaseManifest.load(write("unknown-template.json", unknown)));
        assertTrue(unknownFailure.getMessage().contains("release_manifest_agentImages_invalid"), unknownFailure.getMessage());

        String badValue = "{\"manifestVersion\":1,\"releaseId\":\"release-1\",\"sourceCommit\":\"commit-1\",\"expectedSchemaVersion\":24,\"helperApiVersion\":3,"
            + "\"agentImageDigest\":\"" + digest + "\",\"agentImages\":{\"codex-0.162.1\":\"latest\"},\"toolImageDigest\":\"" + digest + "\",\"files\":[],\"protocolPins\":{}}";
        var badValueFailure = assertThrows(IllegalArgumentException.class, () -> ReleaseManifest.load(write("bad-value.json", badValue)));
        assertTrue(badValueFailure.getMessage().contains("release_manifest_agentImages_invalid"), badValueFailure.getMessage());

        String notObject = "{\"manifestVersion\":1,\"releaseId\":\"release-1\",\"sourceCommit\":\"commit-1\",\"expectedSchemaVersion\":24,\"helperApiVersion\":3,"
            + "\"agentImageDigest\":\"" + digest + "\",\"agentImages\":[\"codex-0.162.1\"],\"toolImageDigest\":\"" + digest + "\",\"files\":[],\"protocolPins\":{}}";
        var notObjectFailure = assertThrows(IllegalArgumentException.class, () -> ReleaseManifest.load(write("not-object.json", notObject)));
        assertTrue(notObjectFailure.getMessage().contains("release_manifest_agentImages_invalid"), notObjectFailure.getMessage());
    }

    /** A pre-API3 single-template package has no agentImages field; identification and diagnosis must still read it. */
    @Test void releaseManifestStillReadsPreApi3Packages() throws Exception {
        String digest = "sha256:" + "a".repeat(64);
        String legacy = "{\"manifestVersion\":1,\"releaseId\":\"release-1\",\"sourceCommit\":\"commit-1\",\"expectedSchemaVersion\":24,\"helperApiVersion\":2,"
            + "\"agentImageDigest\":\"" + digest + "\",\"toolImageDigest\":\"" + digest + "\",\"files\":[],\"protocolPins\":{}}";
        ReleaseManifest manifest = ReleaseManifest.load(write("pre-api3.json", legacy));
        assertEquals(2, manifest.helperApiVersion());
        assertEquals(digest, manifest.agentImageDigest());
        assertEquals(Map.of(), manifest.agentImages());
    }

    private String manifest(int version, String agent, String codebuddy, String tool) {
        return manifestWithImages(version, agent, "\"agentImages\":{\"codex-0.162.1\":\"" + agent + "\",\"codebuddy-2.164.0\":\"" + codebuddy + "\"},", tool);
    }
    private String manifestWithImages(int version, String agent, String agentImagesField, String tool) {
        return "{\"manifestVersion\":" + version + ",\"releaseId\":\"release-1\",\"sourceCommit\":\"commit-1\",\"expectedSchemaVersion\":24,\"helperApiVersion\":3,"
            + "\"agentImageDigest\":\"" + agent + "\"," + agentImagesField + "\"toolImageDigest\":\"" + tool + "\",\"files\":[],\"protocolPins\":{}}";
    }
    private Path write(String name, String content) throws Exception {
        Path path = directory.resolve(name);
        Files.writeString(path, content);
        return path;
    }
}
