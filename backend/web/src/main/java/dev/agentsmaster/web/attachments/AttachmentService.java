package dev.agentsmaster.web.attachments;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.persistence.AttachmentUploadRepository;
import dev.agentsmaster.persistence.AttachmentUploadRepository.Upload;
import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.RepositoryException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Semaphore;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

/**
 * Draft attachment storage (production issue 3): one request carries one file, the server decides the
 * path, and the client only ever sees an opaque id.
 *
 * <p>The order of the checks is the point. The conversation must exist, the display name must be one
 * path segment, and the declared size must be inside the per-file limit before a byte is written. A
 * retried {@code Idempotency-Key} answers with the row it created instead of a second object, and the
 * same key with different bytes is a conflict rather than a silent overwrite. Quotas and the two upload
 * semaphores bound what one actor — or one process — can make the disk do.
 *
 * <p>A READY row commits only after its bytes are published and readable. UPLOADING reserves quota
 * inside that same short transaction. A failed transaction removes its published file; an unlink
 * failure is recorded as DELETING so the bytes stay discoverable and charged until cleanup succeeds.
 */
public final class AttachmentService {

    private final AttachmentUploadRepository uploads;
    private final ConversationRepository conversations;
    private final AttachmentStorage storage;
    private final TransactionTemplate transactions;
    private final Clock clock;

    /** In-flight uploads: four in the process, two per actor. A refusal is immediate, not a wait. */
    private final Semaphore globalSlots = new Semaphore(4);
    private final ConcurrentMap<String, Semaphore> actorSlots = new ConcurrentHashMap<>();

    /** Unbound drafts one actor may hold, and the bytes those drafts may occupy (issue 3's quota). */
    private static final int MAX_DRAFTS_PER_ACTOR = 100;
    private static final long MAX_DRAFT_BYTES_PER_ACTOR = 200L * 1024 * 1024;
    private static final long MAX_DRAFT_BYTES_GLOBAL = 1024L * 1024 * 1024;

    /** One sweep pass, small enough to finish while the next scheduled pass is still far away. */
    private static final int SWEEP_BATCH = 50;

    /**
     * How long a row may sit in DELETING before the sweep adopts it. A live delete is a claim commit, an
     * unlink and a tombstone — milliseconds; ten minutes means its process is gone.
     */
    private static final long STALE_DELETION_SECONDS = 600;

    private static final System.Logger LOG = System.getLogger(AttachmentService.class.getName());

    public AttachmentService(AttachmentUploadRepository uploads, ConversationRepository conversations,
                             AttachmentStorage storage, TransactionTemplate transactions, Clock clock) {
        this.uploads = uploads;
        this.conversations = conversations;
        this.storage = storage;
        this.transactions = transactions;
        this.clock = clock;
    }

    /** An upload and whether it is the object the request created now or the one an earlier key made. */
    public record Stored(Upload upload, boolean replay) {}

    /** One readable attachment: the row (ownership already checked) and the file it names. */
    public record Content(Upload upload, Path file) {}

    /**
     * Stores one draft.
     *
     * <p>The bytes are staged and hashed before a replayed key is answered, because content — not the
     * name and length — is what the key identifies: the same key with the same bytes is a 200, the same
     * key with different bytes is a conflict even when both files have the same size.
     *
     * @param idempotencyKey the request's own key; the same key with the same bytes replays
     * @throws RepositoryException {@code NOT_FOUND} no such conversation, {@code INVALID_REQUEST} name or
     *                             empty file, {@code PAYLOAD_TOO_LARGE} over the per-file limit,
     *                             {@code IDEMPOTENCY_CONFLICT} key reused for different bytes,
     *                             {@code ATTACHMENT_LIMIT_EXCEEDED} over a quota, {@code RATE_LIMITED}
     *                             when this actor already has two uploads in flight,
     *                             {@code MEDIA_TYPE_UNSUPPORTED} unknown type, {@code RUNTIME_UNAVAILABLE}
     *                             no configured root or unwritable storage
     */
    public Stored upload(UUID actorId, UUID conversationId, String idempotencyKey, MultipartFile file) {
        storage.root();
        if (file == null) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        if (conversations.find(conversationId).isEmpty())
            throw new RepositoryException(ErrorCode.NOT_FOUND);

        String fileName = AttachmentStorage.fileName(file.getOriginalFilename());
        long declaredSize = file.getSize();
        if (declaredSize <= 0) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        if (declaredSize > AttachmentPolicy.FILE_BYTES)
            throw new RepositoryException(ErrorCode.PAYLOAD_TOO_LARGE);

        var known = uploads.findByKey(conversationId, idempotencyKey);
        // A tombstone conflicts whatever the bytes: a deleted key is never resurrected.
        if (known.isPresent() && !AttachmentUploadRepository.READY.equals(known.get().status()))
            throw new RepositoryException(ErrorCode.IDEMPOTENCY_CONFLICT);
        String actor = actorId.toString();
        acquire(actor);
        try {
            UUID uploadId = UUID.randomUUID();
            AttachmentStorage.Staged staged;
            try (InputStream content = file.getInputStream()) {
                staged = storage.stage(uploadId, content, AttachmentPolicy.FILE_BYTES);
            } catch (IOException unreadable) {
                // Staging may have returned and only the close of the request stream failed; the
                // partial file must not outlive the refused request.
                storage.discard(storage.stagingFile(uploadId));
                throw new RepositoryException(ErrorCode.INVALID_REQUEST);
            }
            if (staged.sizeBytes() == 0) {
                storage.discard(staged.file());
                throw new RepositoryException(ErrorCode.INVALID_REQUEST);
            }

            try {
                if (known.isPresent()) {
                    return transactions.execute(status -> {
                        requireActive(conversationId);
                        uploads.lockDraftQuota();
                        return replay(uploads.findByKey(conversationId, idempotencyKey)
                            .orElseThrow(() -> new RepositoryException(ErrorCode.STATE_CONFLICT)), fileName, staged);
                    });
                }
                var kind = AttachmentPolicy.standard().classify(fileName, staged.head(),
                    storage.isUtf8Text(staged.file()));
                if (kind == null) throw new RepositoryException(ErrorCode.MEDIA_TYPE_UNSUPPORTED);

                Path stored = storage.destination(conversationId, uploadId, fileName);
                Instant now = clock.instant();
                var upload = new Upload(uploadId, conversationId, actor, fileName, kind.mime(), kind.kind(),
                    staged.sizeBytes(), staged.sha256(), stored.toString(),
                    AttachmentUploadRepository.READY, idempotencyKey, null, now,
                    now.plusSeconds(AttachmentPolicy.DRAFT_TTL_SECONDS));
                var published = new java.util.concurrent.atomic.AtomicBoolean();
                try {
                    return transactions.execute(status -> {
                        // No upload or text decoding occurs under this lock: only recheck/reserve,
                        // one same-root rename and READY. Every quota increase uses this DB lock.
                        requireActive(conversationId);
                        uploads.lockDraftQuota();
                        var current = uploads.findByKey(conversationId, idempotencyKey);
                        if (current.isPresent()) return replay(current.get(), fileName, staged);
                        checkQuota(actorId, staged.sizeBytes());
                        uploads.reserve(upload);
                        storage.publish(conversationId, uploadId, fileName);
                        published.set(true);
                        uploads.markReady(uploadId);
                        return new Stored(upload, false);
                    });
                } catch (RuntimeException failed) {
                    if (published.get() && !storage.delete(stored.toString())) trackFailedCleanup(upload, failed);
                    throw failed;
                }
            } finally {
                storage.discard(staged.file());
            }
        } finally {
            release(actor);
        }
    }

    /**
     * The metadata of one draft. Ownership and status are checked here so the controller cannot forget
     * either: another conversation, another actor, an absent row and a deleted row are the same 404.
     */
    public Upload read(UUID actorId, UUID conversationId, UUID attachmentId) {
        storage.root();
        // A trashed conversation's files are kept, but they are not content until the conversation is
        // restored: metadata and bytes answer the same 404 as every other content route.
        if (conversations.find(conversationId).isEmpty()) throw new RepositoryException(ErrorCode.NOT_FOUND);
        var upload = owned(actorId, conversationId, attachmentId);
        if (!AttachmentUploadRepository.READY.equals(upload.status()))
            throw new RepositoryException(ErrorCode.NOT_FOUND);
        return upload;
    }

    /** The bytes of one draft, only after the file is proven readable; a missing file is a 404, never empty. */
    public Content openContent(UUID actorId, UUID conversationId, UUID attachmentId) {
        var upload = read(actorId, conversationId, attachmentId);
        return new Content(upload, storage.readable(upload.storageKey()));
    }

    /**
     * Drops one unbound draft. A bound attachment is history and answers {@code STATE_CONFLICT}; a row
     * that is already DELETED answers nothing (the controller's 204), so a retry after a lost response is
     * not an error.
     */
    public void delete(UUID actorId, UUID conversationId, UUID attachmentId) {
        storage.root();
        if (conversations.find(conversationId).isEmpty()) throw new RepositoryException(ErrorCode.NOT_FOUND);
        var upload = owned(actorId, conversationId, attachmentId);
        if (AttachmentUploadRepository.DELETED.equals(upload.status())) return;
        if (upload.boundRunId() != null) throw new RepositoryException(ErrorCode.STATE_CONFLICT);

        int claimed = transactions.execute(status -> {
            // The conversation share lock and the deleted predicate in the claim serialize this with a move
            // to the recycle bin. A refusal changes no row and deletes no file; the caller's own staging is
            // the only thing the request cleans up.
            if (!conversations.lockActiveForShare(conversationId)) return 0;
            return uploads.claimForDeletion(attachmentId);
        });
        if (claimed == 0) {
            // A move that won the race is the same absent conversation every other content route reports.
            if (conversations.find(conversationId).isEmpty())
                throw new RepositoryException(ErrorCode.NOT_FOUND);
            var current = uploads.find(attachmentId).orElseThrow(() -> new RepositoryException(ErrorCode.NOT_FOUND));
            if (AttachmentUploadRepository.DELETED.equals(current.status())
                || AttachmentUploadRepository.DELETING.equals(current.status()))
                return;
            throw new RepositoryException(ErrorCode.STATE_CONFLICT);
        }
        finishDeletion(upload);
    }

    /**
     * The hourly draft sweep. It first finishes deletions that died between the claim and the tombstone
     * (a row left DELETING is invisible to every other path and keeps its quota), then collects
     * expired, still-unbound drafts one row at a time so a concurrent delete or an admission binding
     * the row always wins over the collector. Bound rows are never selected.
     */
    @Scheduled(fixedDelayString = "PT1H")
    public void gcExpired() {
        if (!storage.configured()) return;
        recoverStaleDeletions();
        List<Upload> expired;
        try {
            expired = uploads.expiredDrafts(clock.instant(), SWEEP_BATCH);
        } catch (RuntimeException unreadable) {
            LOG.log(System.Logger.Level.WARNING, "Attachment draft sweep skipped: "
                + unreadable.getClass().getSimpleName());
            return;
        }
        for (Upload draft : expired) {
            try {
                // Same order as a draft write and the attachment DELETE: conversation, then upload row.
                // A conversation moved to the recycle bin after the candidate read is skipped here; its
                // READY row and file stay for a restore.
                int claimed = transactions.execute(status ->
                    conversations.lockActiveForShare(draft.conversationId())
                        ? uploads.claimForDeletion(draft.uploadId()) : 0);
                if (claimed == 0) continue;
                finishDeletion(draft);
            } catch (RuntimeException oneRow) {
                LOG.log(System.Logger.Level.WARNING, "Attachment " + draft.uploadId()
                    + " could not be swept: " + oneRow.getClass().getSimpleName());
            }
        }
    }

    /**
     * Adopts DELETING rows whose process is gone. The claim commits before the unlink, so a crash in
     * that window leaves a row no other path revisits: the draft sweep only looks for READY. Age is the
     * only signal, and this method finishes the job — remove the file if it is still there, then write
     * the tombstone.
     */
    private void recoverStaleDeletions() {
        List<Upload> stale;
        try {
            stale = uploads.staleDeleting(clock.instant().minusSeconds(STALE_DELETION_SECONDS), SWEEP_BATCH);
        } catch (RuntimeException unreadable) {
            LOG.log(System.Logger.Level.WARNING, "Stale attachment deletion recovery skipped: "
                + unreadable.getClass().getSimpleName());
            return;
        }
        for (Upload row : stale) {
            try {
                finishDeletion(row);
            } catch (RuntimeException oneRow) {
                LOG.log(System.Logger.Level.WARNING, "Attachment " + row.uploadId()
                    + " could not be recovered from DELETING: " + oneRow.getClass().getSimpleName());
            }
        }
    }

    private Upload owned(UUID actorId, UUID conversationId, UUID attachmentId) {
        var upload = uploads.find(attachmentId).orElseThrow(() -> new RepositoryException(ErrorCode.NOT_FOUND));
        if (!upload.conversationId().equals(conversationId) || !upload.actorId().equals(actorId.toString()))
            throw new RepositoryException(ErrorCode.NOT_FOUND);
        return upload;
    }

    /**
     * Rechecks the conversation inside a draft write transaction.
     *
     * <p>The earlier read is only a fast refusal. A move to the recycle bin and this write both need the
     * conversation row, so the share lock decides the race: a draft that starts first commits before the
     * move, and one that starts after the committed move is refused with the same 404.
     */
    private void requireActive(UUID conversationId) {
        if (!conversations.lockActiveForShare(conversationId))
            throw new RepositoryException(ErrorCode.NOT_FOUND);
    }

    private void finishDeletion(Upload upload) {
        if (storage.delete(upload.storageKey())) {
            transactions.executeWithoutResult(status -> uploads.markDeleted(upload.uploadId()));
        } else {
            LOG.log(System.Logger.Level.WARNING, "Attachment " + upload.uploadId()
                + " remains DELETING because its file could not be removed; cleanup will retry");
        }
    }

    private void trackFailedCleanup(Upload upload, RuntimeException original) {
        // The reservation rolled back; retain the physical bytes without consuming the failed key.
        var cleanup = new Upload(upload.uploadId(), upload.conversationId(), upload.actorId(),
            upload.fileName(), upload.mime(), upload.kind(), upload.sizeBytes(), upload.sha256(),
            upload.storageKey(), AttachmentUploadRepository.DELETING, "cleanup-" + upload.uploadId(),
            null, upload.createdAt(), upload.expiresAt());
        try {
            transactions.executeWithoutResult(status -> {
                uploads.lockDraftQuota();
                uploads.trackCleanup(cleanup);
            });
        } catch (RuntimeException unavailable) {
            original.addSuppressed(unavailable);
            LOG.log(System.Logger.Level.WARNING, "Attachment " + upload.uploadId()
                + " could not be recorded for cleanup: " + unavailable.getClass().getSimpleName());
        }
    }

    /**
     * The answer to a retried key. The digest is the identity: a name and a length match while the bytes
     * differ would answer 200 for a file the server never stored. A replay stores nothing, so the staged
     * copy is always discarded.
     */
    private Stored replay(Upload known, String fileName, AttachmentStorage.Staged staged) {
        storage.discard(staged.file());
        if (!AttachmentUploadRepository.READY.equals(known.status())
            || !known.fileName().equals(fileName)
            || known.sizeBytes() != staged.sizeBytes()
            || !known.sha256().equals(staged.sha256()))
            throw new RepositoryException(ErrorCode.IDEMPOTENCY_CONFLICT);
        return new Stored(known, true);
    }

    private void checkQuota(UUID actorId, long incoming) {
        String actor = actorId.toString();
        if (uploads.unboundCountForActor(actor) >= MAX_DRAFTS_PER_ACTOR
            || uploads.unboundBytesForActor(actor) + incoming > MAX_DRAFT_BYTES_PER_ACTOR
            || uploads.unboundBytesGlobal() + incoming > MAX_DRAFT_BYTES_GLOBAL)
            throw new RepositoryException(ErrorCode.ATTACHMENT_LIMIT_EXCEEDED);
    }

    private void acquire(String actor) {
        if (!globalSlots.tryAcquire()) throw new RepositoryException(ErrorCode.RATE_LIMITED);
        var slots = actorSlots.computeIfAbsent(actor, ignored -> new Semaphore(2));
        if (!slots.tryAcquire()) {
            globalSlots.release();
            throw new RepositoryException(ErrorCode.RATE_LIMITED);
        }
    }

    private void release(String actor) {
        var slots = actorSlots.get(actor);
        if (slots != null) slots.release();
        globalSlots.release();
    }
}
