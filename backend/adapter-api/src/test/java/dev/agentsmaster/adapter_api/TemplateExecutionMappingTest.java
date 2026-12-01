package dev.agentsmaster.adapter_api;

import org.junit.jupiter.api.Test;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The template whitelist is the only place a product mode becomes native values. The same product
 * mode must produce a different native configuration per template, an undeclared template must never
 * freeze, and the CodeBuddy read-only mapping must stay inside the modes T01 actually measured.
 */
class TemplateExecutionMappingTest {
    private static final String CODEX = "codex-0.162.1";
    private static final String CODEBUDDY = "codebuddy-2.164.0";

    @Test void theSameProductModeFreezesDifferentNativeConfigsPerTemplate() {
        var codex = ExecutionPolicyMappings.freeze(CODEX, ApprovalMode.ON_REQUEST, "gpt-5-codex");
        var codebuddy = ExecutionPolicyMappings.freeze(CODEBUDDY, ApprovalMode.ON_REQUEST, "hy4-preview");
        assertEquals(CODEX, codex.templateId());
        assertEquals("on-request", codex.values().get("approvalPolicy").asString());
        assertEquals("workspace-write", codex.values().get("sandbox").asString());
        assertEquals("workspaceWrite", codex.values().get("sandboxPolicy").get("type").asString());
        assertEquals("gpt-5-codex", codex.values().get("model").asString());
        assertEquals(CODEBUDDY, codebuddy.templateId());
        assertEquals("default", codebuddy.values().get("mode").asString());
        assertTrue(codebuddy.values().get("approvalPolicy") == null || codebuddy.values().get("approvalPolicy").isNull(),
            "a CodeBuddy config must never carry a Codex approvalPolicy token");
        assertNotEquals(codex.values(), codebuddy.values());
    }

    @Test void readOnlyNeverSilentlyAdoptsPlanAndIsAdapterEnforced() {
        // T01 ruling: read-only maps to the measured mode=default plus an explicit adapter-enforced
        // read-only flag; the write-type permission requests are refused by the adapter layer.
        var codebuddy = ExecutionPolicyMappings.freeze(CODEBUDDY, ApprovalMode.READ_ONLY, "hy4-preview");
        assertEquals("default", codebuddy.values().get("mode").asString());
        assertEquals(true, codebuddy.values().get("readOnly").asBoolean(false));
        var codex = ExecutionPolicyMappings.freeze(CODEX, ApprovalMode.READ_ONLY, "gpt-5-codex");
        assertEquals("never", codex.values().get("approvalPolicy").asString());
        assertEquals("read-only", codex.values().get("sandbox").asString());
        assertEquals("readOnly", codex.values().get("sandboxPolicy").get("type").asString());
    }

    @Test void fullAccessReachesTheMeasuredFullAccessMode() {
        var codebuddy = ExecutionPolicyMappings.freeze(CODEBUDDY, ApprovalMode.FULL_ACCESS, "hy4-preview");
        assertEquals("fullAccess", codebuddy.values().get("mode").asString());
        assertTrue(codebuddy.values().get("readOnly") == null || codebuddy.values().get("readOnly").isNull(),
            "full-access must not carry the read-only enforcement flag");
        var codex = ExecutionPolicyMappings.freeze(CODEX, ApprovalMode.FULL_ACCESS, "gpt-5-codex");
        assertEquals("never", codex.values().get("approvalPolicy").asString());
        assertEquals("danger-full-access", codex.values().get("sandbox").asString());
        assertEquals("dangerFullAccess", codex.values().get("sandboxPolicy").get("type").asString());
    }

    @Test void anUndeclaredTemplateNeverFreezes() {
        for (String template : new String[]{"dsh", "fixture", "codex-0.161.0", "codebuddy-2.0.0", null}) {
            assertThrows(IllegalArgumentException.class,
                () -> ExecutionPolicyMappings.freeze(template, ApprovalMode.ON_REQUEST, "m"),
                "template " + template + " must be refused");
        }
    }

    @Test void theGenericExtractorNamesEachTemplatesOwnNativeApprovalValue() {
        var codex = ExecutionPolicyMappings.freeze(CODEX, ApprovalMode.READ_ONLY, "gpt-5-codex");
        assertEquals("never", ExecutionPolicyMappings.nativeApprovalPolicy(codex).orElseThrow());
        assertEquals("read-only", ExecutionPolicyMappings.nativeSandbox(codex).orElseThrow());
        assertFalse(ExecutionPolicyMappings.nativeReadOnly(codex));

        var codebuddy = ExecutionPolicyMappings.freeze(CODEBUDDY, ApprovalMode.READ_ONLY, "hy4-preview");
        assertEquals("default", ExecutionPolicyMappings.nativeApprovalPolicy(codebuddy).orElseThrow(),
            "the extractor speaks the CodeBuddy mode key without the caller learning it");
        assertTrue(ExecutionPolicyMappings.nativeSandbox(codebuddy).isEmpty(),
            "CodeBuddy has no sandbox token and must never borrow Codex's");
        assertTrue(ExecutionPolicyMappings.nativeReadOnly(codebuddy));

        var foreign = new NativeExecutionConfig("codebuddy-2.0.0", "acp-jsonrpc-stdio", 1,
            ExecutionPolicyMappings.freeze(CODEBUDDY, ApprovalMode.ON_REQUEST, "hy4-preview").values());
        assertTrue(ExecutionPolicyMappings.nativeApprovalPolicy(foreign).isEmpty(),
            "another mapping version is not read with this version's rules");
        assertFalse(ExecutionPolicyMappings.nativeReadOnly(foreign));
    }

    @Test void freezeRequiresAResolvedModelAndARealMode() {
        assertThrows(Exception.class, () -> ExecutionPolicyMappings.freeze(CODEX, ApprovalMode.ON_REQUEST, null));
        assertThrows(Exception.class, () -> ExecutionPolicyMappings.freeze(CODEX, ApprovalMode.ON_REQUEST, " "));
        assertThrows(Exception.class, () -> ExecutionPolicyMappings.freeze(CODEBUDDY, null, "m"));
    }

    @Test void nativeDefaultIsTheAbsenceOfAModelNotAnInventedOne() {
        var codex = ExecutionPolicyMappings.freezeForNativeDefault(CODEX, ApprovalMode.ON_REQUEST);
        assertNull(codex.values().get("model"), "the CLI's own default is expressed by the missing key");
        assertEquals("workspaceWrite", codex.values().get("sandboxPolicy").get("type").asString(),
            "the rest of the frozen policy is unchanged");
        var codebuddy = ExecutionPolicyMappings.freezeForNativeDefault(CODEBUDDY, ApprovalMode.FULL_ACCESS);
        assertNull(codebuddy.values().get("model"));
        assertEquals("fullAccess", codebuddy.values().get("mode").asString());
        assertThrows(IllegalArgumentException.class,
            () -> ExecutionPolicyMappings.freezeForNativeDefault("fixture", ApprovalMode.ON_REQUEST));
    }

    @Test void theCodexTurnProjectionBoundIsTheFullAccessSandboxPolicy() {
        assertEquals("dangerFullAccess", ExecutionPolicyMappings.codexTurnSandboxPolicyBound().get("type").asString());
    }

    @Test void turnIdentityOriginsNeverMerge() {
        assertNotEquals(new TurnIdentity("0", TurnIdentity.Origin.NATIVE_TURN),
            new TurnIdentity("0", TurnIdentity.Origin.CLIENT_JSON_RPC),
            "JSON-RPC number 0 and string \"0\" are distinct identities");
        assertThrows(Exception.class, () -> new TurnIdentity(" ", TurnIdentity.Origin.NATIVE_TURN));
        assertThrows(Exception.class, () -> new TurnIdentity("c", null));
    }

    @Test void deliveryEvidenceIsFixedToNativeAckOrWritten() {
        var written = new TurnReceipt(null, null, new TurnIdentity("rpc-7", TurnIdentity.Origin.CLIENT_JSON_RPC), TurnReceipt.EVIDENCE_WRITTEN);
        assertEquals("written", written.deliveryEvidence());
        var ack = new TurnReceipt("turn-1", null, new TurnIdentity("turn-1", TurnIdentity.Origin.NATIVE_TURN), TurnReceipt.EVIDENCE_NATIVE_ACK);
        assertEquals("native_ack", ack.deliveryEvidence());
        assertThrows(IllegalArgumentException.class, () -> new TurnReceipt("t", null, null, "sent"));
    }

    @Test void verificationSourcesAreFixedToTheThreeProvenanceTokens() {
        var observed = new EffectiveExecution("hy4-preview", null, null, false, null, CODEBUDDY,
            Map.of("effectiveModel", ExecutionPolicyMappings.SOURCE_NATIVE_RECEIPT,
                "effectiveSandbox", ExecutionPolicyMappings.SOURCE_UNKNOWN));
        assertEquals(ExecutionPolicyMappings.SOURCE_NATIVE_RECEIPT, observed.verificationSources().get("effectiveModel"));
        assertThrows(IllegalArgumentException.class,
            () -> new EffectiveExecution(null, null, null, false, null, CODEX, Map.of("effectiveModel", "guessed")));
    }
}
