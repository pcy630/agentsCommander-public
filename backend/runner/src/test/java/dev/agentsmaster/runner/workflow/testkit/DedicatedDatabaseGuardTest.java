package dev.agentsmaster.runner.workflow.testkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;

class DedicatedDatabaseGuardTest {

    private static Map<String, String> env(String url, String user, String databases) {
        return Map.of(
            DedicatedDatabaseGuard.URL_ENV, url,
            DedicatedDatabaseGuard.USER_ENV, user,
            DedicatedDatabaseGuard.PASSWORD_ENV, "secret-value",
            DedicatedDatabaseGuard.ALLOWED_DATABASES_ENV, databases);
    }

    @Test
    void loopbackAllowlistedDatabaseIsAcceptedAndRedacted() {
        var verdict = DedicatedDatabaseGuard.preflight(env(
            "jdbc:postgresql://127.0.0.1:5432/am_workflow_test?password=secret-value",
            "am_workflow", "am_workflow_test"));
        assertTrue(verdict.allowed());
        assertEquals("jdbc:postgresql://127.0.0.1:5432/am_workflow_test", verdict.redactedTarget());
        assertFalse(verdict.redactedTarget().contains("secret-value"));
    }

    @Test
    void remoteDatabaseNeedsBothFlagAndHostAllowlist() {
        var remote = Map.of(
            DedicatedDatabaseGuard.URL_ENV, "jdbc:postgresql://db.internal:5432/am_workflow_test",
            DedicatedDatabaseGuard.USER_ENV, "am_workflow",
            DedicatedDatabaseGuard.PASSWORD_ENV, "secret-value",
            DedicatedDatabaseGuard.ALLOWED_DATABASES_ENV, "am_workflow_test");
        assertFalse(DedicatedDatabaseGuard.preflight(remote).allowed());

        var explicitlyAllowed = Map.of(
            DedicatedDatabaseGuard.URL_ENV, "jdbc:postgresql://db.internal:5432/am_workflow_test",
            DedicatedDatabaseGuard.USER_ENV, "am_workflow",
            DedicatedDatabaseGuard.PASSWORD_ENV, "secret-value",
            DedicatedDatabaseGuard.ALLOWED_DATABASES_ENV, "am_workflow_test",
            DedicatedDatabaseGuard.ALLOW_REMOTE_ENV, "1",
            DedicatedDatabaseGuard.ALLOWED_HOSTS_ENV, "db.internal");
        assertTrue(DedicatedDatabaseGuard.preflight(explicitlyAllowed).allowed());
    }

    @Test
    void defaultSuperuserNamesAreRefused() {
        var verdict = DedicatedDatabaseGuard.preflight(env(
            "jdbc:postgresql://127.0.0.1:5432/am_workflow_test", "postgres", "am_workflow_test"));
        assertFalse(verdict.allowed());
        assertTrue(verdict.reason().contains("superuser"));
    }

    @Test
    void missingAllowlistIsRefusedRatherThanGuessed() {
        var verdict = DedicatedDatabaseGuard.preflight(Map.of(
            DedicatedDatabaseGuard.URL_ENV, "jdbc:postgresql://127.0.0.1:5432/am_workflow_test",
            DedicatedDatabaseGuard.USER_ENV, "am_workflow",
            DedicatedDatabaseGuard.PASSWORD_ENV, "secret-value"));
        assertFalse(verdict.allowed());
        assertTrue(verdict.reason().contains(DedicatedDatabaseGuard.ALLOWED_DATABASES_ENV));
    }

    @Test
    void databaseAllowlistIsCaseSensitive() {
        var verdict = DedicatedDatabaseGuard.preflight(env(
            "jdbc:postgresql://127.0.0.1:5432/AM_WORKFLOW_TEST", "am_workflow", "am_workflow_test"));
        assertFalse(verdict.allowed());
    }

    @Test
    void userInfoInUrlIsRejected() {
        assertThrows(IllegalArgumentException.class,
            () -> DedicatedDatabaseGuard.parse(
                "jdbc:postgresql://user:pass@127.0.0.1:5432/am_workflow_test", "am_workflow"));
    }

    @Test
    void invalidPortIsRejected() {
        assertThrows(IllegalArgumentException.class,
            () -> DedicatedDatabaseGuard.parse(
                "jdbc:postgresql://127.0.0.1:not-a-port/am_workflow_test", "am_workflow"));
    }

    @Test
    void unsetEnvironmentIsDeniedWithAReason() {
        var verdict = DedicatedDatabaseGuard.preflight(Map.of());
        assertFalse(verdict.allowed());
        assertTrue(verdict.reason().contains("is not set"));
    }
}
