package dev.agentsmaster.web;

import dev.agentsmaster.persistence.RepositoryException;
import dev.agentsmaster.persistence.workflow.WorkflowJcs;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import static org.junit.jupiter.api.Assertions.*;

/** Real PostgreSQL lookup plus the same servlet boundary used for administrator sessions. */
class WorkflowQaAuthenticationIT {
    private static final String HOST = "console.example";
    private static final String ORIGIN = "https://" + HOST;
    private final UUID assignment = UUID.randomUUID(), project = UUID.randomUUID(), workflow = UUID.randomUUID();
    private final UUID result = UUID.randomUUID(), command = UUID.randomUUID();
    private final String workflowPath = "/api/projects/" + project + "/workflows/" + workflow;
    private final String candidatePath = workflowPath + "/candidates/" + result + "/revisions/3/";
    private final String token = Base64.getUrlEncoder().withoutPadding().encodeToString(TotpService.random(32));
    private SingleConnectionDataSource source;
    private JdbcTemplate jdbc;
    private SecurityConfiguration.Boundary boundary;

    @BeforeEach void setup() {
        source = new SingleConnectionDataSource(AuthenticationBoundaryIT.required("AGENTSMASTER_TEST_JDBC_URL"),
                AuthenticationBoundaryIT.required("AGENTSMASTER_TEST_JDBC_USER"),
                AuthenticationBoundaryIT.required("AGENTSMASTER_TEST_JDBC_PASSWORD"), true);
        jdbc = new JdbcTemplate(source);
        jdbc.execute("""
                create temporary table wf_qa_active_credential (assignment_id uuid, credential_digest text,
                    project_id uuid, workflow_id uuid, result_id uuid, candidate_revision bigint, expires_at timestamptz)
                """);
        jdbc.execute("""
                create temporary table wf_command_inbox (actor_id uuid, project_id uuid, workflow_id uuid,
                    command_id uuid, command_type text)
                """);
        jdbc.update("""
                insert into wf_qa_active_credential values (?,?,?,?,?,3,now()+interval '1 hour')
                """, assignment, WorkflowJcs.digestText(token), project, workflow, result);
        boundary = new SecurityConfiguration.Boundary(null, null, new ConsoleNetworkPolicy(ORIGIN, "remote", "", false),
                null, new WorkflowQaAuthentication(jdbc));
    }
    @AfterEach void close() { if (source != null) source.destroy(); }

    @Test void onlyTheAssignedCandidateAndMethodsAreVisible() throws Exception {
        for (String resource : List.of("qa", "diff", "download", "manifest")) {
            assertEquals(200, status(request("GET", candidatePath + resource)));
        }
        for (String path : List.of(workflowPath + "/snapshot", candidatePath + "events", "/api/auth/session",
                "/internal/health/ready", "/api/health", "/index.html", "/api/projects",
                candidatePath.replace(project.toString(), UUID.randomUUID().toString()) + "qa",
                candidatePath.replace(workflow.toString(), UUID.randomUUID().toString()) + "manifest",
                candidatePath.replace(result.toString(), UUID.randomUUID().toString()) + "download",
                candidatePath.replace("/3/", "/4/") + "diff", candidatePath + "qa;v=3")) {
            assertEquals(403, status(request("GET", path)), path);
        }
        for (String method : List.of("HEAD", "OPTIONS", "PUT", "DELETE", "POST")) {
            assertEquals(403, status(request(method, candidatePath + "qa")));
        }
    }

    @Test void credentialMustBeUniqueCanonicalUnexpiredAndSeparateFromConsoleSession() throws Exception {
        String path = candidatePath + "qa";
        for (String header : List.of("WorkflowQA " + token + "=", "WorkflowQA " + "A".repeat(42) + "B",
                "WorkflowQA ", "WorkflowQA " + "A".repeat(43), "WorkflowQA " + token + ", Basic test")) {
            var req = request("GET", path);
            req.removeHeader("Authorization");
            req.addHeader("Authorization", header);
            assertEquals(401, status(req));
        }
        var duplicate = request("GET", path);
        duplicate.addHeader("Authorization", "WorkflowQA " + token);
        assertEquals(401, status(duplicate));
        var cookie = request("GET", path);
        cookie.setCookies(new Cookie("AM_SESSION", "stale-session"));
        assertEquals(401, status(cookie));
        var admin = request("GET", path);
        admin.getSession().setAttribute(SecurityConfiguration.ACTOR, UUID.randomUUID());
        assertEquals(401, status(admin));
        jdbc.update("update wf_qa_active_credential set expires_at=now()");
        assertEquals(401, status(request("GET", path)));
        jdbc.update("delete from wf_qa_active_credential");
        assertEquals(401, status(request("GET", path)));
    }

    @Test void approvedCommandsReachControllerWithIdenticalBytesOnly() throws Exception {
        for (String type : List.of("ACCEPT_TASK", "REPORT_REVIEW", "POST_MESSAGE", "REPORT_RESULT")) {
            var req = request("POST", workflowPath + "/commands");
            byte[] body = command(type);
            req.setContent(body);
            assertEquals(Set.of("ACCEPT_TASK", "REPORT_REVIEW").contains(type) ? 200 : 403, status(req, body));
        }
        var large = request("POST", workflowPath + "/commands");
        large.setContent(new byte[65537]);
        assertEquals(400, status(large));
        var malformed = request("POST", workflowPath + "/commands");
        malformed.setContent("{}".getBytes(StandardCharsets.UTF_8));
        assertEquals(400, status(malformed));
    }

    @Test void onlyOwnedReviewCommandReceiptsAreReadable() throws Exception {
        String path = workflowPath + "/commands/" + command;
        assertEquals(403, status(request("GET", path)));
        jdbc.update("insert into wf_command_inbox values (?,?,?,?,'ACCEPT_TASK')", assignment, project, workflow, command);
        assertEquals(200, status(request("GET", path)));
        jdbc.update("update wf_command_inbox set actor_id=?", UUID.randomUUID());
        assertEquals(403, status(request("GET", path)));
        jdbc.update("update wf_command_inbox set actor_id=?, command_type='POST_MESSAGE'", assignment);
        assertEquals(403, status(request("GET", path)));
    }

    @Test void hostAndSuppliedOriginMustMatch() throws Exception {
        var host = request("GET", candidatePath + "qa");
        host.removeHeader("Host");
        host.addHeader("Host", "other.example");
        assertEquals(403, status(host));
        var origin = request("POST", workflowPath + "/commands");
        origin.addHeader("Origin", "https://other.example");
        assertEquals(403, status(origin));
        var same = request("POST", workflowPath + "/commands");
        same.addHeader("Origin", ORIGIN);
        same.setContent(command("ACCEPT_TASK"));
        assertEquals(200, status(same));
    }

    private byte[] command(String type) {
        return ("""
                {"schemaVersion":1,"commandId":"%s","expectedEntityRevision":"1","type":"%s","payload":{}}
                """.formatted(command, type)).getBytes(StandardCharsets.UTF_8);
    }

    private MockHttpServletRequest request(String method, String path) {
        var request = new MockHttpServletRequest(method, path);
        request.addHeader("Host", HOST);
        request.addHeader("Authorization", "WorkflowQA " + token);
        return request;
    }

    private int status(MockHttpServletRequest request) throws Exception { return status(request, null); }
    private int status(MockHttpServletRequest request, byte[] expectedBody) throws Exception {
        var response = new MockHttpServletResponse();
        boolean[] reached = {false};
        boundary.doFilter(request, response, (raw, res) -> {
            reached[0] = true;
            var verified = (HttpServletRequest) raw;
            WorkflowQaIdentity qa = TrustedActor.workflowQa(verified).orElseThrow();
            assertEquals(assignment, qa.assignmentId());
            assertEquals(project, qa.projectId());
            assertEquals(workflow, qa.workflowId());
            assertEquals(result, qa.resultId());
            assertEquals(3L, qa.candidateRevision());
            assertTrue(qa.expiresAt().isAfter(Instant.now()));
            assertNull(verified.getSession(false));
            assertThrows(RepositoryException.class, () -> TrustedActor.administrator(verified));
            if (expectedBody != null) assertArrayEquals(expectedBody, verified.getInputStream().readAllBytes());
        });
        assertEquals(response.getStatus() == 200, reached[0]);
        return response.getStatus();
    }
}
