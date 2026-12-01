package dev.agentsmaster.runner.decision;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.adapter_api.driver.DeliveryEvidence;
import dev.agentsmaster.persistence.DecisionRepository;
import dev.agentsmaster.persistence.RepositoryException;
import dev.agentsmaster.runner.run.RunControlGate;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The delivery rules of one decision (design §5.1–§5.2), asserted without a database: an answer is
 * validated against the stored form before anything is claimed, one click is one native write, a repeated
 * answer replays and a different one conflicts, a stopping run is not answerable, and nothing is ever
 * retried after an unknown write.
 */
class DecisionServiceTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final UUID RUN = UUID.fromString("99999999-9999-4999-8999-999999999999");
    private static final UUID DECISION = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa");
    private static final String OPTIONS =
        "[{\"id\":\"allow-once\",\"label\":\"Allow once\",\"kind\":\"allow_once\"},"
            + "{\"id\":\"reject-once\",\"label\":\"Reject once\",\"kind\":\"reject_once\"}]";
    /** A two-question form: one single choice, one free text — the shape a mixed Codex request produces. */
    private static final String QUESTIONS = """
        [{"id":"scope","header":"Scope","question":"Which part?",
          "options":[{"id":"0","label":"backend"},{"id":"1","label":"frontend"}],"allowText":false},
         {"id":"notes","question":"Anything else?","options":[],"allowText":true}]""";

    /** A decision table that behaves like the real conditional updates and the run-state guard. */
    private static class FakeTable implements DecisionService.Decisions {
        final UUID runId = RUN;
        String state = DecisionRepository.QUEUED;
        JsonNode storedAnswer;
        DecisionRepository.Claim claimOutcome = DecisionRepository.Claim.CLAIMED;
        int claims;
        int writes;
        RuntimeException deliveredFailure;
        final JsonNode options;
        final JsonNode questions;
        final String kind;
        final JsonNode nativeRef;

        FakeTable() { this("permission", JSON.readTree(OPTIONS), JSON.readTree("[]"), JSON.readTree("7")); }

        FakeTable(String kind, JsonNode options, JsonNode questions, JsonNode nativeRef) {
            this.kind = kind;
            this.options = options;
            this.questions = questions;
            this.nativeRef = nativeRef;
        }

        @Override public Optional<DecisionRepository.Decision> find(UUID decisionId) {
            return Optional.of(new DecisionRepository.Decision(decisionId, runId, nativeRef, "hash", kind,
                "Allow the command?", options, questions, storedAnswer, state, Instant.EPOCH, null));
        }

        @Override public DecisionRepository.Claim claim(UUID runId, UUID decisionId) {
            if (claimOutcome != DecisionRepository.Claim.CLAIMED) return claimOutcome;
            if (!DecisionRepository.QUEUED.equals(state)) return DecisionRepository.Claim.NOT_QUEUED;
            claims++;
            state = DecisionRepository.SENDING;
            return DecisionRepository.Claim.CLAIMED;
        }

        @Override public boolean delivered(UUID decisionId, JsonNode answer) {
            if (deliveredFailure != null) throw deliveredFailure;
            writes++;
            storedAnswer = answer;
            state = DecisionRepository.DELIVERED;
            return true;
        }

        @Override public boolean unknown(UUID decisionId) {
            state = DecisionRepository.EXPIRED;
            return true;
        }
    }

    private final List<JsonNode> sent = new ArrayList<>();
    private final Map<String, String> cleanup = new LinkedHashMap<>();
    private final List<String> retries = new ArrayList<>();
    private final List<Boolean> retriedUnderGate = new ArrayList<>();
    private final RunControlGate gate = new RunControlGate();

    private DecisionService service(FakeTable table, DeliveryBehaviour behaviour) {
        return new DecisionService(table, (runId, nativeRef, answer) -> {
            assertEquals(table.runId, runId);
            sent.add(answer);
            return CompletableFuture.completedFuture(behaviour.evidence());
        }, gate, new DecisionService.Cleanup() {
            @Override public void register(UUID runId, String outcome) {
                cleanup.merge(runId.toString(), outcome, (a, b) -> a + "," + b);
            }

            @Override public void retry(UUID runId) {
                retries.add(runId.toString());
                retriedUnderGate.add(gate.heldByCurrentThread(runId));
            }
        });
    }

    private DecisionService service(FakeTable table) {
        return service(table, () -> DeliveryEvidence.written("correlation"));
    }

    @FunctionalInterface private interface DeliveryBehaviour { DeliveryEvidence evidence(); }

    private static JsonNode answer(String optionId) { return JSON.readTree("{\"optionId\":\"" + optionId + "\"}"); }

    private FakeTable mixedForm() {
        return new FakeTable("question", JSON.createArrayNode(), JSON.readTree(QUESTIONS), JSON.readTree("\"s-1\""));
    }

    @Test
    void mixedQuestionsNormalizeAllAnswers() {
        var table = mixedForm();
        var receipt = service(table).answer(DECISION,
            JSON.readTree("{\"answers\":{\"scope\":{\"optionId\":\"0\"},\"notes\":{\"text\":\"保留已有登录方式\"}}}"));

        assertTrue(receipt.deliveredNow());
        assertEquals(1, sent.size(), "one form is one native write");
        assertEquals("{\"kind\":\"questions\",\"answers\":{\"scope\":[\"backend\"],\"notes\":[\"保留已有登录方式\"]}}",
            sent.getFirst().toString(), "each question answers with a single-element array of the offered label");
        assertTrue(sent.getFirst().path("answers").path("scope").isArray(), "the native shape is an array");
        assertEquals(1, sent.getFirst().path("answers").path("scope").size());
        assertEquals(1, sent.getFirst().path("answers").path("notes").size());
    }

    @Test
    void missingExtraOrUnknownAnswersDoNotClaim() {
        var table = mixedForm();
        var service = service(table);
        for (String body : List.of(
            "{\"answers\":{\"scope\":{\"optionId\":\"0\"}}}",                                   // missing
            "{\"answers\":{\"scope\":{\"optionId\":\"0\"},\"notes\":{\"text\":\"x\"},\"other\":{\"text\":\"y\"}}}", // extra
            "{\"answers\":{\"scope\":{\"optionId\":\"9\"},\"notes\":{\"text\":\"x\"}}}")) {     // unknown option
            var failure = assertThrows(RepositoryException.class, () -> service.answer(DECISION, JSON.readTree(body)));
            assertEquals(ErrorCode.INVALID_REQUEST, failure.code(), body);
        }
        assertEquals(0, table.claims, "an invalid form must never be claimed");
        assertTrue(sent.isEmpty());
    }

    @Test
    void permissionWithoutOptionsRejectsText() {
        var table = new FakeTable("permission", JSON.createArrayNode(), JSON.createArrayNode(), JSON.readTree("0"));
        var failure = assertThrows(RepositoryException.class,
            () -> service(table).answer(DECISION, JSON.readTree("{\"text\":\"yes\"}")));
        assertEquals(ErrorCode.INVALID_REQUEST, failure.code());
        assertEquals(0, table.claims, "a permission without options cannot be answered as free text");
    }

    @Test
    void numericAndStringZeroRemainDistinct() {
        var numeric = new FakeTable("permission", JSON.readTree(OPTIONS), JSON.createArrayNode(), JSON.readTree("0"));
        var textual = new FakeTable("permission", JSON.readTree(OPTIONS), JSON.createArrayNode(), JSON.readTree("\"0\""));
        var numericSent = new ArrayList<JsonNode>();
        var textualSent = new ArrayList<JsonNode>();
        new DecisionService(numeric, (runId, ref, a) -> {
            numericSent.add(ref);
            return CompletableFuture.completedFuture(DeliveryEvidence.written("c"));
        }, gate, (runId, outcome) -> { }).answer(DECISION, answer("allow-once"));
        new DecisionService(textual, (runId, ref, a) -> {
            textualSent.add(ref);
            return CompletableFuture.completedFuture(DeliveryEvidence.written("c"));
        }, gate, (runId, outcome) -> { }).answer(DECISION, answer("allow-once"));

        assertTrue(numericSent.getFirst().isIntegralNumber(), "the number 0 must stay a number");
        assertTrue(textualSent.getFirst().isString(), "the string \"0\" must stay a string");
        assertNotEquals(numericSent.getFirst(), textualSent.getFirst());
    }

    @Test
    void oneClickDeliversOnce() {
        var table = new FakeTable();
        var receipt = service(table).answer(DECISION, answer("allow-once"));
        assertTrue(receipt.deliveredNow());
        assertEquals(DecisionRepository.DELIVERED, receipt.state());
        assertEquals(1, sent.size(), "one click is one write");
        assertEquals("{\"kind\":\"permission\",\"optionId\":\"allow-once\"}", receipt.answer().toString());
    }

    @Test
    void twoAnswerClicksWriteNativeOnce() {
        var table = new FakeTable();
        var service = service(table);
        assertTrue(service.answer(DECISION, answer("allow-once")).deliveredNow());
        var second = service.answer(DECISION, answer("allow-once"));
        assertFalse(second.deliveredNow());
        assertEquals(1, sent.size(), "the second click must not write again");
        assertEquals(1, table.writes);
    }

    @Test
    void aDeliveredReplayOfATrashedConversationIsNotFound() {
        boolean[] visible = {true};
        var table = new FakeTable() {
            @Override public boolean conversationVisible(UUID runId) { return visible[0]; }
        };
        var service = service(table);
        service.answer(DECISION, answer("allow-once"));
        assertEquals(DecisionRepository.DELIVERED, table.state);
        visible[0] = false;

        var hidden = assertThrows(RepositoryException.class,
            () -> service.answer(DECISION, answer("allow-once")),
            "a trashed conversation must not answer through the DELIVERED replay path");
        assertEquals(ErrorCode.NOT_FOUND, hidden.code());
        assertEquals(1, sent.size(), "the hidden replay writes nothing to the process");
    }

    @Test
    void sameDeliveredAnswerReplaysButDifferentAnswerConflicts() {
        var table = new FakeTable();
        var service = service(table);
        service.answer(DECISION, answer("allow-once"));
        assertEquals(DecisionRepository.DELIVERED, service.answer(DECISION, answer("allow-once")).state());
        var conflict = assertThrows(RepositoryException.class, () -> service.answer(DECISION, answer("reject-once")));
        assertEquals(ErrorCode.STATE_CONFLICT, conflict.code(), "a different answer cannot overwrite what was sent");
        assertEquals(1, sent.size());
    }

    @Test
    void anOptionTheAgentNeverOfferedIsRefused() {
        var table = new FakeTable();
        var failure = assertThrows(RepositoryException.class,
            () -> service(table).answer(DECISION, answer("delete-everything")));
        assertEquals(ErrorCode.INVALID_REQUEST, failure.code());
        assertTrue(sent.isEmpty(), "nothing may be written for a refused answer");
        assertEquals(DecisionRepository.QUEUED, table.state, "the question stays answerable");
    }

    @Test
    void freeTextIsRejectedWhenTheQuestionOfferedOptions() {
        var table = new FakeTable("question", JSON.readTree(OPTIONS), JSON.createArrayNode(), JSON.readTree("\"q-1\""));
        assertThrows(RepositoryException.class, () -> service(table).answer(DECISION, JSON.readTree("{\"text\":\"yes\"}")));
    }

    @Test
    void anAlreadyExpiredQuestionIsNotDelivered() {
        var table = new FakeTable();
        table.state = DecisionRepository.EXPIRED;
        var failure = assertThrows(RepositoryException.class,
            () -> service(table).answer(DECISION, answer("allow-once")));
        assertEquals(ErrorCode.STATE_CONFLICT, failure.code());
        assertTrue(sent.isEmpty(), "an expired answer must never reach a later process");
    }

    @Test
    void stopWinsBeforeAnswerWrite() {
        // The stop path changed the run first: the claim refuses and no writer is ever started.
        var table = new FakeTable();
        table.claimOutcome = DecisionRepository.Claim.RUN_NOT_ANSWERABLE;
        var failure = assertThrows(RepositoryException.class,
            () -> service(table).answer(DECISION, answer("allow-once")));
        assertEquals(ErrorCode.STATE_CONFLICT, failure.code());
        assertTrue(sent.isEmpty(), "a stopping run must not receive an answer");
    }

    @Test
    void aLostClaimIsNotRetried() {
        // Another caller won the claim between the read and the update.
        var racing = new FakeTable() {
            @Override public DecisionRepository.Claim claim(UUID runId, UUID decisionId) {
                return DecisionRepository.Claim.NOT_QUEUED;
            }
        };
        assertThrows(RepositoryException.class, () -> service(racing).answer(DECISION, answer("allow-once")));
        assertTrue(sent.isEmpty());
    }

    @Test
    void anUnprovenDeliveryIsRecordedAsExpiredAndNeverResent() {
        var table = new FakeTable();
        var receipt = service(table, () -> DeliveryEvidence.unknown("pipe closed"))
            .answer(DECISION, answer("allow-once"));
        assertFalse(receipt.deliveredNow());
        assertEquals(DecisionRepository.EXPIRED, receipt.state());
        assertNull(receipt.answer());
        assertEquals(DecisionRepository.EXPIRED, table.state);
        assertEquals(DecisionService.DELIVERY_UNKNOWN, cleanup.get(RUN.toString()),
            "an unknown delivery must hand the run to cleanup instead of leaving the CLI waiting");
    }

    @Test
    void refusedDeliveryIsAlsoUnknownRatherThanFailed() {
        var table = new FakeTable();
        var receipt = service(table, () -> DeliveryEvidence.refused("unsupported"))
            .answer(DECISION, answer("allow-once"));
        assertEquals(DecisionRepository.EXPIRED, receipt.state(),
            "a refusal proves the answer did not arrive, so it must not be recorded as delivered");
        assertEquals(DecisionService.DELIVERY_UNKNOWN, cleanup.get(RUN.toString()));
    }

    @Test
    void claimedAnswerPersistenceFailureRegistersCleanup() {
        var table = new FakeTable();
        table.deliveredFailure = new IllegalStateException("database went away");
        var failure = assertThrows(IllegalStateException.class,
            () -> service(table).answer(DECISION, answer("allow-once")));
        assertEquals("database went away", failure.getMessage());
        assertEquals(1, sent.size(), "the write happened exactly once and is not repeated");
        assertEquals(DecisionService.WRITTEN_UNRECORDED, cleanup.get(RUN.toString()),
            "a written answer that could not be recorded must be settled as UNKNOWN, not resent");
    }

    @Test
    void gateHeldWriteCompletesWithoutJournalCallback() throws Exception {
        // A driver's write future completes on its own thread; it must never need the run gate that the
        // decision path is holding, or every answer would deadlock against its own completion.
        var table = new FakeTable();
        var ready = new CountDownLatch(1);
        var completed = new AtomicInteger();
        var service = new DecisionService(table, (runId, ref, answer) -> {
            var future = new CompletableFuture<DeliveryEvidence>();
            Thread.ofVirtual().start(() -> {
                try {
                    ready.await(5, TimeUnit.SECONDS);
                    // Count before completing, not after: `complete` is what wakes the reader, and only
                    // the writes that happen before it are guaranteed visible to the thread that
                    // observed the result. Counting afterwards is a race the CI scheduler won.
                    completed.incrementAndGet();
                    future.complete(DeliveryEvidence.written("writer-thread"));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    future.completeExceptionally(interrupted);
                }
            });
            ready.countDown();
            return future;
        }, gate, (runId, outcome) -> { });

        var receipt = service.answer(DECISION, answer("allow-once"));
        assertTrue(receipt.deliveredNow(), "the gate must not be required by the writer's completion");
        assertEquals(1, completed.get());
        assertFalse(gate.heldByCurrentThread(RUN), "the gate is released after the bounded write");
    }
    @Test
    void cleanupRegistrationHappensInsideTheGateAndTheStopBudgetOutsideIt() {
        // A stop budget must never be spent while the run's own lock is held: the gate is what the stop and
        // the dispatcher share, and a supervisor stop can take seconds.
        var table = new FakeTable();
        service(table, () -> DeliveryEvidence.unknown("pipe closed")).answer(DECISION, answer("allow-once"));
        assertEquals(List.of(RUN.toString()), retries, "a registered run is attempted once after the gate");
        assertEquals(List.of(false), retriedUnderGate, "the attempt must run with the gate released");
        assertFalse(gate.heldByCurrentThread(RUN));
    }

}
