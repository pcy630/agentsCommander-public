package dev.agentsmaster.persistence.workflow;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

/** Consumes the fixed static RFC Appendix A/B expectations, invoking only the actual product implementation. */
class CanonicalInteropVectorTest {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private static final Map<String,Object> RESULTS=new ConcurrentHashMap<>();

    @AfterAll static void writeActualResults() throws Exception {
        var module=Path.of(System.getProperty("basedir", "."));
        var product=module.resolve("src/main/java/dev/agentsmaster/persistence/workflow/WorkflowJcs.java");
        var parser=module.resolve("src/main/java/dev/agentsmaster/persistence/workflow/WorkflowCommandInput.java");
        var vectors=module.resolve("src/test/resources/workflow/canonical-interop-v1.json");
        String productSha=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(product)));
        String parserSha=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(parser)));
        String vectorsSha=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(vectors)));
        var output=module.resolve("target/be102-java-interop-report.json");
        Files.createDirectories(output.getParent());
        Files.writeString(output,JSON.writeValueAsString(Map.of(
            "productSha256",productSha,"parserSha256",parserSha,"vectorsSha256",vectorsSha,"results",RESULTS)));
    }

    @TestFactory Stream<DynamicTest> fixedInteropVectors() throws Exception {
        try(var resource=getClass().getResourceAsStream("/workflow/canonical-interop-v1.json")) {
            assertNotNull(resource); JsonNode all=JSON.readTree(resource.readAllBytes());
            assertEquals(21,all.path("vectors").size());
            return java.util.stream.StreamSupport.stream(all.path("vectors").spliterator(),false).map(v ->
                DynamicTest.dynamicTest(v.path("id").asString(),() -> verify(v)));
        }
    }
    private static void verify(JsonNode vector) {
        String id=vector.path("id").asString(), layer=vector.path("reject_layer").asString("");
        JsonNode expected=vector.path("expected");
        byte[] raw=vector.has("input_utf8_hex") ? HexFormat.of().parseHex(vector.path("input_utf8_hex").asString())
            : vector.path("input_json").asString().getBytes(StandardCharsets.UTF_8);
        if ("canonical".equals(expected.path("status").asString())) {
            JsonNode value=WorkflowJcs.parse(raw); String canonical=WorkflowJcs.canonical(value);
            assertEquals(expected.path("canonical").asString(),canonical,id);
            assertArrayEquals(HexFormat.of().parseHex(expected.path("utf8_hex").asString()),canonical.getBytes(StandardCharsets.UTF_8),id);
            assertEquals(expected.path("sha256").asString(),WorkflowJcs.digest(value),id);
            if ("schema-valid-command".equals(vector.path("kind").asString()) && "POST_MESSAGE".equals(value.path("type").asString()))
                assertEquals(expected.path("sha256").asString(),WorkflowCommandInput.post(raw).digest(),id);
            RESULTS.put(id,Map.of("status","canonical","canonical",canonical,
                "utf8_hex",HexFormat.of().formatHex(canonical.getBytes(StandardCharsets.UTF_8)),"sha256",WorkflowJcs.digest(value)));
            System.out.println("PASS functional "+id);
        } else if (layer.equals("jcs-string") || layer.equals("jcs-number")) {
            JsonNode value;
            if (id.equals("invalid-lone-surrogate-key")) {
                // Jackson's byte parser rejects this earlier; separately construct the identical
                // already-decoded JSON object so the product canonicalizer itself is exercised.
                assertEquals("{\"\\ud800\":1}",vector.path("input_json").asString());
                assertThrows(RuntimeException.class,() -> WorkflowJcs.parse(raw));
                value=JSON.createObjectNode().put(new String(new char[]{'\ud800'}),1);
            } else value=WorkflowJcs.parse(raw);
            assertThrows(IllegalArgumentException.class,() -> WorkflowJcs.canonical(value),id);
            RESULTS.put(id,Map.of("status","rejected","layer",layer));
            System.out.println("PASS functional "+layer+" "+id);
        } else if (layer.equals("raw-json-parse") || layer.equals("raw-utf8")) {
            assertThrows(RuntimeException.class,() -> WorkflowJcs.parse(raw),id);
            RESULTS.put(id,Map.of("status","rejected","layer",layer));
            System.out.println("PASS real-input-parser "+layer+" "+id);
        } else fail("unrecognized vector or rejection layer "+id+" "+layer);
    }
}
