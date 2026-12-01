package dev.agentsmaster.runner.run;

import dev.agentsmaster.adapter_api.RawAgentEvent;
import dev.agentsmaster.adapter_api.driver.AgentDriver;
import dev.agentsmaster.adapter_api.driver.DeliveryEvidence;
import dev.agentsmaster.adapter_api.driver.DriverSession;
import dev.agentsmaster.adapter_api.driver.SessionRequest;
import dev.agentsmaster.adapter_api.driver.TurnAttachment;
import dev.agentsmaster.adapter_api.driver.TurnIntent;
import dev.agentsmaster.domain.RunEndReason;
import dev.agentsmaster.persistence.AttachmentRepository;
import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.DecisionRepository;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.RunJournal;
import dev.agentsmaster.persistence.TaskRunRepository;
import dev.agentsmaster.runner.decision.LiveDrivers;
import dev.agentsmaster.runner.exec.DecisionRecorder;
import dev.agentsmaster.runner.exec.DriverFrames;
import dev.agentsmaster.runner.exec.JournalRunPort;
import dev.agentsmaster.runner.exec.SettlementFailed;
import dev.agentsmaster.runner.exec.SettlementIntent;
import dev.agentsmaster.runner.exec.SignalPolicy;
import dev.agentsmaster.runner.exec.TaskExecutor;
import dev.agentsmaster.runner.queue.ProjectQueueExecutor;
import dev.agentsmaster.runner.queue.QueueEntry;
import dev.agentsmaster.runner.run.RunCleanupService.ProcessKnowledge;
import dev.agentsmaster.runtime.RuntimeIo;
import dev.agentsmaster.runtime.process.LaunchRefusedException;
import dev.agentsmaster.runtime.process.ProcessSupervisor;
import dev.agentsmaster.runtime.provider.LaunchRequest;
import dev.agentsmaster.runtime.provider.Provider;
import dev.agentsmaster.runtime.provider.ProviderRegistry;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The production dispatch path of the new run core (T1.10): one queue entry in, one process group and one
 * settled run out.
 *
 * <p>From here on this is the only class allowed to turn a queued row into a running CLI. It deliberately
 * contains no scheduling (the queue decides what may run), no protocol knowledge (a provider's driver does)
 * and no SQL (the journal does). Its whole job is the order in which those three are allowed to touch a run:
 *
 * <ol>
 *   <li><b>The run's frozen selection decides, never the project's current defaults.</b></li>
 *   <li><b>Refuse before starting anything.</b> An unreadable selection, an uninstalled provider, a
 *       missing project directory or an attachment whose bytes no longer match what was admitted settles
 *       the run without a launch, and registers a never-launched cleanup so the claimed slot is released
 *       only after the ending is durable.</li>
 *   <li><b>Stop wins before launch.</b> The send intent, the state re-read and the launch happen inside
 *       {@link RunControlGate}; a stop that wrote {@code STOPPING} first makes the re-read refuse.</li>
 *   <li><b>Start the pipeline before the driver.</b> Signals arrive on the thread that reads the CLI's
 *       stdout; a pipeline that is not already accepting would lose the first frames of a fast process.</li>
 *   <li><b>Sent once, or never.</b> A submit whose outcome is unknown is never retried here.</li>
 *   <li><b>Capacity follows durable facts.</b> Every exit of an already-claimed run, including a missing
 *       row, is registered with {@link RunCleanupService}; only a confirmed stop plus a committed ending
 *       frees the slot.</li>
 * </ol>
 *
 * <p><b>No post-launch generic ending.</b> Once the executor exists it owns the terminal write. A later
 * dispatch failure is only a candidate: the dispatcher closes the executor, waits for its verdict and
 * merges the executor's {@link SettlementFailed} intent with that candidate before cleanup is invoked.
 * This is what keeps R01's complete native candidate from being overwritten by a husk such as
 * {@code FAILED/handshake_failed} while the database is telling the other path that a {@code COMPLETED}
 * turn was observed. If the executor does not finish within the close budget, cleanup is registered from
 * the completion callback instead of being silently dropped.
 *
 * <p><b>A refused launch is a zero-launch proof.</b> {@link LaunchRefusedException} is thrown before the
 * supervisor asks the OS for a process, so that run is settled with {@code NEVER_LAUNCHED} and gives its
 * slot back at once. Every other launch failure keeps {@code MUST_PROVE_STOP}: a handle-less supervisor
 * is not evidence that nothing is running.
 *
 * <p><b>An attachment is resolved before it can be silently dropped.</b> The files of a turn are checked
 * against their admitted size and digest, and against the configured root, before the gate opens. A file
 * that went missing or changed ends the run as {@code NEVER_LAUNCHED}; sending the turn without it would
 * hand the model a message the user did not write (design §5.5).
 */
public final class RunDispatcher implements ProjectQueueExecutor.RunHandler {

    /** Bound on one protocol step (handshake, session, submit). Admission is not a turn deadline. */
    private static final long PROTOCOL_TIMEOUT_SECONDS = 30;

    /** Bound on observing the executor's verdict after close; a timeout defers cleanup to a callback. */
    private static final long CLOSE_SETTLE_SECONDS = 5;

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /**
     * One dispatch exit.
     *
     * @param intent          candidate ending, or null when another writer (or a committed terminal) owns it
     * @param deferred        true when the executor had not finished settling; a completion callback owns it
     * @param awaitRegistered true when the awaiting-cleanup entry was already created before a close
     */
    private record Exit(SettlementIntent intent, ProcessKnowledge knowledge, boolean deferred,
                        boolean awaitRegistered) {
        Exit(SettlementIntent intent, ProcessKnowledge knowledge, boolean deferred) {
            this(intent, knowledge, deferred, false);
        }
    }

    /** Resources created by a dispatch; the knowledge flag is the only proof of a possible OS launch. */
    private static final class Resources {
        private AgentDriver driver;
        private TaskExecutor executor;
        private boolean launchAttempted;
        /** The one protocol close for this dispatch, cached so a second caller awaits the same fact. */
        private CompletionStage<Void> protocolClose;
    }

    private record Settlement(SettlementIntent intent, boolean timedOut, boolean failed) {}

    private final TaskRunRepository runs;
    private final ProjectRepository projects;
    private final ConversationRepository conversations;
    private final RunJournal journal;
    private final DecisionRepository decisions;
    private final ProviderRegistry providers;
    private final ProcessSupervisor supervisor;
    private final LiveDrivers drivers;
    private final Clock clock;
    private final RunControlGate gate;
    private final RunCleanupService cleanup;
    private final AttachmentRepository attachments;
    /** Null when the installation configured no root: every turn with files is then refused, not guessed. */
    private final Path attachmentRoot;

    private dev.agentsmaster.runner.uqueued.CurrentExecutionService currentExecution;
    private dev.agentsmaster.runner.workflow.WorkflowDispatchService workflow;
    public void workflowWith(dev.agentsmaster.runner.workflow.WorkflowDispatchService actual){if(workflow!=null)throw new IllegalStateException("WORKFLOW_DISPATCH_ALREADY_INSTALLED");workflow=Objects.requireNonNull(actual);}

    public RunDispatcher(TaskRunRepository runs, ProjectRepository projects,
                         ConversationRepository conversations, RunJournal journal,
                         DecisionRepository decisions, ProviderRegistry providers,
                         ProcessSupervisor supervisor, LiveDrivers drivers, Clock clock,
                         RunControlGate gate, RunCleanupService cleanup,
                         AttachmentRepository attachments, Path attachmentRoot) {
        this.runs = Objects.requireNonNull(runs, "runs");
        this.projects = Objects.requireNonNull(projects, "projects");
        this.conversations = Objects.requireNonNull(conversations, "conversations");
        this.journal = Objects.requireNonNull(journal, "journal");
        this.decisions = Objects.requireNonNull(decisions, "decisions");
        this.providers = Objects.requireNonNull(providers, "providers");
        this.supervisor = Objects.requireNonNull(supervisor, "supervisor");
        this.drivers = Objects.requireNonNull(drivers, "drivers");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.gate = Objects.requireNonNull(gate, "gate");
        this.cleanup = Objects.requireNonNull(cleanup, "cleanup");
        this.attachments = Objects.requireNonNull(attachments, "attachments");
        // Deliberately not required: an unconfigured root must fail the affected turn with a named reason
        // instead of preventing the installation from starting.
        this.attachmentRoot = attachmentRoot;
    }

    public RunDispatcher(TaskRunRepository runs,ProjectRepository projects,ConversationRepository conversations,RunJournal journal,
                         DecisionRepository decisions,ProviderRegistry providers,ProcessSupervisor supervisor,LiveDrivers drivers,Clock clock,
                         RunControlGate gate,RunCleanupService cleanup,AttachmentRepository attachments,Path attachmentRoot,
                         dev.agentsmaster.runner.uqueued.CurrentExecutionService currentExecution){
        this(runs,projects,conversations,journal,decisions,providers,supervisor,drivers,clock,gate,cleanup,attachments,attachmentRoot);
        this.currentExecution=Objects.requireNonNull(currentExecution);currentExecution.bindDispatcher(this);
    }

    @Override
    public void run(QueueEntry entry) {
        // This check precedes EVERY cleanup path. A duplicate/missing/wrong capability owns no facts.
        if(entry.managedExecution()!=null){
            if(workflow==null||!workflow.own(entry))return;
        }else if(runs.requiresManagedExecutionHandle(entry.runId()))return;
        if(entry.currentExecution()!=null){
            if(currentExecution==null||!currentExecution.tryOwnDispatch(entry))return;
        }else if(runs.requiresCurrentExecutionHandle(entry.runId()))return;

        // Conservative default: a claimed run that fails before dispatch even starts still has an owner.
        Exit exit = new Exit(null, ProcessKnowledge.MUST_PROVE_STOP, false);
        try {
            exit = dispatch(entry);
        } catch (RuntimeException failure) {
            System.getLogger(RunDispatcher.class.getName()).log(System.Logger.Level.ERROR,
                "dispatch failed for run " + entry.runId(), failure);
        } finally {
            if (!exit.deferred()) {
                try {
                    cleanup.finish(entry.runId(), exit.intent(), exit.knowledge());
                } catch (RuntimeException cleanupFailed) {
                    System.getLogger(RunDispatcher.class.getName()).log(System.Logger.Level.WARNING,
                        "cleanup registration failed for run " + entry.runId(), cleanupFailed);
                }
            }
        }
    }

    private DecisionRecorder decisionRecorder(QueueEntry entry){
        DecisionRecorder normal=DecisionRecorder.of(decisions);
        if(entry.managedExecution()!=null)return (run,payload)->workflow.recordQuestion(entry,normal,payload);
        if(entry.currentExecution()==null)return normal;
        return (run,payload)->currentExecution.recordDecision(entry.currentExecution(),normal,payload);
    }

    private Exit dispatch(QueueEntry entry) {
        UUID runId = entry.runId();
        var resources = new Resources();
        Exit body;
        try {
            body = dispatchBody(entry, resources);
        } catch (Throwable failure) {
            // An Error must not bypass resource closure or the durable owner of a claimed run.
            System.getLogger(RunDispatcher.class.getName()).log(System.Logger.Level.ERROR,
                "dispatch failed for run " + runId, failure);
            body = new Exit(new SettlementIntent(RunEndReason.UNKNOWN, "dispatch_failed", null),
                resources.launchAttempted ? ProcessKnowledge.MUST_PROVE_STOP : ProcessKnowledge.NEVER_LAUNCHED,
                false);
        }

        if (resources.executor == null) {
            try {
                drivers.release(runId);
            } catch (Throwable ignored) {
                // Registry bookkeeping cannot change the durable facts.
            }
            return body; // run's finally registers the pre-launch candidate
        }

        Exit result = body;
        try {
            // Responsibility exists before a close or await can block on the run gate. A normal, long
            // turn is not registered here: this path is only reached after the body returned (success,
            // known failure or unexpected error), never while the executor is still producing output.
            if (!body.awaitRegistered()) {
                try {
                    cleanup.awaitExecutor(runId, body.intent(), body.knowledge());
                } catch (RuntimeException registrationFailed) {
                    System.getLogger(RunDispatcher.class.getName()).log(System.Logger.Level.WARNING,
                        "await registration failed for run " + runId, registrationFailed);
                }
            }
            // Candidate first: closeWith only records it and closes the executor's queue, so a driver
            // that publishes EOF synchronously from close() can never beat a known FAILED/handshake
            // candidate. The protocol's own close gets its bounded turn *before* the transport is closed,
            // so a normal ending and an initialization failure both reach it; the driver is closed
            // afterwards, still inside this try and again in finally.
            closeExecutor(resources.executor, body);
            BoundedStage.await(() -> prepareProtocolClose(resources), RunCleanupService.PREPARE_CLOSE_BUDGET_MS,
                "dispatch prepareClose");
            closeDriver(resources);
            var settlement = awaitSettlement(resources.executor.settled());
            if (settlement.timedOut()) {
                // The entry registered above is already recoverable; the callback clears the wait with
                // the executor's eventual candidate instead of guessing ahead of it.
                final SettlementIntent candidate = body.intent();
                resources.executor.settled().whenComplete((committed, error) ->
                    cleanup.executorSettled(runId,
                        RunCleanupService.preferred(settlementIntentOf(error), candidate)));
                result = new Exit(null, ProcessKnowledge.MUST_PROVE_STOP, true, true);
            } else {
                var executorIntent = settlement.intent() != null
                    ? RunCleanupService.preferred(settlement.intent(), body.intent())
                    : settlement.failed() ? body.intent() : null;
                cleanup.executorSettled(runId, executorIntent);
                result = new Exit(null, ProcessKnowledge.MUST_PROVE_STOP, true, true);
            }
        } catch (Throwable resourceFailure) {
            System.getLogger(RunDispatcher.class.getName()).log(System.Logger.Level.ERROR,
                "dispatch close/registration failed for run " + runId, resourceFailure);
            result = body; // run's finally still registers the known candidate
        } finally {
            closeDriver(resources);
            try {
                drivers.release(runId);
            } catch (Throwable ignored) {
                // Registry bookkeeping cannot change the durable facts.
            }
        }
        return result;
    }

    /** Closes the transport once, never letting its failure replace the executor's candidate. */
    /**
     * Gives the protocol its bounded close, once per dispatch, before the transport is closed.
     *
     * <p>Order matters: {@link #closeDriver} ends the transport, after which a session close has nowhere to
     * go. The whole call and its stage run under one budget, so a synchronous `notify()` blocked on the
     * child's stdin cannot hold the dispatch open either. A failure or a timeout is recorded here and the
     * supervisor stop (owned by cleanup) still decides the ending.
     */
    private static CompletionStage<Void> prepareProtocolClose(Resources resources) {
        var driver = resources.driver;
        if (driver == null) return java.util.concurrent.CompletableFuture.completedFuture(null);
        var existing = resources.protocolClose;
        if (existing != null) return existing;
        var started = driver.prepareClose();
        resources.protocolClose = started;
        return started;
    }

    private static void closeDriver(Resources resources) {
        var driver = resources.driver;
        if (driver == null) return;
        resources.driver = null;
        try {
            driver.close();
        } catch (Throwable closeFailure) {
            System.getLogger(RunDispatcher.class.getName()).log(System.Logger.Level.WARNING,
                "driver close failed; the executor verdict is still authoritative", closeFailure);
        }
    }

    /** Closes the executor, carrying the dispatcher's candidate when it has one. Never throws. */
    private static void closeExecutor(TaskExecutor executor, Exit body) {
        try {
            if (body.intent() != null)
                executor.closeWith(body.intent().reason(), body.intent().nativeOutcome());
            else
                executor.close();
        } catch (Throwable closeFailure) {
            System.getLogger(RunDispatcher.class.getName()).log(System.Logger.Level.WARNING,
                "executor close failed; waiting for its verdict anyway", closeFailure);
        }
    }

    private Exit dispatchBody(QueueEntry entry, Resources resources) {
        UUID runId = entry.runId();
        var found = runs.find(runId);
        if (found.isEmpty()) {
            // A claimed row that cannot be read is not proof that nothing occupies; keep the entry.
            return new Exit(null, ProcessKnowledge.MUST_PROVE_STOP, false);
        }
        var run = found.get();
        if (run.terminal()) return new Exit(null, ProcessKnowledge.MUST_PROVE_STOP, false);

        RunSelection.Reading reading;
        try {
            reading = RunSelection.from(run.frozenSelection());
        } catch (IllegalArgumentException invalid) {
            return failure(runId, RunEndReason.UNSUPPORTED, "run_selection_invalid",
                ProcessKnowledge.NEVER_LAUNCHED);
        }
        // A selection that states a choice it cannot describe natively is settled, not guessed. Launching
        // it with the fields that happen to be readable would run a configuration the user did not choose,
        // so the run ends before any process exists and the reason names the only remedy: send it again.
        if (reading instanceof RunSelection.Reading.NotExecutable refused)
            return failure(runId, RunEndReason.UNSUPPORTED, refused.reason(), ProcessKnowledge.NEVER_LAUNCHED);
        final RunSelection selection = ((RunSelection.Reading.Executable) reading).selection();

        var provider = providers.find(selection.providerId());
        if (provider.isEmpty())
            return failure(runId, RunEndReason.UNSUPPORTED, "provider_not_installed",
                ProcessKnowledge.NEVER_LAUNCHED);

        // A sole capability is not permission to replace an older explicit/default choice.
        if (provider.get().descriptor().supportedApprovalModes().equals(List.of("full-access"))
                && !"full-access".equals(run.frozenSelection().path("approvalMode").asString(null)))
            return failure(runId, RunEndReason.UNSUPPORTED, "execution_configuration_not_supported",
                ProcessKnowledge.NEVER_LAUNCHED);
        try {
            provider.get().validateExecution(selection.approvalPolicy(), selection.sandbox());
        } catch (IllegalArgumentException unsupportedConfiguration) {
            return failure(runId, RunEndReason.UNSUPPORTED, "execution_configuration_not_supported",
                ProcessKnowledge.NEVER_LAUNCHED);
        }

        var project = projects.find(run.projectId());
        if (project.isEmpty())
            return failure(runId, RunEndReason.FAILED, "project_missing", ProcessKnowledge.NEVER_LAUNCHED);

        Path cwd = workingDirectory(project.get().canonicalDirectory());
        dev.agentsmaster.runtime.process.LaunchSpec managedLaunch=null;
        if(entry.managedExecution()!=null){
            try{managedLaunch=workflow.launch(entry);cwd=managedLaunch.workingDirectory();}
            catch(Exception unavailable){return failure(runId,RunEndReason.CONFIG_MISMATCH,"managed_execution_context_changed",ProcessKnowledge.NEVER_LAUNCHED);}
        }
        if (cwd == null)
            return failure(runId, RunEndReason.FAILED, "project_directory_missing",
                ProcessKnowledge.NEVER_LAUNCHED);

        // Files are proven here, while nothing has been started: a row whose bytes no longer match what the
        // user sent must end this turn instead of reaching the model as the text alone. A reference that
        // cannot even be listed is the same fact for the same reason, so it is refused the same way.
        List<TurnAttachment> turnAttachments;
        try {
            turnAttachments = RunAttachments.resolve(attachments.listByRun(runId), attachmentRoot,
                selection.providerId());
        } catch (RunAttachments.Refused refused) {
            return failure(runId, RunEndReason.FAILED, refused.reason, ProcessKnowledge.NEVER_LAUNCHED);
        } catch (RuntimeException unreadable) {
            return failure(runId, RunEndReason.FAILED, "attachment_missing", ProcessKnowledge.NEVER_LAUNCHED);
        }

        final Path actualCwd=cwd;final dev.agentsmaster.runtime.process.LaunchSpec actualManagedLaunch=managedLaunch;
        boolean admitted;
        try {
            // The send intent is checked, the state re-read and the launch started under one short gate.
            // A stop that already wrote STOPPING makes this return false and spawn nothing.
            admitted = gate.withRun(runId, () -> {
                var current = runs.find(runId).orElse(null);
                if (current == null) return false;
                boolean running = TaskRunRepository.RUNNING.equals(current.state());
                boolean launchable = !current.terminal() && running && current.stopRequestedAt() == null;
                if (!launchable || (entry.currentExecution()==null && entry.managedExecution()==null && !journal.beginSend(runId))) {
                    // Everything above this line is before launchAttempted: this dispatcher is the only
                    // launcher for the claimed run and has submitted no OS process. Proving that here is
                    // what lets a stop path's provisional MUST_PROVE_STOP be replaced by a definite
                    // never-launched fact, instead of waiting forever for a supervisor handle.
                    cleanup.proveNeverLaunched(runId,
                        new SettlementIntent(RunEndReason.CANCELLED, "cancelled_before_launch", null));
                    return false;
                }
                if(entry.currentExecution()!=null){
                    var reservation=currentExecution.reserveLaunch(entry.currentExecution());
                    if(reservation!=dev.agentsmaster.persistence.uqueued.CurrentExecutionRepository.ActionReservation.ACQUIRED_THIS_CALL)
                        return false;
                }
                if(entry.managedExecution()!=null&&!workflow.reserveLaunch(entry))return false;
                resources.launchAttempted = true;
                supervisor.launch(runId.toString(),actualManagedLaunch!=null?actualManagedLaunch:provider.get().launchSpec(new LaunchRequest(
                    actualCwd, selection.model(), selection.approvalPolicy(), selection.sandbox(), Map.of(),selection.extra())));
                return true;
            });
        } catch (RuntimeException launchFailed) {
            // One line for the one failure that otherwise leaves no trace: the run ends as
            // FAILED/launch_failed and only this tells an operator what actually refused the launch.
            System.getLogger(RunDispatcher.class.getName()).log(System.Logger.Level.WARNING,
                "run " + runId + " launch failed: " + launchFailed.getClass().getName()
                    + " (" + launchFailed.getMessage() + ")", launchFailed);
            // A refusal is the one launch failure that proves no OS process was submitted: resolution
            // found nothing to run, before any spawn. It is settled like the other pre-launch refusals,
            // so the claimed slot is released instead of waiting for a stop that has nothing to stop.
            if (launchFailed instanceof LaunchRefusedException)
                return failure(runId, RunEndReason.FAILED, "launch_failed", ProcessKnowledge.NEVER_LAUNCHED);
            // Anything else does not prove that no process was submitted; only cleanup's supervisor stop
            // may write the stop fact, and it keeps the slot until then.
            return failure(runId, RunEndReason.FAILED, "launch_failed", ProcessKnowledge.MUST_PROVE_STOP);
        }
        if (!admitted) {
            var current = runs.find(runId);
            if (current.isEmpty()) return new Exit(null, ProcessKnowledge.MUST_PROVE_STOP, false);
            if (current.get().terminal()) return new Exit(null, ProcessKnowledge.NEVER_LAUNCHED, false);
            if (TaskRunRepository.STOPPING.equals(current.get().state())
                || current.get().stopRequestedAt() != null)
                return new Exit(new SettlementIntent(RunEndReason.CANCELLED, "cancelled_before_launch", null),
                    ProcessKnowledge.NEVER_LAUNCHED, false);
            return failure(runId, RunEndReason.UNKNOWN, "dispatch_failed", ProcessKnowledge.NEVER_LAUNCHED);
        }

        final TaskExecutor executor = new TaskExecutor(runId, new SignalPolicy(entry.managedExecution() != null),
            new TerminatingPort(
                new JournalRunPort(runs, journal, runId, clock, gate, decisionRecorder(entry), cleanup),
                supervisor, runId.toString()),
            batch -> journal.append(runId, batch), clock);
        resources.executor = executor;
        // The executor must be accepting before the driver can publish its first frame.
        cleanup.executorStarted(runId);
        executor.settled().whenComplete((ignored, error) ->
            cleanup.executorCompletedIfLive(runId, settlementIntentOf(error)));
        executor.start();
        RuntimeIo io = supervisor.io(runId.toString());
        final AgentDriver connected = provider.get().createDriver(io,
            new DriverFrames(runId, clock, executor::accept));
        resources.driver = connected;
        drivers.bind(runId, connected);
        if(entry.currentExecution()!=null)drivers.bindCurrentExecution(runId,entry.currentExecution());
        if(entry.managedExecution()!=null)drivers.bindManagedExecution(runId,entry.managedExecution());

        String handshakeFailure = handshake(connected);
        if (handshakeFailure != null) return failed(runId, RunEndReason.FAILED, handshakeFailure);
        String resume;
        try {
            // The conversation is the only authority on which native session this chat continues; a
            // reference this layer cannot interpret fails the turn instead of starting a silent fresh one.
            resume = conversationReference(conversations.find(run.conversationId()).orElse(null));
        } catch (IllegalArgumentException unsupported) {
            return failed(runId, RunEndReason.UNSUPPORTED, "native_reference_unsupported");
        }
        DriverSession session = openSession(connected, selection, cwd, resume);
        if (session == null) return failed(runId, RunEndReason.FAILED, "session_open_failed");
        // Durable before the prompt: the next turn of this chat may already be queued behind this one.
        try {
            if (!(entry.managedExecution()!=null?workflow.recordSession(entry,session.nativeSessionId()):entry.currentExecution()==null ? journal.recordNativeSession(runId, session.nativeSessionId())
                    : currentExecution.recordNativeSession(entry.currentExecution(),session.nativeSessionId())))
                return failed(runId, RunEndReason.FAILED, "native_session_unrecorded");
        } catch (RuntimeException unrecorded) {
            return failed(runId, RunEndReason.FAILED, "native_session_unrecorded");
        }

        // A catalog is observation, not state of this run: it is written beside the native session and a
        // failure to store it never fails a turn that is otherwise ready to run. ACP reports it in the
        // session receipt; Codex needs one extra request, which is why this is a second call rather than
        // part of openSession. The context is the project — and, for a session receipt, the model it was
        // observed for: two projects or two models must not overwrite each other's answer.
        var catalog = session.catalog() != null ? session.catalog() : awaitCatalog(connected);
        if (catalog != null) {
            journal.recordProviderCatalog(selection.providerId(),
                catalogContext(run.projectId(), selection, catalog), catalog.cliVersion(), catalog.source(),
                catalog.body());
        }

        // The provider's own receipt is evidence beside the frozen request, never a replacement for it.
        journal.recordAppliedSelection(runId, appliedEvidence(session.applied()));

        // A receipt that contradicts an explicit choice must stop the turn before the prompt: running with
        // a configuration the user did not ask for is worse than refusing, and null is "not reported".
        var mismatched = AppliedSelection.mismatchedFields(selection, session.applied());
        if (!mismatched.isEmpty()) {
            System.getLogger(RunDispatcher.class.getName()).log(System.Logger.Level.WARNING,
                "run " + runId + " refused: native configuration contradicts the request in " + mismatched);
            return failed(runId, RunEndReason.CONFIG_MISMATCH, "config_mismatch");
        }

        // Re-check and start the submit under the same gate, but wait for its receipt outside it: a stop
        // that wins sees a state change before any bytes are sent, and a submit that wins only makes the
        // stop wait for this bounded protocol step.
        var pending = new AtomicReference<CompletionStage<DeliveryEvidence>>();
        boolean submitting;
        try {
            submitting = gate.withRun(runId, () -> {
                var current = runs.find(runId).orElse(null);
                if (current == null || current.terminal()
                    || !TaskRunRepository.RUNNING.equals(current.state())
                    || current.stopRequestedAt() != null) return false;
                if(entry.currentExecution()!=null && currentExecution.reserveSend(entry.currentExecution())
                    !=dev.agentsmaster.persistence.uqueued.CurrentExecutionRepository.ActionReservation.ACQUIRED_THIS_CALL)return false;
                if(entry.managedExecution()!=null&&!workflow.reserveSend(entry))return false;
                pending.set(connected.submit(
                    new TurnIntent(session.nativeSessionId(), run.userText(), turnAttachments)));
                return true;
            });
        } catch (RuntimeException submitFailed) {
            return failed(runId, RunEndReason.UNKNOWN, "native_send_unknown");
        }
        if (!submitting) return new Exit(null, ProcessKnowledge.MUST_PROVE_STOP, false);

        DeliveryEvidence evidence;
        try {
            evidence = await(pending.get());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return failed(runId, RunEndReason.UNKNOWN, "native_send_unknown");
        } catch (ExecutionException | TimeoutException | RuntimeException unknown) {
            return failed(runId, RunEndReason.UNKNOWN, "native_send_unknown");
        }
        try {
            journal.recordAck(runId, acknowledgement(evidence));
            if(entry.managedExecution()!=null)workflow.deliveryEvidence(runId);
        } catch (RuntimeException ackFailed) {
            // Evidence persistence is a dispatch failure, but the native terminal the executor already
            // holds still outranks this candidate when the two are merged after close.
            return failed(runId, RunEndReason.UNKNOWN, "dispatch_failed");
        }

        // The four receipts are four different facts (design §4.3). A refusal or an unproven delivery ends
        // this dispatch now: waiting for a stream that may never produce a terminal would leave the run and
        // its project slot hanging. Neither is ever re-sent.
        switch (evidence.kind()) {
            case REFUSED -> {
                return failed(runId, RunEndReason.FAILED, "native_refused");
            }
            case UNKNOWN -> {
                return failed(runId, RunEndReason.UNKNOWN, "native_send_unknown");
            }
            default -> {
                // NATIVE_ACK and WRITTEN are both "the model certainly saw it": the executor owns the
                // ending, and a WRITTEN receipt is never promoted to a native acknowledgement.
            }
        }

        // The executor owns the ending: the process exits, its stream ends, and the pipeline settles.
        // No timeout here on purpose — a stop is a user decision, not a deadline this loop guesses.
        try {
            executor.settled().toCompletableFuture().join();
        } catch (RuntimeException failed) {
            var cause = failed instanceof CompletionException completion
                ? completion.getCause() : failed;
            if (cause instanceof SettlementFailed settlementFailed)
                return new Exit(settlementFailed.intent(), ProcessKnowledge.MUST_PROVE_STOP, false);
            return failed(runId, RunEndReason.UNKNOWN, "dispatch_failed");
        }
        return new Exit(null, ProcessKnowledge.MUST_PROVE_STOP, false);
    }

    /**
     * Pre-launch refusal: no executor exists and no native turn can have started, so this terminal write
     * is safe and happens under the same run gate as every other terminal boundary. The zero-launch proof
     * is recorded in the same gate, replacing a stop path's provisional MUST.
     */
    private Exit failure(UUID runId, RunEndReason reason, String detail, ProcessKnowledge knowledge) {
        return gate.withRun(runId, () -> {
            var current = runs.find(runId);
            if (current.isEmpty()) return new Exit(null, knowledge, false);
            if (current.get().terminal()) return new Exit(null, knowledge, false);
            if (TaskRunRepository.STOPPING.equals(current.get().state())) {
                var stop = stopIntent(current.get());
                if (knowledge == ProcessKnowledge.NEVER_LAUNCHED)
                    cleanup.proveNeverLaunched(runId, stop);
                return new Exit(stop, knowledge, false);
            }
            var intent = new SettlementIntent(reason, detail, null);
            if (knowledge == ProcessKnowledge.NEVER_LAUNCHED)
                cleanup.proveNeverLaunched(runId, intent);
            try {
                journal.settle(runId, reason, detail);
            } catch (RuntimeException failed) {
                // The intent survives in the exit; cleanup retries the same settlement.
            }
            return new Exit(intent, knowledge, false);
        });
    }

    /**
     * Post-launch failure: registers the awaiting responsibility before returning (so a close can never
     * block without an owner) and never writes a terminal itself.
     */
    private Exit failed(UUID runId, RunEndReason reason, String detail) {
        var intent = new SettlementIntent(reason, detail, null);
        boolean registered = false;
        try {
            cleanup.awaitExecutor(runId, intent, ProcessKnowledge.MUST_PROVE_STOP);
            registered = true;
        } catch (RuntimeException registrationFailed) {
            System.getLogger(RunDispatcher.class.getName()).log(System.Logger.Level.WARNING,
                "await registration failed for run " + runId, registrationFailed);
        }
        return new Exit(intent, ProcessKnowledge.MUST_PROVE_STOP, false, registered);
    }

    /** @return null on success, otherwise the native outcome marker for a failed handshake */
    private static String handshake(AgentDriver driver) {
        try {
            await(driver.initialize());
            return null;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return "handshake_failed";
        } catch (ExecutionException | TimeoutException | RuntimeException failed) {
            return "handshake_failed";
        }
    }

    /** The catalog a driver only reports on request; any failure is simply "nothing observed". */
    private static DriverSession.Catalog awaitCatalog(AgentDriver driver) {
        try {
            return await(driver.catalog());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        } catch (ExecutionException | TimeoutException | RuntimeException failed) {
            return null;
        }
    }

    /**
     * Which observation context a catalog belongs to.
     *
     * <p>A model list is the CLI's whole menu, so it belongs to the project's default context. A session
     * receipt describes the model that was actually opened, so it is stored under that model — a switch to
     * another model must not be answered with the previous model's thinking levels.
     */
    static String catalogContext(UUID projectId, RunSelection selection, DriverSession.Catalog catalog) {
        String project = projectId.toString();
        if (!DriverSession.Catalog.SOURCE_SESSION.equals(catalog.source())) return project;
        return selection.model() == null ? project : project + "|" + selection.model();
    }

    /** The receipt as evidence: what the native side reported, with no value inferred from the request. */
    private static JsonNode appliedEvidence(DriverSession.Applied applied) {
        var evidence = JSON.createObjectNode();
        if (applied == null) return evidence.put("observed", false);
        evidence.put("observed", true);
        evidence.put("source", "session-receipt");
        evidence.put("model", applied.model());
        evidence.put("approvalPolicy", applied.approvalPolicy());
        evidence.put("sandbox", applied.sandbox());
        evidence.put("thoughtLevel", applied.thoughtLevel());
        return evidence;
    }

    /** @return the opened session, or null when it could not be opened */
    private static DriverSession openSession(AgentDriver driver, RunSelection selection, Path cwd,
                                             String resume) {
        var request = new SessionRequest(resume, selection.model(),
            selection.approvalPolicy(), selection.sandbox(), selection.thoughtLevel(), cwd.toString(),
            selection.extra());
        try {
            return await(driver.openSession(request));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        } catch (ExecutionException | TimeoutException | RuntimeException failed) {
            return null;
        }
    }

    /**
     * The native session this chat must resume, or null for a fresh one.
     *
     * @throws IllegalArgumentException when a reference exists but is not a non-blank JSON string: the
     *     dialect of an object-shaped reference is the adapter's business, and guessing a field name here
     *     would resume a different session than the user is looking at
     */
    private static String conversationReference(ConversationRepository.Conversation conversation) {
        if (conversation == null) throw new IllegalArgumentException("conversation_missing");
        var reference = conversation.nativeSessionRef();
        if (reference == null || reference.isNull()) return null;
        if (!reference.isString() || reference.asString().isBlank())
            throw new IllegalArgumentException("unsupported native reference");
        return reference.asString();
    }

    /**
     * Waits for the executor's final verdict after close. A timeout is not a verdict: the caller defers
     * cleanup to the completion callback instead of guessing an ending.
     */
    private static Settlement awaitSettlement(CompletionStage<Boolean> settled) {
        var future = settled.toCompletableFuture();
        try {
            future.get(CLOSE_SETTLE_SECONDS, TimeUnit.SECONDS);
            return new Settlement(null, false, false);
        } catch (TimeoutException notYet) {
            return new Settlement(null, true, false);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return new Settlement(null, true, false);
        } catch (CancellationException cancelled) {
            return new Settlement(null, false, true);
        } catch (ExecutionException failed) {
            return new Settlement(settlementIntentOf(failed.getCause()), false, true);
        }
    }

    /** The complete R01 candidate carried by a failed settlement, or null for any other failure. */
    private static SettlementIntent settlementIntentOf(Throwable error) {
        if (error instanceof CompletionException completion) error = completion.getCause();
        return error instanceof SettlementFailed settlementFailed ? settlementFailed.intent() : null;
    }

    private static SettlementIntent stopIntent(TaskRunRepository.TaskRun run) {
        return run.startedAt() == null
            ? new SettlementIntent(RunEndReason.CANCELLED, "cancelled_before_start", null)
            : new SettlementIntent(RunEndReason.CANCELLED, "stop_confirmed", null);
    }

    /** The evidence as stored: what the answer was, which reference it named and any native detail. */
    private static JsonNode acknowledgement(DeliveryEvidence evidence) {
        var ack = JSON.createObjectNode().put("kind", evidence.kind().name());
        if (evidence.reference() != null) ack.put("reference", evidence.reference());
        if (evidence.detail() != null) ack.put("detail", evidence.detail());
        return ack;
    }

    private static <T> T await(CompletionStage<T> stage)
            throws InterruptedException, ExecutionException, TimeoutException {
        return stage.toCompletableFuture().get(PROTOCOL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    /**
     * The real project directory, or null when the row names something this host cannot use.
     *
     * <p>The directory must already exist: creating it here would start a CLI in a folder the user never
     * chose, and a run whose project vanished is a failure to report rather than a folder to invent.
     */
    private static Path workingDirectory(String canonicalDirectory) {
        if (canonicalDirectory == null || canonicalDirectory.isBlank()) return null;
        try {
            Path directory = Path.of(canonicalDirectory);
            return Files.isDirectory(directory) ? directory : null;
        } catch (InvalidPathException malformed) {
            return null;
        }
    }

    /**
     * The pipeline's port with one addition: a gate may ask for the process group to be stopped.
     *
     * <p>That request belongs to the supervisor, not to the driver, and a failed stop is not reported here —
     * the group outlives the pipeline, and cleanup owns whatever a gate could not confirm.
     */
    private static final class TerminatingPort implements TaskExecutor.RunPort {
        private final TaskExecutor.RunPort facts;
        private final ProcessSupervisor supervisor;
        private final String runId;

        TerminatingPort(TaskExecutor.RunPort facts, ProcessSupervisor supervisor, String runId) {
            this.facts = facts;
            this.supervisor = supervisor;
            this.runId = runId;
        }

        @Override public boolean active() { return facts.active(); }
        @Override public java.util.Optional<TaskExecutor.RunPort.PersistedEnd> persistedEnd() {
            return facts.persistedEnd();
        }
        @Override public void onDecision(RawAgentEvent frame) { facts.onDecision(frame); }
        @Override public OptionalLong settle(RunEndReason reason, String nativeOutcome,
                                             TaskRunRepository.OutputIntegrity integrity) {
            return facts.settle(reason, nativeOutcome, integrity);
        }
        @Override public OptionalLong settle(RunEndReason reason, String nativeOutcome,
                                             TaskRunRepository.OutputIntegrity integrity, boolean nativeTerminalObserved) {
            return facts.settle(reason, nativeOutcome, integrity, nativeTerminalObserved);
        }

        @Override public void terminate() {
            try {
                supervisor.stop(runId);
            } catch (RuntimeException ignored) {
                // Best effort by design: a gate truncates output, it does not own the stop fact.
            }
        }
    }
}
