package dev.agentsmaster.persistence.workflow;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

class WorkflowManagedRepairTest {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    @Test void preservesFrozenRequirementsAndEntireExistingInstructionAtItsSizeLimit() {
        UUID workflow=UUID.randomUUID(),profile=UUID.randomUUID(),workspace=UUID.randomUUID();
        var requirements=JSON.createArrayNode();
        requirements.addObject().put("key","result").put("text","Validate the corrected output");
        var target=new WorkflowManagedRepair.Target(workflow,profile,workspace,7,"digest","Repair",requirements,
            "x".repeat(4096),JSON.createObjectNode(),"manifest");
        var preparation=WorkflowManagedRepair.preparation(target);
        assertEquals(profile,preparation.profileId());assertEquals(workspace,preparation.workspaceId());
        assertEquals(7,preparation.expectedEntityRevision());
        assertEquals("Validate the corrected output",preparation.acceptanceRequirements().getFirst().text());
        var task=new SingleDeveloperTemplateService.Prepared(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),9,20);
        var post=WorkflowManagedRepair.assignment(target,task);
        assertEquals(task.taskId(),post.taskId());assertEquals(task.attemptId(),post.attemptId());
        assertEquals(9,post.expectedEntityRevision());assertEquals("NEXT_SAFE_BOUNDARY",post.requestedMode());
        assertEquals(target.instruction(),post.text());
    }
}
