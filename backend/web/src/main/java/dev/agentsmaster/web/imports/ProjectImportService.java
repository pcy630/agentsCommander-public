package dev.agentsmaster.web.imports;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.ImportOperationRepository;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.RepositoryException;
import dev.agentsmaster.persistence.RequestLimits;
import dev.agentsmaster.persistence.workflow.authority.AuthenticatedServerSessionRef;
import dev.agentsmaster.persistence.workflow.authority.CurrentTransactionConnection;
import dev.agentsmaster.persistence.workflow.authority.HostSessionAuthority;
import dev.agentsmaster.persistence.workflow.authority.VerifiedHostAuthority;
import dev.agentsmaster.runtime.provider.ProviderRegistry;
import dev.agentsmaster.web.api.PhysicalDirectory;
import dev.agentsmaster.web.api.ProviderSelection;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Paste a Git URL, get a project: one idempotent operation, one dedicated attempt directory, one
 * transaction that registers the project and its first conversation (design §10, card T2.3).
 *
 * <p>The clone owns its own executor because it must not compete with agent slots: a clone that takes two
 * minutes is I/O, not a turn, and holding the single execution slot for it would block every conversation
 * in every project.
 *
 * <p>The crash boundaries are the substance of this class, and each maps to one stored fact:
 *
 * <ul>
 *   <li><b>clone finished, registration not:</b> the operation is {@code CLONED}. A restart renames and
 *       registers — it never clones again, and it never overwrites a target that already exists.</li>
 *   <li><b>clone state unknown:</b> the operation is {@code CLONING} and the process died. {@code .git}
 *       being present is not proof, so the operation is marked interrupted and the user chooses to retry;
 *       the retry gets a fresh attempt directory because a leftover one is never cloned into twice.</li>
 *   <li><b>renamed but the transaction failed:</b> the target directory is in place and the operation is
 *       {@code FAILED} with {@code REGISTRATION_FAILED}. Retrying finishes the registration from the
 *       recorded paths instead of cloning again.</li>
 * </ul>
 *
 * <p>It refuses to run at all when no projects directory is configured: importing into a guessed path
 * would create a project whose directory the console cannot reason about.
 */
public final class ProjectImportService implements AutoCloseable {

    /** The failure code that means "the clone is fine, only the rows are missing". */
    public static final String REGISTRATION_FAILED = "REGISTRATION_FAILED";

    /**
     * The failure code for an operation that has no provider selection recorded.
     *
     * <p>Picking the first registered provider would decide the vendor on the user's behalf; the import
     * stops visibly and keeps its finished clone until a selection is supplied.
     */
    public static final String MISSING_IMPORT_SELECTION = "MISSING_IMPORT_SELECTION";

    /**
     * The failure code for an operation whose recorded provider is no longer in this deployment's
     * registry. The finished clone is kept, but the server will not silently substitute another vendor.
     */
    public static final String PROVIDER_UNAVAILABLE = "PROVIDER_UNAVAILABLE";

    /** One operation as the console polls it. */
    public record ImportView(UUID operationId, UUID projectId, String sourceUrl, String branch, String stage,
                             String failureCode, String failureDetail, UUID conversationId,
                             String targetDirectory, String requestedName, String requestedProviderId) {}

    /** The import form. {@code branch} null means the remote's default; {@code providerId} is required
     * and must name a registered provider (see {@link ProviderSelection}). */
    public record Request(String url, String branch, String name, String providerId) {}

    /**
     * The optional retry body: only a legacy operation that never recorded a provider may use it, and
     * only once. Everything else is answered from the stored operation.
     */
    public record Correction(String providerId, String name) {}

    /** How a restart went; reported by the lifecycle log and asserted by the card's test. */
    public record Report(int registered, int interrupted) {}

    private static final Duration COMMAND_TIMEOUT = Duration.ofMinutes(10);
    /** A {@code rev-parse} either answers at once or is wedged; it never needs the clone's budget. */
    private static final Duration PROBE_TIMEOUT = Duration.ofSeconds(30);
    /**
     * How much of a child's output is kept. The limit bounds memory and makes a chatty or loop-printing
     * child a truncated diagnosis instead of an out-of-memory failure.
     */
    private static final int MAX_OUTPUT_BYTES = 256 * 1024;
    private static final int MAX_PROBE_BYTES = 8 * 1024;
    private static final int MAX_DETAIL = 2000;

    private final TransactionTemplate transactions;
    private final ImportOperationRepository operations;
    private final ProjectRepository projects;
    private final ConversationRepository conversations;
    private final ProviderRegistry providers;
    private final Path projectsDirectory;
    private final String git;
    private final Duration commandTimeout;
    private final int outputLimit;
    private final BoundedProcess.Starter starter;
    /**
     * The A-03 verifier this deployment uses for every request-bearing import action. It is never called
     * from the clone thread or from startup: those have no request and therefore no server session ref.
     */
    private final HostSessionAuthority verifier;
    /** The pool every mutation scope captures its bound connection from. */
    private final DataSource dataSource;
    private static final System.Logger LOG = System.getLogger(ProjectImportService.class.getName());
    private final ExecutorService clones = Executors.newSingleThreadExecutor(runnable -> {
        var thread = new Thread(runnable, "project-import");
        thread.setDaemon(true);
        return thread;
    });
    /** Operations whose work this process is running; a second start of the same id is a duplicate. */
    private final Map<UUID, Boolean> inFlight = new ConcurrentHashMap<>();

    public ProjectImportService(JdbcTemplate jdbc, DataSource dataSource, ImportOperationRepository operations,
                                ProjectRepository projects, ConversationRepository conversations,
                                ProviderRegistry providers, Path projectsDirectory, String git,
                                HostSessionAuthority verifier) {
        this(jdbc, dataSource, operations, projects, conversations, providers, projectsDirectory, git,
            COMMAND_TIMEOUT, MAX_OUTPUT_BYTES, ProcessBuilder::start, verifier);
    }

    /**
     * Visible to the package's tests: the deadline is the one part of this class that cannot be observed
     * without waiting ten minutes or replacing the child process.
     */
    ProjectImportService(JdbcTemplate jdbc, DataSource dataSource, ImportOperationRepository operations,
                         ProjectRepository projects, ConversationRepository conversations,
                         ProviderRegistry providers, Path projectsDirectory, String git,
                         Duration commandTimeout, int outputLimit, BoundedProcess.Starter starter,
                         HostSessionAuthority verifier) {
        this.transactions = new TransactionTemplate(
            new org.springframework.jdbc.datasource.DataSourceTransactionManager(dataSource));
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
        this.operations = operations;
        this.projects = projects;
        this.conversations = conversations;
        this.providers = providers;
        this.projectsDirectory = projectsDirectory;
        this.git = git;
        this.commandTimeout = commandTimeout;
        this.outputLimit = outputLimit;
        this.starter = starter;
        this.verifier = Objects.requireNonNull(verifier, "verifier");
    }

    /** Whether this deployment can import: no projects directory means no place to put a clone. */
    public boolean enabled() { return projectsDirectory != null; }

    /**
     * Accepts one import. The caller must present the real console session: the HTTP layer builds the ref
     * from the attributes its security boundary wrote, never from headers or the body.
     *
     * <p>The operation row and (once the persistent registration delegation lands) its delegation are
     * written in the same transaction as the A-03 verification, after the project lifecycle gap lock, so a
     * background thread never has to establish authority of its own.
     */
    public ImportView start(String idempotencyKey, Request request, AuthenticatedServerSessionRef session) {
        RequestLimits.key(idempotencyKey);
        Objects.requireNonNull(session, "session");
        if (!enabled()) throw new RepositoryException(ErrorCode.RUNTIME_UNAVAILABLE);
        if (request == null) throw new RepositoryException(ErrorCode.INVALID_REQUEST);

        // Read-only locate: a stored key selects the winner's real project for the request scope below.
        var known = operations.findByIdempotencyKey(idempotencyKey);
        if (known.isPresent()) return replay(known.get(), request, session);

        String url = url(request.url());
        String branch = optional(request.branch(), 200);
        // The form chooses the provider; the first registry entry is not a choice the server may make.
        String providerId = ProviderSelection.resolve(request.providerId(), null, providers);
        String name = optional(request.name(), 200);

        UUID operationId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        Path target = projectsDirectory.resolve(projectId.toString());
        ImportView accepted;
        try {
            accepted = transactions.execute(status -> {
                CurrentTransactionConnection current = CurrentTransactionConnection.capture(dataSource);
                var scope = operations.beginRequest(current, projectId, verifier, session);
                var operation = operations.insert(scope, operationId, idempotencyKey, projectId, url, branch,
                    name, providerId, target.toString(), initialAttemptDirectory(operationId).toString());
                // A new import is the one place a first delegation is minted: the request is real, the
                // authority is still active in this transaction, and the target conversation lives in the
                // delegation (never in import_operation.conversation_id, which references a real row).
                operations.issueOrReplaceRegistrationDelegation(scope, operation);
                return view(operation);
            });
        } catch (org.springframework.dao.DuplicateKeyException raced) {
            // The unique index on the idempotency key is still the authority. The loser rolled back, so
            // it re-enters from the winner's own project rather than keeping the project it guessed.
            var winner = operations.findByIdempotencyKey(idempotencyKey)
                .orElseThrow(() -> new RepositoryException(ErrorCode.STATE_CONFLICT));
            return replay(winner, request, session);
        }
        launch(operationId);
        return accepted;
    }

    /**
     * Same key, same request: re-authenticate, then compare and answer under the request prefix and the
     * operation row lock. A replay neither mints a delegation nor launches a second worker.
     */
    private ImportView replay(ImportOperationRepository.ImportOperation located, Request request,
                              AuthenticatedServerSessionRef session) {
        return transactions.execute(status -> {
            CurrentTransactionConnection current = CurrentTransactionConnection.capture(dataSource);
            var scope = operations.beginRequest(current, located.projectId(), verifier, session);
            var locked = operations.lock(scope, located.operationId());
            if (!sameRequest(locked, request)) throw new RepositoryException(ErrorCode.STATE_CONFLICT);
            return view(locked);
        });
    }

    /**
     * Whether a replay carries the request the operation was accepted with.
     *
     * <p>A row written before V26 recorded no selection, so only the facts it does have — source and
     * branch — can be compared; inventing a provider for the comparison would reject a legitimate
     * replay of an operation the user already owns.
     */
    private boolean sameRequest(ImportOperationRepository.ImportOperation stored, Request request) {
        if (!url(request.url()).equals(stored.sourceUrl())) return false;
        if (!Objects.equals(optional(request.branch(), 200), stored.branch())) return false;
        if (stored.requestedProviderId() == null) return true;
        String providerId = optional(request.providerId(), 100);
        return stored.requestedProviderId().equals(providerId)
            && Objects.equals(optional(request.name(), 200), stored.requestedName());
    }

    public ImportView status(UUID operationId) {
        return view(operations.find(operationId)
            .orElseThrow(() -> new RepositoryException(ErrorCode.NOT_FOUND)));
    }

    /**
     * The user's explicit "try again". A registered import cannot be retried, and an in-flight one is not
     * restarted: both are answers about the operation, not failures of the request.
     */
    public ImportView retry(UUID operationId, AuthenticatedServerSessionRef session) {
        return retry(operationId, null, session);
    }

    /**
     * A retry that may carry the one correction a legacy operation is allowed to make.
     *
     * <p>The stored selection is the default. A body is only meaningful for an operation that failed as
     * {@link #MISSING_IMPORT_SELECTION} and never recorded a provider; it is applied once, by a database
     * guard, and afterwards the retry refuses any different value rather than replacing a choice the
     * user already made. The source URL, branch and project identity are never written here.
     *
     * <p>Every retry is a real request and verifies the real console session in a transaction that also
     * locates the operation under its row lock. The clone thread and startup recovery never call this
     * method: they have no request and therefore no session to verify.
     */
    public ImportView retry(UUID operationId, Correction correction, AuthenticatedServerSessionRef session) {
        Objects.requireNonNull(session, "session");
        var located = operations.find(operationId)
            .orElseThrow(() -> new RepositoryException(ErrorCode.NOT_FOUND));
        // Everything that needs the filesystem is prepared before the transaction: the next attempt
        // ordinal is derived from the stored row and from what is on disk, never while the row is locked.
        int next = Math.max(ordinal(located.attemptDirectory()), newestAttemptOnDisk(operationId)) + 1;
        Path attempt = projectsDirectory == null ? null
            : projectsDirectory.resolve(".imports").resolve(operationId + "-" + next);

        transactions.executeWithoutResult(status -> {
            CurrentTransactionConnection current = CurrentTransactionConnection.capture(dataSource);
            var scope = operations.beginRequest(current, located.projectId(), verifier, session);
            var locked = operations.lock(scope, operationId);
            // The attempt candidate and the correction decision were prepared outside the locks, from
            // `located`. They are only valid for exactly that row: a concurrent retry that already moved
            // the revision/stage/attempt wins, and this call leaves with a real conflict instead of
            // resuming a stale attempt.
            if (locked.operationRevision() != located.operationRevision()
                || !locked.stage().equals(located.stage())
                || !java.util.Objects.equals(locked.attemptDirectory(), located.attemptDirectory()))
                throw new RepositoryException(ErrorCode.STATE_CONFLICT);
            // An external retry of a REGISTERED operation keeps answering 409, after the real A-03
            // verification: it neither re-authorizes nor recreates anything.
            if (ImportOperationRepository.REGISTERED.equals(locked.stage()))
                throw new RepositoryException(ErrorCode.STATE_CONFLICT);
            if (inFlight.containsKey(operationId)) throw new RepositoryException(ErrorCode.STATE_CONFLICT);
            // Validate the retry body first: an illegal correction must leave no delegation behind, so
            // nothing is mutated until the request itself is acceptable.
            checkCorrection(locked, correction);
            // Issue/retain/replace first, then the single selection or resumption mutation. Every call
            // returns the new row, and that returned row is what the next call is conditioned on.
            var reissued = operations.issueOrReplaceRegistrationDelegation(scope, locked);
            var operation = applyCorrection(scope, reissued, correction);
            if (ImportOperationRepository.CLONED.equals(operation.stage())) return;
            if (operation.hasCloneFact() || REGISTRATION_FAILED.equals(operation.failureCode())
                || MISSING_IMPORT_SELECTION.equals(operation.failureCode())) {
                // The clone is a finished filesystem fact: only the registration is missing.
                operations.resumeRegistration(scope, operation);
                return;
            }
            // No trustworthy clone fact: this request minted the delegation before any clone was
            // scheduled, so the background worker never has to sign anything of its own.
            operations.resume(scope, operation, attempt.toString());
        });
        return launchPending(operationId);
    }

    /**
     * Answers with the state the retry has just persisted, and only then lets the worker run.
     *
     * <p>Answering {@code FAILED} would stop the console's polling exactly while the repair is under way,
     * so the eventual success would never be read. The durable state goes first, the worker second, and
     * the response is the state in between (design §10.2).
     */
    private ImportView launchPending(UUID operationId) {
        ImportView persisted = status(operationId);
        launch(operationId);
        return persisted;
    }

    /** The numeric suffix of an attempt name, or zero when it has none (seeded or legacy names). */
    private static int ordinal(String attemptDirectory) {
        if (attemptDirectory == null) return 0;
        Path path = Path.of(attemptDirectory).getFileName();
        String name = path == null ? "" : path.toString();
        int hyphen = name.lastIndexOf('-');
        if (hyphen < 0) return 0;
        try {
            return Integer.parseInt(name.substring(hyphen + 1));
        } catch (NumberFormatException notAnOrdinal) {
            return 0;
        }
    }

    /** Attempt directories a previous process left behind; the stored name is the lower bound. */
    private int newestAttemptOnDisk(UUID operationId) {
        Path directory = projectsDirectory.resolve(".imports");
        if (!Files.isDirectory(directory)) return 0;
        String prefix = operationId + "-";
        try (var entries = Files.list(directory)) {
            return entries.map(path -> path.getFileName().toString())
                .filter(name -> name.startsWith(prefix))
                .mapToInt(ProjectImportService::ordinal)
                .max().orElse(0);
        } catch (IOException unreadable) {
            // The stored ordinal is still a lower bound, and git refuses a non-empty destination, so a
            // name this call cannot see fails loudly instead of being cloned into.
            return 0;
        }
    }

    /**
     * Resolves the retry body against the stored operation.
     *
     * @return the row after the correction, if one was recorded
     */
    /** Pure validation of a retry body against the stored operation; mutates nothing and issues nothing. */
    private void checkCorrection(ImportOperationRepository.ImportOperation operation, Correction correction) {
        String stored = operation.requestedProviderId();
        boolean supplied = correction != null && correction.providerId() != null
            && !correction.providerId().isBlank();
        if (stored != null && !stored.isBlank()) {
            if (supplied) {
                // The selection was already valid; a different one is a new import intent, not a retry.
                String providerId = ProviderSelection.resolve(correction.providerId(), null, providers);
                String name = optional(correction.name(), 200);
                if (!stored.equals(providerId) || !Objects.equals(operation.requestedName(), name))
                    throw new RepositoryException(ErrorCode.STATE_CONFLICT);
            }
            return;
        }
        if (!MISSING_IMPORT_SELECTION.equals(operation.failureCode())) {
            // No recorded selection and no state that permits recording one: refuse rather than let a
            // retry silently attach a provider to an operation that never asked for one.
            if (supplied) throw new RepositoryException(ErrorCode.STATE_CONFLICT);
            return;
        }
        if (!supplied) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
    }

    /** The one selection mutation a retry may make, always conditioned on the row the issue returned. */
    private ImportOperationRepository.ImportOperation applyCorrection(
            ImportOperationRepository.MutationScope scope, ImportOperationRepository.ImportOperation operation,
            Correction correction) {
        checkCorrection(operation, correction);
        if (operation.requestedProviderId() != null && !operation.requestedProviderId().isBlank()) return operation;
        if (!MISSING_IMPORT_SELECTION.equals(operation.failureCode())) return operation;
        String providerId = ProviderSelection.resolve(correction.providerId(), null, providers);
        String name = optional(correction.name(), 200);
        return operations.setSelection(scope, operation, name, providerId);
    }

    /**
     * Finishes an operation whose clone is already in place. There is no product caller: the console
     * reaches this state through a real retry, and a restart through {@link #recover()}.
     */
    public ImportView completeRegistration(UUID operationId) {
        var operation = operations.find(operationId)
            .orElseThrow(() -> new RepositoryException(ErrorCode.NOT_FOUND));
        if (ImportOperationRepository.REGISTERED.equals(operation.stage())) return view(operation);
        register(operation);
        return status(operationId);
    }

    /**
     * What a restart must finish or report, called once from the lifecycle before the queue opens.
     *
     * <p>A restart has no request, so it may only consume a delegation that is already live: it never
     * mints one, and it never treats a directory or {@code .git} as proof that a clone finished.
     *
     * @return how many operations were finished and how many were marked interrupted
     */
    public Report recover() {
        if (!enabled()) return new Report(0, 0);
        int finished = 0, interrupted = 0;
        for (var operation : operations.listUnfinished()) {
            // CLONED, and any row carrying the trusted clone-complete fact, needs only registration.
            if (ImportOperationRepository.CLONED.equals(operation.stage()) || operation.hasCloneFact()) {
                if (register(operation)) finished++;
                continue;
            }
            // REQUESTED or CLONING with no process behind it: only a human can decide to retry, because
            // "the directory has a .git" is not evidence that the clone finished.
            failFresh(operation, "IMPORT_INTERRUPTED",
                "The console stopped while the clone was running; the attempt directory is kept for inspection");
            interrupted++;
        }
        return new Report(finished, interrupted);
    }

    private void launch(UUID operationId) {
        if (inFlight.putIfAbsent(operationId, Boolean.TRUE) != null) return;
        clones.submit(() -> {
            // The snapshot this worker actually read is the identity any failure is written against. If
            // even that read fails, the exception is only logged: re-reading the current row afterwards
            // would attach this old outcome to a newer revision.
            ImportOperationRepository.ImportOperation snapshot = null;
            try {
                snapshot = operations.find(operationId).orElse(null);
                if (snapshot == null) return;
                advance(snapshot);
            } catch (RuntimeException failed) {
                // Every stage handler inside advance() attributes its own external failure to the snapshot
                // it actually confirmed (CLONING for a clone launch, the exact caller input for preparation).
                // An exception that reaches this frame has no trustworthy stage snapshot, so it is only
                // recorded: re-reading the current row here would attach an old outcome to a newer attempt.
                LOG.log(System.Logger.Level.WARNING,
                    "import worker failed without an attributable stage snapshot: " + operationId, failed);
            } finally {
                inFlight.remove(operationId);
            }
        });
    }

    /** One step of the state machine: clone if needed, then register. Physical work stays outside locks. */
    private void advance(ImportOperationRepository.ImportOperation snapshot) {
        if (ImportOperationRepository.REGISTERED.equals(snapshot.stage())) return;
        // CLONED is the durable clone-success fact written by the clone transition; rows written before
        // that column existed carry it in the stage itself, which is equally trustworthy.
        if (ImportOperationRepository.CLONED.equals(snapshot.stage()) || snapshot.hasCloneFact()) {
            // register owns its preparation boundary for every caller, including restart and direct completion.
            register(snapshot);
            return;
        }
        if (!ImportOperationRepository.CLONING.equals(snapshot.stage())) {
            var cloning = mutate(snapshot, (scope, expected) ->
                operations.advance(scope, expected, ImportOperationRepository.CLONING));
            if (cloning == null) return;               // another attempt won the revision
            snapshot = cloning;
        }
        Path attempt = Path.of(snapshot.attemptDirectory());
        CloneResult result;
        try {
            result = clone(snapshot.sourceUrl(), snapshot.branch(), attempt);
        } catch (RuntimeException failed) {
            // The child-process starter threw before an outcome existed. The row this worker confirmed is
            // the CLONING snapshot above, so the failure is written against that revision and attempt.
            failFresh(snapshot, "IMPORT_FAILED", describe(failed));
            return;
        }
        if (!result.ok()) {
            failFresh(snapshot, result.code(), result.detail());
            return;
        }
        var cloned = mutate(snapshot, (scope, expected) ->
            operations.advance(scope, expected, ImportOperationRepository.CLONED));
        if (cloned == null) return;
        register(cloned);
    }

    /**
     * One background mutation, in a fresh transaction: background prefix, then the caller's write. The
     * write is conditioned on the exact snapshot the outcome was prepared for (the row is locked only to
     * prove the prefix still names the same operation), so a late result loses the revision check instead
     * of overwriting a newer attempt.
     */
    private ImportOperationRepository.ImportOperation mutate(
            ImportOperationRepository.ImportOperation expected,
            java.util.function.BiFunction<ImportOperationRepository.MutationScope,
                ImportOperationRepository.ImportOperation,
                ImportOperationRepository.ImportOperation> write) {
        try {
            return transactions.execute(status -> {
                CurrentTransactionConnection current = CurrentTransactionConnection.capture(dataSource);
                var scope = operations.beginBackground(current, expected);
                operations.lock(scope, expected.operationId());
                return write.apply(scope, expected);
            });
        } catch (ImportOperationRepository.RegistrationFailure refusal) {
            failFresh(expected, refusal.failureCode(), refusal.getMessage());
            return null;
        } catch (RuntimeException stale) {
            // Revision/stage/attempt conflict: another attempt already won. Never overwrite it.
            LOG.log(System.Logger.Level.DEBUG,
                "import mutation lost its revision: " + expected.operationId(), stale);
            return null;
        }
    }

    /**
     * Records a failure in its own fresh transaction. It takes a new scope and lock, but the update is
     * still conditioned on the snapshot that produced the failure, so a late result is dropped instead of
     * being applied to whatever revision happens to be current.
     */
    private void failFresh(ImportOperationRepository.ImportOperation expected, String code, String detail) {
        try {
            transactions.executeWithoutResult(status -> {
                CurrentTransactionConnection current = CurrentTransactionConnection.capture(dataSource);
                var scope = operations.beginBackground(current, expected);
                operations.lock(scope, expected.operationId());
                if (!operations.fail(scope, expected, code, tail(detail)))
                    LOG.log(System.Logger.Level.DEBUG,
                        "import failure was a late result: " + expected.operationId());
            });
        } catch (RuntimeException unavailable) {
            // A storage outage is not evidence that the failure was recorded. The clone fact, if any, was
            // committed earlier and survives, so the next retry or recovery continues from it.
            LOG.log(System.Logger.Level.WARNING,
                "import failure could not be recorded for " + expected.operationId(), unavailable);
        }
    }

    /**
     * Renames the finished clone into place and registers the project with its first conversation.
     *
     * <p>A target that already exists is never overwritten: it is either this operation's own earlier
     * rename (the case a restart recovers) or another project's directory, and both must survive.
     */
    private boolean register(ImportOperationRepository.ImportOperation operation) {
        ImportOperationRepository.PreparedRegistration prepared;
        try {
            // Only lock-free preparation is covered here. The exact caller-supplied revision/stage/
            // attempt owns the result; never re-read a winner or relabel this input as CLONED.
            prepared = prepareRegistration(operation);
        } catch (ImportOperationRepository.RegistrationFailure refused) {
            failFresh(operation, refused.failureCode(), refused.getMessage());
            return false;
        } catch (RuntimeException failed) {
            failFresh(operation, REGISTRATION_FAILED, describe(failed));
            return false;
        }
        if (prepared == null) return false;
        try {
            transactions.executeWithoutResult(status -> {
                CurrentTransactionConnection current = CurrentTransactionConnection.capture(dataSource);
                var scope = operations.beginBackground(current, operation);
                operations.lock(scope, operation.operationId());
                // The repository creates the project, the first conversation (from the delegation's
                // pre-allocated target), the ordinary provenance/guard, REGISTERED and the delegation
                // consumption in this one physical commit. The call is conditioned on the snapshot the
                // preparation was made for, not on whatever revision is current. A failure rolls all of
                // them back together.
                operations.consumeImportRegistration(scope, operation, prepared);
            });
        } catch (ImportOperationRepository.RegistrationFailure refused) {
            // The delegation is not usable (revoked/generation/installation/target): the clone stays on
            // disk and a real retry may authorize it again. This is not a clone failure.
            failFresh(operation, refused.failureCode(), refused.getMessage());
            return false;
        } catch (RuntimeException failed) {
            // The target stays in place: a retry finishes the registration instead of cloning again.
            failFresh(operation, REGISTRATION_FAILED, describe(failed));
            return false;
        }
        return true;
    }

    /** Lock-free filesystem/provider preparation shared by every registration entry. */
    private ImportOperationRepository.PreparedRegistration prepareRegistration(
            ImportOperationRepository.ImportOperation operation) {
        Path attempt = Path.of(operation.attemptDirectory());
        Path target = Path.of(operation.targetDirectory());
        // Read-only conflict check first: a target this attempt must not overwrite is a filesystem fact,
        // and it must be reported before a missing selection can mask it. The rename below repeats it
        // because the directory can appear between the check and the move.
        if (Files.isDirectory(attempt) && Files.exists(target)) {
            failFresh(operation, "TARGET_EXISTS",
                "The project directory already exists: " + target);
            return null;
        }

        String providerId = operation.requestedProviderId();
        if (providerId == null || providerId.isBlank()) {
            // Neither the form nor a correction recorded a provider: the vendor is the user's choice,
            // and the finished clone waits until they make it.
            failFresh(operation, MISSING_IMPORT_SELECTION,
                "The import has no registered provider selection; the finished clone is kept for correction");
            return null;
        }
        if (providers.find(providerId).isEmpty()) {
            // The provider this operation was accepted with is gone. Another vendor is not a substitute.
            failFresh(operation, PROVIDER_UNAVAILABLE,
                "The provider recorded for this import is not registered any more: " + providerId
                    + "; the finished clone is kept");
            return null;
        }

        if (Files.isDirectory(attempt)) {
            if (Files.exists(target)) {
                failFresh(operation, "TARGET_EXISTS",
                    "The project directory already exists: " + target);
                return null;
            }
            try {
                Files.createDirectories(target.getParent());
                Files.move(attempt, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException notAtomic) {
                try {
                    Files.move(attempt, target);
                } catch (IOException failed) {
                    failFresh(operation, "RENAME_FAILED", describe(failed));
                    return null;
                }
            }
        } else if (!Files.isDirectory(target)) {
            failFresh(operation, "CLONE_MISSING",
                "Neither the attempt directory nor the target exists: " + attempt);
            return null;
        }
        // The row's identity is the physical directory: the configured projects directory may itself be a
        // link or a junction, and the spelling must not become a second project with a second execution
        // slot over the same files as a registration of the real path (DG05).
        Path physical;
        try {
            physical = PhysicalDirectory.of(target);
        } catch (IOException unresolved) {
            // The clone is fine and the rows are missing, which is exactly what this code tells a retry:
            // cloning again could never converge on a target that already exists.
            failFresh(operation, REGISTRATION_FAILED,
                "The imported directory cannot be resolved to a physical path: " + target);
            return null;
        }
        // A directory in place is not a repository: the rename can succeed on a half-written clone whose
        // git metadata was never completed, and registering that would hand the agent a broken project.
        if (!repositoryUsable(physical)) {
            failFresh(operation, "NOT_A_REPOSITORY",
                "The imported directory is not a usable git worktree: " + physical);
            return null;
        }

        String name = OptionalName.of(operation.requestedName(), operation.sourceUrl(), physical);
        // Everything the registration needs from the filesystem was decided above; the rows are written by
        // one background transaction that re-checks the exact snapshot this preparation was made for.
        return new ImportOperationRepository.PreparedRegistration(operation.operationId(),
            operation.operationRevision(), operation.attemptDirectory(), operation.targetDirectory(),
            physical.toString(), name);
    }

    /**
     * Clones into the attempt directory. Package-private for the deadline test: the bound on a child
     * process is only observable through the code that starts it.
     */
    CloneResult clone(String url, String branch, Path attempt) {
        try {
            Files.createDirectories(attempt);
        } catch (IOException failed) {
            return new CloneResult(false, "ATTEMPT_DIRECTORY_FAILED", describe(failed));
        }
        var command = new ArrayList<String>();
        command.add(git);
        command.add("clone");
        command.add("--no-recurse-submodules");
        if (branch != null) { command.add("--branch"); command.add(branch); }
        // "--" keeps a URL that starts with a dash from being read as an option.
        command.add("--");
        command.add(url);
        command.add(attempt.toString());

        var builder = new ProcessBuilder(command);
        builder.directory(projectsDirectory.toFile());
        builder.redirectErrorStream(true);
        var environment = builder.environment();
        environment.put("GIT_TERMINAL_PROMPT", "0");
        environment.put("GIT_ASKPASS", "true");
        environment.put("SSH_ASKPASS", "true");
        environment.put("GIT_SSH_COMMAND", "ssh -oBatchMode=yes -oStrictHostKeyChecking=accept-new");
        environment.put("LANG", "C");
        environment.put("LC_ALL", "C");

        try {
            var outcome = BoundedProcess.run(builder, commandTimeout, outputLimit, starter);
            if (outcome.timedOut())
                return new CloneResult(false, "CLONE_TIMEOUT", tail(outcome.output()));
            if (outcome.exitCode() != 0)
                return new CloneResult(false, classify(outcome.output()), tail(outcome.output()));
            if (!repositoryUsable(attempt)) return new CloneResult(false, "NOT_A_REPOSITORY", tail(outcome.output()));
            return new CloneResult(true, null, null);
        } catch (IOException failed) {
            return new CloneResult(false, "GIT_UNAVAILABLE", describe(failed));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return new CloneResult(false, "CLONE_INTERRUPTED", "The console was interrupted");
        }
    }

    /**
     * Reads the failure from git's own words, because "unknown error" makes the user re-check credentials,
     * network and branch by hand. The order matters: an authentication failure also mentions the remote.
     */
    public static String classify(String output) {
        String text = output == null ? "" : output.toLowerCase(Locale.ROOT);
        if (text.contains("authentication failed") || text.contains("could not read username")
            || text.contains("permission denied (publickey") || text.contains("terminal prompts disabled")
            || text.contains("repository not found")) return "AUTH_REQUIRED";
        if (text.contains("couldn't find remote ref")) return "BRANCH_NOT_FOUND";
        if (text.contains("remote branch") && text.contains("not found")) return "BRANCH_NOT_FOUND";
        if (text.contains("does not appear to be a git repository")) return "REPOSITORY_NOT_FOUND";
        if (text.contains("could not resolve host") || text.contains("connection timed out")
            || text.contains("network is unreachable") || text.contains("connection refused")
            || text.contains("unable to access")) return "NETWORK";
        return "CLONE_FAILED";
    }

    /**
     * A directory counts as a repository only if git itself can read it. An empty repository qualifies:
     * the design allows creating a project and a conversation before the first commit exists.
     */
    private boolean repositoryUsable(Path directory) {
        if (!Files.isDirectory(directory)) return false;
        try {
            var outcome = BoundedProcess.run(
                new ProcessBuilder(git, "-C", directory.toString(), "rev-parse", "--git-dir")
                    .redirectErrorStream(true),
                PROBE_TIMEOUT, MAX_PROBE_BYTES, starter);
            return !outcome.timedOut() && outcome.exitCode() == 0;
        } catch (IOException failed) {
            return false;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** The first attempt of a new operation; a retry reserves the next ordinal from the stored row. */
    private Path initialAttemptDirectory(UUID operationId) {
        return projectsDirectory.resolve(".imports").resolve(operationId + "-1");
    }

    private ImportView view(ImportOperationRepository.ImportOperation operation) {
        return new ImportView(operation.operationId(), operation.projectId(), operation.sourceUrl(),
            operation.branch(), operation.stage(), operation.failureCode(), operation.failureDetail(),
            operation.conversationId(), operation.targetDirectory(), operation.requestedName(),
            operation.requestedProviderId());
    }

    /** Only an absolute URL, an scp-like address or an ssh URL is accepted as a source. */
    private static String url(String raw) {
        if (raw == null || raw.isBlank() || raw.length() > 4096)
            throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        String value = raw.trim();
        // file:// is accepted because it is exactly what "register an existing directory" already allows;
        // it adds no capability the console does not have, and it is how a local rehearsal is driven.
        boolean shaped = value.startsWith("https://") || value.startsWith("http://")
            || value.startsWith("ssh://") || value.startsWith("git://") || value.startsWith("file://")
            || value.matches("^[\\w.-]+@[\\w.-]+:.+$");
        if (!shaped || value.indexOf('\0') >= 0 || value.startsWith("-"))
            throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        return value;
    }

    private static String optional(String value, int maximum) {
        if (value == null || value.isBlank()) return null;
        RequestLimits.text(value, maximum);
        return value.trim();
    }

    private static String tail(String output) {
        if (output == null) return null;
        String text = output.strip();
        return text.length() <= MAX_DETAIL ? text : text.substring(text.length() - MAX_DETAIL);
    }

    private static String describe(Throwable failure) {
        String message = failure.getMessage();
        String text = failure.getClass().getSimpleName() + (message == null ? "" : ": " + message);
        return text.length() <= MAX_DETAIL ? text : text.substring(0, MAX_DETAIL);
    }

    @Override
    public void close() { clones.shutdownNow(); }

    /** Visible to the package's tests: the result shape of {@link #clone}. */
    record CloneResult(boolean ok, String code, String detail) {}

    /**
     * The project name: the user's, else the repository's own name, else the directory's.
     *
     * <p>The last segment of the URL is used rather than the uuid directory: a project called
     * "9f3c…" is not a name a user can recognise in a list, and the uuid is an implementation detail of
     * where the clone lives.
     */
    private static final class OptionalName {
        private OptionalName() {}

        static String of(String requested, String sourceUrl, Path target) {
            if (requested != null && !requested.isBlank()) return requested;
            String fromUrl = fromUrl(sourceUrl);
            if (fromUrl != null) return fromUrl;
            return target.getFileName() == null ? target.toString() : target.getFileName().toString();
        }

        private static String fromUrl(String url) {
            if (url == null) return null;
            String value = url.strip();
            while (value.endsWith("/")) value = value.substring(0, value.length() - 1);
            int cut = Math.max(value.lastIndexOf('/'), value.lastIndexOf(':'));
            if (cut < 0 || cut == value.length() - 1) return null;
            String last = value.substring(cut + 1);
            if (last.endsWith(".git")) last = last.substring(0, last.length() - 4);
            return last.isBlank() ? null : last;
        }
    }
}
