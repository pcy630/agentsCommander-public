package dev.agentsmaster.web.api;

import dev.agentsmaster.persistence.RequestLimits;
import dev.agentsmaster.web.TrustedActor;
import dev.agentsmaster.web.imports.ProjectImportService;
import dev.agentsmaster.web.session.ServerSessionRef;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * Polling and retrying one Git import (card T2.3).
 *
 * <p>A refresh of the browser must show the same operation, so the read is by id and returns the stored
 * stage rather than any in-memory progress. Retry is a separate POST because it is a user decision: the
 * server never re-runs a clone on its own after a crash (design §10.2).
 */
@RestController
public final class ImportOperationController {

    private final ProjectImportService imports;

    public ImportOperationController(ProjectImportService imports) { this.imports = imports; }

    @GetMapping("/api/import-operations/{operationId}")
    public ProjectImportService.ImportView get(HttpServletRequest http,
                                               @PathVariable("operationId") UUID operationId) {
        TrustedActor.actor(http);
        return imports.status(operationId);
    }

    @PostMapping("/api/import-operations/{operationId}/retry")
    public ResponseEntity<ProjectImportService.ImportView> retry(
            HttpServletRequest http,
            @PathVariable("operationId") UUID operationId,
            @RequestHeader("X-CSRF-Token") String csrf,
            @RequestBody(required = false) ProjectImportService.Correction correction) {
        TrustedActor.actor(http);
        RequestLimits.text(csrf, 512);
        // A retry is a request: the service verifies the real session in the same transaction that locks
        // the operation, so a background thread can never renew an authorization of its own.
        return ResponseEntity.accepted().body(imports.retry(operationId, correction,
            ServerSessionRef.from(http)));
    }
}
