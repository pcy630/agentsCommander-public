package dev.agentsmaster.web;

import dev.agentsmaster.domain.workflow.WorkflowFoundation.*;
import static dev.agentsmaster.domain.workflow.WorkflowModel.*;
import dev.agentsmaster.persistence.workflow.WorkflowRepository;
import dev.agentsmaster.persistence.workflow.qualification.ExecutionProfileKey;
import dev.agentsmaster.persistence.workflow.qualification.IndependentCoreEvidence;
import dev.agentsmaster.persistence.workflow.qualification.ProfileQualificationRepository;
import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.RepositoryException;
import dev.agentsmaster.persistence.RunJournal;
import dev.agentsmaster.persistence.OrdinarySourceRepository;
import dev.agentsmaster.persistence.workflow.authority.AuthenticatedServerSessionRef;
import dev.agentsmaster.persistence.workflow.authority.CurrentTransactionConnection;
import dev.agentsmaster.persistence.workflow.authority.HostSessionAuthority;
import dev.agentsmaster.persistence.workflow.authority.JdbcSessionHostSessionAuthority;
import dev.agentsmaster.persistence.workflow.authority.ServerSessionAttributes;
import dev.agentsmaster.persistence.workflow.authority.VerifiedHostAuthority;
import dev.agentsmaster.web.api.ProjectDeletionService;
import dev.agentsmaster.web.attachments.AttachmentStorage;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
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
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * The project-deletion / message-admission lock graph, with deterministic barriers.
 *
 * <p>Before the lifecycle advisory was shared by admissions, an admission held the conversation row and
 * waited for the project row while project deletion held the project row and waited for the conversation
 * cascade. This test creates each side of that cycle with real database locks on separate connections and
 * asserts the fixed order: deletion waits for the project's exclusive lifecycle lock before it takes the
 * task_run table, and admission takes the shared lifecycle lock before any conversation lock.
 *
 * <p>No sleep is used as proof: each barrier is a real row/table lock held by a third connection, and the
 * other transaction is observed blocked on the expected PostgreSQL lock (or its expected absence) before
 * it is released. Both transactions are real {@link RunJournal}/{@link ProjectDeletionService} code against
 * a migrated PostgreSQL schema.
 */
class ProjectDeletionAdmissionLockIT {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static JdbcTemplate admin;
    private static JdbcTemplate jdbc;
    private static String schema;
    private static DataSource source;

    private UUID projectId;
    private UUID conversationId;
    private ProjectRepository projects;
    private ConversationRepository conversations;
    private RunJournal journal;
    private ProjectDeletionService deletions;
    private OrdinarySourceRepository ordinary;
    private TransactionTemplate transactions;
    private final UUID actor=UUID.randomUUID();
    private record FixtureRef(UUID actorId,long credentialGeneration,String sessionId,long expiresAtEpochMillis)
        implements AuthenticatedServerSessionRef { }
    private HostSessionAuthority authority;
    private long fixtureExpiry;
    private FixtureRef fixtureRef() { return new FixtureRef(actor,1,"deletion-storage-fixture",fixtureExpiry); }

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
            """, "deletion-storage-fixture","deletion-storage-fixture",now,now,fixtureExpiry,actor.toString());
        var converter=new SerializingConverter();
        jdbc.update("insert into spring_session_attributes(session_primary_id,attribute_name,attribute_bytes) values (?,?,?)",
            "deletion-storage-fixture",ServerSessionAttributes.ACTOR,converter.convert(actor));
        jdbc.update("insert into spring_session_attributes(session_primary_id,attribute_name,attribute_bytes) values (?,?,?)",
            "deletion-storage-fixture",ServerSessionAttributes.GENERATION,converter.convert(1L));
        jdbc.update("insert into spring_session_attributes(session_primary_id,attribute_name,attribute_bytes) values (?,?,?)",
            "deletion-storage-fixture",ServerSessionAttributes.EXPIRES,converter.convert(fixtureExpiry));
        authority=new JdbcSessionHostSessionAuthority(jdbc);
    }

    @BeforeAll
    static void database() {
        String url = required("AGENTSMASTER_TEST_JDBC_URL");
        String user = required("AGENTSMASTER_TEST_JDBC_USER");
        String password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        var target = dev.agentsmaster.runner.workflow.testkit.DedicatedDatabaseGuard.preflight(System.getenv());
        org.junit.jupiter.api.Assertions.assertTrue(target.allowed(), target.reason());
        assertEquals("am_integration",user);
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        assertEquals("am_integration",admin.queryForObject("select current_database()",String.class));
        assertEquals("am_integration",admin.queryForObject("select current_user",String.class));
        assertEquals(false,admin.queryForObject("select rolsuper from pg_roles where rolname=current_user",Boolean.class));
        schema = "project_delete_lock_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + schema);
        source = new DriverManagerDataSource(
            url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema, user, password);
        jdbc = new JdbcTemplate(source);
        Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
    }

    @AfterAll
    static void cleanup() {
        if (schema != null && schema.matches("project_delete_lock_[0-9a-f]{32}")) admin.execute("drop schema " + schema + " cascade");
    }

    @BeforeEach
    void fixture() {
        // Each test uses new project/conversation IDs. V43 source facts are immutable
        // and must not be erased with a broad TRUNCATE CASCADE fixture.
        transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
        installAuthorityFixture();
        projects = new ProjectRepository(jdbc);
        conversations = new ConversationRepository(jdbc);
        journal = new RunJournal(jdbc, transactions);
        deletions = new ProjectDeletionService(jdbc, transactions, new AttachmentStorage(""));
        ordinary = new OrdinarySourceRepository(jdbc);
        projectId = UUID.randomUUID();
        projects.insert(projectId, "delete-lock", Path.of("target", "delete-lock", projectId.toString())
            .toAbsolutePath().toString(), null, "codex", null);
        conversationId = UUID.randomUUID();
        transactions.executeWithoutResult(status->{
            var current=CurrentTransactionConnection.capture(source);
            var scope=ordinary.begin(current,projectId,authority,fixtureRef());
            ordinary.createConversation(current,scope,conversationId,"codex","delete-lock chat",
                ConversationRepository.TitleSource.PLACEHOLDER,null);
        });
        jdbc.update("update conversation set execution_state='LEGACY' where conversation_id=?", conversationId);
    }

    @Test
    void admissionFirstIsSerializedBeforeDeleteTakesTheTableOrProject() throws Exception {
        try (Connection hold = source.getConnection()) {
            hold.setAutoCommit(false);
            execute(hold, "select 1 from project where project_id='" + projectId + "' for update");

            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                Future<String> admit = pool.submit(this::admitOnce);
                int holder;
                try (var st=hold.createStatement(); var result=st.executeQuery("select pg_backend_pid()")) {
                    assertTrue(result.next()); holder=result.getInt(1);
                }
                // Observe this connection's real blocker and the granted project lifecycle SHARE lock.
                await("signed admission holds lifecycle SHARE while waiting for the project barrier",
                    () -> count("""
                        select count(*) from pg_locks l
                        where l.locktype='advisory' and l.granted and l.mode='ShareLock' and l.objsubid=1
                          and l.classid=((hashtextextended('conversation-lifecycle:'||?::text,0)>>32)&4294967295)::oid
                          and l.objid=(hashtextextended('conversation-lifecycle:'||?::text,0)&4294967295)::oid
                          and ?=any(pg_blocking_pids(l.pid))
                        """, projectId, projectId, holder) == 1);

                Future<String> delete = pool.submit(this::deleteProject);
                // With the fixed order deletion is blocked before its task_run table lock, on the
                // exclusive lifecycle lock the admission holds. The old order would already be at project
                // deletion/cascade here.
                await("project deletion waits for the admission's shared lifecycle lock",
                    () -> count("select count(*) from pg_stat_activity where datname=current_database() "
                        + "and wait_event_type='Lock' and wait_event='advisory'") >= 1);
                assertEquals(0, count("select count(*) from pg_locks l join pg_stat_activity a on a.pid=l.pid "
                        + "where a.datname=current_database() and l.locktype='relation' "
                        + "and l.relation='task_run'::regclass and l.mode='ExclusiveLock'"),
                    "deletion must not request the task_run table before the lifecycle lock is acquired");

                hold.rollback();
                assertEquals("OK", admit.get(20, TimeUnit.SECONDS), "the admission completed");
                assertEquals("STATE_CONFLICT", delete.get(20, TimeUnit.SECONDS),
                    "deletion then sees the newly queued run and refuses without deleting anything");
            } finally {
                pool.shutdownNow();
            }
        }
        assertEquals(1, count("select count(*) from task_run where conversation_id=? and state='QUEUED'", conversationId),
            "the admitted run is the one deletion refused to remove");
        assertEquals(1, count("select count(*) from project where project_id=?", projectId),
            "the refused deletion left the project in place");
    }

    @Test
    void deleteFirstHoldsTheExclusiveLifecycleLockSoAdmissionCannotFormTheCycle() throws Exception {
        try (Connection hold = source.getConnection()) {
            hold.setAutoCommit(false);
            execute(hold, "lock table task_run in access exclusive mode");

            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                Future<String> delete = pool.submit(this::deleteProject);
                // Deletion took the exclusive lifecycle lock and is now blocked on the table lock the
                // barrier holds. The project row and conversation have not been touched yet.
                await("project deletion waits on the task_run table barrier",
                    () -> count("select count(*) from pg_locks l join pg_stat_activity a on a.pid=l.pid "
                        + "where a.datname=current_database() and l.locktype='relation' "
                        + "and l.relation='task_run'::regclass and not l.granted") >= 1);

                Future<String> admit = pool.submit(this::admitOnce);
                // The admission must wait before it locks the conversation: the exclusive lifecycle lock
                // is held by deletion. The old order would already hold the conversation row here.
                await("admission waits on the project's exclusive lifecycle lock",
                    () -> count("select count(*) from pg_stat_activity where datname=current_database() "
                        + "and wait_event_type='Lock' and query like '%pg_advisory_xact_lock_shared%'") >= 1);

                hold.rollback();
                assertEquals("OK", delete.get(20, TimeUnit.SECONDS),
                    "deletion completes once the barrier is released");
                assertEquals("INVALID_REQUEST", admit.get(20, TimeUnit.SECONDS),
                    "the admission that waited for deletion finds no conversation and is refused");
            } finally {
                pool.shutdownNow();
            }
        }
        assertEquals(0, count("select count(*) from conversation where conversation_id=?", conversationId),
            "the deleted project took its conversation with it");
        assertEquals(0, count("select count(*) from task_run where project_id=?", projectId),
            "no run can be admitted after deletion committed");
    }

    private record Draft(UUID host, UUID workflow, UUID profile) {}

    private Draft draftWithProfile() {
        UUID host=jdbc.queryForObject("select host_id from wf_host_installation where singleton",UUID.class);
        UUID goal=UUID.randomUUID(), grant=UUID.randomUUID(), budget=UUID.randomUUID();
        UUID workflow=UUID.randomUUID(), profile=UUID.randomUUID();
        var repo=new WorkflowRepository(jdbc,transactions);
        repo.createFoundation(new Goal(goal,projectId,"goal","acceptance"),new Grant(grant,projectId,goal,"owner","scope"),
            new Budget(budget,projectId,goal,grant,20,20,20,100,1000,null,null,null),
            new Workflow(workflow,projectId,host,goal,grant,budget,null,WorkflowLife.DRAFT,null,Phase.PREPARATION,Recovery.NONE,false,0),
            new Profile(profile,workflow,"fixture","1","fixture",AcceptanceMode.TOOL_ACK,
                "{\"facts\":[{\"field\":\"model\",\"requested\":\"fixture\",\"observed\":\"fixture\",\"applied\":\"fixture\",\"unknown\":false,\"evidenceRefs\":[\"evidence:fixture\"]}],\"capabilityEvidenceRefs\":[\"evidence:fixture\"]}"),
            new Binding(UUID.randomUUID(),workflow,actor,profile,Role.DEVELOPER,1,true));
        return new Draft(host,workflow,profile);
    }

    @Test void workflowWithoutRunStillProtectsAnUnclosedQualificationProbe() {
        var draft=draftWithProfile();
        var qualification=new ProfileQualificationRepository(jdbc,transactions,new IndependentCoreEvidence(null));
        var value=qualification.profile(draft.host(),draft.profile()).value();
        String fixtureHash=ExecutionProfileKey.sha256("probe fixture".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var key=new ExecutionProfileKey(draft.host(),projectId,draft.workflow(),draft.profile(),
            "linux","test","fixture",value.harness(),"fixture","1",fixtureHash,value.harnessVersion(),fixtureHash,
            fixtureHash,value.model(),value.acceptanceMode(),
            ExecutionProfileKey.sha256(value.toProfileJson().getBytes(java.nio.charset.StandardCharsets.UTF_8)),fixtureHash);
        assertTrue(qualification.begin(UUID.randomUUID(),key,"deletion-fixture"));
        assertEquals(0,count("select count(*) from task_run where project_id=?",projectId));
        assertEquals("STATE_CONFLICT",deleteProject());
        assertEquals(1,count("select count(*) from wf_workflow where workflow_id=?",draft.workflow()));
        assertEquals(1,count("select count(*) from project where project_id=?",projectId));
    }

    @Test void workflowWithoutExecutionOrProbeCanBeCleanedUnderBothDeletionLocks() {
        var draft=draftWithProfile();
        assertEquals(0,count("select count(*) from task_run where project_id=?",projectId));
        assertEquals("OK",deleteProject());
        assertEquals(0,count("select count(*) from wf_workflow where workflow_id=?",draft.workflow()));
        assertEquals(0,count("select count(*) from project where project_id=?",projectId));
    }

    @Test void orphanedReservationStillPreventsDeletion() {
        UUID run=UUID.randomUUID();
        jdbc.update("""
            insert into wf_claim_reservation(run_id,project_id,conversation_id,workflow_id,task_id,attempt_id,turn_id,binding_id,
              binding_generation,fence_generation,contract_revision,fence_contract_revision,state,expires_at)
            values (?,?,?,?,?,?,?,?,1,1,0,0,'PENDING',now()+interval '1 hour')""",run,projectId,conversationId,UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID());
        assertEquals("STATE_CONFLICT",deleteProject());assertEquals(1,count("select count(*) from wf_claim_reservation where run_id=?",run));
    }

    @Test void orphanedResourceHolderStillPreventsDeletion() {
        jdbc.update("insert into wf_claim_resource(resource_key,holder_run_id,holder_project_id) values (?,?,?)","held-"+UUID.randomUUID(),UUID.randomUUID(),projectId);
        assertEquals("STATE_CONFLICT",deleteProject());assertEquals(1,count("select count(*) from project where project_id=?",projectId));
    }

    @Test void terminalRunWithoutStopProofStillPreventsDeletion() {
        UUID run=UUID.randomUUID();enqueueOrdinary(run);
        var runs=new dev.agentsmaster.persistence.TaskRunRepository(jdbc);assertTrue(runs.markStarted(run));
        assertTrue(runs.settle(run,dev.agentsmaster.domain.RunEndReason.INTERRUPTED,null).isPresent());
        assertEquals("STATE_CONFLICT",deleteProject());assertEquals(1,count("select count(*) from task_run where run_id=?",run));
        assertTrue(runs.recordStopped(run));assertEquals("OK",deleteProject());
    }

    @Test void queuedClaimAndDeletionCannotBothWin() throws Exception {
        UUID run=UUID.randomUUID();enqueueOrdinary(run);
        var transactions=new TransactionTemplate(new DataSourceTransactionManager(source));
        var queue=new dev.agentsmaster.runner.queue.JdbcRunQueue(jdbc,new dev.agentsmaster.persistence.TaskRunRepository(jdbc),transactions);
        var start=new java.util.concurrent.CountDownLatch(1);ExecutorService pool=Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> claimed=pool.submit(()->{start.await();return queue.claimNext(projectId,4).isPresent();});
            Future<String> deleted=pool.submit(()->{start.await();return deleteProject();});start.countDown();
            assertTrue(claimed.get(15,TimeUnit.SECONDS));assertEquals("STATE_CONFLICT",deleted.get(15,TimeUnit.SECONDS));
            assertEquals(1,count("select count(*) from task_run where run_id=?",run));
        } finally {pool.shutdownNow();assertTrue(pool.awaitTermination(10,TimeUnit.SECONDS));}
    }

    // The verifier reads synthetic storage facts, not proof of real Host authorization.
    private void enqueueOrdinary(UUID run) {
        transactions.executeWithoutResult(status->{
            var current=CurrentTransactionConnection.capture(source);
            var scope=ordinary.begin(current,projectId,authority,fixtureRef());
            journal.admitOrdinary(current,scope,new RunJournal.Admission(run,projectId,conversationId,
                "fixture",JSON.readTree("{}"),"idem-"+run,"unit-"+run,null,actor.toString(),List.of()));
        });
    }

    private String admitOnce() {
        try {
            enqueueOrdinary(UUID.randomUUID());
            return "OK";
        } catch (RepositoryException refused) {
            return refused.code().name();
        }
    }

    private String deleteProject() {
        try {
            deletions.delete(projectId);
            return "OK";
        } catch (RepositoryException refused) {
            return refused.code().name();
        }
    }

    private static void execute(Connection connection, String sql) throws Exception {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private int count(String sql, Object... arguments) {
        Integer value = jdbc.queryForObject(sql, Integer.class, arguments);
        return value == null ? 0 : value;
    }

    private static void await(String description, CheckedBoolean condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < deadline) {
            if (condition.get()) return;
            Thread.sleep(25);
        }
        fail(description + " (barrier not observed before timeout)");
    }

    @FunctionalInterface
    private interface CheckedBoolean {
        boolean get() throws Exception;
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException(name + " is required");
        return value;
    }
}
