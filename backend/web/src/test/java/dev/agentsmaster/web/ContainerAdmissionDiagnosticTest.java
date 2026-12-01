package dev.agentsmaster.web;

import static org.junit.jupiter.api.Assertions.*;
import dev.agentsmaster.persistence.container.ContainerExecutionGate.Admission;
import org.junit.jupiter.api.Test;

class ContainerAdmissionDiagnosticTest {
    @Test void onlyExplicitGateRefusalsAreKnownBlocks() {
        for (String reason : new String[]{"IDENTITY_MISMATCH", "TRUST_NOT_BOUND", "MAINTENANCE",
                                         "REGISTRATION_REQUIRED", "OLD_EXECUTION"})
            assertTrue(ContainerRuntimeContext.knownCatalogBlock(new Admission(false, reason, 0, 0)), reason);
        assertFalse(ContainerRuntimeContext.knownCatalogBlock(new Admission(false, "UNKNOWN", 0, 0)));
        assertFalse(ContainerRuntimeContext.knownCatalogBlock(new Admission(false, "NEW_UNRECOGNIZED_REASON", 0, 0)));
        assertFalse(ContainerRuntimeContext.knownCatalogBlock(new Admission(true, "ALLOWED", 0, 0)));
        assertFalse(ContainerRuntimeContext.disabled().catalogProbeKnownBlocked());
    }
}
