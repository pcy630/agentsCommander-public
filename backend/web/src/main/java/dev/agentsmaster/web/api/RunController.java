package dev.agentsmaster.web.api;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.RepositoryException;
import dev.agentsmaster.persistence.RequestLimits;
import dev.agentsmaster.persistence.TaskRunRepository;
import dev.agentsmaster.runner.run.RunStopService;
import dev.agentsmaster.web.TrustedActor;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * Reading and stopping one run.
 *
 * <p>The stop answer reports what the attempt achieved instead of a bare 202: a stop whose process group
 * is not proven gone keeps the project's execution right (design §9.3), and a client that cannot tell
 * that apart from a successful stop would show a stopped run that is still running.
 */
@RestController
public final class RunController {

    /** {@code status} is one of {@code stopped | already-ended | unconfirmed}. */
    public record StopReceipt(UUID runId, String status) {}

    private final TaskRunRepository runs;
    private final ConversationRepository conversations;
    private final RunStopService stops;

    public RunController(TaskRunRepository runs, ConversationRepository conversations, RunStopService stops) {
        this.runs = runs;
        this.conversations = conversations;
        this.stops = stops;
    }

    @GetMapping("/api/runs/{runId}")
    public ApiView.RunView get(@PathVariable("runId") UUID runId) {
        var run = runs.find(runId)
            .orElseThrow(() -> new RepositoryException(ErrorCode.NOT_FOUND));
        // A run is content of its conversation: once that conversation is in the recycle bin, a direct run
        // id must not become a side door to the history. The same 404 is used by the stop route.
        conversations.find(run.conversationId())
            .orElseThrow(() -> new RepositoryException(ErrorCode.NOT_FOUND));
        return ApiView.RunView.of(run);
    }

    @PostMapping("/api/runs/{runId}/stop")
    public ResponseEntity<StopReceipt> stop(HttpServletRequest http, @PathVariable("runId") UUID runId,
                                            @RequestHeader("X-CSRF-Token") String csrf) {
        TrustedActor.actor(http);
        RequestLimits.text(csrf, 512);
        var run = runs.find(runId)
            .orElseThrow(() -> new RepositoryException(ErrorCode.NOT_FOUND));
        conversations.find(run.conversationId())
            .orElseThrow(() -> new RepositoryException(ErrorCode.NOT_FOUND));
        return switch (stops.stop(runId)) {
            case NOT_FOUND -> throw new RepositoryException(ErrorCode.NOT_FOUND, runId);
            case UNCONFIRMED -> ResponseEntity.accepted().body(new StopReceipt(runId, "unconfirmed"));
            case STOPPED -> ResponseEntity.accepted().body(new StopReceipt(runId, "stopped"));
            case ALREADY_ENDED -> ResponseEntity.accepted().body(new StopReceipt(runId, "already-ended"));
        };
    }
}
