package dev.agentsmaster.domain.workflow;

import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import static dev.agentsmaster.domain.workflow.WorkflowModel.*;

/** Host-side decision; principal and binding must come from authentication and durable state, not a client DTO. */
public final class WorkflowAuthorization {
    public enum Action { POST_MESSAGE, PAUSE_DISPATCH, RESUME_DISPATCH, CANCEL_WORKFLOW,
        ANSWER_QUESTION, READ_CANDIDATE, ANSWER_NATIVE_DECISION, ACCEPT_TASK, REPORT_RESULT, REPORT_REVIEW }
    public record Principal(UUID actorId, UUID projectId, boolean projectOwner) {
        public Principal { Objects.requireNonNull(actorId); Objects.requireNonNull(projectId); }
    }
    public record Conditions(boolean featureEnabled, boolean qualified, boolean hasCandidateAccess, boolean grantActive) { }
    public record Decision(boolean enabled, String reasonCode, long expectedEntityRevision) {
        public Decision {
            if (enabled == (reasonCode != null)) throw new IllegalArgumentException("reason required exactly for disabled action");
        }
    }

    public Map<Action, Decision> allowed(Workflow workflow, Principal principal, Binding binding,
                                          Long presentedGeneration, Conditions conditions) {
        Objects.requireNonNull(workflow); Objects.requireNonNull(principal); Objects.requireNonNull(conditions);
        Map<Action, Decision> result = new EnumMap<>(Action.class);
        for (Action action : Action.values()) {
            String reason = denial(workflow, principal, binding, presentedGeneration, conditions, action);
            result.put(action, new Decision(reason == null, reason, workflow.revision()));
        }
        return Map.copyOf(result);
    }

    /** Re-evaluate under the caller's transaction immediately before its CAS write. */
    public void require(Workflow workflow, Principal principal, Binding binding, Long presentedGeneration,
                        Conditions conditions, Action action, long expectedRevision) {
        if (expectedRevision != workflow.revision()) throw new IllegalStateException("VERSION_CONFLICT");
        String reason = denial(workflow, principal, binding, presentedGeneration, conditions, action);
        if (reason != null) throw new IllegalStateException(reason);
    }

    private String denial(Workflow w, Principal p, Binding b, Long generation, Conditions c, Action action) {
        if (!w.projectId().equals(p.projectId())) return "FORBIDDEN";
        boolean owner = p.projectOwner();
        if (!owner) {
            if (b == null || !w.id().equals(b.workflowId()) || !p.actorId().equals(b.actorId())) return "FORBIDDEN";
            if (!b.active() || generation == null || generation != b.generation()) return "STALE_BINDING";
        }
        boolean roleAllowed = owner ? switch (action) {
            case PAUSE_DISPATCH, RESUME_DISPATCH, CANCEL_WORKFLOW, POST_MESSAGE, ANSWER_QUESTION,
                 READ_CANDIDATE, ANSWER_NATIVE_DECISION -> true;
            default -> false;
        } : switch (action) {
            case READ_CANDIDATE -> true;
            case POST_MESSAGE, ANSWER_QUESTION -> b.role() == Role.COORDINATOR;
            case ACCEPT_TASK, REPORT_RESULT -> b.role() == Role.DEVELOPER;
            case REPORT_REVIEW -> b.role() == Role.QA;
            default -> false;
        };
        if (!roleAllowed) return "FORBIDDEN";
        if (action == Action.READ_CANDIDATE) return c.hasCandidateAccess() ? null : "FORBIDDEN";
        if (w.life() == WorkflowLife.ENDED) return "STATE_CONFLICT";
        if (action == Action.CANCEL_WORKFLOW) return w.life() == WorkflowLife.CANCELLING ? "STATE_CONFLICT" : null;
        if (action == Action.ANSWER_NATIVE_DECISION || action == Action.ANSWER_QUESTION) return null;
        if ((action == Action.POST_MESSAGE || action == Action.RESUME_DISPATCH || action == Action.ACCEPT_TASK)
            && !c.grantActive()) return "STATE_CONFLICT";
        if (w.life() != WorkflowLife.ACTIVE) return "STATE_CONFLICT";
        if (action == Action.PAUSE_DISPATCH) return w.dispatchPaused() ? "STATE_CONFLICT" : null;
        if (action == Action.RESUME_DISPATCH && !w.dispatchPaused()) return "STATE_CONFLICT";
        if ((action == Action.RESUME_DISPATCH || action == Action.POST_MESSAGE) && !c.featureEnabled()) return "STATE_CONFLICT";
        if ((action == Action.RESUME_DISPATCH || action == Action.POST_MESSAGE) && !c.qualified()) return "CAPABILITY_UNVERIFIED";
        if ((action == Action.RESUME_DISPATCH || action == Action.POST_MESSAGE) && w.recovery() != Recovery.NONE) return "STATE_CONFLICT";
        return null;
    }
}
