package dev.agentsmaster.web;

import static org.junit.jupiter.api.Assertions.*;
import dev.agentsmaster.persistence.container.ContainerExecutionGate.LocalBinding;
import dev.agentsmaster.persistence.container.ContainerGateControl;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class ContainerControlMaintenanceTest {
    private static final String H = "a".repeat(64);
    private static final LocalBinding LOCAL = new LocalBinding("installation", "deployment", "storage", H,
        "00000000-0000-4000-8000-000000000001");
    private static String file(String name) { return Path.of(name).toAbsolutePath().toString(); }

    @Test void statusAndMaintenanceAreDbSnapshotsAndNeverAttachOrStartAnIncarnation() {
        var control = new FakeControl();
        var status = ContainerControlMaintenance.parse(new String[]{"--container-control", "status",
            "--db-config", file("db.properties"), "--install-config", file("install.properties"), "--receipt-after", "12"});
        var answer = (ContainerGateControl.GateSnapshot) ContainerControlMaintenance.execute(status, control,
            () -> { throw new AssertionError("DB snapshot cannot borrow live identity"); });
        assertEquals("DB_SNAPSHOT", answer.identitySource());
        assertEquals(List.of("status:12:100"), control.calls);
        var snapshot = ContainerControlMaintenance.parse(new String[]{"--container-control", "maintenance-snapshot",
            "--db-config", file("db.properties"), "--install-config", file("install.properties"),
            "--operation", H, "--old-registration", H});
        ContainerControlMaintenance.execute(snapshot, control, () -> { throw new AssertionError("no live identity"); });
        assertEquals("snapshot", control.calls.getLast());
    }

    @Test void challengeAndAcceptAttachOnlyTheExistingLocalIdentity() {
        var control = new FakeControl();
        var challenge = ContainerControlMaintenance.parse(new String[]{"--container-control", "challenge",
            "--db-config", file("db.properties"), "--install-config", file("install.properties")});
        ContainerControlMaintenance.execute(challenge, control, () -> LOCAL);
        assertSame(LOCAL, control.local);
        var accept = ContainerControlMaintenance.parse(new String[]{"--container-control", "accept",
            "--db-config", file("db.properties"), "--install-config", file("install.properties"), "--evidence", H});
        ContainerControlMaintenance.execute(accept, control, () -> LOCAL);
        assertEquals(List.of("challenge", "accept:" + H), control.calls);
    }

    @Test void initIsASeparateInstallerCommandAndCannotStartOrRegister() {
        var control = new FakeControl();
        var options = ContainerControlMaintenance.parse(new String[]{"--container-install-init",
            "--db-config", file("db.properties"), "--install-config", file("install.properties")});
        assertEquals("install-init", options.command());
        ContainerControlMaintenance.initialize(new ContainerGateControl.Installation("installation","deployment","storage",H,H),control);
        assertEquals(List.of("initialize"),control.calls);
        assertThrows(IllegalArgumentException.class, () -> ContainerControlMaintenance.parse(new String[]{"--container-control", "initialize",
            "--db-config", file("db.properties"), "--install-config", file("install.properties")}));
    }

    @Test void callerCannotSupplyIdentityKeyOrPathEvidenceAndOptionsAreExact() {
        for (String option : List.of("--incarnation", "--fresh", "--public-key", "--receipt-limit"))
            assertThrows(IllegalArgumentException.class, () -> ContainerControlMaintenance.parse(new String[]{"--container-control", "status",
                "--db-config", file("db"), "--install-config", file("install"), option, H}));
        assertThrows(IllegalArgumentException.class, () -> ContainerControlMaintenance.parse(new String[]{"--container-control", "accept",
            "--db-config", file("db"), "--install-config", file("install"), "--evidence", "../proof.json"}));
        assertThrows(IllegalArgumentException.class, () -> ContainerControlMaintenance.parse(new String[]{"--container-control", "status",
            "--db-config", "relative-db", "--install-config", file("install")}));
    }

    @Test void refusalPrintsOneBoundedJsonAndRestoresStdoutWithoutAnyApplicationContext() {
        var output=new java.io.ByteArrayOutputStream();
        java.io.PrintStream previous=System.out;
        var captured=new java.io.PrintStream(output, true, java.nio.charset.StandardCharsets.UTF_8);
        try {
            System.setOut(captured);
            assertEquals(2,ContainerControlMaintenance.run(new String[]{"--container-control","invalid"}));
            assertSame(captured,System.out);
            String line=output.toString(java.nio.charset.StandardCharsets.UTF_8);
            assertEquals(1,line.lines().count());
            assertTrue(line.contains("\"result\":\"REFUSED\""));
            assertFalse(line.contains("Spring"));
            assertTrue(line.length()<1024);
        } finally {System.setOut(previous);}
    }

    @Test void schemaHeadComesFromEmbeddedMigrationsWithoutStartingAnApplication() throws Exception {
        assertTrue(ContainerControlMaintenance.embeddedSchemaHead()>0);
    }

    private static class FakeControl implements ContainerGateControl {
        final List<String> calls = new ArrayList<>(); LocalBinding local;
        public void initialize(Installation i) { calls.add("initialize"); }
        public Challenge beginStartup(LocalBinding l) { throw new AssertionError("control must never beginStartup"); }
        public Challenge readChallenge(LocalBinding l) { calls.add("challenge"); local=l; return null; }
        public GateSnapshot status(long cursor,int limit) { calls.add("status:"+cursor+":"+limit); return new GateSnapshot("DB_SNAPSHOT",null,"NONE",null,null,null,List.of(),null); }
        public Acceptance acceptEvidence(LocalBinding l,String d) { calls.add("accept:"+d);local=l;return null; }
        public MaintenanceSnapshot beginMaintenance(String o,String r) { calls.add("begin");return null; }
        public MaintenanceSnapshot snapshotMaintenance(String o,String r) { calls.add("snapshot");return null; }
    }
}
