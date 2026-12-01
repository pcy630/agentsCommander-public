package dev.agentsmaster.web;

import dev.agentsmaster.web.legacy.LegacyApiController;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * The removed routes answer 410 and name their successor (card T2.1).
 *
 * <p>Every case is checked, not just a sample: the point of the convergence is that a client can be told
 * where each old surface went, and a route silently disappearing into 404 — or worse, staying alive by
 * accident — is exactly the failure this suite exists to catch.
 *
 * <p>No request body is sent for the POST cases on purpose: the answer must not depend on parsing one, so
 * a client with an old body still learns where the route moved.
 */
class LegacyRoutesTest {

    private MockMvc mvc;

    @BeforeEach
    void fixture() {
        mvc = MockMvcBuilders.standaloneSetup(new LegacyApiController())
            .setControllerAdvice(new ContractErrorAdvice())
            .build();
    }

    static Stream<Arguments> movedRoutes() {
        String id = UUID.randomUUID().toString();
        return Stream.of(
            Arguments.of("POST", "/api/project-provisions", "/api/projects"),
            Arguments.of("POST", "/api/project-provisions/folder-projects", "/api/projects/register"),
            Arguments.of("GET", "/api/project-folders/bootstrap", "/api/projects/register"),
            Arguments.of("POST", "/api/project-folders/browse", "/api/projects/register"),
            Arguments.of("POST", "/api/project-folders/mkdir", "/api/projects/register"),
            Arguments.of("GET", "/api/project-operations/" + id, "/api/import-operations/{operationId}"),
            Arguments.of("POST", "/api/project-operations/" + id + "/retry", "/api/import-operations/{operationId}/retry"),
            Arguments.of("GET", "/api/sessions", "/api/projects/{projectId}/conversations"),
            Arguments.of("POST", "/api/sessions", "/api/conversations"),
            Arguments.of("GET", "/api/sessions/" + id, "/api/conversations/{conversationId}"),
            Arguments.of("POST", "/api/sessions/" + id + "/tasks", "/api/conversations/{conversationId}/messages"),
            Arguments.of("GET", "/api/tasks/" + id, "GET /api/runs/{runId}"),
            Arguments.of("POST", "/api/tasks/" + id + "/cancel", "POST /api/runs/{runId}/stop"),
            Arguments.of("GET", "/api/requests", "/api/conversations/{conversationId}/events"),
            Arguments.of("POST", "/api/requests/" + id + "/answer", "POST /api/decisions/{decisionId}/answer"),
            Arguments.of("POST", "/api/requests/" + id + "/responses", "POST /api/decisions/{decisionId}/answer"),
            Arguments.of("GET", "/api/snapshot", "/api/conversations/{conversationId}/events"),
            Arguments.of("GET", "/api/events", "/api/conversations/{conversationId}/events?runId={runId}"),
            Arguments.of("POST", "/api/workspace-copies/" + id + "/inspections", "/api/conversations/{conversationId}/git/status"),
            Arguments.of("GET", "/api/inspections/" + id, "/api/conversations/{conversationId}/git/status"),
            Arguments.of("GET", "/api/inspections/" + id + "/diff", "/api/conversations/{conversationId}/git/diff"),
            Arguments.of("GET", "/api/event-history", "/api/conversations/{conversationId}/history"),
            Arguments.of("GET", "/api/sessions/" + id + "/search", "/api/conversations/{conversationId}/history"),
            Arguments.of("GET", "/api/agents", "GET /api/providers"),
            Arguments.of("GET", "/api/agents/" + id + "/capabilities", "GET /api/providers"),
            Arguments.of("GET", "/api/agent-operations/" + id, "GET /api/providers"));
    }

    static Stream<Arguments> retiredRoutes() {
        String id = UUID.randomUUID().toString();
        return Stream.of(
            Arguments.of("POST", "/api/workspaces/" + id + "/agents"),
            Arguments.of("POST", "/api/sessions/" + id + "/touch"),
            Arguments.of("POST", "/api/inspections/" + id + "/release"),
            Arguments.of("POST", "/api/artifacts"),
            Arguments.of("GET", "/api/artifacts/" + id),
            Arguments.of("GET", "/api/artifacts/" + id + "/content"),
            Arguments.of("POST", "/api/artifacts/" + id + "/discard"),
            Arguments.of("GET", "/api/tasks/" + id + "/recovery"),
            Arguments.of("POST", "/api/tasks/" + id + "/recovery"),
            Arguments.of("GET", "/api/server-status"),
            Arguments.of("GET", "/api/workspaces"),
            Arguments.of("POST", "/api/workspaces"),
            Arguments.of("POST", "/api/agents/" + id + "/capability-refresh"),
            Arguments.of("POST", "/api/agents/" + id + "/connection-check"),
            Arguments.of("GET", "/api/prompt-catalog"),
            Arguments.of("POST", "/api/sessions/" + id + "/prompt-catalog-refresh"));
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("movedRoutes")
    void aMovedRouteNamesItsSuccessor(String method, String path, String successor) throws Exception {
        var response = mvc.perform(request(method, path)).andExpect(status().isGone())
            .andExpect(jsonPath("$.code").value("GONE"))
            .andExpect(jsonPath("$.retryable").value(false))
            .andReturn().getResponse().getContentAsString();
        assertTrue(response.contains(successor), path + " must name " + successor + ", got: " + response);
        assertTrue(response.contains("gone"), response);
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("retiredRoutes")
    void aRetiredCapabilitySaysSoInsteadOfNamingAWrongSuccessor(String method, String path) throws Exception {
        var response = mvc.perform(request(method, path)).andExpect(status().isGone())
            .andExpect(jsonPath("$.code").value("GONE"))
            .andReturn().getResponse().getContentAsString();
        assertTrue(response.contains("retired"), path + " must say it is retired, got: " + response);
        assertFalse(response.contains("use "), "a retired route must not pretend to have a successor: " + response);
    }

    /** A client that still posts a body gets the same answer: the route is decided before the body. */
    @Test
    void aBodyDoesNotChangeTheAnswer() throws Exception {
        mvc.perform(post("/api/sessions/" + UUID.randomUUID() + "/tasks")
                .contentType("application/json").content("{\"text\":\"old client\",\"attachmentIds\":[]}"))
            .andExpect(status().isGone())
            .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("/api/conversations/")));
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request(String method,
                                                                                                    String path) {
        return switch (method) {
            case "POST" -> post(path);
            case "GET" -> get(path);
            default -> throw new IllegalArgumentException("Unsupported method in this matrix: " + method);
        };
    }
}
