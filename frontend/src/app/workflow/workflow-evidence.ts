import {readWorkflowEventsPage, type WorkflowScope} from '../../api/workflow';
import {projectionEntities, type WorkflowEvent, type WorkflowProjectionState} from './workflow-projection.mjs';
import {currentWorkspace, type WorkflowViewInput} from './workflow-view-model';

export function boundWorkspace(state: WorkflowProjectionState, conversationId: string) {
    const entities = projectionEntities(state);
    const [workflow = null] = entities.flatMap(entity => entity.kind === 'WORKFLOW'
        && entity.value.workflowId === state.scope.workflowId && entity.value.hostId === state.scope.hostId
        && entity.value.projectId === state.scope.projectId ? [entity.value] : []);
    const bindings = entities.flatMap(entity => entity.kind === 'BINDING' && entity.value.conversationId === conversationId
        ? [entity.value] : []);
    if (bindings.length !== 1) return null;
    const binding = bindings[0];
    const attempts = entities.flatMap(entity => entity.kind === 'ATTEMPT' && entity.value.bindingId === binding.bindingId
        && entity.value.bindingGeneration === binding.generation ? [entity.value] : []);
    if (attempts.length !== 1) return null;
    const attempt = attempts[0];
    const [task] = entities.flatMap(entity => entity.kind === 'TASK' && entity.value.taskId === attempt.taskId
        && entity.value.currentAttemptId === attempt.attemptId ? [entity.value] : []);
    const [workspace] = entities.flatMap(entity => entity.kind === 'WORKSPACE' && entity.value.workspaceId === binding.workspaceId
        ? [entity.value] : []);
    return currentWorkspace({workflow, binding, attempt, task, workspace});
}

/** Historical evidence is read separately from the live projection; it never moves its cursor. */
export async function readWorkflowEvidence(scope: WorkflowScope, signal: AbortSignal): Promise<WorkflowEvent[]> {
    let after = 0n;
    let cursor: string | null = null;
    const result: WorkflowEvent[] = [];
    const ids = new Set<string>();
    for (let pageIndex = 0; pageIndex < 100; pageIndex += 1) {
        const page = await readWorkflowEventsPage(scope, cursor ? {cursor} : {afterSeq: '0'}, {signal});
        if (page.hostId !== scope.hostId || page.workflowId !== scope.workflowId || page.afterSeq !== String(after)) return [];
        for (const event of page.events) {
            if (event.hostId !== scope.hostId || event.workflowId !== scope.workflowId
                || event.schemaVersion !== 1 || event.type !== 'ENTITY_UPSERTED' || !event.entity
                || event.workflowSeq !== String(after + 1n) || ids.has(event.eventId)) return [];
            after += 1n;
            ids.add(event.eventId);
            result.push(event);
        }
        if (page.complete) return result;
        if (!page.nextCursor || page.nextCursor === cursor || !page.events.length) return [];
        cursor = page.nextCursor;
    }
    return [];
}

/** Managed admission durably publishes a turn and the conversation binding before a run can start. */
export function observedNoMessageCancellation(input: WorkflowViewInput, events: WorkflowEvent[], watermark: string): boolean {
    const {workflow, task, attempt, binding} = input;
    const first = events[0]?.entity;
    if (!workflow || !task || !attempt || !binding || events.at(-1)?.workflowSeq !== watermark
        || first?.kind !== 'WORKFLOW' || first.value.lifecycle !== 'DRAFT' || first.value.entityRevision !== '0') return false;

    let workflowRevision: string | null = null;
    let taskRevision: string | null = null;
    let attemptRevision: string | null = null;
    let unbound = false;
    let prepared = false;
    let cancelling = false;
    for (const {entity} of events) {
        switch (entity.kind) {
            case 'WORKFLOW': {
                const value = entity.value;
                if (value.workflowId !== workflow.workflowId || value.hostId !== workflow.hostId
                    || value.projectId !== workflow.projectId || value.activeCount !== 0 || value.recoveryState !== 'NONE'
                    || (value.lifecycle === 'ENDED' && value.outcome !== 'CANCELLED')) return false;
                cancelling ||= value.lifecycle === 'CANCELLING';
                workflowRevision = value.lifecycle === 'ENDED' ? value.entityRevision : null;
                break;
            }
            case 'TASK': {
                const value = entity.value;
                if (value.workflowId !== workflow.workflowId || value.taskId !== task.taskId
                    || value.currentAttemptId !== attempt.attemptId
                    || !(value.lifecycle === 'READY' || (value.lifecycle === 'ENDED' && value.outcome === 'CANCELLED'))) return false;
                taskRevision = value.lifecycle === 'ENDED' ? value.entityRevision : null;
                break;
            }
            case 'ATTEMPT': {
                const value = entity.value;
                if (value.taskId !== task.taskId || value.attemptId !== attempt.attemptId
                    || value.bindingId !== binding.bindingId || value.bindingGeneration !== binding.generation
                    || value.currentTurnId !== null || value.acceptanceReceipt !== null || value.resultId !== null
                    || !(value.lifecycle === 'CREATED' || (value.lifecycle === 'ENDED' && value.outcome === 'CANCELLED'))) return false;
                prepared ||= value.lifecycle === 'CREATED';
                attemptRevision = value.lifecycle === 'ENDED' ? value.entityRevision : null;
                break;
            }
            case 'BINDING': {
                const value = entity.value;
                if (value.bindingId !== binding.bindingId || value.generation !== binding.generation
                    || value.executionContextId !== binding.executionContextId || value.conversationId !== null) return false;
                unbound = true;
                break;
            }
            case 'WORKSPACE': {
                const value = entity.value;
                if (value.workspaceId !== binding.workspaceId || value.attemptId !== attempt.attemptId
                    || value.hostId !== workflow.hostId || value.executionContextId !== binding.executionContextId
                    || value.bindingGeneration !== binding.generation
                    || (value.state !== 'READY' && value.state !== 'RELEASED')) return false;
                break;
            }
            case 'PROFILE':
            case 'BUDGET':
                break;
            default:
                return false;
        }
    }
    return unbound && prepared && cancelling && workflowRevision === workflow.entityRevision
        && taskRevision === task.entityRevision && attemptRevision === attempt.entityRevision;
}

function knownTime(value: string | null | undefined) {
    return typeof value === 'string' && Number.isFinite(Date.parse(value)) ? value : null;
}

export function observedNativeAck(input: WorkflowViewInput, events: WorkflowEvent[]) {
    const delivery = input.delivery;
    if (delivery?.nativeEvidence !== 'NATIVE_ACK' || !delivery.dispatchId || !delivery.targetTurnId
        || delivery.targetTurnId !== input.turn?.turnId) return null;
    const first = events.find(event => {
        if (event.entity.kind !== 'DELIVERY') return false;
        const value = event.entity.value;
        return value.nativeEvidence === 'NATIVE_ACK' && value.queueItemId === delivery.queueItemId
            && value.dispatchId === delivery.dispatchId && value.messageId === delivery.messageId
            && value.messageRevision === delivery.messageRevision && value.targetTurnId === delivery.targetTurnId;
    });
    return knownTime(first?.occurredAt);
}

export function observedCancellation(input: WorkflowViewInput, events: WorkflowEvent[]) {
    if (input.workflow?.lifecycle !== 'ENDED' || input.workflow.outcome !== 'CANCELLED') return null;
    const first = events.find(event => event.entity.kind === 'WORKFLOW'
        && event.entity.value.workflowId === input.workflow?.workflowId
        && event.entity.value.projectId === input.workflow.projectId
        && event.entity.value.hostId === input.workflow.hostId
        && (event.entity.value.lifecycle === 'CANCELLING'
            || (event.entity.value.lifecycle === 'ENDED' && event.entity.value.outcome === 'CANCELLED')));
    return knownTime(first?.occurredAt);
}
