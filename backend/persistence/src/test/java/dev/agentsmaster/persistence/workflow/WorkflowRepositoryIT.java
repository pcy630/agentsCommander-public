package dev.agentsmaster.persistence.workflow;

import dev.agentsmaster.domain.workflow.WorkflowAuthorization;
import dev.agentsmaster.domain.workflow.WorkflowFoundation.*;
import dev.agentsmaster.domain.workflow.WorkflowStateService;
import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.RunJournal;
import dev.agentsmaster.persistence.TaskRunRepository;
import dev.agentsmaster.persistence.workflow.qualification.ExecutionProfileKey;
import dev.agentsmaster.runner.workflow.testkit.DedicatedDatabaseGuard;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import static dev.agentsmaster.domain.workflow.WorkflowModel.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real, guarded dedicated PostgreSQL with a private generated schema. No model or driver I/O. */
class WorkflowRepositoryIT {
    private static JdbcTemplate admin, jdbc;
    private static DriverManagerDataSource source;
    private static String schema;
    private static boolean schemaCreated;
    private WorkflowRepository repo;
    private TransactionTemplate tx;
    private UUID project, goal, grant, budget, workflow, profile, binding, actor;
    private static final WorkflowStateService.Facts YES = new WorkflowStateService.Facts(true,true,true);

    @BeforeAll static void setupDatabase() throws Exception {
        var env = System.getenv();
        var verdict = DedicatedDatabaseGuard.preflight(env);
        if (!verdict.allowed()) throw new IllegalStateException(verdict.reason());
        String url = env.get(DedicatedDatabaseGuard.URL_ENV);
        String user = env.get(DedicatedDatabaseGuard.USER_ENV);
        String password = env.get(DedicatedDatabaseGuard.PASSWORD_ENV);
        assertEquals("am_integration",user);
        var adminSource = new DriverManagerDataSource(url,user,password);
        try (Connection connection = adminSource.getConnection()) {
            DedicatedDatabaseGuard.verifyConnected(connection,
                DedicatedDatabaseGuard.parse(url, user));
        }
        admin = new JdbcTemplate(adminSource);
        schema = "be101_" + UUID.randomUUID().toString().replace("-", "");
        assertTrue(schema.matches("be101_[0-9a-f]{32}"));
        admin.execute("create schema " + schema);
        schemaCreated = true;
        source = new DriverManagerDataSource(url + "?currentSchema=" + schema,user,password);
        jdbc = new JdbcTemplate(source);
        Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
    }

    @AfterAll static void cleanup() {
        if (schemaCreated && schema.matches("be101_[0-9a-f]{32}")) admin.execute("drop schema " + schema + " cascade");
    }

    @BeforeEach void setup() {
        tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        repo = new WorkflowRepository(jdbc,tx);
        project=id(); goal=id(); grant=id(); budget=id(); workflow=id(); profile=id(); binding=id(); actor=id();
        new ProjectRepository(jdbc).insert(project,"fixture","/fixture/"+project,null,"codex",null);
    }
    private static UUID id() { return UUID.randomUUID(); }
    private Workflow draft(UUID wf, UUID predecessor) {
        return new Workflow(wf,project,jdbc.queryForObject("select host_id from wf_host_installation where singleton",UUID.class),goal,grant,budget,predecessor,WorkflowLife.DRAFT,null,Phase.PREPARATION,Recovery.NONE,false,0);
    }
    private Profile profile(UUID wf, UUID p) { return new Profile(p,wf,"fixture","1","fixture",AcceptanceMode.TOOL_ACK,"{\"facts\":[],\"capabilityEvidenceRefs\":[]}"); }
    private Binding binding(UUID wf, UUID p, UUID b) { return new Binding(b,wf,actor,p,Role.DEVELOPER,1,true); }
    private void foundation() {
        repo.createFoundation(new Goal(goal,project,"goal","acceptance"),new Grant(grant,project,goal,"owner","scope"),
            new Budget(budget,project,goal,grant,10,10,10,100,1000,null,null,null),draft(workflow,null),profile(workflow,profile),binding(workflow,profile,binding));
    }
    private void activate() {
        foundation();
        repo.transitionWorkflow(workflow,0,WorkflowLife.READY,null,YES);
        repo.transitionWorkflow(workflow,1,WorkflowLife.ACTIVE,null,YES);
    }
    private UUID readyTask() {
        UUID task=id();
        repo.createTask(new Task(task,workflow,null,Role.DEVELOPER,TaskLife.DRAFT,null,0,0,null));
        repo.transitionTask(workflow,task,0,TaskLife.READY,null,YES);
        return task;
    }
    private Attempt attempt(UUID task) { return new Attempt(id(),task,workflow,binding,1,AttemptLife.CREATED,null,0,false); }

    @Test void frozenCandidateReadsSelectTheRequestedRevisionAndProject() {
        foundation();
        UUID result = id();
        var scope = new WorkflowCandidateStore.Scope(project, workflow, result, 2);
        byte[] archive = {0x50, 0x4b, 0x03, 0x04};
        String sha = "sha256:" + ExecutionProfileKey.sha256(archive);
        jdbc.update("""
            insert into wf_candidate_revision(workflow_id,result_id,revision,candidate,manifest,archive,archive_digest,diff)
            values (?,?,2,'{}','{"candidateRevision":"2"}',?,?,'{"content":"file patch"}')
            """, workflow, result, archive, sha);
        var store = new WorkflowCandidateStore(jdbc, new WorkflowWorkspacePreparation(jdbc, Path.of("."), "git"), "git");
        assertEquals("2", store.manifest(scope).path("candidateRevision").asString());
        assertEquals("file patch", store.diff(scope).path("content").asString());
        assertArrayEquals(archive, store.archive(scope));
        for (var outside : List.of(new WorkflowCandidateStore.Scope(id(), workflow, result, 2),
                new WorkflowCandidateStore.Scope(project, workflow, result, 1))) {
            assertEquals("NOT_FOUND", assertThrows(WorkflowMailboxStore.Conflict.class, () -> store.archive(outside)).reason());
        }
    }

    @Test void failedFoundationRollsBackAllRoots() {
        assertThrows(IllegalArgumentException.class, () -> repo.createFoundation(new Goal(goal,project,"goal","acceptance"),
            new Grant(grant,project,goal,"owner","scope"),new Budget(budget,project,goal,grant,10,10,10,100,1000,null,null,null),
            draft(workflow,null),profile(workflow,profile),binding(workflow,id(),binding)));
        assertEquals(0,jdbc.queryForObject("select count(*) from wf_goal_lineage where goal_id=?",Integer.class,goal));
        assertEquals(0,jdbc.queryForObject("select count(*) from wf_authorization_grant where grant_id=?",Integer.class,grant));
        assertEquals(0,jdbc.queryForObject("select count(*) from wf_budget_scope where budget_scope_id=?",Integer.class,budget));
        assertEquals(0,jdbc.queryForObject("select count(*) from wf_workflow where workflow_id=?",Integer.class,workflow));
    }

    @Test void lifecycleAndTerminalCannotBeReopenedEvenByDirectSql() {
        activate();
        assertThrows(IllegalStateException.class,() -> repo.transitionWorkflow(workflow,1,WorkflowLife.CANCELLING,null,YES));
        repo.transitionWorkflow(workflow,2,WorkflowLife.CANCELLING,null,YES);
        repo.transitionWorkflow(workflow,3,WorkflowLife.ENDED,WorkflowOutcome.CANCELLED,YES);
        assertThrows(IllegalStateException.class,() -> repo.transitionWorkflow(workflow,4,WorkflowLife.ACTIVE,null,YES));
        assertThrows(DataIntegrityViolationException.class,() -> jdbc.update("update wf_workflow set lifecycle='DRAFT',outcome=null where workflow_id=?",workflow));
        assertEquals(WorkflowLife.ENDED,repo.findWorkflow(workflow).orElseThrow().life());
    }

    @Test void competingTerminalAndCancellationHaveOneWinner() throws Exception {
        activate(); var pool=Executors.newFixedThreadPool(2); var ready=new CountDownLatch(2); var start=new CountDownLatch(1);
        try {
            java.util.concurrent.Callable<Boolean> finish=() -> {
                ready.countDown(); if (!start.await(10,TimeUnit.SECONDS)) throw new IllegalStateException("barrier timeout");
                try { repo.transitionWorkflow(workflow,2,WorkflowLife.ENDED,WorkflowOutcome.FAILED,YES); return true; }
                catch (IllegalStateException expected) { assertEquals("VERSION_CONFLICT",expected.getMessage()); return false; }
            };
            java.util.concurrent.Callable<Boolean> cancel=() -> {
                ready.countDown(); if (!start.await(10,TimeUnit.SECONDS)) throw new IllegalStateException("barrier timeout");
                try { repo.transitionWorkflow(workflow,2,WorkflowLife.CANCELLING,null,YES); return true; }
                catch (IllegalStateException expected) { assertEquals("VERSION_CONFLICT",expected.getMessage()); return false; }
            };
            var a=pool.submit(finish); var b=pool.submit(cancel); assertTrue(ready.await(10,TimeUnit.SECONDS)); start.countDown();
            assertNotEquals(a.get(20,TimeUnit.SECONDS),b.get(20,TimeUnit.SECONDS));
            assertEquals(3,repo.findWorkflow(workflow).orElseThrow().revision());
        } finally { start.countDown(); pool.shutdownNow(); assertTrue(pool.awaitTermination(10,TimeUnit.SECONDS)); }
    }

    @Test void twoConcurrentCreatorsHaveExactlyOneCurrentAttempt() throws Exception {
        activate(); UUID task=readyTask();
        var pool=Executors.newFixedThreadPool(2); var ready=new CountDownLatch(2); var start=new CountDownLatch(1);
        try {
            java.util.concurrent.Callable<Boolean> contender = () -> {
                ready.countDown();
                if (!start.await(10,TimeUnit.SECONDS)) throw new IllegalStateException("barrier timeout");
                try { repo.createAttempt(attempt(task),1); return true; }
                catch (IllegalStateException expected) { assertEquals("VERSION_CONFLICT",expected.getMessage()); return false; }
            };
            var a=pool.submit(contender); var b=pool.submit(contender);
            assertTrue(ready.await(10,TimeUnit.SECONDS)); start.countDown();
            assertNotEquals(a.get(20,TimeUnit.SECONDS),b.get(20,TimeUnit.SECONDS));
            assertEquals(1,jdbc.queryForObject("select count(*) from wf_attempt where task_id=?",Integer.class,task));
            assertNotNull(repo.findTask(task).orElseThrow().currentAttemptId());
        } finally { start.countDown(); pool.shutdownNow(); assertTrue(pool.awaitTermination(10,TimeUnit.SECONDS)); }
    }

    @Test void terminalWithoutCloseoutStillOccupiesAttemptSlot() {
        activate(); UUID task=readyTask(); Attempt first=attempt(task); repo.createAttempt(first,1);
        repo.transitionAttempt(workflow,task,first.id(),0,AttemptLife.ADMITTED,null);
        repo.transitionAttempt(workflow,task,first.id(),1,AttemptLife.ACTIVE,null);
        repo.transitionAttempt(workflow,task,first.id(),2,AttemptLife.ENDED,AttemptOutcome.COMPLETED);
        var error=assertThrows(IllegalStateException.class,() -> repo.createAttempt(attempt(task),2));
        assertEquals("STOP_UNCONFIRMED",error.getMessage());
        assertThrows(DataIntegrityViolationException.class,() -> jdbc.update("""
            insert into wf_attempt(attempt_id,task_id,workflow_id,binding_id,binding_generation,assigned_role,lifecycle,entity_revision)
            values (?,?,?,?,1,'DEVELOPER','CREATED',0)""",id(),task,workflow,binding));
        // This isolated SQL is a synthetic closeout fact, not evidence of a real stopped writer.
        jdbc.update("update wf_attempt set execution_closed=true where attempt_id=?",first.id());
        repo.createAttempt(attempt(task),2);
        assertThrows(DataIntegrityViolationException.class,() -> jdbc.update("update wf_attempt set execution_closed=false where attempt_id=?",first.id()));
    }

    @Test void goalBudgetAndDefectLineageSurviveSuccessorAndCannotReset() {
        foundation(); UUID defect=id(); repo.createDefect(new Defect(defect,goal,"fingerprint","work-package"));
        UUID defectTask=id(); repo.createTask(new Task(defectTask,workflow,defect,Role.DEVELOPER,TaskLife.DRAFT,null,0,0,null));
        assertEquals(1,repo.consumeAutomaticRework(workflow,defectTask,0));
        assertEquals(2,repo.consumeAutomaticRework(workflow,defectTask,1));
        assertThrows(IllegalStateException.class,() -> repo.consumeAutomaticRework(workflow,defectTask,2));
        jdbc.update("update wf_budget_scope set used_calls=2 where budget_scope_id=?",budget);
        UUID successor=id(), p=id(); repo.createBoundWorkflow(draft(successor,workflow),profile(successor,p),binding(successor,p,id()));
        assertEquals(budget,repo.findWorkflow(successor).orElseThrow().budgetScopeId());
        assertEquals(2,jdbc.queryForObject("select used_calls from wf_budget_scope where budget_scope_id=?",Integer.class,budget));
        assertThrows(DataIntegrityViolationException.class,() -> jdbc.update("update wf_budget_scope set used_calls=0 where budget_scope_id=?",budget));
        assertThrows(DataIntegrityViolationException.class,() -> jdbc.update("update wf_defect_lineage set automatic_rework_used=0 where defect_id=?",defect));
        assertThrows(DataIntegrityViolationException.class,() -> repo.createDefect(new Defect(id(),goal,"fingerprint","other")));
    }

    @Test void foreignProjectDefectCannotBeAttached() {
        foundation(); UUID otherProject=id(), otherGoal=id(), defect=id();
        new ProjectRepository(jdbc).insert(otherProject,"other","/fixture/"+otherProject,null,"codex",null);
        jdbc.update("insert into wf_goal_lineage(goal_id,project_id,title,acceptance_reference) values (?,?,?,?)",otherGoal,otherProject,"other","accept");
        repo.createDefect(new Defect(defect,otherGoal,"f","p")); UUID task=id();
        assertThrows(DataIntegrityViolationException.class,() -> repo.createTask(new Task(task,workflow,defect,Role.DEVELOPER,TaskLife.DRAFT,null,0,0,null)));
        assertTrue(repo.findTask(task).isEmpty());
    }

    @Test void sameProjectOtherGoalCannotAttachButSameGoalSuccessorCanReuseRoot() {
        foundation(); UUID otherGoal=id(), defect=id(), wrongTask=id();
        jdbc.update("insert into wf_goal_lineage(goal_id,project_id,title,acceptance_reference) values (?,?,?,?)",otherGoal,project,"other","accept");
        repo.createDefect(new Defect(defect,otherGoal,"wrong-goal","package"));
        assertThrows(DataIntegrityViolationException.class,() -> repo.createTask(new Task(wrongTask,workflow,defect,Role.DEVELOPER,TaskLife.DRAFT,null,0,0,null)));
        assertThrows(DataIntegrityViolationException.class,() -> jdbc.update("""
            insert into wf_task(task_id,workflow_id,project_id,goal_id,defect_id,assigned_role,lifecycle)
            values (?,?,?,?,?,'DEVELOPER','DRAFT')""",wrongTask,workflow,project,goal,defect));
        UUID rightDefect=id(); repo.createDefect(new Defect(rightDefect,goal,"right-goal","package"));
        UUID successor=id(), p=id(), task1=id(), task2=id();
        repo.createBoundWorkflow(draft(successor,workflow),profile(successor,p),binding(successor,p,id()));
        repo.createTask(new Task(task1,workflow,rightDefect,Role.DEVELOPER,TaskLife.DRAFT,null,0,0,null));
        repo.createTask(new Task(task2,successor,rightDefect,Role.DEVELOPER,TaskLife.DRAFT,null,0,0,null));
        assertEquals(1,repo.consumeAutomaticRework(workflow,task1,0));
        assertEquals(2,repo.consumeAutomaticRework(successor,task2,1));
        assertThrows(IllegalStateException.class,() -> repo.consumeAutomaticRework(workflow,task2,2));
        assertThrows(DataIntegrityViolationException.class,() -> jdbc.update("update wf_task set goal_id=? where task_id=?",otherGoal,task1));
    }

    @Test void bindingBundleCommitsOnceAndFinalMemberFailureRollsBackEverything() {
        activate(); UUID p1=id(), p2=id(), b1=id(), b2=id();
        var first=new WorkflowRepository.BindingRegistration(profile(workflow,p1),new Binding(b1,workflow,id(),p1,Role.QA,1,true));
        var second=new WorkflowRepository.BindingRegistration(profile(workflow,p2),new Binding(b2,workflow,id(),p2,Role.INTEGRATOR,1,true));
        repo.registerBindings(workflow,List.of(first,second),2);
        assertEquals(3,repo.findWorkflow(workflow).orElseThrow().revision());
        assertEquals(2,jdbc.queryForObject("select count(*) from wf_binding where binding_id in (?,?)",Integer.class,b1,b2));
        UUID p3=id(), p4=id(), b3=id(), b4=id();
        var good=new WorkflowRepository.BindingRegistration(profile(workflow,p3),new Binding(b3,workflow,id(),p3,Role.QA,1,true));
        // The last identity is internally valid but conflicts with an already persisted active actor/role.
        var bad=new WorkflowRepository.BindingRegistration(profile(workflow,p4),new Binding(b4,workflow,first.binding().actorId(),p4,Role.QA,1,true));
        assertThrows(DataIntegrityViolationException.class,() -> repo.registerBindings(workflow,List.of(good,bad),3));
        assertEquals(0,jdbc.queryForObject("select count(*) from wf_binding where binding_id in (?,?)",Integer.class,b3,b4));
        assertEquals(0,jdbc.queryForObject("select count(*) from wf_profile_snapshot where profile_id in (?,?)",Integer.class,p3,p4));
        assertEquals(3,repo.findWorkflow(workflow).orElseThrow().revision());
        // Fail after the first member has actually been inserted to exercise transaction rollback.
        var late=new WorkflowRepository.BindingRegistration(profile(workflow,p4),new Binding(b4,workflow,id(),p4,Role.INTEGRATOR,1,true));
        jdbc.execute("create function be101_reject_last_binding() returns trigger language plpgsql as $$ begin "
            + "if new.binding_id='"+b4+"'::uuid then raise exception 'fixture rejects last binding' using errcode='23514'; end if; return new; end $$");
        jdbc.execute("create trigger be101_reject_last before insert on wf_binding for each row execute function be101_reject_last_binding()");
        try { assertThrows(DataIntegrityViolationException.class,() -> repo.registerBindings(workflow,List.of(good,late),3)); }
        finally { jdbc.execute("drop trigger be101_reject_last on wf_binding"); jdbc.execute("drop function be101_reject_last_binding()"); }
        assertEquals(0,jdbc.queryForObject("select count(*) from wf_binding where binding_id in (?,?)",Integer.class,b3,b4));
        assertEquals(0,jdbc.queryForObject("select count(*) from wf_profile_snapshot where profile_id in (?,?)",Integer.class,p3,p4));
        assertEquals(3,repo.findWorkflow(workflow).orElseThrow().revision());
        assertThrows(IllegalArgumentException.class,() -> repo.registerBindings(workflow,List.of(good,good),3));
        assertEquals(3,repo.findWorkflow(workflow).orElseThrow().revision());
    }

    @Test void developerBindingCannotBeAssignedToQaTaskEvenByDirectSql() {
        activate(); UUID task=id();
        repo.createTask(new Task(task,workflow,null,Role.QA,TaskLife.DRAFT,null,0,0,null));
        repo.transitionTask(workflow,task,0,TaskLife.READY,null,YES);
        assertEquals("FORBIDDEN",assertThrows(IllegalStateException.class,() -> repo.createAttempt(attempt(task),1)).getMessage());
        assertThrows(DataIntegrityViolationException.class,() -> jdbc.update("""
            insert into wf_attempt(attempt_id,task_id,workflow_id,binding_id,binding_generation,assigned_role,lifecycle,entity_revision)
            values (?,?,?,?,1,'QA','CREATED',0)""",id(),task,workflow,binding));
        assertThrows(DataIntegrityViolationException.class,() -> jdbc.update("update wf_task set assigned_role='DEVELOPER' where task_id=?",task));
        assertNull(repo.findTask(task).orElseThrow().currentAttemptId());
        assertEquals(0,jdbc.queryForObject("select count(*) from wf_attempt where task_id=?",Integer.class,task));
    }

    @Test void secondRoleCanBeRegisteredAtomicallyAndRunItsOwnTask() {
        activate(); UUID p=id(), b=id(), qaActor=id(), task=id();
        var qaBinding=new Binding(b,workflow,qaActor,p,Role.QA,1,true);
        repo.registerBinding(workflow,profile(workflow,p),qaBinding,2);
        assertEquals(3,repo.findWorkflow(workflow).orElseThrow().revision());
        assertEquals(Role.QA,repo.findBinding(b).orElseThrow().role());
        UUID badProfile=id(), badBinding=id();
        assertThrows(IllegalStateException.class,() -> repo.registerBinding(workflow,profile(workflow,badProfile),
            new Binding(badBinding,workflow,id(),badProfile,Role.QA,1,true),2));
        assertEquals(0,jdbc.queryForObject("select count(*) from wf_profile_snapshot where profile_id=?",Integer.class,badProfile));
        assertThrows(DataIntegrityViolationException.class,() -> repo.registerBinding(workflow,profile(workflow,badProfile),
            new Binding(badBinding,workflow,qaActor,badProfile,Role.QA,1,true),3));
        assertEquals(0,jdbc.queryForObject("select count(*) from wf_profile_snapshot where profile_id=?",Integer.class,badProfile));
        repo.createTask(new Task(task,workflow,null,Role.QA,TaskLife.DRAFT,null,0,0,null));
        repo.transitionTask(workflow,task,0,TaskLife.READY,null,YES);
        var attempt=new Attempt(id(),task,workflow,b,1,AttemptLife.CREATED,null,0,false);
        repo.createAttempt(attempt,1);
        assertEquals(attempt.id(),repo.findTask(task).orElseThrow().currentAttemptId());
    }

    @Test void predecessorCannotReplaceBudgetRootToResetHistory() {
        foundation(); UUID newBudget=id(), successor=id(), p=id();
        jdbc.update("""
            insert into wf_budget_scope(budget_scope_id,project_id,goal_id,grant_id,max_calls,max_attempts,max_tasks,max_wall_seconds,max_artifact_bytes)
            values (?,?,?,?,10,10,10,100,1000)""",newBudget,project,goal,grant);
        Workflow invalid=new Workflow(successor,project,jdbc.queryForObject("select host_id from wf_host_installation where singleton",UUID.class),goal,grant,newBudget,workflow,WorkflowLife.DRAFT,null,Phase.PREPARATION,Recovery.NONE,false,0);
        assertThrows(DataIntegrityViolationException.class,() -> repo.createBoundWorkflow(invalid,profile(successor,p),binding(successor,p,id())));
        assertTrue(repo.findWorkflow(successor).isEmpty());
    }

    @Test void successorWaitsForPredecessorCloseout() {
        foundation(); UUID successor=id(), p=id();
        repo.createBoundWorkflow(draft(successor,workflow),profile(successor,p),binding(successor,p,id()));
        assertEquals("PREDECESSOR_UNRESOLVED",assertThrows(IllegalStateException.class,() ->
            repo.transitionWorkflow(successor,0,WorkflowLife.READY,null,YES)).getMessage());
        assertThrows(DataIntegrityViolationException.class,() -> jdbc.update("update wf_workflow set predecessor_id=null where workflow_id=?",successor));
        repo.transitionWorkflow(workflow,0,WorkflowLife.CANCELLING,null,YES);
        repo.transitionWorkflow(workflow,1,WorkflowLife.ENDED,WorkflowOutcome.CANCELLED,YES);
        assertEquals(WorkflowLife.READY,repo.transitionWorkflow(successor,0,WorkflowLife.READY,null,YES).life());
    }

    @Test void fixedRunIdExistsBeforeIndependentNativeAdmission() {
        activate(); UUID task=readyTask(); Attempt a=attempt(task); repo.createAttempt(a,1);
        assertThrows(IllegalArgumentException.class,() -> repo.createTurn(new Turn(id(),a.id(),null,TurnPurpose.RECEIVE,1),workflow,task,0));
        UUID run=id(), turn=id(); repo.createTurn(new Turn(turn,a.id(),run,TurnPurpose.RECEIVE,1),workflow,task,0);
        assertThrows(DataIntegrityViolationException.class,() -> jdbc.update(
            "insert into wf_turn(turn_id,attempt_id,run_id,purpose,ordinal) values (?,?,null,'RECEIVE',2)",id(),a.id()));
        assertThrows(DataIntegrityViolationException.class,() -> jdbc.update(
            "insert into wf_turn(turn_id,attempt_id,run_id,purpose,ordinal) values (?,?,?,'RECEIVE',2)",id(),a.id(),run));
        assertEquals(run,jdbc.queryForObject("select run_id from wf_turn where turn_id=?",UUID.class,turn));
        assertEquals(0,jdbc.queryForObject("select count(*) from task_run where run_id=?",Integer.class,run));
        assertThrows(DataIntegrityViolationException.class,() -> jdbc.update("update wf_turn set run_id=? where turn_id=?",id(),turn));
        assertThrows(DataIntegrityViolationException.class,() -> jdbc.update("update wf_turn set purpose='EXECUTE' where turn_id=?",turn));
        assertThrows(DataIntegrityViolationException.class,() -> jdbc.update("update wf_attempt set binding_generation=2 where attempt_id=?",a.id()));
        assertThrows(DataIntegrityViolationException.class,() -> jdbc.update("update wf_task set task_id=? where task_id=?",id(),task));
    }

    @Test void bindingGenerationGrantAndProfileAreDurableGuards() {
        activate(); UUID task=readyTask();
        var principal=new WorkflowAuthorization.Principal(actor,project,false);
        var conditions=new WorkflowAuthorization.Conditions(true,true,true,true);
        assertTrue(repo.allowedActions(workflow,principal,binding,1L,conditions).get(WorkflowAuthorization.Action.ACCEPT_TASK).enabled());
        jdbc.update("update wf_binding set generation=2 where binding_id=?",binding);
        assertThrows(DataIntegrityViolationException.class,() -> jdbc.update("update wf_binding set generation=1 where binding_id=?",binding));
        assertFalse(repo.allowedActions(workflow,principal,binding,1L,conditions).get(WorkflowAuthorization.Action.ACCEPT_TASK).enabled());
        assertEquals("STALE_BINDING",assertThrows(IllegalStateException.class,() -> repo.createAttempt(attempt(task),1)).getMessage());
        assertThrows(DataIntegrityViolationException.class,() -> jdbc.update("update wf_profile_snapshot set model='changed' where profile_id=?",profile));
        jdbc.update("update wf_authorization_grant set state='REVOKED' where grant_id=?",grant);
        assertThrows(DataIntegrityViolationException.class,() -> jdbc.update("update wf_authorization_grant set state='ACTIVE' where grant_id=?",grant));
        assertFalse(repo.allowedActions(workflow,principal,binding,2L,conditions).get(WorkflowAuthorization.Action.ACCEPT_TASK).enabled());
        assertTrue(java.util.Arrays.stream(WorkflowRepository.class.getMethods()).noneMatch(m -> m.getName().equals("inAuthorizedTransaction")),
            "arbitrary mutation callbacks must not bypass the projection journal");
        assertEquals("GRANT_INACTIVE",assertThrows(IllegalStateException.class,() -> repo.createAttempt(attempt(task),1)).getMessage());
        assertEquals(0,jdbc.queryForObject("select count(*) from wf_attempt where task_id=?",Integer.class,task));
    }

    @Test void revokedGrantPreventsPreallocatingAnotherTurn() {
        activate(); UUID task=readyTask(); Attempt a=attempt(task); repo.createAttempt(a,1);
        jdbc.update("update wf_authorization_grant set state='REVOKED' where grant_id=?",grant);
        assertEquals("GRANT_INACTIVE",assertThrows(IllegalStateException.class,() ->
            repo.createTurn(new Turn(id(),a.id(),id(),TurnPurpose.RECEIVE,1),workflow,task,0)).getMessage());
        assertEquals(0,jdbc.queryForObject("select count(*) from wf_turn where attempt_id=?",Integer.class,a.id()));
    }

    private void awaitBlockedBackend(String applicationName) throws Exception {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
        do {
            if (jdbc.queryForObject("select count(*) from pg_stat_activity where application_name=? and wait_event_type='Lock'",
                    Integer.class,applicationName)>0) return;
            Thread.sleep(25);
        } while (System.nanoTime()<deadline);
        fail("backend did not reach a PostgreSQL lock wait: "+applicationName);
    }

    @Test void bindingRevocationCommitsFirstAndFencesBlockedTurnCreation() throws Exception {
        activate(); UUID task=readyTask(); Attempt a=attempt(task); repo.createAttempt(a,1);
        var pool=Executors.newSingleThreadExecutor();
        try (Connection blocker=source.getConnection()) {
            blocker.setAutoCommit(false);
            try (PreparedStatement sql=blocker.prepareStatement("update wf_binding set active=false,generation=2 where binding_id=?")) {
                sql.setObject(1,binding); assertEquals(1,sql.executeUpdate());
            }
            var contender=pool.submit(() -> assertThrows(IllegalStateException.class,() -> tx.executeWithoutResult(s -> {
                jdbc.execute("set local application_name='be101_v3_turn_loses'");
                repo.createTurn(new Turn(id(),a.id(),id(),TurnPurpose.RECEIVE,1),workflow,task,0);
            })));
            awaitBlockedBackend("be101_v3_turn_loses");
            blocker.commit();
            assertEquals("STALE_BINDING",contender.get(15,TimeUnit.SECONDS).getMessage());
            assertEquals(0,jdbc.queryForObject("select count(*) from wf_turn where attempt_id=?",Integer.class,a.id()));
            repo.transitionAttempt(workflow,task,a.id(),0,AttemptLife.STOPPING,null);
            repo.transitionAttempt(workflow,task,a.id(),1,AttemptLife.ENDED,AttemptOutcome.CANCELLED);
        } finally { pool.shutdownNow(); assertTrue(pool.awaitTermination(10,TimeUnit.SECONDS)); }
    }

    @Test void grantRevocationCommitsFirstAndFencesBlockedAdmission() throws Exception {
        activate(); UUID task=readyTask(); Attempt a=attempt(task); repo.createAttempt(a,1);
        var pool=Executors.newSingleThreadExecutor();
        try (Connection blocker=source.getConnection()) {
            blocker.setAutoCommit(false);
            try (PreparedStatement sql=blocker.prepareStatement("update wf_authorization_grant set state='REVOKED' where grant_id=?")) {
                sql.setObject(1,grant); assertEquals(1,sql.executeUpdate());
            }
            var contender=pool.submit(() -> assertThrows(IllegalStateException.class,() -> tx.executeWithoutResult(s -> {
                jdbc.execute("set local application_name='be101_v3_admit_loses'");
                repo.transitionAttempt(workflow,task,a.id(),0,AttemptLife.ADMITTED,null);
            })));
            awaitBlockedBackend("be101_v3_admit_loses");
            blocker.commit();
            assertEquals("GRANT_INACTIVE",contender.get(15,TimeUnit.SECONDS).getMessage());
            assertEquals("GRANT_INACTIVE",assertThrows(IllegalStateException.class,() ->
                repo.transitionTask(workflow,task,2,TaskLife.ACTIVE,null,YES)).getMessage());
            repo.transitionAttempt(workflow,task,a.id(),0,AttemptLife.STOPPING,null);
            repo.transitionAttempt(workflow,task,a.id(),1,AttemptLife.ENDED,AttemptOutcome.CANCELLED);
        } finally { pool.shutdownNow(); assertTrue(pool.awaitTermination(10,TimeUnit.SECONDS)); }
    }

    @Test void turnCreationCommitsFirstAndBlocksConcurrentBindingRevocation() throws Exception {
        activate(); UUID task=readyTask(); Attempt a=attempt(task); repo.createAttempt(a,1); UUID turn=id();
        var pool=Executors.newFixedThreadPool(2); var created=new CountDownLatch(1); var release=new CountDownLatch(1);
        try {
            var winner=pool.submit(() -> tx.executeWithoutResult(s -> {
                repo.createTurn(new Turn(turn,a.id(),id(),TurnPurpose.RECEIVE,1),workflow,task,0);
                created.countDown();
                try { if (!release.await(10,TimeUnit.SECONDS)) throw new IllegalStateException("timeout"); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
            }));
            assertTrue(created.await(10,TimeUnit.SECONDS));
            var revoke=pool.submit(() -> tx.executeWithoutResult(s -> {
                jdbc.execute("set local application_name='be101_v3_binding_loses'");
                jdbc.update("update wf_binding set active=false,generation=2 where binding_id=?",binding);
            }));
            awaitBlockedBackend("be101_v3_binding_loses"); release.countDown();
            winner.get(15,TimeUnit.SECONDS); revoke.get(15,TimeUnit.SECONDS);
            assertEquals(1,jdbc.queryForObject("select count(*) from wf_turn where turn_id=?",Integer.class,turn));
            assertFalse(repo.findBinding(binding).orElseThrow().active());
        } finally { release.countDown(); pool.shutdownNow(); assertTrue(pool.awaitTermination(10,TimeUnit.SECONDS)); }
    }

    @Test void admissionCommitsFirstAndBlocksConcurrentGrantRevocation() throws Exception {
        activate(); UUID task=readyTask(); Attempt a=attempt(task); repo.createAttempt(a,1);
        var pool=Executors.newFixedThreadPool(2); var admitted=new CountDownLatch(1); var release=new CountDownLatch(1);
        try {
            var winner=pool.submit(() -> tx.executeWithoutResult(s -> {
                repo.transitionAttempt(workflow,task,a.id(),0,AttemptLife.ADMITTED,null);
                admitted.countDown();
                try { if (!release.await(10,TimeUnit.SECONDS)) throw new IllegalStateException("timeout"); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
            }));
            assertTrue(admitted.await(10,TimeUnit.SECONDS));
            var revoke=pool.submit(() -> tx.executeWithoutResult(s -> {
                jdbc.execute("set local application_name='be101_v3_grant_loses'");
                jdbc.update("update wf_authorization_grant set state='REVOKED' where grant_id=?",grant);
            }));
            awaitBlockedBackend("be101_v3_grant_loses"); release.countDown();
            winner.get(15,TimeUnit.SECONDS); revoke.get(15,TimeUnit.SECONDS);
            assertEquals(AttemptLife.ADMITTED,repo.findAttempt(a.id()).orElseThrow().life());
            assertEquals("GRANT_INACTIVE",assertThrows(IllegalStateException.class,() ->
                repo.transitionAttempt(workflow,task,a.id(),1,AttemptLife.ACTIVE,null)).getMessage());
            repo.transitionAttempt(workflow,task,a.id(),1,AttemptLife.STOPPING,null);
            repo.transitionAttempt(workflow,task,a.id(),2,AttemptLife.ENDED,AttemptOutcome.CANCELLED);
        } finally { release.countDown(); pool.shutdownNow(); assertTrue(pool.awaitTermination(10,TimeUnit.SECONDS)); }
    }

    @Test void generationChangeWithoutDeactivationFencesTurnAndAdmission() {
        activate(); UUID task=readyTask(); Attempt a=attempt(task); repo.createAttempt(a,1);
        jdbc.update("update wf_binding set generation=2 where binding_id=?",binding);
        assertEquals("STALE_BINDING",assertThrows(IllegalStateException.class,() ->
            repo.createTurn(new Turn(id(),a.id(),id(),TurnPurpose.RECEIVE,1),workflow,task,0)).getMessage());
        assertEquals("STALE_BINDING",assertThrows(IllegalStateException.class,() ->
            repo.transitionAttempt(workflow,task,a.id(),0,AttemptLife.ADMITTED,null)).getMessage());
        repo.transitionAttempt(workflow,task,a.id(),0,AttemptLife.STOPPING,null);
        repo.transitionAttempt(workflow,task,a.id(),1,AttemptLife.ENDED,AttemptOutcome.CANCELLED);
    }

    @Test void unfinishedTaskPreventsWorkflowCloseEvenWithForgedFacts() {
        activate(); readyTask();
        assertEquals("STOP_UNCONFIRMED",assertThrows(IllegalStateException.class,() ->
            repo.transitionWorkflow(workflow,2,WorkflowLife.ENDED,WorkflowOutcome.COMPLETED,YES)).getMessage());
        assertEquals(WorkflowLife.ACTIVE,repo.findWorkflow(workflow).orElseThrow().life());
    }

    @Test void legacyUnmanagedRunStillReservesWithoutWorkflowBinding() {
        UUID conversation=id();
        new ConversationRepository(jdbc).insert(conversation,project,"codex","fixture",null);
        jdbc.update("update conversation set execution_state='LEGACY' where conversation_id=?",conversation);
        var journal=new RunJournal(jdbc,tx);
        var reservation=journal.reserve(project,conversation,"fixture",JsonMapper.builder().build().createObjectNode(),"idem-"+id(),"agentsmaster-run-"+id());
        assertFalse(reservation.replay());
        assertEquals(TaskRunRepository.QUEUED,jdbc.queryForObject("select state from task_run where run_id=?",String.class,reservation.runId()));
        assertEquals(0,jdbc.queryForObject("select count(*) from wf_workflow where project_id=?",Integer.class,project));
    }
}
