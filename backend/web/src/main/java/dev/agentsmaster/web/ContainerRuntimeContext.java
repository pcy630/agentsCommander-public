package dev.agentsmaster.web;

import dev.agentsmaster.persistence.container.ContainerExecutionGate.ClaimGuard;
import dev.agentsmaster.persistence.container.ContainerExecutionGate.LocalBinding;
import dev.agentsmaster.persistence.container.JdbcContainerExecutionGate;
import dev.agentsmaster.persistence.workflow.WorkflowFormatMaintenance.Launch;
import dev.agentsmaster.runtime.process.ContainerProcessSupervisor;
import dev.agentsmaster.runtime.process.ProcessSupervisor;
import java.util.UUID;
import javax.sql.DataSource;

/** Captured once at ordinary PID1 startup; early control never constructs this context. */
final class ContainerRuntimeContext {
    private final ContainerInstallation.Config config;
    private final JdbcContainerExecutionGate gate;
    private final LocalBinding local;
    private ContainerRuntimeContext(ContainerInstallation.Config config, JdbcContainerExecutionGate gate, LocalBinding local) {
        this.config=config; this.gate=gate; this.local=local;
    }
    static ContainerRuntimeContext disabled() { return new ContainerRuntimeContext(null,null,null); }
    static ContainerRuntimeContext start(String installConfig, DataSource source, Launch launch) {
        if (installConfig == null || installConfig.isBlank()) throw new IllegalArgumentException("CONTAINER_INSTALL_CONFIG_REQUIRED");
        var config=ContainerInstallation.load(java.nio.file.Path.of(installConfig));
        var local=ContainerInstallation.capture(config);
        var gate=new JdbcContainerExecutionGate(source,config.installation(),config.publicKey(),config.evidenceRoot());
        var startup=gate.beginStartup(local,launch==null?null:launch.epoch());
        if(launch!=null) awaitRegistration(gate,local,startup.deploymentEpoch(),launch);
        return new ContainerRuntimeContext(config,gate,local);
    }
    private static void awaitRegistration(JdbcContainerExecutionGate gate,LocalBinding local,long epoch,Launch launch) {
        System.getLogger(ContainerRuntimeContext.class.getName()).log(System.Logger.Level.INFO,
            "FORMAT_CONTAINER_CONTROL_READY epoch="+epoch);
        long deadline=System.nanoTime()+java.time.Duration.ofMinutes(20).toNanos();
        try {
            while(!gate.formatStartupReady(local,epoch,launch.generation(),launch.operation(),launch.proofEpoch(),launch.proofDigest())) {
                if(System.nanoTime()-deadline>=0) throw new IllegalStateException("FORMAT_CONTAINER_REGISTRATION_TIMEOUT");
                Thread.sleep(500);
            }
        } catch(InterruptedException closed) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("FORMAT_CONTAINER_STARTUP_INTERRUPTED",closed);
        }
    }
    boolean enabled() { return gate!=null; }
    /**
     * The registration state the readiness probe reports (UNREGISTERED/PENDING/COMMITTED).
     *
     * Read-only and never a precondition: an unregistered installation still serves setup and login,
     * so this answers "not-applicable" outside a container and "unknown" when the gate cannot be read
     * instead of failing the probe. No state is advanced here -- registration is an explicit host
     * operation (R4), not something a health check may cause.
     */
    String registrationState() {
        if (!enabled()) return "not-applicable";
        try {
            String state = gate.status(0, 1).registrationState();
            return state == null || state.isBlank() ? "unknown"
                : state.toLowerCase(java.util.Locale.ROOT);
        } catch (RuntimeException unreadable) { return "unknown"; }
    }
    boolean admissionAllowed() {
        if (!enabled()) return true;
        try { return gate.admission(local).allowed(); }
        catch (RuntimeException unavailable) { return false; }
    }
    /** A diagnostic only: unknown/unreadable gate state must never be called a known block. */
    boolean catalogProbeKnownBlocked() {
        if (!enabled()) return false;
        try {
            return knownCatalogBlock(gate.admission(local));
        } catch (RuntimeException unavailable) { return false; }
    }
    static boolean knownCatalogBlock(dev.agentsmaster.persistence.container.ContainerExecutionGate.Admission admission) {
        return admission != null && admission.knownBlock();
    }
    ClaimGuard claimGuard() { return enabled()?gate.claimGuard(local):ClaimGuard.none(); }
    boolean neverSubmitted(UUID runId) { return !enabled() || gate.recordNeverSubmitted(local,runId.toString()); }
    ProcessSupervisor supervisor() {
        if (!enabled()) throw new IllegalStateException("CONTAINER_CONTEXT_DISABLED");
        return new ContainerProcessSupervisor(gate,local,config.helperExecutable(),config.helperScript(),config.stateRoot(),config.socketRoot());
    }
}
