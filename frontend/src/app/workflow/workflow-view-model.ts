import type {components} from '../../api/generated/contracts';
import type {Run} from '../../api/core';

/**
 * A read-only projection of one workflow snapshot for the FE-11 surface.
 *
 * <p>This module deliberately does not call the API and does not derive a business state from a visual
 * aggregate. Every fact below is either copied from a frozen entity/receipt or shown as not provided. In
 * particular, RUNNING/ACTIVE and an associated run id do not establish actual execution start.
 */
type S = components['schemas'];

export type HostSubmission =
    | {state: 'PERSISTED'; receipt: S['WorkflowCommandReceipt']}
    | {state: 'PENDING'; commandId: string}
    | {state: 'UNKNOWN'; commandId: string; reason?: string | null}
    | {state: 'REJECTED'; commandId: string; reason: string}
    | {state: 'NONE'};

export type WorkflowConnection = {
    state: 'CONNECTED' | 'DISCONNECTED' | 'UNKNOWN';
    observedAt?: string | null;
};

export type RawUnknownEntity = {
    kind: string;
    schemaVersion?: unknown;
    value: unknown;
};

export type WorkflowIdentityRef = {
    kind: 'workflow' | 'project' | 'host' | 'task' | 'attempt' | 'turn' | 'run' | 'conversation';
    id: string;
    label: string;
};

export type WorkflowViewInput = {
    workflow: S['Workflow'] | null;
    task?: S['Task'] | null;
    attempt?: S['Attempt'] | null;
    turn?: S['Turn'] | null;
    binding?: S['Binding'] | null;
    profileSnapshot?: S['ProfileSnapshot'] | null;
    workspace?: S['Workspace'] | null;
    delivery?: S['Delivery'] | null;
    deliveryAmbiguous?: boolean;
    executionRun?: Run | null;
    nativeAckAt?: string | null;
    cancellationObservedAt?: string | null;
    cancelledBeforeExecution?: boolean;
    submission?: HostSubmission;
    candidate?: S['Candidate'] | null;
    historicalCandidate?: S['Candidate'] | null;
    review?: S['Review'] | null;
    historicalReview?: S['Review'] | null;
    qaAssignment?: S['WorkflowQaAssignment'] | null;
    budget?: S['Budget'] | null;
    connection?: WorkflowConnection;
    lastKnownAt?: string | null;
    unknownEntities?: RawUnknownEntity[];
};

export type FactTone = 'neutral' | 'info' | 'ok' | 'warn' | 'danger' | 'unknown';
export type WorkflowFactKey = 'host' | 'native' | 'business' | 'execution' | 'result' | 'qa' | 'delivery';

export type WorkflowFact = {
    key: WorkflowFactKey;
    label: string;
    value: string;
    detail: string | null;
    at: string | null;
    tone: FactTone;
};

export type AttentionItem = {
    key: string;
    label: string;
    detail: string | null;
    tone: FactTone;
    forUser: boolean;
};

export type WorkflowHandoff = {
    delivery: S['Delivery'] | null;
    deliveryAmbiguous: boolean;
    bindingRole: string | null;
    taskId: string | null;
    acceptanceMode: string;
    queueState: string;
};

export type WorkflowDetailViewModel = {
    workflow: S['Workflow'] | null;
    task: S['Task'] | null;
    attempt: S['Attempt'] | null;
    turn: S['Turn'] | null;
    startRejected: boolean;
    executionCompleted: boolean;
    stopConfirmedAt: string | null;
    binding: S['Binding'] | null;
    profileSnapshot: S['ProfileSnapshot'] | null;
    workspace: S['Workspace'] | null;
    delivery: S['Delivery'] | null;
    submission: HostSubmission;
    candidate: S['Candidate'] | null;
    historicalCandidate: S['Candidate'] | null;
    review: S['Review'] | null;
    historicalReview: S['Review'] | null;
    qaAssignment: S['WorkflowQaAssignment'] | null;
    budget: S['Budget'] | null;
    allowedActions: Array<{scope: 'workflow' | 'task'; action: S['AllowedAction']}>;
    unknownEntities: RawUnknownEntity[];
    reviewGaps: string[];
    reviewBinding: {status: 'NONE' | 'CURRENT_MATCH' | 'MISMATCH' | 'UNVERIFIED'; gaps: string[]; note: string | null};
};

export type WorkflowViewModel = {
    header: {
        workflowId: string | null;
        projectId: string | null;
        hostId: string | null;
        lifecycle: string;
        phase: string;
        displayStatus: string | null;
        revision: string | null;
    };
    modes: string;
    attention: AttentionItem[];
    hero: {title: string; detail: string; tone: FactTone};
    nextOwner: string;
    connection: {label: string; lastKnownAt: string | null};
    queue: {paused: boolean; activeCount: number | null; label: string; detail: string};
    /** Facts are simultaneous axes, not a seven-step progress bar. */
    facts: WorkflowFact[];
    identities: WorkflowIdentityRef[];
    handoff: WorkflowHandoff;
    detail: WorkflowDetailViewModel;
};

const LIFECYCLE: Record<S['Workflow']['lifecycle'], string> = {
    DRAFT: '草稿',
    READY: '已准备',
    ACTIVE: '运行中',
    CANCELLING: '取消中',
    ENDED: '已结束',
};

const PHASE: Record<S['Workflow']['phase'], string> = {
    PREPARATION: '准备',
    PLANNING: '规划',
    EXECUTION: '执行',
    INTEGRATION: '集成',
    VALIDATION: '验收',
    DELIVERY: '交付',
};

const ACCEPTANCE_MODE: Record<S['Delivery']['acceptanceMode'], string> = {
    TOOL_ACK: '同轮接收确认',
    BOUNDARY_MANIFEST: '轮末登记回执',
    RESTRICTED_TWO_TURN: '受限接收后执行',
};

const ROLE: Record<S['Binding']['role'], string> = {
    COORDINATOR: '协调者',
    DEVELOPER: '开发者',
    QA: '独立 QA',
    INTEGRATOR: '集成者',
};

const QUEUE_STATE: Record<S['Delivery']['queueState'], string> = {
    QUEUED: '排队中',
    CLAIMED: '已领取',
    SETTLED: '投递流程已结算',
    WITHDRAWN: '已撤回',
    EXPIRED: '已过期',
};

const NATIVE_EVIDENCE: Record<NonNullable<S['Delivery']['nativeEvidence']>, string> = {
    NATIVE_ACK: '原生协议确认接收',
    WRITTEN: '已写入通道，接收未知',
    REFUSED: '原生拒绝',
    UNKNOWN: '投递待核对',
};

const PATH_MODE: Record<S['Delivery']['requestedMode'], string> = {
    NEXT_SAFE_BOUNDARY: '下一安全边界',
    STEER_PREFERRED: '优先 steer',
    STEER_REQUIRED: '必须 steer',
};

export function shortId(value: string | null | undefined): string {
    if (!value) return '未提供';
    return value.length > 12 ? value.slice(0, 8) : value;
}

export function formatWhen(value: string | null | undefined): string | null {
    if (!value) return null;
    const at = new Date(value);
    if (Number.isNaN(at.getTime())) return '时间格式不可识别';
    return at.toLocaleString('zh-CN', {hour12: false, year: 'numeric', month: '2-digit', day: '2-digit',
        hour: '2-digit', minute: '2-digit', second: '2-digit'});
}

export function acceptanceModeLabel(mode: string | null | undefined): string {
    if (mode === 'TOOL_ACK' || mode === 'BOUNDARY_MANIFEST' || mode === 'RESTRICTED_TWO_TURN') {
        return ACCEPTANCE_MODE[mode];
    }
    return '接收模式未提供';
}

export function lifecycleLabel(value: S['Workflow']['lifecycle']): string {
    return LIFECYCLE[value];
}

export function phaseLabel(value: S['Workflow']['phase']): string {
    return PHASE[value];
}

function fact(key: WorkflowFactKey, label: string, value: string, detail: string | null, tone: FactTone,
              at: string | null = null): WorkflowFact {
    return {key, label, value, detail, at, tone};
}

function hostFact(submission: HostSubmission | undefined): WorkflowFact {
    if (!submission || submission.state === 'NONE') {
        return fact('host', 'Host 受理', '受理状态未提供',
            '未提供 PERSISTED 回执，也没有本地待确认记录。', 'unknown');
    }
    if (submission.state === 'PENDING') {
        return fact('host', 'Host 受理', '提交结果待确认',
            `原 commandId ${shortId(submission.commandId)} 保留；按原记录核对，不自动重发。`, 'warn');
    }
    if (submission.state === 'UNKNOWN') {
        return fact('host', 'Host 受理', '提交结果待确认',
            submission.reason || '原提交结果未知；保留原 commandId 与载荷，等待核对。', 'warn');
    }
    if (submission.state === 'REJECTED') {
        return fact('host', 'Host 受理', `未受理：${submission.reason}`,
            `commandId ${shortId(submission.commandId)}；没有持久化回执。`, 'danger');
    }
    const {receipt} = submission;
    if (receipt.status !== 'PERSISTED') {
        return fact('host', 'Host 受理', '受理回执待核对',
            '收到的回执不是 PERSISTED。', 'unknown', receipt.persistedAt);
    }
    return fact('host', 'Host 受理', 'Host 已受理',
        `commandId ${shortId(receipt.commandId)} · 实体版本 ${receipt.entityRevision}`,
        'ok', receipt.persistedAt);
}

function nativeFact(delivery: S['Delivery'] | null | undefined, ackAt?: string | null): WorkflowFact {
    if (!delivery) {
        return fact('native', '原生投递', '暂无原生观察', '没有提供投递记录。', 'unknown');
    }
    const evidence = delivery.nativeEvidence;
    let value = '暂无原生观察';
    let detail = `队列 ${QUEUE_STATE[delivery.queueState]} · ${ACCEPTANCE_MODE[delivery.acceptanceMode]}`;
    let tone: FactTone = 'unknown';
    if (evidence) {
        value = NATIVE_EVIDENCE[evidence];
        tone = evidence === 'NATIVE_ACK' ? 'ok' : evidence === 'REFUSED' ? 'danger' : 'warn';
    } else if (delivery.dispatchPhase === 'SEND_STARTED') {
        detail = '发送已开始；原生确认尚未观察。';
    }
    return fact('native', '原生投递', value,
        `${detail} · 路径 ${PATH_MODE[delivery.requestedMode]} → ${delivery.actualPath ?? '未提供'}`
            + (evidence === 'NATIVE_ACK' ? ackAt ? '。Host 首次公开观察到确认；提供方回包时刻未知。'
                : '。Host 观察到 ACK 的时刻未提供。' : ''),
        tone, evidence === 'NATIVE_ACK' ? ackAt : null);
}

function businessFact(input: WorkflowViewInput): WorkflowFact {
    const delivery = input.delivery;
    if (!delivery) {
        if (input.deliveryAmbiguous) {
            return fact('business', '业务接收', '业务接收待核对', '有多条关联记录，当前回执归属未知。', 'unknown');
        }
        return fact('business', '业务接收', '暂无业务接收记录', '没有提供交接/接收记录。', 'unknown');
    }
    if (delivery.businessAcceptance === 'ACCEPTED') {
        const receipt = acceptedReceipt(input);
        if (!receipt) {
            return fact('business', '业务接收', '回执适用性待核对',
                '业务接收为 ACCEPTED，但回执缺失或当前 Task/Attempt/Binding/Workspace 关联不完整；不认定为已确认，也不判定为拒绝。',
                'unknown', delivery.observedAt);
        }
        return fact('business', '业务接收', '任务接收已确认',
            `${ACCEPTANCE_MODE[delivery.acceptanceMode]} · ${receipt.source}`,
            'ok', receipt.receivedAt);
    }
    if (delivery.businessAcceptance === 'REJECTED') {
        return fact('business', '业务接收', '业务接收已拒绝',
            businessRejectionDetail(delivery), 'danger', delivery.observedAt);
    }
    const boundary = delivery.acceptanceMode === 'BOUNDARY_MANIFEST';
    return fact('business', '业务接收', '等待任务接收回执',
        boundary ? `${ACCEPTANCE_MODE[delivery.acceptanceMode]}；回执尚无，将在轮末登记。`
            : `${ACCEPTANCE_MODE[delivery.acceptanceMode]}；原生确认不等于业务接收。`,
        'warn', delivery.observedAt);
}

export function businessRejectionDetail(delivery: S['Delivery']): string {
    switch (delivery.businessRejectionReason) {
        case 'ARTIFACT_FILE_MISSING': return '成果文件缺失。';
        case 'MANIFEST_INCOMPLETE': return '成果清单不完整。';
        case 'ARTIFACT_BUDGET_EXCEEDED': return '成果超出大小额度。';
        default: return '业务拒收原因未提供。';
    }
}

type ExecutionState = 'ENDED' | 'STOPPING' | 'EXECUTION_ASSOCIATED' | 'RECEIVING' | 'AWAITING_START'
    | 'TURN_UNVERIFIED' | 'UNKNOWN';

function expectedAcceptanceSource(mode: S['Delivery']['acceptanceMode']): S['AcceptanceReceipt']['source'] {
    return mode === 'BOUNDARY_MANIFEST' ? 'BOUNDARY_MANIFEST'
        : mode === 'RESTRICTED_TWO_TURN' ? 'RESTRICTED_RECEIVE_TURN' : 'TOOL_ACK';
}

export function currentWorkspace(input: WorkflowViewInput): S['Workspace'] | null {
    const {workspace, workflow, task, attempt, binding} = input;
    if (!workspace || !workflow || !task || !attempt || !binding) return null;
    if (task.workflowId !== workflow.workflowId) return null;
    if (attempt.taskId !== task.taskId || task.currentAttemptId !== attempt.attemptId) return null;
    if (attempt.bindingId !== binding.bindingId || attempt.bindingGeneration !== binding.generation) return null;
    if (workspace.workspaceId !== binding.workspaceId) return null;
    if (workspace.hostId !== workflow.hostId) return null;
    if (workspace.attemptId !== attempt.attemptId) return null;
    if (workspace.bindingGeneration !== binding.generation) return null;
    if (workspace.executionContextId !== binding.executionContextId) return null;
    return workspace;
}

/** A business receipt counts only when its current task/attempt/binding/mode identity is complete. */
export function acceptedReceipt(input: WorkflowViewInput): S['AcceptanceReceipt'] | null {
    const delivery = input.delivery;
    const receipt = delivery?.acceptanceReceipt;
    const task = input.task;
    const attempt = input.attempt;
    const binding = input.binding;
    const workspace = input.workspace;
    if (!delivery || delivery.businessAcceptance !== 'ACCEPTED' || !receipt
        || !task || !attempt || !binding || !workspace) return null;
    if (receipt.taskId !== task.taskId || receipt.attemptId !== attempt.attemptId) return null;
    if (receipt.messageId !== delivery.messageId || receipt.messageRevision !== delivery.messageRevision) return null;
    if (receipt.contractRevision !== task.contractRevision) return null;
    if (receipt.bindingGeneration !== binding.generation) return null;
    if (receipt.inputDigest !== workspace.inputDigest) return null;
    if (receipt.source !== expectedAcceptanceSource(delivery.acceptanceMode)) return null;
    const attemptReceipt = attempt.acceptanceReceipt;
    if (attemptReceipt && (attemptReceipt.taskId !== receipt.taskId || attemptReceipt.attemptId !== receipt.attemptId
        || attemptReceipt.messageId !== receipt.messageId || attemptReceipt.messageRevision !== receipt.messageRevision
        || attemptReceipt.contractRevision !== receipt.contractRevision || attemptReceipt.bindingGeneration !== receipt.bindingGeneration
        || attemptReceipt.inputDigest !== receipt.inputDigest || attemptReceipt.source !== receipt.source)) return null;
    return receipt;
}

function currentTurn(input: WorkflowViewInput): S['Turn'] | null {
    const turn = input.turn;
    if (!turn) return null;
    if (turn.attemptId !== input.attempt?.attemptId) return null;
    if (turn.turnId !== input.attempt?.currentTurnId) return null;
    if (input.task && input.task.currentAttemptId !== input.attempt?.attemptId) return null;
    return turn;
}

function hasTurnButStale(input: WorkflowViewInput): boolean {
    return Boolean(input.turn && !currentTurn(input));
}

export function taskFailed(input: WorkflowViewInput): boolean {
    return input.task?.lifecycle === 'ENDED' && input.task.outcome === 'FAILED';
}

export function terminalRunOutcome(input: WorkflowViewInput): 'FAILED' | 'CANCELLED' | null {
    const {workflow, task, attempt} = input;
    if (!workflow || !task || task.workflowId !== workflow.workflowId || task.lifecycle !== 'ENDED'
        || attempt?.lifecycle !== 'ENDED' || task.currentAttemptId !== attempt.attemptId || attempt.taskId !== task.taskId
        || task.outcome !== attempt.outcome) return null;
    return attempt.outcome === 'FAILED' || attempt.outcome === 'CANCELLED' ? attempt.outcome : null;
}

function failedWithoutResult(input: WorkflowViewInput): boolean {
    const {task, attempt, candidate} = input;
    return taskFailed(input) && attempt?.attemptId === task?.currentAttemptId && attempt?.taskId === task?.taskId
        && attempt?.lifecycle === 'ENDED' && attempt.outcome === 'FAILED' && attempt.resultId === null && !candidate;
}

export function scopedExecutionRun(input: WorkflowViewInput): Run | null {
    const {executionRun: run, workflow, binding, attempt} = input;
    const turn = currentTurn(input);
    return run && turn?.runId && turn.runId === run.runId && binding?.conversationId && attempt?.bindingId === binding.bindingId
        && attempt.bindingGeneration === binding.generation
        && (turn.turnPurpose === 'EXECUTE' || turn.turnPurpose === 'RECEIVE_AND_EXECUTE')
        && workflow?.projectId === run.projectId && binding.conversationId === run.conversationId
        && run.state === 'ENDED' ? run : null;
}

function executionCompleted(input: WorkflowViewInput): boolean {
    return terminalRunOutcome(input) === 'FAILED' && scopedExecutionRun(input)?.endReason === 'COMPLETED';
}

function cancelledAfterNaturalRun(input: WorkflowViewInput): Run | null {
    const run = scopedExecutionRun(input);
    return input.workflow?.lifecycle === 'ENDED' && input.workflow.outcome === 'CANCELLED'
        && run?.endReason === 'COMPLETED' && run.nativeOutcome !== 'stop_confirmed'
        && Number.isFinite(Date.parse(run.endedAt ?? '')) ? run : null;
}

function cancellationOrder(input: WorkflowViewInput, run: Run): string {
    const ended = Date.parse(run.endedAt ?? '');
    const stopped = Date.parse(run.stoppedAt ?? '');
    const observed = Date.parse(input.cancellationObservedAt ?? '');
    if (!Number.isFinite(ended) || !Number.isFinite(stopped) || !Number.isFinite(observed)
        || stopped < ended || observed === stopped || observed === ended) return '取消生效与运行结束的先后待核对。';
    if (stopped < observed) return '运行自然结束并确认退出，随后 Host 公开了取消生效状态。';
    if (observed < ended) return 'Host 先公开取消生效状态，运行随后自然结束。';
    return '运行自然结束后，Host 公开了取消生效状态；确认退出发生在该状态发布后。';
}

function startRejected(input: WorkflowViewInput): boolean {
    // startedAt marks claim. The dispatcher's explicit pre-launch refusal is the start evidence.
    const run = terminalRunOutcome(input) === 'FAILED' ? scopedExecutionRun(input) : null;
    return Boolean(run?.endReason === 'UNSUPPORTED'
        && run.nativeOutcome === 'execution_configuration_not_supported');
}

function startEvidenceText(rejected: boolean): string {
    return rejected ? '执行未启动：执行配置不受支持。' : '执行是否启动及失败原因待核对。';
}

type StopState = 'RELEASED' | 'STOPPING_UNCONFIRMED' | 'UNKNOWN' | 'NOT_APPLICABLE';

function isTerminal(input: WorkflowViewInput): boolean {
    return input.workflow?.lifecycle === 'ENDED' || input.task?.lifecycle === 'ENDED'
        || input.attempt?.lifecycle === 'ENDED';
}

function stopState(input: WorkflowViewInput): StopState {
    if (input.workspace?.state === 'RELEASED') return 'RELEASED';
    if (input.attempt?.lifecycle === 'STOPPING' || input.workspace?.state === 'STOP_UNCONFIRMED') {
        return 'STOPPING_UNCONFIRMED';
    }
    if (isTerminal(input)) return 'UNKNOWN';
    return 'NOT_APPLICABLE';
}

type StopFacts = {at: string | null; unresolved: boolean; released: boolean; detail: string};

function stopFacts(input: WorkflowViewInput): StopFacts {
    const state = stopState(input);
    const released = state === 'RELEASED';
    const releaseText = '工作区已释放；释放事实独立于执行终态。';
    if (input.cancelledBeforeExecution) {
        return {at: null, unresolved: false, released, detail: '执行未启动，无需停止运行。'};
    }
    const natural = cancelledAfterNaturalRun(input);
    if ((executionCompleted(input) || (natural && Number.isFinite(Date.parse(natural.stoppedAt ?? ''))))
        && state !== 'STOPPING_UNCONFIRMED') {
        return {at: null, unresolved: false, released, detail: released ? releaseText : '工作区释放待确认。'};
    }
    const run = terminalRunOutcome(input) === 'CANCELLED' ? scopedExecutionRun(input) : null;
    if (run?.endReason === 'CANCELLED' && run.nativeOutcome === 'stop_confirmed'
        && typeof run.stoppedAt === 'string' && Number.isFinite(Date.parse(run.stoppedAt))) {
        return {at: run.stoppedAt, unresolved: false, released,
            detail: `Host 已确认当前关联运行停止。${released ? releaseText : '工作区释放仍待确认。'}`};
    }
    const outcome = input.attempt?.outcome ?? input.task?.outcome ?? input.workflow?.outcome;
    if (released) {
        const pending = outcome === 'CANCELLED';
        return {at: null, unresolved: pending, released,
            detail: pending ? `当前运行停止尚未确认。${releaseText}` : releaseText};
    }
    const count = typeof input.workflow?.activeCount === 'number'
        ? `Host 权威活动数 ${input.workflow.activeCount}。` : 'Host 活动数未知。';
    if (state === 'STOPPING_UNCONFIRMED') {
        return {at: null, unresolved: true, released,
            detail: `停止尚未确认，工作区仍可能占用；${count} 停止完成仍需 Host/资源事实。`};
    }
    if (state === 'UNKNOWN') {
        return {at: null, unresolved: true, released,
            detail: `终态已记录，但没有可信的工作区释放事实；停止尚未确认，不能视为已停止/已释放；${count}`};
    }
    return {at: null, unresolved: false, released, detail: `${count} 当前没有终态/停止异常。`};
}

function isStopping(input: WorkflowViewInput): boolean {
    return input.attempt?.lifecycle === 'STOPPING' || input.workspace?.state === 'STOP_UNCONFIRMED'
        || input.workflow?.lifecycle === 'CANCELLING';
}

function hasCancellationFact(input: WorkflowViewInput): boolean {
    // CANCELLING is the only current frozen workflow fact that states a cancellation intent. STOPPING and
    // STOP_UNCONFIRMED can be takeover/policy/recovery and must stay generic.
    return input.workflow?.lifecycle === 'CANCELLING';
}

function executionState(input: WorkflowViewInput): ExecutionState {
    if (isTerminal(input)) return 'ENDED';
    if (isStopping(input)) return 'STOPPING';
    const turn = currentTurn(input);
    if (turn && (turn.turnPurpose === 'EXECUTE' || turn.turnPurpose === 'RECEIVE_AND_EXECUTE')) {
        return 'EXECUTION_ASSOCIATED';
    }
    if (turn?.turnPurpose === 'RECEIVE') return 'RECEIVING';
    if (hasTurnButStale(input)) return 'TURN_UNVERIFIED';
    if (acceptedReceipt(input)) return 'AWAITING_START';
    return 'UNKNOWN';
}

function actualStartUnavailable(state: ExecutionState): string {
    return state === 'EXECUTION_ASSOCIATED'
        ? '执行轮已关联，实际开始待确认'
        : state === 'AWAITING_START' ? '已确认接收，实际开始待确认' : '实施事实未提供';
}

function executionFact(input: WorkflowViewInput, state: ExecutionState, rejected: boolean, stop: StopFacts): WorkflowFact {
    if (state === 'STOPPING') {
        const workspace = input.workspace?.state === 'STOP_UNCONFIRMED'
            ? '工作区标记为 STOP_UNCONFIRMED，仍可能占用。' : '停止证据尚未确认。';
        return fact('execution', '实施', '停止尚未确认',
            `${workspace} 没有取消事实时只报告停止未知；不宣告停止完成。`, 'danger',
            input.workspace ? null : input.lastKnownAt ?? null);
    }
    if (state === 'ENDED') {
        if (input.cancelledBeforeExecution) return fact('execution', '实施', '执行未启动', stop.detail, 'neutral');
        const natural = cancelledAfterNaturalRun(input);
        if (natural) return fact('execution', '实施', '运行自然完成；工作流已取消',
            `${cancellationOrder(input, natural)}${stop.detail}`, 'neutral', natural.endedAt);
        if (taskFailed(input)) {
            if (executionCompleted(input)) {
                return fact('execution', '实施', '执行已完成', 'Host 当前运行已完成；任务终态为 FAILED。',
                    'neutral', scopedExecutionRun(input)?.endedAt);
            }
            return fact('execution', '实施', rejected ? '执行未启动' : '启动阶段待核对',
                `本次任务失败。${startEvidenceText(rejected)}${stop.detail}`, 'danger');
        }
        const outcome = input.attempt?.outcome ?? input.workflow?.outcome ?? input.task?.outcome;
        return fact('execution', '实施', stop.at ? '当前运行停止已确认' : '实施已结束',
            `${outcome ? `终态结果 ${outcome}；` : '终态结果未提供；'}${stop.detail}`, stop.at ? 'ok' : 'neutral', stop.at);
    }
    if (state === 'EXECUTION_ASSOCIATED') {
        const turn = currentTurn(input);
        const receipt = acceptedReceipt(input);
        const business = receipt ? '业务接收已确认。' : '业务接收结论见独立事实轴。'
        const run = turn?.runId ? 'run 已关联' : 'run 未提供';
        return fact('execution', '实施', '执行轮已关联，实际开始待确认',
            `${business} 当前轮用途 ${turn?.turnPurpose ?? '未知'}，${run}；冻结契约未提供实际开始事实，Host 开始门尚缺。`,
            'warn');
    }
    if (state === 'RECEIVING') {
        const strict = input.delivery?.acceptanceMode === 'RESTRICTED_TWO_TURN';
        const evidence = input.profileSnapshot?.acceptanceMode === 'RESTRICTED_TWO_TURN'
            && input.profileSnapshot.capabilityEvidenceRefs.length > 0;
        const gate = strict
            ? evidence ? '受限模式记录与证据引用已提供；执行资格硬门事实仍未提供，实施情况待确认。'
                : '受限模式已记录，但缺少可核验资格/证据；实施情况待确认。'
            : '当前记录为 RECEIVE 轮；没有可核验执行硬门/实际开始事实，不能断言尚未实施。';
        return fact('execution', '实施', '接收核对中，实施情况待确认', gate, 'warn');
    }
    if (state === 'AWAITING_START') {
        return fact('execution', '实施', actualStartUnavailable(state),
            '业务接收回执已按当前身份核验；没有实际开始事实，执行是否开始仍待 Host 门确认。', 'warn');
    }
    if (state === 'TURN_UNVERIFIED') {
        return fact('execution', '实施', '当前轮身份待核对',
            'turn 与 attempt.currentTurnId/attemptId 不一致；不把旧轮或迟到轮当作当前实施。', 'unknown');
    }
    return fact('execution', '实施', '实施事实未提供',
        'ACTIVE/RUNNING、接收模式或 runId 单独不能证明实施已开始；当前没有可核验实际开始事实。', 'unknown');
}

function resultFact(input: WorkflowViewInput): WorkflowFact {
    if (input.candidate) {
        if (!input.candidate.complete) {
            return fact('result', '结果提交', '候选已登记，等待完整性核验',
                `候选 r${input.candidate.candidateRevision} · result ${shortId(input.candidate.resultId)}`,
                'warn');
        }
        return fact('result', '结果提交', '结果已提交',
            `候选 r${input.candidate.candidateRevision} · result ${shortId(input.candidate.resultId)} · manifest ${shortId(input.candidate.manifestDigest)}`,
            'ok');
    }
    if (input.attempt?.resultId) {
        return fact('result', '结果提交', '结果已提交',
            `attempt 已记录 result ${shortId(input.attempt.resultId)}；候选未登记。`, 'ok',
            input.delivery?.evidenceRef === `workflow-result:${input.attempt.resultId}` && acceptedReceipt(input)
                ? input.delivery.observedAt : null);
    }
    if (cancelledAfterNaturalRun(input)) {
        return fact('result', '结果提交', '本次没有已登记成果', '当前尝试没有 resultId 或候选记录。', 'neutral');
    }
    if (failedWithoutResult(input)) {
        return fact('result', '结果提交', '本次没有可交付成果', '失败的当前尝试没有 resultId 或候选记录。', 'neutral');
    }
    if (input.attempt?.outcome === 'COMPLETED') {
        return fact('result', '结果提交', '实施已结束，结果提交未提供',
            '没有 resultId 或候选记录。', 'unknown');
    }
    return fact('result', '结果提交', '结果提交未提供', '没有提供 resultId 或候选。', 'unknown');
}

export function reviewGaps(review: S['Review'] | null | undefined): string[] {
    if (!review) return [];
    return review.checks.filter(check => check.required && check.status !== 'PASS')
        .map(check => `${check.name}: ${check.status}`);
}

export function workflowQualityState(input: WorkflowViewInput) {
    if (!input.candidate || input.workflow?.lifecycle === 'CANCELLING' || input.workflow?.outcome === 'CANCELLED') return null;
    switch (input.workflow?.displayStatus) {
        case 'FROZEN':
        case 'ASSIGNED':
        case 'CLAIMED':
        case 'REJECTED':
        case 'REWORK':
        case 'MANUAL':
        case 'DELIVERED':
            return input.workflow.displayStatus;
        default:
            return null;
    }
}

function qualityDelivered(input: WorkflowViewInput) {
    return workflowQualityState(input) === 'DELIVERED' && input.candidate?.complete
        && input.workflow?.lifecycle === 'ENDED' && input.workflow.outcome === 'COMPLETED';
}

function reviewBinding(input: WorkflowViewInput): {
    review: S['Review'] | null;
    status: 'NONE' | 'CURRENT_MATCH' | 'MISMATCH' | 'UNVERIFIED';
    gaps: string[];
    note: string | null;
} {
    const review = input.review;
    if (!review) return {review: null, status: 'NONE', gaps: [], note: null};
    const mismatches: string[] = [];
    if (!input.candidate) mismatches.push('没有当前候选');
    else {
        if (review.resultId !== input.candidate.resultId) mismatches.push('resultId 不一致');
        if (review.candidateRevision !== input.candidate.candidateRevision) mismatches.push('candidateRevision 不一致');
        if (review.reviewTargetTaskId !== input.task?.taskId) mismatches.push('reviewTargetTaskId 不一致');
        if (input.candidate.attemptId !== input.attempt?.attemptId) mismatches.push('candidate.attemptId 与当前 attempt 不一致');
        if (!workflowQualityState(input) && review.environmentDigest !== input.candidate.environmentDigest) {
            mismatches.push('environmentDigest 不一致');
        }
    }
    const assignment = input.qaAssignment;
    if (assignment && (review.reviewTaskId !== assignment.reviewTaskId || review.reviewAttemptId !== assignment.reviewAttemptId
        || review.reviewerBindingId !== assignment.reviewerBindingId || review.acceptanceDigest !== assignment.acceptanceDigest
        || review.environmentDigest !== assignment.environmentDigest)) mismatches.push('独立 QA 指派绑定不一致');
    if (mismatches.length > 0) {
        return {review, status: 'MISMATCH', gaps: [],
            note: `review r${review.candidateRevision} 与当前候选/任务/环境不匹配：${mismatches.join('；')}。`};
    }
    const gaps: string[] = [];
    if (review.reviewerIdentity !== 'VERIFIED') gaps.push('reviewerIdentity 未验证');
    if (review.executionCloseout !== 'CONFIRMED') gaps.push('executionCloseout 未确认');
    if (review.candidateIntegrity !== 'VERIFIED') gaps.push('candidateIntegrity 未验证');
    if (review.reviewerBindingId !== input.binding?.bindingId && input.binding?.role === 'QA') {
        gaps.push('reviewerBindingId 与 QA binding 不一致');
    }
    if (review.acceptanceDigest === '') gaps.push('acceptanceDigest 为空');
    if (!assignment) {
        gaps.push(workflowQualityState(input) ? '缺少当前候选的 Host QA 指派绑定' : '冻结 Review 未提供 sourceRevision/inputDigest 的独立绑定');
    }
    return {review, status: 'CURRENT_MATCH', gaps, note: null};
}

function qaFact(input: WorkflowViewInput): WorkflowFact {
    const bound = reviewBinding(input);
    const historyReviews = [
        ...(input.historicalReview ? [input.historicalReview] : []),
        ...(bound.status === 'MISMATCH' && bound.review ? [bound.review] : []),
    ].filter((item, index, all) => all.findIndex(other => other.reviewTaskId === item.reviewTaskId
        && other.candidateRevision === item.candidateRevision) === index);
    const history = historyReviews.length > 0
        ? `历史记录：${historyReviews.map(item => `r${item.candidateRevision} ${item.status}`).join('；')}；仅保留作历史/待核对。`
        : '';
    const withHistory = (detail: string): string => history ? `${detail} ${history}` : detail;
    switch (workflowQualityState(input)) {
        case 'FROZEN':
            return fact('qa', '独立 QA', '待指派独立 QA', withHistory('当前固定候选已就绪。'), 'warn');
        case 'ASSIGNED':
            return fact('qa', '独立 QA', '已指派，等待领取', withHistory('独立 QA 可凭该候选的专用凭据领取。'), 'info');
        case 'CLAIMED':
            return fact('qa', '独立 QA', '已领取，等待独立评审', withHistory('等待 Host 核验独立 QA 提交的检查证据。'), 'info');
        case 'REJECTED':
            return fact('qa', '独立 QA', '独立验收未通过',
                withHistory(reviewGaps(bound.review).join('；') || 'Host 已拒绝当前候选的评审。'), 'danger');
        case 'REWORK':
        case 'MANUAL':
            return fact('qa', '独立 QA', '等待重新冻结',
                withHistory('归还控制后，请对新候选重新指派独立 QA。'), 'warn');
        case 'DELIVERED':
            if (qualityDelivered(input) && bound.status === 'CURRENT_MATCH' && bound.review?.status === 'ACCEPTED'
                && bound.review.acceptanceDisposition === 'PASSED' && !bound.gaps.length && !reviewGaps(bound.review).length) {
                return fact('qa', '独立 QA', '独立验收通过',
                    withHistory(`Host 已核验候选 r${input.candidate?.candidateRevision} 的独立评审。`), 'ok');
            }
    }
    if (!bound.review) {
        if (failedWithoutResult(input)) {
            return fact('qa', '独立 QA', '独立验收未提供', withHistory('本次没有候选，也没有关联的验收记录。'), 'unknown');
        }
        return fact('qa', '独立 QA', '待独立验收', withHistory('没有提供当前候选的独立验收记录。'), 'warn');
    }
    const review = bound.review;
    if (bound.status === 'MISMATCH') {
        return fact('qa', '独立 QA', '验收记录待核对',
            withHistory(bound.note ?? 'review 身份与当前候选不匹配；不把该记录当作当前验收。'), 'warn');
    }
    const gaps = [...reviewGaps(review), ...bound.gaps];
    if (review.status === 'PENDING') {
        return fact('qa', '独立 QA', '待独立验收',
            withHistory(gaps.length > 0 ? `required 检查缺口/绑定缺口：${gaps.join('；')}` : '验收记录为 PENDING。'),
            'warn');
    }
    if (review.status === 'STALE') {
        return fact('qa', '独立 QA', '历史验收已失效',
            withHistory(`review r${review.candidateRevision} 为 STALE；不能用于当前候选。`), 'warn');
    }
    if (review.status === 'REJECTED' || review.acceptanceDisposition === null) {
        return fact('qa', '独立 QA', '独立验收未通过',
            withHistory(`review r${review.candidateRevision} 状态 ${review.status}${gaps.length ? `；${gaps.join('；')}` : ''}`),
            'danger');
    }
    if (gaps.length > 0) {
        return fact('qa', '独立 QA', '当前验收记录已关联，依据待核对',
            withHistory(`review r${review.candidateRevision} 已与当前候选/任务/环境核对；${gaps.join('；')}。`),
            'warn');
    }
    return fact('qa', '独立 QA', '当前验收记录已关联',
        withHistory(`review r${review.candidateRevision} · reviewer ${review.reviewerIdentity}；来源/输入绑定未在冻结 Review 中提供。`),
        'warn');
}

function deliveryFact(input: WorkflowViewInput): WorkflowFact {
    const quality = workflowQualityState(input);
    if (qualityDelivered(input)) {
        return fact('delivery', '交付', '已交付',
            `Host 已完成交付，固定候选 r${input.candidate?.candidateRevision}。`, 'ok');
    }
    if (quality) {
        const detail = quality === 'REWORK' || quality === 'MANUAL' ? '等待人工归还控制并重新冻结。'
            : quality === 'REJECTED' ? 'Host 评审未通过，交付已阻断。'
            : quality === 'DELIVERED' ? '候选与工作流终态尚待核对。' : '等待当前固定候选通过 Host 交付门。';
        return fact('delivery', '交付', '待交付', detail, 'warn');
    }
    if (!input.workflow && !input.candidate && !input.review) {
        return fact('delivery', '交付', '交付门未提供',
            '没有 Host 交付门记录；不能由 QA 汇总或页面状态推导。', 'unknown');
    }
    return fact('delivery', '交付', '交付门未提供',
        '当前冻结视图没有 Host 交付门事实；不从“结果已提交”或独立 QA 推导已交付。', 'unknown');
}

function connectionLabel(input: WorkflowViewInput): {label: string; lastKnownAt: string | null} {
    const state = input.connection?.state ?? 'UNKNOWN';
    const label = state === 'CONNECTED' ? '已连接' : state === 'DISCONNECTED' ? '连接中断'
        : '连接状态未提供';
    return {label, lastKnownAt: input.lastKnownAt ?? input.connection?.observedAt ?? null};
}

function attention(input: WorkflowViewInput, facts: WorkflowFact[], state: ExecutionState, stop: StopFacts): AttentionItem[] {
    const result: AttentionItem[] = [];
    const byKey = Object.fromEntries(facts.map(item => [item.key, item]));
    const blockers = [...(input.workflow?.blockers ?? []), ...(input.task?.blockers ?? [])];
    for (const blocker of blockers) {
        const forUser = blocker.owner?.toUpperCase() === 'USER';
        if (taskFailed(input) && blocker.kind === 'INDEPENDENT_QA_REQUIRED' && blocker.scope === 'WORKFLOW') {
            result.push({key: `blocker:${blocker.kind}:${blocker.reference ?? ''}`, label: '工作流要求独立 QA',
                detail: '这是 Host 记录的工作流要求。本次任务结果见下方。', tone: 'warn', forUser: false});
            continue;
        }
        result.push({key: `blocker:${blocker.kind}:${blocker.reference ?? ''}`,
            label: forUser ? '需要你处理' : `阻塞 · ${blocker.kind}`,
            detail: [blocker.scope, blocker.owner ? `责任：${blocker.owner}` : '责任未提供',
                blocker.reference].filter(Boolean).join(' · '),
            tone: forUser ? 'warn' : 'danger', forUser});
    }
    if (input.workflow?.recoveryState === 'MANUAL_REQUIRED') {
        result.push({key: 'recovery', label: '需要人工核对恢复', detail: 'Host 标记 MANUAL_REQUIRED。',
            tone: 'danger', forUser: false});
    }
    if (stop.unresolved) {
        const cancelled = hasCancellationFact(input);
        result.push({key: 'stop',
            label: state === 'ENDED'
                ? `${taskFailed(input) ? '本次任务失败' : '实施已结束'}；${cancelled ? '取消后停止尚未确认' : '停止尚未确认'}`
                : cancelled ? '取消受理后停止尚未确认' : '停止尚未确认',
            detail: `${stop.detail} 本次尝试的终态结果保留；不自动开放接管或新写者。`,
            tone: 'danger', forUser: false});
    }
    if (state === 'EXECUTION_ASSOCIATED') {
        result.push({key: 'start', label: '实际开始待确认',
            detail: '执行轮/run 已关联；冻结契约未提供实际开始事实，Host 开始门尚缺。', tone: 'warn', forUser: false});
    }
    if (state === 'RECEIVING') {
        result.push({key: 'receive', label: '实施情况待确认',
            detail: '当前只记录 RECEIVE 用途；没有可核验执行硬门，不能断言尚未实施。', tone: 'warn', forUser: false});
    }
    if (byKey.host.tone === 'warn' || byKey.host.tone === 'danger') {
        result.push({key: 'host', label: '受理/提交结果待核对', detail: byKey.host.value, tone: 'warn',
            forUser: false});
    }
    if (byKey.native.tone === 'warn' && input.delivery?.nativeEvidence === 'UNKNOWN') {
        result.push({key: 'native', label: '交接投递待核对',
            detail: '无需重复发送；执行事实仍见下方。', tone: 'warn', forUser: false});
    }
    if (input.workflow?.dispatchPaused && input.workflow.activeCount > 0) {
        result.push({key: 'paused', label: '暂停新派发，仍有执行',
            detail: `仍有 ${input.workflow.activeCount} 项执行；暂停不等于停止。`, tone: 'warn', forUser: false});
    }
    if (input.candidate && !input.candidate.complete) {
        result.push({key: 'candidate', label: '候选完整性待核验',
            detail: `候选 r${input.candidate.candidateRevision} 标记为不完整。`, tone: 'warn', forUser: false});
    }
    const bound = reviewBinding(input);
    if (bound.status === 'MISMATCH') {
        result.push({key: 'qa', label: '验收记录待核对',
            detail: bound.note ?? 'review 与当前候选/任务/环境不匹配。', tone: 'warn', forUser: false});
    } else if (input.review?.status === 'PENDING' || reviewGaps(input.review).length > 0) {
        result.push({key: 'qa', label: '独立验收待完成',
            detail: reviewGaps(input.review).length > 0
                ? `required 缺口：${reviewGaps(input.review).join('；')}` : '当前候选尚无独立验收结论。',
            tone: 'warn', forUser: false});
    } else if (bound.status === 'CURRENT_MATCH' && bound.gaps.length > 0) {
        result.push({key: 'qa', label: '验收依据待核对',
            detail: bound.gaps.join('；'), tone: 'warn', forUser: false});
    }
    if ((input.unknownEntities?.length ?? 0) > 0) {
        result.push({key: 'unknown', label: '存在未识别实体',
            detail: '已原样保留，未参与以上事实判断。', tone: 'unknown', forUser: false});
    }
    return result;
}

function hero(input: WorkflowViewInput, state: ExecutionState, facts: WorkflowFact[], rejected: boolean, stop: StopFacts): {title: string; detail: string;
    tone: FactTone} {
    const byKey = Object.fromEntries(facts.map(item => [item.key, item]));
    const quality = workflowQualityState(input);
    if (quality === 'REWORK') {
        return {title: '人工返工中', detail: 'Host 已登记本轮受限返工。完成后归还控制并重新冻结。', tone: 'warn'};
    }
    if (quality === 'MANUAL') {
        return {title: '人工已接管', detail: 'Host 已转交任务工作区控制。完成编辑后可归还并重新冻结。', tone: 'warn'};
    }
    if (qualityDelivered(input)) {
        return {title: '固定候选已交付', detail: byKey.delivery.detail ?? '', tone: 'ok'};
    }
    if (quality) {
        return {title: byKey.qa.value, detail: byKey.qa.detail ?? '', tone: byKey.qa.tone};
    }
    if (state === 'ENDED') {
        const {unresolved, released} = stop;
        if (input.cancelledBeforeExecution) {
            return {title: '工作流已取消；执行未启动', detail: stop.detail, tone: 'neutral'};
        }
        const natural = cancelledAfterNaturalRun(input);
        if (natural) return {title: '运行自然完成；工作流已取消',
            detail: `${cancellationOrder(input, natural)}${stop.detail}`, tone: 'neutral'};
        if (taskFailed(input)) {
            const result = failedWithoutResult(input) ? '本次没有可交付成果。' : '';
            if (executionCompleted(input)) {
                return {title: '执行已完成；本次任务失败',
                    detail: `${input.delivery?.businessAcceptance === 'REJECTED' ? '业务接收已拒绝。' : ''}${result}${stop.detail}`,
                    tone: 'danger'};
            }
            return {title: unresolved ? '本次任务失败；停止尚未确认' : '本次任务失败',
                detail: `${startEvidenceText(rejected)}${result}${stop.detail}`, tone: 'danger'};
        }
        if (stop.at) return {title: '当前运行停止已确认', detail: stop.detail, tone: 'ok'};
        return {title: unresolved ? '实施已结束；停止尚未确认'
                : released ? '实施已结束' : '实施已结束；释放待确认',
            detail: `终态结果保留，不再宣称正在实施。${stop.detail}`,
            tone: unresolved ? 'danger' : 'neutral'};
    }
    if (state === 'STOPPING') {
        const cancelled = hasCancellationFact(input);
        return {title: cancelled ? '取消已受理，停止尚未确认' : '停止尚未确认，仍可能占用',
            detail: cancelled ? '工作流处于 CANCELLING；停止完成仍待独立确认。'
                : '没有取消受理事实；停止可能来自接管、策略或恢复，不宣告停止完成。',
            tone: 'danger'};
    }
    if (input.workflow?.dispatchPaused) {
        const count = input.workflow.activeCount;
        return {title: count > 0 ? `已暂停新派发，仍有 ${count} 项执行` : '已暂停新派发',
            detail: count > 0 ? '暂停新派发不影响这些执行；停止需另行确认。'
                : '当前没有已知活跃执行的 Host 计数。',
            tone: count > 0 ? 'warn' : 'neutral'};
    }
    if (state === 'EXECUTION_ASSOCIATED') {
        const accepted = byKey.business.value === '任务接收已确认';
        const unknownDelivery = input.delivery?.nativeEvidence === 'UNKNOWN';
        return {title: '执行轮已关联，实际开始待确认',
            detail: accepted ? '业务接收已确认；但冻结契约没有实际开始事实，Host 开始门尚缺。'
                : unknownDelivery ? '业务接收仍待回执；交接投递待核对，EXECUTE/runId 只证明轮次关联。'
                    : '业务接收仍待回执；EXECUTE/runId 只证明轮次关联，不能证明实际开始。',
            tone: 'warn'};
    }
    if (state === 'RECEIVING') {
        return {title: '接收核对中，实施情况待确认',
            detail: '当前记录为 RECEIVE 轮；没有可核验执行硬门/实际开始事实，不能承诺尚未实施。',
            tone: 'warn'};
    }
    if (state === 'AWAITING_START') {
        return {title: '已确认接收，实际开始待确认',
            detail: '接收回执已按当前身份核验；没有实际开始事实，执行是否开始仍待 Host 门确认。',
            tone: 'warn'};
    }
    if (state === 'TURN_UNVERIFIED') {
        return {title: '当前轮身份待核对',
            detail: 'turn 与 attempt.currentTurnId/attemptId 不一致；旧轮/迟到轮不当作当前实施。',
            tone: 'unknown'};
    }
    if (byKey.result.value === '结果已提交') {
        return {title: '结果已提交', detail: '结果与接收分别成立；独立验收仍需当前候选的有效结论。',
            tone: 'ok'};
    }
    if (input.delivery?.businessAcceptance === 'ACCEPTED') {
        return {title: '接收记录待核对', detail: 'ACCEPTED 但回执身份不完整；不推出已接收或实施开始。',
            tone: 'warn'};
    }
    if (input.delivery) {
        return {title: input.delivery.nativeEvidence ? '等待任务接收回执' : '等待Worker接任务',
            detail: input.delivery.nativeEvidence ? '原生确认不等于业务接收；等待接收回执。'
                : '系统正在安排接收，无需重复派发。', tone: 'info'};
    }
    if (!input.workflow) {
        return {title: '状态尚未加载完整', detail: '缺少 Workflow 实体；活动数量保持未知，不填 0。', tone: 'unknown'};
    }
    if (input.workflow.lifecycle === 'DRAFT') {
        return {title: '草稿已登记', detail: '工作流处于准备阶段。', tone: 'neutral'};
    }
    return {title: '工作流状态待核对', detail: '可用事实见下；未提供的原因不被补造。', tone: 'unknown'};
}

function nextOwner(input: WorkflowViewInput, state: ExecutionState, stop: StopFacts): string {
    if (input.cancelledBeforeExecution) return '取消已完成';
    switch (workflowQualityState(input)) {
        case 'FROZEN':
        case 'REJECTED': return '工作流管理员';
        case 'ASSIGNED':
        case 'CLAIMED': return '独立 QA';
        case 'REWORK':
        case 'MANUAL': return '当前人工操作者';
        case 'DELIVERED': if (qualityDelivered(input)) return '交付已完成';
    }
    if (taskFailed(input)) {
        if (stop.unresolved) return 'Host 停止证据 / 工作区释放核对';
        return input.task?.blockers.find(blocker => blocker.owner)?.owner ?? '本次任务责任人未提供';
    }
    const ownedBlocker = [...(input.workflow?.blockers ?? []), ...(input.task?.blockers ?? [])]
        .find(blocker => blocker.owner);
    if (ownedBlocker?.owner) return ownedBlocker.owner;
    if (input.workflow?.recoveryState === 'MANUAL_REQUIRED') return '人工恢复核对（Host）';
    if (state === 'ENDED') {
        if (stop.at && !stop.released) return 'Host 工作区释放核对';
        return stop.unresolved
            ? 'Host 结果/交付核对 · 停止/释放证据核对'
            : 'Host 结果 / 交付门核对';
    }
    if (state === 'STOPPING') return 'Host 停止证据 / 工作区释放核对';
    const bound = reviewBinding(input);
    if (bound.status === 'MISMATCH') return '验收记录关联核对（Host）';
    if (input.review?.status === 'PENDING') return '独立验收责任人（身份未提供）';
    if (state === 'EXECUTION_ASSOCIATED' || state === 'AWAITING_START') {
        return input.binding ? `${ROLE[input.binding.role]} · 当前任务` : '当前执行任务（角色未提供）';
    }
    if (input.delivery?.businessAcceptance === 'PENDING') return 'Host 派发 / 任务接收';
    if (input.candidate && !input.review) return '独立验收责任人（未提供）';
    return '下一责任人未提供';
}

export function buildWorkflowViewModel(projected: WorkflowViewInput): WorkflowViewModel {
    // Every surface uses the workspace associated with the selected task and binding generation.
    const input = {...projected, workspace: currentWorkspace(projected),
        review: projected.review ?? projected.qaAssignment?.review};
    const workflow = input.workflow;
    const state = executionState(input);
    const rejected = startRejected(input);
    const stop = stopFacts(input);
    const facts = [
        hostFact(input.submission),
        nativeFact(input.delivery, input.nativeAckAt),
        businessFact(input),
        executionFact(input, state, rejected, stop),
        resultFact(input),
        qaFact(input),
        deliveryFact(input),
    ];
    const activeCount = workflow ? workflow.activeCount : null;
    const paused = workflow?.dispatchPaused ?? false;
    const queueLabel = activeCount === null ? '活动数未知' : `${activeCount} 项执行`;
    const queueDetail = paused
        ? activeCount === null ? '已暂停新派发；执行数量待核对。' : '已暂停新派发；暂停不等于停止。'
        : activeCount === null ? '尚未加载 Workflow 实体，数量不是 0。' : '来自 Host 的完整活动计数。';
    return {
        header: {
            workflowId: workflow?.workflowId ?? null,
            projectId: workflow?.projectId ?? null,
            hostId: workflow?.hostId ?? null,
            lifecycle: workflow ? LIFECYCLE[workflow.lifecycle] : '状态尚未加载完整',
            phase: workflow ? PHASE[workflow.phase] : '阶段未提供',
            displayStatus: workflow?.displayStatus ?? null,
            revision: workflow?.entityRevision ?? null,
        },
        modes: acceptanceModeLabel(input.delivery?.acceptanceMode),
        attention: attention(input, facts, state, stop),
        hero: hero(input, state, facts, rejected, stop),
        nextOwner: nextOwner(input, state, stop),
        connection: connectionLabel(input),
        queue: {paused, activeCount, label: queueLabel, detail: queueDetail},
        facts,
        identities: [
            ...(workflow ? [{kind: 'workflow' as const, id: workflow.workflowId, label: '工作流'}] : []),
            ...(input.task ? [{kind: 'task' as const, id: input.task.taskId, label: '任务'}] : []),
            ...(input.attempt ? [{kind: 'attempt' as const, id: input.attempt.attemptId, label: '尝试'}] : []),
            ...(input.turn?.runId ? [{kind: 'run' as const, id: input.turn.runId, label: 'Run'}] : []),
            ...(input.turn ? [{kind: 'turn' as const, id: input.turn.turnId, label: '轮次'}] : []),
            ...(input.binding?.conversationId ? [{kind: 'conversation' as const,
                id: input.binding.conversationId, label: '原生会话'}] : []),
            ...(workflow ? [{kind: 'host' as const, id: workflow.hostId, label: 'Host'}] : []),
            ...(workflow ? [{kind: 'project' as const, id: workflow.projectId, label: '项目'}] : []),
        ],
        handoff: {
            delivery: input.delivery ?? null,
            deliveryAmbiguous: input.deliveryAmbiguous ?? false,
            bindingRole: input.binding ? ROLE[input.binding.role] : null,
            taskId: input.task?.taskId ?? null,
            acceptanceMode: acceptanceModeLabel(input.delivery?.acceptanceMode),
            queueState: input.delivery ? QUEUE_STATE[input.delivery.queueState] : '未提供',
        },
        detail: {
            workflow,
            task: input.task ?? null,
            attempt: input.attempt ?? null,
            turn: input.turn ?? null,
            startRejected: rejected,
            executionCompleted: executionCompleted(input),
            stopConfirmedAt: stop.at,
            binding: input.binding ?? null,
            profileSnapshot: input.profileSnapshot ?? null,
            workspace: input.workspace,
            delivery: input.delivery ?? null,
            submission: input.submission ?? {state: 'NONE'},
            candidate: input.candidate ?? null,
            historicalCandidate: input.historicalCandidate ?? null,
            review: input.review ?? null,
            historicalReview: input.historicalReview ?? null,
            qaAssignment: input.qaAssignment ?? null,
            budget: input.budget ?? null,
            allowedActions: [
                ...(workflow?.allowedActions ?? []).map(action => ({scope: 'workflow' as const, action})),
                ...(input.task?.allowedActions ?? []).map(action => ({scope: 'task' as const, action})),
            ],
            unknownEntities: input.unknownEntities ?? [],
            reviewGaps: reviewGaps(input.review),
            reviewBinding: reviewBinding(input),
        },
    };
}

export {ROLE as roleLabels, QUEUE_STATE as queueStateLabels, PATH_MODE as pathModeLabels,
    NATIVE_EVIDENCE as nativeEvidenceLabels};
