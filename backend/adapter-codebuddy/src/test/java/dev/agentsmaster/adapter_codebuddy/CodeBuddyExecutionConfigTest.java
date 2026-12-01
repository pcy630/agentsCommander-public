package dev.agentsmaster.adapter_codebuddy;

import dev.agentsmaster.adapter_api.ApprovalMode;
import dev.agentsmaster.adapter_api.ExecutionPolicyMappings;
import dev.agentsmaster.adapter_api.NativeExecutionConfig;
import dev.agentsmaster.adapter_api.SessionSpec;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Reading the CodeBuddy template's frozen values. Only this template's own keys are read and only the
 * exact product-backed tokens are executable; anything else stays absent instead of being defaulted.
 */
class CodeBuddyExecutionConfigTest {
    private static final JsonMapper JSON=JsonMapper.builder().build();

    private static SessionSpec spec(NativeExecutionConfig config) {
        return new SessionSpec(UUID.randomUUID(),"native-session","hy4-preview",null,null,config);
    }
    private static NativeExecutionConfig codebuddy(String values) throws Exception {
        return new NativeExecutionConfig(ExecutionPolicyMappings.CODEBUDDY_TEMPLATE,"acp-jsonrpc-stdio",1,JSON.readTree(values));
    }

    @Test void absentOrForeignTemplateIsTheEmptyConfig() throws Exception {
        assertFalse(CodeBuddyExecutionConfig.from(spec(null)).present(),"a legacy spec carries no frozen config");
        assertFalse(CodeBuddyExecutionConfig.NONE.present());
        var foreign=new NativeExecutionConfig(ExecutionPolicyMappings.CODEX_TEMPLATE,"codex-app-server-jsonrpc",1,
            JSON.createObjectNode().put("approvalPolicy","never").put("sandbox","danger-full-access"));
        assertFalse(CodeBuddyExecutionConfig.from(spec(foreign)).present(),"another template's values must never be read as ours");
    }

    @Test void theTwoProductBackedModesAndTheModelAreExecuted() {
        var full=CodeBuddyExecutionConfig.from(spec(ExecutionPolicyMappings.freeze(ExecutionPolicyMappings.CODEBUDDY_TEMPLATE,ApprovalMode.FULL_ACCESS,"hy4-preview")));
        assertTrue(full.present());
        assertEquals("fullAccess",full.mode());
        assertEquals("hy4-preview",full.model());
        assertFalse(full.readOnly());

        var readOnly=CodeBuddyExecutionConfig.from(spec(ExecutionPolicyMappings.freeze(ExecutionPolicyMappings.CODEBUDDY_TEMPLATE,ApprovalMode.READ_ONLY,"hy4-preview")));
        assertTrue(readOnly.present());
        assertEquals("default",readOnly.mode(),"read-only freezes the default mode plus an explicit flag");
        assertTrue(readOnly.readOnly());
    }

    @Test void unrecognisedTokensAreNeverBackFilled() throws Exception {
        var config=CodeBuddyExecutionConfig.from(spec(codebuddy(
            "{\"mode\":\"plan\",\"model\":\"  \",\"readOnly\":\"yes\"}")));
        assertTrue(config.present());
        assertNull(config.mode(),"plan is not a product-backed mode and must not be executed");
        assertNull(config.model(),"a blank model is absent, never defaulted");
        assertFalse(config.readOnly(),"a non-boolean flag is not true");
        assertNull(CodeBuddyExecutionConfig.from(spec(codebuddy("{\"mode\":\"fullAccess\",\"model\":\""+"x".repeat(201)+"\"}"))).model(),
            "an unbounded model is absent");
    }
}
