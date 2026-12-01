package dev.agentsmaster.adapter_codebuddy;

import dev.agentsmaster.adapter_api.AgentSignal;
import dev.agentsmaster.adapter_api.AgentSignalType;
import dev.agentsmaster.adapter_api.SignalOwner;
import dev.agentsmaster.adapter_api.driver.SessionRequest;
import dev.agentsmaster.adapter_api.driver.TurnIntent;
import dev.agentsmaster.runtime.process.LaunchSpec;
import dev.agentsmaster.runtime.provider.LaunchRequest;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The protocol knowledge, asserted without a process: what is sent, what is published, and what is
 * deliberately not.
 */
class AcpProfileTest {

    private static final JsonMapper JSON=JsonMapper.builder().build();
    private static final Clock CLOCK=Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"),ZoneOffset.UTC);
    private final AcpProfile profile=new AcpProfile(CLOCK);

    @Test void theObservedCurrentModelExplicitlyReportsThatItHasNoThinkingSetting() {
        var body = JSON.readTree("{\"configOptions\":[{\"id\":\"model\",\"currentValue\":\"plain\",\"options\":[{\"value\":\"plain\"},{\"value\":\"other\"}]}]}");
        var models = new AcpProfile().catalog(body).body().path("models");
        assertTrue(models.get(0).path("thoughtLevels").isArray());
        assertTrue(models.get(0).path("thoughtLevels").isEmpty());
        assertFalse(models.get(1).has("thoughtLevels"));
    }

    @Test void descriptorIsStaticAndNamesOnlyProductApprovalTokens() {
        var descriptor=profile.descriptor();
        assertEquals("codebuddy",descriptor.providerId());
        assertEquals("CodeBuddy",descriptor.displayName());
        assertEquals("acp-1.4",descriptor.protocol());
        assertEquals(List.of("on-request","read-only","full-access"),descriptor.supportedApprovalModes());
        assertEquals(AcpProfile.executable(),descriptor.executable(),
            "the descriptor reports the executable the launch would really use");
    }

    @Test void executableOverrideIsReadPerLaunch() {
        String previous=System.getProperty(AcpProfile.EXECUTABLE_KEY);
        try {
            System.setProperty(AcpProfile.EXECUTABLE_KEY,"/opt/agentsmaster/bin/codebuddy");
            assertEquals("/opt/agentsmaster/bin/codebuddy",profile.descriptor().executable());
            assertEquals("/opt/agentsmaster/bin/codebuddy",profile.launchSpec(LaunchRequest.of(cwd())).executable());
        } finally {
            if(previous==null)System.clearProperty(AcpProfile.EXECUTABLE_KEY);
            else System.setProperty(AcpProfile.EXECUTABLE_KEY,previous);
        }
    }

    @Test void launchIsAcpOnlyInsideTheProjectDirectory() {
        // A path with a space must stay one argument: the launch is an argv array, never a shell string.
        Path project=cwd();
        var request=new LaunchRequest(project,null,"on-request",null,Map.of("CODEBUDDY_HOME","/tmp/codebuddy-home"));
        LaunchSpec spec=profile.launchSpec(request);
        assertEquals(List.of("--acp"),spec.arguments(),"no permission-skipping or config flag is added");
        assertEquals(project,spec.workingDirectory());
        assertEquals(Map.of("CODEBUDDY_HOME","/tmp/codebuddy-home"),spec.environment());
        assertFalse(spec.stopTimeout().isZero()||spec.stopTimeout().isNegative());
        assertTrue(spec.stopTimeout().compareTo(LaunchSpec.MAX_STOP_TIMEOUT)<=0,"a stop is always bounded");
    }

    @Test void readOnlyLaunchRestrictsTheToolSetAndPinsTheMcpSurfaceEmpty() {
        var request = new LaunchRequest(cwd(), "hy4-preview", "default", null, Map.of(),
            Map.of("readOnly", "true"));

        assertEquals(List.of("--acp", "--tools", "Read,Glob,Grep", "--strict-mcp-config",
            "--mcp-config", "{\"mcpServers\":{}}"), profile.launchSpec(request).arguments());
        assertEquals(List.of("--acp"), profile.launchSpec(new LaunchRequest(cwd(), "hy4-preview", "default",
            null, Map.of(), Map.of())).arguments(), "a write-capable run keeps the recorded argv");
    }

    @Test void writeClassificationIsFailClosedWhileReadToolsStayAnswerable() throws Exception {
        assertTrue(profile.isWritePermission(permission("Bash", "shell")), "an execution tool is a write");
        assertTrue(profile.isWritePermission(permission(null, "shell")),
            "an unnamed tool is refused rather than assumed safe");
        assertFalse(profile.isWritePermission(permission("Read", "Read")), "Read stays answerable");
        assertFalse(profile.isWritePermission(permission("Glob", "Glob")));
        assertFalse(profile.isWritePermission(permission("Grep", "Grep")));
        assertFalse(profile.isWritePermission(JSON.readTree("{\"method\":\"session/update\"}")),
            "only a permission request is classified");
    }

    @Test void readOnlyRefusalSelectsOnlyTheSchemasRejectionKinds() throws Exception {
        JsonNode outcome = profile.readOnlyRefusal(JSON.readTree("""
            {"method":"session/request_permission","params":{"options":[
              {"optionId":"reject-looking","name":"Allow","kind":"allow_once"},
              {"optionId":"opaque-1","name":"No","kind":"reject_once"}]}}""")).path("outcome");

        assertEquals("selected", outcome.path("outcome").asString());
        assertEquals("opaque-1", outcome.path("optionId").asString(),
            "only the schema kind decides; a reject-looking option id is opaque");
    }

    @Test void readOnlyRefusalNeverThrowsOnMissingOrUnknownKinds() throws Exception {
        JsonNode missing = profile.readOnlyRefusal(JSON.readTree("""
            {"method":"session/request_permission","params":{"options":[
              {"optionId":"reject"}]}}""")).path("outcome");
        assertEquals("cancelled", missing.path("outcome").asString(),
            "a missing kind is not a rejection, even when the id looks like one");

        JsonNode unknown = profile.readOnlyRefusal(JSON.readTree("""
            {"method":"session/request_permission","params":{"options":[
              {"optionId":"reject","kind":"reject"},
              {"optionId":"no","kind":"reject_always"}]}}""")).path("outcome");
        assertEquals("selected", unknown.path("outcome").asString());
        assertEquals("no", unknown.path("optionId").asString(),
            "the exact schema kind wins over the unknown one");
    }

    private static JsonNode permission(String toolName, String title) throws Exception {
        var call = JSON.createObjectNode().put("title", title);
        if (toolName != null) call.putObject("_meta").put("codebuddy.ai/toolName", toolName);
        var params = JSON.createObjectNode().set("toolCall", call)
            .set("options", JSON.createArrayNode()
                .add(JSON.createObjectNode().put("optionId", "allow-once").put("kind", "allow_once"))
                .add(JSON.createObjectNode().put("optionId", "reject-once").put("kind", "reject_once")));
        return JSON.createObjectNode().put("method", "session/request_permission").set("params", params);
    }

    @Test void initializeDeclaresOnlyCapabilitiesThisClientReallyServes() {
        JsonNode params=profile.initializeParams();
        assertEquals(1,params.path("protocolVersion").asInt());
        assertEquals(3,params.size(),"protocolVersion, clientInfo and clientCapabilities only");
        JsonNode capabilities=params.path("clientCapabilities");
        assertEquals(2,capabilities.size());
        assertTrue(capabilities.path("fs").path("readTextFile").isBoolean());
        assertFalse(capabilities.path("fs").path("readTextFile").asBoolean(true));
        assertFalse(capabilities.path("fs").path("writeTextFile").asBoolean(true));
        assertTrue(capabilities.path("terminal").isBoolean());
        assertFalse(capabilities.path("terminal").asBoolean(true));
        assertEquals("agentsMaster",params.path("clientInfo").path("name").asString());
        assertFalse(params.path("clientInfo").path("version").asString().isBlank());
    }

    @Test void sessionParamsChooseNewOrLoadAndCarryNoUnmeasuredConfiguration() {
        SessionRequest fresh=SessionRequest.fresh("/work/project");
        assertEquals("session/new",profile.sessionMethod(fresh));
        JsonNode created=profile.sessionParams(fresh);
        assertEquals("/work/project",created.path("cwd").asString());
        assertTrue(created.path("mcpServers").isArray());
        assertEquals(0,created.path("mcpServers").size());
        assertEquals(2,created.size(),"model and approval are never sent on session/new");

        SessionRequest resume=new SessionRequest("session-7","hy3","on-request",null,"/work/project",Map.of());
        assertEquals("session/load",profile.sessionMethod(resume));
        JsonNode loaded=profile.sessionParams(resume);
        assertEquals("session-7",loaded.path("sessionId").asString());
        assertEquals("/work/project",loaded.path("cwd").asString());
        assertFalse(loaded.has("model"),"an unmeasured field is not sent just because it was requested");
        assertFalse(loaded.has("approvalPolicy"));
    }

    @Test void promptIsExactlyOneFrozenTextItem() {
        JsonNode params=profile.promptParams(new TurnIntent("session-7"," hello "));
        assertEquals("session-7",params.path("sessionId").asString());
        assertEquals(2,params.size());
        assertEquals(1,params.path("prompt").size());
        assertEquals("text",params.path("prompt").get(0).path("type").asString());
        assertEquals(" hello ",params.path("prompt").get(0).path("text").asString());
    }

    @Test void assistantTextAndToolLifecycleBecomeSignals() {
        AgentSignal text=signal("""
            {"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"s","update":
             {"sessionUpdate":"agent_message_chunk","messageId":"message-1","content":{"type":"text","text":"Hel"}}}}
            """).orElseThrow();
        assertEquals(AgentSignalType.TEXT_DELTA,text.type());
        assertEquals(SignalOwner.DRIVER,text.owner());
        assertEquals(Instant.parse("2026-01-01T00:00:00Z"),text.occurredAt());
        assertEquals("Hel",text.payload().path("text").asString());
        assertEquals("stdout",text.payload().path("stream").asString());
        assertEquals("message-1",text.payload().path("messageId").asString());

        AgentSignal started=signal("""
            {"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"s","update":
             {"sessionUpdate":"tool_call","toolCallId":"call-1","status":"in_progress","title":"shell"}}}
            """).orElseThrow();
        assertEquals(AgentSignalType.TOOL_ACTIVITY,started.type());
        assertEquals("call-1",started.payload().path("itemId").asString());
        assertEquals("shell",started.payload().path("kind").asString());
        assertEquals("shell: started",started.payload().path("text").asString());

        AgentSignal completed=signal("""
            {"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"s","update":
             {"sessionUpdate":"tool_call_update","toolCallId":"call-1","status":"completed","title":"shell"}}}
            """).orElseThrow();
        assertEquals("shell: completed",completed.payload().path("text").asString());
    }

    @Test void privateAndUnrelatedUpdatesPublishNothing() {
        // Reasoning, the user's own echo, a history replay, usage, configuration and unknown updates are
        // understood as diagnostics only: none of them is model output on the timeline.
        assertTrue(signal("""
            {"jsonrpc":"2.0","method":"session/update","params":{"update":
             {"sessionUpdate":"agent_thought_chunk","content":{"type":"text","text":"private"}}}}
            """).isEmpty());
        assertTrue(signal("""
            {"jsonrpc":"2.0","method":"session/update","params":{"update":
             {"sessionUpdate":"user_message_chunk","content":{"type":"text","text":"echo"}}}}
            """).isEmpty());
        assertTrue(signal("""
            {"jsonrpc":"2.0","method":"session/update","params":{"update":
             {"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"restored"},
              "_meta":{"codebuddy.ai":{"mode":"history"}}}}}
            """).isEmpty());
        assertTrue(signal("""
            {"jsonrpc":"2.0","method":"session/update","params":{"update":
             {"sessionUpdate":"config_option_update","configOptions":[]}}}
            """).isEmpty());
        assertTrue(signal("""
            {"jsonrpc":"2.0","method":"session/update","params":{"update":{"sessionUpdate":"usage_update"}}}
            """).isEmpty());
        assertTrue(signal("""
            {"jsonrpc":"2.0","method":"_vendor/unknown","params":{"note":"diagnostics"}}
            """).isEmpty());
        assertTrue(signal("""
            {"jsonrpc":"2.0","id":"srv-9","method":"fs/read_text_file","params":{}}
            """).isEmpty(),"an unsupported server request is refused by the driver, never published");
    }

    @Test void permissionRequestKeepsEveryOfferedOptionAndTheRawNativeId() {
        AgentSignal decision=signal("""
            {"jsonrpc":"2.0","id":"server-1","method":"session/request_permission","params":
             {"sessionId":"s","toolCall":{"toolCallId":"call-1","title":"shell"},
              "options":[{"optionId":"allow-once","name":"Allow once","kind":"allow_once"},
                         {"optionId":"reject-once","name":"Reject once","kind":"reject_once"}]}}
            """).orElseThrow();
        assertEquals(AgentSignalType.DECISION_REQUEST,decision.type());
        assertTrue(decision.payload().path("nativeRef").isString());
        assertEquals("server-1",decision.payload().path("nativeRef").asString());
        assertEquals("permission",decision.payload().path("kind").asString());
        assertEquals("shell",decision.payload().path("question").asString());
        JsonNode options=decision.payload().path("options");
        assertEquals(2,options.size());
        assertEquals("allow-once",options.get(0).path("id").asString());
        assertEquals("Allow once",options.get(0).path("label").asString());
        assertEquals("allow_once",options.get(0).path("kind").asString());
        assertEquals("reject_once",options.get(1).path("kind").asString(),"a refusal is never filtered out");

        AgentSignal numeric=signal("""
            {"jsonrpc":"2.0","id":0,"method":"session/request_permission","params":
             {"sessionId":"s","toolCall":{"toolCallId":"call-2"},"options":[]}}
            """).orElseThrow();
        assertTrue(numeric.payload().path("nativeRef").isIntegralNumber(),"the number 0 is not the string \"0\"");
        assertEquals(0,numeric.payload().path("nativeRef").asInt());
        assertEquals("Permission required",numeric.payload().path("question").asString());
    }

    @Test void allOfferedPermissionOptionsRemainSelectable() {
        // Every offered id is encoded verbatim: reject/cancel and kinds this client does not know are the
        // answers a user is actually allowed to give.
        JsonNode nativeRef=JSON.readTree("\"server-1\"");
        for(String offered:List.of("allow-once","reject-once","cancel","vendor_unknown_kind")){
            assertEquals(offered,
                profile.decisionAnswer(nativeRef,JSON.readTree(
                    "{\"kind\":\"permission\",\"optionId\":\""+offered+"\"}"))
                    .path("outcome").path("optionId").asString());
        }
        assertThrows(IllegalArgumentException.class,
            ()->profile.decisionAnswer(nativeRef,JSON.readTree(
                "{\"kind\":\"questions\",\"answers\":{\"q1\":[\"a\"]}}")),
            "ACP has no multi-question form");
    }

    @Test void decisionAnswerEncodesTheSelectedOutcomeForBothInputShapes() {
        JsonNode nativeRef=JSON.readTree("\"server-1\"");
        assertEquals("selected",
            profile.decisionAnswer(nativeRef,JSON.readTree("{\"optionId\":\"allow-once\"}"))
                .path("outcome").path("outcome").asString());
        assertEquals("reject-once",
            profile.decisionAnswer(nativeRef,JSON.readTree("{\"answer\":\"reject-once\"}"))
                .path("outcome").path("optionId").asString());
        assertThrows(IllegalArgumentException.class,
            ()->profile.decisionAnswer(nativeRef,JSON.readTree("{}")));
        assertThrows(IllegalArgumentException.class,
            ()->profile.decisionAnswer(nativeRef,JSON.readTree("{\"optionId\":\"  \"}")));
        assertThrows(IllegalArgumentException.class,
            ()->profile.decisionAnswer(nativeRef,JSON.readTree("\"allow-once\"")));
        assertThrows(IllegalArgumentException.class,()->profile.decisionAnswer(null,JSON.readTree("{\"optionId\":\"a\"}")));
    }

    @Test void stopReasonsMapToTheThreeNativeTerminals() {
        assertEquals(AgentSignalType.TURN_COMPLETED,AcpProfile.stopReasonToSignal("end_turn"));
        assertEquals(AgentSignalType.TURN_INTERRUPTED,AcpProfile.stopReasonToSignal("cancelled"));
        assertEquals(AgentSignalType.TURN_FAILED,AcpProfile.stopReasonToSignal("refusal"));
        assertEquals(AgentSignalType.TURN_FAILED,AcpProfile.stopReasonToSignal("max_tokens"));
        assertEquals(AgentSignalType.TURN_FAILED,AcpProfile.stopReasonToSignal("max_turn_requests"));
        assertEquals(AgentSignalType.TURN_FAILED,AcpProfile.stopReasonToSignal(null),"an unnamed ending is not a success");
    }

    @Test void turnSignalsCarryOnlyTheIdentityThisProtocolHas() {
        AgentSignal started=profile.turnStarted("2","session-parity");
        assertEquals(AgentSignalType.TURN_STARTED,started.type());
        assertEquals("2",started.payload().path("correlationId").asString());
        assertEquals("session-parity",started.payload().path("nativeThreadId").asString());
        assertFalse(started.payload().has("nativeTurnId"),"ACP has no native turn id to invent");

        AgentSignal completed=profile.turnTerminal("end_turn","2");
        assertEquals(AgentSignalType.TURN_COMPLETED,completed.type());
        assertEquals("2",completed.payload().path("correlationId").asString());
        assertFalse(completed.payload().has("detail"),"a completed turn needs no failure explanation");

        AgentSignal failed=profile.turnTerminal("refusal","2");
        assertEquals(AgentSignalType.TURN_FAILED,failed.type());
        assertEquals("refusal",failed.payload().path("detail").asString());

        assertEquals("native_error",profile.turnFailed("2",null).payload().path("detail").asString());
    }

    @Test void receiptConfirmsOnlyTheValuesItActuallyNames() {
        JsonNode receipt=JSON.readTree("""
            {"sessionId":"session-1","models":{"availableModels":[],"currentModelId":"hy4-preview"},
             "modes":{"availableModes":[],"currentModeId":"default"}}
            """);
        var applied=profile.applied(receipt,SessionRequest.fresh("/work/project"));
        assertEquals("hy4-preview",applied.model());
        assertEquals("default",applied.approvalPolicy());
        assertNull(applied.sandbox(),"ACP reports no sandbox, so none is claimed");
        assertTrue(applied.verified());

        // A requested sandbox can never be confirmed by this protocol, so the receipt stops verifying it.
        var withSandbox=profile.applied(receipt,
            new SessionRequest(null,null,null,"workspace-write","/work/project",Map.of()));
        assertFalse(withSandbox.verified());
        assertEquals("hy4-preview",withSandbox.model(),"the observed value is still reported");

        var unobserved=profile.applied(JSON.readTree("{\"sessionId\":\"s\"}"),SessionRequest.fresh("/work/project"));
        assertNull(unobserved.model());
        assertNull(unobserved.approvalPolicy());
        assertFalse(unobserved.verified());
    }

    @Test void theSessionReceiptBecomesTheCatalogWithItsOwnVocabulary() {
        JsonNode receipt = JSON.readTree("""
            {"sessionId":"s1","configOptions":[
              {"id":"model","currentValue":"hy4-preview","options":[
                 {"value":"hy4-preview","name":"Hy4 Preview","description":"x1.0 credits"},
                 {"value":"kimi-k2.7","name":"Kimi-K2.7-Code","description":"x0.57 credits"}]},
              {"id":"thought_level","currentValue":"enabled","options":[
                 {"value":"high","name":"High","description":"Deep reasoning"},
                 {"value":"enabled","name":"On (default)","description":"Use the model default effort"}]},
              {"id":"mode","currentValue":"default","options":[{"value":"default","name":"Always Ask"}]}]}""");

        var catalog = profile.catalog(receipt);

        assertNotNull(catalog);
        assertEquals("session", catalog.source());
        assertEquals(2, catalog.body().path("models").size(), "only model and thought_level are offered here");
        assertEquals("hy4-preview", catalog.body().path("models").get(0).path("id").asString());
        assertTrue(catalog.body().path("models").get(0).path("default").asBoolean());
        assertEquals(2, catalog.body().path("thoughtLevels").size());
        assertEquals("enabled", catalog.body().path("thoughtLevels").get(1).path("id").asString());
        assertEquals("On (default)", catalog.body().path("thoughtLevels").get(1).path("label").asString(),
            "the provider's own label is shown, never a low/medium/high translation");
        assertTrue(catalog.body().path("thoughtLevels").get(1).path("default").asBoolean());
        assertEquals(2, catalog.body().path("models").get(0).path("thoughtLevels").size(),
            "the observed levels belong to the model the receipt was observed under");
        assertTrue(catalog.body().path("models").get(1).path("thoughtLevels").isEmpty(),
            "another model must not be offered the default model's levels");
    }

    /**
     * Two receipts, two model contexts: the levels of the last one are the ones the selected model accepted.
     *
     * <p>This is the shape the console reads after a model switch. A catalogue built from {@code session/new}
     * would still list the first model's levels, and the user would pick a level the second model never
     * offered.
     */
    @Test void theLastReceiptsOptionsWinAndItsLevelsStayWithItsModel() {
        JsonNode initial = JSON.readTree("""
            {"configOptions":[
              {"id":"model","currentValue":"model-a","options":[
                 {"value":"model-a","name":"A"},{"value":"model-b","name":"B"}]},
              {"id":"thought_level","currentValue":"a1","options":[
                 {"value":"a1","name":"A one"},{"value":"a2","name":"A two"}]}]}""");
        JsonNode switched = JSON.readTree("""
            {"configOptions":[
              {"id":"model","currentValue":"model-b","options":[
                 {"value":"model-a","name":"A"},{"value":"model-b","name":"B"}]},
              {"id":"thought_level","currentValue":"b1","options":[
                 {"value":"b1","name":"B one"}]}]}""");

        var catalog = profile.catalog(AcpProfile.configOptions(switched));

        JsonNode models = catalog.body().path("models");
        assertEquals("model-b", models.get(1).path("id").asString());
        assertTrue(models.get(1).path("default").asBoolean(), "the current model is the one the receipt named");
        assertEquals(1, models.get(1).path("thoughtLevels").size());
        assertEquals("b1", models.get(1).path("thoughtLevels").get(0).path("id").asString());
        assertTrue(models.get(0).path("thoughtLevels").isEmpty(), "model-a keeps none of model-b's levels");
        assertEquals(1, catalog.body().path("thoughtLevels").size(),
            "the observed set is model-b's, not the union of both");
        assertEquals("b1", catalog.body().path("thoughtLevels").get(0).path("id").asString());
        assertNotNull(profile.catalog(AcpProfile.configOptions(initial)),
            "the earlier receipt is still a valid catalogue of its own moment");
    }

    @Test void aReceiptWithoutConfigOptionsProducesNoCatalog() {
        assertNull(profile.catalog(JSON.readTree("{\"sessionId\":\"s1\"}")));
    }

    @Test void theThoughtLevelOfAReceiptIsReadOnlyFromItsOwnOption() {
        assertEquals("high", AcpProfile.thoughtLevel(JSON.readTree(
            "{\"configOptions\":[{\"id\":\"thought_level\",\"currentValue\":\"high\"}]}")));
        assertNull(AcpProfile.thoughtLevel(JSON.readTree("{\"configOptions\":[{\"id\":\"mode\"}]}")));
    }

    @Test void resumeBindsTheRequestedSessionEvenWhenTheReceiptOmitsIt() {
        JsonNode withoutId=JSON.readTree("{\"models\":{\"currentModelId\":\"hy3\"}}");
        var resumed=profile.session(withoutId,new SessionRequest("session-7",null,null,null,"/work/project",Map.of()));
        assertEquals("session-7",resumed.nativeSessionId());

        JsonNode mismatched=JSON.readTree("{\"sessionId\":\"session-8\"}");
        assertThrows(IllegalStateException.class,
            ()->profile.session(mismatched,new SessionRequest("session-7",null,null,null,"/work/project",Map.of())));
        assertThrows(IllegalStateException.class,
            ()->profile.session(JSON.readTree("{}"),SessionRequest.fresh("/work/project")),
            "a fresh session that the native side did not bind must fail loudly");
    }

    private Optional<AgentSignal> signal(String frame){return profile.normalize(JSON.readTree(frame));}

    private static Path cwd(){return Path.of("").toAbsolutePath().normalize();}
}
