package dev.agentsmaster.web.workflow;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.persistence.RepositoryException;
import dev.agentsmaster.persistence.workflow.WorkflowCandidateStore;
import dev.agentsmaster.persistence.workflow.WorkflowMailboxStore;
import dev.agentsmaster.persistence.workflow.WorkflowQualityCommands;
import dev.agentsmaster.web.TrustedActor;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/projects/{projectId}/workflows/{workflowId}/candidates/{resultId}/revisions/{candidateRevision}")
public final class WorkflowCandidateController {
    private final WorkflowCandidateStore candidates;
    private final WorkflowQualityCommands quality;

    public WorkflowCandidateController(WorkflowCandidateStore candidates,WorkflowQualityCommands quality) {
        this.candidates=candidates;
        this.quality=quality;
    }

    @GetMapping(value="/manifest",produces="application/json")
    public JsonNode manifest(HttpServletRequest request, @PathVariable("projectId") UUID projectId,
                             @PathVariable("workflowId") UUID workflowId, @PathVariable("resultId") UUID resultId,
                             @PathVariable("candidateRevision") String candidateRevision) {
        return candidates.manifest(authorize(request,projectId,workflowId,resultId,candidateRevision));
    }

    @GetMapping(value="/diff",produces="application/json")
    public JsonNode diff(HttpServletRequest request, @PathVariable("projectId") UUID projectId,
                         @PathVariable("workflowId") UUID workflowId, @PathVariable("resultId") UUID resultId,
                         @PathVariable("candidateRevision") String candidateRevision) {
        return candidates.diff(authorize(request,projectId,workflowId,resultId,candidateRevision));
    }

    @GetMapping(value="/download",produces="application/octet-stream")
    public ResponseEntity<byte[]> download(HttpServletRequest request, @PathVariable("projectId") UUID projectId,
                                            @PathVariable("workflowId") UUID workflowId, @PathVariable("resultId") UUID resultId,
                                            @PathVariable("candidateRevision") String candidateRevision) {
        var scope=authorize(request,projectId,workflowId,resultId,candidateRevision);
        byte[] archive=candidates.archive(scope);
        String name="candidate-"+resultId+"-r"+scope.revision()+".zip";
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment().filename(name).build().toString())
            .contentType(MediaType.APPLICATION_OCTET_STREAM).contentLength(archive.length).body(archive);
    }

    @GetMapping(value="/qa",produces="application/json")
    public JsonNode qaPackage(HttpServletRequest request, @PathVariable("projectId") UUID projectId,
                              @PathVariable("workflowId") UUID workflowId, @PathVariable("resultId") UUID resultId,
                              @PathVariable("candidateRevision") String candidateRevision) {
        var scope=authorize(request,projectId,workflowId,resultId,candidateRevision);
        return quality.qaPackage(scope,TrustedActor.workflowQa(request).map(WorkflowCommandController::qaActor).orElse(null));
    }

    private WorkflowCandidateStore.Scope authorize(HttpServletRequest request,UUID project,UUID workflow,
                                                    UUID result,String revision) {
        long number;
        try { number=Long.parseLong(new WorkflowDtos.Seq(revision).value()); }
        catch (IllegalArgumentException invalid) { throw new RepositoryException(ErrorCode.INVALID_REQUEST); }
        var scope=new WorkflowCandidateStore.Scope(project,workflow,result,number);
        var qa=TrustedActor.workflowQa(request);
        if (qa.isEmpty()) TrustedActor.administrator(request);
        else quality.requireQaScope(scope,WorkflowCommandController.qaActor(qa.get()));
        return scope;
    }

    @ExceptionHandler(WorkflowMailboxStore.Conflict.class)
    public ResponseEntity<WorkflowDtos.WorkflowError> conflict(WorkflowMailboxStore.Conflict failure) {
        return WorkflowCommandController.error(failure.reason(),failure.revision(),failure.receiptUrl());
    }

    @ExceptionHandler(RepositoryException.class)
    public ResponseEntity<WorkflowDtos.WorkflowError> repository(RepositoryException failure) {
        return WorkflowCommandController.error(failure.code().name(),null,null);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<WorkflowDtos.WorkflowError> invalid(MethodArgumentTypeMismatchException failure) {
        return WorkflowCommandController.error("INVALID_REQUEST",null,null);
    }

    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<WorkflowDtos.WorkflowError> storage(DataAccessException failure) {
        return WorkflowCommandController.error("STORAGE_UNAVAILABLE",null,null);
    }
}
