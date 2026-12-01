package dev.agentsmaster.web.workflow;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.persistence.RepositoryException;
import dev.agentsmaster.persistence.workflow.WorkflowReadRepository;
import dev.agentsmaster.web.TrustedActor;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** Frozen .4 GET paths: stable snapshot pages, events, and truthful Host readiness. */
@RestController
public final class WorkflowReadController {
    private final WorkflowReadService service;

    public WorkflowReadController(WorkflowReadService service) {
        this.service = service;
    }

    @GetMapping(value = "/api/projects/{projectId}/workflows/{workflowId}/snapshot",
        produces = "application/json")
    public WorkflowDtos.SnapshotPage snapshot(HttpServletRequest request,
        @PathVariable("projectId") UUID projectId, @PathVariable("workflowId") UUID workflowId,
        @RequestParam(name = "cursor", required = false) String cursor,
        @RequestParam(name = "limit", defaultValue = "100") int limit) {
        UUID actor = TrustedActor.administrator(request);
        return service.snapshot(actor, projectId, workflowId, cursor, limit);
    }

    @GetMapping(value = "/api/projects/{projectId}/workflows/{workflowId}/events",
        produces = "application/json")
    public WorkflowDtos.EventPage events(HttpServletRequest request,
        @PathVariable("projectId") UUID projectId, @PathVariable("workflowId") UUID workflowId,
        @RequestParam(name = "afterSeq", required = false) String afterSeq,
        @RequestParam(name = "cursor", required = false) String cursor,
        @RequestParam(name = "limit", defaultValue = "100") int limit) {
        UUID actor = TrustedActor.administrator(request);
        boolean hasAfter = afterSeq != null && !afterSeq.isEmpty();
        boolean hasCursor = cursor != null && !cursor.isEmpty();
        if (hasAfter == hasCursor)
            throw new WorkflowReadService.InvalidRequest("Provide exactly one cursor or afterSeq");
        return service.events(actor, projectId, workflowId, hasAfter ? afterSeq : null,
            hasCursor ? cursor : null, limit);
    }

    @GetMapping(value = "/api/workflow-capabilities", produces = "application/json")
    public WorkflowDtos.Readiness readiness(HttpServletRequest request) {
        TrustedActor.administrator(request);
        return service.readiness();
    }

    @ExceptionHandler(WorkflowReadService.ReadFailure.class)
    public ResponseEntity<WorkflowDtos.WorkflowError> readFailure(WorkflowReadService.ReadFailure failure) {
        return error(failure.status(), failure.code(), failure.reasonCode(), failure.getMessage());
    }

    @ExceptionHandler(WorkflowReadRepository.NotFound.class)
    public ResponseEntity<WorkflowDtos.WorkflowError> repositoryNotFound(WorkflowReadRepository.NotFound failure) {
        return error(404, "NOT_FOUND", "NOT_FOUND", "workflow not found");
    }

    @ExceptionHandler(RepositoryException.class)
    public ResponseEntity<WorkflowDtos.WorkflowError> repository(RepositoryException failure) {
        ErrorCode code = failure.code();
        return error(code.httpStatus(), code.name(), code.name(), code.name());
    }

    @ExceptionHandler({MethodArgumentTypeMismatchException.class, MissingServletRequestParameterException.class})
    public ResponseEntity<WorkflowDtos.WorkflowError> invalid(Exception failure) {
        return error(400, "INVALID_REQUEST", "INVALID_REQUEST", "invalid request");
    }

    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<WorkflowDtos.WorkflowError> unavailable(DataAccessException failure) {
        return error(503, "RUNTIME_UNAVAILABLE", "STORAGE_UNAVAILABLE", "workflow storage unavailable");
    }

    private static ResponseEntity<WorkflowDtos.WorkflowError> error(int status, String code, String reason, String message) {
        boolean retryable = "RUNTIME_UNAVAILABLE".equals(code) || "RATE_LIMITED".equals(code);
        return ResponseEntity.status(status).body(new WorkflowDtos.WorkflowError(1, code, reason, message,
            null, null, List.of(), null, retryable, null, null));
    }
}
