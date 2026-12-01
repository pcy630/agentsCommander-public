package dev.agentsmaster.web.api;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.OrdinarySourceRepository;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.RepositoryException;
import dev.agentsmaster.persistence.RequestLimits;
import dev.agentsmaster.persistence.RunJournal;
import dev.agentsmaster.persistence.workflow.authority.CurrentTransactionConnection;
import dev.agentsmaster.persistence.workflow.authority.HostSessionAuthority;
import dev.agentsmaster.runtime.process.ProcessSupervisor;
import dev.agentsmaster.runtime.provider.ProviderRegistry;
import dev.agentsmaster.web.session.ServerSessionRef;
import org.springframework.beans.factory.annotation.Autowired;
import dev.agentsmaster.web.TrustedActor;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;

/**
 * The one way a user message becomes a run (design §9.1).
 *
 * <p>The submit writes exactly one durable fact — a {@code QUEUED} run with its message — and returns. It
 * starts no process and waits for no CLI. Admission validates a new conversation's concrete selection
 * against its stored project catalog, and the queue decides when the run starts.
 *
 * <p>{@code Idempotency-Key} is the only replay authority (a retried submit is the same run). The frozen
 * selection is written here and never re-derived later, so the run keeps the choices the user made even
 * after the project or conversation defaults change.
 */
@RestController
public final class MessageController {

    /**
     * The submit body: the text, the optional execution choices and the uploaded files.
     *
     * @param text          nullable and may be empty, but only together with at least one attachment; the
     *                      admission transaction judges the pair because it is the only place that sees both
     * @param attachmentIds upload ids in the order the user attached them; null means none
     */
    public record Submit(String text, Execution execution, List<UUID> attachmentIds) {}

    /**
     * LEGACY conversations retain nullable CLI defaults. A new conversation must resolve a concrete model
     * and every supported effort before admission; null effort is legal only when none is supported.
     *
     * @param selectionRevision the conversation revision the page edited against. A new-rule (EDITABLE)
     *                          conversation requires it, so a tab that saved against an older revision
     *                          cannot freeze choices the user never saw.
     */
    public record Execution(String requestedModelId, String approvalMode, String thoughtLevel,
                            Long selectionRevision) {}

    public record Admitted(UUID conversationId, UUID runId, long admissionSeq, boolean replay) {}

    private static final int MAX_TEXT = 65536;

    private final ConversationRepository conversations;
    private final ProjectRepository projects;
    private final RunJournal journal;
    private final ProviderRegistry providers;
    private final OrdinarySourceRepository ordinary;
    private final HostSessionAuthority authority;
    private final TransactionTemplate transactions;
    private final DataSource dataSource;
    private final JdbcTemplate jdbc;

    /** Test/legacy construction: no ordinary source verification. */
    public MessageController(ConversationRepository conversations, ProjectRepository projects, RunJournal journal) {
        this(conversations, projects, journal, null);
    }

    /** Test/legacy construction: no ordinary source verification. */
    public MessageController(ConversationRepository conversations, ProjectRepository projects, RunJournal journal,
                             ProviderRegistry providers) {
        this(conversations, projects, journal, providers, null, null, null, null, null);
    }

    /** Production wiring: new ordinary conversations admit only through the verified scope. */
    @Autowired
    public MessageController(ConversationRepository conversations, ProjectRepository projects, RunJournal journal,
                             ProviderRegistry providers, OrdinarySourceRepository ordinary,
                             HostSessionAuthority authority, TransactionTemplate transactions, DataSource dataSource,
                             JdbcTemplate jdbc) {
        this.providers = providers;
        this.conversations = conversations;
        this.projects = projects;
        this.journal = journal;
        this.ordinary = ordinary;
        this.authority = authority;
        this.transactions = transactions;
        this.dataSource = dataSource;
        this.jdbc = jdbc;
    }

    @PostMapping("/api/conversations/{conversationId}/messages")
    public ResponseEntity<Admitted> submit(HttpServletRequest http,
                                           @PathVariable("conversationId") UUID conversationId,
                                           @RequestHeader("Idempotency-Key") String key,
                                           @RequestHeader("X-CSRF-Token") String csrf,
                                           @RequestBody Submit body) {
        UUID actor = TrustedActor.actor(http);
        RequestLimits.text(csrf, 512);
        RequestLimits.key(key);
        if (body == null) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        // The contract allows an empty string, but only when files are attached: normalising null to ""
        // here keeps the admission's own comparison ("the same request") exact.
        String text = body.text() == null ? "" : body.text();
        RequestLimits.textAllowEmpty(text, MAX_TEXT);

        var conversation = conversations.find(conversationId)
            .orElseThrow(() -> new RepositoryException(ErrorCode.NOT_FOUND));
        projects.find(conversation.projectId())
            .orElseThrow(() -> new RepositoryException(ErrorCode.NOT_FOUND));

        conversations.requireOrdinaryMutation(conversationId);
        Execution execution = body.execution();
        Long revision = execution == null ? null : execution.selectionRevision();
        if (revision != null && revision < 0) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        // A conversation created under the lock rule must say which revision it edited against; without it
        // the server would have to guess whether the page ever saw the current choices.
        if (ConversationRepository.ExecutionState.EDITABLE.equals(conversation.executionState())
            && revision == null)
            throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        // The conversation's own default is the fallback, resolved here and frozen below: the dispatcher
        // still reads only task_run.frozen_selection, so changing the conversation later cannot rewrite a
        // run that is already queued (design §8.3, RunDispatcherIT).
        String model = execution != null && execution.requestedModelId() != null
            ? execution.requestedModelId() : conversation.modelId();
        String effort = execution != null && execution.thoughtLevel() != null
            ? execution.thoughtLevel() : conversation.thoughtLevel();
        JsonNode selection = AdmissionSelection.freeze(providers, conversation.providerId(), model,
            execution == null ? null : execution.approvalMode(), effort);

        if (providers != null) ExecutionCapabilityValidation.requireSupported(providers, selection);

        UUID runId = UUID.randomUUID();
        RunJournal.Reservation reservation;
        if (ordinary != null && isOrdinaryConversation(conversationId)) {
            reservation = admitGuarded(http, conversation, runId, text, selection, key, revision,
                body.attachmentIds());
        } else {
            // Legacy/unknown conversations keep the previous admission path; this slice does not reclassify
            // them, attach provenance, or gate every old conversation with 409.
            RunJournal.Admission admission = new RunJournal.Admission(runId, conversation.projectId(),
                conversationId, text, selection, key, ProcessSupervisor.unitName(runId.toString()), revision,
                actor.toString(), body.attachmentIds());
            try {
                reservation = journal.admit(admission);
            } catch (RunJournal.StalePlainAdmission stale) {
                // A guard was attached between the pre-read and the admission lock. The plain transaction
                // is already rollback-only and has exited; re-enter exactly once through the real guarded
                // path with a fresh A-03 verification. Never keep a plain receipt, never answer 202 here,
                // and never fall back to another plain attempt.
                reservation = admitGuarded(http, conversation, runId, text, selection, key, revision,
                    body.attachmentIds());
            }
        }
        return ResponseEntity.accepted().body(new Admitted(reservation.conversationId(), reservation.runId(),
            reservation.admissionSeq(), reservation.replay()));
    }

    /** The guarded admission: lifecycle → real A-03 → installation → run/message/identity in one commit. */
    private RunJournal.Reservation admitGuarded(HttpServletRequest http, ConversationRepository.Conversation conversation,
                                                UUID runId, String text, JsonNode selection, String key,
                                                Long revision, List<UUID> attachmentIds) {
        ServerSessionRef ref = ServerSessionRef.from(http);
        RunJournal.Admission admission = new RunJournal.Admission(runId, conversation.projectId(),
            conversation.conversationId(), text, selection, key, ProcessSupervisor.unitName(runId.toString()),
            revision, ref.actorId().toString(), attachmentIds);
        try {
            return transactions.execute(status -> {
                CurrentTransactionConnection current = CurrentTransactionConnection.capture(dataSource);
                OrdinarySourceRepository.Scope scope = ordinary.begin(current, conversation.projectId(),
                    authority, ref);
                return journal.admitOrdinary(current, scope, admission);
            });
        } catch (RunJournal.OrdinaryCatalogSelectionUnobserved refused) {
            // The template above is the outermost physical transaction; this catch runs after its
            // completion, never inside the lock-holding callback.
            throw journal.diagnoseOrdinaryCatalogSelection(refused);
        }
    }

    private boolean isOrdinaryConversation(UUID conversationId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
            "select exists(select 1 from wf_conversation_guard where conversation_id=?)",
            Boolean.class, conversationId));
    }
}
