import {useEffect, useMemo, useRef, useState, type FormEvent, type KeyboardEvent} from 'react';
import type {WorkflowCommand, WorkflowReadiness, WorkflowScope} from '../../api/workflow';
import {createWorkflowCommandController, type FrozenWorkflowCommand} from './workflow-command.mjs';
import {workflowErrorText} from './workflow-error.mjs';
import {validWorkflowId, workflowPath, type Navigate} from './workflow-route';
import type {HostSubmission, WorkflowViewInput} from './workflow-view-model';

const ACTIONS = {
    POST_MESSAGE: '发送消息',
    PAUSE_DISPATCH: '请求暂停派发',
    RESUME_DISPATCH: '请求恢复派发',
    CANCEL_WORKFLOW: '请求取消工作流',
    REPORT_RESULT: '发布固定候选',
    ASSIGN_QA: '指派独立 QA',
    REQUEST_REWORK: '请求返工',
    TAKE_OVER: '人工接管',
    RETURN_CONTROL: '归还控制并重新冻结',
} as const;
type Action = keyof typeof ACTIONS;
type Draft = {text: string; start: number; end: number};
type Ledger = {action?: Action; drafts: Partial<Record<Action, Draft>>; commandId?: string; seenReceipt?: string};
const EMPTY = {text: '', start: 0, end: 0};
const SHA256 = /^sha256:[a-f0-9]{64}$/;
const MAX_QA_ASSIGNMENT_AGE_MS = 7 * 24 * 60 * 60 * 1000;

function AssignmentFields({disabled}: {disabled: boolean}) {
    return <fieldset className="wf-lookup wf-assignment" disabled={disabled}>
        <legend>独立 QA 指派</legend>
        <p>请独立 QA 提供凭据承诺及其环境摘要。指派后，将工作流与候选标识交给独立 QA 领取。</p>
        <label>QA 凭据承诺
            <input type="text" name="credentialDigest" autoComplete="off" spellCheck={false}
                   placeholder="sha256:…" maxLength={71} required/>
        </label>
        <label>QA 环境摘要
            <input type="text" name="environmentDigest" autoComplete="off" spellCheck={false}
                   placeholder="sha256:…" maxLength={71} required/>
        </label>
        <label>指派到期时间（本地时区，最长 7 天）
            <input type="datetime-local" name="expiresAt" required/>
        </label>
    </fieldset>;
}

function actorStorage(actorId: string): Storage {
    const prefix = `workflow-ui:${actorId}:`;
    const prefixKey = (key: string) => prefix + key;
    // The controller uses keyed access only. This adapter keeps receipts and drafts scoped to the signed-in actor.
    return {
        getItem: key => window.sessionStorage.getItem(prefixKey(key)),
        setItem: (key, value) => window.sessionStorage.setItem(prefixKey(key), value),
        removeItem: key => window.sessionStorage.removeItem(prefixKey(key)),
        clear: () => { throw new Error('Scoped storage requires a key'); },
        key: () => null,
        length: 0,
    };
}

export function WorkflowCommands({actorId, scope, input, ready, connected, onSubmission, navigate}: {
    actorId: string;
    scope: WorkflowScope;
    input: WorkflowViewInput;
    ready: WorkflowReadiness;
    connected: boolean;
    onSubmission: (submission: HostSubmission) => void;
    navigate: Navigate;
}) {
    const storage = useMemo(() => actorStorage(actorId), [actorId]);
    const controller = useMemo(() => createWorkflowCommandController({storage}), [storage]);
    const key = `draft:${scope.hostId}:${scope.projectId}:${scope.workflowId}`;
    const [ledger, setLedger] = useState<Ledger>(() => {
        try { return JSON.parse(storage.getItem(key) ?? 'null') ?? {drafts: {}}; }
        catch { return {drafts: {}}; }
    });
    const ledgerRef = useRef(ledger);
    const [record, setRecord] = useState<FrozenWorkflowCommand | null>(null);
    const [error, setError] = useState('');
    const [busy, setBusy] = useState(false);
    const [checked, setChecked] = useState(false);
    const running = useRef(false);
    const composing = useRef(false);
    const confirmingComposition = useRef(false);
    const lifetime = useRef<AbortController | null>(null);
    const textarea = useRef<HTMLTextAreaElement>(null);

    function remember(next: Ledger): boolean {
        ledgerRef.current = next;
        setLedger(next);
        try {
            storage.setItem(key, JSON.stringify(next));
            return true;
        } catch {
            setError('无法保存浏览器中的草稿或命令标识。请检查浏览器存储。');
            return false;
        }
    }

    function apply(next: FrozenWorkflowCommand) {
        setRecord(next);
        if (next.receipt) onSubmission({state: 'PERSISTED', receipt: next.receipt});
        else onSubmission({state: 'UNKNOWN', commandId: next.commandId});
        if (next.status !== 'RECEIPT') return;
        const type = next.commandType as Action;
        const text = 'text' in next.body.payload ? next.body.payload.text
            : 'reason' in next.body.payload ? next.body.payload.reason : undefined;
        const current = ledgerRef.current;
        if (current.commandId !== next.commandId || current.seenReceipt === next.commandId) return;
        const drafts = current.drafts[type]?.text === text ? {...current.drafts, [type]: EMPTY} : current.drafts;
        remember({...current, drafts, seenReceipt: next.commandId});
    }

    async function perform(work: (signal: AbortSignal) => Promise<FrozenWorkflowCommand>, failure: string,
                           queried = false) {
        const signal = lifetime.current?.signal;
        if (running.current || !signal || signal.aborted) return;
        running.current = true;
        setBusy(true);
        setError('');
        try {
            const next = await work(signal);
            if (!signal.aborted) {
                apply(next);
                if (queried) setChecked(true);
            }
        } catch {
            if (!signal.aborted) setError(failure);
        } finally {
            if (!signal.aborted) {
                running.current = false;
                setBusy(false);
            }
        }
    }

    useEffect(() => {
        const active = new AbortController();
        lifetime.current = active;
        try {
            const id = ledgerRef.current.commandId;
            const previous = (id ? controller.load(scope, id) : null) ?? controller.loadPending(scope)[0];
            if (previous) {
                apply(previous);
                if (previous.status !== 'RECEIPT') {
                    // Read only on return. Any replay needs an explicit user action.
                    queueMicrotask(() => {
                        if (!active.signal.aborted) void perform(
                            signal => controller.reconcile(scope, previous.commandId, {signal}), '未能核对原命令。', true);
                    });
                }
            }
        } catch {
            setError('无法读取浏览器中保留的命令。');
        }
        return () => {
            active.abort();
            running.current = false;
        };
    }, [controller, key]);

    const write = ready.capabilities.find(cap => cap.name === 'WORKFLOW_COMMAND_WRITE');
    const qualified = write?.featureEnabled && write.available && write.qualification === 'VERIFIED';
    const {workflow, task, attempt, binding, candidate} = input;
    const bound = task && attempt && binding && task.currentAttemptId === attempt.attemptId
        && attempt.taskId === task.taskId && attempt.bindingGeneration === binding.generation;
    const enabled = (Object.keys(ACTIONS) as Action[]).flatMap(type => {
        const gates = workflow?.allowedActions.filter(action => action.action === type);
        const gate = gates?.length === 1 ? gates[0] : null;
        if (!gate?.enabled || gate.expectedEntityRevision !== workflow?.entityRevision) return [];
        if (type === 'POST_MESSAGE' && (!qualified || !bound)) return [];
        if (type === 'RESUME_DISPATCH' && !qualified) return [];
        if (type === 'REPORT_RESULT' && (!attempt?.resultId || candidate)) return [];
        if ((type === 'ASSIGN_QA' || type === 'REQUEST_REWORK' || type === 'TAKE_OVER' || type === 'RETURN_CONTROL')
            && !candidate) return [];
        // V54 permits owner pause/cancel independently of execution qualification.
        return [{type, revision: gate.expectedEntityRevision}];
    });
    const unresolved = record && record.status !== 'RECEIPT' ? record : null;
    const action = (unresolved?.commandType as Action | undefined)
        ?? enabled.find(item => item.type === ledger.action)?.type ?? enabled[0]?.type ?? ledger.action;
    const draft = action ? ledger.drafts[action] ?? EMPTY : EMPTY;
    const frozenText = unresolved && ('text' in unresolved.body.payload ? unresolved.body.payload.text
        : 'reason' in unresolved.body.payload ? unresolved.body.payload.reason : undefined);
    const agreement = enabled.find(item => item.type === action);
    const reasonEditor = action === 'POST_MESSAGE' || action === 'PAUSE_DISPATCH'
        || action === 'RESUME_DISPATCH' || action === 'CANCEL_WORKFLOW';
    const awaitingProjection = !reasonEditor && record?.status === 'RECEIPT'
        && record.commandType === action && record.body.expectedEntityRevision === agreement?.revision;
    const target = unresolved && 'resultId' in unresolved.body.payload ? unresolved.body.payload
        : action === 'REPORT_RESULT' && attempt?.resultId ? {resultId: attempt.resultId}
        : !reasonEditor && candidate ? candidate : null;

    useEffect(() => {
        const editor = textarea.current;
        if (!editor) return;
        editor.setSelectionRange(draft.start, draft.end);

        // The candidate commit is an IME action. Suppress only a line break emitted by that Enter;
        // ordinary input, committed characters, and intentional line breaks use the normal editor path.
        function beforeInput(event: InputEvent) {
            if (confirmingComposition.current && (event.inputType === 'insertLineBreak'
                || event.inputType === 'insertParagraph')) event.preventDefault();
        }
        editor.addEventListener('beforeinput', beforeInput);
        return () => {
            confirmingComposition.current = false;
            editor.removeEventListener('beforeinput', beforeInput);
        };
    }, [action]);

    function rememberSelection(node: HTMLTextAreaElement) {
        if (!action || unresolved) return;
        const current = ledgerRef.current;
        const next = {text: node.value, start: node.selectionStart, end: node.selectionEnd};
        const previous = current.drafts[action];
        if (previous?.text === next.text && previous.start === next.start && previous.end === next.end) return;
        remember({...current, drafts: {...current.drafts, [action]: next}});
    }

    function submit(event?: FormEvent<HTMLFormElement>) {
        event?.preventDefault();
        if (!connected || !agreement || unresolved || awaitingProjection || running.current || composing.current) return;
        const text = draft.text;
        if (reasonEditor && (!text.trim() || text.length > 4096)) {
            setError('未提交。请输入 1 至 4096 个字符。');
            return;
        }
        const base = {schemaVersion: 1 as const, commandId: crypto.randomUUID(), expectedEntityRevision: agreement.revision};
        let command: WorkflowCommand;
        if (agreement.type === 'POST_MESSAGE') {
            if (!bound) return;
            command = {...base, type: agreement.type, payload: {
                taskId: task.taskId, attemptId: attempt.attemptId, text,
                expectedContractRevision: task.contractRevision, expectedBindingGeneration: binding.generation,
                requestedMode: 'NEXT_SAFE_BOUNDARY',
            }};
        } else if (agreement.type === 'PAUSE_DISPATCH' || agreement.type === 'RESUME_DISPATCH'
            || agreement.type === 'CANCEL_WORKFLOW') {
            command = {...base, type: agreement.type, payload: {reason: text}};
        } else if (agreement.type === 'REPORT_RESULT') {
            if (!attempt?.resultId) return;
            command = {...base, type: agreement.type, payload: {resultId: attempt.resultId}};
        } else {
            if (!candidate) return;
            const {resultId, candidateRevision} = candidate;
            if (agreement.type === 'ASSIGN_QA') {
                if (!event) return;
                const form = new FormData(event.currentTarget);
                const credentialDigest = String(form.get('credentialDigest') ?? '').trim();
                const environmentDigest = String(form.get('environmentDigest') ?? '').trim();
                const expiration = new Date(String(form.get('expiresAt') ?? ''));
                const duration = expiration.getTime() - Date.now();
                if (!SHA256.test(credentialDigest) || !SHA256.test(environmentDigest)
                    || !(duration > 0 && duration <= MAX_QA_ASSIGNMENT_AGE_MS)) {
                    setError('请填写两个 SHA-256 摘要，并选择未来 7 天内的到期时间。');
                    return;
                }
                if (environmentDigest === candidate.environmentDigest) {
                    setError('请填写独立 QA 的环境摘要。');
                    return;
                }
                command = {...base, type: agreement.type, payload: {
                    resultId, candidateRevision, credentialDigest, environmentDigest, expiresAt: expiration.toISOString(),
                }};
            } else {
                command = {...base, type: agreement.type, payload: {resultId, candidateRevision}};
            }
        }
        if (!remember({...ledgerRef.current, action: agreement.type, commandId: command.commandId})) return;
        onSubmission({state: 'PENDING', commandId: command.commandId});
        setChecked(false);
        void perform(signal => controller.freezeAndSend(scope, command, {signal}),
            '提交未完成。草稿已保留，请核对原命令或重试读取。');
    }

    function keys(event: KeyboardEvent<HTMLTextAreaElement>) {
        const entering = action === 'POST_MESSAGE' && event.key === 'Enter' && !event.shiftKey;
        confirmingComposition.current = entering
            && (composing.current || event.nativeEvent.isComposing || event.nativeEvent.keyCode === 229);
        if (!entering || confirmingComposition.current) return;
        event.preventDefault();
        submit();
    }

    const receipt = record?.receipt;
    const successor = receipt?.successorWorkflowId;
    const reworkLink = record?.status === 'RECEIPT' && receipt?.commandType === 'REQUEST_REWORK'
        && receipt.commandId === ledger.commandId && receipt.messageId && receipt.queueItemId
        && successor && validWorkflowId(successor) && successor.toLowerCase() !== scope.workflowId.toLowerCase()
        ? workflowPath(scope.projectId, successor) : null;
    const announcement = unresolved ? '提交结果待核对。原命令标识和正文已保留。'
        : receipt ? `Host 已受理 ${ACTIONS[receipt.commandType as Action] ?? receipt.commandType}。 ${receipt.commandType === 'CANCEL_WORKFLOW'
            ? '当前停止状态见工作流概览。' : '请查看工作流状态以确认操作是否已完成。'}` : '';
    return <section className="wf-commands" aria-labelledby="workflow-commands-title">
        <h2 id="workflow-commands-title">工作流操作</h2>
        {action && (reasonEditor || agreement || unresolved) && <form className="wf-lookup" onSubmit={submit}>
            {!unresolved && enabled.length > 1 && <label>操作
                <select value={action} onChange={event => {
                    remember({...ledgerRef.current, action: event.target.value as Action});
                    setError('');
                }}>{enabled.map(item => <option key={item.type} value={item.type}>{ACTIONS[item.type]}</option>)}</select>
            </label>}
            {target && <p className="wf-wrap">成果 {String(target.resultId)}
                {'candidateRevision' in target && ` · 候选 r${target.candidateRevision}`}</p>}
            {action === 'ASSIGN_QA' && agreement && candidate
                && <AssignmentFields key={`${candidate.resultId}/${candidate.candidateRevision}/${record?.receipt?.commandId ?? ''}`}
                    disabled={Boolean(unresolved) || awaitingProjection || busy || !connected}/>}
            {reasonEditor && <>
            <label htmlFor="workflow-command-text">{action === 'POST_MESSAGE' ? '消息正文' : `${ACTIONS[action]}的原因`}</label>
            <textarea id="workflow-command-text" ref={textarea} value={frozenText || draft.text}
                      readOnly={Boolean(unresolved) || busy} maxLength={4096}
                      onChange={event => rememberSelection(event.currentTarget)}
                      onSelect={event => rememberSelection(event.currentTarget)}
                      onKeyUp={event => {
                          if (event.key === 'Enter') confirmingComposition.current = false;
                          rememberSelection(event.currentTarget);
                      }}
                      onPointerUp={event => rememberSelection(event.currentTarget)}
                      onKeyDown={keys} onCompositionStart={() => { composing.current = true; }}
                      onCompositionEnd={() => { composing.current = false; }}/>
            </>}
            {!unresolved && <button className="wf-button" type="submit" disabled={!agreement || !connected || awaitingProjection || busy}>
                {ACTIONS[action]}
            </button>}
        </form>}
        {!qualified && <p>执行命令尚未获得 Host 资格。此处仅显示当前对象允许的操作。</p>}
        {!enabled.length && !unresolved && qualified && <p>当前对象没有可提交的操作。</p>}
        {error && <p role="alert">{error}</p>}
        <p className="wf-command-announcement" role="status" aria-live="polite" aria-atomic="true">{announcement}</p>
        {unresolved && <div className="wf-command-result">
            {unresolved.lastError && <p>{workflowErrorText(unresolved.lastError, {hasRetainedRecord: true})}</p>}
            <p>命令 {unresolved.commandId}</p>
            <div className="wf-route-actions">
                <button className="wf-button" type="button" disabled={busy} onClick={() => void perform(
                    signal => controller.reconcile(scope, unresolved.commandId, {signal}), '未能核对原命令。', true)}>
                    核对原回执
                </button>
                <button className="wf-button" type="button" disabled={busy || !checked || !connected}
                        onClick={() => void perform(signal => controller.replay(scope, unresolved.commandId, {signal}),
                            '未能用原标识重试。')}>
                    用原标识重试
                </button>
            </div>
        </div>}
        {receipt && <div className="wf-command-result">
            <p>回执 {receipt.commandId}</p>
            {reworkLink && <a className="wf-button" href={reworkLink} onClick={navigate}>查看返工任务</a>}
        </div>}
    </section>;
}
