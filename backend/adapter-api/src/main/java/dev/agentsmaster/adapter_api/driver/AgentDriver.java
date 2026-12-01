package dev.agentsmaster.adapter_api.driver;

import java.util.concurrent.CompletionStage;
import tools.jackson.databind.JsonNode;

/**
 * One protocol's state machine, reduced to the six things the workbench actually does with an agent.
 *
 * <p>A driver knows its wire format and nothing else. It does not open a database connection, does not
 * name an event type, does not decide a run's end reason and does not start a process — the pipes arrive
 * already attached, and everything understood is published as an {@link AgentSignal} through the
 * {@link AgentSignalSink} the driver was constructed with. That split is what makes a third provider an
 * addition rather than an edit: it supplies a descriptor, a launch argument list and a driver, and no
 * shared class changes.
 *
 * <p>Native references are {@link JsonNode}s, never strings: a protocol whose request id is the number
 * {@code 0} must not collide with one whose id is the string {@code "0"} (design §8.1).
 */
public interface AgentDriver extends AutoCloseable {

    /**
     * Performs the protocol handshake and reports what the process said about itself.
     *
     * <p>This is the only place a CLI version is learned; it is evidence for a diagnostic, never an
     * admission gate.
     */
    CompletionStage<DriverHandshake> initialize();

    /**
     * Starts a new native session or resumes exactly the one named in the request.
     *
     * <p>A resume that the native side cannot satisfy must fail here, loudly: silently starting a fresh
     * session and presenting it as the continuation of the old one would fabricate the one fact the user
     * cares about.
     */
    CompletionStage<DriverSession> openSession(SessionRequest request);

    /**
     * What this provider's protocol says it can run, when the session receipt did not already carry it.
     *
     * <p>It is a separate call rather than part of {@link #openSession} because a provider may need an extra
     * round trip for it (Codex's {@code model/list}) while another answers it inside the session receipt
     * (ACP's {@code configOptions}). The default says "nothing to ask": a driver that observed nothing
     * leaves the console with what it saw last, which is the honest outcome.
     */
    default CompletionStage<DriverSession.Catalog> catalog() {
        return java.util.concurrent.CompletableFuture.completedFuture(null);
    }

    /**
     * Sends one turn.
     *
     * <p>The returned evidence says how much is known. {@link DeliveryEvidence.Kind#UNKNOWN} means the
     * caller must not resend: the turn may be running and a second copy would duplicate its side effects.
     */
    CompletionStage<DeliveryEvidence> submit(TurnIntent intent);

    /**
     * Answers one native question. Only the caller that won the delivery claim may reach this method, so
     * a duplicate click never sends twice.
     */
    CompletionStage<DeliveryEvidence> answer(JsonNode nativeRef, JsonNode answer);

    /**
     * Refuses one native request the protocol cannot carry an answer for.
     *
     * <p>Used for an interaction this workbench does not support: the CLI is told explicitly that the
     * request failed, so the turn can end with a stated reason instead of waiting forever for an answer
     * that will never come (design §9.5).
     */
    CompletionStage<Void> reject(JsonNode nativeRef, String code, String message);

    /** Asks the native side to stop the running turn; the result is a request, not a proof of stopping. */
    CompletionStage<InterruptResult> interrupt();

    /**
     * Runs the protocol's own close sequence before the supervisor stops the process group.
     *
     * <p>It exists because some dialects keep durable native state that should be flushed politely: a
     * dialect with a session-level close can send it here, bounded by the caller, without making the
     * transport's {@link #close()} — or the process ending — look like that close succeeded. The default
     * completes immediately, so a driver with no such step (every pre-existing one) behaves exactly as
     * before.
     *
     * <p>Callers must bound the wait: this stage is a request, and an unresponsive agent must still be
     * stopped by the supervisor. A failure here is recorded as a fact and never cancels the stop.
     */
    default CompletionStage<Void> prepareClose() {
        return java.util.concurrent.CompletableFuture.completedFuture(null);
    }

    /** Closes the protocol transport. The process group is owned by the supervisor, not by this method. */
    @Override void close();
}
