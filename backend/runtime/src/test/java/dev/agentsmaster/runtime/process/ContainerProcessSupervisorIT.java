package dev.agentsmaster.runtime.process;

import static org.junit.jupiter.api.Assertions.*;
import dev.agentsmaster.persistence.container.ContainerExecutionGate;
import dev.agentsmaster.persistence.container.ContainerExecutionGate.*;
import dev.agentsmaster.persistence.container.ContainerGateControl;
import dev.agentsmaster.persistence.container.ContainerGateControl.*;
import dev.agentsmaster.persistence.container.ContainerProofCodec;
import dev.agentsmaster.persistence.container.JdbcContainerExecutionGate;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.sql.Connection;
import java.time.Duration;
import java.util.*;
import java.util.HexFormat;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * Real PostgreSQL gate plus the real Linux helper. The in-memory gate proves the supervisor keeps
 * unknown states unknown; this one proves a restart cannot turn a submitted run into a released slot.
 */
@EnabledOnOs(OS.LINUX)
class ContainerProcessSupervisorIT {
    static final String H = "a".repeat(64);
    static final String PYTHON = "/usr/bin/python3";
    static final LocalBinding LOCAL = new LocalBinding("installation", "deployment", "storage", H, "e".repeat(8) + "-0000-4000-8000-000000000001");
    static DriverManagerDataSource source;
    static JdbcTemplate admin, jdbc;
    static String schema;
    @TempDir Path directory;
    JdbcContainerExecutionGate gate;
    ContainerGateControl control;
    Installation installation;
    KeyPair key;
    Path publicKey, evidence, helper;
    Path stateRoot, socketRoot;
    final List<ProcessHandle> strays = new ArrayList<>();

    @BeforeAll static void database() {
        String url = required("AGENTSMASTER_TEST_JDBC_URL"), user = required("AGENTSMASTER_TEST_JDBC_USER"), password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        assertEquals("180006", admin.queryForObject("show server_version_num", String.class));
        schema = "container_supervisor_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + schema);
        source = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema, user, password);
        jdbc = new JdbcTemplate(source);
        Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
    }

    @AfterAll static void cleanup() { if (schema != null) admin.execute("drop schema " + schema + " cascade"); }

    @BeforeEach void fresh() throws Exception {
        jdbc.execute("truncate container_proof_consumption,container_maintenance,container_execution,container_registration,container_deployment cascade");
        installation = new Installation("installation", "deployment", "storage", H, "b".repeat(64));
        publicKey = directory.resolve("host.pem");
        evidence = Files.createDirectory(directory.resolve("evidence"));
        gate = new JdbcContainerExecutionGate(source, installation, publicKey, evidence);
        control = gate;
        key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        helper = Path.of(System.getProperty("agentsmaster.container.helper", "../../ops/docker/runtime/run_helper.py")).toAbsolutePath().normalize();
        assertTrue(Files.isRegularFile(helper), "real Python helper required: " + helper);
        gate.initialize(installation);
        gate.beginStartup(LOCAL);
        publishKey();
        Map<String, Object> proposal = proposal();
        String digest = publish(proposal);
        control.acceptEvidence(LOCAL, digest);
        Map<String, Object> commit = new LinkedHashMap<>(proposal);
        commit.put("type", "registration-commit");
        commit.put("registration_digest", digest);
        control.acceptEvidence(LOCAL, publish(commit));
        assertTrue(gate.admission(LOCAL).allowed());
    }

    @AfterEach void reapOnlyOwnedProcesses() {
        for (ProcessHandle handle : strays) handle.destroyForcibly();
        strays.clear();
    }

    /** Admission is denied inside PostgreSQL, so no intent row may ever appear. */
    @Test void maintenanceHoldRefusesLaunchBeforeAnyIntentRow() throws Exception {
        control.beginMaintenance("c".repeat(64), currentRegistration());
        String id = "catalog-" + UUID.randomUUID();
        var error = assertThrows(LaunchRefusedException.class, () -> supervisor(gate).launch(id, spec("pass")));
        assertEquals(LaunchRefusedException.Reason.ADMISSION_BLOCKED, error.reason());
        assertTrue(gate.find(id).isEmpty(), "refusal must predate every durable intent");
        assertEquals("MAINTENANCE", gate.admission(LOCAL).reason());
    }

    /** The commit is durable before the OS sees anything; a lost acknowledgement is never a refusal. */
    @Test void lostCommitAcknowledgementLeavesUncertainOccupancyAndNoRefusal() {
        var fault = new Faulty(gate, control);
        fault.observePhase = true;
        fault.failAfterPrepare = true;
        var supervisor = supervisor(fault);
        String id = "catalog-" + UUID.randomUUID();
        assertThrows(IllegalStateException.class, () -> supervisor.launch(id, spec("import time; time.sleep(30)")));
        assertEquals(Phase.UNCERTAIN, fault.observed, "UNCERTAIN must be committed before OS submission");
        assertEquals(Phase.UNCERTAIN, gate.find(id).orElseThrow().phase());
        assertEquals(Optional.empty(), supervisor.present(id), "no helper was ever started");
        assertInstanceOf(StopOutcome.Unconfirmed.class, supervisor.stop(id));
        assertEquals(Phase.UNCERTAIN, gate.find(id).orElseThrow().phase(), "uncertainty keeps occupancy");
        assertFalse(gate.recordNeverSubmitted(LOCAL, id), "submitted intent is not releasable evidence");
    }

    /** Killing the helper leaves the tree unproven: the row stays RUNNING and cannot be released. */
    @Test void helperSigkillKeepsRunningOccupancyAndCannotBeReleased() throws Exception {
        var supervisor = supervisor(gate);
        String id = "catalog-" + UUID.randomUUID();
        RunHandle handle = supervisor.launch(id, spec("import os,time; os.write(1,(str(os.getpid())+'\\n').encode()); time.sleep(60)"));
        long child = childPid(supervisor, id);
        try {
            assertEquals(Optional.of(true), supervisor.present(id));
            ProcessHandle.of(handle.pid()).orElseThrow().destroyForcibly();
            awaitGone(handle.pid());
            assertEquals(Optional.empty(), supervisor.present(id));
            assertInstanceOf(StopOutcome.Unconfirmed.class, supervisor.stop(id));
            assertEquals(Phase.RUNNING, gate.find(id).orElseThrow().phase());
            assertFalse(gate.recordNeverSubmitted(LOCAL, id));
        } finally {
            ProcessHandle.of(child).ifPresent(strays::add);
        }
    }

    /** A restart has no memory of the run: absent helper state may not be read as "nothing is running". */
    @Test void restartKeepsSubmittedRunUnknownInsteadOfReleased() throws Exception {
        var first = supervisor(gate);
        String id = "catalog-" + UUID.randomUUID();
        RunHandle handle = first.launch(id, spec("import os,time; os.write(1,(str(os.getpid())+'\\n').encode()); time.sleep(60)"));
        long child = childPid(first, id);
        try {
            var restarted = supervisor(gate);
            assertEquals(Optional.empty(), restarted.present(id), "a new JVM cannot prove either way");
            assertInstanceOf(StopOutcome.Unconfirmed.class, restarted.stop(id));
            assertEquals(Phase.RUNNING, gate.find(id).orElseThrow().phase());
            assertFalse(gate.recordNeverSubmitted(LOCAL, id));
        } finally {
            ProcessHandle.of(handle.pid()).ifPresent(strays::add);
            ProcessHandle.of(child).ifPresent(strays::add);
        }
    }

    /** A failed stop transition keeps the whole fact unrecorded, and a retry still stops the tree. */
    @Test void stopWriteFailureRetainsOccupancyUntilRetry() throws Exception {
        var fault = new Faulty(gate, control);
        fault.failStop = true;
        var supervisor = supervisor(fault);
        String id = "catalog-" + UUID.randomUUID();
        supervisor.launch(id, spec("import time; time.sleep(60)"));
        assertInstanceOf(StopOutcome.Unconfirmed.class, supervisor.stop(id));
        assertEquals(Phase.RUNNING, gate.find(id).orElseThrow().phase());
        fault.failStop = false;
        assertInstanceOf(StopOutcome.Stopped.class, supervisor.stop(id));
        Execution stored = gate.find(id).orElseThrow();
        assertEquals(Phase.STOP_CONFIRMED, stored.phase());
        assertEquals(StopBasis.HELPER_ECHILD, stored.stop().basis());
        assertEquals(Optional.of(false), supervisor.present(id));
        supervisor.release(id);
        assertNoPerRunDirectories();
    }

    /** Only a positive never-submitted proof releases a slot; a reservation alone proves nothing about the OS. */
    @Test void reservedClaimWithoutSubmissionIsTheOnlyReleasableCase() throws Exception {
        String reserved = UUID.randomUUID().toString();
        try (Connection connection = source.getConnection()) {
            connection.setAutoCommit(false);
            var guard = gate.claimGuard(LOCAL);
            assertTrue(guard.lockAndCheckClaim(connection));
            guard.reserveClaim(connection, reserved);
            connection.commit();
        }
        assertEquals(Phase.RESERVED, gate.find(reserved).orElseThrow().phase());
        var supervisor = supervisor(gate);
        assertInstanceOf(StopOutcome.Stopped.class, supervisor.stop(reserved));
        assertEquals(Phase.NEVER_SUBMITTED, gate.find(reserved).orElseThrow().phase());
        String submitted = "catalog-" + UUID.randomUUID();
        supervisor.launch(submitted, spec("pass"));
        try {
            assertFalse(gate.recordNeverSubmitted(LOCAL, submitted), "a submitted catalog run is never released by evidence of absence");
        } finally {
            supervisor.stop(submitted);
            supervisor.release(submitted);
        }
    }

    /** A helper that cannot spawn reports an empty tree; that must never look like a clean zero exit. */
    @Test void workloadThatCannotSpawnIsNotReportedAsAConfirmedRun() {
        var supervisor = supervisor(gate);
        String id = "catalog-" + UUID.randomUUID();
        assertThrows(java.io.UncheckedIOException.class,
            () -> supervisor.launch(id, new LaunchSpec("/nonexistent/agent-cli", List.of(), directory, Map.of(), Duration.ofSeconds(2))));
        assertEquals(Phase.UNCERTAIN, gate.find(id).orElseThrow().phase(), "spawn failure keeps the uncertainty");
        assertInstanceOf(StopOutcome.Stopped.class, supervisor.stop(id));
        Execution stored = gate.find(id).orElseThrow();
        assertEquals(Phase.STOP_CONFIRMED, stored.phase());
        assertNull(stored.stop().rootExitCode(), "no exit code may be invented for a workload that never spawned");
    }

    private ContainerProcessSupervisor supervisor(ContainerExecutionGate delegate) {
        return supervisor(delegate, Path.of(PYTHON));
    }

    /** A helper that dies before its control socket exists proves nothing about the OS: occupancy is kept. */
    @Test void helperThatDiesBeforeBootstrapKeepsOccupancy() {
        var supervisor = supervisor(gate, Path.of("/bin/false"));
        String id = "catalog-" + UUID.randomUUID();
        assertThrows(java.io.UncheckedIOException.class, () -> supervisor.launch(id, spec("pass")));
        assertEquals(Phase.UNCERTAIN, gate.find(id).orElseThrow().phase());
        assertInstanceOf(StopOutcome.Unconfirmed.class, supervisor.stop(id));
        assertEquals(Phase.UNCERTAIN, gate.find(id).orElseThrow().phase());
        assertFalse(gate.recordNeverSubmitted(LOCAL, id));
    }

    private ContainerProcessSupervisor supervisor(ContainerExecutionGate delegate, Path executable) {
        try {
            Path root = Files.createTempDirectory(Path.of("/tmp"), "t18it-", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            Path state = Files.createDirectory(root.resolve("state"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            Path sockets = Files.createDirectory(root.resolve("socket"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            stateRoot = state; socketRoot = sockets;
            return new ContainerProcessSupervisor(delegate, LOCAL, executable, helper, state, sockets);
        } catch (java.io.IOException error) {
            throw new java.io.UncheckedIOException(error);
        }
    }

    private void assertNoPerRunDirectories() throws java.io.IOException {
        for (Path root : List.of(stateRoot, socketRoot)) {
            try (var entries = Files.list(root)) {
                assertEquals(List.of(), entries.toList(), "released run must not leave a per-run directory: " + root);
            }
        }
    }

    private long childPid(ContainerProcessSupervisor supervisor, String id) throws Exception {
        try (var reader = new BufferedReader(new InputStreamReader(supervisor.io(id).stdout()))) {
            String line = reader.readLine();
            assertNotNull(line, "workload must report its pid");
            return Long.parseLong(line.trim());
        }
    }

    private static void awaitGone(long pid) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false) && System.nanoTime() < deadline) Thread.sleep(10);
        assertFalse(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false), "helper must be gone before absence is checked");
    }

    private LaunchSpec spec(String code) { return new LaunchSpec(PYTHON, List.of("-c", code), directory, Map.of(), Duration.ofSeconds(2)); }

    private String currentRegistration() { return control.status(0, 1).registrationDigest(); }

    private void publishKey() throws Exception { Files.writeString(publicKey, pem(key)); }

    private String publish(Map<String, Object> payload) throws Exception {
        String digest = ContainerProofCodec.digest(payload);
        Files.write(evidence.resolve(digest + ".json"), signed(payload, key));
        return digest;
    }

    private Map<String, Object> proposal() {
        Challenge challenge = gate.readChallenge(LOCAL);
        Map<String, Object> payload = new LinkedHashMap<>(registration(key));
        payload.put("deployment_epoch", challenge.deploymentEpoch());
        payload.put("startup_challenge", challenge.startupChallenge());
        payload.put("app_incarnation", LOCAL.incarnation());
        return payload;
    }

    private static Map<String, Object> registration(KeyPair key) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("version", 2L); payload.put("type", "registration"); payload.put("key_id", ContainerProofCodec.keyId(key.getPublic()));
        payload.put("installation_id", "installation"); payload.put("deployment_id", "deployment"); payload.put("storage_id", "storage");
        payload.put("restore_epoch", H); payload.put("host_ledger_id", H); payload.put("deployment_epoch", 1L);
        payload.put("startup_challenge", H); payload.put("app_incarnation", LOCAL.incarnation()); payload.put("engine_id", "engine");
        payload.put("container_id", H); payload.put("started_at", "2026-10-25T00:00:00.000000000Z"); payload.put("continuity_digest", H);
        payload.put("maintenance_mode", "NONE");
        return payload;
    }

    private static byte[] signed(Map<String, Object> payload, KeyPair key) throws Exception {
        Signature signer = Signature.getInstance("Ed25519");
        signer.initSign(key.getPrivate());
        signer.update(ContainerProofCodec.DOMAIN.getBytes(StandardCharsets.US_ASCII));
        signer.update(ContainerProofCodec.canonical(payload));
        return ContainerProofCodec.canonical(Map.of("payload", payload, "signature", HexFormat.of().formatHex(signer.sign())));
    }

    private static String pem(KeyPair key) {
        return "-----BEGIN PUBLIC KEY-----\n" + Base64.getMimeEncoder(64, new byte[]{10}).encodeToString(key.getPublic().getEncoded()) + "\n-----END PUBLIC KEY-----\n";
    }

    static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException(name + " required");
        return value;
    }

    /** Delegates to the real gate; the failure is only where PostgreSQL and the OS could disagree. */
    static final class Faulty implements ContainerExecutionGate {
        private final ContainerExecutionGate gate;
        private final ContainerGateControl control;
        boolean failAfterPrepare, failStop, observePhase;
        Phase observed;

        Faulty(JdbcContainerExecutionGate gate, ContainerGateControl control) { this.gate = gate; this.control = control; }

        public Admission admission(LocalBinding binding) { return gate.admission(binding); }
        public Intent prepareLaunch(LocalBinding binding, String id, Kind kind, String hash) {
            Intent intent = gate.prepareLaunch(binding, id, kind, hash);
            if (observePhase) observed = gate.find(id).orElseThrow().phase();
            if (failAfterPrepare) throw new IllegalStateException("commit acknowledgement lost");
            return intent;
        }
        public boolean recordNeverSubmitted(LocalBinding binding, String id) { return gate.recordNeverSubmitted(binding, id); }
        public void recordRunning(Intent intent) { gate.recordRunning(intent); }
        public void recordStopped(Intent intent, StopFact fact) {
            if (failStop) throw new IllegalStateException("stop fact write failed");
            gate.recordStopped(intent, fact);
        }
        public Optional<Execution> find(String id) { return gate.find(id); }
        public List<Execution> unresolved() { return gate.unresolved(); }
    }
}
