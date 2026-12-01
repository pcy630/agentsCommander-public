package dev.agentsmaster.persistence;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.adapter_api.FileEntry;
import dev.agentsmaster.adapter_api.InspectionOperation;
import dev.agentsmaster.adapter_api.InspectionRequest;
import dev.agentsmaster.adapter_api.InspectionView;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

/** Real PostgreSQL proof for the durable inspection queue: claim/complete/fail/release/expire. */
class WorkspaceInspectionIT {
    static JdbcTemplate admin;
    static javax.sql.DataSource source;
    static String schema;
    JdbcTemplate jdbc;
    TransactionTemplate tx;
    WorkspaceInspectionRepository inspections;
    WorkspaceAvailabilityRepository availability;
    UUID actor, session, copyId, stateId, agentId;

    @BeforeAll static void database() {
        String url = required("AGENTSMASTER_TEST_JDBC_URL"), user = required("AGENTSMASTER_TEST_JDBC_USER"), password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        assertEquals("180006", admin.queryForObject("show server_version_num", String.class));
        schema = "task13insp_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + schema);
        source = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema, user, password);
        Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
    }
    @AfterAll static void clean() { if (schema != null) admin.execute("drop schema " + schema + " cascade"); }

    @BeforeEach void fixture() {
        jdbc = new JdbcTemplate(source);
        tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        inspections = new WorkspaceInspectionRepository(jdbc, tx);
        availability = new WorkspaceAvailabilityRepository(jdbc, tx);
        jdbc.execute("delete from workspace_inspections");
        jdbc.execute("update inspection_capacity set metadata_count=0,queued_count=0,running_count=0,result_bytes=0 where singleton=true");
        jdbc.execute("delete from workspace_availability");
        actor = UUID.randomUUID();
        var copy = new WorkspaceRepository(jdbc, tx).register(actor, "bootstrap", "Repo", "/srv/" + actor);
        copyId = copy.workspaceCopyId();
        var sessions = new SessionRepository(jdbc, tx);
        var agent = sessions.registerAgent(actor, "codex");
        agentId = agent.agentId();
        stateId = agent.stateNamespaceId();
        session = sessions.create(actor, agentId, copyId, null).sessionId();
        available(Instant.now());
    }

    private void available(Instant observedAt) {
        availability.publish(new WorkspaceAvailabilityRepository.Observation(actor, agentId, copyId, stateId, "READY", observedAt, ""));
    }

    private InspectionRequest listRequest() { return new InspectionRequest(session, InspectionOperation.LIST, "", null); }

    private InspectionView create(String key) { return inspections.create(actor, copyId, key, listRequest()); }

    private InspectionView readyView(UUID id) {
        return new InspectionView(id, "READY", InspectionOperation.LIST,
            List.of(new FileEntry("a.txt", "a.txt", "file", 3, Instant.now())), null, null, false, null, Instant.now(), "observed", false, List.of());
    }

    @Test void createRequiresAFreshAvailableObservation() {
        jdbc.execute("delete from workspace_availability");
        assertEquals(ErrorCode.STATE_CONFLICT, assertThrows(RepositoryException.class, () -> create("k1")).code());
        availability.publish(new WorkspaceAvailabilityRepository.Observation(actor, agentId, copyId, stateId, "UNAVAILABLE", Instant.now(), ""));
        assertEquals(ErrorCode.STATE_CONFLICT, assertThrows(RepositoryException.class, () -> create("k2")).code());
        available(Instant.now().minusSeconds(31));
        assertEquals(ErrorCode.STATE_CONFLICT, assertThrows(RepositoryException.class, () -> create("k3")).code());
        available(Instant.now());
        assertEquals("QUEUED", create("k4").status());
        assertEquals(1L, jdbc.queryForObject("select metadata_count from inspection_capacity where singleton=true", Long.class));
        assertEquals(1L, jdbc.queryForObject("select queued_count from inspection_capacity where singleton=true", Long.class));
    }

    @Test void createIsIdempotentPerActorAndKeyAndConflictsOnDifferentPayload() {
        InspectionView first = create("stable");
        InspectionView replay = create("stable");
        assertEquals(first.inspectionId(), replay.inspectionId());
        assertEquals(1, jdbc.queryForObject("select count(*) from workspace_inspections where actor_id=?", Integer.class, actor));
        var conflict = assertThrows(RepositoryException.class,
            () -> inspections.create(actor, copyId, "stable", new InspectionRequest(session, InspectionOperation.PREVIEW, "a.txt", null)));
        assertEquals(ErrorCode.IDEMPOTENCY_CONFLICT, conflict.code());
        assertEquals(1L, jdbc.queryForObject("select metadata_count from inspection_capacity where singleton=true", Long.class));
    }

    @Test void createRejectsForeignSessionsAndAbsolutePaths() {
        UUID other = UUID.randomUUID();
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(RepositoryException.class,
            () -> inspections.create(other, copyId, "k", listRequest())).code());
        assertEquals(ErrorCode.INVALID_REQUEST, assertThrows(RepositoryException.class,
            () -> inspections.create(actor, copyId, "k2", new InspectionRequest(session, InspectionOperation.PREVIEW, "/etc/passwd", null))).code());
        assertEquals(ErrorCode.INVALID_REQUEST, assertThrows(RepositoryException.class,
            () -> inspections.create(actor, copyId, "k3", new InspectionRequest(session, InspectionOperation.PREVIEW, "../../secret", null))).code());
        assertEquals(ErrorCode.INVALID_REQUEST, assertThrows(RepositoryException.class,
            () -> inspections.create(actor, copyId, "k4", new InspectionRequest(session, InspectionOperation.PREVIEW, "", null))).code());
    }

    @Test void queueAndMetadataQuotaRejectNewJobs() {
        jdbc.update("""
            insert into workspace_inspections(inspection_id,actor_id,session_id,workspace_copy_id,operation,relative_path,directory_after,idempotency_key,payload_hash,status,created_at,updated_at,expires_at,deadline_at)
            select gen_random_uuid(),?,?,?,'LIST','','','seed-'||g,repeat('a',64),'QUEUED',now(),now(),now()+interval '24 hours',now()+interval '60 seconds' from generate_series(1,64) g""",
            actor, session, copyId);
        jdbc.update("update inspection_capacity set metadata_count=64, queued_count=64 where singleton=true");
        assertEquals(ErrorCode.RUNTIME_UNAVAILABLE, assertThrows(RepositoryException.class, () -> create("overflow")).code());
    }

    @Test void onlyOneConcurrentClaimWins() throws Exception {
        create("job");
        var barrier = new CyclicBarrier(2);
        var pool = Executors.newFixedThreadPool(2);
        try {
            Callable<Optional<WorkspaceInspectionRepository.InspectionClaim>> attempt = () -> { barrier.await(10, TimeUnit.SECONDS); return inspections.claim(); };
            var first = pool.submit(attempt);
            var second = pool.submit(attempt);
            long claimed = (first.get(15, TimeUnit.SECONDS).isPresent() ? 1 : 0) + (second.get(15, TimeUnit.SECONDS).isPresent() ? 1 : 0);
            assertEquals(1, claimed, "the single running slot admits exactly one claim");
        } finally { pool.shutdownNow(); }
        assertEquals(1L, jdbc.queryForObject("select running_count from inspection_capacity where singleton=true", Long.class));
        assertEquals("RUNNING", jdbc.queryForObject("select status from workspace_inspections", String.class));
    }

    @Test void staleTokenCannotCompleteAndRepeatCompletionIsIdempotent() {
        create("job");
        var claim = inspections.claim().orElseThrow();
        var stale = new WorkspaceInspectionRepository.InspectionClaim(claim.inspectionId(), claim.actorId(), claim.sessionId(),
            claim.workspaceCopyId(), UUID.randomUUID(), claim.operation(), claim.relativePath(), claim.directoryAfter());
        assertFalse(inspections.complete(stale, readyView(claim.inspectionId())), "an old token must not complete the job");
        assertTrue(inspections.complete(claim, readyView(claim.inspectionId())));
        assertTrue(inspections.complete(claim, readyView(claim.inspectionId())), "the same token completing a READY job is idempotent");
        assertEquals(0L, jdbc.queryForObject("select running_count from inspection_capacity where singleton=true", Long.class));
        assertNotNull(jdbc.queryForObject("select result_json from workspace_inspections", String.class));
        assertEquals(1, inspections.read(actor, claim.inspectionId()).entries().size());
    }

    @Test void failIsExactIdempotentAndNeverDowngradesReady() {
        create("job");
        var claim = inspections.claim().orElseThrow();
        assertTrue(inspections.fail(claim, "JOB_TIMEOUT"));
        assertTrue(inspections.fail(claim, "JOB_TIMEOUT"), "a repeated identical failure is idempotent");
        assertFalse(inspections.fail(claim, "OTHER"), "a different code does not re-terminate the job");
        assertEquals("JOB_TIMEOUT", inspections.read(actor, claim.inspectionId()).errorCode());

        create("job2");
        var second = inspections.claim().orElseThrow();
        assertTrue(inspections.complete(second, readyView(second.inspectionId())));
        assertFalse(inspections.fail(second, "JOB_TIMEOUT"), "a READY job is never downgraded to FAILED");
    }

    @Test
    void failureWaitsForCapacityBeforeTakingJobLock() throws Exception {
        create("job");
        var claim = inspections.claim().orElseThrow();

        try (Connection holder = source.getConnection(); Connection probe = source.getConnection()) {
            // Connection A: hold the single capacity row lock for the whole blocking window.
            holder.setAutoCommit(false);
            try (var rs = holder.createStatement().executeQuery("select singleton from inspection_capacity where singleton=true for update")) {
                assertTrue(rs.next(), "connection A holds the inspection_capacity row lock");
            }

            var pool = Executors.newSingleThreadExecutor();
            var failing = pool.submit(() -> inspections.fail(claim, "JOB_TIMEOUT"));
            try {
                boolean blocked = false;
                try (Connection watcher = source.getConnection();
                     var ps = watcher.prepareStatement(
                         "select pid from pg_stat_activity where datname=? and state='active' and wait_event_type='Lock' and pid<>pg_backend_pid()")) {
                    ps.setString(1, watcher.getCatalog());
                    for (int i = 0; i < 50 && !blocked; i++) {
                        try (var rs = ps.executeQuery()) {
                            blocked = rs.next();
                        }
                        if (!blocked) Thread.sleep(100);
                    }
                }
                assertTrue(blocked, "the failing transaction must block on a row lock while capacity is held");

                // Connection C: the job row must stay free while fail waits for capacity.
                probe.setAutoCommit(false);
                String nowaitFailure = null;
                try (var rs = probe.createStatement().executeQuery(
                        "select status from workspace_inspections where inspection_id='" + claim.inspectionId() + "' for update nowait")) {
                    assertTrue(rs.next());
                    assertEquals("RUNNING", rs.getString(1), "the job row is untouched while fail waits for capacity");
                } catch (SQLException contention) {
                    nowaitFailure = contention.getMessage();
                }
                assertNull(nowaitFailure, "the job row must not be locked before the capacity lock; got: " + nowaitFailure);
                probe.rollback();

                // Releasing A lets B finish cleanly: no SQLSTATE 40P01, no retry loop.
                holder.rollback();
                assertTrue(failing.get(10, TimeUnit.SECONDS), "fail succeeds once the capacity lock is released");
            } finally {
                failing.cancel(true);
                pool.shutdownNow();
                holder.rollback();
                probe.rollback();
                assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS), "the failing thread must terminate in a bounded way");
            }

            // Concurrent invariants: no double decrement, counters match reality.
            assertEquals("FAILED", jdbc.queryForObject("select status from workspace_inspections where inspection_id=?", String.class, claim.inspectionId()));
            assertTrue(inspections.fail(claim, "JOB_TIMEOUT"), "a repeated identical failure stays idempotent after the lock wait");
            long runningCount = jdbc.queryForObject("select running_count from inspection_capacity where singleton=true", Long.class);
            long runningRows = jdbc.queryForObject("select count(*) from workspace_inspections where status='RUNNING'", Long.class);
            assertEquals(runningRows, runningCount, "running_count must equal the number of RUNNING rows");
            assertEquals(0L, runningCount, "the failed job releases its single running slot exactly once");
        }
    }

    @Test void readIsActorScopedAndExpiresAfterRetention() {
        create("job");
        UUID id = jdbc.queryForObject("select inspection_id from workspace_inspections", UUID.class);
        InspectionView queued = inspections.read(actor, id);
        assertEquals("QUEUED", queued.status());
        assertTrue(queued.entries().isEmpty(), "a queued job returns no entries");
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(RepositoryException.class, () -> inspections.read(UUID.randomUUID(), id)).code());
        jdbc.update("update workspace_inspections set expires_at=now()-interval '1 minute' where inspection_id=?", id);
        assertEquals(ErrorCode.INSPECTION_EXPIRED, assertThrows(RepositoryException.class, () -> inspections.read(actor, id)).code());
    }

    @Test void releaseOnlyDeletesTerminalJobsAndIsIdempotent() {
        create("live");
        var claim = inspections.claim().orElseThrow();
        assertEquals(ErrorCode.STATE_CONFLICT, assertThrows(RepositoryException.class, () -> inspections.release(actor, claim.inspectionId())).code());
        assertTrue(inspections.complete(claim, readyView(claim.inspectionId())));
        assertThrows(RepositoryException.class, () -> inspections.release(UUID.randomUUID(), claim.inspectionId()));
        inspections.release(actor, claim.inspectionId());
        inspections.release(actor, claim.inspectionId());
        inspections.release(actor, UUID.randomUUID());
        assertEquals(0, jdbc.queryForObject("select count(*) from workspace_inspections", Integer.class));
        assertEquals(0L, jdbc.queryForObject("select metadata_count from inspection_capacity where singleton=true", Long.class));
        assertEquals(0L, jdbc.queryForObject("select result_bytes from inspection_capacity where singleton=true", Long.class));
    }

    @Test void expireCollectsOnlyTerminalRowsAndReleasesCapacity() {
        create("terminal");
        var claim = inspections.claim().orElseThrow();
        assertTrue(inspections.complete(claim, readyView(claim.inspectionId())));
        create("queued");
        var running = inspections.claim().orElseThrow();
        jdbc.update("update workspace_inspections set expires_at=now()-interval '1 hour'");

        assertEquals(1, inspections.expire(Instant.now(), 100), "only the terminal row is collected; the RUNNING job survives");
        assertEquals("RUNNING", jdbc.queryForObject("select status from workspace_inspections where inspection_id=?", String.class, running.inspectionId()));
        assertEquals(0L, jdbc.queryForObject("select result_bytes from inspection_capacity where singleton=true", Long.class));
        assertEquals(0, inspections.expire(Instant.now(), 100), "a RUNNING row is never expired");
    }

    @Test void failInterruptedClaimsRetiresRunningJobsAndAllowsRecreate() {
        create("before-crash");
        var claim = inspections.claim().orElseThrow();
        inspections.failInterruptedClaims();
        assertEquals("FAILED", inspections.read(actor, claim.inspectionId()).status());
        assertEquals("RUNNER_RESTARTED", inspections.read(actor, claim.inspectionId()).errorCode());
        assertEquals(0L, jdbc.queryForObject("select running_count from inspection_capacity where singleton=true", Long.class));
        assertEquals("QUEUED", create("after-crash").status(), "the user retries with a new key and gets a new job");
    }

    @Test void resultCapacityExhaustionFailsTheJob() {
        create("budget");
        var claim = inspections.claim().orElseThrow();
        jdbc.update("update inspection_capacity set result_bytes=? where singleton=true", WorkspaceInspectionRepository.MAX_RESULT_BYTES_GLOBAL);
        assertFalse(inspections.complete(claim, readyView(claim.inspectionId())));
        assertEquals("FAILED", inspections.read(actor, claim.inspectionId()).status());
        assertEquals("RESULT_CAPACITY", inspections.read(actor, claim.inspectionId()).errorCode());
        assertEquals(0L, jdbc.queryForObject("select running_count from inspection_capacity where singleton=true", Long.class));
    }

    @Test void rollbackLeavesCapacityCountsIntact() {
        jdbc.execute("create function test_reject_inspection() returns trigger language plpgsql as $$ begin raise exception 'boom'; end $$");
        jdbc.execute("create trigger test_reject_inspection before insert on workspace_inspections for each row execute function test_reject_inspection()");
        try {
            assertThrows(RuntimeException.class, () -> create("rolled-back"));
        } finally {
            jdbc.execute("drop trigger test_reject_inspection on workspace_inspections");
            jdbc.execute("drop function test_reject_inspection()");
        }
        assertEquals(0, jdbc.queryForObject("select count(*) from workspace_inspections", Integer.class));
        assertEquals(0L, jdbc.queryForObject("select metadata_count from inspection_capacity where singleton=true", Long.class));
        assertEquals(0L, jdbc.queryForObject("select queued_count from inspection_capacity where singleton=true", Long.class));
    }

    @Test void expiredQueuedJobsBecomeQueueTimeoutsOnClaim() {
        create("slow");
        jdbc.update("update workspace_inspections set deadline_at=now()-interval '1 second'");
        assertTrue(inspections.claim().isEmpty(), "a timed-out queued job is never claimed");
        assertEquals("FAILED", jdbc.queryForObject("select status from workspace_inspections", String.class));
        assertEquals("JOB_QUEUE_TIMEOUT", jdbc.queryForObject("select error_code from workspace_inspections", String.class));
        assertEquals(0L, jdbc.queryForObject("select queued_count from inspection_capacity where singleton=true", Long.class));
    }

    @Test void oldReadyJsonWithoutBinaryAndWarningsStillReads() {
        create("legacy");
        var claim = inspections.claim().orElseThrow();
        assertTrue(inspections.complete(claim, readyView(claim.inspectionId())));
        // Reproduce a pre-diagnostics READY result_json by stripping the new fields.
        jdbc.update("update workspace_inspections set result_json = result_json - 'binary' - 'warnings' where inspection_id=?", claim.inspectionId());
        var view = inspections.read(actor, claim.inspectionId());
        assertFalse(view.binary(), "a legacy READY row reads as non-binary");
        assertTrue(view.warnings().isEmpty(), "a legacy READY row reads with no warnings");
        assertEquals(1, view.entries().size(), "the rest of the view survives the compatibility read");
    }

    @Test void wrongTypeOrExplicitNullBinaryIsStillRejected() {
        create("typed");
        var claim = inspections.claim().orElseThrow();
        assertTrue(inspections.complete(claim, readyView(claim.inspectionId())));
        jdbc.update("update workspace_inspections set result_json = jsonb_set(result_json, '{binary}', '\"yes\"') where inspection_id=?", claim.inspectionId());
        assertThrows(RuntimeException.class, () -> inspections.read(actor, claim.inspectionId()),
            "a wrong-typed binary field stays a strict failure");
        jdbc.update("update workspace_inspections set result_json = jsonb_set(result_json, '{binary}', 'null') where inspection_id=?", claim.inspectionId());
        assertThrows(RuntimeException.class, () -> inspections.read(actor, claim.inspectionId()),
            "an explicit binary null stays a strict failure");
    }

    @Test void warningsNullNormalizesToAnEmptyList() {
        create("normalized");
        var claim = inspections.claim().orElseThrow();
        assertTrue(inspections.complete(claim, readyView(claim.inspectionId())));
        jdbc.update("update workspace_inspections set result_json = jsonb_set(result_json, '{warnings}', 'null') where inspection_id=?", claim.inspectionId());
        assertTrue(inspections.read(actor, claim.inspectionId()).warnings().isEmpty(), "a null warnings array is normalized, never rejected");
    }

    static String required(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank()) throw new IllegalStateException("Required integration configuration missing: " + key);
        return value;
    }
}
