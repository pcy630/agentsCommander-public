package dev.agentsmaster.adapter_codebuddy;

import dev.agentsmaster.adapter_api.AgentSignal;
import dev.agentsmaster.adapter_api.AgentSignalType;
import dev.agentsmaster.adapter_api.driver.AgentSignalSink;
import dev.agentsmaster.adapter_api.driver.DeliveryEvidence;
import dev.agentsmaster.adapter_api.driver.DriverSession;
import dev.agentsmaster.adapter_api.driver.DriverSignal;
import dev.agentsmaster.adapter_api.driver.InterruptResult;
import dev.agentsmaster.adapter_api.driver.SessionRequest;
import dev.agentsmaster.adapter_api.driver.TurnAttachment;
import dev.agentsmaster.adapter_api.driver.TurnIntent;
import dev.agentsmaster.adapter_api.EofState;
import dev.agentsmaster.runtime.RuntimeIo;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The state machine over fake pipes: one recorded turn, the admission facts, and the two answers ACP
 * requires a client to give.
 */
class AcpDriverTest {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private static final long WAIT_SECONDS=5;
    private static final Path WORKSPACE=Path.of("").toAbsolutePath().normalize();

    @TempDir Path directory;

    @Test void parityReplayYieldsTheSharedSignalSequenceAndOneCleanClose() throws Exception {
        try(var harness=new Harness()) {
            harness.replayParityTurn();
            assertEquals(expectedSignals(),harness.sink.types(),
                "the interleaved reasoning and unknown notification must not appear");
            assertEquals(EofState.CLEAN,harness.sink.closedEof(),"the stream ended at end-of-file, not on a broken pipe");
            assertEquals(1,harness.sink.closedCount(),"the end of the stream is published once");
            assertEquals(1,harness.count(AgentSignalType.TURN_STARTED),"a turn is started once");

            AgentSignal decision=harness.sink.first(AgentSignalType.DECISION_REQUEST);
            assertTrue(decision.payload().path("nativeRef").isString());
            assertEquals("server-1",decision.payload().path("nativeRef").asString());
            var optionIds=new ArrayList<String>();
            var optionKinds=new ArrayList<String>();
            for(JsonNode option:decision.payload().path("options")) {
                optionIds.add(option.path("id").asString());
                optionKinds.add(option.path("kind").asString());
            }
            assertEquals(List.of("allow-once","reject-once"),optionIds);
            assertTrue(optionKinds.contains("reject_once"),"the user's refusal is carried, never filtered");
        }
    }

    @Test void submitReportsWrittenAndThePromptResultIsTheTerminal() throws Exception {
        try(var harness=new Harness()) {
            assertEquals(DeliveryEvidence.Kind.WRITTEN,harness.evidence.kind(),"ACP has no native admission ack");
            assertEquals(harness.promptId,harness.evidence.reference());
            assertEquals(1,harness.count(AgentSignalType.TURN_STARTED));

            harness.driver.receive(result(harness.promptId,"end_turn"));
            assertEquals(AgentSignalType.TURN_COMPLETED,harness.sink.lastType());
            assertFalse(harness.sink.closed(),"a terminal is not a close");
        }
    }

    @Test void interruptWithoutASessionIsReportedAsUnsupported() throws Exception {
        var io=new FakeIo();
        var sink=new RecordingSink();
        try(var driver=new AcpDriver(io,sink)) {
            InterruptResult result=driver.interrupt().toCompletableFuture().get(WAIT_SECONDS,TimeUnit.SECONDS);
            assertFalse(result.requested());
            assertNotNull(result.reason());
            assertTrue(io.stdin.frames().isEmpty(),"nothing is written when there is no session to cancel");
        }
    }

    @Test void interruptWithASessionWritesTheCancelNotification() throws Exception {
        try(var harness=new Harness()) {
            InterruptResult result=harness.driver.interrupt().toCompletableFuture().get(WAIT_SECONDS,TimeUnit.SECONDS);
            assertTrue(result.requested(),"requested is not stopped; here it only means the frame was written");
            assertEquals("session-parity",result.nativeReference());
            JsonNode cancel=harness.io.stdin.awaitFrame(2);
            assertEquals("session/cancel",cancel.path("method").asString());
            assertFalse(cancel.has("id"),"a cancel is a notification");
            assertEquals("session-parity",cancel.path("params").path("sessionId").asString());
        }
    }

    @Test void rejectingAServerRequestSendsAJsonRpcError() throws Exception {
        try(var harness=new Harness()) {
            harness.driver.receive(permissionRequest(5));
            AgentSignal decision=harness.sink.first(AgentSignalType.DECISION_REQUEST);
            harness.driver.reject(decision.payload().get("nativeRef"),"-32601","not supported here")
                .toCompletableFuture().get(WAIT_SECONDS,TimeUnit.SECONDS);

            JsonNode reply=harness.io.stdin.awaitFrame(2);
            assertFalse(reply.has("result"));
            assertEquals(-32601,reply.path("error").path("code").asInt());
            assertEquals("not supported here",reply.path("error").path("message").asString());
            assertTrue(reply.path("id").isIntegralNumber(),"the native id is echoed with its own JSON type");
            assertEquals(5,reply.path("id").asInt());
        }
    }

    @Test void answeringADecisionSendsTheSelectedOutcome() throws Exception {
        try(var harness=new Harness()) {
            harness.driver.receive(permissionRequest(7));
            AgentSignal decision=harness.sink.first(AgentSignalType.DECISION_REQUEST);
            DeliveryEvidence evidence=harness.driver.answer(decision.payload().get("nativeRef"),
                    JSON.readTree("{\"optionId\":\"reject-once\"}"))
                .toCompletableFuture().get(WAIT_SECONDS,TimeUnit.SECONDS);
            assertEquals(DeliveryEvidence.Kind.WRITTEN,evidence.kind());

            JsonNode reply=harness.io.stdin.awaitFrame(2);
            assertEquals("selected",reply.path("result").path("outcome").path("outcome").asString());
            assertEquals("reject-once",reply.path("result").path("outcome").path("optionId").asString());
        }
    }

    @Test void anUnsupportedServerRequestIsRefusedAndPublishesNothing() throws Exception {
        try(var harness=new Harness()) {
            harness.driver.receive("""
                {"jsonrpc":"2.0","id":"srv-9","method":"fs/read_text_file","params":{"path":"/etc/passwd"}}
                """.trim());
            JsonNode reply=harness.io.stdin.awaitFrame(2);
            assertEquals(-32601,reply.path("error").path("code").asInt());
            assertEquals("srv-9",reply.path("id").asString());
            assertEquals(List.of(AgentSignalType.TURN_STARTED),harness.sink.types(),
                "an unsupported interaction is not agent output");
        }
    }

    /**
     * A model switch changes which thinking levels are offered, so the session's catalogue must be the set
     * the <em>last</em> receipt reported.
     *
     * <p>The initial {@code session/new} answer describes model A. After {@code set_config_option(model, B)}
     * the CLI answers with B's options; a driver that returned `session.catalog` would keep offering A's
     * levels for B, which is the defect this asserts away.
     */
    @Test void theLastReceiptDecidesTheCatalogueAndTheLevelsStayWithTheirModel() throws Exception {
        var io=new FakeIo();
        try(var driver=new AcpDriver(io,new RecordingSink())) {
            var opened=driver.openSession(new SessionRequest(null,"model-b",null,null,null,
                WORKSPACE.toString(),java.util.Map.of())).toCompletableFuture();
            driver.receive(response(io.stdin.awaitFrame(0).path("id"),"""
                {"sessionId":"session-switch",
                 "configOptions":[
                   {"id":"model","currentValue":"model-a","options":[
                      {"value":"model-a","name":"A"},{"value":"model-b","name":"B"}]},
                   {"id":"thought_level","currentValue":"a1","options":[
                      {"value":"a1","name":"A one"},{"value":"a2","name":"A two"}]}]}
                """));
            JsonNode model=io.stdin.awaitFrame(1);
            assertEquals("session/set_config_option",model.path("method").asString());
            driver.receive(response(model.path("id"),"""
                {"configOptions":[
                   {"id":"model","currentValue":"model-b","options":[
                      {"value":"model-a","name":"A"},{"value":"model-b","name":"B"}]},
                   {"id":"thought_level","currentValue":"b1","options":[
                      {"value":"b1","name":"B one"}]}]}
                """));

            var session=opened.get(WAIT_SECONDS,TimeUnit.SECONDS);
            assertEquals("model-b",session.applied().model());
            assertEquals("b1",session.applied().thoughtLevel(), "applied includes every field in the final receipt");
            JsonNode models=session.catalog().body().path("models");
            assertEquals("model-b",models.get(1).path("id").asString());
            assertEquals(1,models.get(1).path("thoughtLevels").size(),
                "the levels of the receipt that installed model-b");
            assertEquals("b1",models.get(1).path("thoughtLevels").get(0).path("id").asString());
            assertTrue(models.get(0).path("thoughtLevels").isEmpty(),
                "model-a is not offered model-b's levels");
            assertEquals(1,session.catalog().body().path("thoughtLevels").size(),
                "the flat array repeats the observed set, not a provider-wide menu");
            assertEquals("b1",session.catalog().body().path("thoughtLevels").get(0).path("id").asString());
        }
    }

    /**
     * A configuration update the agent publishes after the session is bound cannot rewrite the catalogue.
     *
     * <p>A normal run's catalogue is written under the model it observed; if a later notification (or a later
     * turn's own switch) changed it, one model's observation would be replaced by another's. The driver's
     * answer is a snapshot of its receipts, and `config_option_update` stays a notification the profile
     * understands and deliberately does not publish.
     */
    @Test void aLaterEffortReceiptThatChangesTheModelFailsTheFinalSelectionCheck() throws Exception {
        var io = new FakeIo();
        try (var driver = new AcpDriver(io, new RecordingSink())) {
            var opened = driver.openSession(new SessionRequest(null, "model-b", null, null, "high",
                WORKSPACE.toString(), java.util.Map.of())).toCompletableFuture();
            driver.receive(response(io.stdin.awaitFrame(0).path("id"),
                "{\"sessionId\":\"switch\",\"configOptions\":[{\"id\":\"model\",\"currentValue\":\"model-a\"}]}"));
            driver.receive(response(io.stdin.awaitFrame(1).path("id"),
                "{\"configOptions\":[{\"id\":\"model\",\"currentValue\":\"model-b\"}]}"));
            driver.receive(response(io.stdin.awaitFrame(2).path("id"),
                "{\"configOptions\":[{\"id\":\"model\",\"currentValue\":\"model-c\"},{\"id\":\"thought_level\",\"currentValue\":\"high\"}]}"));
            var session = opened.get(WAIT_SECONDS, TimeUnit.SECONDS);
            assertEquals("model-c", session.applied().model());
            assertFalse(session.applied().verified());
        }
    }

    @Test void aLaterConfigurationUpdateIsNotAppliedToTheOpenedSessionsCatalogue() throws Exception {
        var io=new FakeIo();
        try(var driver=new AcpDriver(io,new RecordingSink())) {
            var opened=driver.openSession(new SessionRequest(null,"model-b",null,null,null,
                WORKSPACE.toString(),java.util.Map.of())).toCompletableFuture();
            driver.receive(response(io.stdin.awaitFrame(0).path("id"),"""
                {"sessionId":"session-update",
                 "configOptions":[
                   {"id":"model","currentValue":"model-b","options":[
                      {"value":"model-a","name":"A"},{"value":"model-b","name":"B"}]},
                   {"id":"thought_level","currentValue":"b1","options":[
                      {"value":"b1","name":"B one"}]}]}
                """));
            JsonNode model=io.stdin.awaitFrame(1);
            driver.receive(response(model.path("id"),"""
                {"configOptions":[
                   {"id":"model","currentValue":"model-b","options":[
                      {"value":"model-a","name":"A"},{"value":"model-b","name":"B"}]},
                   {"id":"thought_level","currentValue":"b1","options":[
                      {"value":"b1","name":"B one"}]}]}
                """));
            var session=opened.get(WAIT_SECONDS,TimeUnit.SECONDS);
            JsonNode before=session.catalog().body();

            driver.receive("""
                {"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"session-update",
                 "update":{"sessionUpdate":"config_option_update","configOptions":[
                   {"id":"model","currentValue":"model-a","options":[{"value":"model-a","name":"A"}]},
                   {"id":"thought_level","currentValue":"a2","options":[{"value":"a2","name":"A two"}]}]}}}
                """.trim());

            assertEquals(before,session.catalog().body(),
                "the catalogue is a snapshot of the receipts, not a live view of notifications");
            assertEquals("b1",session.catalog().body().path("thoughtLevels").get(0).path("id").asString());
        }
    }

    @Test void anExplicitModelAndModeAreAppliedAfterTheSessionExists() throws Exception {
        var io=new FakeIo();
        var sink=new RecordingSink();
        try(var driver=new AcpDriver(io,sink)) {
            var opened=driver.openSession(new SessionRequest(null,"hy4-preview","fullAccess",null,
                WORKSPACE.toString(),java.util.Map.of())).toCompletableFuture();
            driver.receive(response(io.stdin.awaitFrame(0).path("id"),"""
                {"sessionId":"session-sel","models":{"availableModels":[],"currentModelId":"default-model"},
                 "modes":{"availableModes":[],"currentModeId":"default"}}
                """));
            // ACP cannot carry either choice in session/new, so each one is a separate call whose own
            // receipt is the only evidence that it took effect.
            JsonNode model=io.stdin.awaitFrame(1);
            assertEquals("session/set_config_option",model.path("method").asString());
            assertEquals("model",model.path("params").path("configId").asString());
            assertEquals("hy4-preview",model.path("params").path("value").asString());
            driver.receive(response(model.path("id"),"""
                {"configOptions":[{"id":"model","currentValue":"hy4-preview"}]}
                """));

            JsonNode mode=io.stdin.awaitFrame(2);
            assertEquals("mode",mode.path("params").path("configId").asString());
            driver.receive(response(mode.path("id"),"""
                {"configOptions":[{"id":"mode","currentValue":"fullAccess"}]}
                """));

            var session=opened.get(WAIT_SECONDS,TimeUnit.SECONDS);
            assertEquals("hy4-preview",session.applied().model());
            assertEquals("fullAccess",session.applied().approvalPolicy());
            assertTrue(session.applied().verified(),"both values came back as requested");
        }
    }

    @Test void aModeThatComesBackDifferentIsRecordedAsUnverified() throws Exception {
        var io=new FakeIo();
        try(var driver=new AcpDriver(io,new RecordingSink())) {
            var opened=driver.openSession(new SessionRequest(null,null,"fullAccess",null,
                WORKSPACE.toString(),java.util.Map.of())).toCompletableFuture();
            driver.receive(response(io.stdin.awaitFrame(0).path("id"),"""
                {"sessionId":"session-sel","models":{"currentModelId":"default-model"},
                 "modes":{"currentModeId":"default"}}
                """));
            JsonNode mode=io.stdin.awaitFrame(1);
            driver.receive(response(mode.path("id"),"""
                {"configOptions":[{"id":"mode","currentValue":"default"}]}
                """));
            var session=opened.get(WAIT_SECONDS,TimeUnit.SECONDS);
            assertEquals("default",session.applied().approvalPolicy(),"the receipt wins over the request");
            assertFalse(session.applied().verified(),"a refused switch must not be reported as applied");
        }
    }

    @Test void readOnlyRefusesAWritePermissionWithoutPublishingAQuestion() throws Exception {
        var io=new FakeIo();
        var sink=new RecordingSink();
        try(var driver=new AcpDriver(io,sink)) {
            openReadOnlySession(driver,io);
            driver.receive(permissionRequest(11,"Bash"));

            JsonNode reply=io.stdin.awaitFrame(1);
            assertEquals("selected",reply.path("result").path("outcome").path("outcome").asString());
            assertEquals("reject-once",reply.path("result").path("outcome").path("optionId").asString(),
                "the agent's own rejection kind is what this client selects");
            assertEquals(0,sink.signals().stream().filter(s->s.type()==AgentSignalType.DECISION_REQUEST).count(),
                "a refused write never becomes a question the user could approve");
        }
    }

    @Test void anAutoRefusedRequestCanNeverBeAnsweredASecondTime() throws Exception {
        var io=new FakeIo();
        var sink=new RecordingSink();
        try(var driver=new AcpDriver(io,sink)) {
            openReadOnlySession(driver,io);
            driver.receive(permissionRequest(12,"Write"));
            io.stdin.awaitFrame(1);
            int written=io.stdin.lines.size();

            var second=driver.answer(JSON.readTree("12"),JSON.readTree("{\"optionId\":\"allow-once\"}"));
            assertThrows(java.util.concurrent.ExecutionException.class,
                ()->second.toCompletableFuture().get(WAIT_SECONDS,TimeUnit.SECONDS));
            assertEquals(written,io.stdin.lines.size(),"a consumed native request is never answered twice");
        }
    }

    @Test void readOnlyStillLetsAReadPermissionReachTheUser() throws Exception {
        var io=new FakeIo();
        var sink=new RecordingSink();
        try(var driver=new AcpDriver(io,sink)) {
            openReadOnlySession(driver,io);
            driver.receive(permissionRequest(13,"Read"));

            AgentSignal decision=sink.first(AgentSignalType.DECISION_REQUEST);
            assertEquals("Read",decision.payload().path("question").asString());
            driver.answer(decision.payload().get("nativeRef"),JSON.readTree("{\"optionId\":\"allow-once\"}"))
                .toCompletableFuture().get(WAIT_SECONDS,TimeUnit.SECONDS);
            JsonNode reply=io.stdin.awaitFrame(1);
            assertEquals("allow-once",reply.path("result").path("outcome").path("optionId").asString());
        }
    }

    @Test void anAsynchronouslyFailedRefusalPublishesATruncatedCloseAndNoTerminal() throws Exception {
        var io=new ToggleIo();
        var sink=new RecordingSink();
        try(var driver=new AcpDriver(io,sink)) {
            var opened=driver.openSession(new SessionRequest(null,null,null,null,WORKSPACE.toString(),
                java.util.Map.of("readOnly","true"))).toCompletableFuture();
            driver.receive(response(io.capture.awaitFrame(0).path("id"),"""
                {"sessionId":"session-readonly","modes":{"currentModeId":"default"}}
                """));
            opened.get(WAIT_SECONDS,TimeUnit.SECONDS);
            io.failWrites=true;

            driver.receive(permissionRequest(14,"Bash"));

            assertTrue(sink.awaitClosed(),
                "the driver itself must report the end; the test closes neither stdout nor the driver");
            assertEquals(EofState.TRUNCATED,sink.closedEof(),"the stream was cut, not cleanly finished");
            assertEquals(1,sink.closedCount(),"the existing end fact is published exactly once");
            assertEquals(0,sink.signals().stream()
                .filter(s->s.type()==AgentSignalType.DECISION_REQUEST).count());
            assertEquals(0,sink.signals().stream()
                .filter(s->s.type()==AgentSignalType.TURN_FAILED||s.type()==AgentSignalType.TURN_COMPLETED).count(),
                "an unknown delivery is not reported as a native refusal or terminal");
            assertEquals(1,io.capture.lines.size(),
                "the failed reply is not retried; only the session request was ever written");
        }
    }

    @Test void imagesWithoutTheDeclaredCapabilityAreRefusedAndNothingIsWritten() throws Exception {
        // The agent said "no" (left), and did not say (right): both refuse an image turn, because ACP only
        // permits an image block for an agent that answered true.
        for(String capabilities:List.of("{\"promptCapabilities\":{\"image\":false}}","{\"promptCapabilities\":{}}")) {
            try(var harness=new AttachmentHarness(capabilities)) {
                DeliveryEvidence evidence=harness.submit(harness.imageTurn());

                assertEquals(DeliveryEvidence.Kind.REFUSED,evidence.kind(),"no downgrade to text, no write");
                assertTrue(evidence.detail().contains("promptCapabilities.image"),
                    "the refusal names the missing capability: "+evidence.detail());
                assertTrue(harness.prompts().isEmpty(),"the prompt was never written");
                assertEquals(0,harness.count(AgentSignalType.TURN_STARTED),"a refused turn is not started");
            }
        }
    }

    @Test void imagesWithTheDeclaredCapabilityAreWrittenAsImageBlocks() throws Exception {
        byte[] png={7,7,7,7};
        try(var harness=new AttachmentHarness("{\"promptCapabilities\":{\"image\":true}}")) {
            DeliveryEvidence evidence=harness.submit(new TurnIntent("session-attach","what is this",
                List.of(harness.image(png))));

            assertEquals(DeliveryEvidence.Kind.WRITTEN,evidence.kind());
            assertEquals(1,harness.count(AgentSignalType.TURN_STARTED));
            List<JsonNode> prompts=harness.prompts();
            assertEquals(1,prompts.size());
            JsonNode prompt=prompts.get(0).path("params").path("prompt");
            assertEquals(2,prompt.size());
            assertEquals("text",prompt.get(0).path("type").asString());
            assertEquals("image",prompt.get(1).path("type").asString());
            assertEquals("image/png",prompt.get(1).path("mimeType").asString());
            assertArrayEquals(png,java.util.Base64.getDecoder().decode(prompt.get(1).path("data").asString()));
        }
    }

    @Test void aPromptOverTheWriteBudgetIsRefusedBeforeItIsWritten() throws Exception {
        // 6.5 MiB of image bytes base64-expands past the transport's 8 MiB frame budget.
        byte[] large=new byte[6_500_000];
        try(var harness=new AttachmentHarness("{\"promptCapabilities\":{\"image\":true}}")) {
            DeliveryEvidence evidence=harness.submit(new TurnIntent("session-attach","big",
                List.of(harness.image(large))));

            assertEquals(DeliveryEvidence.Kind.REFUSED,evidence.kind());
            assertTrue(evidence.detail().contains(String.valueOf(CodeBuddyAcpTransport.BYTE_BUDGET)),
                "the refusal names the budget it exceeded: "+evidence.detail());
            assertTrue(harness.prompts().isEmpty(),"the oversized prompt was never handed to the transport");
            assertEquals(0,harness.count(AgentSignalType.TURN_STARTED));
        }
    }

    @Test void anUnreadableImageIsRefusedWithoutWritingAPrompt() throws Exception {
        try(var harness=new AttachmentHarness("{\"promptCapabilities\":{\"image\":true}}")) {
            DeliveryEvidence evidence=harness.submit(new TurnIntent("session-attach","see this",
                List.of(new TurnAttachment(TurnAttachment.Kind.IMAGE,
                    directory.resolve("gone.png").toString(),"gone.png","image/png",10,null))));

            assertEquals(DeliveryEvidence.Kind.REFUSED,evidence.kind(),
                "an unknown delivery would make a retry look safe for a file that will never be readable");
            assertTrue(evidence.detail().contains("gone.png"));
            assertTrue(harness.prompts().isEmpty());
        }
    }

    private static void openReadOnlySession(AcpDriver driver,FakeIo io) throws Exception {
        var opened=driver.openSession(new SessionRequest(null,null,null,null,WORKSPACE.toString(),
            java.util.Map.of("readOnly","true"))).toCompletableFuture();
        JsonNode request=io.stdin.awaitFrame(0);
        driver.receive(response(request.path("id"),"""
            {"sessionId":"session-readonly","modes":{"currentModeId":"default"}}
            """));
        opened.get(WAIT_SECONDS,TimeUnit.SECONDS);
    }

    private static String permissionRequest(int id,String toolName){
        return """
            {"jsonrpc":"2.0","id":%d,"method":"session/request_permission","params":{"sessionId":"session-parity",
             "toolCall":{"toolCallId":"call-9","title":"%s","_meta":{"codebuddy.ai/toolName":"%s"}},
             "options":[{"optionId":"allow-once","name":"Allow once","kind":"allow_once"},
                        {"optionId":"reject-once","name":"Reject once","kind":"reject_once"}]}}
            """.formatted(id,toolName,toolName).trim();
    }

    /** One driver over fake pipes, with a session already bound and one turn already admitted. */
    private static final class Harness implements AutoCloseable {
        final FakeIo io=new FakeIo();
        final RecordingSink sink=new RecordingSink();
        final AcpDriver driver;
        final DriverSession session;
        final DeliveryEvidence evidence;
        final String promptId;

        Harness() throws Exception {
            driver=new AcpDriver(io,sink);
            var opened=driver.openSession(SessionRequest.fresh(WORKSPACE.toString())).toCompletableFuture();
            JsonNode request=io.stdin.awaitFrame(0);
            assertEquals("session/new",request.path("method").asString());
            driver.receive(response(request.path("id"),"""
                {"sessionId":"session-parity","models":{"availableModels":[],"currentModelId":"hy4-preview"},
                 "modes":{"availableModes":[],"currentModeId":"default"}}
                """));
            session=opened.get(WAIT_SECONDS,TimeUnit.SECONDS);

            evidence=driver.submit(new TurnIntent("session-parity","go"))
                .toCompletableFuture().get(WAIT_SECONDS,TimeUnit.SECONDS);
            promptId=evidence.reference();
            assertEquals("session/prompt",io.stdin.awaitFrame(1).path("method").asString());
        }

        long count(AgentSignalType type){
            return sink.signals().stream().filter(signal->signal.type()==type).count();
        }

        /** Feeds the recorded ACP turn, then closes the writing end so the pump sees a clean end. */
        void replayParityTurn() throws IOException {
            JsonNode fixture=JSON.readTree(Files.readString(parity().resolve("acp-turn.json")));
            for(JsonNode frame:fixture.path("frames")) {
                // The terminal's id is the correlation the driver itself chose; only the JSON type matters,
                // so the placeholder is replaced with the bare number, exactly as the agent would echo it.
                driver.receive(JSON.writeValueAsString(frame).replace("\"<prompt>\"",promptId));
            }
            io.endOfStream();
            assertTrue(sink.awaitClosed(),"end-of-file must be reported to the executor");
        }

        @Override public void close(){driver.close();}
    }

    /**
     * A driver that answered the handshake with the given {@code agentCapabilities}, bound one session and
     * wrote nothing else — the state a real run is in just before the first user turn.
     */
    private final class AttachmentHarness implements AutoCloseable {
        final FakeIo io=new FakeIo();
        final RecordingSink sink=new RecordingSink();
        final AcpDriver driver;

        AttachmentHarness(String agentCapabilities) throws Exception {
            driver=new AcpDriver(io,sink);
            var handshake=driver.initialize().toCompletableFuture();
            JsonNode initialize=io.stdin.awaitFrame(0);
            assertEquals("initialize",initialize.path("method").asString());
            driver.receive(response(initialize.path("id"),
                "{\"protocolVersion\":1,\"agentCapabilities\":"+agentCapabilities+"}"));
            handshake.get(WAIT_SECONDS,TimeUnit.SECONDS);

            var opened=driver.openSession(SessionRequest.fresh(WORKSPACE.toString())).toCompletableFuture();
            JsonNode session=io.stdin.awaitFrame(1);
            assertEquals("session/new",session.path("method").asString());
            driver.receive(response(session.path("id"),"{\"sessionId\":\"session-attach\"}"));
            opened.get(WAIT_SECONDS,TimeUnit.SECONDS);
        }

        DeliveryEvidence submit(TurnIntent intent) throws Exception {
            return driver.submit(intent).toCompletableFuture().get(WAIT_SECONDS,TimeUnit.SECONDS);
        }

        /** The prompt frames really written; the handshake and the session call are not prompts. */
        List<JsonNode> prompts(){
            return io.stdin.frames().stream()
                .filter(frame->"session/prompt".equals(frame.path("method").asString())).toList();
        }

        long count(AgentSignalType type){
            return sink.signals().stream().filter(signal->signal.type()==type).count();
        }

        TurnIntent imageTurn() throws IOException {
            return new TurnIntent("session-attach","look",List.of(image(new byte[]{1,2,3})));
        }

        TurnAttachment image(byte[] bytes) throws IOException {
            return image("shot.png",bytes);
        }

        TurnAttachment image(String name,byte[] bytes) throws IOException {
            Path file=Files.write(directory.resolve(name),bytes);
            return new TurnAttachment(TurnAttachment.Kind.IMAGE,file.toString(),name,"image/png",bytes.length,null);
        }

        @Override public void close(){driver.close();}
    }

    private static String permissionRequest(int id){
        return """
            {"jsonrpc":"2.0","id":%d,"method":"session/request_permission","params":{"sessionId":"session-parity",
             "toolCall":{"toolCallId":"call-9","title":"shell"},
             "options":[{"optionId":"allow-once","name":"Allow once","kind":"allow_once"},
                        {"optionId":"reject-once","name":"Reject once","kind":"reject_once"}]}}
            """.formatted(id).trim();
    }
    private static String result(String id,String stopReason){
        return "{\"jsonrpc\":\"2.0\",\"id\":"+id+",\"result\":{\"stopReason\":\""+stopReason+"\"}}";
    }

    private static String response(JsonNode id,JsonNode body){
        return JSON.writeValueAsString(JSON.createObjectNode().put("jsonrpc","2.0").set("id",id).set("result",body));
    }

    private static String response(JsonNode id,String body){return response(id,JSON.readTree(body));}

    /** The shared parity contract: the same semantic arc both protocols must normalize identically. */
    private static List<AgentSignalType> expectedSignals() throws IOException {
        JsonNode expected=JSON.readTree(Files.readString(parity().resolve("expected-sequence.json")));
        var types=new ArrayList<AgentSignalType>();
        for(JsonNode signal:expected.path("signals"))types.add(AgentSignalType.valueOf(signal.asString()));
        return List.copyOf(types);
    }

    /** Surefire runs with the module as cwd; the repository root is two levels up. */
    private static Path parity(){
        Path direct=Path.of("../../protocols/public/fixtures/parity");
        return Files.isDirectory(direct)?direct:Path.of("protocols/public/fixtures/parity");
    }

    private static final class RecordingSink implements AgentSignalSink {
        private final List<DriverSignal> received=new CopyOnWriteArrayList<>();

        @Override public void accept(DriverSignal signal){received.add(signal);}

        List<DriverSignal> all(){return List.copyOf(received);}

        List<AgentSignal> signals(){
            var signals=new ArrayList<AgentSignal>();
            for(DriverSignal signal:received)if(signal instanceof DriverSignal.Signal emitted)signals.add(emitted.signal());
            return List.copyOf(signals);
        }

        List<AgentSignalType> types(){
            var types=new ArrayList<AgentSignalType>();
            for(AgentSignal signal:signals())types.add(signal.type());
            return List.copyOf(types);
        }

        AgentSignal first(AgentSignalType type){
            return signals().stream().filter(signal->signal.type()==type).findFirst()
                .orElseThrow(()->new AssertionError("no "+type+" was published"));
        }

        AgentSignalType lastType(){
            List<AgentSignal> signals=signals();
            assertFalse(signals.isEmpty(),"nothing was published");
            return signals.get(signals.size()-1).type();
        }

        boolean closed(){return closedCount()>0;}

        EofState closedEof(){
            for(DriverSignal signal:received)if(signal instanceof DriverSignal.Closed closed)return closed.eof();
            return EofState.UNKNOWN;
        }

        long closedCount(){return received.stream().filter(signal->signal instanceof DriverSignal.Closed).count();}

        boolean awaitClosed(){
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
            while(closedCount()==0&&System.nanoTime()<deadline) {
                try{Thread.sleep(5);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();break;}
            }
            return closedCount()>0;
        }
    }

    /** stdin is captured frame by frame; stdout is a real pipe so the pump sees a real end-of-file. */
    private static final class FakeIo implements RuntimeIo {
        private final Capture stdin=new Capture();
        private final PipedInputStream stdout;
        private final PipedOutputStream writer;

        FakeIo() {
            try {
                stdout=new PipedInputStream(1<<16);
                writer=new PipedOutputStream(stdout);
            } catch(IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }

        @Override public OutputStream stdin(){return stdin;}
        @Override public InputStream stdout(){return stdout;}
        @Override public InputStream stderr(){return InputStream.nullInputStream();}

        /** Closes the writing end, so the pump observes an orderly end of stream. */
        void endOfStream(){
            try{writer.close();}catch(IOException ignored){}
        }
    }

    /** stdin can be switched to fail asynchronously; stdout stays a real pipe. */
    private static final class ToggleIo implements RuntimeIo {
        private final Capture capture=new Capture();
        private final PipedInputStream stdout;
        private final PipedOutputStream writer;
        volatile boolean failWrites;

        ToggleIo() {
            try {
                stdout=new PipedInputStream(1<<16);
                writer=new PipedOutputStream(stdout);
            } catch(IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }

        @Override public OutputStream stdin() {
            return new OutputStream() {
                @Override public void write(int value) throws IOException {
                    if(failWrites) throw new IOException("injected stdin failure");
                    capture.write(value);
                }
                @Override public void write(byte[] bytes,int offset,int length) throws IOException {
                    if(failWrites) throw new IOException("injected stdin failure");
                    capture.write(bytes,offset,length);
                }
                @Override public void flush() {
                    if(!failWrites) capture.flush();
                }
            };
        }
        @Override public InputStream stdout(){return stdout;}
        @Override public InputStream stderr(){return InputStream.nullInputStream();}
    }

    /** Every flushed line is kept verbatim, so a test can assert what really went on the wire. */
    private static final class Capture extends ByteArrayOutputStream {
        private final List<String> lines=new CopyOnWriteArrayList<>();

        @Override public synchronized void flush(){lines.add(toString(StandardCharsets.UTF_8));reset();}

        List<JsonNode> frames(){return lines.stream().map(line->JSON.readTree(line)).toList();}

        JsonNode awaitFrame(int index) throws InterruptedException {
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
            while(lines.size()<=index&&System.nanoTime()<deadline)Thread.sleep(2);
            assertTrue(lines.size()>index,"frame "+index+" was never written");
            return JSON.readTree(lines.get(index));
        }
    }
}
