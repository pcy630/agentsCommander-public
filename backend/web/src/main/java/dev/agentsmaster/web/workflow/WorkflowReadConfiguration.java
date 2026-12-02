package dev.agentsmaster.web.workflow;

import dev.agentsmaster.persistence.workflow.WorkflowFormatGateRepository;
import dev.agentsmaster.persistence.workflow.WorkflowProjectRepository;
import dev.agentsmaster.persistence.workflow.WorkflowReadRepository;
import dev.agentsmaster.persistence.workflow.WorkflowWriterContext;
import dev.agentsmaster.persistence.workflow.authority.HostSessionAuthority;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * BE-110 read-only wiring. Use the independently bootstrapped installation identity; an explicit
 * configured host must match it. This does not confer execution qualification or writer capability.
 */
@Configuration(proxyBeanMethods = false)
public class WorkflowReadConfiguration {
    @Bean
    public WorkflowProjectRepository workflowProjectRepository(JdbcTemplate jdbc, TransactionTemplate transactions,
            HostSessionAuthority authority, WorkflowFormatGateRepository gates, WorkflowWriterContext writer) {
        return new WorkflowProjectRepository(jdbc, transactions, authority, gates, writer);
    }

    @Bean
    public WorkflowReadRepository workflowReadRepository(JdbcTemplate jdbc, PlatformTransactionManager manager) {
        return new WorkflowReadRepository(jdbc, manager);
    }

    @Bean
    public WorkflowReadService workflowReadService(WorkflowReadRepository repository,
                                                    WorkflowCommandConfiguration.Policy policy,
                                                    dev.agentsmaster.persistence.workflow.WorkflowWriterContext installation,
                                                    @Value("${agentsmaster.workflow.host-id:}") String hostId,
                                                    @Value("${agentsmaster.workflow.read-cursor-ttl-seconds:300}") long ttlSeconds) {
        String actualHost=installation.hostId().toString();
        if(!hostId.isBlank() && !installation.hostId().equals(java.util.UUID.fromString(hostId)))
            throw new IllegalStateException("READINESS_INSTALLATION_MISMATCH");
        return new WorkflowReadService(repository, policy, Clock.systemUTC(), actualHost, ttlSeconds);
    }
}
