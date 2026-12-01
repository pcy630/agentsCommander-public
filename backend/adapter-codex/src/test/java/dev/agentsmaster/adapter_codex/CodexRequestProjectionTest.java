package dev.agentsmaster.adapter_codex;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

class CodexRequestProjectionTest {
    static final JsonMapper JSON=JsonMapper.builder().build();
    @Test void malformedQuestionFlagsNeverPersistNestedProviderValues(){
        for(String field:new String[]{"isOther","isSecret"}){
            var envelope=(tools.jackson.databind.node.ObjectNode)JSON.readTree("{\"id\":7,\"method\":\"item/tool/requestUserInput\",\"params\":{\"itemId\":\"item\",\"isBlocking\":true,\"questions\":[{\"id\":\"q\",\"header\":\"Choose\",\"question\":\"Which?\"}]}}");
            ((tools.jackson.databind.node.ObjectNode)envelope.path("params").path("questions").get(0)).set(field,JSON.createObjectNode().put("token","must-not-persist"));
            var projection=CodexRequestProjection.project(envelope);assertFalse(projection.supported());assertFalse(projection.payload().toString().contains("must-not-persist"));assertFalse(projection.payload().has("questions"));
        }
    }
    @Test void questionsProjectKnownFieldsAndSuppressSecretAndUnsupportedRequests(){
        var envelope=JSON.readTree("{\"id\":7,\"method\":\"item/tool/requestUserInput\",\"params\":{\"itemId\":\"item\",\"isBlocking\":true,\"questions\":[{\"id\":\"q\",\"header\":\"Choose\",\"question\":\"Which?\",\"providerSecret\":\"must-not-persist\",\"options\":[{\"label\":\"A\",\"description\":\"One\",\"token\":\"must-not-persist\"}]}]}}");
        var p=CodexRequestProjection.project(envelope);assertTrue(p.supported());assertFalse(p.payload().toString().contains("must-not-persist"));
        var secret=JSON.readTree("{\"id\":\"7\",\"method\":\"item/tool/requestUserInput\",\"params\":{\"itemId\":\"item\",\"isBlocking\":true,\"questions\":[{\"id\":\"q\",\"header\":\"Secret\",\"question\":\"Password?\",\"isSecret\":true}]}}");
        p=CodexRequestProjection.project(secret);assertFalse(p.supported());assertFalse(p.payload().has("questions"));assertEquals("\"7\"",p.nativeId());
        p=CodexRequestProjection.project(JSON.readTree("{\"id\":8,\"method\":\"account/refresh\",\"params\":{\"token\":\"must-not-persist\"}}"));assertFalse(p.supported());assertFalse(p.payload().toString().contains("must-not-persist"));
    }
}
