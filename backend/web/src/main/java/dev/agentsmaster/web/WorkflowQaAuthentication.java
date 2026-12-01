package dev.agentsmaster.web;

import dev.agentsmaster.persistence.workflow.WorkflowCommandInput;
import dev.agentsmaster.persistence.workflow.WorkflowJcs;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/** Authenticates an explicit QA credential without creating a console session. */
final class WorkflowQaAuthentication {
    // 32 bytes produce 42 complete base64url digits and one digit with two zero padding bits.
    private static final Pattern HEADER = Pattern.compile("(?i:WorkflowQA) ([A-Za-z0-9_-]{42}[AEIMQUYcgkosw048])");
    private static final Set<String> READS = Set.of("manifest", "diff", "download", "qa");
    private final JdbcTemplate jdbc;

    WorkflowQaAuthentication(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    void filter(HttpServletRequest request, HttpServletResponse response, FilterChain chain,
                ConsoleNetworkPolicy policy, String path) throws IOException, ServletException {
        var headers = request.getHeaders("Authorization");
        var header = HEADER.matcher(headers.nextElement());
        if (headers.hasMoreElements() || !header.matches() || hasConsoleCredential(request)) {
            SecurityConfiguration.Boundary.deny(request, response, 401, "UNAUTHENTICATED");
            return;
        }
        var origins = Collections.list(request.getHeaders("Origin"));
        if (!policy.matchesHost(request) || origins.size() > 1
                || (!origins.isEmpty() && !policy.matchesOrigin(origins.getFirst()))
                || !request.getRequestURI().equals(request.getContextPath() + path)) {
            SecurityConfiguration.Boundary.deny(request, response, 403, "FORBIDDEN");
            return;
        }

        WorkflowQaIdentity identity;
        boolean permitted;
        try {
            var matches = jdbc.query("""
                    select assignment_id, project_id, workflow_id, result_id, candidate_revision, expires_at
                    from wf_qa_active_credential where credential_digest = ? and expires_at > clock_timestamp()
                    """, (row, index) -> new WorkflowQaIdentity(row.getObject("assignment_id", UUID.class),
                    row.getObject("project_id", UUID.class), row.getObject("workflow_id", UUID.class),
                    row.getObject("result_id", UUID.class), row.getLong("candidate_revision"),
                    row.getTimestamp("expires_at").toInstant()), WorkflowJcs.digestText(header.group(1)));
            if (matches.size() != 1) {
                SecurityConfiguration.Boundary.deny(request, response, 401, "UNAUTHENTICATED");
                return;
            }
            identity = matches.getFirst();
            permitted = permits(identity, request.getMethod(), path);
        } catch (DataAccessException failure) {
            SecurityConfiguration.Boundary.deny(request, response, 503, "STORAGE_UNAVAILABLE");
            return;
        }
        if (!permitted) {
            SecurityConfiguration.Boundary.deny(request, response, 403, "FORBIDDEN");
            return;
        }
        if (request.getMethod().equals("POST")) {
            byte[] body = request.getInputStream().readNBytes(65537);
            try {
                if (body.length > 65536) throw new WorkflowCommandInput.Failure("INVALID_REQUEST");
                if (!Set.of("ACCEPT_TASK", "REPORT_REVIEW").contains(WorkflowCommandInput.commandType(body))) {
                    SecurityConfiguration.Boundary.deny(request, response, 403, "FORBIDDEN");
                    return;
                }
            } catch (WorkflowCommandInput.Failure invalid) {
                SecurityConfiguration.Boundary.deny(request, response, 400, "INVALID_REQUEST");
                return;
            }
            request = commandRequest(request, body);
        }
        request.setAttribute(TrustedActor.QA_ATTRIBUTE, identity);
        chain.doFilter(request, response);
    }

    private boolean permits(WorkflowQaIdentity qa, String method, String path) {
        String workflow = "/api/projects/" + qa.projectId() + "/workflows/" + qa.workflowId();
        String commands = workflow + "/commands";
        if ("POST".equals(method)) return path.equals(commands);
        if (!"GET".equals(method)) return false;
        String candidate = workflow + "/candidates/" + qa.resultId() + "/revisions/" + qa.candidateRevision() + "/";
        if (path.startsWith(candidate)) return READS.contains(path.substring(candidate.length()));
        if (!path.startsWith(commands + "/")) return false;
        String id = path.substring(commands.length() + 1);
        UUID command;
        try { command = UUID.fromString(id); }
        catch (IllegalArgumentException malformed) { return false; }
        if (!command.toString().equals(id)) return false;
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists(select 1 from wf_command_inbox where actor_id = ? and project_id = ?
                  and workflow_id = ? and command_id = ? and command_type in ('ACCEPT_TASK','REPORT_REVIEW'))
                """, Boolean.class, qa.assignmentId(), qa.projectId(), qa.workflowId(), command));
    }

    private static boolean hasConsoleCredential(HttpServletRequest request) {
        if (request.getSession(false) != null) return true;
        Cookie[] cookies = request.getCookies();
        return cookies != null && Arrays.stream(cookies).anyMatch(c -> "AM_SESSION".equals(c.getName()));
    }

    /** MVC's blocking byte-array converter receives exactly the bytes used for type dispatch. */
    private static HttpServletRequest commandRequest(HttpServletRequest request, byte[] command) {
        return new HttpServletRequestWrapper(request) {
            @Override public ServletInputStream getInputStream() {
                var bytes = new ByteArrayInputStream(command);
                return new ServletInputStream() {
                    @Override public int read() { return bytes.read(); }
                    @Override public int read(byte[] target, int offset, int length) { return bytes.read(target, offset, length); }
                    @Override public boolean isFinished() { return bytes.available() == 0; }
                    @Override public boolean isReady() { return true; }
                    @Override public void setReadListener(ReadListener listener) { throw new UnsupportedOperationException(); }
                };
            }
        };
    }
}
