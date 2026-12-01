package dev.agentsmaster.persistence.workflow;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Transfers the single stopped work package under the lock held by the public command. */
public final class WorkflowQualityControl {
    private final JdbcTemplate jdbc;

    public WorkflowQualityControl(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private record WorkPackage(String state, UUID editor, UUID goal, UUID defect,
                               UUID requirements, UUID task, boolean stopped) {}

    UUID apply(UUID project, UUID workflow, UUID actor, UUID result, long revision, String type) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Quality control requires the command transaction");
        }
        List<WorkPackage> rows = jdbc.query("""
            select s.state, s.human_actor_id, t.goal_id, t.defect_id, c.requirement_set_id, t.task_id,
                   r.state = 'ENDED' and r.started_at is not null and r.stopped_at is not null
                   and a.lifecycle = 'ENDED' and a.execution_closed and t.current_attempt_id = a.attempt_id
                   and e.stop_consumed_at is not null
                   and not exists (select 1 from wf_claim_resource cr where cr.holder_run_id = r.run_id)
                   and not exists (select 1 from wf_managed_submit_intent other
                       left join wf_managed_terminal_effect done on done.run_id = other.run_id
                       where other.execution_context_id = i.execution_context_id and done.stop_consumed_at is null)
                   as stopped
            from wf_quality_state s
            join wf_managed_result m on m.result_id = s.result_id
            join wf_managed_submit_intent i on i.run_id = m.run_id and i.workflow_id = s.workflow_id
            join task_run r on r.run_id = i.run_id
            join wf_attempt a on a.attempt_id = i.attempt_id and a.task_id = i.task_id
            join wf_task t on t.task_id = a.task_id and t.workflow_id = s.workflow_id
            join wf_task_contract_snapshot c on c.task_id = t.task_id
            left join wf_managed_terminal_effect e on e.run_id = i.run_id
            where s.workflow_id = ? and s.result_id = ? and s.candidate_revision = ?
              and t.project_id = ? and t.assigned_role = 'DEVELOPER' and t.lifecycle = 'REVIEW_PENDING'
            for update of s
            """, (rs, n) -> new WorkPackage(rs.getString("state"), rs.getObject("human_actor_id", UUID.class),
                rs.getObject("goal_id", UUID.class), rs.getObject("defect_id", UUID.class),
                rs.getObject("requirement_set_id", UUID.class), rs.getObject("task_id", UUID.class),
                rs.getBoolean("stopped")), workflow, result, revision, project);
        if (rows.size() != 1) throw conflict("STATE_CONFLICT");
        WorkPackage work = rows.getFirst();
        if (!work.stopped()) throw conflict("STOP_UNCONFIRMED");
        switch (type) {
            case "REQUEST_REWORK" -> {
                if (!"REJECTED".equals(work.state())) throw conflict("STATE_CONFLICT");
                UUID defect = chargeRepair(project, work);
                if (jdbc.update("update wf_task set lifecycle='ENDED',outcome='SUPERSEDED',entity_revision=entity_revision+1 where task_id=? and lifecycle='REVIEW_PENDING'", work.task()) != 1)
                    throw conflict("STATE_CONFLICT");
                return defect;
            }
            case "TAKE_OVER" -> {
                if (!List.of("FROZEN", "ASSIGNED", "CLAIMED", "REJECTED").contains(work.state())) {
                    throw conflict("STATE_CONFLICT");
                }
                transfer(workflow, actor, "MANUAL");
            }
            case "RETURN_CONTROL" -> {
                if (!List.of("REWORK", "MANUAL").contains(work.state())) throw conflict("STATE_CONFLICT");
                if (!actor.equals(work.editor())) throw conflict("FORBIDDEN");
                // The caller publishes the checked replacement revision in this transaction.
            }
            default -> throw conflict("INVALID_REQUEST");
        }
        return null;
    }

    private void transfer(UUID workflow, UUID actor, String state) {
        jdbc.update("update wf_quality_state set state=?, human_actor_id=? where workflow_id=?", state, actor, workflow);
    }

    private UUID chargeRepair(UUID project, WorkPackage work) {
        UUID defect = work.defect();
        if (defect == null) {
            // A G1 task normally has no upstream defect ID. Its frozen requirement set belongs
            // to the goal and survives a successor run. Neither the result nor revision is the key.
            String fingerprint = "quality-repair:" + work.requirements();
            jdbc.update("""
                insert into wf_defect_lineage(defect_id,project_id,goal_id,fingerprint,root_work_package)
                values (?,?,?,?,?) on conflict(goal_id,fingerprint) do nothing
                """, UUID.randomUUID(), project, work.goal(), fingerprint, work.task().toString());
            defect = jdbc.queryForObject("""
                select defect_id from wf_defect_lineage where project_id=? and goal_id=? and fingerprint=?
                """, UUID.class, project, work.goal(), fingerprint);
        }
        int updated = jdbc.update("""
            update wf_defect_lineage set automatic_rework_used=automatic_rework_used+1, revision=revision+1
            where defect_id=? and project_id=? and goal_id=? and automatic_rework_used<2
            """, defect, project, work.goal());
        if (updated != 1) throw conflict("REWORK_LIMIT_REACHED");
        return defect;
    }

    private static WorkflowMailboxStore.Conflict conflict(String reason) {
        return new WorkflowMailboxStore.Conflict(reason, null, null);
    }
}
