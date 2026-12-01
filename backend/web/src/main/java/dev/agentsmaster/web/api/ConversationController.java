package dev.agentsmaster.web.api;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.ConversationTitle;
import dev.agentsmaster.persistence.OrdinarySourceRepository;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.ProviderCatalogRepository;
import dev.agentsmaster.persistence.RepositoryException;
import dev.agentsmaster.persistence.RequestLimits;
import dev.agentsmaster.persistence.workflow.authority.CurrentTransactionConnection;
import dev.agentsmaster.persistence.workflow.authority.HostSessionAuthority;
import dev.agentsmaster.runtime.provider.ProviderRegistry;
import dev.agentsmaster.web.session.ServerSessionRef;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;

/**
 * The conversation is the unit a user opens: one project, one provider, one timeline (design §6.3).
 *
 * <p>Creating one needs no task and starts no process — it opens an empty conversation that the first
 * message later admits a run under. The provider is inherited from the project when the form does not
 * choose one, and a project with no default and no explicit choice is a client error rather than a
 * guessed vendor.
 */
@RestController
public final class ConversationController {

    public record Create(UUID projectId, String providerId, String title) {}

    /**
     * The conversation's execution default. PUT, not PATCH: the body replaces both values, and an explicit
     * null is how the console says "go back to the CLI's default".
     */
    public record UpdateExecution(String modelId, String thoughtLevel) {}

    private final ProjectRepository projects;
    private final ConversationRepository conversations;
    private final ProviderRegistry providers;
    private final ProviderCatalogRepository catalogs;
    private final ConversationLifecycleService lifecycle;
    private final OrdinarySourceRepository ordinary;
    private final HostSessionAuthority authority;
    private final TransactionTemplate transactions;
    private final DataSource dataSource;

    /** Test/legacy construction: no ordinary source verification. */
    public ConversationController(ProjectRepository projects, ConversationRepository conversations,
                                  ProviderRegistry providers, ProviderCatalogRepository catalogs,
                                  ConversationLifecycleService lifecycle) {
        this(projects, conversations, providers, catalogs, lifecycle, null, null, null, null);
    }

    /** Production wiring: every new conversation is inserted by the narrow ordinary function. */
    @Autowired
    public ConversationController(ProjectRepository projects, ConversationRepository conversations,
                                  ProviderRegistry providers, ProviderCatalogRepository catalogs,
                                  ConversationLifecycleService lifecycle, OrdinarySourceRepository ordinary,
                                  HostSessionAuthority authority, TransactionTemplate transactions,
                                  DataSource dataSource) {
        this.projects = projects;
        this.conversations = conversations;
        this.providers = providers;
        this.catalogs = catalogs;
        this.lifecycle = lifecycle;
        this.ordinary = ordinary;
        this.authority = authority;
        this.transactions = transactions;
        this.dataSource = dataSource;
    }

    /**
     * @param deleted false (default) is the active rail; true is the recycle bin, newest deletion first
     */
    @GetMapping("/api/projects/{projectId}/conversations")
    public List<ApiView.ConversationView> list(@PathVariable("projectId") UUID projectId,
                                               @RequestParam(name = "deleted", defaultValue = "false")
                                               boolean deleted) {
        projects.find(projectId).orElseThrow(() -> new RepositoryException(ErrorCode.NOT_FOUND));
        return conversations.listByProject(projectId, deleted).stream().map(ApiView.ConversationView::of).toList();
    }

    @GetMapping("/api/conversations/{conversationId}")
    public ApiView.ConversationView get(@PathVariable("conversationId") UUID conversationId) {
        return conversations.find(conversationId).map(ApiView.ConversationView::of)
            .orElseThrow(() -> new RepositoryException(ErrorCode.NOT_FOUND));
    }

    /**
     * Records an explicit user open: the only read-side action that can move a conversation in the rail.
     *
     * <p>It is a POST for old clients, but it is deliberately read-only: opening or browsing is not
     * using a conversation, so only the first acceptance of a new message moves the rail. The server
     * answers the current row and leaves {@code lastUsedAt} untouched.
     */
    @PostMapping("/api/conversations/{conversationId}/touch")
    public ApiView.ConversationView touch(@PathVariable("conversationId") UUID conversationId,
                                          @RequestHeader("X-CSRF-Token") String csrf) {
        RequestLimits.text(csrf, 512);
        return ApiView.ConversationView.of(lifecycle.touch(conversationId));
    }

    /**
     * Moves a conversation to the recycle bin. It is not a delete: history and uploaded files stay, and a
     * run that has not ended refuses the move with 409 instead of being stopped or orphaned.
     */
    @DeleteMapping("/api/conversations/{conversationId}")
    public ResponseEntity<Void> trash(@PathVariable("conversationId") UUID conversationId,
                                      @RequestHeader("X-CSRF-Token") String csrf) {
        RequestLimits.text(csrf, 512);
        lifecycle.trash(conversationId);
        return ResponseEntity.noContent().build();
    }

    /** Restores a trashed conversation, preserving its old {@code lastUsedAt} until a new message is accepted. */
    @PostMapping("/api/conversations/{conversationId}/restore")
    public ApiView.ConversationView restore(@PathVariable("conversationId") UUID conversationId,
                                            @RequestHeader("X-CSRF-Token") String csrf) {
        RequestLimits.text(csrf, 512);
        return ApiView.ConversationView.of(lifecycle.restore(conversationId).conversation());
    }

    /**
     * Sets what the next submit of this conversation starts from.
     *
     * <p>Validation is deliberately permissive: a value is checked against the provider's catalog only
     * when a catalog exists, because before the first run nothing has been observed and refusing an
     * unobserved-but-real model id would make the console unusable on a fresh deployment. A value the
     * catalog does list as absent is refused — that is a real mistake, not a gap in knowledge.
     *
     * <p>Nothing here touches a queued or running run: those carry a frozen selection.
     */
    @PutMapping("/api/conversations/{conversationId}/execution")
    public ApiView.ConversationView updateExecution(@PathVariable("conversationId") UUID conversationId,
                                                    @RequestHeader("X-CSRF-Token") String csrf,
                                                    @RequestBody UpdateExecution body) {
        RequestLimits.text(csrf, 512);
        if (body == null) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        var conversation = conversations.find(conversationId)
            .orElseThrow(() -> new RepositoryException(ErrorCode.NOT_FOUND));
        // The rule is the same one the repository enforces; checking it first answers "locked" instead of a
        // catalog complaint about a value the user is not allowed to change anyway.
        if (ConversationRepository.ExecutionState.LOCKED.equals(conversation.executionState()))
            throw new RepositoryException(ErrorCode.CONVERSATION_EXECUTION_LOCKED);
        String model = trimmed(body.modelId(), 200);
        String effort = trimmed(body.thoughtLevel(), 40);
        requireOffered(conversation.providerId(), conversation.projectId(), "models", model,
            ErrorCode.EXECUTION_MODEL_UNAVAILABLE);
        requireOffered(conversation.providerId(), conversation.projectId(), "thoughtLevels", effort,
            ErrorCode.EXECUTION_CONFIG_REQUIRED);
        conversations.updateExecution(conversationId, model, effort);
        return conversations.find(conversationId).map(ApiView.ConversationView::of)
            .orElseThrow(() -> new RepositoryException(ErrorCode.NOT_FOUND));
    }

    /** A value is refused only when a catalog exists for this project and does not list it. Null is always allowed. */
    private void requireOffered(String providerId, UUID projectId, String field, String value, ErrorCode code) {
        if (value == null) return;
        if (!catalogs.offers(providerId, projectId, field, value)) {
            // No observation at all is a gap in knowledge, not a refusal: before the first discovery an
            // unobserved-but-real value must stay usable.
            var any = catalogs.find(providerId, projectId.toString());
            if (any.isEmpty()) return;
            throw new RepositoryException(code);
        }
    }

    private static String trimmed(String value, int maximum) {
        if (value == null || value.isBlank()) return null;
        RequestLimits.text(value, maximum);
        return value.trim();
    }

    /**
     * The future-admission body. The target, actor, host and source kind never come from here: only the
     * revision the console edited against and the caller's own activation id.
     */
    public record FutureAdmission(long expectedExecutionRevision, UUID activationId) {}

    /** What the console may show about a grant; every field is a server-side fact. */
    public record FutureAdmissionView(UUID activationId, UUID projectId, UUID conversationId,
                                      long expectedExecutionRevision, Instant grantedAt, Instant revokedAt) {
        static FutureAdmissionView of(OrdinarySourceRepository.FutureAdmissionGrant grant) {
            return new FutureAdmissionView(grant.activationId(), grant.projectId(), grant.conversationId(),
                grant.expectedExecutionRevision(), grant.grantedAt(), grant.revokedAt());
        }
    }

    /**
     * Grants this exact, existing conversation permission for <em>future</em> ordinary submissions.
     *
     * <p>It is a separate, explicit act: a plain submit never attaches an old conversation by itself, and
     * the target's current execution revision must match what the caller saw. The source kind, actor,
     * generation and host are supplied by the server inside the transaction, after the real A-03 check.
     */
    @PostMapping("/api/conversations/{conversationId}/future-admission")
    public FutureAdmissionView attachFutureAdmission(HttpServletRequest http,
                                                     @PathVariable("conversationId") UUID conversationId,
                                                     @RequestHeader("X-CSRF-Token") String csrf,
                                                     @RequestBody FutureAdmission body) {
        RequestLimits.text(csrf, 512);
        if (body == null || body.activationId() == null)
            throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        return grant(http, conversationId, (current, scope) -> ordinary.attachFutureAdmission(current, scope,
            conversationId, body.expectedExecutionRevision(), body.activationId()));
    }

    /** Revocation only withdraws permission for future keys; accepted receipts keep their validity. */
    @PostMapping("/api/conversations/{conversationId}/future-admission/{activationId}/revoke")
    public FutureAdmissionView revokeFutureAdmission(HttpServletRequest http,
                                                     @PathVariable("conversationId") UUID conversationId,
                                                     @PathVariable("activationId") UUID activationId,
                                                     @RequestHeader("X-CSRF-Token") String csrf) {
        RequestLimits.text(csrf, 512);
        return grant(http, conversationId, (current, scope) ->
            ordinary.revokeFutureAdmission(current, scope, conversationId, activationId));
    }

    private FutureAdmissionView grant(HttpServletRequest http, UUID conversationId,
            java.util.function.BiFunction<CurrentTransactionConnection, OrdinarySourceRepository.Scope,
                OrdinarySourceRepository.FutureAdmissionGrant> write) {
        if (ordinary == null) throw new RepositoryException(ErrorCode.RUNTIME_UNAVAILABLE);
        var conversation = conversations.find(conversationId)
            .orElseThrow(() -> new RepositoryException(ErrorCode.NOT_FOUND));
        return transactions.execute(status -> {
            CurrentTransactionConnection current = CurrentTransactionConnection.capture(dataSource);
            // Real request scope: lifecycle SHARE, real A-03 verification, installation lock.
            OrdinarySourceRepository.Scope scope = ordinary.begin(current, conversation.projectId(),
                authority, ServerSessionRef.from(http));
            return FutureAdmissionView.of(write.apply(current, scope));
        });
    }

    @PostMapping("/api/conversations")
    public ResponseEntity<ApiView.ConversationView> create(HttpServletRequest http,
                                                           @RequestHeader("X-CSRF-Token") String csrf,
                                                           @RequestBody Create body) {
        RequestLimits.text(csrf, 512);
        if (body == null || body.projectId() == null) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        var project = projects.find(body.projectId())
            .orElseThrow(() -> new RepositoryException(ErrorCode.NOT_FOUND));

        String providerId = ProviderSelection.resolve(body.providerId(), project.defaultProviderId(), providers);

        UUID conversationId = UUID.randomUUID();
        // A conversation nobody named yet starts as a placeholder, not as a hash: the first accepted message
        // replaces it (RunJournal.reserve). A name the caller supplied is a person's choice and is MANUAL.
        boolean named = body.title() != null && !body.title().isBlank();
        String title = named ? body.title().trim() : ConversationTitle.EMPTY;
        RequestLimits.text(title, 400);
        if (ordinary == null) {
            conversations.insert(conversationId, project.projectId(), providerId, title,
                named ? ConversationRepository.TitleSource.MANUAL : ConversationRepository.TitleSource.PLACEHOLDER,
                null);
        } else {
            // The narrow function inserts the conversation and its provenance/guard atomically. Do not call
            // ConversationRepository.insert first: that would leave an unprovenanced row or attach provenance
            // to an existing/historical conversation.
            transactions.executeWithoutResult(status -> {
                CurrentTransactionConnection current = CurrentTransactionConnection.capture(dataSource);
                OrdinarySourceRepository.Scope scope = ordinary.begin(current, project.projectId(), authority,
                    ServerSessionRef.from(http));
                ordinary.createConversation(current, scope, conversationId, providerId, title,
                    named ? ConversationRepository.TitleSource.MANUAL
                          : ConversationRepository.TitleSource.PLACEHOLDER,
                    null);
            });
        }
        return ResponseEntity.status(201).body(conversations.find(conversationId)
            .map(ApiView.ConversationView::of)
            .orElseThrow(() -> new RepositoryException(ErrorCode.NOT_FOUND)));
    }
}
