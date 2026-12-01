package dev.agentsmaster.persistence;

import dev.agentsmaster.adapter_api.ArtifactView;
import dev.agentsmaster.adapter_api.ErrorCode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

/** Real PostgreSQL proof for reservation accounting, pin survival, GC and idempotent upload. */
class ArtifactQuotaIT {
    static JdbcTemplate admin;
    static javax.sql.DataSource source;
    static String schema;
    JdbcTemplate jdbc;
    TransactionTemplate tx;
    ArtifactRepository artifacts;
    UUID actor, session, copyId, stateId;

    @BeforeAll static void database() {
        String url = required("AGENTSMASTER_TEST_JDBC_URL"), user = required("AGENTSMASTER_TEST_JDBC_USER"), password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        assertEquals("180006", admin.queryForObject("show server_version_num", String.class));
        schema = "task12art_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + schema);
        source = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema, user, password);
        Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
    }
    @AfterAll static void clean() { if (schema != null) admin.execute("drop schema " + schema + " cascade"); }

    @BeforeEach void fixture() {
        jdbc = new JdbcTemplate(source);
        tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        artifacts = new ArtifactRepository(jdbc, tx);
        jdbc.execute("delete from task_attachments");
        jdbc.execute("delete from workspace_inspections");
        jdbc.execute("delete from artifacts");
        jdbc.update("update artifact_capacity set metadata_count=0,reserved_bytes=0 where singleton=true");
        actor = UUID.randomUUID();
        var workspaces = new WorkspaceRepository(jdbc, tx);
        var sessions = new SessionRepository(jdbc, tx);
        var copy = workspaces.register(actor, "bootstrap", "Repo", "/srv/" + actor);
        copyId = copy.workspaceCopyId();
        var agent = sessions.registerAgent(actor, "codex");
        session = sessions.create(actor, agent.agentId(), copyId, null).sessionId();
        stateId = jdbc.queryForObject("select state_namespace_id from sessions where session_id=?", UUID.class, session);
    }

    private ArtifactRepository.ArtifactOwner owner() { return new ArtifactRepository.ArtifactOwner(actor, session, copyId); }

    private ArtifactView upload(String name, byte[] bytes) {
        String sha = ArtifactControllerHash.sha256(bytes);
        return artifacts.upload(owner(), UUID.randomUUID().toString(), name, "text/plain; charset=utf-8", bytes, sha);
    }

    private UUID seedDraft(long reserved) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
            insert into artifacts(artifact_id,actor_id,session_id,storage_key,mime,size_bytes,workspace_copy_id,display_name,status,purpose,reserved_bytes,created_at,expires_at,creation_token)
            values (?,?,?,?,?,0,?,?,'DRAFT','PREVIEW',?,now(),now()+interval '60 seconds',?)""",
            id, actor, session, "pg:" + id, "text/plain", copyId, "seed.txt", reserved, UUID.randomUUID());
        jdbc.update("update artifact_capacity set metadata_count=metadata_count+1,reserved_bytes=reserved_bytes+? where singleton=true", reserved);
        return id;
    }

    private UUID seedTask(String state) {
        UUID task = UUID.randomUUID();
        jdbc.update("insert into tasks(task_id,actor_id,session_id,workspace_copy_id,state_namespace_id,text,state) values (?,?,?,?,?,?,?)",
            task, actor, session, copyId, stateId, "task text", state);
        return task;
    }

    private void attach(UUID task, UUID artifactId) {
        jdbc.update("insert into task_attachments(task_id,actor_id,artifact_id,ordinal) values (?,?,?,0)", task, actor, artifactId);
    }

    /** A STOPPED binding with confirmed stop, SETTLED replay and a replay fence for the exact epoch. */
    private UUID seedStoppedRuntime(UUID task, long epoch) {
        jdbc.update("update tasks set runtime_epoch=? where task_id=?", epoch, task);
        UUID runtime = UUID.randomUUID();
        jdbc.update("""
            insert into runtime_bindings(runtime_id,actor_id,session_id,task_id,workspace_copy_id,state_namespace_id,agent_id,resource_profile_id,template_id,epoch,status,container_id)
            select ?,t.actor_id,t.session_id,t.task_id,t.workspace_copy_id,t.state_namespace_id,s.agent_id,'standard','codex-0.162.1',?,'STOPPED','cid'
            from tasks t join sessions s on s.session_id=t.session_id where t.task_id=?""", runtime, epoch, task);
        jdbc.update("insert into runtime_recovery(runtime_id,last_known_dispatch_status,replay_state,stop_confirmed) values (?,'STOPPED','SETTLED',true)", runtime);
        jdbc.update("insert into task_replay_fences(task_id) values (?)", task);
        return runtime;
    }

    @Test void concurrentUploadReservationsNeverExceedActorBudget() throws Exception {
        for (int index = 0; index < 31; index++) seedDraft(2L * 1024 * 1024);
        assertEquals(62L * 1024 * 1024, jdbc.queryForObject("select reserved_bytes from artifact_capacity where singleton=true", Long.class));
        var spec = new ArtifactRepository.ArtifactSpec("a.txt", "text/plain", "PREVIEW", 2L * 1024 * 1024, null);
        var start = new CountDownLatch(1);
        var succeeded = new AtomicInteger();
        var rejected = new AtomicInteger();
        Runnable attempt = () -> {
            try {
                start.await();
                artifacts.reserve(owner(), spec);
                succeeded.incrementAndGet();
            } catch (RepositoryException expected) { rejected.incrementAndGet(); }
            catch (Exception failure) { throw new RuntimeException(failure); }
        };
        var first = new Thread(attempt); var second = new Thread(attempt);
        first.start(); second.start(); start.countDown(); first.join(); second.join();
        assertEquals(1, succeeded.get(), "exactly one concurrent reservation fits the actor budget");
        assertEquals(1, rejected.get());
        long actorBytes = jdbc.queryForObject("select coalesce(sum(reserved_bytes),0) from artifacts where actor_id=?", Long.class, actor);
        assertTrue(actorBytes <= ArtifactRepository.MAX_RESERVED_BYTES_ACTOR);
        long capacityBytes = jdbc.queryForObject("select reserved_bytes from artifact_capacity where singleton=true", Long.class);
        assertEquals(actorBytes, capacityBytes);
    }

    @Test void failedReadyKeepsContentInvisibleAndAbandonReleasesCapacity() {
        byte[] data = "hello 世界".getBytes(StandardCharsets.UTF_8);
        var reservation = artifacts.reserve(owner(), new ArtifactRepository.ArtifactSpec("x.txt", "text/plain", "PREVIEW", data.length, null));
        artifacts.append(reservation, 0, data);
        var failure = assertThrows(RepositoryException.class, () -> artifacts.ready(reservation, data.length, "0".repeat(64)));
        assertEquals(ErrorCode.STATE_CONFLICT, failure.code());
        assertEquals("DRAFT", jdbc.queryForObject("select status from artifacts where artifact_id=?", String.class, reservation.artifactId()));
        var unavailable = assertThrows(RepositoryException.class, () -> artifacts.metadata(actor, reservation.artifactId()));
        assertEquals(ErrorCode.ARTIFACT_EXPIRED, unavailable.code());
        artifacts.abandon(reservation);
        assertEquals(0, jdbc.queryForObject("select count(*) from artifacts where artifact_id=?", Integer.class, reservation.artifactId()));
        assertEquals(0L, jdbc.queryForObject("select reserved_bytes from artifact_capacity where singleton=true", Long.class));
        assertEquals(0L, jdbc.queryForObject("select metadata_count from artifact_capacity where singleton=true", Long.class));
    }

    @Test void chunkContinuityAndOversizeAreRejected() {
        var reservation = artifacts.reserve(owner(), new ArtifactRepository.ArtifactSpec("x.txt", "text/plain", "EXPORT", 32, null));
        assertThrows(RepositoryException.class, () -> artifacts.append(reservation, 1, new byte[]{1}));
        assertThrows(RepositoryException.class, () -> artifacts.append(reservation, 0, new byte[ArtifactRepository.MAX_CHUNK_BYTES + 1]));
        artifacts.append(reservation, 0, new byte[]{1, 2});
        artifacts.append(reservation, 1, new byte[]{3});
        var view = artifacts.ready(reservation, 3, ArtifactControllerHash.sha256(new byte[]{1, 2, 3}));
        assertEquals(3, view.sizeBytes());
    }

    @Test void pinnedAttachmentSurvivesExpiryUntilReleasedThenGcReclaimsCapacity() {
        byte[] data = "pinned content".getBytes(StandardCharsets.UTF_8);
        ArtifactView view = upload("note.txt", data);
        UUID task = seedTask("cancelled");
        jdbc.update("insert into task_attachments(task_id,actor_id,artifact_id,ordinal) values (?,?,?,0)", task, actor, view.artifactId());
        jdbc.update("update artifacts set expires_at=now()-interval '1 minute' where artifact_id=?", view.artifactId());

        int collected = artifacts.expire(Instant.now(), 100);
        assertEquals(0, collected, "a pinned artifact is not collected even after its TTL");
        assertEquals(data.length, artifacts.metadata(actor, view.artifactId()).sizeBytes(), "expired but pinned content stays readable");
        assertEquals(data.length, artifacts.readChunk(actor, view.artifactId(), 0).orElseThrow().bytes().length);

        int released = artifacts.releaseTerminalPins(Instant.now(), 100);
        assertEquals(1, released, "terminal task without a live runtime releases its pins");
        assertEquals(1, artifacts.expire(Instant.now(), 100));
        assertEquals(0, jdbc.queryForObject("select count(*) from artifacts where artifact_id=?", Integer.class, view.artifactId()));
        assertEquals(0L, jdbc.queryForObject("select reserved_bytes from artifact_capacity where singleton=true", Long.class));
        assertEquals(0L, jdbc.queryForObject("select metadata_count from artifact_capacity where singleton=true", Long.class));
    }

    @Test void unpinnedExpiredContentBecomesGoneAfterGc() {
        ArtifactView view = upload("note.txt", "abc".getBytes(StandardCharsets.UTF_8));
        jdbc.update("update artifacts set expires_at=now()-interval '1 minute' where artifact_id=?", view.artifactId());
        assertEquals(1, artifacts.expire(Instant.now(), 100));
        var gone = assertThrows(RepositoryException.class, () -> artifacts.metadata(actor, view.artifactId()));
        assertEquals(ErrorCode.NOT_FOUND, gone.code(), "collected metadata is gone, not merely expired");
    }

    @Test void discardShortensTemporaryRetentionAndRejectsAttachments() {
        var preview = artifacts.reserve(owner(), new ArtifactRepository.ArtifactSpec("p.txt", "text/plain", "PREVIEW", 3, null));
        artifacts.append(preview, 0, new byte[]{1, 2, 3});
        ArtifactView ready = artifacts.ready(preview, 3, ArtifactControllerHash.sha256(new byte[]{1, 2, 3}));
        artifacts.discard(actor, ready.artifactId());
        Instant expires = jdbc.queryForObject("select expires_at from artifacts where artifact_id=?", java.sql.Timestamp.class, ready.artifactId()).toInstant();
        assertTrue(expires.isBefore(Instant.now().plusSeconds(121)));
        artifacts.discard(actor, ready.artifactId());

        ArtifactView attachment = upload("a.txt", "abc".getBytes(StandardCharsets.UTF_8));
        var rejected = assertThrows(RepositoryException.class, () -> artifacts.discard(actor, attachment.artifactId()));
        assertEquals(ErrorCode.STATE_CONFLICT, rejected.code());
        artifacts.discard(UUID.randomUUID(), UUID.randomUUID());
    }

    @Test void idempotentUploadReturnsOriginalAndConflictsOnDifferentBytes() {
        byte[] first = "one".getBytes(StandardCharsets.UTF_8);
        ArtifactView view = artifacts.upload(owner(), "stable-key", "a.txt", "text/plain; charset=utf-8", first, ArtifactControllerHash.sha256(first));
        ArtifactView replay = artifacts.upload(owner(), "stable-key", "a.txt", "text/plain; charset=utf-8", first, ArtifactControllerHash.sha256(first));
        assertEquals(view.artifactId(), replay.artifactId());
        assertEquals(1, jdbc.queryForObject("select count(*) from artifacts where actor_id=?", Integer.class, actor));
        byte[] changed = "two".getBytes(StandardCharsets.UTF_8);
        var conflict = assertThrows(RepositoryException.class,
            () -> artifacts.upload(owner(), "stable-key", "a.txt", "text/plain; charset=utf-8", changed, ArtifactControllerHash.sha256(changed)));
        assertEquals(ErrorCode.IDEMPOTENCY_CONFLICT, conflict.code());
    }

    @Test void validateForSubmitLockedEnforcesOwnershipPurposeAndBudget() {
        ArtifactView attachment = upload("a.txt", "abc".getBytes(StandardCharsets.UTF_8));
        ArtifactView preview = artifacts.ready(artifacts.reserve(owner(), new ArtifactRepository.ArtifactSpec("p.txt", "text/plain", "PREVIEW", 1, null)), 0, ArtifactControllerHash.sha256(new byte[0]));
        var views = artifacts.validateForSubmitLocked(actor, session, copyId, List.of(attachment.artifactId()));
        assertEquals(1, views.size());
        assertEquals(attachment.artifactId(), views.getFirst().artifactId());

        assertEquals(ErrorCode.NOT_FOUND, assertThrows(RepositoryException.class,
            () -> artifacts.validateForSubmitLocked(actor, UUID.randomUUID(), copyId, List.of(attachment.artifactId()))).code());
        assertEquals(ErrorCode.ARTIFACT_EXPIRED, assertThrows(RepositoryException.class,
            () -> artifacts.validateForSubmitLocked(actor, session, copyId, List.of(preview.artifactId()))).code());
        assertEquals(ErrorCode.INVALID_REQUEST, assertThrows(RepositoryException.class,
            () -> artifacts.validateForSubmitLocked(actor, session, copyId, List.of(attachment.artifactId(), attachment.artifactId()))).code());
        var tooMany = new ArrayList<UUID>();
        for (int index = 0; index < 5; index++) tooMany.add(UUID.randomUUID());
        assertEquals(ErrorCode.INVALID_REQUEST, assertThrows(RepositoryException.class,
            () -> artifacts.validateForSubmitLocked(actor, session, copyId, tooMany)).code());
    }

    @Test void foreignActorNeverSeesAnotherActorsContent() {
        ArtifactView view = upload("a.txt", "secret".getBytes(StandardCharsets.UTF_8));
        UUID other = UUID.randomUUID();
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(RepositoryException.class, () -> artifacts.metadata(other, view.artifactId())).code());
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(RepositoryException.class, () -> artifacts.readChunk(other, view.artifactId(), 0)).code());
        assertThrows(RepositoryException.class, () -> artifacts.discard(other, view.artifactId()));
    }

    @Test void reservationWaitsForTheCapacityRowLock() throws Exception {
        var lockHeld = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var holder = new Thread(() -> tx.executeWithoutResult(status -> {
            jdbc.query("select singleton from artifact_capacity where singleton=true for update", rs -> {});
            lockHeld.countDown();
            try { release.await(15, TimeUnit.SECONDS); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        }));
        holder.start();
        assertTrue(lockHeld.await(10, TimeUnit.SECONDS), "the test transaction must hold the capacity row lock");
        var pool = Executors.newSingleThreadExecutor();
        try {
            var future = pool.submit(() -> artifacts.reserve(owner(), new ArtifactRepository.ArtifactSpec("r.txt", "text/plain", "PREVIEW", 1, null)));
            assertThrows(TimeoutException.class, () -> future.get(800, TimeUnit.MILLISECONDS),
                "a reservation must block on the capacity row lock instead of racing two uploads");
            release.countDown();
            assertNotNull(future.get(15, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            pool.shutdownNow();
            holder.join(5_000);
        }
    }

    @Test void releaseTerminalPinsRequiresStopConfirmedSettledReplayAndFence() {
        ArtifactView view = upload("a.txt", "abc".getBytes(StandardCharsets.UTF_8));
        UUID task = seedTask("failed");
        jdbc.update("insert into task_attachments(task_id,actor_id,artifact_id,ordinal) values (?,?,?,0)", task, actor, view.artifactId());
        UUID runtime = UUID.randomUUID();
        jdbc.update("""
            insert into runtime_bindings(runtime_id,actor_id,session_id,task_id,workspace_copy_id,state_namespace_id,agent_id,resource_profile_id,template_id,epoch,status,container_id)
            select ?,t.actor_id,t.session_id,t.task_id,t.workspace_copy_id,t.state_namespace_id,s.agent_id,'standard','codex-0.162.1',1,'STOPPED','cid'
            from tasks t join sessions s on s.session_id=t.session_id where t.task_id=?""", runtime, task);
        jdbc.update("update tasks set runtime_epoch=1 where task_id=?", task);
        jdbc.update("insert into runtime_recovery(runtime_id,last_known_dispatch_status,replay_state,stop_confirmed) values (?,?,?,?)", runtime, "STOPPED", "OPEN", true);

        assertEquals(0, artifacts.releaseTerminalPins(Instant.now(), 100), "a live runtime without a fence keeps its pins");
        jdbc.update("insert into task_replay_fences(task_id) values (?)", task);
        assertEquals(0, artifacts.releaseTerminalPins(Instant.now(), 100), "an OPEN replay keeps its pins");
        jdbc.update("update runtime_recovery set stop_confirmed=false where runtime_id=?", runtime);
        jdbc.update("update runtime_recovery set replay_state='SETTLED' where runtime_id=?", runtime);
        assertEquals(0, artifacts.releaseTerminalPins(Instant.now(), 100), "an unconfirmed stop keeps its pins");
        jdbc.update("update runtime_recovery set stop_confirmed=true where runtime_id=?", runtime);
        assertEquals(1, artifacts.releaseTerminalPins(Instant.now(), 100));
        assertEquals(0, jdbc.queryForObject("select count(*) from task_attachments where task_id=?", Integer.class, task));
        assertEquals(0, artifacts.releaseTerminalPins(Instant.now(), 100), "a repeat cleanup after release is a no-op");
        assertEquals(1, jdbc.queryForObject("select count(*) from artifacts where artifact_id=?", Integer.class, view.artifactId()),
            "releasing a pin removes only the content reference; artifact metadata stays for the history manifest");

        // The exact current generation is required: a binding whose epoch differs from tasks.runtime_epoch never releases.
        ArtifactView staleEpochView = upload("stale-epoch.txt", "bcd".getBytes(StandardCharsets.UTF_8));
        UUID staleEpoch = seedTask("succeeded");
        attach(staleEpoch, staleEpochView.artifactId());
        jdbc.update("update tasks set runtime_epoch=1 where task_id=?", staleEpoch);
        UUID staleEpochRuntime = UUID.randomUUID();
        jdbc.update("""
            insert into runtime_bindings(runtime_id,actor_id,session_id,task_id,workspace_copy_id,state_namespace_id,agent_id,resource_profile_id,template_id,epoch,status,container_id)
            select ?,t.actor_id,t.session_id,t.task_id,t.workspace_copy_id,t.state_namespace_id,s.agent_id,'standard','codex-0.162.1',2,'STOPPED','cid'
            from tasks t join sessions s on s.session_id=t.session_id where t.task_id=?""", staleEpochRuntime, staleEpoch);
        jdbc.update("insert into runtime_recovery(runtime_id,last_known_dispatch_status,replay_state,stop_confirmed) values (?,'STOPPED','SETTLED',true)", staleEpochRuntime);
        jdbc.update("insert into task_replay_fences(task_id) values (?)", staleEpoch);
        assertEquals(0, artifacts.releaseTerminalPins(Instant.now(), 100), "an epoch mismatch is not the current stopped runtime");
        assertEquals(1, jdbc.queryForObject("select count(*) from task_attachments where task_id=?", Integer.class, staleEpoch));
        jdbc.update("update tasks set runtime_epoch=2 where task_id=?", staleEpoch);
        assertEquals(1, artifacts.releaseTerminalPins(Instant.now(), 100), "the exact current epoch proof releases the pin");

        // A waiting task is never terminal: even a perfect no-runtime fixture keeps its pins.
        UUID waiting = seedTask("waiting_user");
        attach(waiting, upload("waiting.txt", "w".getBytes(StandardCharsets.UTF_8)).artifactId());
        jdbc.update("insert into task_replay_fences(task_id) values (?)", waiting);
        assertEquals(0, artifacts.releaseTerminalPins(Instant.now(), 100), "waiting_user tasks are not terminal and keep their pins");
        assertEquals(1, jdbc.queryForObject("select count(*) from task_attachments where task_id=?", Integer.class, waiting));

        // The historical no-runtime branch: cancelled without any binding releases, and stays released.
        UUID plainCancelled = seedTask("cancelled");
        ArtifactView cancelledView = upload("cancelled.txt", "c".getBytes(StandardCharsets.UTF_8));
        attach(plainCancelled, cancelledView.artifactId());
        assertEquals(1, artifacts.releaseTerminalPins(Instant.now(), 100), "a cancelled task without a runtime releases its pins");
        assertEquals(0, jdbc.queryForObject("select count(*) from task_attachments where task_id=?", Integer.class, plainCancelled));
        jdbc.update("update artifacts set expires_at=now()-interval '1 minute' where artifact_id=?", cancelledView.artifactId());
        assertEquals(1, artifacts.expire(Instant.now(), 100));
        assertNotNull(upload("after-gc.txt", "after-gc".getBytes(StandardCharsets.UTF_8)),
            "a fresh upload succeeds after the GC pass reclaimed the reclaimed artifact capacity");
    }

    @Test void pinnedLegacyExpiredContentStaysUnreadable() {
        UUID legacy = UUID.randomUUID();
        jdbc.update("insert into artifacts(artifact_id,actor_id,session_id,storage_key,mime,size_bytes,status,expires_at) values (?,?,?,?,?,?, 'EXPIRED', now()+interval '1 hour')",
            legacy, actor, session, "pg:" + legacy, "text/plain", 3);
        UUID task = seedTask("cancelled");
        jdbc.update("insert into task_attachments(task_id,actor_id,artifact_id,ordinal) values (?,?,?,0)", task, actor, legacy);
        assertEquals(ErrorCode.ARTIFACT_EXPIRED, assertThrows(RepositoryException.class, () -> artifacts.metadata(actor, legacy)).code(),
            "a pin never makes non-READY legacy bytes readable");
        assertEquals(ErrorCode.ARTIFACT_EXPIRED, assertThrows(RepositoryException.class, () -> artifacts.readChunk(actor, legacy, 0)).code());
    }

    @Test void discardLeavesPinsIntactAndKeepsUnpinnedDownloadsReadable() {
        ArtifactView pinned = readyPreview(new byte[]{1, 2, 3});
        UUID task = seedTask("running");
        jdbc.update("insert into task_attachments(task_id,actor_id,artifact_id,ordinal) values (?,?,?,0)", task, actor, pinned.artifactId());
        assertEquals(ErrorCode.STATE_CONFLICT, assertThrows(RepositoryException.class, () -> artifacts.discard(actor, pinned.artifactId())).code());
        assertEquals(1, jdbc.queryForObject("select count(*) from task_attachments where artifact_id=?", Integer.class, pinned.artifactId()));

        ArtifactView temporary = readyPreview(new byte[]{4, 5, 6});
        artifacts.discard(actor, temporary.artifactId());
        assertEquals(3, artifacts.readChunk(actor, temporary.artifactId(), 0).orElseThrow().bytes().length,
            "a discarded artifact stays downloadable for the grace period");
    }

    private ArtifactView readyPreview(byte[] bytes) {
        var reservation = artifacts.reserve(owner(), new ArtifactRepository.ArtifactSpec("p.txt", "text/plain", "PREVIEW", bytes.length, null));
        artifacts.append(reservation, 0, bytes);
        return artifacts.ready(reservation, bytes.length, ArtifactControllerHash.sha256(bytes));
    }

    @Test void messageArtifactsUseTheSameQuotaReuseAndExpiryWithoutCollidingWithAttachments() {
        byte[] body = "完整消息正文".getBytes(StandardCharsets.UTF_8);
        jdbc.update("""
            insert into completed_messages(actor_id,session_id,task_id,runtime_id,runtime_epoch,message_id,stream,first_seq,last_seq,completed_seq,text,text_bytes,status)
            values (?,?,?,?,?,'m-1','stdout',1,2,2,?,?,'COMPLETE')
            """, actor, session, UUID.randomUUID(), UUID.randomUUID(), 1L, "完整消息正文", body.length);
        jdbc.update("update event_clock set retained_after=0 where singleton=true");

        ArtifactView message = artifacts.getOrCreateMessageArtifact(new EventScope(actor, session), 2L).orElseThrow();
        assertEquals(body.length, message.sizeBytes());
        assertEquals(ArtifactControllerHash.sha256(body), message.sha256());
        assertEquals("MESSAGE", jdbc.queryForObject("select purpose from artifacts where artifact_id=?", String.class, message.artifactId()));
        assertEquals(1L, jdbc.queryForObject("select metadata_count from artifact_capacity where singleton=true", Long.class));
        assertEquals((long) body.length, jdbc.queryForObject("select reserved_bytes from artifact_capacity where singleton=true", Long.class));

        // An ATTACHMENT coexists and adds its own accounting; the reuse must not grow either counter.
        ArtifactView attachment = upload("a.txt", "abc".getBytes(StandardCharsets.UTF_8));
        assertEquals(2L, jdbc.queryForObject("select metadata_count from artifact_capacity where singleton=true", Long.class));
        var replay = artifacts.getOrCreateMessageArtifact(new EventScope(actor, session), 2L).orElseThrow();
        assertEquals(message.artifactId(), replay.artifactId());
        assertEquals(2L, jdbc.queryForObject("select metadata_count from artifact_capacity where singleton=true", Long.class));
        assertEquals(body.length + 3L, jdbc.queryForObject("select reserved_bytes from artifact_capacity where singleton=true", Long.class));

        // Expiring the unpinned message artifact while the attachment survives must reclaim then reserve exactly once.
        jdbc.update("update artifacts set expires_at=now()-interval '1 minute' where artifact_id=?", message.artifactId());
        ArtifactView rebuilt = artifacts.getOrCreateMessageArtifact(new EventScope(actor, session), 2L).orElseThrow();
        assertNotEquals(message.artifactId(), rebuilt.artifactId());
        assertEquals(body.length, rebuilt.sizeBytes());
        assertEquals(2L, jdbc.queryForObject("select metadata_count from artifact_capacity where singleton=true", Long.class));
        assertEquals(1, jdbc.queryForObject("select count(*) from artifacts where artifact_id=?", Integer.class, attachment.artifactId()));
        assertEquals(1, jdbc.queryForObject("select count(*) from artifacts where actor_id=? and purpose='MESSAGE'", Integer.class, actor),
            "the expired message artifact is reclaimed before the replacement is written");
    }

    static String required(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank()) throw new IllegalStateException("Required integration configuration missing: " + key);
        return value;
    }

    /** Mirrors ArtifactController.sha256 without depending on the web module. */
    static final class ArtifactControllerHash {
        static String sha256(byte[] bytes) {
            try { return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes)); }
            catch (Exception impossible) { throw new IllegalStateException(impossible); }
        }
    }
}
