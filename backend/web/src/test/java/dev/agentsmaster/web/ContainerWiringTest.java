package dev.agentsmaster.web;

import static org.junit.jupiter.api.Assertions.*;
import dev.agentsmaster.runtime.process.LocalProcessSupervisor;
import dev.agentsmaster.runtime.process.SystemdProcessSupervisor;
import dev.agentsmaster.runner.queue.DeploymentLock;
import dev.agentsmaster.persistence.release.SchemaReady;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class ContainerWiringTest {
    @Test void localAndSystemdKeepOriginalSupervisorsAndCodexModes() {
        var config=new WorkbenchConfiguration();
        var legacy=ContainerRuntimeContext.disabled();
        assertInstanceOf(LocalProcessSupervisor.class,config.processSupervisor("local","mc-web.service",legacy));
        assertInstanceOf(SystemdProcessSupervisor.class,config.processSupervisor("systemd","mc-web.service",legacy));
        assertEquals(3,config.codexProvider(legacy).descriptor().supportedApprovalModes().size());
        assertTrue(legacy.admissionAllowed());
    }
    @Test void captureDependencyChainRequiresSchemaAndExistingDeploymentLock() throws Exception {
        var startup=WorkbenchConfiguration.class.getDeclaredMethod("containerRuntimeContext",javax.sql.DataSource.class,
            org.springframework.jdbc.core.JdbcTemplate.class, SchemaReady.class, DeploymentLock.class,
            WorkbenchConfiguration.FormatStartup.class, String.class, String.class);
        assertTrue(Arrays.asList(startup.getParameterTypes()).contains(SchemaReady.class));
        assertTrue(Arrays.asList(startup.getParameterTypes()).contains(DeploymentLock.class));
    }
}
