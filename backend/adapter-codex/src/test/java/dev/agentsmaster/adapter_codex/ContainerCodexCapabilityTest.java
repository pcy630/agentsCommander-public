package dev.agentsmaster.adapter_codex;

import static org.junit.jupiter.api.Assertions.*;
import dev.agentsmaster.adapter_api.driver.SessionRequest;
import dev.agentsmaster.runtime.provider.LaunchRequest;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ContainerCodexCapabilityTest {
    private static final Path CWD = Path.of("").toAbsolutePath();

    @Test void containerDescriptorAndNativeGuardsOnlyPermitExplicitFullAccess() {
        var provider = new CodexProvider(true);
        assertEquals(List.of("full-access"), provider.descriptor().supportedApprovalModes());
        var profile = new CodexProfile(true);
        for (String sandbox : java.util.Arrays.asList(null, "read-only", "workspace-write")) {
            assertThrows(RuntimeException.class, () -> provider.launchSpec(
                new LaunchRequest(CWD, null, "never", sandbox, Map.of())));
            assertThrows(RuntimeException.class, () -> profile.threadParams(
                new SessionRequest(null, null, "never", sandbox, null, CWD.toString(), Map.of())));
        }
        assertThrows(RuntimeException.class, () -> provider.launchSpec(
            new LaunchRequest(CWD, null, "on-request", "danger-full-access", Map.of())));
        assertEquals(List.of("app-server", "--enable", CodexProfile.REQUEST_USER_INPUT_FEATURE),
            provider.launchSpec(new LaunchRequest(CWD, null, "never", "danger-full-access", Map.of())).arguments());
        var params = profile.threadParams(new SessionRequest(null, null, "never", "danger-full-access", null, CWD.toString(), Map.of()));
        assertEquals("danger-full-access", params.path("sandbox").asString());
        assertEquals("never", params.path("approvalPolicy").asString());
    }

    @Test void localDefaultRetainsEveryModeAndNullNativeConfiguration() {
        assertEquals(3, new CodexProvider().descriptor().supportedApprovalModes().size());
        assertNotNull(new CodexProvider().launchSpec(LaunchRequest.of(CWD)));
        assertFalse(new CodexProfile().threadParams(new SessionRequest(null, null, null, null, null, CWD.toString(), Map.of())).has("sandbox"));
    }
}
