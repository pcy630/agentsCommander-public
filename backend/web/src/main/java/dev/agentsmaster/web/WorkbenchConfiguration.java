package dev.agentsmaster.web;

import dev.agentsmaster.adapter_codebuddy.AcpProvider;
import dev.agentsmaster.adapter_codex.CodexProvider;
import dev.agentsmaster.adapter_dsh.DshProvider;
import dev.agentsmaster.domain.RunEndReason;
import dev.agentsmaster.web.api.ConversationSnapshotReader;
import dev.agentsmaster.web.attachments.AttachmentService;
import dev.agentsmaster.web.attachments.AttachmentStorage;
import dev.agentsmaster.web.git.ConversationDirectories;
import dev.agentsmaster.web.imports.ProjectImportService;
import dev.agentsmaster.web.git.ProjectGitService;
import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.AttachmentRepository;
import dev.agentsmaster.persistence.AttachmentUploadRepository;
import dev.agentsmaster.persistence.DecisionRepository;
import dev.agentsmaster.persistence.ImportOperationRepository;
import dev.agentsmaster.persistence.MessageRepository;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.RunJournal;
import dev.agentsmaster.persistence.OrdinarySourceRepository;
import dev.agentsmaster.persistence.ServerStatusRepository;
import dev.agentsmaster.persistence.SessionRepository;
import dev.agentsmaster.persistence.TaskRunRepository;
import dev.agentsmaster.persistence.workflow.WorkflowWriterContext;
import dev.agentsmaster.persistence.workflow.WorkflowFormatMaintenance;
import dev.agentsmaster.persistence.release.SchemaReady;
import dev.agentsmaster.runner.ServerStatusService;
import dev.agentsmaster.runner.catalog.ProcessCatalogProbe;
import dev.agentsmaster.runner.catalog.ProviderCatalogDiscoveryService;
import dev.agentsmaster.runner.decision.DecisionService;
import dev.agentsmaster.runner.decision.JdbcDecisions;
import dev.agentsmaster.runner.decision.LiveDrivers;
import dev.agentsmaster.runner.exec.SettlementIntent;
import dev.agentsmaster.runner.queue.DeploymentLock;
import dev.agentsmaster.runner.queue.JdbcRunQueue;
import dev.agentsmaster.runner.queue.ProjectQueueExecutor;
import dev.agentsmaster.runner.queue.QueueRecoveryScanner;
import dev.agentsmaster.runner.run.RunCleanupService;
import dev.agentsmaster.runner.run.RunControlGate;
import dev.agentsmaster.runner.run.RunDispatcher;
import dev.agentsmaster.runner.run.RunStopService;
import dev.agentsmaster.runner.run.RunCleanupService.ProcessKnowledge;
import dev.agentsmaster.runtime.process.LocalProcessSupervisor;import dev.agentsmaster.runtime.process.ProcessSupervisor;
import dev.agentsmaster.runtime.process.StartupReaper;
import dev.agentsmaster.runtime.process.SystemdProcessSupervisor;
import dev.agentsmaster.runtime.process.TaskRunFacts;
import dev.agentsmaster.runtime.provider.ProviderRegistry;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * The execution side of the single application (T1.1), rewired onto the new core (T1.10).
 *
 * <p>What used to be here — a journal, a slot scheduler, two provider objects and a manager loop — is
 * gone. Every bean below is either a seam the new core already had (a provider, a driver registry, a
 * queue, a reaper) or one of the product services that keep their own card (project provisioning and
 * workspace inspection are deleted by T2.1/T2.2, not by this one).
 *
 * <p>Three things are deliberately absent:
 *
 * <ul>
 *   <li><b>No manager election.</b> One process per deployment directory is enforced by
 *       {@link DeploymentLock}, and the queue is the database itself, so nothing has to agree on who
 *       is in charge.</li>
 *   <li><b>No native work at construction time.</b> The queue starts paused and only
 *       {@link WorkbenchLifecycle} opens it after the startup sweep has decided what the previous
 *       process left behind.</li>
 *   <li><b>No second guard.</b> The two product services that used to ask the scheduler "may I run"
 *       now ask nothing: with one process per deployment directory that question has one answer for the
 *       lifetime of the process.</li>
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class WorkbenchConfiguration {

    /** Holds the installation admission lock before any Workflow reader/writer is wired. */
    @Bean(destroyMethod = "close")
    FormatStartup workflowFormatStartup(JdbcTemplate jdbc, SchemaReady ready,
            org.springframework.core.env.Environment environment) throws java.io.IOException {
        String config = environment.getProperty("agentsmaster.workflow.format-maintenance.config");
        if (config == null) {
            WorkflowFormatMaintenance.requireUnmaintained(jdbc);
            return new FormatStartup(WorkflowWriterContext.bootstrap(jdbc), null);
        }
        var installed = WorkflowFormatMaintenance.Config.load(java.nio.file.Path.of(config));
        var admission = WorkflowFormatMaintenance.open(jdbc, installed);
        return new FormatStartup(admission.writer(), admission);
    }

    @Bean
    WorkflowWriterContext workflowWriterContext(FormatStartup startup) {
        return startup.writer();
    }

    record FormatStartup(WorkflowWriterContext writer, WorkflowFormatMaintenance.Admission admission)
            implements AutoCloseable {
        @Override public void close() throws java.io.IOException {
            if (admission != null) admission.close();
        }
    }

    @Bean
    OrdinarySourceRepository ordinarySourceRepository(JdbcTemplate jdbc, SchemaReady ready) {
        return new OrdinarySourceRepository(jdbc);
    }

    /**
     * One process per deployment directory (T1.4, design §3.4). Required.
     *
     * <p>The directory is the <em>stable deployment root</em> — {@code /srv/agentsmaster} — never the
     * versioned {@code current} symlink or a {@code releases/<id>} directory: a lock on a path that is
     * replaced by the next release would stop protecting the deployment exactly when it changes. A
     * missing value is a configuration error rather than "no lock", because two executors reading one
     * database would both dispatch the same queued run.
     *
     * <p>It is a declared dependency of the lifecycle runner, so it is acquired before the startup sweep,
     * the import recovery or the queue can do anything.
     */
    @Bean(destroyMethod = "close")
    DeploymentLock deploymentLock(@Value("${agentsmaster.deployment.dir:}") String directory) {
        return DeploymentLock.acquire(deploymentRoot(directory));
    }

    /**
     * The stable deployment root, or a startup error. Exposed so the refusal is testable without a
     * database, a context or a second JVM.
     */
    static java.nio.file.Path deploymentRoot(String directory) {
        if (directory == null || directory.isBlank()) {
            throw new IllegalStateException("agentsmaster.deployment.dir is required: it is the stable "
                + "deployment root the process lock lives in (for example /srv/agentsmaster), never the "
                + "current release link or a releases/<id> directory");
        }
        java.nio.file.Path root = java.nio.file.Path.of(directory).toAbsolutePath().normalize();
        String name = root.getFileName() == null ? "" : root.getFileName().toString();
        java.nio.file.Path parent = root.getParent();
        String parentName = parent == null || parent.getFileName() == null ? "" : parent.getFileName().toString();
        if (name.equals("current") || parentName.equals("releases")) {
            throw new IllegalStateException("agentsmaster.deployment.dir must be the stable deployment root, "
                + "not a versioned directory: " + root + " is replaced by the next release, so a lock "
                + "there would not keep one process per deployment");
        }
        return root;
    }

    /** Schema and the deployment lock precede actual PID1 identity capture and gate startup. */
    @Bean
    ContainerRuntimeContext containerRuntimeContext(javax.sql.DataSource source, JdbcTemplate jdbc, SchemaReady ready, DeploymentLock lock, FormatStartup format,
            @Value("${agentsmaster.process.supervisor:}") String requested,
            @Value("${agentsmaster.container.install-config:}") String installConfig) {
        var launch=format.admission()==null?null:format.admission().launch();
        if ("container".equals(requested == null ? "" : requested.trim())) {
            var runtime=ContainerRuntimeContext.start(installConfig,source,launch);
            if(format.admission()!=null) format.admission().recheckAfterContainerStartup(jdbc);
            return runtime;
        }
        if(launch!=null) throw new IllegalStateException("FORMAT_COMPOSE_CONTAINER_REQUIRED");
        return ContainerRuntimeContext.disabled();
    }

    /**
     * How a run's process group is created (T1.3): the account's user manager in production, a plain
     * child process on a workstation.
     *
     * <p>The choice defaults to the platform rather than to a property, because the wrong default is
     * loud: {@code systemd-run} is simply absent on Windows, and a developer who has to set a property
     * before any task runs would rightly call that a regression. On Linux the production path is the
     * default, and an operator overrides it with {@code agentsmaster.process.supervisor=local}.
     */
    @Bean
    ProcessSupervisor processSupervisor(
            @Value("${agentsmaster.process.supervisor:}") String requested,
            @Value("${agentsmaster.systemd.binds-to:mc-web.service}") String bindsTo, ContainerRuntimeContext container) {
        String kind = requested == null || requested.isBlank() ? defaultSupervisor() : requested.trim();
        return switch (kind) {
            case "container" -> container.supervisor();
            case "local" -> new LocalProcessSupervisor();
            case "systemd" -> new SystemdProcessSupervisor(bindsTo);
            default -> throw new IllegalArgumentException(
                "agentsmaster.process.supervisor must be local, systemd or container, not " + kind);
        };
    }

    private static String defaultSupervisor() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win") ? "local" : "systemd";
    }

    @Bean(destroyMethod = "close")
    ServerStatusService serverStatusService(ServerStatusRepository serverStatusRepository,
            @Value("${agentsmaster.status.volumes:workspace:/srv/agentsmaster}") String volumes) {
        return new ServerStatusService(new ServerStatusService.HostProbe(ServerStatusService.parseVolumes(volumes)),
            serverStatusRepository::write);
    }

    /**
     * The changes panel's reader: a conversation resolves to its project directory and git is read there.
     *
     * <p>Status is reused for one second, which absorbs a panel poll without hiding a write the agent just
     * made; a patch is never cached, because a stale diff is worse than a fresh read.
     */
    @Bean
    ProjectGitService projectGitService(ConversationRepository conversations, ProjectRepository projects) {
        return new ProjectGitService(new ConversationDirectories(conversations, projects));
    }

    @Bean
    dev.agentsmaster.web.files.ProjectFilesService projectFilesService(
            ConversationRepository conversations, ProjectRepository projects) {
        return new dev.agentsmaster.web.files.ProjectFilesService(new ConversationDirectories(conversations, projects));
    }

    /**
     * The installed agent CLIs (T1.7): a provider supplies a descriptor, an argv and a driver, and
     * nothing here names a vendor. Which one a run uses is a column on the run, not a branch in a caller.
     */
    @Bean CodexProvider codexProvider(ContainerRuntimeContext container) { return new CodexProvider(container.enabled()); }

    @Bean AcpProvider acpProvider() { return new AcpProvider(); }

    /**
     * DeepSeek Harness over the pinned ACP profile (B2–B4).
     *
     * <p>It declares no product approval mode and no native template: the pinned dialect has no approval or
     * sandbox surface, so a mode is inherited from the deployment's own DSH configuration and is never
     * claimed by this workbench. An explicit mode is refused at admission instead of being frozen as null.
     */
    @Bean DshProvider dshProvider() { return new DshProvider(); }

    @Bean ProviderRegistry providerRegistry(CodexProvider codex, AcpProvider acp, DshProvider dsh) {
        return new ProviderRegistry(List.of(codex, acp, dsh));
    }

    /**
     * Pre-first-message capability discovery (T1): the console asks what a CLI offers before any turn
     * exists, instead of waiting for a run to write the first catalogue.
     *
     * <p>The probe is the real one — same launch spec and driver a run uses, no prompt — and the store is
     * the three reads the service is allowed to make. It is a destroy-method bean because closing it stops
     * every in-flight probe, and a probe outliving the application would leave a CLI attached to a project
     * directory that nothing owns any more.
     */
    @Bean(destroyMethod = "close")
    ProviderCatalogDiscoveryService providerCatalogDiscoveryService(
            dev.agentsmaster.persistence.ProviderCatalogRepository catalogs,
            ProjectRepository projects, TaskRunRepository runs, ProviderRegistry providers,
            ProcessSupervisor supervisor, ContainerRuntimeContext container) {
        return new ProviderCatalogDiscoveryService(
            ProviderCatalogDiscoveryService.CatalogStore.jdbc(catalogs, projects, runs),
            new ProcessCatalogProbe(providers, supervisor, container::admissionAllowed,
                container::catalogProbeKnownBlocked), Clock.systemUTC());
    }

    @Bean dev.agentsmaster.persistence.uqueued.CurrentExecutionRepository currentExecutionRepository(JdbcTemplate jdbc){
        return new dev.agentsmaster.persistence.uqueued.CurrentExecutionRepository(jdbc);
    }
    @Bean dev.agentsmaster.persistence.uqueued.FixedQueuedRecordVerifier fixedQueuedRecordVerifier(JdbcTemplate jdbc,
            @Value("${agentsmaster.u-queued.records-dir:}") String records,
            @Value("${agentsmaster.u-queued.index-sha256:}") String indexSha,
            @Value("${agentsmaster.u-queued.custodian-id:}") String custodian,
            @Value("${agentsmaster.attachments.dir:}") String attachments){
        return new dev.agentsmaster.persistence.uqueued.FixedQueuedRecordVerifier(jdbc,attachmentRoot(records),indexSha,custodian,attachmentRoot(attachments));
    }
    @Bean dev.agentsmaster.runner.uqueued.CurrentExecutionService currentExecutionService(JdbcTemplate jdbc,
            dev.agentsmaster.persistence.uqueued.CurrentExecutionRepository repository,
            dev.agentsmaster.persistence.uqueued.FixedQueuedRecordVerifier verifier,
            org.springframework.transaction.support.TransactionTemplate transactions,RunControlGate gate,ProviderRegistry providers,
            @Value("${agentsmaster.u-queued.enabled:false}") boolean enabled){
        return new dev.agentsmaster.runner.uqueued.CurrentExecutionService(jdbc,repository,verifier,transactions,gate,providers,enabled);
    }

    /** Which driver owns which live run; the delivery half of a decision (T1.8). */
    @Bean LiveDrivers liveDrivers() { return new LiveDrivers(); }

    /** One gate per JVM: dispatcher, stop and every terminal write re-read under the same run lock. */
    @Bean RunControlGate runControlGate() { return new RunControlGate(); }

    /**
     * The retry owner for claimed runs whose ending or stop fact is not durable. The queue's wake is
     * bound after the executor exists, which keeps the bean graph acyclic.
     */
    @Bean RunCleanupService runCleanupService(TaskRunRepository runs, RunJournal journal,
            ProcessSupervisor supervisor, RunControlGate gate, ContainerRuntimeContext container,
            LiveDrivers drivers) {
        // The same cleanup owner; the driver lookup only lets one bounded native session close happen
        // before the supervisor stop budget is spent.
        return new RunCleanupService(RunCleanupService.Store.of(runs, journal), supervisor, gate, () -> {},
            container::neverSubmitted, drivers::find);
    }

    /**
     * One decision path: the claim and the single native write happen under the shared run gate, and an
     * unproven delivery hands the run to the cleanup service instead of leaving the CLI waiting.
     */
    @Bean DecisionService decisionService(DecisionRepository decisions, LiveDrivers drivers,
            RunControlGate gate, RunCleanupService cleanup,dev.agentsmaster.runner.uqueued.CurrentExecutionService currentExecution,dev.agentsmaster.runner.workflow.WorkflowDispatchService workflow) {
        return new DecisionService(new JdbcDecisions(decisions), drivers.delivery(), gate,
            new DecisionService.Cleanup() {
                @Override public void register(UUID runId, String nativeOutcome) {
                    // Inside the gate: only the registration, never the stop budget. The delivery already
                    // failed, so this ending must not wait for the executor to report.
                    cleanup.registerEnding(runId,
                        new SettlementIntent(RunEndReason.UNKNOWN, nativeOutcome, null),
                        RunCleanupService.ProcessKnowledge.MUST_PROVE_STOP);
                }

                @Override public void retry(UUID runId) { cleanup.retryNow(runId); }
            },runId->{if(drivers.currentExecution(runId).isPresent())currentExecution.decisionDelivered(runId);drivers.managedExecution(runId).ifPresent(workflow::decisionDelivered);},
            runId->currentExecution.canAnswer(runId,drivers.currentExecution(runId).orElse(null))&&workflow.canAnswer(runId,drivers.managedExecution(runId).orElse(null)));
    }

    /**
     * The durable queue (T1.4): the {@code QUEUED} rows of {@code task_run}, read on demand.
     *
     * <p>There is no in-memory copy to keep in sync, so a restart needs no replay log — only the explicit
     * "continue" that {@link WorkbenchLifecycle} decides on.
     */
    @Bean JdbcRunQueue runQueue(JdbcTemplate jdbc, TaskRunRepository runs,
            org.springframework.transaction.support.TransactionTemplate transactions, ContainerRuntimeContext container,dev.agentsmaster.runner.uqueued.CurrentExecutionService currentExecution) {
        return new JdbcRunQueue(jdbc, runs, transactions, container.claimGuard(),currentExecution);
    }

    /**
     * The one path from a queued row to a running CLI (T1.10).
     *
     * <p>The clock is injected so a test can decide what "now" is; production uses the system clock,
     * because the run's timestamps are the user's timestamps.
     *
     * <p>The attachment root is the same deployment value the upload service stores under. It is passed as
     * the raw property and resolved here, so a deployment without it starts normally and refuses only the
     * turns that actually carry files (`attachment_root_unconfigured`) instead of refusing to boot.
     */
    @Bean RunDispatcher runDispatcher(TaskRunRepository runs, ProjectRepository projects,
            ConversationRepository conversations, RunJournal journal,
            DecisionRepository decisions, ProviderRegistry providers, ProcessSupervisor supervisor,
            LiveDrivers drivers, RunControlGate gate, RunCleanupService cleanup,
            AttachmentRepository attachmentReferences,
            @Value("${agentsmaster.attachments.dir:}") String attachmentDirectory,dev.agentsmaster.runner.uqueued.CurrentExecutionService currentExecution) {
        return new RunDispatcher(runs, projects, conversations, journal, decisions, providers, supervisor,
            drivers, Clock.systemUTC(), gate, cleanup, attachmentReferences,
            attachmentRoot(attachmentDirectory),currentExecution);
    }

    /** The configured root as an absolute normalized path, or null when the deployment named none. */
    static Path attachmentRoot(String directory) {
        if (directory == null || directory.isBlank()) return null;
        return Path.of(directory).toAbsolutePath().normalize();
    }

    @Bean RunStopService runStopService(TaskRunRepository runs, LiveDrivers drivers, RunControlGate gate,
            RunCleanupService cleanup) {
        return new RunStopService(runs, drivers, gate, cleanup);
    }

    /** One live run per conversation, four business runs globally by default; the ordering rules live in the executor. */
    @Bean(destroyMethod = "close")
    ProjectQueueExecutor projectQueueExecutor(JdbcRunQueue queue, RunDispatcher dispatcher,
            RunCleanupService cleanup, RunControlGate gate, ContainerRuntimeContext container,
            dev.agentsmaster.runner.uqueued.CurrentExecutionService currentExecution,dev.agentsmaster.runner.workflow.WorkflowDispatchService workflow,TaskRunRepository runs,
            @Value("${agentsmaster.runner.max-active-tasks:4}") int limit) {
        var executor = new ProjectQueueExecutor(queue, dispatcher, limit, entry -> {
            if(entry.managedExecution()!=null){if(!workflow.own(entry))return;}
            else if(runs.requiresManagedExecutionHandle(entry.runId()))return;
            if(entry.currentExecution()!=null){if(!currentExecution.tryOwnDispatch(entry))return;}
            else if(currentExecution.requiresHandle(entry.runId()))return;
            var intent = new SettlementIntent(RunEndReason.FAILED, "worker_rejected", null);
            // The handler never ran: this JVM submitted nothing, and the same gate excludes a late launch.
            gate.withRun(entry.runId(), () -> {
                cleanup.proveNeverLaunched(entry.runId(), intent);
                return null;
            });
            cleanup.finish(entry.runId(), intent, ProcessKnowledge.NEVER_LAUNCHED);
        }, container::admissionAllowed);
        cleanup.wakeWith(executor::wake);
        currentExecution.inventoryWith(executor::ready);workflow.inventoryWith(executor::ready);
        return executor;
    }

    /**
     * The low-frequency sweep for "committed but never woken" plus the cleanup retry tick, and the one
     * retry of a startup inventory that could not be read. The inventory edge is bound by the lifecycle,
     * which needs the scan and is needed by it.
     */
    @Bean(destroyMethod = "close")
    QueueRecoveryScanner queueRecoveryScanner(JdbcRunQueue queue, ProjectQueueExecutor executor,
            RunCleanupService cleanup,dev.agentsmaster.runner.uqueued.CurrentExecutionService currentExecution,dev.agentsmaster.runner.workflow.WorkflowDispatchService workflow) {
        return new QueueRecoveryScanner(queue, executor, QueueRecoveryScanner.DEFAULT_INTERVAL,
            ()->{try{currentExecution.recover(cleanup);workflow.recover(cleanup);}finally{cleanup.retryPending();}});
    }

    /** What the previous process left behind (T1.9): release the absent, interrupt the unsettled. */
    @Bean StartupReaper startupReaper(TaskRunRepository runs, RunJournal journal, ProcessSupervisor supervisor) {
        return new StartupReaper(new TaskRunFacts(runs, journal), supervisor);
    }

    /**
     * The startup order, which is the whole reason this is a bean and not a side effect of another one.
     *
     * <p>The parameters are the order: {@code DeploymentLock} forces the one-process-per-deployment lock
     * before anything else in this runner can act, and {@code SchemaReady} forces the schema gate to
     * resolve before any of this runs, so a mismatched database fails the boot instead of becoming a queue
     * that reads columns which do not exist. The queue still starts paused: this runner never resumes it.
     */
    @Bean
    ApplicationRunner workbenchLifecycle(ProjectQueueExecutor queue, QueueRecoveryScanner scanner,
            StartupReaper reaper, RunCleanupService cleanup, ServerStatusService status,
            ProjectImportService imports, DeploymentLock lock, SchemaReady ready,
            @Value("${agentsmaster.runner.drain:false}") boolean drain) {
        var boot = new WorkbenchLifecycle.Boot() {
            @Override public void recoverImports() {
                var log = System.getLogger(WorkbenchLifecycle.class.getName());
                try {
                    var report = imports.recover();
                    log.log(System.Logger.Level.INFO, "Import recovery: registered=" + report.registered()
                        + " interrupted=" + report.interrupted());
                } catch (RuntimeException importRecoveryFailed) {
                    log.log(System.Logger.Level.WARNING,
                        "Import recovery failed; the operations stay as they are", importRecoveryFailed);
                }
            }

            @Override public void startStatus() { status.start(); }
        };
        return args -> new WorkbenchLifecycle(queue, scanner, reaper, cleanup::registerStartup, boot, drain).start();
    }

    /**
     * The conversation page's one read (design §6.4): runs, timeline and open questions observed in a
     * single read-only {@code REPEATABLE_READ} transaction, so the page never renders a mix of moments.
     *
     * <p>The two attachment repositories are passed in because the timeline renders the files of a sent
     * message: the references come from the run, and the upload row supplies the id a client may address.
     */
    @Bean ConversationSnapshotReader conversationSnapshotReader(ConversationRepository conversations,
            ProjectRepository projects, TaskRunRepository runs, MessageRepository messages,
            DecisionRepository decisions, AttachmentRepository attachmentReferences,
            AttachmentUploadRepository attachmentUploads,
            dev.agentsmaster.persistence.RunEventRepository runEvents,
            org.springframework.transaction.PlatformTransactionManager transactions) {
        return new ConversationSnapshotReader(conversations, projects, runs, messages, decisions,
            attachmentReferences, attachmentUploads, runEvents, transactions);
    }

    /**
     * Git URL import (card T2.3). The projects directory is the only configuration: without it the
     * service refuses to start an import rather than guessing where a clone would live.
     */
    @Bean(destroyMethod = "close")
    ProjectImportService projectImportService(JdbcTemplate jdbc, javax.sql.DataSource dataSource,
            ImportOperationRepository operations, ProjectRepository projects,
            ConversationRepository conversations, ProviderRegistry providers,
            dev.agentsmaster.persistence.workflow.authority.HostSessionAuthority hostSessionAuthority,
            @Value("${agentsmaster.projects.dir:}") String directory,
            @Value("${agentsmaster.git.executable:git}") String git) {
        java.nio.file.Path root = directory == null || directory.isBlank()
            ? null
            : java.nio.file.Path.of(directory).toAbsolutePath().normalize();
        return new ProjectImportService(jdbc, dataSource, operations, projects, conversations, providers, root, git,
            hostSessionAuthority);
    }

    /**
     * Where uploaded files live (production issue 3). A blank directory is not "the working directory":
     * {@link AttachmentStorage} answers 503 for every upload, read and delete instead, so a deployment
     * that forgot the property fails visibly rather than writing user files somewhere unowned.
     */
    @Bean AttachmentStorage attachmentStorage(@Value("${agentsmaster.attachments.dir:}") String directory) {
        return new AttachmentStorage(directory);
    }

    /**
     * The draft upload service. The clock is injected rather than read inside, so a test can decide what
     * "24 hours from now" means; production uses the system clock because a draft's expiry is the user's
     * own wall clock.
     */
    @Bean AttachmentService attachmentService(AttachmentUploadRepository uploads,
            ConversationRepository conversations, AttachmentStorage storage,
            org.springframework.transaction.support.TransactionTemplate transactions) {
        return new AttachmentService(uploads, conversations, storage, transactions, Clock.systemUTC());
    }
}
