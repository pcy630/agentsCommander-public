package dev.agentsmaster.web.workflow;

import dev.agentsmaster.persistence.workflow.WorkflowCommandInput;
import dev.agentsmaster.persistence.workflow.WorkflowMailboxStore;
import dev.agentsmaster.persistence.workflow.WorkflowQualityCommands;
import dev.agentsmaster.web.WorkflowQaIdentity;
import dev.agentsmaster.persistence.workflow.authority.AuthenticatedServerSessionRef;
import dev.agentsmaster.web.TrustedActor;
import dev.agentsmaster.web.session.ServerSessionRef;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import static dev.agentsmaster.web.workflow.WorkflowDtos.*;

/** Frozen BE-002 command/receipt paths; only POST_MESSAGE has a durable handler in this slice. */
@RestController
public final class WorkflowCommandController {
    private final WorkflowMailboxStore mailbox;
    private final WorkflowCommandConfiguration.Policy policy;
    private WorkflowMailboxStore.PrepareConsumer preparation;
    private WorkflowQualityCommands quality;
    public WorkflowCommandController(WorkflowMailboxStore mailbox,WorkflowCommandConfiguration.Policy policy) {
        this.mailbox=mailbox; this.policy=policy;
    }
    public WorkflowCommandController(WorkflowMailboxStore mailbox,WorkflowCommandConfiguration.Policy policy,WorkflowMailboxStore.PrepareConsumer preparation){this(mailbox,policy);this.preparation=preparation;}
    @org.springframework.beans.factory.annotation.Autowired
    public WorkflowCommandController(WorkflowMailboxStore mailbox,WorkflowCommandConfiguration.Policy policy,
        WorkflowMailboxStore.PrepareConsumer preparation,WorkflowQualityCommands quality) {
        this(mailbox,policy,preparation);
        this.quality=quality;
    }

    static WorkflowQualityCommands.QaActor qaActor(WorkflowQaIdentity qa) {
        return new WorkflowQualityCommands.QaActor(qa.assignmentId(),qa.projectId(),qa.workflowId(),qa.resultId(),qa.candidateRevision());
    }

    @PostMapping(value="/api/projects/{projectId}/workflows/{workflowId}/commands", consumes="application/json", produces="application/json")
    public ResponseEntity<WorkflowCommandReceipt> submit(HttpServletRequest request,@PathVariable("projectId") UUID projectId,
        @PathVariable("workflowId") UUID workflowId,@RequestHeader(value="X-CSRF-Token",required=false) String csrf,@RequestBody byte[] body) {
        var qa=TrustedActor.workflowQa(request);
        if (qa.isPresent()) {
            String type=WorkflowCommandInput.commandType(body);
            if (!List.of("ACCEPT_TASK","REPORT_REVIEW").contains(type))
                throw new WorkflowCommandInput.Failure("FORBIDDEN");
            return ResponseEntity.accepted().body(dto(mailbox.quality(projectId,workflowId,null,null,qaActor(qa.get()),
                WorkflowCommandInput.quality(body),policy.featureEnabled(),quality)));
        }
        UUID actor=TrustedActor.administrator(request);
        if (csrf==null || csrf.isEmpty() || csrf.length()>512) throw new WorkflowCommandInput.Failure("INVALID_REQUEST");
        var principal=new WorkflowMailboxStore.HostPrincipal(actor,TrustedActor.credentialGeneration(request),
            TrustedActor.authenticationSession(request),TrustedActor.authenticationExpiry(request));
        AuthenticatedServerSessionRef authoritySession=ServerSessionRef.from(request);
        var receipt=switch (WorkflowCommandInput.commandType(body)) {
            case "PREPARE_AND_ACTIVATE_WORKFLOW" -> {var command=WorkflowCommandInput.prepare(body);yield mailbox.prepare(projectId,workflowId,principal,command,()->policy.forProfile(command.profileId()),authoritySession,preparation);}
            case "CREATE_WORKFLOW" -> mailbox.create(projectId,workflowId,principal,WorkflowCommandInput.create(body),policy.registration(),authoritySession);
            case "POST_MESSAGE" -> mailbox.submitLazy(projectId,workflowId,principal,true,WorkflowCommandInput.post(body),()->policy.forWorkflowPost(projectId,workflowId),authoritySession);
            case "PAUSE_DISPATCH", "RESUME_DISPATCH", "CANCEL_WORKFLOW" ->
                mailbox.control(projectId,workflowId,principal,WorkflowCommandInput.control(body),policy.current(),authoritySession);
            case "REQUEST_REWORK" -> mailbox.requestRework(projectId,workflowId,principal,authoritySession,WorkflowCommandInput.quality(body),policy.featureEnabled(),quality,preparation,policy::forProfile);
            case "REPORT_RESULT","ASSIGN_QA","TAKE_OVER","RETURN_CONTROL","ACCEPT_TASK","REPORT_REVIEW" ->
                mailbox.quality(projectId,workflowId,principal,authoritySession,null,WorkflowCommandInput.quality(body),
                    policy.featureEnabled(),quality);
            default -> { WorkflowCommandInput.validateUnavailable(body); throw new WorkflowCommandInput.Failure("CAPABILITY_UNVERIFIED"); }
        };
        return ResponseEntity.accepted().body(dto(receipt));
    }
    @GetMapping(value="/api/projects/{projectId}/workflows/{workflowId}/commands/{commandId}", produces="application/json")
    public WorkflowCommandReceipt get(HttpServletRequest request,@PathVariable("projectId") UUID projectId,
        @PathVariable("workflowId") UUID workflowId,@PathVariable("commandId") UUID commandId) {
        var qa=TrustedActor.workflowQa(request);
        if (qa.isPresent()) {
            var actor=qaActor(qa.get());
            if (!projectId.equals(actor.project()) || !workflowId.equals(actor.workflow()))
                throw new WorkflowCommandInput.Failure("NOT_FOUND");
            return dto(mailbox.getQualityReceipt(actor,commandId,quality));
        }
        return dto(mailbox.get(projectId,workflowId,TrustedActor.administrator(request),commandId,true));
    }
    private static WorkflowCommandReceipt dto(WorkflowMailboxStore.Receipt r) {
        return new WorkflowCommandReceipt(r.schemaVersion(),r.hostId(),r.projectId(),r.workflowId(),r.commandId(),r.commandType(),
            r.payloadDigest(),r.status(),Instant.parse(r.persistedAt()),new Seq(r.entityRevision()),new Seq(r.workflowSeq()),
            r.messageId(),r.queueItemId(),r.receiptUrl(),r.successorWorkflowId());
    }
    @ExceptionHandler(WorkflowMailboxStore.Conflict.class)
    public ResponseEntity<WorkflowError> conflict(WorkflowMailboxStore.Conflict failure) {
        return error(failure.reason(),failure.revision(),failure.receiptUrl());
    }
    @ExceptionHandler(WorkflowCommandInput.Failure.class)
    public ResponseEntity<WorkflowError> invalid(WorkflowCommandInput.Failure failure) { return error(failure.reason(),null,null); }
    @ExceptionHandler({MethodArgumentTypeMismatchException.class,HttpMessageNotReadableException.class})
    public ResponseEntity<WorkflowError> invalidHttp(Exception failure) { return error("INVALID_REQUEST",null,null); }
    @ExceptionHandler(dev.agentsmaster.persistence.workflow.authority.HostAuthorityFailure.class)
    public ResponseEntity<WorkflowError> hostAuthority(dev.agentsmaster.persistence.workflow.authority.HostAuthorityFailure failure){
        return error(failure instanceof dev.agentsmaster.persistence.workflow.authority.HostAuthorityFailure.AuthenticationFactFailure?"UNAUTHENTICATED":"STORAGE_UNAVAILABLE",null,null);
    }
    @ExceptionHandler({DataAccessException.class,org.springframework.transaction.TransactionException.class})
    public ResponseEntity<WorkflowError> storage(Exception failure) { return error("STORAGE_UNAVAILABLE",null,null); }
    public static ResponseEntity<WorkflowError> storageUnavailable() {
        return ResponseEntity.status(503).header("Retry-After","5").body(new WorkflowError(1,"RUNTIME_UNAVAILABLE",
            "STORAGE_UNAVAILABLE","STORAGE_UNAVAILABLE",null,null,List.of(),null,true,null,null));
    }
    static ResponseEntity<WorkflowError> error(String reason,Long revision,String url) {
        if("STORAGE_UNAVAILABLE".equals(reason))return storageUnavailable();
        if("QUEUE_FULL".equals(reason))return ResponseEntity.status(429).header("Retry-After","5").body(
            new WorkflowError(1,"RATE_LIMITED",reason,reason,revision==null?null:new Seq(Long.toString(revision)),
                null,List.of(),null,true,null,null));
        int status=switch(reason) { case "INVALID_REQUEST" -> 400; case "UNAUTHENTICATED" -> 401;
            case "FORBIDDEN" -> 403; case "NOT_FOUND" -> 404; default -> 409; };
        String code=switch(reason) { case "COMMAND_KEY_CONFLICT" -> "IDEMPOTENCY_CONFLICT";
            case "INVALID_REQUEST","UNAUTHENTICATED","FORBIDDEN","NOT_FOUND" -> reason;
            default -> "STATE_CONFLICT"; };
        var body=new WorkflowError(1,code,reason,reason,revision==null?null:new Seq(Long.toString(revision)),
            null,List.of(),url,false,null,null);
        return ResponseEntity.status(status).body(body);
    }
}
