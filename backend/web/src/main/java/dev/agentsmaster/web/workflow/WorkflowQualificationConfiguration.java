package dev.agentsmaster.web.workflow;

import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.RunJournal;
import dev.agentsmaster.persistence.workflow.qualification.IndependentCoreEvidence;
import dev.agentsmaster.persistence.workflow.qualification.ProfileQualificationRepository;
import dev.agentsmaster.runner.run.RunDispatcher;
import dev.agentsmaster.runner.workflow.qualification.HostQualificationProvider;
import dev.agentsmaster.runner.workflow.qualification.ProfileQualificationProbe;
import dev.agentsmaster.runtime.process.ProcessSupervisor;
import dev.agentsmaster.runtime.provider.ProviderRegistry;
import java.nio.file.Path;
import java.util.UUID;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/** No startup submit or install. Unconfigured/missing evidence is reported by the real implementation. */
@Configuration(proxyBeanMethods=false)
public class WorkflowQualificationConfiguration {
    @Bean IndependentCoreEvidence workflowIndependentCoreEvidence(
            @Value("${agentsmaster.workflow.qualification.review-file:}") String file,
            @Value("${agentsmaster.workflow.qualification.review-sha256:}") String sha,
            @Value("${agentsmaster.workflow.qualification.reviewer-id:}") String reviewer) {
        return new IndependentCoreEvidence(new IndependentCoreEvidence.Input(file.isBlank()?null:Path.of(file),sha,reviewer));
    }
    @Bean ProfileQualificationRepository profileQualificationRepository(JdbcTemplate jdbc,TransactionTemplate transactions,
            IndependentCoreEvidence evidence) {return new ProfileQualificationRepository(jdbc,transactions,evidence);}
    @Bean HostQualificationProvider hostQualificationProvider(ProfileQualificationRepository repository,ProjectRepository projects,
            ProviderRegistry providers,ProcessSupervisor supervisor,
            @Value("${agentsmaster.workflow.qualification.native-home:}") String home) {
        return new HostQualificationProvider(repository,projects,providers,supervisor,home.isBlank()?null:Path.of(home),
            WorkflowCommandConfiguration.class,WorkflowReadService.class,RunDispatcher.class,RunJournal.class,
            dev.agentsmaster.adapter_api.driver.AgentDriver.class,dev.agentsmaster.runtime.process.ProcessSupervisor.class,
            dev.agentsmaster.domain.RunEndReason.class);
    }
    @Bean ProfileQualificationProbe profileQualificationProbe(HostQualificationProvider current,ProfileQualificationRepository repository) {
        return new ProfileQualificationProbe(current,repository);
    }
}
