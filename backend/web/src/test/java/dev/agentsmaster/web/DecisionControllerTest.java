package dev.agentsmaster.web;

import dev.agentsmaster.adapter_api.driver.DeliveryEvidence;
import dev.agentsmaster.persistence.DecisionRepository;
import dev.agentsmaster.runner.decision.DecisionService;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * The HTTP contract of one answer: accepted once, and {@code 409} for every "too late" (T1.8).
 */
class DecisionControllerTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final UUID DECISION = UUID.fromString("cccccccc-cccc-4ccc-8ccc-cccccccccccc");
    private static final UUID RUN = UUID.fromString("dddddddd-dddd-4ddd-8ddd-dddddddddddd");
    private static final UUID ACTOR = UUID.fromString("eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee");

    private static class Table implements DecisionService.Decisions {
        String state = DecisionRepository.QUEUED;
        JsonNode answer;

        @Override public Optional<DecisionRepository.Decision> find(UUID decisionId) {
            return Optional.of(new DecisionRepository.Decision(decisionId, RUN, JSON.readTree("\"server-1\""),
                "hash", "permission", "Allow?", JSON.readTree(
                    "[{\"id\":\"allow-once\",\"label\":\"Allow\",\"kind\":\"allow_once\"}]"),
                JSON.createArrayNode(), answer, state, Instant.EPOCH, null));
        }
        @Override public DecisionRepository.Claim claim(UUID runId, UUID decisionId) {
            if (!DecisionRepository.QUEUED.equals(state)) return DecisionRepository.Claim.NOT_QUEUED;
            state = DecisionRepository.SENDING;
            return DecisionRepository.Claim.CLAIMED;
        }
        @Override public boolean delivered(UUID decisionId, JsonNode stored) { answer = stored; state = DecisionRepository.DELIVERED; return true; }
        @Override public boolean unknown(UUID decisionId) { state = DecisionRepository.EXPIRED; return true; }
    }

    /** One mixed form: the shape a Codex user-input request produces after V25. */
    private static final class FormTable extends Table {
        @Override public Optional<DecisionRepository.Decision> find(UUID decisionId) {
            return Optional.of(new DecisionRepository.Decision(decisionId, RUN, JSON.readTree("\"server-2\""),
                "hash", "question", "Two questions", JSON.createArrayNode(),
                JSON.readTree("""
                    [{"id":"scope","question":"Which part?","options":[{"id":"0","label":"backend"}]},
                     {"id":"notes","question":"Anything else?","options":[],"allowText":true}]"""),
                answer, state, Instant.EPOCH, null));
        }
    }

    private MockMvc mvc(Table table) {
        var service = new DecisionService(table,
            (runId, ref, answer) -> CompletableFuture.completedFuture(DeliveryEvidence.written("server-1")));
        return MockMvcBuilders.standaloneSetup(new DecisionController(service))
            .setControllerAdvice(new ContractErrorAdvice()).build();
    }

    @Test void anAcceptedAnswerReturnsTheStoredState() throws Exception {
        mvc(new Table()).perform(post("/api/decisions/{id}/answer", DECISION)
                .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, ACTOR)
                .contentType(MediaType.APPLICATION_JSON).content("{\"answer\":{\"optionId\":\"allow-once\"}}"))
            .andExpect(status().isAccepted())
            .andExpect(jsonPath("$.state").value("DELIVERED"))
            .andExpect(jsonPath("$.deliveredNow").value(true));
    }

    @Test void aSecondClickIsAcceptedWithTheSameStoredOutcome() throws Exception {
        var table = new Table();
        mvc(table).perform(post("/api/decisions/{id}/answer", DECISION)
            .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, ACTOR)
            .contentType(MediaType.APPLICATION_JSON).content("{\"optionId\":\"allow-once\"}"));
        mvc(table).perform(post("/api/decisions/{id}/answer", DECISION)
                .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, ACTOR)
                .contentType(MediaType.APPLICATION_JSON).content("{\"optionId\":\"allow-once\"}"))
            .andExpect(status().isAccepted())
            .andExpect(jsonPath("$.deliveredNow").value(false))
            .andExpect(jsonPath("$.state").value("DELIVERED"));
    }

    @Test void anExpiredDecisionIsAConflict() throws Exception {
        var table = new Table();
        table.state = DecisionRepository.EXPIRED;
        mvc(table).perform(post("/api/decisions/{id}/answer", DECISION)
                .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, ACTOR)
                .contentType(MediaType.APPLICATION_JSON).content("{\"optionId\":\"allow-once\"}"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("STATE_CONFLICT"));
    }

    @Test void aMalformedIdentifierIsABadRequestRatherThanAServerError() throws Exception {
        mvc(new Table()).perform(post("/api/decisions/{id}/answer", "not-a-uuid")
                .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, ACTOR)
                .contentType(MediaType.APPLICATION_JSON).content("{\"optionId\":\"allow-once\"}"))
            .andExpect(status().isBadRequest());
    }

    @Test void anOptionTheAgentNeverOfferedIsABadRequest() throws Exception {
        mvc(new Table()).perform(post("/api/decisions/{id}/answer", DECISION)
                .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, ACTOR)
                .contentType(MediaType.APPLICATION_JSON).content("{\"optionId\":\"delete-everything\"}"))
            .andExpect(status().isBadRequest());
    }

    @Test void aCompleteFormIsAcceptedOnce() throws Exception {
        var table = new FormTable();
        mvc(table).perform(post("/api/decisions/{id}/answer", DECISION)
                .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, ACTOR)
                .contentType(MediaType.APPLICATION_JSON).content("""
                    {"answer":{"answers":{"scope":{"optionId":"0"},"notes":{"text":"keep it"}}}}"""))
            .andExpect(status().isAccepted())
            .andExpect(jsonPath("$.state").value("DELIVERED"))
            .andExpect(jsonPath("$.answer.answers.scope[0]").value("backend"))
            .andExpect(jsonPath("$.answer.answers.notes[0]").value("keep it"));
    }

    @Test void aBareStringIsNotAnAnswer() throws Exception {
        mvc(new FormTable()).perform(post("/api/decisions/{id}/answer", DECISION)
                .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, ACTOR)
                .contentType(MediaType.APPLICATION_JSON).content("{\"answer\":\"backend\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test void anIncompleteFormIsABadRequest() throws Exception {
        mvc(new FormTable()).perform(post("/api/decisions/{id}/answer", DECISION)
                .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, ACTOR)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"answer\":{\"answers\":{\"scope\":{\"optionId\":\"0\"}}}}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }
}
