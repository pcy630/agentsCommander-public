package dev.agentsmaster.web.api;

import dev.agentsmaster.persistence.ServerStatusRepository;
import java.time.Instant;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Read-only diagnostics that the operator needs and no user action depends on.
 *
 * <p>These routes are registered under {@code /api/}, so they are behind the console session like every
 * other read; there is no actuator, no environment dump and no host path in the answer. The retired
 * {@code GET /api/server-status} stays gone (410) — a new reader gets a new name instead of resurrecting
 * the route the domain model retired.
 */
@RestController
public final class DiagnosticsController {

    private final ServerStatusRepository status;

    public DiagnosticsController(ServerStatusRepository status) { this.status = status; }

    /** The latest sample, or an explicit "not sampled yet" with {@code stale=true}. */
    @GetMapping("/api/diagnostics/server")
    public ServerStatusView.View server() {
        return status.readOptional().map(snapshot -> ServerStatusView.of(snapshot, Instant.now()))
            .orElseGet(ServerStatusView::empty);
    }
}
