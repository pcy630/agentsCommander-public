package dev.agentsmaster.runner.decision;

import dev.agentsmaster.persistence.DecisionRepository;
import java.util.Optional;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * The durable half of {@link DecisionService}, expressed over the V19 {@code decision} table.
 *
 * <p>It is a thin adapter on purpose: every state transition it exposes is one conditional update in
 * {@link DecisionRepository}, so the "exactly one winner" property is the database's, not this class's.
 */
public final class JdbcDecisions implements DecisionService.Decisions {

    private final DecisionRepository decisions;

    public JdbcDecisions(DecisionRepository decisions) {
        if (decisions == null) throw new IllegalArgumentException("decisions is required");
        this.decisions = decisions;
    }

    @Override public Optional<DecisionRepository.Decision> find(UUID decisionId) {
        return decisions.find(decisionId);
    }

    @Override public DecisionRepository.Claim claim(UUID runId, UUID decisionId) {
        return decisions.claimForAnswer(runId, decisionId);
    }

    @Override public boolean conversationVisible(UUID runId) {
        return decisions.conversationVisible(runId);
    }

    @Override public boolean delivered(UUID decisionId, JsonNode answer) {
        return decisions.markDelivered(decisionId, answer);
    }

    @Override public boolean unknown(UUID decisionId) {
        return decisions.markDeliveryUnknown(decisionId);
    }
}
