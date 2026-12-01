package dev.agentsmaster.runtime.provider;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.agentsmaster.adapter_api.AgentSignalType;
import dev.agentsmaster.adapter_api.Dropped;
import dev.agentsmaster.adapter_api.EofState;
import dev.agentsmaster.adapter_api.Mapped;
import dev.agentsmaster.adapter_api.Normalizer;
import dev.agentsmaster.adapter_api.driver.AgentSignalSink;
import dev.agentsmaster.adapter_api.driver.DeliveryEvidence;
import dev.agentsmaster.adapter_api.driver.DriverSignal;
import dev.agentsmaster.adapter_api.driver.SessionRequest;
import dev.agentsmaster.adapter_api.driver.TurnIntent;
import dev.agentsmaster.runtime.RuntimeIo;
import dev.agentsmaster.runtime.process.LaunchSpec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The T4.3 drill, asserted rather than described: a third provider is an addition, not an edit.
 *
 * <p>Three things are checked. The provider satisfies the same three-method seam Codex and ACP satisfy;
 * its normalizer maps every {@link AgentSignalType} and refuses the two kinds of frame it must refuse
 * (understood-but-not-output, and genuinely unknown); and replaying the shared parity arc through it
 * produces exactly the same signal sequence both real drivers produce, with nothing added by the frames
 * the workbench deliberately ignores.
 *
 * <p>Nothing here imports the executor, the queue, the decision repository or the run journal. If the
 * fixture needed one of them, the claim "a new provider does not touch the shared core" would be false.
 */
class EchoProviderContractTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-10-21T00:00:00Z"), ZoneOffset.UTC);

    private final EchoProvider provider = new EchoProvider(CLOCK);

    // ---------------------------------------------------------------- the seam

    @Test void descriptorIsCompleteAndNamesNoModelCatalog() {
        var descriptor = provider.descriptor();
        assertEquals("echo", descriptor.providerId());
        assertEquals("echo-jsonl", descriptor.protocol());
        assertEquals("echo-agent", descriptor.executable());
        assertEquals(List.of("read-only", "never"), descriptor.supportedApprovalModes());
        assertThrows(IllegalArgumentException.class,
            () -> new ProviderDescriptor(" ", "x", "p", "e", List.of()), "an unnamed provider is a bug");
    }

    @Test void launchKeepsEveryValueAsItsOwnArgument(@TempDir Path root) throws IOException {
        Path spaced = Files.createDirectories(root.resolve("my project"));
        var spec = provider.launchSpec(
            new LaunchRequest(spaced, "echo-large", "on-request", "workspace-write", java.util.Map.of("K", "V")));

        assertEquals("echo-agent", spec.executable());
        assertEquals(List.of("--cwd", spaced.toString(), "--model", "echo-large",
            "--ask-for-approval", "on-request", "--sandbox", "workspace-write"), spec.arguments());
        assertEquals(spaced, spec.workingDirectory());
        assertEquals("V", spec.environment().get("K"));
        assertEquals("jsonl", spec.environment().get("ECHO_AGENT_PROTOCOL"));
        assertTrue(spec.stopTimeout().compareTo(LaunchSpec.MAX_STOP_TIMEOUT) <= 0, "a stop must be bounded");
    }

    @Test void launchOmitsChoicesTheUserDidNotMake(@TempDir Path root) {
        var spec = provider.launchSpec(LaunchRequest.of(root));
        assertEquals(List.of("--cwd", root.toString()), spec.arguments(),
            "an unset model/policy/sandbox must not be invented");
    }

    @Test void resumeOfAnUnknownNativeSessionFailsLoudly(@TempDir Path root) {
        var driver = driver(frame -> { });
        var failed = assertThrows(CompletionException.class,
            () -> driver.openSession(new SessionRequest("someone-elses-session", null, null, null,
                root.toString(), null)).toCompletableFuture().join());
        assertInstanceOf(IllegalStateException.class, failed.getCause());
    }

    @Test void submitWithoutAnOpenSessionIsRefusedNotWritten(@TempDir Path root) {
        var emitted = new ArrayList<DriverSignal>();
        var driver = driver(emitted::add);
        var evidence = driver.submit(new TurnIntent("echo-session-1", "hello")).toCompletableFuture().join();
        assertEquals(DeliveryEvidence.Kind.REFUSED, evidence.kind());
        assertTrue(emitted.isEmpty(), "a refused turn must not look like a started one");
    }

    // ------------------------------------------------------------ normalizer

    @Test void everySignalTypeHasAFrameAndTheUnknownsAreDropped() {
        var normalizer = new EchoNormalizer(CLOCK);
        var frames = List.of(
            frame("{\"kind\":\"turn/opened\",\"turnId\":\"t1\"}"),
            frame("{\"kind\":\"text\",\"delta\":\"hi\"}"),
            frame("{\"kind\":\"tool\",\"toolId\":\"t\",\"phase\":\"start\"}"),
            frame("{\"kind\":\"ask\",\"id\":0,\"options\":[\"allow_once\"]}"),
            frame("{\"kind\":\"progress\",\"tokens\":12}"),
            frame("{\"kind\":\"done\"}"),
            frame("{\"kind\":\"failed\",\"reason\":\"boom\"}"),
            frame("{\"kind\":\"cancelled\"}"));
        var expected = List.of(
            AgentSignalType.TURN_STARTED, AgentSignalType.TEXT_DELTA, AgentSignalType.TOOL_ACTIVITY,
            AgentSignalType.DECISION_REQUEST, AgentSignalType.PROGRESS, AgentSignalType.TURN_COMPLETED,
            AgentSignalType.TURN_FAILED, AgentSignalType.TURN_INTERRUPTED);

        assertEquals(AgentSignalType.values().length, frames.size(), "every kind needs a frame");
        for (int i = 0; i < frames.size(); i++) {
            var mapped = assertInstanceOf(Mapped.class, normalizer.take(frames.get(i)));
            assertEquals(expected.get(i), mapped.signal().type(), "frame " + frames.get(i));
        }
    }

    @Test void reasoningIsDroppedAsNotOutputAndAnUnknownFrameAsVendorUnknown() {
        var normalizer = new EchoNormalizer(CLOCK);
        var reasoning = assertInstanceOf(Dropped.class, normalizer.take(frame("{\"kind\":\"reasoning\"}")));
        assertFalse(reasoning.vendorUnknown(), "a frame we understood but do not publish is not an unknown vendor frame");

        var unknown = assertInstanceOf(Dropped.class, normalizer.take(frame("{\"kind\":\"telemetry/v9\"}")));
        assertTrue(unknown.vendorUnknown(), "an unrecognized frame is diagnostics, never a transcript gap");

        var malformed = assertInstanceOf(Dropped.class, normalizer.take(null));
        assertTrue(malformed.vendorUnknown());
    }

    @Test void aNumericNativeReferenceStaysNumeric() {
        var mapped = assertInstanceOf(Mapped.class,
            new EchoNormalizer(CLOCK).take(frame("{\"kind\":\"ask\",\"id\":0}")));
        JsonNode ref = mapped.signal().payload().path("nativeRef").path("id");
        assertTrue(ref.isNumber(), "0 must not become the string \"0\"");
        assertEquals(0, ref.asInt());
    }

    // --------------------------------------------------------------- parity

    @Test void theDriverProducesTheSharedParitySequence(@TempDir Path root) throws IOException {
        var emitted = new ArrayList<DriverSignal>();
        var driver = driver(emitted::add);
        driver.openSession(SessionRequest.fresh(root.toString())).toCompletableFuture().join();
        driver.submit(new TurnIntent("echo-session-1", "do the thing")).toCompletableFuture().join();

        // The arc both real protocols produce, with the two frames that must never appear interleaved.
        for (String line : List.of(
            "{\"kind\":\"text\",\"delta\":\"one\"}",
            "{\"kind\":\"reasoning\",\"text\":\"thinking\"}",
            "{\"kind\":\"text\",\"delta\":\"two\"}",
            "{\"kind\":\"tool\",\"toolId\":\"t1\",\"phase\":\"start\"}",
            "{\"kind\":\"tool\",\"toolId\":\"t1\",\"phase\":\"end\"}",
            "{\"kind\":\"ask\",\"id\":0,\"options\":[\"allow_once\",\"reject_once\"]}",
            "{\"kind\":\"telemetry/v9\",\"noise\":true}",
            "{\"kind\":\"text\",\"delta\":\"three\"}",
            "{\"kind\":\"done\"}")) {
            driver.feed(frame(line));
        }
        driver.endOfStream();

        assertEquals(expectedSequence(), types(emitted),
            "the shared parity arc must not depend on which protocol carried it");
        assertEquals(2, driver.droppedFrames(), "reasoning and the unknown frame are counted, not signalled");
        assertEquals(EofState.CLEAN, assertInstanceOf(DriverSignal.Closed.class, emitted.getLast()).eof());
        assertEquals("CLEAN", expectedJson().path("eofState").asString(), "the contract file agrees");
    }

    @Test void signalTypeOrderIsPartOfTheContract() {
        assertArrayEquals(new AgentSignalType[] {
            AgentSignalType.TURN_STARTED, AgentSignalType.TEXT_DELTA, AgentSignalType.TOOL_ACTIVITY,
            AgentSignalType.DECISION_REQUEST, AgentSignalType.TURN_COMPLETED, AgentSignalType.TURN_FAILED,
            AgentSignalType.TURN_INTERRUPTED, AgentSignalType.PROGRESS}, AgentSignalType.values(),
            "adding a kind is a contract change: two drivers and the parity file must agree first");
    }

    // -------------------------------------------------------------- helpers

    private EchoDriver driver(AgentSignalSink sink) {
        var io = new NoPipes();
        return (EchoDriver) provider.createDriver(io, sink);
    }

    private static List<AgentSignalType> types(List<DriverSignal> signals) {
        return signals.stream()
            .filter(DriverSignal.Signal.class::isInstance)
            .map(signal -> ((DriverSignal.Signal) signal).signal().type())
            .toList();
    }

    private static List<AgentSignalType> expectedSequence() throws IOException {
        var names = new ArrayList<AgentSignalType>();
        for (JsonNode name : expectedJson().path("signals")) names.add(AgentSignalType.valueOf(name.asString()));
        return List.copyOf(names);
    }

    /** The parity contract lives at the repository root, not in this module. */
    private static JsonNode expectedJson() throws IOException {
        Path directory = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        while (directory != null && !Files.exists(directory.resolve("protocols/public/fixtures/parity/expected-sequence.json"))) {
            directory = directory.getParent();
        }
        assertNotNull(directory, "protocols/public/fixtures/parity/expected-sequence.json must be reachable from the module");
        return JSON.readTree(Files.readString(directory.resolve("protocols/public/fixtures/parity/expected-sequence.json")));
    }

    private static JsonNode frame(String json) { return JSON.readTree(json); }

    /** A driver must not need real pipes to be tested: the fixture never reads them. */
    private static final class NoPipes implements RuntimeIo {
        private final OutputStream stdin = new ByteArrayOutputStream();
        private final InputStream stdout = new ByteArrayInputStream(new byte[0]);
        private final InputStream stderr = new ByteArrayInputStream(new byte[0]);
        @Override public OutputStream stdin() { return stdin; }
        @Override public InputStream stdout() { return stdout; }
        @Override public InputStream stderr() { return stderr; }
    }
}
