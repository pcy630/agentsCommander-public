package dev.agentsmaster.persistence.workflow;

import dev.agentsmaster.persistence.workflow.authority.AuthenticatedServerSessionRef;
import dev.agentsmaster.persistence.workflow.authority.HostSessionAuthority;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/** Project presentation metadata. Trash preserves the workflow and its entire command history. */
public final class WorkflowProjectRepository {
    public record Item(UUID workflowId, String title, String lifecycle, boolean pinned, Instant createdAt,
                       Instant deletedAt) { }

    private static final String ITEM = "workflow_id,title,lifecycle,pinned,created_at,deleted_at";
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final HostSessionAuthority authority;
    private final WorkflowFormatGateRepository gates;
    private final WorkflowWriterContext writer;

    public WorkflowProjectRepository(JdbcTemplate jdbc, TransactionTemplate transactions, HostSessionAuthority authority,
                                     WorkflowFormatGateRepository gates, WorkflowWriterContext writer) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.authority = authority;
        this.gates = gates;
        this.writer = writer;
    }

    public List<Item> list(UUID project, boolean trash) {
        if (!Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from project where project_id=?)",
            Boolean.class, project))) throw new WorkflowReadRepository.NotFound();
        String order = trash ? "deleted_at is not null order by deleted_at desc,workflow_id"
            : "deleted_at is null order by pinned desc,created_at desc,workflow_id";
        return jdbc.query("select " + ITEM + " from wf_workflow where host_id=? and project_id=? and " + order,
            WorkflowProjectRepository::item, writer.hostId(), project);
    }

    public Item pin(UUID project, UUID workflow, boolean pinned, AuthenticatedServerSessionRef session) {
        return transactions.execute(status -> {
            Item current = lock(project, workflow, session);
            if (current.deletedAt() != null) throw new WorkflowReadRepository.NotFound();
            if (current.pinned() == pinned) return current;
            return jdbc.queryForObject("update wf_workflow set pinned=? where workflow_id=? returning " + ITEM,
                WorkflowProjectRepository::item, pinned, workflow);
        });
    }

    public void delete(UUID project, UUID workflow, AuthenticatedServerSessionRef session) {
        transactions.executeWithoutResult(status -> {
            Item current = lock(project, workflow, session);
            if (current.deletedAt() != null) return;
            if (hasUnfinishedWork(workflow)) throw new WorkflowMailboxStore.Conflict("WORKFLOW_BUSY", null, null);
            jdbc.update("update wf_workflow set deleted_at=clock_timestamp() where workflow_id=?", workflow);
        });
    }

    public Item restore(UUID project, UUID workflow, AuthenticatedServerSessionRef session) {
        return transactions.execute(status -> {
            Item current = lock(project, workflow, session);
            if (current.deletedAt() == null) return current;
            return jdbc.queryForObject("update wf_workflow set deleted_at=null where workflow_id=? returning " + ITEM,
                WorkflowProjectRepository::item, workflow);
        });
    }

    private Item lock(UUID project, UUID workflow, AuthenticatedServerSessionRef session) {
        WorkflowPreparationScope.begin(jdbc, project, authority, session, gates, writer);
        // Command writers and managed dispatch lock this same row before admitting any new work.
        return jdbc.query("select " + ITEM + " from wf_workflow where host_id=? and project_id=? and workflow_id=? for update",
            WorkflowProjectRepository::item, writer.hostId(), project, workflow).stream().findFirst()
            .orElseThrow(WorkflowReadRepository.NotFound::new);
    }

    private boolean hasUnfinishedWork(UUID workflow) {
        // Match terminal/stop evidence used by workflow closeout. An initialization outbox record
        // is part of CREATE's immutable projection source and does not represent dispatch work.
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists (
                select 1 from wf_workflow w where w.workflow_id=?
                and (w.lifecycle in ('ACTIVE','CANCELLING') or w.recovery<>'NONE'
                  or exists(select 1 from wf_task t where t.workflow_id=w.workflow_id and t.lifecycle<>'ENDED')
                  or exists(select 1 from wf_attempt a where a.workflow_id=w.workflow_id and not a.execution_closed)
                  or exists(select 1 from wf_queue_slot q where q.workflow_id=w.workflow_id and q.queue_state in ('QUEUED','CLAIMED'))
                  or exists(select 1 from wf_control_outbox o where o.workflow_id=w.workflow_id and o.state='PENDING')
                  or exists(select 1 from wf_outbox o where o.workflow_id=w.workflow_id and o.state='PENDING' and o.effect_kind='ELIGIBILITY')
                  or exists(select 1 from wf_claim_reservation c where c.workflow_id=w.workflow_id and c.state in ('PENDING','RESERVED'))
                  or exists(select 1 from wf_attempt a join wf_turn t using(attempt_id)
                            join wf_claim_resource c on c.holder_run_id=t.run_id where a.workflow_id=w.workflow_id)
                  or exists(select 1 from wf_profile_qualification_probe p where p.workflow_id=w.workflow_id
                            and (p.phase<>'COMPLETE' or (p.stop_status='UNKNOWN'
                              and not exists(select 1 from wf_profile_qualification_stop s where s.probe_id=p.probe_id))))
                  or exists(
                      select 1 from wf_attempt a join wf_turn t using(attempt_id)
                      left join task_run r using(run_id)
                      left join wf_managed_abandoned_intent abandoned using(run_id)
                      where a.workflow_id=w.workflow_id and
                          ((r.run_id is null and abandoned.run_id is null) or r.state<>'ENDED'
                           or (r.started_at is not null and r.stopped_at is null))
                  )
                  or exists(
                      select 1 from wf_managed_submit_intent i join task_run r using(run_id)
                      where i.workflow_id=w.workflow_id and not exists(
                          select 1 from wf_managed_execution_closeout c join wf_managed_terminal_effect e using(run_id)
                          where c.run_id=i.run_id and e.stop_consumed_at is not null
                      )
                  ))
            )
            """, Boolean.class, workflow));
    }

    private static Item item(ResultSet rs, int row) throws SQLException {
        var deleted = rs.getTimestamp("deleted_at");
        return new Item(rs.getObject("workflow_id", UUID.class), rs.getString("title"), rs.getString("lifecycle"),
            rs.getBoolean("pinned"), rs.getTimestamp("created_at").toInstant(), deleted == null ? null : deleted.toInstant());
    }
}
