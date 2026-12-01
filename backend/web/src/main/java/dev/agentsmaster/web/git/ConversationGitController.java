package dev.agentsmaster.web.git;

import java.util.Map;
import java.util.UUID;
import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.RepositoryException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The changes surface: one snapshot and one patch per file, read from the project directory.
 *
 * <p>Both routes are plain reads. They create no job, reserve no artifact and write no row, which is the
 * whole point of replacing the inspection path: a conversation with 200 changed files costs one status
 * read, and asking for a patch costs one diff, not a queue round trip.
 */
@RestController
public final class ConversationGitController {

    private final ProjectGitService git;
    private final ConversationRepository conversations;

    public ConversationGitController(ProjectGitService git, ConversationRepository conversations) {
        this.git = git;
        this.conversations = conversations;
    }

    @GetMapping("/api/conversations/{conversationId}/git/status")
    public GitStatus status(@PathVariable("conversationId") UUID conversationId) {
        requireVisible(conversationId);
        return git.status(conversationId);
    }

    /** {@code staged=true} reads the index patch; the worktree patch is the default. */
    @GetMapping("/api/conversations/{conversationId}/git/diff")
    public GitDiff diff(@PathVariable("conversationId") UUID conversationId,
                        @RequestParam("path") String path,
                        @RequestParam(name = "staged", defaultValue = "false") boolean staged) {
        requireVisible(conversationId);
        return git.diff(conversationId, path, staged);
    }

    /**
     * A trashed conversation has no readable changes, and the answer is the same 404 as every other content
     * route. The project directory itself is never touched: hiding access is not deleting the user's work.
     */
    private void requireVisible(UUID conversationId) {
        conversations.find(conversationId)
            .orElseThrow(() -> new RepositoryException(ErrorCode.NOT_FOUND));
    }

    /**
     * Maps the git failures to the three answers a client can act on: wrong place, wrong input, try later.
     * A caller never sees a command line, a path outside the project or a raw exit code.
     */
    @ExceptionHandler(ProjectGitException.class)
    public ResponseEntity<Map<String, Object>> failure(ProjectGitException error) {
        return switch (error.code()) {
            case INVALID_PATH -> body(400, error.code(), false);
            case NOT_A_REPOSITORY -> body(409, error.code(), false);
            case TIMEOUT, UNAVAILABLE -> body(503, error.code(), true);
        };
    }

    private static ResponseEntity<Map<String, Object>> body(int status, ProjectGitException.Code code, boolean retryable) {
        return ResponseEntity.status(status).body(Map.of("code", code.name(), "message", code.name(),
            "retryable", retryable));
    }
}
