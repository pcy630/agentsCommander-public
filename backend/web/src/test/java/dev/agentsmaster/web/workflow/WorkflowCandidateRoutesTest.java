package dev.agentsmaster.web.workflow;

import dev.agentsmaster.persistence.workflow.WorkflowCandidateStore;
import dev.agentsmaster.persistence.workflow.WorkflowQualityCommands;
import dev.agentsmaster.web.TrustedActor;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class WorkflowCandidateRoutesTest {
    @Test
    void publicReadsBindEveryPathVariableToTheSameCandidate() throws Exception {
        var project = UUID.randomUUID();
        var workflow = UUID.randomUUID();
        var result = UUID.randomUUID();
        var scope = new WorkflowCandidateStore.Scope(project, workflow, result, 3);
        var store = mock(WorkflowCandidateStore.class);
        var quality = mock(WorkflowQualityCommands.class);
        var json = JsonMapper.builder().build();
        when(store.manifest(scope)).thenReturn(json.createObjectNode().put("read", "manifest"));
        when(store.diff(scope)).thenReturn(json.createObjectNode().put("read", "diff"));
        when(quality.qaPackage(scope, null)).thenReturn(json.createObjectNode().put("read", "qa"));
        byte[] archive = {0x50, 0x4b, 0x03, 0x04};
        when(store.archive(scope)).thenReturn(archive);

        var mvc = MockMvcBuilders.standaloneSetup(new WorkflowCandidateController(store, quality))
            .defaultRequest(get("/").requestAttr(TrustedActor.ACTOR_ATTRIBUTE, UUID.randomUUID())
                .requestAttr(TrustedActor.ADMIN_ATTRIBUTE, true)).build();
        String base = "/api/projects/" + project + "/workflows/" + workflow
            + "/candidates/" + result + "/revisions/3/";
        for (String read : java.util.List.of("manifest", "diff", "qa")) {
            mvc.perform(get(base + read)).andExpect(status().isOk())
                .andExpect(content().json("{\"read\":\"" + read + "\"}"));
        }
        mvc.perform(get(base + "download")).andExpect(status().isOk()).andExpect(content().bytes(archive));
    }
}
