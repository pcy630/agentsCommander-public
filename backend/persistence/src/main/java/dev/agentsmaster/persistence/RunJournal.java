package dev.agentsmaster.persistence;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.domain.RunEndReason;
import dev.agentsmaster.persistence.workflow.authority.CurrentTransactionConnection;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

/**
 * The only writer of run identity, send intent, delivery evidence, terminal state and revision
 * (refactor card T1.5).
 *
 * <p>It replaces {@code DispatchJournal}'s "reserve a slot, then journal a launch, then acknowledge"
 * sequence, which existed to keep a container scheduler honest. What survives is the part that was never
 * about containers: a submit is idempotent, a terminal write happens once, and a revision is allocated in
 * the same transaction that inserts the rows using it.
 *
 * <p>Three rules are enforced here rather than at call sites:
 * <ul>
 *   <li><b>Idempotent submit.</b> {@link #reserve} is keyed by the caller's idempotency key. A replay
 *       returns the original run and writes nothing, including no second user message and no second
 *       admission number. Two concurrent submits of one key produce one row because the unique index
 *       decides, not the pre-check.</li>
 *   <li><b>Terminal once.</b> {@link #settle} carries {@code where state<>'ENDED'}, so a late terminal or
 *       a retried settle leaves the first end reason untouched and returns empty.</li>
 *   <li><b>No uncommitted revisions.</b> {@link #append} reserves as many revisions as it is about to
 *       insert and inserts them in the same transaction. A rollback therefore returns the numbers too, so
 *       a reconnecting reader can never be told to continue after a revision that does not exist.</li>
 * </ul>
 *
 * <p>Send intent is expressed as {@code state='RUNNING'} plus a null {@code delivery_evidence}: there is no
 * separate "about to send" column or event on purpose. If the process dies after the intent was written,
 * the run reads as "attempted, outcome unknown", which is exactly what must never be retried
 * automatically — a second column could only add a way to tell the two apart and then guess wrong.
 */
public final class RunJournal {
    /** Whole-transaction retry required: recapture A03 and enter guarded admission. */
    public static final class StalePlainAdmission extends RuntimeException {
        public StalePlainAdmission() { super("STALE_PLAIN_ADMISSION"); }
    }

    /**
     * The result of a submit.
     *
     * @param replay true when the idempotency key was already known, in which case every other value
     *               describes the original run and nothing was written
     */
    public record Reservation(UUID runId, UUID projectId, UUID conversationId, long admissionSeq, boolean replay) {}

    /**
     * One submit as admission sees it.
     *
     * @param selectionRevision the {@code conversation.execution_revision} the page edited against, or null
     *                          for an internal caller that did not read one. A new conversation refuses a
     *                          stale value instead of freezing choices the user never saw.
     * @param actorId           who uploaded the files; the admission accepts only an upload this actor owns.
     *                          Null for an internal caller, which carries no upload ids.
     * @param attachmentIds     the upload ids in the order the user sent them; null means none
     */
    public record Admission(UUID runId, UUID projectId, UUID conversationId, String text,
                            JsonNode frozenSelection, String idempotencyKey, String unitName,
                            Long selectionRevision, String actorId, List<UUID> attachmentIds) {

        /**
         * The pre-attachment shape: an internal caller that has no uploaded file to bind. Every field of
         * the old record keeps its meaning, so existing callers and tests need no rewrite.
         */
        public Admission(UUID runId, UUID projectId, UUID conversationId, String text,
                         JsonNode frozenSelection, String idempotencyKey, String unitName,
                         Long selectionRevision) {
            this(runId, projectId, conversationId, text, frozenSelection, idempotencyKey, unitName,
                selectionRevision, null, List.of());
        }
    }

    /**
     * One event about to be written.
     *
     * @param eventId supplied by the caller and stable across retries: a redelivery of the same native
     *                frame carries the same id and is recognised as a replay
     */
    public record EventDraft(UUID eventId, String type, Instant occurredAt, JsonNode payload) {
        public EventDraft {
            Objects.requireNonNull(eventId, "eventId");
            if (type == null || type.isBlank()) throw new IllegalArgumentException("type must not be blank");
            Objects.requireNonNull(occurredAt, "occurredAt");
            Objects.requireNonNull(payload, "payload");
        }
    }

    /** How many files one message may carry (design §5.5); the same number the upload policy advertises. */
    public static final int MAX_ATTACHMENTS = RequestLimits.ATTACHMENTS_PER_MESSAGE;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final ProjectRepository projects;
    private final ConversationRepository conversations;
    private final TaskRunRepository runs;
    private final RunEventRepository events;
    private final MessageRepository messages;
    private final DecisionRepository decisions;
    private final ProviderCatalogRepository catalogs;
    private final AttachmentRepository attachments;
    private final AttachmentUploadRepository uploads;
    private final OrdinarySourceRepository ordinarySources;
    private final java.util.function.BooleanSupplier catalogProbeBlocked;

    /** The gate is inspected after the admission transaction callback has ended. */
    private static final class MissingCatalogSelection extends RuntimeException {
        final String model;
        MissingCatalogSelection(String model) { this.model = model; }
    }

    /** Opaque refusal to be diagnosed only after its original physical transaction completes. */
    public static final class OrdinaryCatalogSelectionUnobserved extends RuntimeException {
        private final String model;
        private volatile boolean transactionCompleted;
        private OrdinaryCatalogSelectionUnobserved(String model) {
            super("ORDINARY_CATALOG_SELECTION_UNOBSERVED");
            this.model=model;
        }
    }

    /**
     * Convert an ordinary missing-observation refusal after its original transaction
     * has completed; never probe the container gate while a transaction is active.
     */
    public RepositoryException diagnoseOrdinaryCatalogSelection(OrdinaryCatalogSelectionUnobserved refusal) {
        Objects.requireNonNull(refusal,"refusal");
        if (!refusal.transactionCompleted || TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isSynchronizationActive())
            throw new IllegalStateException("ORDINARY_DIAGNOSTIC_REQUIRES_COMPLETED_TRANSACTION");
        return new RepositoryException(diagnoseUnsupportedSelection(false,refusal.model,catalogProbeBlocked));
    }

    public RunJournal(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this(jdbc, transactions, () -> false);
    }

    /** The diagnostic supplier observes the execution gate; it is not an admission security boundary. */
    public RunJournal(JdbcTemplate jdbc, TransactionTemplate transactions,
                      java.util.function.BooleanSupplier catalogProbeBlocked) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.transactions = Objects.requireNonNull(transactions, "transactions");
        this.catalogProbeBlocked = Objects.requireNonNull(catalogProbeBlocked, "catalogProbeBlocked");
        this.projects = new ProjectRepository(jdbc);
        this.conversations = new ConversationRepository(jdbc);
        this.runs = new TaskRunRepository(jdbc);
        this.events = new RunEventRepository(jdbc);
        this.messages = new MessageRepository(jdbc);
        this.decisions = new DecisionRepository(jdbc);
        this.catalogs = new ProviderCatalogRepository(jdbc);
        this.attachments = new AttachmentRepository(jdbc);
        this.uploads = new AttachmentUploadRepository(jdbc);
        this.ordinarySources = new OrdinarySourceRepository(jdbc);
    }

    static ErrorCode diagnoseUnsupportedSelection(boolean observed, String model, java.util.function.BooleanSupplier blocked) {
        if (!observed && model != null && !model.isBlank()) {
            try {
                if (blocked.getAsBoolean()) return ErrorCode.EXECUTION_ADMISSION_BLOCKED;
            } catch (RuntimeException unavailable) {
                // An unreadable gate is not evidence of a blocked catalog probe.
            }
        }
        return ErrorCode.INVALID_REQUEST;
    }

    /**
     * Admits one user message as one run, generating the run id here.
     *
     * @see #reserve(UUID, UUID, UUID, String, JsonNode, String, String)
     */
    public Reservation reserve(UUID projectId, UUID conversationId, String text, JsonNode frozenSelection,
                               String idempotencyKey, String unitName) {
        return reserve(UUID.randomUUID(), projectId, conversationId, text, frozenSelection, idempotencyKey, unitName);
    }

    /**
     * Admits one user message as one run: allocates the project position, writes the run row and the user
     * message, and returns after commit.
     *
     * <p>The caller supplies {@code runId} because {@code unitName} is derived from it
     * ({@code ProcessSupervisor.unitName}) and persistence must not depend on runtime. Generating the id
     * first, deriving the unit name from it and only then inserting is therefore the one order that keeps
     * the unit-naming rule in a single place instead of letting each caller format a name.
     *
     * @param runId            the run identity to insert; a replay of a known {@code idempotencyKey}
     *                         returns the original run and ignores this value
     * @param unitName the OS-level name of the process group this run will own, derived by
     *                 {@code ProcessSupervisor.unitName} so the naming rule stays in one place
     */
    public Reservation reserve(UUID runId, UUID projectId, UUID conversationId, String text,
                               JsonNode frozenSelection, String idempotencyKey, String unitName) {
        return admit(new Admission(runId, projectId, conversationId, text, frozenSelection, idempotencyKey,
            unitName, null));
    }

    /**
     * Admits one user message and, for a new-rule conversation, freezes its execution in the same
     * transaction.
     *
     * <p>The conversation row is locked before anything is written, and the lock check, the revision check,
     * the upload locks, the run row, the user message, its attachment references and the title all commit
     * together. A failed check rolls the whole admission back, so a refused first message leaves the
     * conversation editable and writes no run.
     *
     * <p>LEGACY conversations keep the pre-lock rule: no revision check, no state change. Their frozen
     * selection still travels with the run, exactly as before.
     *
     * <p>An empty text is legal only when the message carries at least one upload. Both facts are visible
     * here and nowhere else, which is why V30 could relax the column's own check.
     *
     * @throws RepositoryException {@code STATE_CONFLICT} for a stale selection revision or a reused key
     *     that describes another request, {@code CONVERSATION_EXECUTION_LOCKED} for a different explicit
     *     pair on a locked conversation, {@code INVALID_REQUEST} for an empty turn or a malformed id list,
     *     {@code NOT_FOUND} for an upload the actor cannot see, {@code ATTACHMENT_NOT_READY} for one that
     *     is not READY or whose draft already expired
     */
    public Reservation admit(Admission admission) {
        Objects.requireNonNull(admission.runId(), "runId");
        // A managed (or unclassified) admission cannot suspend/join a caller
        // holding workflow locks. Fixed identity must already be committed and
        // this method must own the short admission transaction. A proven old
        // legacy caller keeps the previous transaction behavior.
        if (TransactionSynchronizationManager.isActualTransactionActive() && !Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists(select 1 from wf_run_identity where run_id=? and identity_kind='LEGACY')""",
                Boolean.class,admission.runId())))
            throw new IllegalStateException("INDEPENDENT_ADMIT_REQUIRED_FOR_MANAGED_OR_UNKNOWN");
        return admitInternal(admission,null,null);
    }

    /**
     * Admits a new host-created ordinary turn with the scope issued by
     * {@link OrdinarySourceRepository#begin}. The caller owns the transaction and
     * must retry the whole transaction, including verification, after a key race.
     */
    public Reservation admitOrdinary(CurrentTransactionConnection current, OrdinarySourceRepository.Scope scope,
                                     Admission admission) {
        try {
            Objects.requireNonNull(admission, "admission");
            Objects.requireNonNull(admission.runId(), "runId");
            ordinarySources.requireAdmission(current,scope,admission);
            ordinarySources.beginOperation(scope);
            return admitInternal(admission,current,scope);
        } catch (RuntimeException failure) {
            ordinarySources.markRollbackOnly();
            throw failure;
        }
    }

    /** Only a committed, immutable managed intent can supply this new admission. */
    public Reservation admitManaged(UUID runId) {
        if(TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("MANAGED_ADMISSION_MUST_BE_INDEPENDENT");
        Admission fixed=jdbc.queryForObject("select * from wf_managed_submit_intent where run_id=?",(r,n)->
            new Admission(runId,r.getObject("project_id",UUID.class),r.getObject("conversation_id",UUID.class),
                r.getString("prompt"),tools.jackson.databind.json.JsonMapper.builder().build().readTree(r.getString("selection")),"workflow-run:"+runId,
                "agentsmaster-"+runId,null),runId);
        return admitInternal(fixed,null,null,true);
    }

    private Reservation admitInternal(Admission admission, CurrentTransactionConnection current,
                                      OrdinarySourceRepository.Scope ordinaryScope) {
        return admitInternal(admission,current,ordinaryScope,false);
    }
    private Reservation admitInternal(Admission admission, CurrentTransactionConnection current,
                                      OrdinarySourceRepository.Scope ordinaryScope,boolean managed) {
        String text = admission.text() == null ? "" : admission.text();
        List<UUID> attachmentIds = orderedAttachmentIds(admission.attachmentIds());
        try {
            return transactions.execute(status -> {
                // The project lifecycle lock is the first lock of every admission, before even the replay
                // lookup: project deletion takes the exclusive form and then locks task_run/project, so a
                // shared lock here is what keeps an admission from waiting on the project row while
                // deletion waits on this admission's conversation. The project id is read first because it
                // is immutable; the locked conversation below re-verifies it instead of trusting the
                // caller's argument.
                UUID lifecycleProject;
                if (ordinaryScope==null) {
                    lifecycleProject = conversations.projectIdOf(admission.conversationId())
                        .orElseThrow(() -> new RepositoryException(ErrorCode.INVALID_REQUEST));
                    conversations.shareProjectLifecycle(lifecycleProject);
                } else {
                    ordinarySources.requireAdmission(current,ordinaryScope,admission);
                    lifecycleProject=admission.projectId();
                    ordinarySources.lockIdempotency(admission.idempotencyKey());
                }

                var existing = ordinaryScope==null ? runs.findByIdempotencyKey(admission.idempotencyKey())
                    : java.util.Optional.<TaskRunRepository.TaskRun>empty();
                // Replay also takes the conversation lock: attach and this old
                // controller's pre-read must have one serial order.

                // Lock order here is project lifecycle (shared) -> idempotency read -> conversation ->
                // upload rows (by id) -> project (allocateAdmissionSeq) -> run row. Trash uses lifecycle
                // (shared) -> conversation -> a non-locking run read; settle/native use run -> conversation
                // and never take the lifecycle lock. Project deletion uses lifecycle (exclusive) ->
                // task_run table -> project -> conversation cascade, and therefore waits for this
                // admission before it can form the old project-row/conversation-row cycle.
                var locked = jdbc.query("""
                    select project_id, execution_state, execution_revision, model_id, thought_level, provider_id,
                        deleted_at
                    from conversation where conversation_id=? for update""",
                    (rs, index) -> new Object[] {rs.getObject("project_id", UUID.class),
                        rs.getString("execution_state"), rs.getLong("execution_revision"),
                        rs.getString("model_id"), rs.getString("thought_level"), rs.getString("provider_id"),
                        rs.getTimestamp("deleted_at")},
                    admission.conversationId());
                if (locked.isEmpty()) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
                var conversation = locked.getFirst();
                if (!conversation[0].equals(lifecycleProject)
                    || !conversation[0].equals(admission.projectId()))
                    throw new RepositoryException(ErrorCode.INVALID_REQUEST);
                // The conversation may have been moved to the recycle bin after the controller's active
                // read but before this row lock. The move takes the same row lock, so this check is the
                // one that decides: no run may be admitted under a conversation the user cannot see.
                if (conversation[6] != null) throw new RepositoryException(ErrorCode.NOT_FOUND);

                if (ordinaryScope==null) {
                    if(managed) {
                        if(!Boolean.TRUE.equals(jdbc.queryForObject("select wf_managed_admission_valid(?)",Boolean.class,admission.runId())))
                            throw new IllegalStateException("MANAGED_INTENT_NOT_ADMISSIBLE");
                    } else requireStillPlain(admission.conversationId());
                    existing=runs.findByIdempotencyKey(admission.idempotencyKey());
                    if(existing.isPresent() && runs.requiresCurrentExecutionHandle(existing.get().runId()))
                        throw new RepositoryException(ErrorCode.STATE_CONFLICT); // U is not a plain/S2 replay source.
                    if (existing.isPresent()) return replayOf(existing.get(),admission.projectId(),
                        admission.conversationId(),text,admission.frozenSelection(),attachmentIds);
                }

                UUID provenance=null;
                if (ordinaryScope!=null) {
                    ordinarySources.requireAdmission(current,ordinaryScope,admission);
                    provenance=ordinarySources.lockGuard(ordinaryScope,admission.conversationId());
                    existing=runs.findByIdempotencyKey(admission.idempotencyKey());
                    if (existing.isPresent()) {
                        // Do not reveal or replay a different scope/key winner as this source.
                        var replay=replayOf(existing.get(),admission.projectId(),admission.conversationId(),
                            text,admission.frozenSelection(),attachmentIds);
                        ordinarySources.requireReplaySource(ordinaryScope,provenance,admission.conversationId(),
                            existing.get().runId());
                        ordinarySources.requireAdmission(current,ordinaryScope,admission);
                        return replay;
                    }
                }

                if (ordinaryScope!=null) ordinarySources.requireFutureAdmissionActive(ordinaryScope,admission.conversationId());

                String state = (String) conversation[1];
                String frozenModel = userField(admission.frozenSelection(), "model");
                String frozenEffort = userField(admission.frozenSelection(), "thoughtLevel");
                if (ConversationRepository.ExecutionState.LOCKED.equals(state)) {
                    if (!Objects.equals(frozenModel, conversation[3])
                        || !Objects.equals(frozenEffort, conversation[4]))
                        throw new RepositoryException(ErrorCode.CONVERSATION_EXECUTION_LOCKED);
                } else if (ConversationRepository.ExecutionState.EDITABLE.equals(state)) {
                    long revision = (Long) conversation[2];
                    if (admission.selectionRevision() != null && admission.selectionRevision() != revision)
                        throw new RepositoryException(ErrorCode.STATE_CONFLICT);
                    String providerId = (String) conversation[5];
                    if (!Objects.equals(providerId, userField(admission.frozenSelection(), "providerId")))
                        throw new RepositoryException(ErrorCode.INVALID_REQUEST);
                    if (text.isBlank() && attachmentIds.isEmpty())
                        throw new RepositoryException(ErrorCode.INVALID_REQUEST);
                    if (!catalogs.supportsSelection(providerId, admission.projectId(), frozenModel, frozenEffort)) {
                        if (frozenModel == null || frozenModel.isBlank())
                            throw new RepositoryException(ErrorCode.INVALID_REQUEST);
                        if (catalogs.hasSelectionObservation(providerId, admission.projectId(), frozenModel))
                            throw new RepositoryException(ErrorCode.INVALID_REQUEST);
                        throw new MissingCatalogSelection(frozenModel);
                    }
                    conversations.lockExecution(admission.conversationId(), admission.runId(),
                        frozenModel, frozenEffort);
                }

                List<AttachmentUploadRepository.Upload> files = lockAttachments(admission, attachmentIds);
                // The turn must carry something a person can read. The column can only see the text, so the
                // pair is enforced here, before the first write.
                if (text.isBlank() && files.isEmpty())
                    throw new RepositoryException(ErrorCode.INVALID_REQUEST);

                long admissionSeq = projects.allocateAdmissionSeq(admission.projectId());
                if (ordinaryScope!=null) {
                    ordinarySources.requireAdmission(current,ordinaryScope,admission);
                    ordinarySources.sign(ordinaryScope,provenance,admission.conversationId(),admission.runId());
                }
                runs.insertFromJournal(admission.runId(), admission.projectId(), admission.conversationId(), admissionSeq,
                    admission.idempotencyKey(), text, admission.frozenSelection(),
                    admission.unitName());
                messages.append(UUID.randomUUID(), admission.conversationId(), admission.runId(),
                    MessageRepository.USER, text,
                    conversations.allocateMessageOrdinal(admission.conversationId()), null);
                insertAttachments(admission, files);
                // The first accepted message names the conversation (defect 2). This is the only moment that
                // knows the text and already holds the conversation row's lock (allocateMessageOrdinal
                // updated it above), so the rename cannot race a second admission. A replayed submit never
                // reaches here, and a conversation somebody already named is left alone by the statement's
                // own `title_source='PLACEHOLDER'` guard. An attachment-only turn is named after its first
                // file, so it does not keep the placeholder for its whole life.
                String derived = ConversationTitle.of(text);
                if (derived == null && !files.isEmpty())
                    derived = ConversationTitle.of(files.getFirst().fileName());
                if (derived != null) conversations.claimPlaceholderTitle(admission.conversationId(), derived);
                // Every accepted new message is the only user operation that orders the rail; a replayed
                // key is not. It happens inside this transaction and only on the non-replay branch:
                // a refused admission rolls it back, and a replayed key returns above without moving the
                // time. Touch, answer acceptance, opening and background output never call this.
                conversations.touchLastUsed(admission.conversationId());
                if (ordinaryScope!=null) ordinarySources.requireAdmission(current,ordinaryScope,admission);
                return new Reservation(admission.runId(), admission.projectId(), admission.conversationId(),
                    admissionSeq, false);
            });
        } catch (MissingCatalogSelection missing) {
            // Do not acquire the gate's JDBC connection while holding the admission connection and row
            // locks: concurrent diagnostic requests could exhaust a small connection pool.
            if (ordinaryScope!=null) {
                var refusal=new OrdinaryCatalogSelectionUnobserved(missing.model);
                if (!TransactionSynchronizationManager.isSynchronizationActive())
                    throw new IllegalStateException("ORDINARY_DIAGNOSTIC_REQUIRES_TRANSACTION_SYNCHRONIZATION");
                TransactionSynchronizationManager.registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization() {
                    @Override public void afterCompletion(int status) { refusal.transactionCompleted=true; }
                });
                throw refusal;
            }
            throw new RepositoryException(diagnoseUnsupportedSelection(false, missing.model, catalogProbeBlocked));
        } catch (DuplicateKeyException raced) {
            if (ordinaryScope!=null || managed) throw raced;
            // The unique index on the idempotency key is the authority; losing the race is a replay.
            // Never read a winner outside the locked target/guard domain.
            if (TransactionSynchronizationManager.isActualTransactionActive()) throw raced;
            return transactions.execute(status->{
                UUID project=conversations.projectIdOf(admission.conversationId())
                    .orElseThrow(()->new RepositoryException(ErrorCode.NOT_FOUND));
                conversations.shareProjectLifecycle(project);
                var targets=jdbc.query("select project_id,deleted_at from conversation where conversation_id=? for update",
                    (r,n)->new Object[]{r.getObject(1,UUID.class),r.getTimestamp(2)},admission.conversationId());
                if (targets.isEmpty() || targets.getFirst()[1]!=null) throw new RepositoryException(ErrorCode.NOT_FOUND);
                if (!project.equals(targets.getFirst()[0]) || !project.equals(admission.projectId()))
                    throw new RepositoryException(ErrorCode.INVALID_REQUEST);
                requireStillPlain(admission.conversationId());
                return runs.findByIdempotencyKey(admission.idempotencyKey())
                    .map(existing->replayOf(existing,admission.projectId(),admission.conversationId(),text,
                        admission.frozenSelection(),attachmentIds)).orElseThrow(()->raced);
            });
        }
    }

    private void requireStillPlain(UUID conversation) {
        if (Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from wf_conversation_guard where conversation_id=?) or exists(select 1 from wf_managed_conversation where conversation_id=?)",
                Boolean.class,conversation,conversation))) {
            ordinarySources.markRollbackOnly();
            throw new StalePlainAdmission();
        }
    }

    /**
     * Locks the message's uploads and returns them in the order the user sent them.
     *
     * <p>An upload of another actor — or of another conversation — is reported absent, never "not ready":
     * that is the answer the metadata route gives, and it is what keeps an id from being probed across
     * conversations. A READY draft past its deadline is refused because the sweep may already have claimed
     * its file; an already-bound upload is legal and is the design's reuse rule (§5.5).
     */
    private List<AttachmentUploadRepository.Upload> lockAttachments(Admission admission, List<UUID> ids) {
        if (ids.isEmpty()) return List.of();
        var byId = new java.util.HashMap<UUID, AttachmentUploadRepository.Upload>();
        for (var upload : uploads.lockByIds(ids)) byId.put(upload.uploadId(), upload);
        Instant now = Instant.now();
        var ordered = new ArrayList<AttachmentUploadRepository.Upload>(ids.size());
        for (UUID id : ids) {
            var upload = byId.get(id);
            if (upload == null
                || !Objects.equals(upload.actorId(), admission.actorId())
                || !upload.conversationId().equals(admission.conversationId()))
                throw new RepositoryException(ErrorCode.NOT_FOUND);
            if (!AttachmentUploadRepository.READY.equals(upload.status())
                || (upload.boundRunId() == null && upload.expiresAt() != null
                    && !upload.expiresAt().isAfter(now)))
                throw new RepositoryException(ErrorCode.ATTACHMENT_NOT_READY);
            ordered.add(upload);
        }
        // The per-file limit is checked while uploading, so this is the only place that can see what the
        // files add up to. Both totals are the ones the policy endpoint advertises: a console that shows
        // "32 MiB per message" must not be able to submit 80.
        AttachmentBudget.check(ordered);
        return ordered;
    }

    /**
     * One {@code attachment} row per upload in user order, then the first binding. The row copies the file
     * facts from the upload so a later upload delete or sweep can never change what this turn sent; the
     * upload itself stays READY and keeps the first run that bound it.
     */
    private void insertAttachments(Admission admission, List<AttachmentUploadRepository.Upload> files) {
        if (files.isEmpty()) return;
        var rows = new ArrayList<AttachmentRepository.Attachment>(files.size());
        for (int ordinal = 0; ordinal < files.size(); ordinal++) {
            var file = files.get(ordinal);
            rows.add(new AttachmentRepository.Attachment(UUID.randomUUID(), admission.runId(), ordinal,
                file.uploadId(), file.storageKey(), file.fileName(), file.mime(), file.sizeBytes(),
                file.kind(), file.sha256()));
        }
        attachments.insertAll(admission.runId(), rows);
        for (var file : files) uploads.bindToRun(file.uploadId(), admission.runId());
    }

    /** The request's ordered ids, or empty for none; null, duplicates and more than eight are refused. */
    private static List<UUID> orderedAttachmentIds(List<UUID> requested) {
        if (requested == null) return List.of();
        if (requested.size() > MAX_ATTACHMENTS) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        var ids = new ArrayList<UUID>(requested.size());
        for (UUID id : requested) {
            if (id == null || ids.contains(id)) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
            ids.add(id);
        }
        return List.copyOf(ids);
    }

    /**
     * Confirms that this run may begin sending: it must already have been claimed and must not have a
     * stop request. A {@code QUEUED} row is deliberately not promoted here -- admission is one durable
     * decision in the queue, and a second path turning queued into running would bypass capacity.
     */
    public boolean beginSend(UUID runId) {
        return runs.claimedForSend(runId);
    }

    /**
     * Saves the native session this run opened, in both places a resume reads (design §4.1): the
     * conversation, which the next turn of the same chat uses, and this run's own reference, which records
     * what this turn actually ran against. One transaction, so the two can never disagree.
     *
     * <p>The native id keeps its JSON string shape; nothing here interprets it. A blank value, a run that
     * already ended, an archived conversation, or a frozen provider that disagrees with the conversation's
     * provider is refused instead of written: guessing which of the two is authoritative would resume the
     * wrong session.
     *
     * @return true only when both rows were written by this transaction
     */
    public boolean recordNativeSession(UUID runId, String nativeSessionId) {
        RequestLimits.id(runId);
        if(Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from wf_managed_submit_intent where run_id=?)",Boolean.class,runId)))return false;
        if (nativeSessionId == null || nativeSessionId.isBlank() || nativeSessionId.length() > 400) return false;
        String reference = JsonNodeFactory.instance.textNode(nativeSessionId).toString();
        return Boolean.TRUE.equals(transactions.execute(status -> {
            // Lock order is task_run, then conversation, and it is the order every other writer of these
            // two rows already uses: settle() locks the run row first and only reaches the conversation
            // through the reply projection in the same transaction. A terminal that interleaves here
            // therefore either commits before this transaction takes the lock -- and is then refused by
            // the guards below -- or waits for it. There is no window between "read the guard" and "write
            // the two references", which is what used to leave the conversation pointing at a session
            // whose run had already ended.
            var lockedRun = jdbc.query("""
                select state, frozen_selection->>'providerId' as run_provider, conversation_id
                from task_run where run_id=? and not wf_uq_requires_handle(task_run.run_id) for update""",
                (rs, index) -> new Object[] {rs.getString("state"), rs.getString("run_provider"),
                    rs.getObject("conversation_id", UUID.class)},
                runId);
            if (lockedRun.isEmpty()) return false;
            var run = lockedRun.getFirst();
            if (TaskRunRepository.ENDED.equals(run[0]) || run[1] == null) return false;
            UUID conversationId = (UUID) run[2];

            var lockedConversation = jdbc.query(
                "select provider_id, archived from conversation where conversation_id=? for update",
                (rs, index) -> new Object[] {rs.getString("provider_id"), rs.getBoolean("archived")},
                conversationId);
            if (lockedConversation.isEmpty()) return false;
            var conversation = lockedConversation.getFirst();
            if (!run[1].equals(conversation[0])) return false;
            if (Boolean.TRUE.equals(conversation[1])) return false;

            int conversationRows = jdbc.update(
                "update conversation set native_session_ref=cast(? as jsonb),updated_at=now() "
                    + "where conversation_id=? and archived=false", reference, conversationId);
            int runRows = jdbc.update("update task_run set native_session_ref=cast(? as jsonb) "
                + "where run_id=? and state<>'ENDED'", reference, runId);
            if (conversationRows != 1 || runRows != 1)
                // Unreachable while both rows are locked and the guards above hold; failing loudly keeps a
                // half reference from being committed if that ever stops being true.
                throw new IllegalStateException("native session reference guarded rows changed under lock");
            return true;
        }));
    }

    /**
     * Records what a provider's own protocol said it can run.
     *
     * <p>It is a side observation of the run that produced it — a session receipt for ACP, a model list for
     * Codex — so a failure here must never fail the run. The dispatcher calls this after the session opened
     * and ignores the outcome; the console simply keeps showing what it saw last.
     *
     * @return true when a non-empty catalog was stored
     */
    public boolean recordProviderCatalog(String providerId, String cliVersion, String source,
                                         tools.jackson.databind.JsonNode body) {
        return recordProviderCatalog(providerId, "", cliVersion, source, body);
    }

    /**
     * Records a catalog in the CLI context it was observed in.
     *
     * <p>{@code contextKey} is {@code projectId} for the project's default receipt and
     * {@code projectId|modelId} for a model-switch observation. Two projects can run different accounts or
     * CLI configurations, so a provider-wide row would let one project's default overwrite another's.
     */
    public boolean recordProviderCatalog(String providerId, String contextKey, String cliVersion,
                                         String source, tools.jackson.databind.JsonNode body) {
        if (providerId == null || providerId.isBlank() || body == null) return false;
        try {
            catalogs.upsert(providerId, contextKey == null ? "" : contextKey, cliVersion, source, body);
            return true;
        } catch (RuntimeException ignored) {
            // Observation only: the run itself already succeeded, and a catalog is not worth failing it for.
            return false;
        }
    }

    /**
     * Records what the native side actually answered for this run.
     *
     * <p>It sits beside the requested frozen selection, never replaces it: the frozen document is the user's
     * choice, this is the provider's receipt. A run that ended keeps the evidence it wrote; a late write
     * changes nothing.
     *
     * @return true when the row was written
     */
    public boolean recordAppliedSelection(UUID runId, JsonNode applied) {
        RequestLimits.id(runId);
        if (applied == null || applied.isNull()) return false;
        try {
            return jdbc.update("update task_run set applied_selection=cast(? as jsonb) "
                + "where run_id=? and state<>'ENDED'", Jsonb.text(applied), runId) == 1;
        } catch (RuntimeException ignored) {
            // Evidence only: the receipt already decided the turn, and this write cannot improve it.
            return false;
        }
    }

    /**
     * Records what the native side actually answered. This is evidence, never a transition: a late
     * acknowledgement after the run ended changes nothing.
     */
    public boolean recordAck(UUID runId, JsonNode deliveryEvidence) {
        return runs.recordDeliveryEvidence(runId, deliveryEvidence);
    }

    /** Keeps the already stored integrity facts; the four-argument form is the atomic one. */
    public OptionalLong settle(UUID runId, RunEndReason reason, String nativeOutcome) {
        return settle(runId, reason, nativeOutcome, null);
    }

    /**
     * Writes the whole ending — terminal row, output integrity, terminal revision, reply projection and
     * decision expiry — in one transaction.
     *
     * <p>The reply is projected into the conversation timeline in the same transaction (Q8 / D-2): the
     * events of a settled run are final, so this is the one moment at which "the agent said this" can be
     * written once and never corrected afterwards. A turn that produced no text writes no message. A
     * failed statement rolls every one of these facts back together; a losing terminal changes none.
     *
     * @param output the three integrity facts, or null to keep the ones already stored
     * @return the revision of the terminal row, or empty when the run was already settled
     */
    public OptionalLong settle(UUID runId, RunEndReason reason, String nativeOutcome,
                               TaskRunRepository.OutputIntegrity output) {
        return transactions.execute(status -> {
            OptionalLong revision = runs.settle(runId, reason, nativeOutcome, output);
            if (revision.isPresent()) {
                // A run that ended has no questions left to answer. Expiring them in the same transaction is
                // what makes "an answer for a finished run never reaches the next process" true: there is no
                // window in which the row is terminal while a question is still deliverable (design §9.5).
                decisions.expireOpen(runId);
                projectAgentReply(runId, revision.getAsLong());
            }
            return revision;
        });
    }

    /**
     * The turn's reply as one {@code role=agent} message, anchored to the terminal revision.
     *
     * <p>The anchor is what makes the projection idempotent: {@code message_run_revision} is unique, so a
     * second projection of one run cannot append a second copy of the same reply. A message id derived
     * from the run keeps a retried settle from even attempting a second row.
     */
    private void projectAgentReply(UUID runId, long terminalRevision) {
        String reply = events.concatenatedText(runId);
        if (reply.isEmpty()) return;
        var run = runs.find(runId).orElse(null);
        if (run == null) return;
        messages.append(
            UUID.nameUUIDFromBytes(("agent:" + runId).getBytes(StandardCharsets.UTF_8)),
            run.conversationId(), runId, MessageRepository.AGENT, reply,
            conversations.allocateMessageOrdinal(run.conversationId()), terminalRevision);
    }

    /**
     * Writes a batch of events under consecutive revisions in one transaction.
     *
     * @return how many events were actually written; 0 when the run already ended or when every event id
     *         was already stored (a replay)
     */
    public int append(UUID runId, List<EventDraft> drafts) {
        if (drafts == null || drafts.isEmpty()) return 0;
        return transactions.execute(status -> {
            var known = events.existing(drafts.stream().map(EventDraft::eventId).toList());
            var fresh = drafts.stream().filter(draft -> !known.contains(draft.eventId())).toList();
            if (fresh.isEmpty()) return 0;

            OptionalLong highest = runs.reserveRevisions(runId, fresh.size());
            if (highest.isEmpty()) return 0;
            long first = highest.getAsLong() - fresh.size() + 1;

            var rows = new ArrayList<RunEventRepository.StoredEvent>(fresh.size());
            for (int index = 0; index < fresh.size(); index++) {
                var draft = fresh.get(index);
                rows.add(new RunEventRepository.StoredEvent(draft.eventId(), runId, first + index,
                    draft.type(), draft.occurredAt(), draft.payload()));
            }
            events.appendAll(rows);
            return rows.size();
        });
    }

    /** The highest committed revision, or 0 when nothing was committed for this run. */
    public long committedRevision(UUID runId) {
        return events.lastRevision(runId);
    }

    /**
     * A known idempotency key is only a replay of the <em>same</em> request.
     *
     * <p>The key names one submitted message, so a second request carrying it must describe the same
     * conversation, text, execution choices and files the user made. Comparing the request the client sent
     * — not a fingerprint recomputed from today's project defaults or the conversation's current native
     * session — is what keeps a legitimately retried submit a replay after a default changed, while a
     * different message cannot be bound to the old key. A mismatch is a conflict, not a new run: writing it
     * would either duplicate the old message or silently change what the user asked for, and returning the
     * original for a different file set would answer a request that was never made.
     */
    private Reservation replayOf(TaskRunRepository.TaskRun run, UUID projectId, UUID conversationId,
                                 String text, JsonNode frozenSelection, List<UUID> attachmentIds) {
        if (!run.projectId().equals(projectId)
            || !run.conversationId().equals(conversationId)
            || !Objects.equals(run.userText(), text)
            || !sameUserExecution(run.frozenSelection(), frozenSelection)
            || !storedAttachmentIds(run.runId()).equals(attachmentIds))
            throw new RepositoryException(ErrorCode.STATE_CONFLICT);
        return new Reservation(run.runId(), run.projectId(), run.conversationId(), run.admissionSeq(), true);
    }

    /** The upload ids of one stored message, in send order; a legacy reference has none to compare. */
    private List<UUID> storedAttachmentIds(UUID runId) {
        return attachments.listByRun(runId).stream()
            .map(AttachmentRepository.Attachment::uploadId)
            .filter(Objects::nonNull)
            .toList();
    }

    /**
     * The two fields the user chose: the requested model and the approval mode. The provider comes from
     * the conversation, and the native policy pair is derived from these two, so re-deriving them would
     * only restate the same decision — and would compare a value the request never carried.
     */
    private static boolean sameUserExecution(JsonNode stored, JsonNode requested) {
        return Objects.equals(userField(stored, "model"), userField(requested, "model"))
            && Objects.equals(userField(stored, "approvalMode"), userField(requested, "approvalMode"))
            // The thinking effort is a user choice too: without it here, re-sending one message with a
            // different effort would be answered as a replay of the first run instead of a new one.
            && Objects.equals(userField(stored, "thoughtLevel"), userField(requested, "thoughtLevel"));
    }

    /** Absent and JSON null both mean "the CLI's own default"; they are the same choice. */
    private static String userField(JsonNode node, String field) {
        if (node == null) return null;
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) return null;
        return value.isString() ? value.asString() : value.toString();
    }

    /** Kept package-visible for diagnostics in tests: the queue view of the same table. */
    Optional<TaskRunRepository.TaskRun> run(UUID runId) {
        return runs.find(runId);
    }
}
