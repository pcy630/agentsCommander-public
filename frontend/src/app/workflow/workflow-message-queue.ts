import type {components} from '../../api/generated/contracts';
import type {WorkflowScope} from '../../api/workflow';
import type {HostSubmission} from './workflow-view-model';

type Delivery = components['schemas']['Delivery'];
type ScopedDelivery = Delivery & Partial<WorkflowScope>;
export type WorkflowMessageQueueRow = {
    queueItemId: string;
    messageId: string;
    status: string;
    detail: string | null;
};

const unknown = (queueItemId: string, messageId: string): WorkflowMessageQueueRow => ({
    queueItemId, messageId, status: '消息投递状态待核对', detail: null,
});

function sameScope(scope: WorkflowScope, delivery: ScopedDelivery) {
    return (['hostId', 'projectId', 'workflowId'] as const)
        .every(key => !Object.hasOwn(delivery, key) || delivery[key] === scope[key]);
}

function label(delivery: Delivery): WorkflowMessageQueueRow | null {
    const {queueItemId, messageId, queueState, dispatchPhase, fallbackReason, businessAcceptance} = delivery;
    if (dispatchPhase !== 'NOT_CLAIMED') {
        // Claimed runs keep the task handoff and independent run-stop evidence path.
        return queueState === 'QUEUED' ? unknown(queueItemId, messageId) : null;
    }
    if (delivery.targetTurnId !== null || delivery.dispatchId !== null || delivery.actualPath !== null
        || delivery.nativeEvidence !== null || delivery.acceptanceReceipt !== null || delivery.sendStartedAt !== null
        || businessAcceptance === 'ACCEPTED') return unknown(queueItemId, messageId);
    if (queueState === 'QUEUED' && businessAcceptance === 'PENDING' && fallbackReason !== 'WORKFLOW_CANCELLED') {
        return {queueItemId, messageId, status: '消息排队中',
            detail: fallbackReason === 'BUDGET_EXHAUSTED' ? 'Host 当前额度不足，等待派发。'
                : 'Host 未提供可识别的等待原因。'};
    }
    if (queueState === 'EXPIRED' && fallbackReason !== 'BUDGET_EXHAUSTED') {
        return {queueItemId, messageId, status: '未领取的消息已失效',
            detail: fallbackReason === 'WORKFLOW_CANCELLED' ? 'Host 已因工作流取消结算此消息。' : null};
    }
    if (queueState === 'WITHDRAWN' && businessAcceptance === 'PENDING'
        && fallbackReason !== 'BUDGET_EXHAUSTED' && fallbackReason !== 'WORKFLOW_CANCELLED') {
        return {queueItemId, messageId, status: '未领取的消息已撤回', detail: null};
    }
    return unknown(queueItemId, messageId);
}

export function workflowMessageQueue(scope: WorkflowScope, deliveries: ScopedDelivery[],
                                     submission?: HostSubmission): WorkflowMessageQueueRow[] {
    // The validated snapshot/event envelope supplies the workflow for slots without a turn.
    // A receipt can identify one slot but cannot prove its queue state.
    const scoped = deliveries.filter(delivery => sameScope(scope, delivery));
    const sent = submission?.state === 'PERSISTED' ? submission.receipt : null;
    const receipt = sent?.commandType === 'POST_MESSAGE' && sent.hostId === scope.hostId
        && sent.projectId === scope.projectId && sent.workflowId === scope.workflowId
        && sent.queueItemId && sent.messageId ? sent : null;
    const matchesReceipt = (delivery: Delivery) =>
        delivery.queueItemId === receipt?.queueItemId && delivery.messageId === receipt.messageId;
    const rows = scoped.flatMap(delivery => {
        const {queueItemId, messageId, logicalMessageId} = delivery;
        if (receipt && !matchesReceipt(delivery)
            && (queueItemId === receipt.queueItemId || messageId === receipt.messageId)) return [];
        const duplicate = scoped.some(other => other !== delivery
            && (other.messageId === messageId || other.logicalMessageId === logicalMessageId));
        const row = duplicate ? unknown(queueItemId, messageId) : label(delivery);
        return row ? [row] : [];
    });
    if (receipt?.queueItemId && receipt.messageId && !scoped.some(matchesReceipt)) {
        rows.unshift(unknown(receipt.queueItemId, receipt.messageId));
    }
    return rows;
}
