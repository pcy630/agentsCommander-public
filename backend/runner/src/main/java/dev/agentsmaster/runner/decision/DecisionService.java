package dev.agentsmaster.runner.decision;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.adapter_api.driver.DeliveryEvidence;
import dev.agentsmaster.persistence.DecisionRepository;
import dev.agentsmaster.persistence.RepositoryException;
import dev.agentsmaster.runner.run.RunControlGate;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import tools.jackson.databind.JsonNode;

/**
 * One delivery path for every native question (design §5.2).
 *
 * <p>A native question is a request the CLI is blocked on, so answering it is an ordering problem before
 * it is a transport problem. Four facts are kept apart instead of collapsed into "sent":
 *
 * <ol>
 *   <li>the answer is validated and normalized against the stored question definition
 *       ({@link DecisionAnswerNormalizer}) before anything is claimed;</li>
 *   <li>{@code QUEUED → SENDING} is won by exactly one caller, inside a transaction that locks the run
 *       first — a run already {@code STOPPING}/{@code ENDED} is not answerable at all;</li>
 *   <li>the claim, the single native write and the result record happen under the run's
 *       {@link RunControlGate}, so a stop either wins before the write or waits for its bounded evidence;</li>
 *   <li>an unproven write is recorded as expired, never retried, and registers the run for cleanup because
 *       the CLI can no longer make progress on this turn.</li>
 * </ol>
 *
 * <p>The table is the authority: the same answer arriving twice returns the stored result instead of a
 * second delivery, and a different answer for an already delivered question is a conflict. The driver's
 * write future completes on its own thread and never needs this gate, which is why waiting for it inside
 * the gate cannot deadlock.
 */
public final class DecisionService {

    /** The durable half; {@link JdbcDecisions} implements it over {@link DecisionRepository}. */
    public interface Decisions {
        Optional<DecisionRepository.Decision> find(UUID decisionId);

        /** One short transaction: lock the run, refuse a stopping run, then claim the decision. */
        DecisionRepository.Claim claim(UUID runId, UUID decisionId);

        /**
         * Whether the parent conversation is still readable.
         *
         * <p>Used before any replay: a DELIVERED answer is replayed without a claim, so a claim-only guard
         * would let a trashed conversation answer again. Implementations read the conversation row; the
         * default keeps old in-memory test tables source-compatible.
         */
        default boolean conversationVisible(UUID runId) { return true; }

        boolean delivered(UUID decisionId, JsonNode answer);

        /** The answer was claimed but its delivery is unknown; it is never sent again. */
        boolean unknown(UUID decisionId);
    }

    /** The wire half: write the answer to the process that asked, or fail loudly. */
    @FunctionalInterface
    public interface Delivery {
        java.util.concurrent.CompletionStage<DeliveryEvidence> deliver(UUID runId, JsonNode nativeRef, JsonNode answer);
    }

    /**
     * What to do when this turn can no longer make progress: register the run so its ending and stop fact
     * are completed even though this request has returned.
     */
    public interface Cleanup {
        /** Registers the run for cleanup. Called under the run gate, so it must not stop anything itself. */
        void register(UUID runId, String nativeOutcome);

        /**
         * One cleanup attempt, called after the gate is released: proving a process group gone may spend a
         * stop budget, and that budget must never be held inside the run's own lock.
         */
        default void retry(UUID runId) { }

        Cleanup NONE = (runId, nativeOutcome) -> { };
    }

    /** What the caller may show; {@code state} is the stored delivery state, never a guess. */
    public record Answer(UUID decisionId, String state, boolean deliveredNow, JsonNode answer) {}

    /** How long a claimed delivery may take before it is recorded as unknown rather than stuck. */
    public static final Duration DELIVERY_TIMEOUT = Duration.ofSeconds(10);

    /** Native evidence for "written, but the DELIVERED row could not be committed". */
    public static final String WRITTEN_UNRECORDED = "decision_written_persistence_failed";
    /** Native evidence for "we cannot tell whether the answer reached the process". */
    public static final String DELIVERY_UNKNOWN = "decision_delivery_unknown";

    private final Decisions decisions;
    private final Delivery delivery;
    private final RunControlGate gate;
    private final Cleanup cleanup;

    private java.util.function.Consumer<UUID> continuation=run->{};
    private java.util.function.Predicate<UUID> answerable=run->true;
    public DecisionService(Decisions decisions,Delivery delivery,RunControlGate gate,Cleanup cleanup,
                           java.util.function.Consumer<UUID> continuation,java.util.function.Predicate<UUID> answerable){
        this(decisions,delivery,gate,cleanup,continuation);this.answerable=Objects.requireNonNull(answerable);
    }

    public DecisionService(Decisions decisions,Delivery delivery,RunControlGate gate,Cleanup cleanup,java.util.function.Consumer<UUID> continuation){
        this(decisions,delivery,gate,cleanup);this.continuation=Objects.requireNonNull(continuation);
    }
    public DecisionService(Decisions decisions, Delivery delivery) {
        this(decisions, delivery, new RunControlGate(), Cleanup.NONE);
    }

    public DecisionService(Decisions decisions, Delivery delivery, RunControlGate gate, Cleanup cleanup) {
        this.decisions = Objects.requireNonNull(decisions, "decisions");
        this.delivery = Objects.requireNonNull(delivery, "delivery");
        this.gate = Objects.requireNonNull(gate, "gate");
        this.cleanup = Objects.requireNonNull(cleanup, "cleanup");
    }

    /**
     * Answers one question.
     *
     * @throws RepositoryException {@code NOT_FOUND} for an unknown decision, {@code STATE_CONFLICT} when it
     *                             expired, was claimed elsewhere, or already holds a different answer,
     *                             {@code INVALID_REQUEST} when the answer does not match the stored form
     */
    public Answer answer(UUID decisionId, JsonNode input) {
        if (decisionId == null) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        DecisionRepository.Decision decision = decisions.find(decisionId)
            .orElseThrow(() -> new RepositoryException(ErrorCode.NOT_FOUND));
        // The parent conversation is the visibility boundary. Checking before the DELIVERED replay is what
        // keeps a successful retry from becoming a side door into a trashed conversation; a live run cannot
        // be trashed in the first place, so this never changes a normal answer.
        if (!decisions.conversationVisible(decision.runId()))
            throw new RepositoryException(ErrorCode.NOT_FOUND);
        JsonNode normalized = DecisionAnswerNormalizer.normalize(decision, input);
        // A second click is not a second send: the same answer answers with what was stored, a different
        // one is a conflict because the agent has already been told something else.
        if (DecisionRepository.DELIVERED.equals(decision.deliveryState()))
            return replay(decision, normalized);
        if (!DecisionRepository.QUEUED.equals(decision.deliveryState()))
            throw new RepositoryException(ErrorCode.STATE_CONFLICT);
        // The registration happens inside the gate (a concurrent stop must see it), the attempt that may
        // spend a stop budget happens after it.
        var registered = new java.util.concurrent.atomic.AtomicBoolean();
        try {
            return gate.withRun(decision.runId(), () -> deliverOnce(decision, normalized, registered));
        } finally {
            if (registered.get()) cleanup.retry(decision.runId());
        }
    }

    private Answer replay(DecisionRepository.Decision decision, JsonNode normalized) {
        if (normalized.equals(decision.answer()))
            return new Answer(decision.decisionId(), DecisionRepository.DELIVERED, false, decision.answer());
        throw new RepositoryException(ErrorCode.STATE_CONFLICT);
    }

    /**
     * The only branch that can write to a process: it holds the run gate and a won claim.
     *
     * <p>The writer's future is awaited here on purpose (bounded by {@link #DELIVERY_TIMEOUT}): "stop wins"
     * means the stop path either changed the run before this claim or waits for this write, and there is no
     * third ordering where both a stop and an answer are in flight for the same question.
     */
    private Answer deliverOnce(DecisionRepository.Decision decision, JsonNode normalized,
                               java.util.concurrent.atomic.AtomicBoolean registered) {
        UUID decisionId = decision.decisionId();
        UUID runId = decision.runId();
        if(!answerable.test(runId))throw new RepositoryException(ErrorCode.STATE_CONFLICT);
        DecisionRepository.Claim claim = decisions.claim(runId, decisionId);
        if (claim == DecisionRepository.Claim.RUN_NOT_ANSWERABLE)
            throw new RepositoryException(ErrorCode.STATE_CONFLICT);
        if (claim == DecisionRepository.Claim.NOT_QUEUED) {
            var current = decisions.find(decisionId).orElseThrow(() -> new RepositoryException(ErrorCode.NOT_FOUND));
            if (DecisionRepository.DELIVERED.equals(current.deliveryState())) return replay(current, normalized);
            throw new RepositoryException(ErrorCode.STATE_CONFLICT);
        }
        DeliveryEvidence evidence = awaitWrite(decision, normalized);
        if (!evidence.proven()) {
            // Unknown is not failed and is never retried; the CLI cannot continue this turn, so the run is
            // handed to the cleanup service instead of being left waiting for an answer that will not come.
            try {
                decisions.unknown(decisionId);
            } finally {
                cleanup.register(runId, DELIVERY_UNKNOWN);
                registered.set(true);
            }
            return new Answer(decisionId, DecisionRepository.EXPIRED, false, null);
        }
        if (!record(decisionId, runId, normalized, registered))
            return new Answer(decisionId, DecisionRepository.EXPIRED, false, null);
        return new Answer(decisionId, DecisionRepository.DELIVERED, true, normalized);
    }

    /**
     * Records the proven write. A failed commit is not reported as delivered: the run keeps the native
     * evidence "written but unrecorded" and is settled as UNKNOWN, which is the truth about this turn.
     */
    private boolean record(UUID decisionId, UUID runId, JsonNode normalized,
                           java.util.concurrent.atomic.AtomicBoolean registered) {
        try {
            if (decisions.delivered(decisionId, normalized)) {continuation.accept(runId);return true;}
        } catch (RuntimeException failed) {
            cleanup.register(runId, WRITTEN_UNRECORDED);
            registered.set(true);
            throw failed;
        }
        cleanup.register(runId, WRITTEN_UNRECORDED);
        registered.set(true);
        return false;
    }

    private DeliveryEvidence awaitWrite(DecisionRepository.Decision decision, JsonNode normalized) {
        try {
            return delivery.deliver(decision.runId(), decision.nativeRef(), normalized).toCompletableFuture()
                .get(DELIVERY_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException timedOut) {
            // Claimed but unproven: the caller is told nothing was confirmed, and nothing is resent.
            return DeliveryEvidence.unknown("delivery timed out");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return DeliveryEvidence.unknown("delivery interrupted");
        } catch (java.util.concurrent.ExecutionException failed) {
            Throwable cause = failed.getCause() == null ? failed : failed.getCause();
            return DeliveryEvidence.unknown(cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage());
        } catch (RuntimeException failed) {
            return DeliveryEvidence.unknown(failed.getMessage() == null ? failed.getClass().getSimpleName() : failed.getMessage());
        }
    }
}
