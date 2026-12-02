import {useEffect, useLayoutEffect, useMemo, useRef, useState, type FormEvent} from 'react';
import {isWorkflowSeq, readWorkflowReadiness, type WorkflowCommand, type WorkflowReadiness} from '../../api/workflow';
import {Icon} from '../Icon';
import {
    createWorkflowCommandController, freezeWorkflowCommand, saveFrozenCommand, workflowActorStorage,
    type FrozenWorkflowCommand, type WorkflowCommandController,
} from './workflow-command.mjs';
import {workflowErrorText} from './workflow-error.mjs';
import {parseWorkflowRoute, validWorkflowId, workflowPath, type Navigate} from './workflow-route';

// V58 intCount uses Java int. Its longCount input is a JSON number, so keep it within
// the browser's consecutive exact integer range. Artifact bytes use V58's decimal Seq.
const MAX_INT_COUNT = 2_147_483_647;
const BUDGET = {
    maxCalls: {label: '调用次数', initial: '10', max: MAX_INT_COUNT},
    maxAttempts: {label: '尝试次数', initial: '5', max: MAX_INT_COUNT},
    maxWallSeconds: {label: '用时（秒）', initial: '3600', max: Number.MAX_SAFE_INTEGER},
    maxTasks: {label: '任务数量', initial: '5', max: MAX_INT_COUNT},
    maxArtifactBytes: {label: '产物大小（字节）', initial: '1000000', max: undefined},
};
type BudgetKey = keyof typeof BUDGET;
type BudgetInputs = Record<BudgetKey, string>;
type CreateCommand = Extract<WorkflowCommand, {type: 'CREATE_WORKFLOW'}>;
const budgetKeys = Object.keys(BUDGET) as BudgetKey[];
const initialBudget = Object.fromEntries(budgetKeys.map(key => [key, BUDGET[key].initial])) as BudgetInputs;

function validBudget(inputs: BudgetInputs): boolean {
    return budgetKeys.every(key => {
        const value = inputs[key];
        if (!isWorkflowSeq(value)) return false;
        return key === 'maxArtifactBytes' || Number(value) <= BUDGET[key].max;
    });
}

function restore(storage: Storage, controller: WorkflowCommandController, key: string, projectId: string) {
    try {
        const raw = storage.getItem(key);
        if (raw === null) return {record: null, blocked: false};
        const {hostId, workflowId, commandId} = JSON.parse(raw);
        if (![hostId, workflowId, commandId].every(value => typeof value === 'string' && validWorkflowId(value))) {
            return {record: null, blocked: true};
        }
        const record = controller.load({hostId, projectId, workflowId}, commandId);
        if (record?.body.type === 'CREATE_WORKFLOW' && record.body.payload.projectId === projectId) {
            return {record, blocked: false};
        }
    } catch {
        // Keep the original key when the saved command cannot be verified.
    }
    return {record: null, blocked: true};
}

export function WorkflowCreate({projectId, actorId, navigate, onCreated}: {
    projectId: string;
    actorId: string;
    navigate: Navigate;
    onCreated: (workflowId: string) => void;
}) {
    const storage = useMemo(() => workflowActorStorage(actorId), [actorId]);
    const controller = useMemo(() => createWorkflowCommandController({storage}), [storage]);
    const key = `create:${projectId}`;
    const [pending, setPending] = useState(() => restore(storage, controller, key, projectId));
    const {record, blocked} = pending;
    const [title, setTitle] = useState('');
    const [scope, setScope] = useState('');
    const [budget, setBudget] = useState(initialBudget);
    const [readiness, setReadiness] = useState<WorkflowReadiness | null>(null);
    const [readFailed, setReadFailed] = useState(false);
    const [attempt, setAttempt] = useState(0);
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState('');
    const active = useRef<AbortController | null>(null);
    const running = useRef(false);
    const titleInput = useRef<HTMLInputElement>(null);
    const formHeading = useRef<HTMLHeadingElement>(null);

    useLayoutEffect(() => {
        (titleInput.current ?? formHeading.current)?.focus({preventScroll: true});
    }, []);

    useEffect(() => {
        const lifetime = new AbortController();
        active.current = lifetime;
        return () => lifetime.abort();
    }, []);

    useEffect(() => {
        const read = new AbortController();
        const signal = AbortSignal.any([read.signal, AbortSignal.timeout(15_000)]);
        void readWorkflowReadiness(signal).then(value => {
            if (!read.signal.aborted) setReadiness(value);
        }).catch(() => {
            if (!read.signal.aborted) setReadFailed(true);
        });
        return () => read.abort();
    }, [attempt]);

    const canCreate = readiness?.capabilities.some(cap => cap.name === 'WORKFLOW_COMMAND_WRITE'
        && cap.featureEnabled) ?? false;
    const sameHost = record?.scope.hostId === readiness?.hostId;
    const receipt = record?.receipt;
    const validForm = Boolean(title.trim() && scope.trim() && title.length <= 4096 && scope.length <= 4096
        && validBudget(budget));

    function reread() {
        setReadFailed(false);
        setReadiness(null);
        setAttempt(value => value + 1);
    }

    function current(signal: AbortSignal) {
        const route = parseWorkflowRoute(window.location.pathname + window.location.search);
        return !signal.aborted && route?.projectId === projectId && route.creating;
    }

    async function perform(work: (signal: AbortSignal) => Promise<FrozenWorkflowCommand>) {
        const signal = active.current?.signal;
        if (!signal || running.current || !current(signal)) return;
        running.current = true;
        setBusy(true);
        setError('');
        try {
            const next = await work(AbortSignal.any([signal, AbortSignal.timeout(15_000)]));
            if (!current(signal)) return;
            setPending({record: next, blocked: false});
            if (next.receipt) {
                try { storage.removeItem(key); } catch { /* The matching Host receipt still proves creation. */ }
                onCreated(next.receipt.workflowId);
            } else {
                setError(next.lastError?.reasonCode ? workflowErrorText(next.lastError, {hasRetainedRecord: true})
                    : '尚未收到有效的 Host 回执。已保留本次提交，请核对回执或重试原提交。');
            }
        } catch {
            if (current(signal)) setError('无法保存或读取浏览器中的提交记录。请检查浏览器存储后重试。');
        } finally {
            running.current = false;
            if (current(signal)) setBusy(false);
        }
    }

    function submit(event: FormEvent<HTMLFormElement>) {
        event.preventDefault();
        if (!readiness || !canCreate || !validForm || record || blocked || running.current) return;
        const {hostId} = readiness;
        void perform(async signal => {
            const workflowId = crypto.randomUUID();
            const commandId = crypto.randomUUID();
            const command: CreateCommand = {
                schemaVersion: 1, commandId, expectedEntityRevision: '0', type: 'CREATE_WORKFLOW',
                payload: {projectId, title: title.trim(), authorization: {
                    goalLineageId: crypto.randomUUID(), authorizationGrantId: crypto.randomUUID(),
                    budgetScopeId: crypto.randomUUID(), approvedScope: scope.trim(),
                    maxCalls: Number(budget.maxCalls), maxAttempts: Number(budget.maxAttempts),
                    maxWallSeconds: Number(budget.maxWallSeconds), maxTasks: Number(budget.maxTasks),
                    maxArtifactBytes: budget.maxArtifactBytes, maxContextTokens: null, maxCost: null, currency: null,
                }},
            };
            const target = {hostId, projectId, workflowId};
            const frozen = await freezeWorkflowCommand(target, command);
            signal.throwIfAborted();
            if (!current(signal)) return frozen;
            // Both the frozen body and its project index must exist before the first POST.
            saveFrozenCommand(storage, frozen);
            storage.setItem(key, JSON.stringify({hostId, workflowId, commandId}));
            setPending({record: frozen, blocked: false});
            return controller.replay(target, commandId, {signal});
        });
    }

    function readOrRetry(retry: boolean) {
        if (!record || !sameHost || (retry && !canCreate)) return;
        void perform(signal => retry ? controller.replay(record.scope, record.commandId, {signal})
            : controller.reconcile(record.scope, record.commandId, {signal}));
    }

    function clearReceipt() {
        try {
            storage.removeItem(key);
            setPending({record: null, blocked: false});
            setTitle('');
            setScope('');
            setBudget(initialBudget);
        } catch {
            setError('无法更新浏览器中的提交记录。');
        }
    }

    return <section id="wf-create" className="wf-create wf-commands" aria-labelledby="wf-create-title">
        <h1 id="wf-create-title" tabIndex={-1} ref={formHeading}>新建工作流</h1>
        <p>在当前项目登记草稿。执行需要在详情中另行准备和激活。</p>
        {readFailed ? <div className="wf-route-actions">
            <p role="alert">无法读取 Host 的工作流能力。</p>
            <button className="wf-button" type="button" onClick={reread}>重新读取 Host 能力</button>
        </div> : !readiness ? <p role="status">正在读取 Host 能力…</p>
            : !canCreate && <p role="status">此 Host 尚未启用工作流写入。</p>}
        {blocked && <p role="alert">无法读取浏览器中的上次提交记录。请保留原标签页数据，核对后再新建。</p>}
        {record ? <div className="wf-command-result">
            {record.body.type === 'CREATE_WORKFLOW' && <p>本次草稿：{record.body.payload.title}</p>}
            {receipt ? <div className="wf-route-actions">
                <a className="wf-button" href={workflowPath(receipt.projectId, receipt.workflowId)} onClick={navigate}>查看已创建草稿</a>
                <button className="wf-button" type="button" onClick={clearReceipt}>继续新建</button>
            </div> : <>
                {readiness && !sameHost && <div className="wf-route-actions">
                    <p role="alert">当前 Host 与原提交不一致，请在原 Host 核对。</p>
                    <button className="wf-button" type="button" onClick={reread}>重新读取 Host 能力</button>
                </div>}
                <div className="wf-route-actions">
                    <button className="wf-button" type="button" onClick={() => readOrRetry(false)} disabled={busy || !sameHost}>核对回执</button>
                    <button className="wf-button" type="button" onClick={() => readOrRetry(true)} disabled={busy || !sameHost || !canCreate}>重试原提交</button>
                </div>
            </>}
        </div> : <form className="wf-lookup" onSubmit={submit}>
            <fieldset className="wf-create-fields" aria-label="草稿内容" disabled={busy || blocked}>
                <label>标题<input ref={titleInput} value={title} onChange={event => setTitle(event.target.value)} maxLength={4096} required/></label>
                <label>目标与授权范围<textarea value={scope} onChange={event => setScope(event.target.value)}
                    maxLength={4096} required/></label>
                <fieldset className="wf-create-budget">
                    <legend>初始预算上限</legend>
                    <div className="wf-budget-inputs">
                        {budgetKeys.map(field => <label key={field}>{BUDGET[field].label}
                            <input type={field === 'maxArtifactBytes' ? 'text' : 'number'}
                                inputMode="numeric" min={0} max={BUDGET[field].max} step={1} required
                                value={budget[field]} onChange={event => setBudget({...budget, [field]: event.target.value})}/>
                        </label>)}
                    </div>
                </fieldset>
            </fieldset>
            <button className="wf-button wf-create-submit" type="submit" disabled={busy || blocked || !validForm || !canCreate}>
                <Icon name="plus" size={15}/>新建工作流
            </button>
        </form>}
        {busy && <p role="status">正在等待 Host 回执…</p>}
        {error && <p role="alert">{error}</p>}
    </section>;
}
