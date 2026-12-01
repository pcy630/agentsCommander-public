package dev.agentsmaster.persistence.workflow;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

class WorkflowManagedRepairBudgetIT {
    @Test void cumulativeRuntimeAndResultBytesReduceTheNextAllowance() {
        UUID parent=UUID.randomUUID(),child=UUID.randomUUID(),scope=UUID.randomUUID(),run=UUID.randomUUID();
        try(var source=new SingleConnectionDataSource(System.getenv("AGENTSMASTER_TEST_JDBC_URL"),
                System.getenv("AGENTSMASTER_TEST_JDBC_USER"),System.getenv("AGENTSMASTER_TEST_JDBC_PASSWORD"),true)){
            var jdbc=new JdbcTemplate(source);
            jdbc.execute("create temporary table wf_budget_scope(budget_scope_id uuid,max_wall_seconds bigint,max_artifact_bytes bigint)");
            jdbc.execute("create temporary table wf_workflow(workflow_id uuid,budget_scope_id uuid)");
            jdbc.execute("create temporary table wf_managed_submit_intent(workflow_id uuid,run_id uuid)");
            jdbc.execute("create temporary table task_run(run_id uuid,state text,started_at timestamptz,stopped_at timestamptz)");
            jdbc.execute("create temporary table wf_managed_result(run_id uuid,artifact_manifest jsonb)");
            jdbc.update("insert into wf_budget_scope values (?,10,50)",scope);
            jdbc.update("insert into wf_workflow values (?,?),(?,?)",parent,scope,child,scope);
            jdbc.update("insert into wf_managed_submit_intent values (?,?)",parent,run);
            jdbc.update("insert into task_run values (?,'ENDED',now()-interval '2.501 seconds',now())",run);
            jdbc.update("insert into wf_managed_result values (?,cast(? as jsonb))",run,"[{\"size\":13},{\"size\":7}]");
            var facts=JsonMapper.builder().build().createObjectNode();
            WorkflowManagedRepair.budget(jdbc,child,facts);
            assertEquals(7499,facts.path("remainingWallMillis").asLong());
            assertEquals(30,facts.path("remainingArtifactBytes").asLong());
            jdbc.update("update wf_budget_scope set max_artifact_bytes=20");
            assertEquals("BUDGET_EXHAUSTED",assertThrows(WorkflowMailboxStore.Conflict.class,
                    ()->WorkflowManagedRepair.budget(jdbc,child,facts)).reason());
            jdbc.update("update wf_budget_scope set max_artifact_bytes=100,max_wall_seconds=2");
            assertEquals("BUDGET_EXHAUSTED",assertThrows(WorkflowMailboxStore.Conflict.class,
                    ()->WorkflowManagedRepair.budget(jdbc,child,facts)).reason());
            jdbc.update("update task_run set stopped_at=null");
            assertEquals("STOP_UNCONFIRMED",assertThrows(WorkflowMailboxStore.Conflict.class,
                    ()->WorkflowManagedRepair.budget(jdbc,child,facts)).reason());
        }
    }
}
