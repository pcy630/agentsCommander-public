package dev.agentsmaster.web.workflow;

import dev.agentsmaster.persistence.workflow.WorkflowMailboxStore;
import dev.agentsmaster.persistence.workflow.WorkflowProjectRepository;
import dev.agentsmaster.persistence.workflow.WorkflowReadRepository;
import dev.agentsmaster.persistence.workflow.authority.AuthenticatedServerSessionRef;
import dev.agentsmaster.persistence.workflow.authority.HostAuthorityFailure;
import dev.agentsmaster.web.TrustedActor;
import dev.agentsmaster.web.session.ServerSessionRef;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/projects/{projectId}/workflows")
public final class WorkflowProjectController {
    private final WorkflowProjectRepository workflows;

    public record Listing(List<WorkflowProjectRepository.Item> items) { }

    public WorkflowProjectController(WorkflowProjectRepository workflows) {
        this.workflows = workflows;
    }

    @GetMapping(produces = "application/json")
    public Listing list(HttpServletRequest request, @PathVariable("projectId") UUID project,
                        @RequestParam(name = "view", required = false) String view) {
        TrustedActor.administrator(request);
        boolean trash = switch (view) {
            case null -> false;
            case "active" -> false;
            case "trash" -> true;
            default -> throw new WorkflowReadService.InvalidRequest("Invalid workflow list view");
        };
        return new Listing(workflows.list(project, trash));
    }

    @PutMapping(value = "/{workflowId}/pin", consumes = "application/json", produces = "application/json")
    public WorkflowProjectRepository.Item pin(HttpServletRequest request, @PathVariable("projectId") UUID project,
            @PathVariable("workflowId") UUID workflow, @RequestBody JsonNode body) {
        var session = administratorSession(request);
        if (!body.isObject() || body.size() != 1 || !body.path("pinned").isBoolean())
            throw new WorkflowReadService.InvalidRequest("Expected a boolean pinned value");
        return workflows.pin(project, workflow, body.path("pinned").asBoolean(), session);
    }

    @DeleteMapping("/{workflowId}")
    public ResponseEntity<Void> delete(HttpServletRequest request, @PathVariable("projectId") UUID project,
                                       @PathVariable("workflowId") UUID workflow) {
        workflows.delete(project, workflow, administratorSession(request));
        return ResponseEntity.noContent().build();
    }

    @PostMapping(value = "/{workflowId}/restore", produces = "application/json")
    public WorkflowProjectRepository.Item restore(HttpServletRequest request, @PathVariable("projectId") UUID project,
                                                    @PathVariable("workflowId") UUID workflow) {
        return workflows.restore(project, workflow, administratorSession(request));
    }

    private static AuthenticatedServerSessionRef administratorSession(HttpServletRequest request) {
        TrustedActor.administrator(request);
        return ServerSessionRef.from(request);
    }

    @ExceptionHandler(WorkflowReadRepository.NotFound.class)
    public ResponseEntity<WorkflowDtos.WorkflowError> notFound() {
        return WorkflowCommandController.error("NOT_FOUND", null, null);
    }

    @ExceptionHandler({WorkflowReadService.InvalidRequest.class, MethodArgumentTypeMismatchException.class,
        HttpMessageNotReadableException.class})
    public ResponseEntity<WorkflowDtos.WorkflowError> invalid() {
        return WorkflowCommandController.error("INVALID_REQUEST", null, null);
    }

    @ExceptionHandler(WorkflowMailboxStore.Conflict.class)
    public ResponseEntity<WorkflowDtos.WorkflowError> conflict(WorkflowMailboxStore.Conflict conflict) {
        return ResponseEntity.status(409).body(new WorkflowDtos.WorkflowError(1, "STATE_CONFLICT", conflict.reason(),
            "Stop the workflow and wait for its pending work to finish before moving it to the trash.",
            null, null, List.of(), null, false, null, null));
    }

    @ExceptionHandler(HostAuthorityFailure.AuthenticationFactFailure.class)
    public ResponseEntity<WorkflowDtos.WorkflowError> unauthenticated() {
        return WorkflowCommandController.error("UNAUTHENTICATED", null, null);
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class, HostAuthorityFailure.TransactionIntegrityFailure.class})
    public ResponseEntity<WorkflowDtos.WorkflowError> unavailable() {
        return WorkflowCommandController.storageUnavailable();
    }
}
