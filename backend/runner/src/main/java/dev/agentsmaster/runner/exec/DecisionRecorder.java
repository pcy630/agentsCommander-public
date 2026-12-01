package dev.agentsmaster.runner.exec;

import dev.agentsmaster.persistence.DecisionRepository;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * Where a normalized {@code DECISION_REQUEST} becomes a row the console can answer.
 *
 * <p>It is a seam rather than a direct repository call so the pipeline can be tested without a database,
 * and so the "no recorder" case is explicit: a run port built without one simply does not persist
 * questions, which is what the existing executor tests expect.
 *
 * <p>The production recorder inserts through {@link DecisionRepository#insertIfAnswerable}: the row is
 * written only while the run is still RUNNING/WAITING, decided by one short transaction with the same
 * run → decision lock order as settle and claim. Without that guard a question normalized just before the
 * turn ended would be inserted after the terminal transaction already expired every open decision, leaving
 * a QUEUED row that can never be answered and can never be expired again — a card the console would show
 * forever. The guard is deliberately <em>not</em> the run gate: this runs on the executor's frame path,
 * which must never wait for a decision delivery's bounded write or for a dispatch boundary.
 */
@FunctionalInterface
public interface DecisionRecorder {

    void record(UUID runId, JsonNode payload);

    /** Records nothing; used by callers that only exercise the pipeline. */
    DecisionRecorder NONE = (runId, payload) -> { };

    /** The production recorder: one row per native request, written only while the run can be answered. */
    static DecisionRecorder of(DecisionRepository decisions) {
        if (decisions == null) throw new IllegalArgumentException("decisions is required");
        return (runId, payload) -> {
            JsonNode nativeRef = payload.get("nativeRef");
            if (nativeRef == null || nativeRef.isNull())
                throw new IllegalArgumentException("A decision without a native reference cannot be persisted");
            String kind = payload.path("kind").asString("");
            String question = payload.path("question").asString("");
            decisions.insertIfAnswerable(UUID.randomUUID(), runId, nativeRef,
                kind.isBlank() ? "decision" : kind,
                question.isBlank() ? "The agent is waiting for an answer." : question,
                payload.get("options"), payload.get("questions"));
        };
    }
}
