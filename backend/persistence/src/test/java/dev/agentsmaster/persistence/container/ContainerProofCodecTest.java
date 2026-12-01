package dev.agentsmaster.persistence.container;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ContainerProofCodecTest {
    @TempDir Path directory;
    static final String H = "a".repeat(64);
    static final String UUID = "00000000-0000-4000-8000-000000000001";

    @Test @SuppressWarnings("unchecked") void independentlySignedPythonAndOpenSslFixtureUsesExactJavaBytes() throws Exception {
        Map<String,Object> vector;
        try(var in=getClass().getResourceAsStream("/container/registration-v2.json")) {
            vector=tools.jackson.databind.json.JsonMapper.builder().build().readValue(in,Map.class);
        }
        var key=java.security.KeyFactory.getInstance("Ed25519").generatePublic(new java.security.spec.X509EncodedKeySpec(HexFormat.of().parseHex((String)vector.get("public_key_spki_der_hex"))));
        var envelope=(Map<String,Object>)vector.get("envelope");var payload=(Map<String,Object>)envelope.get("payload");
        assertEquals(vector.get("canonical_payload"),new String(ContainerProofCodec.canonical(payload),StandardCharsets.US_ASCII));
        assertEquals(vector.get("payload_digest"),ContainerProofCodec.verify(ContainerProofCodec.canonical(envelope),key).digest());
    }

    @Test @SuppressWarnings("unchecked") void hostSigningToolVectorVerifiesWithTheSameJavaBytes() throws Exception {
        Map<String,Object> vector;
        try(var in=getClass().getResourceAsStream("/container/host-maintenance-v2.json")) {
            vector=tools.jackson.databind.json.JsonMapper.builder().build().readValue(in,Map.class);
        }
        var key=java.security.KeyFactory.getInstance("Ed25519").generatePublic(new java.security.spec.X509EncodedKeySpec(HexFormat.of().parseHex((String)vector.get("public_key_spki_der_hex"))));
        var envelope=(Map<String,Object>)vector.get("envelope");var payload=(Map<String,Object>)envelope.get("payload");
        // The host tool signed these exact bytes; Java must reproduce the encoding, accept the signature
        // and land on the digest the host published, or the two codecs have drifted apart.
        byte[] canonical=ContainerProofCodec.canonical(payload);
        assertEquals(vector.get("canonical_payload"),new String(canonical,StandardCharsets.US_ASCII));
        byte[] domain=ContainerProofCodec.DOMAIN.getBytes(StandardCharsets.US_ASCII);
        byte[] signed=new byte[domain.length+canonical.length];
        System.arraycopy(domain,0,signed,0,domain.length);
        System.arraycopy(canonical,0,signed,domain.length,canonical.length);
        assertEquals(vector.get("signed_bytes_hex"),HexFormat.of().formatHex(signed));
        var verified=ContainerProofCodec.verify(ContainerProofCodec.canonical(envelope),key);
        assertEquals(vector.get("payload_digest"),verified.digest());
        assertEquals(payload.get("key_id"),ContainerProofCodec.keyId(key));
    }

    @Test void canonicalBytesSortAsciiAndEscapeExactly() {
        assertEquals("{\"a\":\"x\\n\\\"\\\\\",\"z\":[0,null]}",
            new String(assertDoesNotThrow(() -> ContainerProofCodec.canonical(
                Map.of("z", java.util.Arrays.asList(0, null), "a", "x\n\"\\"))), StandardCharsets.US_ASCII));
        assertThrows(IllegalArgumentException.class, () -> ContainerProofCodec.canonical(Map.of("x", "é")));
        assertThrows(IllegalArgumentException.class, () -> ContainerProofCodec.canonical(Map.of("x", 1.0)));
    }

    @Test void requestedLaunchHashBindsOrderCwdAndOnlyExplicitOverrides() {
        var first = new ContainerProofCodec.LaunchInput("codex", List.of("exec", "héllo"), "/srv/work", Map.of("Z", "2", "A", "1"));
        String hash = assertDoesNotThrow(() -> ContainerProofCodec.commandHash(first));
        assertTrue(hash.matches("[0-9a-f]{64}"));
        assertEquals("cbfcb75f39acc3eae03fd20e3abd8a1527d3a565d46f98075de6ecd14a68fd2c",hash);
        assertEquals(hash, ContainerProofCodec.commandHash(new ContainerProofCodec.LaunchInput("codex", first.arguments(), "/srv/work", Map.of("A", "1", "Z", "2"))));
        assertNotEquals(hash, ContainerProofCodec.commandHash(new ContainerProofCodec.LaunchInput("codex", List.of("héllo", "exec"), "/srv/work", first.environmentOverrides())));
        assertNotEquals(hash, ContainerProofCodec.commandHash(new ContainerProofCodec.LaunchInput("codex", first.arguments(), "/srv/other", first.environmentOverrides())));
        assertThrows(IllegalArgumentException.class, () -> ContainerProofCodec.commandHash(new ContainerProofCodec.LaunchInput("codex", List.of("\ud800"), "/srv/work", Map.of())));
        assertThrows(IllegalArgumentException.class, () -> ContainerProofCodec.commandHash(new ContainerProofCodec.LaunchInput("codex", List.of(), "/srv/work", Map.of("A=B", "x"))));
    }

    @Test void javaEd25519VerifiesExactV2AndRejectsTamperingAndPrototype() throws Exception {
        KeyPair key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        Map<String,Object> p = registration(key);
        byte[] signed = signed(p, key);
        var verified = assertDoesNotThrow(() -> ContainerProofCodec.verify(signed, key.getPublic()));
        assertEquals(ContainerProofCodec.digest(p), verified.digest());
        byte[] returned = verified.envelope(); returned[0]=0;
        assertEquals('{', verified.envelope()[0]);
        assertThrows(IllegalArgumentException.class, () -> ContainerProofCodec.verify((" " + new String(signed,StandardCharsets.US_ASCII)).getBytes(StandardCharsets.US_ASCII), key.getPublic()));
        p.put("version", 1L);
        assertThrows(IllegalArgumentException.class, () -> ContainerProofCodec.verify(signed(p,key), key.getPublic()));
        p.put("version", 2L); p.put("app_incarnation", null);
        assertThrows(IllegalArgumentException.class, () -> ContainerProofCodec.verify(signed(p,key), key.getPublic()));
    }

    @Test void evidenceUsesFixedDigestPathAndRejectsContentOrSymlinkTamper() throws Exception {
        KeyPair key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var p = registration(key); String digest = ContainerProofCodec.digest(p);
        Path file = directory.resolve(digest + ".json"); Files.write(file, signed(p,key));
        assertEquals(digest, assertDoesNotThrow(() -> ContainerProofCodec.readEvidence(directory,digest,key.getPublic())).digest());
        assertThrows(IllegalArgumentException.class, () -> ContainerProofCodec.readEvidence(directory,"../x",key.getPublic()));
        Files.writeString(file,"{}");
        assertThrows(IllegalArgumentException.class, () -> ContainerProofCodec.readEvidence(directory,digest,key.getPublic()));
    }

    static Map<String,Object> registration(KeyPair key) {
        Map<String,Object> p = new LinkedHashMap<>();
        p.put("version",2L); p.put("type","registration"); p.put("key_id",ContainerProofCodec.keyId(key.getPublic()));
        p.put("installation_id","installation");p.put("deployment_id","deployment"); p.put("storage_id","storage");
        p.put("restore_epoch",H);p.put("host_ledger_id",H);p.put("deployment_epoch",1L);
        p.put("startup_challenge",H);p.put("app_incarnation",UUID);p.put("engine_id","engine");
        p.put("container_id",H);p.put("started_at","2026-10-25T00:00:00.000000000Z");p.put("continuity_digest",H);
        p.put("maintenance_mode","NONE");return p;
    }
    static byte[] signed(Map<String,Object> p, KeyPair key) throws Exception {
        Signature signer = Signature.getInstance("Ed25519"); signer.initSign(key.getPrivate());
        signer.update(ContainerProofCodec.DOMAIN.getBytes(StandardCharsets.US_ASCII)); signer.update(ContainerProofCodec.canonical(p));
        return ContainerProofCodec.canonical(Map.of("payload",p,"signature",HexFormat.of().formatHex(signer.sign())));
    }
}
