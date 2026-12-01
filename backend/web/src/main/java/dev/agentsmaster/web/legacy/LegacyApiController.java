package dev.agentsmaster.web.legacy;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Every route the API convergence removed, answered with 410 and the replacement's name (card T2.1).
 *
 * <p>One class instead of seventeen {@code @Deprecated} controllers: the old classes carried services,
 * caches and a per-vendor approval dispatcher that nothing else used, and keeping them alive to throw one
 * exception would have kept the whole chain reachable from the wiring. The product state is the same —
 * the route exists and says where it went — with none of the dead code.
 *
 * <p>Handlers declare no {@code @RequestBody} and no parameters: the answer must not depend on the request
 * body, or a malformed body would produce 400 where the client needs "this moved".
 */
@RestController
public final class LegacyApiController {

    // --- projects: creation moved to the project routes (T2.3 owns the Git URL form) ------------------

    @PostMapping("/api/project-provisions")
    public void provision() { throw GoneException.movedTo("POST /api/projects"); }

    @PostMapping("/api/project-provisions/folder-projects")
    public void provisionFolder() { throw GoneException.movedTo("POST /api/projects/register"); }

    @GetMapping("/api/project-folders/bootstrap")
    public void folderBootstrap() { throw GoneException.movedTo("POST /api/projects/register"); }

    @PostMapping("/api/project-folders/browse")
    public void folderBrowse() { throw GoneException.movedTo("POST /api/projects/register"); }

    @PostMapping("/api/project-folders/mkdir")
    public void folderMkdir() { throw GoneException.movedTo("POST /api/projects/register"); }

    @PostMapping("/api/workspaces/{copyId}/agents")
    public void workspaceAgent() { throw GoneException.retired("a project is a directory, not a workspace copy"); }

    @GetMapping("/api/project-operations/{operationId}")
    public void projectOperation() { throw GoneException.movedTo("GET /api/import-operations/{operationId}"); }

    @PostMapping("/api/project-operations/{operationId}/retry")
    public void projectOperationRetry() {
        throw GoneException.movedTo("POST /api/import-operations/{operationId}/retry");
    }

    // --- conversations: the session row is now a conversation row ------------------------------------

    @GetMapping("/api/sessions")
    public void sessions() { throw GoneException.movedTo("GET /api/projects/{projectId}/conversations"); }

    @PostMapping("/api/sessions")
    public void createSession() { throw GoneException.movedTo("POST /api/conversations"); }

    @GetMapping("/api/sessions/{sessionId}")
    public void session() { throw GoneException.movedTo("GET /api/conversations/{conversationId}"); }

    @PostMapping("/api/sessions/{sessionId}/touch")
    public void touchSession() { throw GoneException.retired("a conversation has no lease to renew"); }

    // --- messages and runs ---------------------------------------------------------------------------

    @PostMapping("/api/sessions/{sessionId}/tasks")
    public void submit() { throw GoneException.movedTo("POST /api/conversations/{conversationId}/messages"); }

    @GetMapping("/api/tasks/{taskId}")
    public void task() { throw GoneException.movedTo("GET /api/runs/{runId}"); }

    @PostMapping("/api/tasks/{taskId}/cancel")
    public void cancel() { throw GoneException.movedTo("POST /api/runs/{runId}/stop"); }

    // --- decisions ------------------------------------------------------------------------------------

    @GetMapping("/api/requests")
    public void requests() {
        throw GoneException.movedTo("GET /api/conversations/{conversationId}/events");
    }

    @PostMapping({"/api/requests/{requestId}/answer", "/api/requests/{requestId}/responses"})
    public void answer() { throw GoneException.movedTo("POST /api/decisions/{decisionId}/answer"); }

    // --- event stream ---------------------------------------------------------------------------------

    @GetMapping("/api/snapshot")
    public void snapshot() {
        throw GoneException.movedTo("GET /api/conversations/{conversationId}/events");
    }

    @GetMapping("/api/events")
    public void events() {
        throw GoneException.movedTo("GET /api/conversations/{conversationId}/events?runId={runId}");
    }

    // --- git and history -------------------------------------------------------------------------------

    @PostMapping("/api/workspace-copies/{copyId}/inspections")
    public void inspect() {
        throw GoneException.movedTo("GET /api/conversations/{conversationId}/git/status");
    }

    @GetMapping("/api/inspections/{inspectionId}")
    public void inspection() {
        throw GoneException.movedTo("GET /api/conversations/{conversationId}/git/status");
    }

    @GetMapping("/api/inspections/{inspectionId}/diff")
    public void inspectionDiff() {
        throw GoneException.movedTo("GET /api/conversations/{conversationId}/git/diff");
    }

    @PostMapping("/api/inspections/{inspectionId}/release")
    public void releaseInspection() { throw GoneException.retired("an inspection is now a plain read"); }

    @GetMapping("/api/event-history")
    public void eventHistory() {
        throw GoneException.movedTo("GET /api/conversations/{conversationId}/history");
    }

    @GetMapping("/api/sessions/{sessionId}/search")
    public void search() { throw GoneException.movedTo("GET /api/conversations/{conversationId}/history"); }

    // --- attachments: the composer re-introduces uploads with the message they belong to ---------------

    @PostMapping("/api/artifacts")
    public void uploadArtifact() {
        throw GoneException.retired("attachment upload returns with the conversation composer (card T2.4)");
    }

    @GetMapping("/api/artifacts/{artifactId}")
    public void artifact() { throw GoneException.retired("attachments are message references, not artifacts"); }

    @GetMapping("/api/artifacts/{artifactId}/content")
    public void artifactContent() {
        throw GoneException.retired("attachments are message references, not artifacts");
    }

    @PostMapping("/api/artifacts/{artifactId}/discard")
    public void discardArtifact() { throw GoneException.retired("an attachment belongs to its message"); }

    // --- recovery, diagnostics, workspaces -------------------------------------------------------------

    @GetMapping("/api/tasks/{taskId}/recovery")
    public void recovery() { throw GoneException.retired("a run has one process group and no recovery step"); }

    @PostMapping("/api/tasks/{taskId}/recovery")
    public void recover() { throw GoneException.retired("a run has one process group and no recovery step"); }

    @GetMapping("/api/server-status")
    public void serverStatus() { throw GoneException.retired("diagnostics move to the advanced panel (card T2.6)"); }

    @GetMapping("/api/workspaces")
    public void workspaces() { throw GoneException.retired("a project is a real directory, not a workspace copy"); }

    @PostMapping("/api/workspaces")
    public void createWorkspace() {
        throw GoneException.retired("a project is a real directory, not a workspace copy");
    }

    // --- the retired probe / capability / catalog surface ----------------------------------------------

    @GetMapping("/api/agents")
    public void agents() { throw GoneException.movedTo("GET /api/providers"); }

    @GetMapping("/api/agents/{agentId}/capabilities")
    public void capabilities() { throw GoneException.movedTo("GET /api/providers"); }

    @PostMapping("/api/agents/{agentId}/capability-refresh")
    public void capabilityRefresh() {
        throw GoneException.retired("a model is proven by starting the CLI, not by a probe (card T1.7)");
    }

    @PostMapping("/api/agents/{agentId}/connection-check")
    public void connectionCheck() {
        throw GoneException.retired("a model is proven by starting the CLI, not by a probe (card T1.7)");
    }

    @GetMapping("/api/agent-operations/{operationId}")
    public void agentOperation() { throw GoneException.movedTo("GET /api/providers"); }

    @GetMapping("/api/prompt-catalog")
    public void promptCatalog() {
        throw GoneException.retired("prompt catalog discovery was removed with the probe chain (card T1.7)");
    }

    @PostMapping("/api/sessions/{sessionId}/prompt-catalog-refresh")
    public void promptCatalogRefresh() {
        throw GoneException.retired("prompt catalog discovery was removed with the probe chain (card T1.7)");
    }
}
