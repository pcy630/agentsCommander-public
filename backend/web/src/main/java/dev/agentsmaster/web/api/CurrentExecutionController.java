package dev.agentsmaster.web.api;

import dev.agentsmaster.persistence.RequestLimits;
import dev.agentsmaster.persistence.uqueued.*;
import dev.agentsmaster.persistence.workflow.authority.HostSessionAuthority;
import dev.agentsmaster.runner.uqueued.CurrentExecutionService;
import dev.agentsmaster.web.session.ServerSessionRef;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** Current authorization receipt is separate from the original message admission receipt. */
@RestController
public final class CurrentExecutionController {
    private final CurrentExecutionService service;private final HostSessionAuthority authority;
    public CurrentExecutionController(CurrentExecutionService service,HostSessionAuthority authority){this.service=service;this.authority=authority;}
    public record Issue(UUID authorizationId,Long expectedRunRevision,String requestSha256){}
    @GetMapping("/api/runs/{runId}/current-execution-authorizations/input")
    public CurrentExecutionService.Confirmation input(HttpServletRequest request,@PathVariable("runId") UUID run){
        return service.confirmation(run,authority,ServerSessionRef.from(request));
    }
    @PostMapping("/api/runs/{runId}/current-execution-authorizations")
    public CurrentExecutionRepository.Receipt issue(HttpServletRequest request,@PathVariable("runId") UUID run,
            @RequestHeader("X-CSRF-Token") String csrf,@RequestBody Issue body){
        RequestLimits.text(csrf,512);
        if(body==null||body.authorizationId()==null||body.expectedRunRevision()==null||body.requestSha256()==null||!body.requestSha256().matches("[0-9a-f]{64}"))throw new CurrentExecutionFailure(400,"UQ_INVALID_CONFIRMATION");
        return service.issue(run,body.authorizationId(),body.expectedRunRevision(),body.requestSha256(),authority,ServerSessionRef.from(request));
    }
    @PostMapping("/api/runs/{runId}/current-execution-authorizations/{authorizationId}/revoke")
    public CurrentExecutionRepository.Receipt revoke(HttpServletRequest request,@PathVariable("runId") UUID run,
            @PathVariable("authorizationId") UUID authorization,@RequestHeader("X-CSRF-Token") String csrf){
        RequestLimits.text(csrf,512);return service.revoke(run,authorization,authority,ServerSessionRef.from(request));
    }
    @ExceptionHandler(CurrentExecutionFailure.class)
    ResponseEntity<Map<String,String>> failure(CurrentExecutionFailure failure){return ResponseEntity.status(failure.status()).body(Map.of("code",failure.getMessage()));}
    @ExceptionHandler({org.springframework.transaction.TransactionException.class,org.springframework.dao.DataAccessException.class})
    ResponseEntity<Map<String,String>> unavailable(RuntimeException failure){
        return ResponseEntity.status(503).body(Map.of("code","UQ_TRANSACTION_UNAVAILABLE_OR_COMMIT_UNKNOWN"));
    }
    @ExceptionHandler(org.springframework.dao.DataIntegrityViolationException.class)
    ResponseEntity<Map<String,String>> constraint(org.springframework.dao.DataIntegrityViolationException failure){
        Throwable cause=failure.getMostSpecificCause();String message=cause.getMessage()==null?"":cause.getMessage();
        if(cause instanceof java.sql.SQLException sql && "23505".equals(sql.getSQLState()))
            return ResponseEntity.status(409).body(Map.of("code","UQ_AUTHORIZATION_ID_CONFLICT"));
        if(message.contains("UQ_UNSTABLE_NATIVE_CONTEXT"))return ResponseEntity.status(409).body(Map.of("code","UQ_UNSTABLE_NATIVE_CONTEXT"));
        if(message.contains("UQ issue input changed"))return ResponseEntity.status(409).body(Map.of("code","UQ_ORIGINAL_INPUT_OR_STATE_CHANGED"));
        if(message.contains("UQ already send committed"))return ResponseEntity.status(409).body(Map.of("code","UQ_ALREADY_SEND_COMMITTED"));
        return ResponseEntity.status(503).body(Map.of("code","UQ_TRANSACTION_INTEGRITY_FAILURE"));
    }
}
