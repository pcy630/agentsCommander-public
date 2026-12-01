import {useEffect, useRef, useState, type FormEvent} from 'react';
import {HttpError} from '../../api/client';
import {conversationSnapshot, getRun, type Run} from '../../api/core';
import {readWorkflowReadiness, WorkflowReadError, type WorkflowReadiness} from '../../api/workflow';
import {readCandidateQa, type WorkflowQaAssignment} from '../../api/workflow-candidate';
import {WorkflowView} from './WorkflowView';
import {WorkflowCommands} from './WorkflowCommands';
import {createWorkflowTailer} from './workflow-tailer.mjs';
import {projectionEntities, type WorkflowEvent, type WorkflowProjectionState, type WorkflowSnapshotEntity} from './workflow-projection.mjs';
import {knownWorkflowId, validWorkflowId, workflowAnswerPath, workflowPath, type Navigate, type WorkflowRoute} from './workflow-route';
import {answerableWorkflowDecisions} from './workflow-answer';
import {acceptedReceipt, currentWorkspace, scopedExecutionRun, terminalRunOutcome, workflowQualityState,
    type HostSubmission, type WorkflowViewInput} from './workflow-view-model';
import {workflowMessageQueue} from './workflow-message-queue';
import {observedCancellation, observedNativeAck, observedNoMessageCancellation, readWorkflowEvidence} from './workflow-evidence';
import {WorkflowResultFiles} from './WorkflowResultFiles';
import {WorkflowCandidate} from './WorkflowCandidate';
import {ChangesPanel} from '../ChangesPanel';

export function WorkflowPage({route, actorId, navigate, open}: {
    route: WorkflowRoute;
    actorId: string;
    navigate: Navigate;
    open: (path: string) => void;
}) {
    const {projectId, workflowId} = route;
    const title = useRef<HTMLHeadingElement>(null);
    const [input, setInput] = useState('');
    const [inputError, setInputError] = useState('');
    useEffect(() => { title.current?.focus({preventScroll: true}); }, [projectId, workflowId]);

    function openKnown(event: FormEvent) {
        event.preventDefault();
        const id = knownWorkflowId(input, projectId);
        if (!id) {
            setInputError('请输入当前项目的工作流 UUID 或此 Host 的工作流链接。');
            return;
        }
        setInput('');
        setInputError('');
        open(workflowPath(projectId, id));
    }

    const validProject = validWorkflowId(projectId);
    return <div className="workflow-page">
        <section className="workflow-view wf-route-bar" aria-labelledby="workflow-route-title">
            <nav aria-label="工作流导航">
                <a className="wf-button" href="/" onClick={navigate}>返回项目与会话</a>
            </nav>
            <h1 id="workflow-route-title" tabIndex={-1} ref={title}>{workflowId ? '工作流' : '打开工作流'}</h1>
            <dl className="wf-route-ids">
                <div><dt>项目</dt><dd>{projectId}</dd></div>
                {workflowId && <div><dt>工作流</dt><dd>{workflowId}</dd></div>}
            </dl>
            {validProject && <form className="wf-lookup" onSubmit={openKnown}>
                <label htmlFor="known-workflow">已知工作流 ID 或链接</label>
                <div className="wf-route-actions">
                    <input id="known-workflow" value={input} onChange={event => {
                        setInput(event.target.value);
                        setInputError('');
                    }} aria-describedby="workflow-source" autoComplete="off" spellCheck={false} required/>
                    <button className="wf-button" type="submit">打开工作流</button>
                </div>
                <p id="workflow-source">使用 Host 创建回执中的工作流 ID，或项目成员共享的链接。此 Host 未提供项目工作流列表。</p>
                {inputError && <p role="alert">{inputError}</p>}
            </form>}
            {(!validProject || (workflowId && !validWorkflowId(workflowId))) &&
                <p role="alert">工作流链接中的标识格式无效。</p>}
        </section>
        {validProject && workflowId && validWorkflowId(workflowId) &&
            <WorkflowObject key={`${actorId}/${projectId}/${workflowId}`} projectId={projectId}
                            workflowId={workflowId} actorId={actorId} navigate={navigate}/>}
    </div>;
}

function WorkflowObject({projectId, workflowId, actorId, navigate}: {
    projectId: string; workflowId: string; actorId: string; navigate: Navigate;
}) {
    const [readiness, setReadiness] = useState<WorkflowReadiness | null>(null);
    const [projection, setProjection] = useState<WorkflowProjectionState | null>(null);
    const [lastSync, setLastSync] = useState<string | null>(null);
    const [error, setError] = useState<unknown>(null);
    const [attempt, setAttempt] = useState(0);
    const [taskId, setTaskId] = useState('');
    const [submission, setSubmission] = useState<HostSubmission>();
    const [runEvidence, setRunEvidence] = useState<{key: string; run: Run} | null>(null);
    const [historyEvidence, setHistoryEvidence] = useState<{key: string; events: WorkflowEvent[]} | null>(null);
    const [changesKey, setChangesKey] = useState<string | null>(null);
    const [qaEvidence, setQaEvidence] = useState<{key: string; assignment: WorkflowQaAssignment} | null>(null);
    const [answerEvidence, setAnswerEvidence] = useState<{key: string; decisions: string[] | null} | null>(null);
    const [online, setOnline] = useState(() => navigator.onLine);
    const retained = useRef<WorkflowProjectionState | null>(null);

    useEffect(() => {
        const update = () => setOnline(navigator.onLine);
        window.addEventListener('online', update);
        window.addEventListener('offline', update);
        return () => {
            window.removeEventListener('online', update);
            window.removeEventListener('offline', update);
        };
    }, []);

    useEffect(() => {
        const controller = new AbortController();
        const {signal} = controller;
        void readWorkflowReadiness(signal).then(value => {
            if (signal.aborted) return;
            if (retained.current && retained.current.scope.hostId !== value.hostId) {
                retained.current = null;
                setProjection(null);
                setLastSync(null);
                setSubmission(undefined);
            }
            setReadiness(value);
        }).catch(cause => { if (!signal.aborted) setError(cause); });
        return () => controller.abort();
    }, [attempt]);

    useEffect(() => {
        if (!readiness) return;
        const scope = {hostId: readiness.hostId, projectId, workflowId};
        const tailer = createWorkflowTailer({
            publish: state => setProjection(state),
            onSync: () => {
                setLastSync(new Date().toISOString());
                setError(null);
            },
            onError: setError,
        });
        tailer.follow(scope, retained.current);
        return () => {
            retained.current = tailer.current();
            tailer.stop();
        };
    }, [readiness, projectId, workflowId]);

    const status = error instanceof WorkflowReadError || error instanceof HttpError ? error.status : null;
    const hidden = status === 401 || status === 403 || status === 404;
    const entities = projection ? projectionEntities(projection) : [];
    const tasks = values(entities, 'TASK').filter(value => value.workflowId === workflowId);
    const task = tasks.find(value => value.taskId === taskId) ?? tasks[0] ?? null;
    const input = projection?.snapshotComplete && projection.scope.hostId === readiness?.hostId && !hidden
        ? overview(projection, entities, task) : null;
    const syncProblem = Boolean(error || projection?.needsUpgrade || projection?.needsSnapshot);
    const {workflow, attempt: taskAttempt, turn, binding} = input ?? {};
    const runId = turn?.runId;
    const conversationId = binding?.conversationId;
    const outcome = input ? terminalRunOutcome(input) : null;
    const cancelled = workflow?.lifecycle === 'ENDED' && workflow.outcome === 'CANCELLED';
    // Resolve only the current execution turn in this workflow. Other turns sharing its run ID make
    // attribution ambiguous. The run response must also agree with the route project and binding.
    const turnKey = online && !syncProblem && workflow && taskAttempt && runId && conversationId
        && (turn.turnPurpose === 'EXECUTE' || turn.turnPurpose === 'RECEIVE_AND_EXECUTE')
        && values(entities, 'TURN').filter(value => value.runId === runId).length === 1
        ? JSON.stringify([workflow.hostId, workflowId, task?.taskId, taskAttempt.attemptId, turn.turnId,
            binding.bindingId, binding.generation, runId, conversationId, attempt]) : null;
    const runKey = (outcome || cancelled || taskAttempt?.resultId) && turnKey
        ? `${turnKey}/${outcome ?? ''}/${cancelled}/${taskAttempt?.resultId ?? ''}` : null;
    const workspace = input && online && !syncProblem ? currentWorkspace(input) : null;
    const workspaceKey = workspace && conversationId && workflow
        ? JSON.stringify([workflow.hostId, workflowId, conversationId, binding?.bindingId, binding?.generation,
            workspace.workspaceId, workspace.executionContextId, workspace.actualCwd, workspace.baseRevision]) : null;
    const delivery = input?.delivery;
    // A cold snapshot can retain an ACK/outcome while its original event predates the live cursor.
    const historyKey = input && projection && online && !syncProblem && (cancelled || delivery?.nativeEvidence === 'NATIVE_ACK')
        ? JSON.stringify([projection.scopeKey, attempt, cancelled ? [projection.snapshotId, projection.eventCursor] : null,
            delivery?.queueItemId, delivery?.dispatchId,
            delivery?.targetTurnId, delivery?.messageRevision, delivery?.nativeEvidence]) : null;
    useEffect(() => {
        if (!historyKey || !readiness) return;
        const controller = new AbortController();
        const {signal} = controller;
        const scope = {hostId: readiness.hostId, projectId, workflowId};
        void readWorkflowEvidence(scope, signal).then(events => {
            if (!signal.aborted) setHistoryEvidence({key: historyKey, events});
        }).catch(() => { if (!signal.aborted) setHistoryEvidence({key: historyKey, events: []}); });
        return () => controller.abort();
    }, [historyKey, readiness, projectId, workflowId]);
    const answerKey = input && workflow?.lifecycle === 'ACTIVE' && task?.lifecycle === 'ACTIVE'
        && taskAttempt?.lifecycle === 'ACTIVE' && currentWorkspace(input)?.state !== 'STOP_UNCONFIRMED' ? turnKey : null;
    useEffect(() => {
        setAnswerEvidence(null);
        if (!answerKey || !runId || !conversationId) return;
        const key = answerKey;
        const controller = new AbortController();
        const {signal} = controller;
        const target = {projectId, conversationId, runId};
        let reading = false;
        async function read() {
            if (signal.aborted || reading) return;
            reading = true;
            try {
                const snapshot = await conversationSnapshot(target.conversationId, 50, signal);
                if (!signal.aborted) setAnswerEvidence({key, decisions: answerableWorkflowDecisions(snapshot, target)});
            } catch {
                if (!signal.aborted) setAnswerEvidence({key, decisions: null});
            } finally {
                reading = false;
            }
        }
        void read();
        const interval = setInterval(() => void read(), 4000);
        return () => { clearInterval(interval); controller.abort(); };
    }, [answerKey, projectId, conversationId, runId]);
    const answer = answerKey && answerEvidence?.key === answerKey ? answerEvidence : null;
    // The run and Workflow may settle independently. A release can justify rereading the same
    // run record, while a duplicate terminal event leaves this evidence key unchanged.
    const released = workspace?.state === 'RELEASED';
    useEffect(() => {
        setRunEvidence(existing => existing?.key === runKey ? existing : null);
        if (!runKey || !runId || !conversationId) return;
        const controller = new AbortController();
        const {signal} = controller;
        void getRun(runId, signal).then(run => {
            if (signal.aborted) return;
            setRunEvidence(run?.runId === runId && run.projectId === projectId && run.conversationId === conversationId
                ? {key: runKey, run} : null);
        }).catch(() => {
            // Snapshot facts stay visible when the optional run record is unavailable.
            if (!signal.aborted) setRunEvidence(null);
        });
        return () => controller.abort();
    }, [runKey, runId, projectId, conversationId, released]);
    const executionRun = runEvidence?.key === runKey ? runEvidence.run : null;
    const completedRun = input && scopedExecutionRun({...input, executionRun})?.endReason === 'COMPLETED';
    const resultId = completedRun && released && input && taskAttempt?.outcome === 'COMPLETED'
        && taskAttempt.resultId && delivery?.targetTurnId === turn?.turnId
        && delivery?.evidenceRef === `workflow-result:${taskAttempt.resultId}`
        && acceptedReceipt({...input, workspace}) ? taskAttempt.resultId : null;
    const candidate = input?.candidate;
    const candidateKey = candidate ? JSON.stringify([candidate.resultId, candidate.candidateRevision,
        candidate.manifestDigest, candidate.environmentDigest, candidate.executionContextId]) : null;
    const readGates = workflow?.allowedActions.filter(action => action.action === 'READ_CANDIDATE') ?? [];
    const readGate = readGates.length === 1 ? readGates[0] : null;
    const canReadCandidate = online && !syncProblem && Boolean(lastSync) && Boolean(readGate?.enabled
        && readGate.expectedEntityRevision === workflow?.entityRevision);
    const quality = input ? workflowQualityState(input) : null;
    const qaKey = canReadCandidate && candidateKey && (quality === 'ASSIGNED' || quality === 'CLAIMED'
        || quality === 'REJECTED' || quality === 'DELIVERED')
        ? JSON.stringify([projection?.scopeKey, candidateKey, workflow?.entityRevision, quality]) : null;
    const qaScope = projection?.scope;
    const qaRevision = workflow?.entityRevision;
    useEffect(() => {
        if (!qaKey || !qaScope || !candidate) return;
        const controller = new AbortController();
        const {signal} = controller;
        void readCandidateQa(qaScope, candidate, signal).then(assignment => {
            if (!signal.aborted && assignment.status === quality && assignment.workflowRevision === qaRevision) {
                setQaEvidence({key: qaKey, assignment});
            }
        }).catch(() => {
            if (!signal.aborted) setQaEvidence(null);
        });
        return () => controller.abort();
    }, [qaKey, qaScope, candidate, qaRevision, quality]);
    const qaAssignment = qaKey && qaEvidence?.key === qaKey ? qaEvidence.assignment : null;
    const events = historyEvidence?.key === historyKey ? historyEvidence.events : [];
    const cancellationObservedAt = input ? observedCancellation(input, events) : null;
    const timestamp = lastSync;
    const issue = status === 403 || status === 401 ? '当前身份无权读取此工作流。'
        : status === 404 ? '该项目下找不到此工作流，或当前身份无法查看。'
        : projection?.needsUpgrade ? '工作流包含当前页面无法识别的记录。'
        : error || projection?.needsSnapshot ? '工作流同步失败，正在等待重新连接。'
        : null;

    return <>
        <section className="workflow-view wf-sync" aria-label="工作流同步">
            {issue ? <p role="alert">{issue} {status && `(HTTP ${status})`}</p>
                : <p role="status">{input ? '已连接 Host' : '正在读取工作流…'}</p>}
            {!hidden && timestamp && <p>最后成功同步 <time dateTime={timestamp}>{new Date(timestamp).toLocaleString()}</time></p>}
            {issue && <button className="wf-button" type="button" onClick={() => setAttempt(value => value + 1)}>重试读取</button>}
            {readiness && <p>执行资格：{readiness.capabilities.find(cap => cap.name === 'WORKFLOW_COMMAND_WRITE')?.qualification ?? '未知'}</p>}
        </section>
        {input && readiness && projection && <WorkflowView pendingAnswers={answer && conversationId && runId
            ? answer.decisions?.map(decisionId => ({
                href: workflowAnswerPath({projectId, conversationId, runId, decisionId}), decisionId,
            })) ?? null : undefined} navigate={navigate} messages={workflowMessageQueue(
            projection.scope, values(entities, 'DELIVERY'), submission)} input={{
            ...input,
            submission,
            executionRun,
            qaAssignment,
            nativeAckAt: observedNativeAck(input, events),
            cancellationObservedAt,
            cancelledBeforeExecution: input.cancelledBeforeExecution
                || (input.checkNoMessageHistory && observedNoMessageCancellation(input, events, projection.eventCursor)),
            connection: {state: !online || syncProblem ? 'DISCONNECTED' : 'CONNECTED', observedAt: timestamp},
        }} mode="host">
            {tasks.length > 1 && <label className="wf-lookup">当前任务
                <select value={task?.taskId ?? ''} onChange={event => setTaskId(event.target.value)}>
                    {tasks.map(item => <option key={item.taskId} value={item.taskId}>{item.taskId}</option>)}
                </select>
            </label>}
            {workspace && <section className="wf-progress" aria-label="任务工作区">
                <h2>任务工作区</h2>
                <p className="wf-wrap">基准提交 {workspace.baseRevision}</p>
                <p>任务目录由批准的基准提交准备。注册项目中的未提交修改及未跟踪文件留在原项目。</p>
                {(quality === 'REWORK' || quality === 'MANUAL') &&
                    <p className="wf-wrap">人工编辑目录 <code>{workspace.actualCwd}</code></p>}
                {workspaceKey && <button type="button" className="wf-button" onClick={() => setChangesKey(workspaceKey)}>查看任务工作区文件与变更</button>}
                {workspaceKey && conversationId && changesKey === workspaceKey && <ChangesPanel key={workspaceKey} revision={Number(workspace.entityRevision)}
                    directoryKind="managed" canonicalDirectory={workspace.actualCwd} baseRevision={workspace.baseRevision}
                    conversationId={conversationId} onClose={() => setChangesKey(null)}/>}
            </section>}
            {cancelled && <p className="wf-muted">{cancellationObservedAt
                ? <>Host 首次发布取消生效状态 <time dateTime={cancellationObservedAt}>{new Date(cancellationObservedAt).toLocaleString()}</time></>
                : '取消生效的公开观察时刻待核对。'}</p>}
            <WorkflowCommands key={projection.scope.hostId} actorId={actorId} scope={projection.scope} input={input}
                              ready={readiness} connected={online && !syncProblem && Boolean(timestamp)}
                              onSubmission={setSubmission} navigate={navigate}/>
            {candidate && <WorkflowCandidate key={`${projection.scopeKey}/${candidateKey}`}
                scope={projection.scope} candidate={candidate} canRead={canReadCandidate}/>}
            {resultId && runId && conversationId && <WorkflowResultFiles key={`${turnKey}/${workspaceKey}/${resultId}`}
                resultId={resultId} runId={runId} conversationId={conversationId}/>}
        </WorkflowView>}
    </>;
}

function values<K extends WorkflowSnapshotEntity['kind']>(entities: WorkflowSnapshotEntity[], kind: K) {
    type Entity = Extract<WorkflowSnapshotEntity, {kind: K}>;
    return entities.filter((entity): entity is Entity => entity.kind === kind).map(entity => entity.value) as Entity['value'][];
}

function overview(state: WorkflowProjectionState, entities: WorkflowSnapshotEntity[],
                  task: WorkflowViewInput['task']): WorkflowViewInput & {checkNoMessageHistory: boolean} {
    const {workflowId, hostId, projectId} = state.scope;
    const workflow = values(entities, 'WORKFLOW').find(value => value.workflowId === workflowId
        && value.projectId === projectId && value.hostId === hostId);
    const attempt = values(entities, 'ATTEMPT').find(value => value.attemptId === task?.currentAttemptId
        && value.taskId === task.taskId);
    const binding = values(entities, 'BINDING').find(value => value.bindingId === attempt?.bindingId
        && value.generation === attempt.bindingGeneration);
    const turn = values(entities, 'TURN').find(value => value.turnId === attempt?.currentTurnId
        && value.attemptId === attempt.attemptId);
    const profile = values(entities, 'PROFILE').find(value => value.profileSnapshotId === binding?.profileSnapshotId);
    const workspace = values(entities, 'WORKSPACE').find(value => value.workspaceId === binding?.workspaceId);
    const candidates = values(entities, 'CANDIDATE').filter(value => value.resultId === attempt?.resultId
        && value.attemptId === attempt.attemptId && value.taskId === task?.taskId)
        .sort((left, right) => compareRevision(right.candidateRevision, left.candidateRevision));
    const [currentCandidate, historicalCandidate] = candidates;
    const reviews = values(entities, 'REVIEW').filter(value => value.resultId === attempt?.resultId
        && value.reviewTargetTaskId === task?.taskId);
    const currentReview = (value: WorkflowViewInput['review']) => value?.candidateRevision === currentCandidate?.candidateRevision
        && value?.status !== 'STALE' && !['FROZEN', 'REWORK', 'MANUAL'].includes(workflow?.displayStatus ?? '');
    const currentReviews = reviews.filter(currentReview);
    const review = currentReviews.length === 1 ? currentReviews[0] : null;
    const historicalReview = reviews.filter(value => !currentReview(value))
        .sort((left, right) => compareRevision(right.candidateRevision, left.candidateRevision))[0];
    const receipt = attempt?.acceptanceReceipt;
    const allDeliveries = values(entities, 'DELIVERY');
    const deliveries = workflow ? allDeliveries.filter(value => receipt
        ? receipt.taskId === task?.taskId && receipt.attemptId === attempt.attemptId
            && value.messageId === receipt.messageId && value.messageRevision === receipt.messageRevision
        // A rejected delivery has no receipt. An exact current turn link can still identify it.
        : Boolean(turn && value.targetTurnId === turn.turnId)) : [];
    // The unclaimed cancellation slot is positive Host evidence. Zero activity or missing turn
    // data alone cannot establish that the workflow never ran.
    const cancelledWithoutRunRecords = state.snapshotComplete && !state.needsSnapshot && !state.needsUpgrade
        && workflow?.lifecycle === 'ENDED' && workflow.outcome === 'CANCELLED'
        && workflow.activeCount === 0 && workflow.recoveryState === 'NONE'
        && task?.lifecycle === 'ENDED' && task.outcome === 'CANCELLED'
        && attempt?.lifecycle === 'ENDED' && attempt.outcome === 'CANCELLED'
        && attempt.currentTurnId === null && attempt.resultId === null && attempt.acceptanceReceipt === null
        && binding?.conversationId === null
        && values(entities, 'TASK').length === 1 && values(entities, 'ATTEMPT').length === 1
        && values(entities, 'BINDING').length === 1 && values(entities, 'TURN').length === 0
        && values(entities, 'CANDIDATE').length === 0 && values(entities, 'WORKSPACE').every(value => value.state === 'RELEASED');
    const cancelledBeforeExecution = cancelledWithoutRunRecords && allDeliveries.length > 0
        && allDeliveries.every(value => value.queueState === 'EXPIRED'
            && value.dispatchPhase === 'NOT_CLAIMED' && value.fallbackReason === 'WORKFLOW_CANCELLED'
            && value.dispatchId === null && value.actualPath === null && value.targetTurnId === null
            && value.nativeEvidence === null && value.acceptanceReceipt === null && value.sendStartedAt === null
            && value.businessAcceptance === 'REJECTED'
            && (value.workflowId === undefined || value.workflowId === workflowId)
            && (value.hostId === undefined || value.hostId === hostId)
            && (value.projectId === undefined || value.projectId === projectId));
    return {
        workflow: workflow ?? null, task, attempt, binding, turn, profileSnapshot: profile, workspace,
        candidate: currentCandidate, historicalCandidate, review, historicalReview,
        delivery: deliveries.length === 1 ? deliveries[0] : null,
        deliveryAmbiguous: deliveries.length > 1,
        cancelledBeforeExecution,
        checkNoMessageHistory: cancelledWithoutRunRecords && allDeliveries.length === 0,
        unknownEntities: state.uninterpreted.map(fact => ({kind: fact.source, value: fact.entity ?? fact.event})),
    };
}

function compareRevision(left: string, right: string): number {
    return BigInt(left) < BigInt(right) ? -1 : BigInt(left) > BigInt(right) ? 1 : 0;
}
