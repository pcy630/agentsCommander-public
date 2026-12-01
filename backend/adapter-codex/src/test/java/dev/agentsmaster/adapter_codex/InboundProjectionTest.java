package dev.agentsmaster.adapter_codex;

import dev.agentsmaster.adapter_api.AgentSignal;
import dev.agentsmaster.adapter_api.AgentSignalType;
import dev.agentsmaster.adapter_api.SignalOwner;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The classifier that decides what one inbound frame is (design §5.3).
 *
 * <p>It is tested on its own because the difference between "publish", "ignore", "refuse the caller" and
 * "our own failure" is the whole point: a request that produces no reply leaves the CLI waiting, and a
 * refusal that blames the caller's params when the fault is ours misreports the cause.
 */
class InboundProjectionTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static JsonNode frame(String json) { return JSON.readTree(json); }

    private static Optional<AgentSignal> published(JsonNode envelope) {
        return Optional.of(new AgentSignal(AgentSignalType.TEXT_DELTA, SignalOwner.DRIVER, Instant.EPOCH,
            JSON.createObjectNode().put("text", "hello")));
    }

    private static Optional<AgentSignal> silent(JsonNode envelope) { return Optional.empty(); }

    @Test void aFrameThatBecomesASignalIsPublished() {
        var outcome = InboundProjection.project(frame("{\"method\":\"item/agentMessage/delta\",\"params\":{}}"),
            InboundProjectionTest::published);
        assertInstanceOf(InboundProjection.Signal.class, outcome);
        assertEquals(AgentSignalType.TEXT_DELTA, ((InboundProjection.Signal) outcome).signal().type());
    }

    @Test void anUnknownRequestIsUnsupportedAndKeepsItsIdType() {
        var numeric = InboundProjection.project(
            frame("{\"id\":0,\"method\":\"account/refresh\",\"params\":{}}"), InboundProjectionTest::silent);
        var textual = InboundProjection.project(
            frame("{\"id\":\"0\",\"method\":\"account/refresh\",\"params\":{}}"), InboundProjectionTest::silent);
        assertInstanceOf(InboundProjection.Unsupported.class, numeric);
        assertTrue(((InboundProjection.Unsupported) numeric).nativeRef().isIntegralNumber());
        assertTrue(((InboundProjection.Unsupported) textual).nativeRef().isString(),
            "the number 0 and the string \"0\" are different callers");
    }

    @Test void aKnownRequestThatCannotBeRepresentedIsInvalid() {
        var outcome = InboundProjection.project(
            frame("{\"id\":7,\"method\":\"item/tool/requestUserInput\",\"params\":{}}"),
            InboundProjectionTest::silent);
        assertInstanceOf(InboundProjection.Invalid.class, outcome);
        assertEquals("item/tool/requestUserInput", ((InboundProjection.Invalid) outcome).method());
    }

    @Test void aNotificationThatProducesNothingIsIgnored() {
        assertInstanceOf(InboundProjection.Ignored.class, InboundProjection.project(
            frame("{\"method\":\"thread/tokenUsage/updated\",\"params\":{}}"), InboundProjectionTest::silent));
        assertInstanceOf(InboundProjection.Ignored.class, InboundProjection.project(
            frame("{\"params\":{}}"), InboundProjectionTest::published));
    }

    @Test void ourOwnFailureIsReportedAsAnInternalErrorNotAsTheCallersParams() {
        var outcome = InboundProjection.project(frame("{\"id\":\"req-1\",\"method\":\"item/tool/requestUserInput\"}"),
            envelope -> { throw new IllegalStateException("projection exploded"); });
        assertInstanceOf(InboundProjection.Failed.class, outcome);
        var failed = (InboundProjection.Failed) outcome;
        assertEquals("req-1", failed.nativeRef().asString());
        assertTrue(failed.reason().contains("projection exploded"), "the diagnostic keeps our own words");
    }

    @Test void aFailureWithoutACallerIsIgnoredRatherThanAnswered() {
        var outcome = InboundProjection.project(frame("{\"method\":\"thread/tokenUsage/updated\"}"),
            envelope -> { throw new IllegalStateException("projection exploded"); });
        assertInstanceOf(InboundProjection.Ignored.class, outcome);
    }
}
