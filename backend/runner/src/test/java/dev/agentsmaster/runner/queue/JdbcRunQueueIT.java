package dev.agentsmaster.runner.queue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.agentsmaster.domain.RunEndReason;
import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.RunJournal;
import dev.agentsmaster.persistence.TaskRunRepository;
import dev.agentsmaster.persistence.OrdinarySourceRepository;
import dev.agentsmaster.persistence.workflow.authority.AuthenticatedServerSessionRef;
import dev.agentsmaster.persistence.workflow.authority.CurrentTransactionConnection;
import dev.agentsmaster.persistence.workflow.authority.HostSessionAuthority;
import dev.agentsmaster.persistence.workflow.authority.JdbcSessionHostSessionAuthority;
import dev.agentsmaster.persistence.workflow.authority.ServerSessionAttributes;
import dev.agentsmaster.persistence.workflow.authority.VerifiedHostAuthority;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.core.serializer.support.SerializingConverter;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@link JdbcRunQueue} against the real schema (V19 {@code task_run}).
 *
 * <p>Three facts cannot be proved without PostgreSQL: the project ordering really comes from
 * {@code min(admission_seq)}, admission is one transaction that also evaluates durable capacity, and a
 * claim that races settlement, stop or reservation finishes without a deadlock. The last one is the
 * reason this class exists — in-process serialisation is not the guarantee, the table lock plus the
 * single-writer state predicates are.
 */
class JdbcRunQueueIT {

    private static JdbcTemplate admin;
    private static JdbcTemplate jdbc;
    private static String schema;
    private static DriverManagerDataSource source;
    private static TransactionTemplate transactions;

    private ProjectRepository projects;
    private ConversationRepository conversations;
    private TaskRunRepository runs;
    private RunJournal journal;
    private JdbcRunQueue queue;
    private UUID projectA;
    private UUID projectB;
    private UUID conversationA;
    private UUID conversationB;
    private OrdinarySourceRepository ordinary;
    private final UUID actor=UUID.randomUUID();
    private record FixtureRef(UUID actorId,long credentialGeneration,String sessionId,long expiresAtEpochMillis)
        implements AuthenticatedServerSessionRef { }
    private HostSessionAuthority authority;
    private long fixtureExpiry;
    private FixtureRef fixtureRef() { return new FixtureRef(actor,1,"queue-storage-fixture",fixtureExpiry); }

    private void installAuthorityFixture() {
        fixtureExpiry=System.currentTimeMillis()+60_000;
        jdbc.update("""
            insert into console_administrator(singleton,actor_id,password_hash,totp_ciphertext,enabled,credential_generation)
            values (true,?,'fixture','fixture',true,1)
            on conflict(singleton) do update set actor_id=excluded.actor_id,enabled=true,credential_generation=1
            """, actor);
        jdbc.update("delete from spring_session");
        long now=System.currentTimeMillis();
        jdbc.update("""
            insert into spring_session(primary_id,session_id,creation_time,last_access_time,
                max_inactive_interval,expiry_time,principal_name) values (?,?,?,?,1800,?,?)
            """, "queue-storage-fixture","queue-storage-fixture",now,now,fixtureExpiry,actor.toString());
        var converter=new SerializingConverter();
        jdbc.update("insert into spring_session_attributes(session_primary_id,attribute_name,attribute_bytes) values (?,?,?)",
            "queue-storage-fixture",ServerSessionAttributes.ACTOR,converter.convert(actor));
        jdbc.update("insert into spring_session_attributes(session_primary_id,attribute_name,attribute_bytes) values (?,?,?)",
            "queue-storage-fixture",ServerSessionAttributes.GENERATION,converter.convert(1L));
        jdbc.update("insert into spring_session_attributes(session_primary_id,attribute_name,attribute_bytes) values (?,?,?)",
            "queue-storage-fixture",ServerSessionAttributes.EXPIRES,converter.convert(fixtureExpiry));
        authority=new JdbcSessionHostSessionAuthority(jdbc);
    }

    @BeforeAll
    static void database() {
        String url = required("AGENTSMASTER_TEST_JDBC_URL");
        String user = required("AGENTSMASTER_TEST_JDBC_USER");
        String password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        var target = dev.agentsmaster.runner.workflow.testkit.DedicatedDatabaseGuard.preflight(System.getenv());
        org.junit.jupiter.api.Assertions.assertTrue(target.allowed(), target.reason());
        assertEquals("am_integration", user);
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        assertEquals("am_integration",admin.queryForObject("select current_database()",String.class));
        assertEquals("am_integration",admin.queryForObject("select current_user",String.class));
        assertFalse(admin.queryForObject("select rolsuper from pg_roles where rolname=current_user",Boolean.class));
        assertEquals("180006", admin.queryForObject("show server_version_num", String.class));
        schema = "queue_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + schema);
        source = new DriverManagerDataSource(bounded(url + (url.contains("?") ? "&" : "?")
            + "currentSchema=" + schema), user, password);
        jdbc = new JdbcTemplate(source);
        Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
        transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
    }

    @AfterAll
    static void cleanup() {
        if (schema != null && schema.matches("queue_[0-9a-f]{32}")) admin.execute("drop schema " + schema + " cascade");
    }

    @BeforeEach
    void fixture() {
        installAuthorityFixture();
        transactions.executeWithoutResult(status->{
            jdbc.query("select wf_delete_project_ordinary_sources(project_id) from project",
                (org.springframework.jdbc.core.ResultSetExtractor<Void>) rs->null);
            jdbc.update("delete from event");
            jdbc.update("delete from message");
            jdbc.update("delete from task_run");
            jdbc.update("delete from conversation");
            jdbc.update("delete from project");
        });
        projects = new ProjectRepository(jdbc);
        conversations = new ConversationRepository(jdbc);
        runs = new TaskRunRepository(jdbc);
        journal = new RunJournal(jdbc, transactions);
        ordinary = new OrdinarySourceRepository(jdbc);
        queue = new JdbcRunQueue(jdbc, runs, transactions);

        projectA = UUID.randomUUID();
        projectB = UUID.randomUUID();
        projects.insert(projectA, "alpha", "/srv/alpha", null, "codex", null);
        projects.insert(projectB, "beta", "/srv/beta", null, "codex", null);
        conversationA = UUID.randomUUID();
        conversationB = UUID.randomUUID();
        create(projectA,conversationA,"alpha chat");
        jdbc.update("update conversation set execution_state='LEGACY' where conversation_id=?", conversationA);
        create(projectB,conversationB,"beta chat");
        jdbc.update("update conversation set execution_state='LEGACY' where conversation_id=?", conversationB);
    }

    private UUID enqueue(UUID project, UUID conversation, String text) {
        UUID runId = UUID.randomUUID();
        admit(project,conversation,runId,text,null,"idem-"+runId,"agentsmaster-run-"+runId);
        return runId;
    }

    // Synthetic verifier is solely a source/queue storage fixture, not real authentication.
    private void create(UUID project,UUID conversation,String title) {
        transactions.executeWithoutResult(status->{
            var current=CurrentTransactionConnection.capture(source);
            var scope=ordinary.begin(current,project,authority,fixtureRef());
            ordinary.createConversation(current,scope,conversation,"codex",title,
                ConversationRepository.TitleSource.PLACEHOLDER,null);
        });
    }
    private RunJournal.Reservation admit(UUID project,UUID conversation,UUID run,String text,
                                         tools.jackson.databind.JsonNode selection,String key,String unit) {
        return transactions.execute(status->{
            var current=CurrentTransactionConnection.capture(source);
            var scope=ordinary.begin(current,project,authority,fixtureRef());
            return journal.admitOrdinary(current,scope,new RunJournal.Admission(run,project,conversation,text,
                selection,key,unit,null,actor.toString(),List.of()));
        });
    }

    @Test void gateDenialDoesNotClaimAndReservationFailureRollsBackClaim() {
        UUID run = enqueue(projectA, conversationA, "gate");
        jdbc.execute("create table queue_claim_fixture_fact(execution_id text primary key)");
        var deny = new dev.agentsmaster.persistence.container.ContainerExecutionGate.ClaimGuard() {
            public boolean lockAndCheckClaim(java.sql.Connection connection) {
                try { assertFalse(connection.getAutoCommit()); } catch (java.sql.SQLException failure) { throw new AssertionError(failure); }
                return false;
            }
            public void reserveClaim(java.sql.Connection connection, String id) { throw new AssertionError("denied"); }
        };
        assertTrue(new JdbcRunQueue(jdbc, runs, transactions, deny).claimNext(projectA, 1).isEmpty());
        assertEquals("QUEUED", runs.find(run).orElseThrow().state());
        var failing = new dev.agentsmaster.persistence.container.ContainerExecutionGate.ClaimGuard() {
            java.sql.Connection locked;
            public boolean lockAndCheckClaim(java.sql.Connection connection) {
                locked = connection;
                try (var statement = connection.createStatement(); var locks = statement.executeQuery(
                        "select count(*) from pg_locks where pid=pg_backend_pid() and relation='task_run'::regclass and mode='ExclusiveLock'")) {
                    assertTrue(locks.next());
                    assertEquals(0, locks.getInt(1), "gate lock/check must precede the task_run EXCLUSIVE lock");
                } catch (java.sql.SQLException failure) { throw new IllegalStateException(failure); }
                return true;
            }
            public void reserveClaim(java.sql.Connection connection, String id) {
                assertTrue(locked == connection, "same Connection object reaches reservation");
                assertEquals(run.toString(), id);
                assertEquals("RUNNING", runs.find(run).orElseThrow().state());
                try (var statement = connection.prepareStatement("insert into queue_claim_fixture_fact values(?)")) {
                    statement.setString(1,id); statement.executeUpdate();
                } catch (java.sql.SQLException failure) { throw new IllegalStateException(failure); }
                throw new IllegalStateException("reservation_failed");
            }
        };
        assertThrows(IllegalStateException.class, () -> new JdbcRunQueue(jdbc, runs, transactions, failing).claimNext(projectA, 1));
        assertEquals("QUEUED", runs.find(run).orElseThrow().state());
        assertNull(runs.find(run).orElseThrow().startedAt());
        assertEquals(0, jdbc.queryForObject("select count(*) from queue_claim_fixture_fact", Integer.class));
    }

    @Test void aLiveDiscoveryDoesNotBlockBusinessAdmission() throws Exception {
        UUID run = enqueue(projectA, conversationA, "waiting behind discovery");
        var entered = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var store = discoveryStore();
        try (var discovery = new dev.agentsmaster.runner.catalog.ProviderCatalogDiscoveryService(store,
                (provider, cwd, model, timeout) -> {
                    entered.countDown();
                    assertTrue(finish.await(5, TimeUnit.SECONDS));
                    return null;
                }, java.time.Clock.systemUTC())) {
            discovery.refresh("codex", projectA, null);
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            assertEquals(run, queue.claimNext(projectA, 2).orElseThrow().runId(), "a prompt-free probe uses its own capacity");
            finish.countDown();
        } finally { finish.countDown(); }
    }

    @Test void aNewConversationCanObserveFreezeAndClaimItsFirstTurnWhileAnotherIsRunning() throws Exception {
        enqueue(projectA, conversationA, "claimed");
        assertTrue(queue.claimNext(projectA, 4).isPresent());
        UUID freshConversation = UUID.randomUUID();
        create(projectA,freshConversation,"new editable chat");
        jdbc.update("update project set canonical_directory=? where project_id=?",
            java.nio.file.Path.of("").toAbsolutePath().toString(), projectA);
        var catalogs = new dev.agentsmaster.persistence.ProviderCatalogRepository(jdbc);
        var entered = new CountDownLatch(1);
        var json = tools.jackson.databind.json.JsonMapper.builder().build();
        var body = json.readTree("""
            {"models":[{"id":"observed-model","default":true,"thoughtLevels":[]}],"thoughtLevels":[]}
            """);
        var store = dev.agentsmaster.runner.catalog.ProviderCatalogDiscoveryService.CatalogStore.jdbc(
            catalogs, projects, runs);
        try (var discovery = new dev.agentsmaster.runner.catalog.ProviderCatalogDiscoveryService(store,
                (provider, cwd, model, timeout) -> {
                    entered.countDown();
                    return new dev.agentsmaster.adapter_api.driver.DriverSession.Catalog("model-list", "fixture", body);
                }, java.time.Clock.systemUTC())) {
            assertEquals(dev.agentsmaster.runner.catalog.ProviderCatalogDiscoveryService.State.LOADING,
                discovery.refresh("codex", projectA, null).state());
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (catalogs.find("codex", projectA.toString()).isEmpty() && System.nanoTime() < deadline)
                Thread.sleep(5);
            assertTrue(catalogs.supportsSelection("codex", projectA, "observed-model", null));
            UUID firstRun=UUID.randomUUID();
            UUID firstTurn = admit(projectA, freshConversation, firstRun, "first message",
                json.createObjectNode().put("providerId", "codex").put("model", "observed-model"),
                "first-" + freshConversation, "agentsmaster-run-first").runId();
            assertEquals("LOCKED", conversations.find(freshConversation).orElseThrow().executionState());
            assertEquals(firstTurn, queue.claimNext(projectA, 4).orElseThrow().runId());
            assertEquals(2, runs.countOccupyingRuns());
        }
    }

    private dev.agentsmaster.runner.catalog.ProviderCatalogDiscoveryService.CatalogStore discoveryStore() {
        return new dev.agentsmaster.runner.catalog.ProviderCatalogDiscoveryService.CatalogStore() {
            public java.util.Optional<dev.agentsmaster.persistence.ProviderCatalogRepository.Catalog> catalog(String provider, String context) {
                return java.util.Optional.empty();
            }
            public void record(String provider, String context, dev.agentsmaster.adapter_api.driver.DriverSession.Catalog catalog) { }
            public java.util.Optional<java.nio.file.Path> projectDirectory(UUID project) {
                return java.util.Optional.of(java.nio.file.Path.of("").toAbsolutePath());
            }
            public boolean projectBusy(UUID project) { return runs.hasOccupyingRun(project); }
        };
    }

    @Test
    void projectsAreOfferedInTheOrderTheirEarliestRunWasAdmitted() {
        enqueue(projectB, conversationB, "beta first");
        enqueue(projectA, conversationA, "alpha second");
        enqueue(projectA, conversationA, "alpha third");

        assertEquals(List.of(projectB, projectA), queue.projectsWithQueuedRuns());
    }

    @Test
    void theClaimIsTheOldestQueuedRunOfThatProjectOnly() {
        UUID first = enqueue(projectA, conversationA, "oldest");
        UUID second = enqueue(projectA, conversationA, "next");
        UUID other = enqueue(projectB, conversationB, "other project");

        var claimed = queue.claimNext(projectA, 2).orElseThrow();
        assertEquals(first, claimed.runId());
        assertEquals(projectA, claimed.projectId());
        assertEquals(1, claimed.admissionSeq());

        var started = runs.find(first).orElseThrow();
        assertEquals(TaskRunRepository.RUNNING, started.state());
        assertNotNull(started.startedAt(), "the claimed run owns the start fact");

        var younger = runs.find(second).orElseThrow();
        assertEquals(TaskRunRepository.QUEUED, younger.state(), "the younger run of the same project waits");
        assertNull(younger.startedAt());
        assertEquals(TaskRunRepository.QUEUED, runs.find(other).orElseThrow().state(),
            "another project is not claimed by this project's admission");
    }

    @Test
    void aClaimedRunLeavesTheQueueAndBecomesRunning() {
        UUID runId = enqueue(projectA, conversationA, "only");

        assertTrue(queue.claimNext(projectA, 1).isPresent());
        assertTrue(queue.projectsWithQueuedRuns().isEmpty());

        var stored = runs.find(runId).orElseThrow();
        assertEquals(TaskRunRepository.RUNNING, stored.state());
        assertNotNull(stored.startedAt(), "claiming starts the run");
    }

    @Test
    void twoExecutorsRacingForOneRunProduceExactlyOneWinner() throws Exception {
        enqueue(projectA, conversationA, "contested");

        var start = new CountDownLatch(1);
        var winners = new AtomicInteger();
        var pool = Executors.newFixedThreadPool(4);
        try {
            var futures = new ArrayList<Future<?>>();
            for (int index = 0; index < 4; index++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    if (queue.claimNext(projectA, 1).isPresent()) winners.incrementAndGet();
                    return null;
                }));
            }
            start.countDown();
            for (var future : futures) future.get(20, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }

        assertEquals(1, winners.get(), "the where clause is the lock, not the Java code");
        assertTrue(queue.claimNext(projectA, 1).isEmpty());
    }

    @Test
    void aSettledRunIsNeverQueuedAgain() {
        UUID runId = enqueue(projectA, conversationA, "done");
        var claimed = queue.claimNext(projectA, 1).orElseThrow();
        assertTrue(runs.settle(runId, RunEndReason.COMPLETED, "completed").isPresent());
        assertTrue(runs.recordStopped(runId));

        assertTrue(queue.projectsWithQueuedRuns().isEmpty());
        assertTrue(queue.claimNext(claimed.projectId(), 1).isEmpty(), "an ended run cannot be claimed twice");
    }

    @Test
    void aConversationWithAnOccupyingRunWaitsForBothFacts() {
        UUID first = enqueue(projectA, conversationA, "first");
        UUID second = enqueue(projectA, conversationA, "second");
        assertTrue(queue.claimNext(projectA, 2).isPresent());

        assertFalse(queue.claimNext(projectA, 2).isPresent(), "the conversation still owns its execution slot");

        assertTrue(runs.settle(first, RunEndReason.COMPLETED, "completed").isPresent());
        assertFalse(queue.claimNext(projectA, 2).isPresent(), "a terminal ending alone does not release it");

        assertTrue(runs.recordStopped(first));
        assertEquals(second, queue.claimNext(projectA, 2).orElseThrow().runId());
    }

    private UUID anotherConversation() {
        UUID id = UUID.randomUUID();
        create(projectA,id,"another chat");
        jdbc.update("update conversation set execution_state='LEGACY' where conversation_id=?", id);
        return id;
    }

    @Test
    void aBlockedConversationHeadIsSkippedWithoutReorderingThatConversationsFifo() {
        UUID first = enqueue(projectA, conversationA, "A1");
        UUID second = enqueue(projectA, conversationA, "A2");
        UUID other = enqueue(projectA, anotherConversation(), "B1");
        assertEquals(first, queue.claimNext(projectA, 4).orElseThrow().runId());
        assertEquals(other, queue.claimNext(projectA, 4).orElseThrow().runId(), "B must run while A1 is live");
        assertTrue(queue.claimNext(projectA, 4).isEmpty(), "A2 cannot overlap A1");
        assertTrue(runs.settle(first, RunEndReason.COMPLETED, "done").isPresent());
        assertTrue(queue.claimNext(projectA, 4).isEmpty(), "ENDED without stopped_at still owns A");
        assertTrue(runs.recordStopped(first));
        assertEquals(second, queue.claimNext(projectA, 4).orElseThrow().runId());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"RUNNING", "WAITING", "STOPPING", "ENDED"})
    void everyStartedUnstoppedStateBlocksOnlyItsOwnConversation(String state) {
        UUID first = enqueue(projectA, conversationA, "A1");
        UUID followup = enqueue(projectA, conversationA, "A2");
        UUID other = enqueue(projectA, anotherConversation(), "B1");
        assertEquals(first, queue.claimNext(projectA, 4).orElseThrow().runId());
        if (state.equals("WAITING")) assertTrue(runs.markWaiting(first));
        if (state.equals("STOPPING")) assertTrue(runs.requestStop(first).isPresent());
        if (state.equals("ENDED")) assertTrue(runs.settle(first, RunEndReason.COMPLETED, "done").isPresent());
        assertEquals(other, queue.claimNext(projectA, 4).orElseThrow().runId());
        assertEquals(TaskRunRepository.QUEUED, runs.find(followup).orElseThrow().state());
        assertTrue(queue.claimNext(projectA, 4).isEmpty());
    }

    @Test
    void concurrentClaimsNeverExceedFourOrClaimOneConversationTwice() throws Exception {
        var heads = new ArrayList<UUID>();
        for (int index = 0; index < 6; index++) {
            UUID conversation = anotherConversation();
            heads.add(enqueue(projectA, conversation, "head"));
            enqueue(projectA, conversation, "followup");
        }
        var start = new CountDownLatch(1);
        var claimed = new java.util.concurrent.ConcurrentLinkedQueue<QueueEntry>();
        var pool = Executors.newFixedThreadPool(12);
        try {
            var futures = new ArrayList<Future<?>>();
            for (int index = 0; index < 12; index++) futures.add(pool.submit(() -> {
                start.await();
                queue.claimNext(projectA, 4).ifPresent(claimed::add);
                return null;
            }));
            start.countDown();
            for (var future : futures) future.get(20, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }
        assertEquals(4, claimed.size());
        assertEquals(4, claimed.stream().map(QueueEntry::conversationId).distinct().count());
        assertTrue(claimed.stream().allMatch(entry -> heads.contains(entry.runId())), "only FIFO heads may win");
        assertEquals(4, runs.countOccupyingRuns());
        assertTrue(queue.claimNext(projectA, 4).isEmpty());
        UUID released = claimed.element().runId();
        assertTrue(runs.settle(released, RunEndReason.COMPLETED, "done").isPresent());
        assertTrue(queue.claimNext(projectA, 4).isEmpty(), "four occupants remain until stop is proven");
        assertTrue(runs.recordStopped(released));
        assertTrue(queue.claimNext(projectA, 4).isPresent());
        assertEquals(4, runs.countOccupyingRuns());
    }

    @Test
    void anExplicitCapOfOneStillSerializesDifferentConversations() {
        UUID first = enqueue(projectA, conversationA, "A1");
        UUID other = enqueue(projectA, anotherConversation(), "B1");
        assertEquals(first, queue.claimNext(projectA, 1).orElseThrow().runId());
        assertTrue(queue.claimNext(projectA, 1).isEmpty());
        assertTrue(runs.settle(first, RunEndReason.COMPLETED, "done").isPresent());
        assertTrue(runs.recordStopped(first));
        assertEquals(other, queue.claimNext(projectA, 1).orElseThrow().runId());
    }

    @Test
    void claimInsideAnActiveTransactionIsRejectedAndConsumesNothing() {
        UUID runId = enqueue(projectA, conversationA, "must not move");

        assertThrows(IllegalStateException.class, () -> transactions.execute(status -> {
            queue.claimNext(projectA, 1);
            return null;
        }), "admission cannot be embedded in a caller transaction that may hold other locks");

        var stored = runs.find(runId).orElseThrow();
        assertEquals(TaskRunRepository.QUEUED, stored.state());
        assertNull(stored.startedAt(), "the rejected claim wrote no start fact");
        assertTrue(queue.claimNext(projectA, 1).isPresent(), "the row is still claimable afterwards");
    }

    @Test
    void claimConcurrentWithSettlementDoesNotDeadlock() throws Exception {
        UUID claimed = enqueue(projectA, conversationA, "running");
        UUID waiting = enqueue(projectB, conversationB, "waiting");
        assertTrue(queue.claimNext(projectA, 2).isPresent());

        runConcurrently(
            () -> queue.claimNext(projectB, 2),
            () -> {
                journal.settle(claimed, RunEndReason.COMPLETED, "done");
                runs.recordStopped(claimed);
                return null;
            });

        assertEquals(TaskRunRepository.ENDED, runs.find(claimed).orElseThrow().state());
        var admitted = runs.find(waiting).orElseThrow();
        assertEquals(TaskRunRepository.RUNNING, admitted.state(),
            "with capacity free, project B is admitted while A settles");
        assertNotNull(admitted.startedAt());
    }

    @Test
    void claimConcurrentWithStopDoesNotDeadlock() throws Exception {
        UUID claimed = enqueue(projectA, conversationA, "running");
        assertTrue(queue.claimNext(projectA, 2).isPresent());

        runConcurrently(
            () -> queue.claimNext(projectB, 2),
            () -> runs.requestStop(claimed));

        assertEquals(TaskRunRepository.STOPPING, runs.find(claimed).orElseThrow().state(),
            "the stop wins its own row while admission holds the table lock");
        assertNotNull(runs.find(claimed).orElseThrow().stopRequestedAt());
    }

    @Test
    void claimConcurrentWithReservationDoesNotDeadlock() throws Exception {
        enqueue(projectA, conversationA, "running");

        runConcurrently(
            () -> queue.claimNext(projectA, 2),
            () -> admit(projectB, conversationB,UUID.randomUUID(),"reserved while claiming",
                null, "key-" + UUID.randomUUID(), "agentsmaster-run-reservation"));

        assertEquals(1, runs.listQueued(projectB).size(),
            "the reservation committed while admission was running");
    }

    /** Runs two operations in parallel and fails if either throws or neither finishes in bounds. */
    private static void runConcurrently(Callable<?> left, Callable<?> right) throws Exception {
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> first = pool.submit(() -> { start.await(); return left.call(); });
            Future<?> second = pool.submit(() -> { start.await(); return right.call(); });
            start.countDown();
            first.get(20, TimeUnit.SECONDS);
            second.get(20, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    private static String bounded(String url) {
        return url + (url.contains("?") ? "&" : "?")
            + "options=-c%20lock_timeout%3D5000%20-c%20statement_timeout%3D15000";
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException(name + " is required");
        return value;
    }
}
