package dev.agentsmaster.web.workflow;
import dev.agentsmaster.persistence.workflow.*;
import dev.agentsmaster.persistence.workflow.authority.*;
import dev.agentsmaster.persistence.workflow.qualification.*;
import dev.agentsmaster.runner.workflow.WorkflowExecutionPreparation;
import dev.agentsmaster.runner.workflow.qualification.*;
import java.nio.file.Path;
import org.springframework.context.annotation.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
/** Actual producer and aggregate consumers. No startup probe, native submit or writer enable. */
@Configuration(proxyBeanMethods=false)
public class WorkflowVerticalConfiguration {
    @Bean ManagedExecutionRepository managedExecutionRepository(JdbcTemplate jdbc,TransactionTemplate tx,WorkflowFormatGateRepository gates,WorkflowWriterContext writer,WorkflowExecutionProjection projection){return new ManagedExecutionRepository(jdbc,tx,gates,writer,projection);}
    @Bean dev.agentsmaster.runner.workflow.ManagedClaimAuthorizer managedClaimAuthorizer(JdbcTemplate jdbc,ManagedExecutionRepository repository,HostQualificationProvider host,ProfileQualificationRepository qualification,WorkflowWorkspacePreparation workspaces){return new dev.agentsmaster.runner.workflow.ManagedClaimAuthorizer(jdbc,repository,host,qualification,workspaces);}
    @Bean dev.agentsmaster.runner.workflow.ManagedRunAdmissionBridge managedRunAdmissionBridge(dev.agentsmaster.persistence.RunJournal journal,ManagedExecutionRepository repository){return new dev.agentsmaster.runner.workflow.ManagedRunAdmissionBridge(journal,repository);}
    @Bean dev.agentsmaster.runner.workflow.RunTerminalConsumer runTerminalConsumer(JdbcTemplate jdbc,TransactionTemplate tx,WorkflowFormatGateRepository gates,WorkflowWriterContext writer,WorkflowWorkspacePreparation workspaces,WorkflowExecutionProjection projection){return new dev.agentsmaster.runner.workflow.RunTerminalConsumer(jdbc,tx,gates,writer,workspaces,projection);}
    @Bean dev.agentsmaster.runner.workflow.WorkflowControlProcessor workflowControlProcessor(JdbcTemplate jdbc,TransactionTemplate tx,WorkflowMailboxStore mailbox,WorkflowFormatGateRepository gates,WorkflowWriterContext writer,WorkflowExecutionProjection projection,dev.agentsmaster.runner.run.RunStopService stops,dev.agentsmaster.runner.run.RunCleanupService cleanup){return new dev.agentsmaster.runner.workflow.WorkflowControlProcessor(jdbc,tx,mailbox,gates,writer,projection,stops,cleanup);}
    @Bean(destroyMethod="close") dev.agentsmaster.runner.workflow.WorkflowDispatchService workflowDispatchService(JdbcTemplate jdbc,ManagedExecutionRepository repository,HostQualificationProvider host,ProfileQualificationRepository qualification,WorkflowWorkspacePreparation workspaces,WorkflowMailboxStore mailbox,dev.agentsmaster.runner.workflow.ManagedRunAdmissionBridge admission,dev.agentsmaster.runner.workflow.ManagedClaimAuthorizer claims,dev.agentsmaster.runner.workflow.RunTerminalConsumer terminal,dev.agentsmaster.runner.workflow.WorkflowControlProcessor controls,dev.agentsmaster.runner.queue.JdbcRunQueue queue,dev.agentsmaster.runner.run.RunDispatcher dispatcher,WorkflowExecutionPreparation preparation,@Value("${agentsmaster.workflow.enabled:false}")boolean enabled){return new dev.agentsmaster.runner.workflow.WorkflowDispatchService(jdbc,repository,host,qualification,workspaces,mailbox,admission,claims,terminal,controls,queue,dispatcher,preparation,enabled);}
    @Bean WorkflowWorkspacePreparation workflowWorkspacePreparation(JdbcTemplate jdbc,@Value("${agentsmaster.workflow.workspaces-root:}")String root,@Value("${agentsmaster.git:git}")String git){return new WorkflowWorkspacePreparation(jdbc,root.isBlank()?null:Path.of(root).toAbsolutePath().normalize(),git);}
    @Bean WorkflowCandidateStore workflowCandidateStore(JdbcTemplate jdbc,WorkflowWorkspacePreparation workspaces,
        @Value("${agentsmaster.git:git}") String git) {
        return new WorkflowCandidateStore(jdbc,workspaces,git);
    }
    @Bean WorkflowQualityCommands workflowQualityCommands(JdbcTemplate jdbc,WorkflowCandidateStore candidates,
        WorkflowExecutionProjection projection) {
        return new WorkflowQualityCommands(jdbc,candidates,projection);
    }
    @Bean WorkflowProfilePreparation workflowProfilePreparation(){return new WorkflowProfilePreparation();}
    @Bean WorkflowExecutionProjection workflowExecutionProjection(JdbcTemplate jdbc){return new WorkflowExecutionProjection(jdbc);}
    @Bean SingleDeveloperTemplateService singleDeveloperTemplateService(JdbcTemplate jdbc,WorkflowWorkspacePreparation workspace,WorkflowExecutionProjection projection){return new SingleDeveloperTemplateService(jdbc,workspace,projection);}
    @Bean WorkflowLockedProfileAuthorization workflowLockedProfileAuthorization(JdbcTemplate jdbc,HostQualificationProvider current,ProfileQualificationRepository repository,WorkflowWorkspacePreparation workspace,SingleDeveloperTemplateService template){return new WorkflowLockedProfileAuthorization(jdbc,current,repository,workspace,template);}
    @Bean WorkflowExecutionPreparation workflowExecutionPreparation(JdbcTemplate jdbc,TransactionTemplate tx,HostSessionAuthority authority,WorkflowFormatGateRepository gates,WorkflowWriterContext writer,WorkflowProfilePreparation profiles,WorkflowWorkspacePreparation workspaces,HostQualificationProvider host,ProfileQualificationRepository repository,ProfileQualificationProbe probes,@Value("${agentsmaster.workflow.profile-input-file:}")String profile,@Value("${agentsmaster.workflow.profile-input-sha256:}")String sha){return new WorkflowExecutionPreparation(jdbc,tx,authority,gates,writer,profiles,workspaces,host,repository,probes,profile.isBlank()?null:Path.of(profile),sha);}
}
