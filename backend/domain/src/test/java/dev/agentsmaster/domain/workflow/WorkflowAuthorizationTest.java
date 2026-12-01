package dev.agentsmaster.domain.workflow;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import static dev.agentsmaster.domain.workflow.WorkflowAuthorization.*;
import static dev.agentsmaster.domain.workflow.WorkflowModel.*;
import static org.junit.jupiter.api.Assertions.*;

class WorkflowAuthorizationTest {
    private final WorkflowAuthorization auth = new WorkflowAuthorization();
    private final UUID actor = UUID.randomUUID(), project = UUID.randomUUID(), workflow = UUID.randomUUID();
    private final Workflow w = new Workflow(workflow,project,UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),null,WorkflowLife.ACTIVE,null,Phase.EXECUTION,Recovery.NONE,false,4);
    private final Principal principal = new Principal(actor,project,false);
    private final Conditions yes = new Conditions(true,true,true,true);
    private Binding binding(Role role) { return new Binding(UUID.randomUUID(),workflow,actor,UUID.randomUUID(),role,2,true); }
    private Decision action(Binding b, Long gen, Conditions c, Action a) { return auth.allowed(w,principal,b,gen,c).get(a); }

    @Test void boundRolesCannotClaimEachOthersAuthority() {
        assertTrue(action(binding(Role.DEVELOPER),2L,yes,Action.REPORT_RESULT).enabled());
        assertFalse(action(binding(Role.QA),2L,yes,Action.REPORT_RESULT).enabled());
        assertTrue(action(binding(Role.QA),2L,yes,Action.REPORT_REVIEW).enabled());
        assertFalse(action(binding(Role.DEVELOPER),2L,yes,Action.REPORT_REVIEW).enabled());
    }
    @Test void foreignProjectActorOrWorkflowAreDenied() {
        Binding b = binding(Role.COORDINATOR);
        assertFalse(auth.allowed(w,new Principal(actor,UUID.randomUUID(),true),b,2L,yes).get(Action.POST_MESSAGE).enabled());
        assertFalse(auth.allowed(w,new Principal(UUID.randomUUID(),project,false),b,2L,yes).get(Action.POST_MESSAGE).enabled());
        Binding foreign = new Binding(b.id(),UUID.randomUUID(),actor,b.profileId(),b.role(),2,true);
        assertFalse(action(foreign,2L,yes,Action.POST_MESSAGE).enabled());
    }
    @Test void generationAndActiveBindingAreChecked() {
        Binding b = binding(Role.COORDINATOR);
        assertEquals("STALE_BINDING",action(b,null,yes,Action.POST_MESSAGE).reasonCode());
        assertEquals("STALE_BINDING",action(b,1L,yes,Action.POST_MESSAGE).reasonCode());
        assertEquals("STALE_BINDING",action(new Binding(b.id(),workflow,actor,b.profileId(),b.role(),2,false),2L,yes,Action.POST_MESSAGE).reasonCode());
    }
    @Test void disabledFeatureOrUnknownCapabilityCannotAuthorizeNewWork() {
        Binding b = binding(Role.COORDINATOR);
        assertFalse(action(b,2L,new Conditions(false,true,true,true),Action.POST_MESSAGE).enabled());
        assertEquals("CAPABILITY_UNVERIFIED",action(b,2L,new Conditions(true,false,true,true),Action.POST_MESSAGE).reasonCode());
        assertEquals("STATE_CONFLICT",action(b,2L,new Conditions(true,true,true,false),Action.POST_MESSAGE).reasonCode());
        Principal owner = new Principal(actor,project,true);
        var result = auth.allowed(w,owner,null,null,new Conditions(false,false,true,false));
        assertTrue(result.get(Action.CANCEL_WORKFLOW).enabled());
        assertTrue(result.get(Action.READ_CANDIDATE).enabled());
        assertFalse(result.get(Action.POST_MESSAGE).enabled());
    }
    @Test void readNeedsVisibilityAndEveryDisabledDecisionExplainsItself() {
        var result = auth.allowed(w,principal,binding(Role.DEVELOPER),2L,new Conditions(true,true,false,true));
        assertFalse(result.get(Action.READ_CANDIDATE).enabled());
        result.values().forEach(d -> { assertEquals(4,d.expectedEntityRevision()); assertEquals(d.enabled(), d.reasonCode() == null); });
    }
    @Test void lockedMutationMustRecheckRevisionAndAuthority() {
        Binding b = binding(Role.COORDINATOR);
        assertDoesNotThrow(() -> auth.require(w,principal,b,2L,yes,Action.POST_MESSAGE,4));
        assertThrows(IllegalStateException.class,() -> auth.require(w,principal,b,2L,yes,Action.POST_MESSAGE,3));
        assertThrows(IllegalStateException.class,() -> auth.require(w,principal,b,1L,yes,Action.POST_MESSAGE,4));
    }
}
