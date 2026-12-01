import type {components} from '../src/api/generated/contracts';
import type {WorkflowViewInput} from '../src/app/workflow/workflow-view-model';
import {
    WORKFLOW_IDS,
    budgets,
    candidates,
    deliveries,
    receipt,
    reviews,
    workflow as workflowBase,
} from './workflow.fixture.ts';

/**
 * Test-only FE-11 display fixtures. Every entity and page shown to the component is typed by the frozen
 * candidate.4 contract; a schema test validates both the individual values and the assembled page. This
 * file is not imported by App or any product API. Unknown vocabulary below is deliberately kept in the
 * separate `unknownEntities` field rather than being cast into a known entity.
 */
type S = components['schemas'];

const id = (tail: number): string => `00000000-0000-4000-8000-${String(tail).padStart(12, '0')}`;
const digest = (letter: string): string => `sha256:${letter.repeat(64)}`;

const ids = Object.freeze({
    taskId: WORKFLOW_IDS.taskId,
    attemptId: WORKFLOW_IDS.attemptId,
    turnId: id(16),
    bindingId: id(17),
    workspaceId: id(18),
    runId: id(20),
});

export const taskBase: S['Task'] = {
    taskId: ids.taskId,
    workflowId: WORKFLOW_IDS.workflowId,
    lifecycle: 'ACTIVE',
    outcome: null,
    entityRevision: '1',
    contractRevision: '1',
    currentAttemptId: ids.attemptId,
    displayStatus: 'ACTIVE',
    blockers: [],
    allowedActions: [],
};

export const attemptBase: S['Attempt'] = {
    attemptId: ids.attemptId,
    taskId: ids.taskId,
    lifecycle: 'ACTIVE',
    outcome: null,
    entityRevision: '1',
    bindingId: ids.bindingId,
    bindingGeneration: '2',
    currentTurnId: ids.turnId,
    superseding: false,
    resultId: null,
    acceptanceReceipt: null,
};

export const executeTurn: S['Turn'] = {
    turnId: ids.turnId,
    attemptId: ids.attemptId,
    runId: ids.runId,
    turnPurpose: 'EXECUTE',
    entityRevision: '1',
};

export const receiveTurn: S['Turn'] = {
    ...executeTurn,
    runId: null,
    turnPurpose: 'RECEIVE',
};

export const bindingBase: S['Binding'] = {
    bindingId: ids.bindingId,
    generation: '2',
    role: 'DEVELOPER',
    profileSnapshotId: id(31),
    conversationId: null,
    workspaceId: ids.workspaceId,
    executionContextId: WORKFLOW_IDS.executionContextId,
};

export const workspaceBase: S['Workspace'] = {
    workspaceId: ids.workspaceId,
    hostId: WORKFLOW_IDS.hostId,
    attemptId: ids.attemptId,
    executionContextId: WORKFLOW_IDS.executionContextId,
    bindingGeneration: '2',
    pathIdentityDigest: digest('c'),
    repository: 'agents-master',
    canonicalPath: '/workspace/agents-master',
    actualCwd: '/workspace/agents-master/long-segment-'.repeat(7) + 'worktree',
    baseRevision: 'a1b2c3d4',
    inputDigest: digest('a'),
    state: 'OCCUPIED',
    entityRevision: '1',
};

const profileSnapshotBase: S['ProfileSnapshot'] = {
    profileSnapshotId: id(30),
    harness: 'fixture-harness',
    harnessVersion: '1',
    model: 'fixture-model',
    acceptanceMode: 'BOUNDARY_MANIFEST',
    facts: [],
    capabilityEvidenceRefs: [],
};

const restrictedProfile: S['ProfileSnapshot'] = {
    ...profileSnapshotBase,
    acceptanceMode: 'RESTRICTED_TWO_TURN',
    capabilityEvidenceRefs: ['evidence:restricted-mode'],
};

const currentReview: S['Review'] = {
    ...reviews.current,
    environmentDigest: candidates.current.environmentDigest,
};

const acceptedReview: S['Review'] = {
    ...currentReview,
    checks: [{...reviews.historical.checks[0]}],
    status: 'ACCEPTED',
    acceptanceDisposition: 'PASSED',
    executionCloseout: 'CONFIRMED',
    candidateIntegrity: 'VERIFIED',
    reviewerIdentity: 'VERIFIED',
};

function boundaryPendingDelivery(): S['Delivery'] {
    return {
        ...deliveries.boundary,
        dispatchPhase: 'SEND_STARTED',
        sendStartedAt: '2026-11-07T00:01:00Z',
        nativeEvidence: null,
        businessAcceptance: 'PENDING',
        acceptanceReceipt: null,
    } as S['Delivery'];
}

function toolAckDelivery(): S['Delivery'] {
    return {
        ...deliveries.toolAck,
        nativeEvidence: 'NATIVE_ACK',
    } as S['Delivery'];
}

function workflow(status: Partial<S['Workflow']> = {}): S['Workflow'] {
    return {...workflowBase, ...status} as S['Workflow'];
}

const baseInput: WorkflowViewInput = {
    workflow: workflow(),
    task: taskBase,
    attempt: attemptBase,
    turn: executeTurn,
    binding: bindingBase,
    workspace: workspaceBase,
    delivery: boundaryPendingDelivery(),
    submission: {state: 'PERSISTED' as const, receipt},
    candidate: null,
    historicalCandidate: null,
    review: null,
    historicalReview: null,
    budget: budgets.unknown,
    connection: {state: 'UNKNOWN' as const},
    lastKnownAt: '2026-11-07T00:15:00Z',
};

const qaInput: WorkflowViewInput = {
    ...baseInput,
    workflow: workflow({phase: 'VALIDATION', activeCount: 0}),
    task: {...taskBase, lifecycle: 'REVIEW_PENDING' as const,
        displayStatus: 'REVIEW_PENDING'},
    attempt: {...attemptBase, lifecycle: 'ENDED' as const, outcome: 'COMPLETED' as const,
        resultId: WORKFLOW_IDS.resultId},
    turn: null,
    delivery: deliveries.boundary,
    candidate: candidates.current,
    historicalCandidate: candidates.previous,
    review: currentReview,
    historicalReview: reviews.historical,
    unknownEntities: [{
        kind: 'FUTURE_ENTITY',
        schemaVersion: 2,
        value: {schemaVersion: 2, kind: 'FUTURE_ENTITY', note: 'raw future shape'},
    }],
};

const waitingInput: WorkflowViewInput = {
    ...baseInput,
    workflow: workflow({phase: 'PLANNING', activeCount: 0}),
    task: {...taskBase, lifecycle: 'READY' as const, currentAttemptId: null, displayStatus: 'READY'},
    attempt: null,
    turn: null,
    delivery: deliveries.claimed,
    submission: {state: 'PERSISTED' as const, receipt},
    candidate: null,
    review: null,
    historicalReview: null,
};

const pendingInput: WorkflowViewInput = {
    ...waitingInput,
    submission: {state: 'PENDING' as const, commandId: id(1)},
};

const executionInput: WorkflowViewInput = {
    ...baseInput,
    workflow: workflow({phase: 'EXECUTION', activeCount: 1}),
    delivery: boundaryPendingDelivery(),
};

const toolAckInput: WorkflowViewInput = {
    ...executionInput,
    delivery: toolAckDelivery(),
};

const acceptedWithoutNativeInput: WorkflowViewInput = {
    ...executionInput,
    delivery: {...deliveries.boundary, dispatchPhase: 'SEND_STARTED', nativeEvidence: null} as S['Delivery'],
};

const unknownDeliveryInput: WorkflowViewInput = {
    ...executionInput,
    delivery: deliveries.unknown,
};

const pausedInput: WorkflowViewInput = {
    ...executionInput,
    workflow: workflow({phase: 'EXECUTION', activeCount: 2, dispatchPaused: true}),
};

const stopInput: WorkflowViewInput = {
    ...executionInput,
    workflow: workflow({lifecycle: 'CANCELLING', phase: 'EXECUTION', activeCount: 1}),
    attempt: {...attemptBase, lifecycle: 'STOPPING' as const},
    turn: receiveTurn,
    workspace: {...workspaceBase, state: 'STOP_UNCONFIRMED' as const},
    delivery: boundaryPendingDelivery(),
};

const receivingInput: WorkflowViewInput = {
    ...executionInput,
    workflow: workflow({phase: 'PREPARATION', activeCount: 0}),
    task: {...taskBase, lifecycle: 'REVIEW_PENDING' as const, outcome: null},
    attempt: {...attemptBase, lifecycle: 'ADMITTED' as const, currentTurnId: ids.turnId},
    turn: receiveTurn,
    delivery: deliveries.claimed,
    submission: {state: 'PERSISTED' as const, receipt},
};

const incompleteInput: WorkflowViewInput = {
    ...baseInput,
    workflow: null,
    task: null,
    attempt: null,
    turn: null,
    binding: null,
    workspace: null,
    delivery: null,
    submission: {state: 'PENDING' as const, commandId: id(1)},
    candidate: null,
    review: null,
    historicalReview: null,
    unknownEntities: [],
};

const endedInput: WorkflowViewInput = {
    ...executionInput,
    workflow: workflow({lifecycle: 'ENDED' as const, outcome: 'COMPLETED' as const, phase: 'DELIVERY' as const, activeCount: 0}),
    attempt: {...attemptBase, lifecycle: 'ENDED' as const, outcome: 'COMPLETED' as const,
        resultId: WORKFLOW_IDS.resultId},
    delivery: deliveries.boundary,
    candidate: candidates.current,
};

const endedReleasedInput: WorkflowViewInput = {
    ...endedInput,
    workspace: {...workspaceBase, state: 'RELEASED' as const},
};

const endedUnknownWorkspaceInput: WorkflowViewInput = {
    ...endedInput,
    workspace: null,
};

const endedForeignReleasedInput: WorkflowViewInput = {
    ...endedInput,
    workspace: {...workspaceBase, attemptId: id(98), state: 'RELEASED' as const},
};

const staleTurnInput: WorkflowViewInput = {
    ...executionInput,
    attempt: {...attemptBase, currentTurnId: id(99)},
};

const restrictedInput: WorkflowViewInput = {
    ...receivingInput,
    profileSnapshot: restrictedProfile,
    delivery: deliveries.restricted,
    submission: {state: 'PERSISTED' as const, receipt},
};

const restrictedNoGateInput: WorkflowViewInput = {
    ...restrictedInput,
    profileSnapshot: null,
};

const qaAcceptedInput: WorkflowViewInput = {
    ...qaInput,
    review: acceptedReview,
    historicalReview: null,
};

const qaLateReviewInput: WorkflowViewInput = {
    ...qaInput,
    review: reviews.historical,
    historicalReview: null,
};

const qaEnvironmentInput: WorkflowViewInput = {
    ...qaInput,
    review: {...currentReview, environmentDigest: digest('b')},
};

export const VIEW_SCENARIOS: Array<{id: string; label: string; description: string;
    input: WorkflowViewInput}> = [
    {
        id: 'execution',
        label: '同轮确认 · 轮次已关联',
        description: 'Host 已受理；原生/业务接收仍有独立轴；EXECUTE/runId 只关联当前轮，实际开始待确认。',
        input: executionInput,
    },
    {
        id: 'tool-ack',
        label: '同轮工具 ACK · 已接收',
        description: '原生 NATIVE_ACK、业务接收已确认；执行轮已关联，但不把 runId 当作实际开始。',
        input: toolAckInput,
    },
    {
        id: 'accepted-no-native',
        label: '业务已接收 · 原生无观察',
        description: '业务接受与原生观察是两轴；没有 ACK 也不补造原生确认。',
        input: acceptedWithoutNativeInput,
    },
    {
        id: 'receiving',
        label: '严格接收轮 · 实施待确认',
        description: 'RECEIVE turn 只证明轮次用途；没有硬门/实际开始事实时，不承诺尚未实施。',
        input: receivingInput,
    },
    {
        id: 'waiting',
        label: '仅 Host 受理 · 等待接收',
        description: '只有 PERSISTED 回执，没有 turn；不称正在实施。',
        input: waitingInput,
    },
    {
        id: 'pending',
        label: '提交结果待确认 · 保留原键',
        description: '本地冻结的 commandId 仍待核对；不把未知当成已受理或已拒绝。',
        input: pendingInput,
    },
    {
        id: 'qa',
        label: '结果已提交 · 独立 QA 待验',
        description: '当前 r5 待独立验收；r4 的 PASS 只作为历史候选记录显示。',
        input: qaInput,
    },
    {
        id: 'paused',
        label: '暂停新派发 · 仍有执行',
        description: 'Host 暂停新派发，但活动计数仍为 2；暂停不等于停止。',
        input: pausedInput,
    },
    {
        id: 'stop',
        label: '取消已受理 · 停止未知',
        description: 'attempt STOPPING / workspace STOP_UNCONFIRMED；仍占用，不展示已停止。',
        input: stopInput,
    },
    {
        id: 'unknown-delivery',
        label: '正在实施 · 投递待核对',
        description: '实施事实保留，同时原生投递 UNKNOWN；不自动重发。',
        input: unknownDeliveryInput,
    },
    {
        id: 'incomplete',
        label: '快照未完整 · 数量未知',
        description: '没有 Workflow 实体时，activeCount 保持未知，不填 0。',
        input: incompleteInput,
    },
    {
        id: 'ended',
        label: '终态保留最后轮 · 停止待核',
        description: 'attempt/工作流已 ENDED，但 workspace 仍 OCCUPIED；终态结果与停止/占用未知同时显示。',
        input: endedInput,
    },
    {
        id: 'ended-released',
        label: '终态且工作区已释放',
        description: 'ENDED + workspace RELEASED；可信释放事实解除停止告警，仍保留终态结果。',
        input: endedReleasedInput,
    },
    {
        id: 'ended-unknown-workspace',
        label: '终态 · 释放事实缺失',
        description: 'ENDED 但没有 workspace；不能把缺失当已释放，停止告警保持。',
        input: endedUnknownWorkspaceInput,
    },
    {
        id: 'ended-foreign-released',
        label: '终态 · 其他尝试已释放',
        description: 'RELEASED 属于另一个 attempt；不能清除当前任务的停止/占用告警。',
        input: endedForeignReleasedInput,
    },
    {
        id: 'stale-turn',
        label: '迟到轮 · 当前轮待核对',
        description: 'turn 与 attempt.currentTurnId 不一致；不把旧轮/迟到轮当作当前实施。',
        input: staleTurnInput,
    },
    {
        id: 'restricted',
        label: '受限双轮 · 接收核对',
        description: 'RESTRICTED_TWO_TURN 且有资格证据引用；仍不把模式枚举当作执行硬门。',
        input: restrictedInput,
    },
    {
        id: 'restricted-no-gate',
        label: '受限双轮 · 资格缺失',
        description: '受限模式但缺少可核验资格/证据；保守显示实施情况待确认。',
        input: restrictedNoGateInput,
    },
    {
        id: 'qa-accepted',
        label: '当前 r5 验收记录 · 依据待核对',
        description: 'Review 与当前 candidate/target/environment 关联；source/input 绑定未提供，仍不自行签收。',
        input: qaAcceptedInput,
    },
    {
        id: 'qa-late-r4',
        label: '迟到 r4 · 当前不匹配',
        description: 'r4 Review 放入当前槽但不匹配 r5；保留为历史/待核对。',
        input: qaLateReviewInput,
    },
    {
        id: 'qa-environment',
        label: '验收环境变化 · 待核对',
        description: 'review r5 的 environmentDigest 与当前候选不同；不显示当前验收通过。',
        input: qaEnvironmentInput,
    },
];

function entityFor(value: unknown): S['SnapshotEntity'] {
    return value as S['SnapshotEntity'];
}

export function snapshotForScenario(scenarioId: string): S['SnapshotPage'] {
    const scenario = VIEW_SCENARIOS.find(item => item.id === scenarioId) ?? VIEW_SCENARIOS[0];
    const input = scenario.input;
    const items: S['SnapshotEntity'][] = [];
    const push = (kind: string, value: unknown) => {
        if (value !== null && value !== undefined) {
            items.push(entityFor({kind, value}));
        }
    };
    push('WORKFLOW', input.workflow);
    push('TASK', input.task);
    push('ATTEMPT', input.attempt);
    push('TURN', input.turn);
    push('BINDING', input.binding);
    push('PROFILE', input.profileSnapshot);
    push('WORKSPACE', input.workspace);
    push('DELIVERY', input.delivery);
    push('CANDIDATE', input.candidate);
    push('REVIEW', input.review);
    push('BUDGET', input.budget);
    return {
        schemaVersion: 1,
        hostId: WORKFLOW_IDS.hostId,
        workflowId: WORKFLOW_IDS.workflowId,
        snapshotId: WORKFLOW_IDS.snapshotId,
        appliedWorkflowSeq: '9007199254740993',
        coverage: ['WORKFLOW', 'TASK', 'ATTEMPT', 'TURN', 'BINDING', 'PROFILE', 'WORKSPACE',
            'DELIVERY', 'QUESTION', 'NATIVE_DECISION', 'CANDIDATE', 'REVIEW', 'BUDGET'],
        items,
        complete: true,
        nextCursor: null,
        expiresAt: '2026-11-07T00:15:00Z',
    };
}

export {ids as WORKFLOW_VIEW_IDS, baseInput as BASE_VIEW_INPUT};
