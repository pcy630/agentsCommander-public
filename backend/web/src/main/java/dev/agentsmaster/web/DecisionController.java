package dev.agentsmaster.web;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.persistence.RepositoryException;
import dev.agentsmaster.runner.decision.DecisionService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;

/**
 * The one place a native question is answered (refactor card T1.8).
 *
 * <p>It stays separate from {@link ApprovalController} on purpose: that controller answers the legacy
 * {@code pending_request} rows of the still-running dispatch chain, and its {@code runtimeEpoch} is a
 * generation number the new model does not have. Convergence of the two route sets belongs to the API card
 * (T2.1); until then the two paths share only the invariant that one answer is delivered once.
 *
 * <p>The body is the answer itself, because the decision row already knows which options were offered: the
 * client says which one the user picked, never what the agent should receive.
 */
@RestController
public final class DecisionController {

    private final DecisionService decisions;

    public DecisionController(DecisionService decisions) { this.decisions = decisions; }

    /**
     * Answers one open decision.
     *
     * <p>{@code 409} covers every "too late" case — expired with the run, already claimed by another click,
     * or claimed and then lost — because from the caller's side they are one fact: this answer is not the
     * one that will be delivered.
     */
    @PostMapping("/api/decisions/{decisionId}/answer")
    public ResponseEntity<DecisionService.Answer> answer(HttpServletRequest http,
                                                         @PathVariable("decisionId") String decisionId,
                                                         @RequestBody JsonNode body) {
        TrustedActor.actor(http);
        UUID id;
        try { id = UUID.fromString(decisionId); }
        catch (IllegalArgumentException malformed) { throw new RepositoryException(ErrorCode.INVALID_REQUEST); }
        JsonNode answer = body == null ? null : body.has("answer") ? body.get("answer") : body;
        return ResponseEntity.accepted().body(decisions.answer(id, answer));
    }
}
