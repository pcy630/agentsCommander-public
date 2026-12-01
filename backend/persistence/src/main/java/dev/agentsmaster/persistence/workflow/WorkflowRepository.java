package dev.agentsmaster.persistence.workflow;

import dev.agentsmaster.domain.workflow.WorkflowAuthorization;
import dev.agentsmaster.domain.workflow.WorkflowFoundation.*;
import dev.agentsmaster.domain.workflow.WorkflowStateService;
import dev.agentsmaster.persistence.workflow.representation.ExpectedWorkflowScope;
import dev.agentsmaster.persistence.workflow.representation.DecodedProfileSnapshot;
import java.util.ArrayList;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.HashSet;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import static dev.agentsmaster.domain.workflow.WorkflowModel.*;

/**
 * BE-101 managed workflow foundation. All writes use this repository's transaction template.
 * This is not a native run queue, command inbox, HTTP authorization adapter, or stop verifier.
 */
public final class WorkflowRepository {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final WorkflowProjectionJournal projections;
    private final WorkflowFormatGateRepository formatGate;
    private final WorkflowWriterContext writer;
    private final WorkflowStateService states = new WorkflowStateService();
    private final WorkflowAuthorization authorization = new WorkflowAuthorization();

    public WorkflowRepository(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this(jdbc,transactions,WorkflowWriterContext.bootstrap(jdbc));
    }

    /** Explicit process configuration is needed for a later maintained epoch; never from a request. */
    public WorkflowRepository(JdbcTemplate jdbc, TransactionTemplate transactions, WorkflowWriterContext writer) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.transactions = Objects.requireNonNull(transactions);
        this.writer = Objects.requireNonNull(writer);
        this.formatGate = new WorkflowFormatGateRepository(jdbc);
        this.projections = new WorkflowProjectionJournal(jdbc);
    }
    private WorkflowFormatGateRepository.WriterLease writerLease() {
        return formatGate.lockWriter(writer);
    }

    /** Creates a new goal, grant, budget, workflow, profile and binding atomically. */
    public void createFoundation(Goal goal, Grant grant, Budget budget, Workflow workflow,
                                 Profile profile, Binding binding) {
        transactions.executeWithoutResult(s -> {
            projections.requireStateTransaction();
            lifecycleShared(goal.projectId());
            var lease=writerLease();
            if(!writer.hostId().equals(workflow.hostId())) throw new IllegalStateException("FORMAT_SCOPE_MISMATCH");
            var decoded=projections.prepareNewProfile(profile,new ExpectedWorkflowScope(workflow.hostId(),workflow.projectId(),workflow.id()));
            jdbc.update("insert into wf_goal_lineage(goal_id,project_id,title,acceptance_reference) values (?,?,?,?)",
                goal.id(), goal.projectId(), goal.title(), goal.acceptanceReference());
            jdbc.update("insert into wf_authorization_grant(grant_id,project_id,goal_id,approved_by,approved_scope) values (?,?,?,?,?)",
                grant.id(), grant.projectId(), grant.goalId(), grant.approvedBy(), grant.approvedScope());
            jdbc.update("""
                insert into wf_budget_scope(budget_scope_id,project_id,goal_id,grant_id,max_calls,max_attempts,max_tasks,
                                            max_wall_seconds,max_artifact_bytes,max_context_tokens,max_cost,currency)
                values (?,?,?,?,?,?,?,?,?,?,?,?)""", budget.id(), budget.projectId(), budget.goalId(), budget.grantId(),
                budget.maxCalls(), budget.maxAttempts(), budget.maxTasks(), budget.maxWallSeconds(), budget.maxArtifactBytes(),
                budget.maxContextTokens(), budget.maxCost(), budget.currency());
            insertWorkflow(workflow, profile, binding, decoded, lease);
        });
    }

    /** A successor may reuse existing authorization roots; their counters are never recreated. */
    public void createBoundWorkflow(Workflow workflow, Profile profile, Binding binding) {
        transactions.executeWithoutResult(s -> {
            projections.requireStateTransaction();
            lifecycleShared(workflow.projectId());
            var lease=writerLease();
            if(!writer.hostId().equals(workflow.hostId())) throw new IllegalStateException("FORMAT_SCOPE_MISMATCH");
            var decoded=projections.prepareNewProfile(profile,new ExpectedWorkflowScope(workflow.hostId(),workflow.projectId(),workflow.id()));
            insertWorkflow(workflow, profile, binding, decoded, lease);
        });
    }

    public record BindingRegistration(Profile profile, Binding binding) {
        public BindingRegistration { Objects.requireNonNull(profile); Objects.requireNonNull(binding); }
    }

    /** Single-element convenience delegates to the same atomic batch operation. */
    public void registerBinding(UUID workflowId, Profile profile, Binding binding, long expectedWorkflowRevision) {
        registerBindings(workflowId, List.of(new BindingRegistration(profile, binding)), expectedWorkflowRevision);
    }

    /** Validates the whole bundle first; all profiles and bindings commit with one revision change. */
    public void registerBindings(UUID workflowId, List<BindingRegistration> registrations, long expectedWorkflowRevision) {
        Objects.requireNonNull(workflowId);
        List<BindingRegistration> bundle = List.copyOf(registrations);
        if (bundle.isEmpty()) throw new IllegalArgumentException("empty binding bundle");
        var profiles = new HashSet<UUID>();
        var bindings = new HashSet<UUID>();
        var actorRoles = new HashSet<String>();
        for (BindingRegistration registration : bundle) {
            Profile profile = registration.profile(); Binding binding = registration.binding();
            if (!workflowId.equals(profile.workflowId()) || !workflowId.equals(binding.workflowId())
                || !profile.id().equals(binding.profileId()) || !binding.active()
                || !profiles.add(profile.id()) || !bindings.add(binding.id())
                || !actorRoles.add(binding.actorId() + ":" + binding.role().name()))
                throw new IllegalArgumentException("workflow/profile/binding identity mismatch or duplicate in bundle");
        }
        transactions.executeWithoutResult(s -> {
            projections.requireStateTransaction();
            withLifecycleForWorkflow(workflowId);
            var lease=writerLease();
            Workflow workflow = lockWorkflow(workflowId);
            checkRevision(workflow.revision(), expectedWorkflowRevision);
            if (workflow.life() == WorkflowLife.ENDED || workflow.life() == WorkflowLife.CANCELLING)
                throw new IllegalStateException("STATE_CONFLICT");
            requireActiveGrant(workflow.grantId());
            // Resolve the entire bundle's currently visible conflicts before writing its first member.
            // Database constraints remain the final arbiter for races with other workflows.
            List<DecodedProfileSnapshot> decoded=new ArrayList<>();
            for (BindingRegistration registration : bundle) {
                Profile p = registration.profile(); Binding b = registration.binding();
                decoded.add(projections.prepareNewProfile(p,new ExpectedWorkflowScope(workflow.hostId(),workflow.projectId(),workflow.id())));
                if (Boolean.TRUE.equals(jdbc.queryForObject("""
                    select exists(select 1 from wf_profile_snapshot where profile_id=?)
                        or exists(select 1 from wf_binding where binding_id=?)
                        or exists(select 1 from wf_binding where workflow_id=? and actor_id=? and role=? and active)
                    """, Boolean.class, p.id(), b.id(), workflowId, b.actorId(), b.role().name())))
                    throw new DataIntegrityViolationException("BINDING_IDENTITY_CONFLICT");
            }
            for (int i=0;i<bundle.size();i++) {
                Binding binding = bundle.get(i).binding();
                projections.insertProfile(workflowId,decoded.get(i),lease);
                jdbc.update("""
                insert into wf_binding(binding_id,workflow_id,actor_id,profile_id,role,generation,active)
                values (?,?,?,?,?,?,?)""", binding.id(), binding.workflowId(), binding.actorId(), binding.profileId(),
                binding.role().name(), binding.generation(), true);
            }
            changed(jdbc.update("update wf_workflow set entity_revision=entity_revision+1 where workflow_id=? and entity_revision=?",
                workflowId, expectedWorkflowRevision));
            projections.gap(workflowId,"WORKFLOW",workflowId,"WORKFLOW_DYNAMIC_FACTS_UNAVAILABLE",lease);
            for (int i=0;i<bundle.size();i++) {
                projections.publishProfile(workflowId,decoded.get(i),lease);
                projections.binding(workflowId,bundle.get(i).binding().id(),lease);
            }
        });
    }

    private void insertWorkflow(Workflow w, Profile p, Binding b, DecodedProfileSnapshot decoded, WorkflowFormatGateRepository.WriterLease lease) {
        if (w.life() != WorkflowLife.DRAFT || w.outcome() != null || w.revision() != 0 || w.dispatchPaused())
            throw new IllegalArgumentException("new workflow must be unpaused DRAFT revision zero");
        if (!w.id().equals(p.workflowId()) || !w.id().equals(b.workflowId()) || !p.id().equals(b.profileId()) || !b.active())
            throw new IllegalArgumentException("workflow/profile/binding identity mismatch");
        requireActiveGrant(w.grantId());
        jdbc.update("""
            insert into wf_workflow(workflow_id,project_id,host_id,goal_id,grant_id,budget_scope_id,predecessor_id,
                                    lifecycle,outcome,phase,recovery,dispatch_paused,entity_revision)
            values (?,?,?,?,?,?,?,?,?,?,?,?,?)""", w.id(), w.projectId(), w.hostId(), w.goalId(), w.grantId(),
            w.budgetScopeId(), w.predecessorId(), w.life().name(), name(w.outcome()), w.phase().name(), w.recovery().name(),
            w.dispatchPaused(), w.revision());
        projections.insertProfile(w.id(),decoded,lease);
        jdbc.update("""
            insert into wf_binding(binding_id,workflow_id,actor_id,profile_id,role,generation,active)
            values (?,?,?,?,?,?,?)""", b.id(), b.workflowId(), b.actorId(), b.profileId(), b.role().name(), b.generation(), b.active());
        projections.gap(w.id(),"WORKFLOW",w.id(),"WORKFLOW_DYNAMIC_FACTS_UNAVAILABLE",lease);
        projections.publishProfile(w.id(),decoded,lease);
        projections.binding(w.id(),b.id(),lease);
    }

    public Optional<Workflow> findWorkflow(UUID id) {
        return first(jdbc.query("select * from wf_workflow where workflow_id=?", (rs, n) -> workflow(rs), id));
    }

    public Optional<Binding> findBinding(UUID id) {
        return first(jdbc.query("select * from wf_binding where binding_id=?", (rs, n) -> binding(rs), id));
    }

    public Optional<Task> findTask(UUID id) {
        return first(jdbc.query("select * from wf_task where task_id=?", (rs, n) -> task(rs), id));
    }

    public Optional<Attempt> findAttempt(UUID id) {
        return first(jdbc.query("select * from wf_attempt where attempt_id=?", (rs, n) -> attempt(rs), id));
    }

    /** Read projection only. Conditions must be sourced from Host state rather than request fields. */
    public Map<WorkflowAuthorization.Action, WorkflowAuthorization.Decision> allowedActions(
        UUID workflowId, WorkflowAuthorization.Principal principal, UUID bindingId, Long generation,
        WorkflowAuthorization.Conditions conditions) {
        Workflow w = findWorkflow(workflowId).orElseThrow(() -> new IllegalStateException("NOT_FOUND"));
        Binding b = bindingId == null ? null : findBinding(bindingId).orElse(null);
        return authorization.allowed(w, principal, b, generation, withGrantState(conditions, w.grantId(), false));
    }

    public Workflow transitionWorkflow(UUID id, long expectedRevision, WorkflowLife to, WorkflowOutcome outcome,
                                       WorkflowStateService.Facts facts) {
        return transactions.execute(s -> {
            projections.requireStateTransaction();
            withLifecycleForWorkflow(id);
            var lease=writerLease();
            Workflow w = lockWorkflow(id);
            checkRevision(w.revision(), expectedRevision);
            states.workflow(w.life(), to, outcome, facts);
            if (to == WorkflowLife.READY || to == WorkflowLife.ACTIVE) {
                requireActiveGrant(w.grantId());
                if (w.predecessorId() != null && !Boolean.TRUE.equals(jdbc.queryForObject("""
                    select exists(select 1 from wf_workflow p where p.workflow_id=? and p.lifecycle='ENDED'
                        and not exists(select 1 from wf_attempt a where a.workflow_id=p.workflow_id and not a.execution_closed))
                    """, Boolean.class, w.predecessorId()))) throw new IllegalStateException("PREDECESSOR_UNRESOLVED");
            }
            if (to == WorkflowLife.ENDED && Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists(select 1 from wf_task where workflow_id=? and lifecycle <> 'ENDED')
                    or exists(select 1 from wf_attempt where workflow_id=? and not execution_closed)""",
                Boolean.class, id, id))) throw new IllegalStateException("STOP_UNCONFIRMED");
            changed(jdbc.update("update wf_workflow set lifecycle=?,outcome=?,entity_revision=entity_revision+1 where workflow_id=? and entity_revision=?",
                to.name(), name(outcome), id, expectedRevision));
            projections.gap(id,"WORKFLOW",id,"WORKFLOW_DYNAMIC_FACTS_UNAVAILABLE",lease);
            return findWorkflow(id).orElseThrow();
        });
    }

    public void createDefect(Defect defect) {
        transactions.executeWithoutResult(s -> {
            projections.requireStateTransaction();
            UUID projectId = jdbc.queryForObject("select project_id from wf_goal_lineage where goal_id=?", UUID.class, defect.goalId());
            lifecycleShared(Objects.requireNonNull(projectId));
            jdbc.update("insert into wf_defect_lineage(defect_id,project_id,goal_id,fingerprint,root_work_package) values (?,?,?,?,?)",
                defect.id(), projectId, defect.goalId(), defect.fingerprint(), defect.rootWorkPackage());
        });
    }

    /** Resolve the defect through its task and workflow, never through an unscoped caller-supplied defect id. */
    public int consumeAutomaticRework(UUID workflowId, UUID taskId, long expectedRevision) {
        return transactions.execute(s -> {
            projections.requireStateTransaction();
            withLifecycleForWorkflow(workflowId);
            var lease=writerLease();
            Workflow workflow = lockWorkflow(workflowId);
            requireActiveGrant(workflow.grantId());
            Task task = lockTask(workflowId, taskId);
            UUID defectId = task.defectId();
            if (defectId == null) throw new IllegalStateException("DEFECT_NOT_FOUND");
            List<Integer> counts = jdbc.query("""
                update wf_defect_lineage set automatic_rework_used=automatic_rework_used+1, revision=revision+1
                where defect_id=? and project_id=? and goal_id=? and revision=? and automatic_rework_used < 2 returning automatic_rework_used""",
                (rs, n) -> rs.getInt(1), defectId, workflow.projectId(), workflow.goalId(), expectedRevision);
            int used=first(counts).orElseThrow(() -> new IllegalStateException("REWORK_LIMIT_OR_VERSION_CONFLICT"));
            projections.gap(workflowId,"DEFECT",defectId,"DEFECT_PROJECTION_UNAVAILABLE",lease);
            return used;
        });
    }

    public void createTask(Task task) {
        if (task.life() != TaskLife.DRAFT || task.outcome() != null || task.currentAttemptId() != null || task.revision() != 0)
            throw new IllegalArgumentException("new task must be DRAFT without current attempt");
        transactions.executeWithoutResult(s -> {
            projections.requireStateTransaction();
            withLifecycleForWorkflow(task.workflowId());
            var lease=writerLease();
            Workflow w = lockWorkflow(task.workflowId());
            if (w.life() == WorkflowLife.ENDED || w.life() == WorkflowLife.CANCELLING) throw new IllegalStateException("STATE_CONFLICT");
            requireActiveGrant(w.grantId());
            if (task.defectId() != null && !Boolean.TRUE.equals(jdbc.queryForObject(
                "select exists(select 1 from wf_defect_lineage where defect_id=? and project_id=? and goal_id=?)",
                Boolean.class, task.defectId(), w.projectId(), w.goalId())))
                throw new DataIntegrityViolationException("DEFECT_GOAL_MISMATCH");
            jdbc.update("""
                insert into wf_task(task_id,workflow_id,project_id,goal_id,defect_id,assigned_role,lifecycle,outcome,entity_revision,contract_revision,current_attempt_id)
                values (?,?,?,?,?,?,?,?,?,?,?)""", task.id(), task.workflowId(), w.projectId(), w.goalId(), task.defectId(), task.assignedRole().name(), task.life().name(), null,
                task.revision(), task.contractRevision(), null);
            projections.gap(task.workflowId(),"TASK",task.id(),"TASK_ACTOR_ACTIONS_UNAVAILABLE",lease);
        });
    }

    public Task transitionTask(UUID workflowId, UUID taskId, long expectedRevision, TaskLife to,
                               TaskOutcome outcome, WorkflowStateService.Facts facts) {
        return transactions.execute(s -> {
            projections.requireStateTransaction();
            withLifecycleForWorkflow(workflowId);
            var lease=writerLease();
            Workflow w = lockWorkflow(workflowId);
            if (w.life() == WorkflowLife.ENDED) throw new IllegalStateException("STATE_CONFLICT");
            if (to == TaskLife.READY || to == TaskLife.ACTIVE) requireActiveGrant(w.grantId());
            Task t = lockTask(workflowId, taskId);
            checkRevision(t.revision(), expectedRevision);
            states.task(t.life(), to, outcome, facts);
            if ((to == TaskLife.REVIEW_PENDING || to == TaskLife.ENDED) && t.currentAttemptId() != null) {
                Attempt attempt = findAttempt(t.currentAttemptId()).orElseThrow();
                if (attempt.life() != AttemptLife.ENDED || !attempt.executionClosed()) throw new IllegalStateException("STOP_UNCONFIRMED");
            }
            changed(jdbc.update("update wf_task set lifecycle=?,outcome=?,entity_revision=entity_revision+1 where task_id=? and entity_revision=?",
                to.name(), name(outcome), taskId, expectedRevision));
            projections.gap(workflowId,"TASK",taskId,"TASK_ACTOR_ACTIONS_UNAVAILABLE",lease);
            return findTask(taskId).orElseThrow();
        });
    }

    /** Competing creators serialize on the workflow and task rows and must present the current task revision. */
    public void createAttempt(Attempt attempt, long expectedTaskRevision) {
        if (attempt.life() != AttemptLife.CREATED || attempt.outcome() != null || attempt.executionClosed() || attempt.revision() != 0)
            throw new IllegalArgumentException("new attempt must be CREATED without closeout");
        transactions.executeWithoutResult(s -> {
            projections.requireStateTransaction();
            withLifecycleForWorkflow(attempt.workflowId());
            var lease=writerLease();
            Workflow w = lockWorkflow(attempt.workflowId());
            if (w.life() != WorkflowLife.ACTIVE) throw new IllegalStateException("STATE_CONFLICT");
            requireActiveGrant(w.grantId());
            Task t = lockTask(attempt.workflowId(), attempt.taskId());
            checkRevision(t.revision(), expectedTaskRevision);
            if (t.life() != TaskLife.READY && t.life() != TaskLife.ACTIVE) throw new IllegalStateException("STATE_CONFLICT");
            if (t.currentAttemptId() != null) {
                Attempt current = findAttempt(t.currentAttemptId()).orElseThrow();
                if (current.life() != AttemptLife.ENDED || !current.executionClosed()) throw new IllegalStateException("STOP_UNCONFIRMED");
            }
            Binding binding = first(jdbc.query("select * from wf_binding where binding_id=? for share",
                (rs, n) -> binding(rs), attempt.bindingId())).orElseThrow(() -> new IllegalStateException("STALE_BINDING"));
            if (!binding.active() || !binding.workflowId().equals(attempt.workflowId())
                || binding.generation() != attempt.bindingGeneration()) throw new IllegalStateException("STALE_BINDING");
            if (binding.role() != t.assignedRole()) throw new IllegalStateException("FORBIDDEN");
            jdbc.update("""
                insert into wf_attempt(attempt_id,task_id,workflow_id,binding_id,binding_generation,assigned_role,lifecycle,outcome,entity_revision,execution_closed)
                values (?,?,?,?,?,?,?,?,?,?)""", attempt.id(), attempt.taskId(), attempt.workflowId(), attempt.bindingId(),
                attempt.bindingGeneration(), t.assignedRole().name(), attempt.life().name(), null, attempt.revision(), false);
            changed(jdbc.update("update wf_task set current_attempt_id=?,entity_revision=entity_revision+1 where task_id=? and entity_revision=?",
                attempt.id(), attempt.taskId(), expectedTaskRevision));
            projections.gap(attempt.workflowId(),"TASK",attempt.taskId(),"TASK_ACTOR_ACTIONS_UNAVAILABLE",lease);
            projections.gap(attempt.workflowId(),"ATTEMPT",attempt.id(),"ATTEMPT_SUPERSEDING_UNAVAILABLE",lease);
        });
    }

    /** A run ID may be persisted here before native admit; task_run is never inserted by this API. */
    public void createTurn(Turn turn, UUID workflowId, UUID taskId, long expectedAttemptRevision) {
        Objects.requireNonNull(turn.runId(), "fixed runId required before native admit");
        transactions.executeWithoutResult(s -> {
            projections.requireStateTransaction();
            withLifecycleForWorkflow(workflowId);
            var lease=writerLease();
            Workflow w = lockWorkflow(workflowId);
            if (w.life() != WorkflowLife.ACTIVE) throw new IllegalStateException("STATE_CONFLICT");
            requireActiveGrant(w.grantId());
            Task task = lockTask(workflowId, taskId);
            if (!turn.attemptId().equals(task.currentAttemptId())) throw new IllegalStateException("VERSION_CONFLICT");
            Attempt attempt = lockAuthorizedAttempt(task, turn.attemptId());
            checkRevision(attempt.revision(), expectedAttemptRevision);
            if (attempt.life() == AttemptLife.ENDED || attempt.life() == AttemptLife.STOPPING) throw new IllegalStateException("STATE_CONFLICT");
            Integer existing = jdbc.queryForObject("select count(*) from wf_attempt where attempt_id=? and current_turn_id is not null", Integer.class, attempt.id());
            if (!Integer.valueOf(0).equals(existing)) throw new IllegalStateException("STATE_CONFLICT");
            jdbc.update("insert into wf_turn(turn_id,attempt_id,run_id,purpose,ordinal) values (?,?,?,?,?)",
                turn.id(), turn.attemptId(), turn.runId(), turn.purpose().name(), turn.ordinal());
            changed(jdbc.update("update wf_attempt set current_turn_id=?,entity_revision=entity_revision+1 where attempt_id=? and entity_revision=?",
                turn.id(), attempt.id(), expectedAttemptRevision));
            projections.gap(workflowId,"ATTEMPT",attempt.id(),"ATTEMPT_SUPERSEDING_UNAVAILABLE",lease);
            projections.gap(workflowId,"TURN",turn.id(),"TURN_PROJECTION_UNAVAILABLE",lease);
        });
    }

    public Attempt transitionAttempt(UUID workflowId, UUID taskId, UUID attemptId, long expectedRevision,
                                     AttemptLife to, AttemptOutcome outcome) {
        return transactions.execute(s -> {
            projections.requireStateTransaction();
            withLifecycleForWorkflow(workflowId);
            var lease=writerLease();
            Workflow w = lockWorkflow(workflowId);
            boolean newWork = to == AttemptLife.ADMITTED || to == AttemptLife.ACTIVE;
            if (newWork) {
                if (w.life() != WorkflowLife.ACTIVE) throw new IllegalStateException("STATE_CONFLICT");
                requireActiveGrant(w.grantId());
            }
            Task task = lockTask(workflowId, taskId);
            if (!attemptId.equals(task.currentAttemptId())) throw new IllegalStateException("VERSION_CONFLICT");
            Attempt a = newWork ? lockAuthorizedAttempt(task, attemptId) : lockAttempt(taskId, attemptId);
            checkRevision(a.revision(), expectedRevision);
            states.attempt(a.life(), to, outcome);
            changed(jdbc.update("update wf_attempt set lifecycle=?,outcome=?,entity_revision=entity_revision+1 where attempt_id=? and entity_revision=?",
                to.name(), name(outcome), attemptId, expectedRevision));
            projections.gap(workflowId,"ATTEMPT",attemptId,"ATTEMPT_SUPERSEDING_UNAVAILABLE",lease);
            return findAttempt(attemptId).orElseThrow();
        });
    }

    private void lifecycleShared(UUID projectId) {
        jdbc.queryForList("select pg_advisory_xact_lock_shared(hashtextextended(?,0))", "conversation-lifecycle:" + projectId);
    }
    private void requireActiveGrant(UUID id) {
        List<String> states = jdbc.query("select state from wf_authorization_grant where grant_id=? for share",
            (rs, n) -> rs.getString(1), id);
        if (!first(states).filter("ACTIVE"::equals).isPresent()) throw new IllegalStateException("GRANT_INACTIVE");
    }
    private WorkflowAuthorization.Conditions withGrantState(WorkflowAuthorization.Conditions source, UUID id, boolean lock) {
        Objects.requireNonNull(source);
        List<String> states = jdbc.query("select state from wf_authorization_grant where grant_id=?" + (lock ? " for share" : ""),
            (rs, n) -> rs.getString(1), id);
        return new WorkflowAuthorization.Conditions(source.featureEnabled(), source.qualified(), source.hasCandidateAccess(),
            first(states).filter("ACTIVE"::equals).isPresent());
    }
    private void withLifecycleForWorkflow(UUID id) {
        UUID project = jdbc.queryForObject("select project_id from wf_workflow where workflow_id=?", UUID.class, id);
        lifecycleShared(Objects.requireNonNull(project));
    }
    private Workflow lockWorkflow(UUID id) {
        Workflow result=first(jdbc.query("select * from wf_workflow where workflow_id=? for update", (rs, n) -> workflow(rs), id))
            .orElseThrow(() -> new IllegalStateException("NOT_FOUND"));
        if(!writer.hostId().equals(result.hostId())) throw new IllegalStateException("FORMAT_SCOPE_MISMATCH");
        return result;
    }
    private Task lockTask(UUID workflowId, UUID id) {
        return first(jdbc.query("select * from wf_task where workflow_id=? and task_id=? for update", (rs, n) -> task(rs), workflowId, id))
            .orElseThrow(() -> new IllegalStateException("NOT_FOUND"));
    }
    private Attempt lockAttempt(UUID taskId, UUID id) {
        return first(jdbc.query("select * from wf_attempt where task_id=? and attempt_id=? for update", (rs, n) -> attempt(rs), taskId, id))
            .orElseThrow(() -> new IllegalStateException("NOT_FOUND"));
    }
    /** Nonlocking read only locates the immutable binding; lock binding before locking/rechecking attempt. */
    private Attempt lockAuthorizedAttempt(Task task, UUID attemptId) {
        Attempt initial = findAttempt(attemptId).orElseThrow(() -> new IllegalStateException("NOT_FOUND"));
        if (!initial.taskId().equals(task.id()) || !initial.workflowId().equals(task.workflowId()))
            throw new IllegalStateException("VERSION_CONFLICT");
        Binding binding = first(jdbc.query("select * from wf_binding where binding_id=? for share",
            (rs, n) -> binding(rs), initial.bindingId())).orElseThrow(() -> new IllegalStateException("STALE_BINDING"));
        Attempt locked = lockAttempt(task.id(), attemptId);
        if (!locked.bindingId().equals(initial.bindingId()) || locked.bindingGeneration() != initial.bindingGeneration()
            || !binding.workflowId().equals(task.workflowId()) || !binding.active()
            || binding.generation() != locked.bindingGeneration()) throw new IllegalStateException("STALE_BINDING");
        if (binding.role() != task.assignedRole()) throw new IllegalStateException("FORBIDDEN");
        return locked;
    }
    private static Workflow workflow(ResultSet r) throws SQLException {
        return new Workflow(uuid(r,"workflow_id"),uuid(r,"project_id"),uuid(r,"host_id"),uuid(r,"goal_id"),uuid(r,"grant_id"),
            uuid(r,"budget_scope_id"),uuid(r,"predecessor_id"),WorkflowLife.valueOf(r.getString("lifecycle")),
            parse(WorkflowOutcome.class,r.getString("outcome")),Phase.valueOf(r.getString("phase")),Recovery.valueOf(r.getString("recovery")),
            r.getBoolean("dispatch_paused"),r.getLong("entity_revision"));
    }
    private static Task task(ResultSet r) throws SQLException {
        return new Task(uuid(r,"task_id"),uuid(r,"workflow_id"),uuid(r,"defect_id"),Role.valueOf(r.getString("assigned_role")),TaskLife.valueOf(r.getString("lifecycle")),
            parse(TaskOutcome.class,r.getString("outcome")),r.getLong("entity_revision"),r.getLong("contract_revision"),uuid(r,"current_attempt_id"));
    }
    private static Attempt attempt(ResultSet r) throws SQLException {
        return new Attempt(uuid(r,"attempt_id"),uuid(r,"task_id"),uuid(r,"workflow_id"),uuid(r,"binding_id"),r.getLong("binding_generation"),
            AttemptLife.valueOf(r.getString("lifecycle")),parse(AttemptOutcome.class,r.getString("outcome")),r.getLong("entity_revision"),r.getBoolean("execution_closed"));
    }
    private static Binding binding(ResultSet r) throws SQLException {
        return new Binding(uuid(r,"binding_id"),uuid(r,"workflow_id"),uuid(r,"actor_id"),uuid(r,"profile_id"),
            Role.valueOf(r.getString("role")),r.getLong("generation"),r.getBoolean("active"));
    }
    private static UUID uuid(ResultSet r, String column) throws SQLException { return r.getObject(column,UUID.class); }
    private static <T extends Enum<T>> T parse(Class<T> type, String value) { return value == null ? null : Enum.valueOf(type,value); }
    private static String name(Enum<?> value) { return value == null ? null : value.name(); }
    private static <T> Optional<T> first(List<T> values) { return values.isEmpty() ? Optional.empty() : Optional.of(values.getFirst()); }
    private static void checkRevision(long actual, long expected) { if (actual != expected) throw new IllegalStateException("VERSION_CONFLICT"); }
    private static void changed(int rows) { if (rows != 1) throw new IllegalStateException("VERSION_CONFLICT"); }
}
