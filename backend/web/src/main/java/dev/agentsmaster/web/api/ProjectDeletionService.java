package dev.agentsmaster.web.api;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.persistence.AttachmentUploadRepository;
import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.RepositoryException;
import dev.agentsmaster.persistence.TaskRunRepository;
import dev.agentsmaster.web.attachments.AttachmentStorage;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Removes a project from the console, and only from the console (defect 5b).
 *
 * <p>It lives here rather than on {@code ProjectRepository} because that class documents that it does one
 * table and no cross-table transaction. Deleting a project touches the project's rows and its uploaded
 * files in one order, and the order is the whole safety argument:
 *
 * <ol>
 *   <li><b>Any run that has not ended blocks the delete</b> — including a queued one. {@code
 *       hasOccupyingRun} deliberately cannot see a queued run, but deleting the project would leave it
 *       pointing at a project that no longer exists.</li>
 *   <li><b>The claim lock is taken</b> before the second check, so a run cannot be claimed between "there
 *       is nothing active" and "the rows are gone". The check is repeated after the lock for the same
 *       reason.</li>
 *   <li><b>{@code import_operation} is unbound first</b>: its {@code conversation_id} has no cascade and
 *       would otherwise refuse the conversation delete, and its {@code project_id} has no foreign key at
 *       all, so an un-deleted row would be an orphan pointing at a dead project.</li>
 *   <li>{@code task_run} is deleted explicitly (its project foreign key has no cascade), then the project
 *       row cascades conversations and their messages.</li>
 *   <li><b>The uploaded files are read before the rows that name them are deleted, and unlinked after the
 *       transaction commits.</b> A sent or unsent file follows the history it belongs to (design §5.5);
 *       once the conversation is gone, its {@code attachment_upload} rows go with it through the foreign
 *       key, so a file left behind could never be found again. The unlink is deliberately after the
 *       commit: before it, a delete that is later refused (an admission racing this method) would have
 *       destroyed the bytes of a conversation that still exists. A crash in the committed-but-not-yet-
 *       unlinked window leaves an orphan file, never a row without its bytes.</li>
 * </ol>
 *
 * <p>The directory on disk is never touched. There is no parameter for it: a wrong project name in a
 * console form must not be able to delete somebody's work. The release's attachment root is a different
 * directory from the project root by design (see the operations runbook), so the two cannot be confused.
 */
@Component
public final class ProjectDeletionService {

    private static final System.Logger LOG = System.getLogger(ProjectDeletionService.class.getName());
    private static final AtomicLong NEXT_DELETE_MARKER = new AtomicLong(java.util.concurrent.ThreadLocalRandom.current().nextLong());

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final TaskRunRepository runs;
    private final ConversationRepository conversations;
    private final AttachmentUploadRepository uploads;
    private final AttachmentStorage storage;

    public ProjectDeletionService(JdbcTemplate jdbc, TransactionTemplate transactions, AttachmentStorage storage) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.transactions = Objects.requireNonNull(transactions, "transactions");
        this.storage = Objects.requireNonNull(storage, "storage");
        this.runs = new TaskRunRepository(jdbc);
        this.conversations = new ConversationRepository(jdbc);
        this.uploads = new AttachmentUploadRepository(jdbc);
    }

    /** @throws RepositoryException NOT_FOUND for an unknown project, STATE_CONFLICT while a run is open */
    public void delete(UUID projectId) {
        transactions.executeWithoutResult(status -> {
            // The same lifecycle lock a conversation move takes before it reads task_run: project deletion
            // holds the task_run table before it cascades into conversation, and the two orders would
            // otherwise deadlock. Admissions take the shared form of this lock before locking a conversation,
            // so an in-flight admission finishes before this exclusive lock is granted. This is first, before
            // any table lock, in every path that can add a run.
            conversations.lockProjectLifecycle(projectId);
            requireNoOpenRun(projectId);
            // Same lock the queue takes before it claims: after this statement no claim can commit until
            // this transaction does, so the second check is the one that decides.
            runs.lockTableForClaim();
            requireNoOpenRun(projectId);
            // Until BE108 implements audited managed cleanup, never delete around a workflow,
            // reservation, fixed-run association or claimed resource. Plain reads only: this
            // path holds task_run and must not acquire workflow/task/attempt row locks.
            jdbc.query("select wf_delete_prepared_workflows(?)",(org.springframework.jdbc.core.ResultSetExtractor<Void>)rs->null,projectId);
            requireNoManagedFacts(projectId);
            dev.agentsmaster.persistence.uqueued.CurrentExecutionRepository.deleteForProjectInCurrentTransaction(jdbc,projectId);
            dev.agentsmaster.persistence.workflow.qualification.ProfileQualificationRepository
                .deleteForProjectInCurrentTransaction(jdbc,projectId);

            // While the rows are still there: the project delete below removes them through the
            // conversation foreign key, and their paths would be lost with them.
            List<String> storageKeys = uploads.storageKeysOfProject(projectId);
            // V46 makes the operation's scope immutable and its revision monotonic, so the previous
            // "unbind the conversation first" UPDATE is illegal. These are exactly the rows this cleanup
            // is about to orphan (this project, or a conversation it is deleting), so they are deleted
            // here -- before the conversation FK can block -- and their registration delegations go with
            // them through the operation FK cascade. No other operation is touched and no REGISTERED row
            // is updated in place.
            jdbc.update("""
                delete from import_operation
                where project_id=?
                   or conversation_id in (select conversation_id from conversation where project_id=?)""",
                projectId, projectId);
            // Under the lifecycle and claim locks, remove the RESTRICT children first.
            // Deferred source/task checks see the final state at this transaction's commit.
            jdbc.query("select wf_delete_project_ordinary_sources(?)",
                (org.springframework.jdbc.core.ResultSetExtractor<Void>) rs -> null,projectId);
            jdbc.update("delete from task_run where project_id=?", projectId);
            if (jdbc.update("delete from project where project_id=?", projectId) != 1)
                throw new RepositoryException(ErrorCode.NOT_FOUND);
            // REQUIRED may have joined a caller's physical transaction. Do not
            // unlink until that actual transaction has successfully committed.
            List<String> committedFiles=List.copyOf(storageKeys);
            if (!TransactionSynchronizationManager.isActualTransactionActive()
                    || !TransactionSynchronizationManager.isSynchronizationActive())
                throw new IllegalStateException("PROJECT_DELETE_REQUIRES_TRANSACTION_SYNCHRONIZATION");
            // A JDBC savepoint can roll back the deletion without ending the physical
            // transaction. The transaction-scoped marker is released with that savepoint.
            long marker=NEXT_DELETE_MARKER.getAndIncrement();
            jdbc.query("select pg_advisory_xact_lock_shared(?,?)",
                (org.springframework.jdbc.core.ResultSetExtractor<Void>) rs -> null,
                (int)(marker >>> 32),(int)marker);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                private boolean deletionStillPresent;
                @Override public void beforeCommit(boolean readOnly) {
                    deletionStillPresent=Boolean.TRUE.equals(jdbc.queryForObject("""
                        select exists(select 1 from pg_catalog.pg_locks
                          where locktype='advisory' and pid=pg_backend_pid() and granted and mode='ShareLock'
                            and objsubid=2 and classid::bigint=? and objid::bigint=?)
                        """,Boolean.class,Integer.toUnsignedLong((int)(marker >>> 32)),Integer.toUnsignedLong((int)marker)));
                }
                @Override public void afterCommit() { if (deletionStillPresent) unlink(committedFiles,projectId); }
            });
        });
    }

    /**
     * Removes the files whose rows the committed transaction deleted. Best effort by design: the rows are
     * already gone, so a file that cannot be unlinked is an orphan an operator can find under the root,
     * while a failed delete whose rows were kept would be a conversation whose history has no bytes.
     *
     * <p>The stored path is never logged (it must not reach a log line, an event or an API response); the
     * count and the project id are enough to tell an operator that the disk, not the database, needs
     * attention.
     */
    private void unlink(List<String> files, UUID projectId) {
        if (files == null || files.isEmpty()) return;
        if (!storage.configured()) {
            LOG.log(System.Logger.Level.WARNING, "Project " + projectId + " was deleted with "
                + files.size() + " attachment files but no attachment root is configured; the files were "
                + "left under no managed directory");
            return;
        }
        int left = 0;
        for (String key : files) if (!storage.delete(key)) left++;
        if (left > 0)
            LOG.log(System.Logger.Level.WARNING, "Project " + projectId + " was deleted but " + left
                + " of " + files.size() + " attachment files could not be removed; they remain orphans "
                + "under the attachment root");
    }

    private void requireNoOpenRun(UUID projectId) {
        // Q probes are not task_run rows. A pending launch or unconfirmed native stop still blocks A06.
        if (dev.agentsmaster.persistence.workflow.qualification.ProfileQualificationRepository.hasUnclosedProbe(jdbc,projectId))
            throw new RepositoryException(ErrorCode.STATE_CONFLICT);
        if (Boolean.TRUE.equals(jdbc.queryForObject(
            "select exists(select 1 from task_run where project_id=? and (state <> 'ENDED' or (started_at is not null and stopped_at is null)))", Boolean.class, projectId)))
            throw new RepositoryException(ErrorCode.STATE_CONFLICT);
    }

    private void requireNoManagedFacts(UUID projectId) {
        if (Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists(select 1 from wf_workflow where project_id=?)
                or exists(select 1 from wf_claim_reservation where project_id=?)
                or exists(select 1 from wf_claim_resource where holder_project_id=?)
                or exists(select 1 from task_run r join wf_turn t on t.run_id=r.run_id where r.project_id=?)
            """,Boolean.class,projectId,projectId,projectId,projectId)))
            throw new RepositoryException(ErrorCode.STATE_CONFLICT);
    }
}
