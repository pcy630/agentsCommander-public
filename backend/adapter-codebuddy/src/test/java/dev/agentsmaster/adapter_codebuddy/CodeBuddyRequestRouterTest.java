package dev.agentsmaster.adapter_codebuddy;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

class CodeBuddyRequestRouterTest {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    /** Verbatim params of the real acp-permission-allow.json frame (option ids are NOT the ACP spec names). */
    private static final String PERMISSION_PARAMS="{\"sessionId\":\"01a13a2b\",\"options\":[{\"kind\":\"allow_always\",\"name\":\"Always Allow\",\"optionId\":\"allow_always\"},{\"kind\":\"allow_once\",\"name\":\"Allow\",\"optionId\":\"allow\"},{\"kind\":\"reject_once\",\"name\":\"Reject\",\"optionId\":\"reject\"}],\"toolCall\":{\"toolCallId\":\"chatcmpl\",\"rawInput\":{\"command\":\"echo CMDPROOF-command-16220\",\"description\":\"Echo the proof string\"},\"_meta\":{\"codebuddy.ai/toolName\":\"Bash\"}},\"_meta\":{\"codebuddy.ai/requestId\":\"01a13a2b\"}}";
    private static final String PERMISSION_FRAME="{\"jsonrpc\":\"2.0\",\"id\":0,\"method\":\"session/request_permission\",\"params\":"+PERMISSION_PARAMS+"}";

    /** Captures flushed frames so tests can assert exactly what the router put on the wire. */
    private static final class Capture extends ByteArrayOutputStream {
        final LinkedBlockingQueue<JsonNode> frames=new LinkedBlockingQueue<>();
        @Override public synchronized void flush(){var line=toString(StandardCharsets.UTF_8);reset();if(!line.isBlank())frames.add(JSON.readTree(line));}
    }
    /** Builds a JSON-RPC result envelope echoing the given native id. */
    private static String result(JsonNode id,JsonNode body){return JSON.writeValueAsString(JSON.createObjectNode().put("jsonrpc","2.0").set("id",id).set("result",body));}

    @Test void realPermissionFrameYieldsOfferedOptionsAndReplyEchoesNativeId() throws Exception {
        var output=new Capture();var sink=new CopyOnWriteArrayList<JsonNode>();
        try(var router=new CodeBuddyRequestRouter(output,sink::add,Duration.ofSeconds(2))) {
            router.receive(PERMISSION_FRAME);
            var requests=router.permissionRequests();
            assertEquals(1,requests.size());
            var request=requests.getFirst();
            assertEquals(List.of("allow_always","allow","reject"),request.optionIds());
            assertEquals("Bash",request.toolName());
            assertEquals("01a13a2b",request.sessionId());
            assertTrue(sink.isEmpty(),"a permission request must not also be forwarded as a notification");
            router.replyPermission(request.requestId(),"allow").get(1,TimeUnit.SECONDS);
            var reply=output.frames.poll(1,TimeUnit.SECONDS);
            assertEquals(JSON.readTree("{\"jsonrpc\":\"2.0\",\"id\":0,\"result\":{\"outcome\":{\"outcome\":\"selected\",\"optionId\":\"allow\"}}}"),reply);
        }
    }

    @Test void replyPermissionRejectsUnlistedOptionAndConsumedRequest() throws Exception {
        var output=new Capture();
        try(var router=new CodeBuddyRequestRouter(output,ignored->{},Duration.ofSeconds(2))) {
            router.receive(PERMISSION_FRAME);
            var request=router.permissionRequests().getFirst();
            assertThrows(IllegalArgumentException.class,()->router.replyPermission(request.requestId(),"allow_once"));
            assertThrows(IllegalArgumentException.class,()->router.replyPermission("missing","allow"));
            assertTrue(output.frames.isEmpty(),"a rejected reply must never reach the wire");
            router.replyPermission(request.requestId(),"allow").get(1,TimeUnit.SECONDS);
            assertThrows(IllegalArgumentException.class,()->router.replyPermission(request.requestId(),"allow"));
        }
    }

    @Test void initializeFailsOnUnsupportedProtocolVersionAndCancelIsAnIdlessNotification() throws Exception {
        var output=new Capture();
        try(var router=new CodeBuddyRequestRouter(output,ignored->{},Duration.ofSeconds(2))) {
            var initialized=router.initialize("agentsMaster-C0","0.1.0");
            var request=output.frames.poll(1,TimeUnit.SECONDS);
            assertEquals("initialize",request.path("method").asString());
            assertEquals(1,request.path("params").path("protocolVersion").asInt());
            assertEquals("agentsMaster-C0",request.path("params").path("clientInfo").path("name").asString());
            router.receive(result(request.path("id"),JSON.createObjectNode().put("protocolVersion",2)));
            assertThrows(ExecutionException.class,()->initialized.get(1,TimeUnit.SECONDS));

            router.cancel("session-1").get(1,TimeUnit.SECONDS);
            var cancel=output.frames.poll(1,TimeUnit.SECONDS);
            assertEquals("session/cancel",cancel.path("method").asString());
            assertEquals("session-1",cancel.path("params").path("sessionId").asString());
            assertFalse(cancel.has("id"),"session/cancel is a notification with no id");
        }
    }

    @Test void offeredOptionsKeepTheirNameAndKindInTheRecordedOrder() throws Exception {
        try(var router=new CodeBuddyRequestRouter(new Capture(),ignored->{},Duration.ofSeconds(2))) {
            router.receive(PERMISSION_FRAME);
            var request=router.permissionRequests().getFirst();
            assertEquals(List.of("allow_always","allow","reject"),request.optionIds());
            assertEquals(List.of("allow_always","allow_once","reject_once"),
                request.options().stream().map(CodeBuddyRequestRouter.PermissionOption::kind).toList());
            assertEquals(List.of("Always Allow","Allow","Reject"),
                request.options().stream().map(CodeBuddyRequestRouter.PermissionOption::name).toList());
        }
    }

    @Test void setConfigOptionWritesThePinnedControlRequestAndIsAnswered() throws Exception {
        var output=new Capture();
        try(var router=new CodeBuddyRequestRouter(output,ignored->{},Duration.ofSeconds(2))) {
            var pending=router.setConfigOption("sess","mode","fullAccess");
            var frame=output.frames.poll(1,TimeUnit.SECONDS);
            assertNotNull(frame,"the setter must reach the wire");
            assertEquals("session/set_config_option",frame.path("method").asString());
            assertTrue(frame.get("id").isIntegralNumber(),"session setup uses a client-owned control request id");
            assertEquals("sess",frame.path("params").path("sessionId").asString());
            assertEquals("mode",frame.path("params").path("configId").asString());
            assertEquals("fullAccess",frame.path("params").path("value").asString());
            router.receive(result(frame.path("id"),JSON.readTree("{\"configOptions\":[{\"id\":\"mode\",\"currentValue\":\"fullAccess\"}]}")));
            assertEquals("fullAccess",pending.get(1,TimeUnit.SECONDS).path("configOptions").get(0).path("currentValue").asString());
        }
    }

    @Test void notificationsAndForeignServerRequestsAreForwardedUntouched() throws Exception {
        var sink=new CopyOnWriteArrayList<JsonNode>();
        try(var router=new CodeBuddyRequestRouter(new Capture(),sink::add,Duration.ofSeconds(2))) {
            var update="{\"jsonrpc\":\"2.0\",\"method\":\"session/update\",\"params\":{\"sessionId\":\"s\",\"update\":{\"sessionUpdate\":\"agent_message_chunk\",\"content\":{\"type\":\"text\",\"text\":\"PONG-p\"}}}}";
            router.receive(update);
            assertEquals(1,sink.size());
            assertEquals(JSON.readTree(update),sink.getFirst());
            assertEquals("PONG-p",sink.getFirst().path("params").path("update").path("content").path("text").asString());

            var checkpoint="{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"_codebuddy.ai/checkpoint\",\"params\":{\"event\":\"created\"}}";
            router.receive(checkpoint);
            assertEquals(2,sink.size());
            assertEquals(JSON.readTree(checkpoint),sink.get(1));
        }
    }
}
