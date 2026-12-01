package dev.agentsmaster.web.workflow;

import dev.agentsmaster.persistence.workflow.WorkflowFormatGateRepository;
import dev.agentsmaster.persistence.workflow.WorkflowMailboxStore;
import dev.agentsmaster.persistence.workflow.WorkflowWriterContext;
import dev.agentsmaster.persistence.workflow.authority.HostSessionAuthority;
import dev.agentsmaster.persistence.workflow.WorkflowInboxCapacity;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/** The feature remains unqualified until BE-004/103/108 provide their real Host gates. */
@Configuration(proxyBeanMethods=false)
public class WorkflowCommandConfiguration {
    public interface Policy {
        WorkflowMailboxStore.HostPolicy current();
        /** DRAFT registration is separate from execution Q. Unknown implementations fail closed. */
        default WorkflowMailboxStore.RegistrationPolicy registration() {
            return new WorkflowMailboxStore.RegistrationPolicy(false);
        }
        default WorkflowMailboxStore.HostPolicy forProfile(java.util.UUID profile){return current();}
        default WorkflowMailboxStore.HostPolicy forWorkflow(java.util.UUID project,java.util.UUID workflow){return current();}
        default WorkflowMailboxStore.PostPolicy forWorkflowPost(java.util.UUID project,java.util.UUID workflow){return new WorkflowMailboxStore.PostPolicy(forWorkflow(project,workflow),null);}
        default boolean featureEnabled() { return current().featureEnabled(); }
        default dev.agentsmaster.persistence.workflow.qualification.QualificationDecision qualification() {
            return new dev.agentsmaster.persistence.workflow.qualification.QualificationDecision(
                dev.agentsmaster.persistence.workflow.qualification.QualificationDecision.Status.UNVERIFIED,
                java.util.List.of("CAPABILITY_UNVERIFIED","INDEPENDENT_QA_NOT_RUN"),java.util.List.of());
        }
    }
    public static final class WakeSignal implements Runnable {
        private final AtomicBoolean pending=new AtomicBoolean();
        @Override public void run() { pending.set(true); }
        public boolean take() { return pending.getAndSet(false); }
    }
    @Bean WakeSignal workflowWakeSignal() { return new WakeSignal(); }
    @Bean Policy workflowCommandPolicy(JdbcTemplate jdbc,dev.agentsmaster.runner.workflow.qualification.HostQualificationProvider actual,
            org.springframework.beans.factory.ListableBeanFactory beans,
            @org.springframework.beans.factory.annotation.Value("${agentsmaster.workflow.enabled:false}") boolean enabled,
            @org.springframework.beans.factory.annotation.Value("${agentsmaster.workflow.profile-ref:}") String profile) {
        return new WorkflowQualificationPolicy(enabled,profile.isBlank()?null:java.util.UUID.fromString(profile),actual,beans,jdbc);
    }
    @Bean WorkflowFormatGateRepository workflowFormatGateRepository(JdbcTemplate jdbc) {
        return new WorkflowFormatGateRepository(jdbc);
    }
    @Bean WorkflowInboxCapacity workflowInboxCapacity(
            @Value("${agentsmaster.deployment.dir}") Path deployment,
            @Value("${agentsmaster.inbox.pg.volume:}") String postgresVolume,
            @Value("${agentsmaster.inbox.workflow.count:1000}") long workflowCount,
            @Value("${agentsmaster.inbox.workflow.bytes:10485760}") long workflowBytes,
            @Value("${agentsmaster.inbox.recipient.count:250}") long recipientCount,
            @Value("${agentsmaster.inbox.recipient.bytes:2621440}") long recipientBytes,
            @Value("${agentsmaster.inbox.oldest.seconds:86400}") long oldestSeconds,
            @Value("${agentsmaster.inbox.free.stop:67108864}") long stopFreeBytes,
            @Value("${agentsmaster.inbox.free.resume:134217728}") long resumeFreeBytes) {
        var limits=new WorkflowInboxCapacity.Limits(workflowCount,workflowBytes,recipientCount,recipientBytes,
            oldestSeconds,stopFreeBytes,resumeFreeBytes);
        return new WorkflowInboxCapacity(limits,postgresVolume.isBlank()?List.of(deployment):List.of(deployment,Path.of(postgresVolume)));
    }
    @Bean WorkflowMailboxStore workflowMailboxStore(JdbcTemplate jdbc, TransactionTemplate transactions,WakeSignal signal,
                                                    WorkflowFormatGateRepository gates,
                                                    WorkflowWriterContext writerContext,
                                                    HostSessionAuthority hostSessionAuthority,WorkflowInboxCapacity capacity) {
        // WorkbenchConfiguration publishes the one process-lifetime context. Host/epoch/floor/bytes
        // never come from the gate row, a request, or client input. Commands also verify the real
        // server session on the transaction-bound connection before installation/gate/workflow locks.
        return new WorkflowMailboxStore(jdbc,transactions,signal,gates,writerContext,hostSessionAuthority,capacity);
    }
}
