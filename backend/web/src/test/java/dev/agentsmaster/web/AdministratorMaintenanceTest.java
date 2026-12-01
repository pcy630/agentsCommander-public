package dev.agentsmaster.web;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The bootstrap command has no legacy identity tuple: only actor, external key and db config. */
class AdministratorMaintenanceTest {
    private static final String ACTOR = "11111111-2222-3333-4444-555555555555";

    private static String[] documented() {
        return new String[] {
            "--bootstrap-admin", "--actor", ACTOR,
            "--key-file", "/etc/agentsmaster/auth.key",
            "--db-config", "/etc/agentsmaster/web-db.properties"
        };
    }

    private static String[] with(String... extra) {
        String[] base = documented();
        String[] all = new String[base.length + extra.length];
        System.arraycopy(base, 0, all, 0, base.length);
        System.arraycopy(extra, 0, all, base.length, extra.length);
        return all;
    }

    @Test void acceptsOnlyActorKeyFileAndDbConfig() {
        var options = AdministratorMaintenance.parse(documented());
        assertEquals(UUID.fromString(ACTOR), options.actor());
        assertEquals(Path.of("/etc/agentsmaster/auth.key"), options.keyFile());
        assertEquals(Path.of("/etc/agentsmaster/web-db.properties"), options.dbConfig());
    }
    @Test void acceptsLocalSetupCodeAndRecoveryCommandsWithoutActorOrSecrets() {
        for (String command : new String[]{"--issue-setup-code", "--recover-admin"}) {
            var options = assertDoesNotThrow(() -> AdministratorMaintenance.parse(new String[]{command,
                "--key-file", "/etc/agentsmaster/auth.key", "--db-config", "/etc/agentsmaster/web-db.properties"}));
            assertNull(options.actor());
            assertEquals(Path.of("/etc/agentsmaster/auth.key"), options.keyFile());
            assertThrows(IllegalArgumentException.class, () -> AdministratorMaintenance.parse(new String[]{command,
                "--actor", ACTOR, "--key-file", "/etc/agentsmaster/auth.key", "--db-config", "/etc/agentsmaster/web-db.properties"}));
        }
    }
    @Test void localCommandsRejectNonInteractiveUseBeforeReadingDatabaseOrKeyFiles() {
        org.junit.jupiter.api.Assumptions.assumeTrue(System.console() == null);
        for (String command : new String[]{"--issue-setup-code", "--recover-admin"}) {
            var rejected = assertThrows(IllegalStateException.class, () -> AdministratorMaintenance.run(new String[]{command,
                "--key-file", "/missing/auth.key", "--db-config", "/missing/db.properties"}));
            assertTrue(rejected.getMessage().contains("Interactive local operator console"));
        }
    }

    @Test void rejectsEveryLegacyIdentityTupleOption() {
        for (String legacy : new String[] {"--session", "--agent", "--copy", "--state"}) {
            var failure = assertThrows(IllegalArgumentException.class,
                () -> AdministratorMaintenance.parse(with(legacy, UUID.randomUUID().toString())));
            assertTrue(failure.getMessage().contains(legacy), failure.getMessage());
        }
    }

    @Test void rejectsTheFormerSevenOptionCommand() {
        assertThrows(IllegalArgumentException.class, () -> AdministratorMaintenance.parse(new String[] {
            "--bootstrap-admin", "--actor", ACTOR,
            "--session", UUID.randomUUID().toString(),
            "--agent", UUID.randomUUID().toString(),
            "--copy", UUID.randomUUID().toString(),
            "--state", UUID.randomUUID().toString(),
            "--key-file", "/etc/agentsmaster/auth.key",
            "--db-config", "/etc/agentsmaster/web-db.properties"
        }));
    }

    @Test void rejectsMissingDuplicateAndUnknownOptions() {
        assertThrows(IllegalArgumentException.class, () -> AdministratorMaintenance.parse(new String[0]));
        assertThrows(IllegalArgumentException.class,
            () -> AdministratorMaintenance.parse(new String[] {"--actor", ACTOR}));
        assertThrows(IllegalArgumentException.class, () -> AdministratorMaintenance.parse(new String[] {
            "--bootstrap-admin", "--actor", ACTOR,
            "--key-file", "/etc/agentsmaster/auth.key",
            "--db-config", "/etc/agentsmaster/web-db.properties",
            "--db-config", "/etc/agentsmaster/other.properties"
        }));
        assertThrows(IllegalArgumentException.class,
            () -> AdministratorMaintenance.parse(with("--totp-seed", "GEZDGNBVGY3TQOJQ")));
        assertThrows(IllegalArgumentException.class,
            () -> AdministratorMaintenance.parse(new String[] {"--bootstrap-admin", "--actor"}));
    }

    @Test void rejectsNonUuidActor() {
        var failure = assertThrows(IllegalArgumentException.class, () -> AdministratorMaintenance.parse(new String[] {
            "--bootstrap-admin", "--actor", "operator",
            "--key-file", "/etc/agentsmaster/auth.key",
            "--db-config", "/etc/agentsmaster/web-db.properties"
        }));
        assertTrue(failure.getMessage().toLowerCase().contains("actor"), failure.getMessage());
    }
}
