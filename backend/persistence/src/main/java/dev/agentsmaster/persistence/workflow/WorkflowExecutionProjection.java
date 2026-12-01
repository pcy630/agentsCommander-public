package dev.agentsmaster.persistence.workflow;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
/** Same checked relational values feed narrow writes and current typed snapshot freshness. */
public final class WorkflowExecutionProjection {
 private final JdbcTemplate jdbc;private final WorkflowProjectionJournal journal;
 public WorkflowExecutionProjection(JdbcTemplate jdbc){this.jdbc=jdbc;this.journal=new WorkflowProjectionJournal(jdbc);}
 public void profile(UUID workflow,UUID profile,WorkflowFormatGateRepository.WriterLease lease){journal.profile(workflow,profile,lease);}
 private void publish(UUID workflow,String kind,UUID entity,WorkflowFormatGateRepository.WriterLease lease){
  String value=jdbc.queryForObject("select wf_preparation_projection_value(?,?,?)::text",String.class,workflow,kind,entity);
  if(value==null)throw new IllegalStateException("ACTUAL_PROJECTION_SOURCE_MISSING");
  journal.event(workflow,kind,(ObjectNode)JsonMapper.builder().build().readTree(value),lease);
 }
 public void workflow(UUID workflow,WorkflowFormatGateRepository.WriterLease lease){publish(workflow,"WORKFLOW",workflow,lease);}
 public void task(UUID workflow,UUID task,WorkflowFormatGateRepository.WriterLease lease){publish(workflow,"TASK",task,lease);}
 public void attempt(UUID workflow,UUID attempt,WorkflowFormatGateRepository.WriterLease lease){publish(workflow,"ATTEMPT",attempt,lease);}
 public void binding(UUID workflow,UUID binding,WorkflowFormatGateRepository.WriterLease lease){publish(workflow,"BINDING",binding,lease);}
 public void workspace(UUID workflow,UUID workspace,WorkflowFormatGateRepository.WriterLease lease){publish(workflow,"WORKSPACE",workspace,lease);}
 public void turn(UUID workflow,UUID turn,WorkflowFormatGateRepository.WriterLease lease){publish(workflow,"TURN",turn,lease);}
 public void delivery(UUID workflow,UUID run,WorkflowFormatGateRepository.WriterLease lease){publish(workflow,"DELIVERY",run,lease);}
}
