package dev.agentsmaster.web;

import dev.agentsmaster.adapter_api.TaskStateCodec;
import dev.agentsmaster.persistence.*;
import dev.agentsmaster.persistence.release.SchemaReady;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import tools.jackson.databind.DeserializationFeature;

@Configuration(proxyBeanMethods = false)
public class PersistenceConfiguration {
    @Bean public TransactionTemplate commandTransactions(PlatformTransactionManager manager) { return new TransactionTemplate(manager); }
    @Bean public CommandRepository commandRepository(JdbcTemplate jdbc, TransactionTemplate transactions, EventWriter events, SchemaReady ready) { return new CommandRepository(jdbc, transactions, events); }
    // New core (V19-V21). One bean per table, no cross-table transaction method: the caller owns the
    // transaction, which is what lets RunJournal (T1.5) write run + event + decision atomically.
    @Bean public ProjectRepository projectRepository(JdbcTemplate jdbc) { return new ProjectRepository(jdbc); }
    @Bean public ConversationRepository conversationRepository(JdbcTemplate jdbc) { return new ConversationRepository(jdbc); }
    @Bean public TaskRunRepository taskRunRepository(JdbcTemplate jdbc) { return new TaskRunRepository(jdbc); }
    @Bean public DecisionRepository decisionRepository(JdbcTemplate jdbc) { return new DecisionRepository(jdbc); }
    @Bean public RunEventRepository runEventRepository(JdbcTemplate jdbc) { return new RunEventRepository(jdbc); }
    @Bean public MessageRepository messageRepository(JdbcTemplate jdbc) { return new MessageRepository(jdbc); }
    @Bean public ImportOperationRepository importOperationRepository(JdbcTemplate jdbc) { return new ImportOperationRepository(jdbc); }
    @Bean public AttachmentRepository attachmentRepository(JdbcTemplate jdbc) { return new AttachmentRepository(jdbc); }
    /** V30 drafts: the upload row the next admission binds and the sweeper expires (production issue 3). */
    @Bean public AttachmentUploadRepository attachmentUploadRepository(JdbcTemplate jdbc) { return new AttachmentUploadRepository(jdbc); }
    @Bean public TaskRepository taskRepository(JdbcTemplate jdbc) { return new TaskRepository(jdbc); }
    /** The single writer of run identity, delivery evidence, terminal state and event revisions (T1.5). */
    @Bean public RunJournal runJournal(JdbcTemplate jdbc, TransactionTemplate transactions, ContainerRuntimeContext container) {
        return new RunJournal(jdbc, transactions, container::catalogProbeKnownBlocked);
    }
    @Bean public TranscriptRepository transcriptRepository(JdbcTemplate jdbc,PlatformTransactionManager manager){return new TranscriptRepository(jdbc,manager);}
    @Bean public WorkspaceRepository workspaceRepository(JdbcTemplate jdbc, TransactionTemplate transactions) { return new WorkspaceRepository(jdbc, transactions); }
    @Bean public ArtifactRepository artifactRepository(JdbcTemplate jdbc, TransactionTemplate transactions) { return new ArtifactRepository(jdbc, transactions); }
    @Bean public WorkspaceAvailabilityRepository workspaceAvailabilityRepository(JdbcTemplate jdbc, TransactionTemplate transactions) { return new WorkspaceAvailabilityRepository(jdbc, transactions); }
    @Bean public WorkspaceInspectionRepository workspaceInspectionRepository(JdbcTemplate jdbc, TransactionTemplate transactions) { return new WorkspaceInspectionRepository(jdbc, transactions); }
    @Bean public ServerStatusRepository serverStatusRepository(JdbcTemplate jdbc, TransactionTemplate transactions) { return new ServerStatusRepository(jdbc, transactions); }
    @Bean public ProjectOperationRepository projectOperationRepository(JdbcTemplate jdbc, TransactionTemplate transactions) { return new ProjectOperationRepository(jdbc, transactions); }
    /**
     * V28 {@code provider_model_catalog}: what a provider's own protocol said it can run. RunJournal writes
     * it after a session is observed; the provider and conversation controllers read it. Both take it as a
     * constructor parameter, so a missing bean here stops the console from starting at all.
     */
    @Bean public ProviderCatalogRepository providerCatalogRepository(JdbcTemplate jdbc) { return new ProviderCatalogRepository(jdbc); }
    @Bean public DiffPageReader diffPageReader(JdbcTemplate jdbc, ArtifactRepository artifacts) { return new DiffPageReader(artifacts, jdbc); }
    @Bean(name="businessSessionRepository") public SessionRepository sessionRepository(JdbcTemplate jdbc, TransactionTemplate transactions, SchemaReady ready) { return new SessionRepository(jdbc, transactions); }
    @Bean public EventWriter eventWriter(JdbcTemplate jdbc, SchemaReady ready) { return new JdbcEventWriter(jdbc); }
    @Bean public EventReader eventReader(JdbcTemplate jdbc, PlatformTransactionManager manager) { return new JdbcEventReader(jdbc, manager); }
    @Bean public SnapshotRepository snapshotRepository(JdbcTemplate jdbc, PlatformTransactionManager manager) { return new SnapshotRepository(jdbc, manager); }
    @Bean public PendingRequestRepository pendingRequestRepository(JdbcTemplate jdbc,TransactionTemplate transactions,EventWriter events){return new PendingRequestRepository(jdbc,transactions,events);}
    @Bean public JsonMapperBuilderCustomizer taskStateJson() {
        return builder -> builder.addModule(TaskStateCodec.module()).enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    }
}
