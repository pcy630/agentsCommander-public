import {useEffect, useRef, useState} from 'react';
import {createLocalProject, getImportOperation, getProject, importProject, inspectLocalProject,
    retryImportOperation, type ImportOperation, type LocalDirectory, type Project, type Provider} from '../api/core';
import {Icon} from './Icon';
import {Menu} from './Menu';
import {
    createImportIntent, createImportLifecycle, markFailed, markStarted, retryRequest, startRequest,
    type ImportIntent, type ImportIntentStorage, type ImportLifecycle,
} from './import-intent.mjs';
import {
    INSPECT_DEBOUNCE_MS, acceptInspection, createBody, inspectionView, validateFolderName,
    type FolderNameReason,
} from './local-project.mjs';
import {initialProviderId} from './provider-selection.mjs';

const POLL_MS = 1200;

/** A blocked or absent sessionStorage is a missing retry slot, not a reason to stop importing. */
function sessionStore(): ImportIntentStorage | null {
    try {
        return typeof sessionStorage === 'undefined' ? null : sessionStorage;
    } catch {
        return null;
    }
}

/**
 * Two ways a project appears: clone a Git URL, or name a folder under the server's projects root.
 *
 * <p>The URL path answers with an operation, not a project, so this form polls the operation and only
 * calls the project created when the server says `REGISTERED`. A failed operation keeps its temporary
 * directory and offers retry — the form never re-clones into a directory that may hold a half-clone.
 *
 * <p>The request is frozen before the first attempt and kept in sessionStorage. A lost answer is retried
 * with the same idempotency key (the server answers the original operation), a reload resumes the stored
 * operation by id, and only "start a new import" clears the slot and gets a new key.
 *
 * <p>The folder path asks for one name, never a path: the root is the deployment's, so the form cannot
 * choose it. Each answer has one button — missing creates, present-but-unregistered adopts after a
 * confirmation, registered only opens — and a late inspection answer is never allowed to describe a
 * different name than the field holds.
 *
 * <p>Both creating paths choose a provider from the registry and send it explicitly. A single supported
 * provider is preselected but still submitted: the project's default is what the first conversation
 * inherits, so leaving it out is the acceptance defect this form exists to avoid.
 */
export function AddProject({providers, onCreated, onCancel}: {
    providers: Provider[];
    onCreated: (project: Project, conversationId: string | null) => void;
    onCancel: () => void;
}) {
    const [tab, setTab] = useState<'url' | 'directory'>('url');
    const [url, setUrl] = useState('');
    const [branch, setBranch] = useState('');
    const [name, setName] = useState('');
    /** One folder name under the server's projects root; the root itself is never a field. */
    const [folderName, setFolderName] = useState('');
    /** The server's answer about the name on screen, or null while there is none to trust. */
    const [inspection, setInspection] = useState<LocalDirectory | null>(null);
    const [inspecting, setInspecting] = useState(false);
    const [directoryBusy, setDirectoryBusy] = useState(false);
    const [directoryError, setDirectoryError] = useState('');
    /** Bumped to ask the same name again after the server said the folder appeared mid-submit. */
    const [inspectToken, setInspectToken] = useState(0);
    const [providerId, setProviderId] = useState('');
    const [operation, setOperation] = useState<ImportOperation | null>(null);
    const [error, setError] = useState('');
    const [busy, setBusy] = useState(false);
    const [unconfirmed, setUnconfirmed] = useState(false);
    const [repairProviderId, setRepairProviderId] = useState('');
    const [repairName, setRepairName] = useState('');
    const intent = useRef<ImportIntent | null>(null);
    const lifecycle = useRef<ImportLifecycle<ImportOperation> | null>(null);
    /** Every folder-name change starts a generation; only an answer from the newest one may be shown. */
    const inspectGeneration = useRef(0);
    /** The last name an inspection was actually asked for, so an older answer can be recognised. */
    const requestedFolderName = useRef('');
    /** The newest render's "a project exists" callback: the poll chain outlives any one render. */
    const created = useRef(onCreated);
    created.current = onCreated;

    // One generation per mounted panel. The cleanup ends it and cancels its poll; the next setup takes a
    // new one and rebuilds the chain from the stored intent. React StrictMode's setup/cleanup/setup is
    // therefore just a second mount, not the end of an import that is still running.
    useEffect(() => {
        const cycle = createImportLifecycle({
            storage: sessionStore(),
            read: getImportOperation,
            interval: POLL_MS,
            onOperation: next => watch(next),
            onError: cause => { setBusy(false); setError(message(cause)); },
        });
        lifecycle.current = cycle;
        // A reload keeps sessionStorage but loses every in-memory reference. The stored intent is the way
        // back: an operation id resumes by GET, a key without one is a request whose answer never arrived.
        const stored = cycle.load();
        if (stored) {
            intent.current = stored;
            setUrl(stored.body.url);
            setBranch(stored.body.branch ?? '');
            setName(stored.body.name ?? '');
            setProviderId(stored.body.providerId);
            if (stored.operationId) {
                setBusy(true);
                // Owning the generation is not enough: the chain has to be re-armed, because the closed
                // generation's timer was cancelled above.
                cycle.resume();
            } else {
                setUnconfirmed(true);
            }
        }
        return () => {
            cycle.close();
            if (lifecycle.current === cycle) lifecycle.current = null;
        };
    }, []);

    // The registry may arrive after this form mounted. Keep a real choice, otherwise start from the
    // single supported provider (a project has no default yet, so there is nothing else to inherit).
    useEffect(() => {
        setProviderId(current => current && providers.some(item => item.providerId === current)
            ? current : initialProviderId(providers, null) ?? '');
    }, [providers]);

    // What the folder name currently is, asked only after typing pauses. Two guards protect one rule: an
    // answer may only describe the name it was asked about. The generation drops answers from superseded
    // edits, and `acceptInspection` drops an answer whose own name is not the one requested; typing
    // alpha → beta → alpha makes an old alpha answer agree with the name, and only the generation can
    // tell it from the new one.
    useEffect(() => {
        const generation = ++inspectGeneration.current;
        const check = validateFolderName(folderName);
        if (!check.ok) {
            setInspection(null);
            setInspecting(false);
            return;
        }
        requestedFolderName.current = check.value;
        // A previous answer for another name is not shown under this one, not even for one render.
        setInspection(previous => previous && previous.folderName.trim() === check.value ? previous : null);
        setInspecting(true);
        const timer = setTimeout(() => {
            void inspectLocalProject({folderName: check.value})
                .then(result => {
                    if (inspectGeneration.current !== generation) return;
                    const accepted = acceptInspection(check.value, requestedFolderName.current, result);
                    if (!accepted) return;
                    // Only now is "检查中…" over: the answer on screen is the answer for this name.
                    setInspection(accepted);
                    setInspecting(false);
                    setDirectoryError('');
                })
                .catch(cause => {
                    if (inspectGeneration.current !== generation) return;
                    setInspection(null);
                    setInspecting(false);
                    setDirectoryError(directoryMessage(cause));
                });
        }, INSPECT_DEBOUNCE_MS);
        return () => {
            clearTimeout(timer);
            // A closed panel's answer is not this panel's to show: bumping the generation drops it.
            if (inspectGeneration.current === generation) inspectGeneration.current += 1;
        };
    }, [folderName, inspectToken]);

    /**
     * One stored slot: the request as it was frozen, plus the operation it became.
     *
     * @returns whether this generation still owns the slot (a closed panel's write is refused)
     */
    function remember(next: ImportIntent | null, cycle = lifecycle.current): boolean {
        if (!cycle || !cycle.remember(next)) return false;
        intent.current = next;
        return true;
    }

    /** An edit changes the request, so an unconfirmed key must not answer for the new content. */
    function forgetDraft() {
        if (intent.current && !intent.current.operationId) remember(null);
        setUnconfirmed(false);
    }

    /** "开始新导入": the old intent is abandoned on purpose; the next start gets a key of its own. */
    function beginNewImport() {
        remember(null);
        setOperation(null);
        setUnconfirmed(false);
        setError('');
        setRepairName('');
    }

    /** One operation, one poll chain: a lost answer reuses the key instead of cloning twice. */
    async function startImport() {
        if (busy) return;
        const cycle = lifecycle.current;
        if (!cycle) return;
        const stored = intent.current;
        if (stored?.operationId) {
            // The server already has this import: a new admission would clone it a second time. Only a
            // failed operation may be abandoned here, and that is the explicit "start a new import".
            if (operation?.stage !== 'FAILED') {
                setBusy(true); setError('');
                await followOnce(cycle, stored.operationId);
                return;
            }
            beginNewImport();
        }
        const replay = startRequest(intent.current);
        const body = replay?.body ?? {url: url.trim(), branch: branch.trim() || null,
            name: name.trim() || null, providerId};
        if (!body.url || !body.providerId) return;
        const pending = replay ? intent.current! : createImportIntent(body, crypto.randomUUID());
        // Frozen before the request leaves: if the answer is lost, the next attempt sends exactly this.
        if (!remember(pending, cycle)) return;
        setBusy(true); setError(''); setUnconfirmed(false);
        try {
            const admitted = await importProject({url: body.url, branch: body.branch, name: body.name,
                providerId: body.providerId}, pending.key);
            // The panel that asked may already be closed; the user may already be watching another
            // import. The admission answer is only this generation's to write.
            if (!cycle.owns() || lifecycle.current !== cycle) return;
            if (!remember(markStarted(pending, admitted), cycle)) return;
            watch(admitted);
        } catch (cause) {
            if (!cycle.owns() || lifecycle.current !== cycle) return;
            setBusy(false);
            setError(message(cause));
            // A 4xx is a definite refusal; anything else may have been admitted before the answer was lost.
            const status = (cause as {status?: number})?.status;
            setUnconfirmed(status === undefined || status >= 500);
        }
    }

    /**
     * Displays one operation and decides whether it is still being followed.
     *
     * <p>A terminal stage is the only reason to stop: a failure is terminal for this attempt, and
     * `REGISTERED` is the end of the import. Anything else — including the `CLONED` a retry answers
     * with before its worker has finished — keeps the chain armed.
     */
    function watch(next: ImportOperation) {
        const cycle = lifecycle.current;
        // A late answer from a closed panel writes nothing, not even the busy flag.
        if (!cycle?.owns()) return;
        setOperation(next);
        if (next.stage === 'REGISTERED') {
            setBusy(false);
            cycle.stop();
            // Registered is final: this import is no longer retryable, whatever the refresh does next.
            remember(null, cycle);
            // The operation carries the only two ids worth keeping: the project and its first conversation.
            void getProject(next.projectId)
                .then(project => {
                    if (cycle.owns() && lifecycle.current === cycle)
                        created.current(project, next.conversationId ?? null);
                })
                .catch(() => { if (cycle.owns()) setError('项目已就绪，但读取项目信息失败；刷新页面即可看到它。'); });
            return;
        }
        if (next.stage === 'FAILED') {
            setBusy(false);
            setError(failure(next));
            cycle.stop();
            const stored = intent.current;
            if (stored && stored.operationId === next.operationId) remember(markFailed(stored, next), cycle);
            return;
        }
        setBusy(true);
        cycle.follow(next.operationId);
    }

    /**
     * A refresh during an import: the stored id is read once and shown, never sent through start again.
     * A generation that has been replaced does not apply the answer.
     */
    async function followOnce(cycle: ImportLifecycle<ImportOperation>, operationId: string) {
        try {
            const next = await getImportOperation(operationId);
            if (!cycle.owns() || lifecycle.current !== cycle) return;
            watch(next);
        } catch (cause) {
            if (!cycle.owns() || lifecycle.current !== cycle) return;
            setBusy(false);
            setError(message(cause));
        }
    }

    /**
     * Retries the operation on screen. It never starts a new admission, so a clone that already finished is
     * only registered. `selection` is the one repair the server accepts, for an operation that failed
     * without recording a provider.
     */
    async function retry(selection?: {providerId: string; name: string | null}) {
        if (!operation || busy) return;
        const cycle = lifecycle.current;
        if (!cycle) return;
        const target = retryRequest(intent.current);
        const operationId = target?.operationId ?? operation.operationId;
        setBusy(true); setError('');
        try {
            const next = await retryImportOperation(operationId, selection
                ? {providerId: selection.providerId, ...(selection.name ? {name: selection.name} : {})}
                : undefined);
            if (!cycle.owns() || lifecycle.current !== cycle) return;
            const stored = intent.current;
            if (stored && stored.operationId === operationId) remember(markStarted(stored, next), cycle);
            watch(next);
        } catch (cause) {
            if (!cycle.owns() || lifecycle.current !== cycle) return;
            setBusy(false);
            setError(message(cause));
        }
    }

    /**
     * Sends the one request the inspected state allows. The server re-inspects inside the request, so a
     * folder that appeared after our check answers `DIRECTORY_CONFIRMATION_REQUIRED`; that answer is shown
     * and the name is checked again, turning the button into "确认创建" instead of silently adopting it.
     */
    async function createLocal() {
        if (directoryBusy || inspecting || !currentInspection) return;
        const body = createBody(currentInspection.state, folderName, {name, providerId});
        if (!body) return;
        setDirectoryBusy(true);
        setDirectoryError('');
        try {
            const project = await createLocalProject(body);
            // On success the field is left exactly as it was: the parent closes the panel, and a name
            // cleared underneath a closing form is a flicker the user cannot act on.
            created.current(project, null);
        } catch (cause) {
            setDirectoryBusy(false);
            setDirectoryError(directoryMessage(cause));
            if ((cause as {code?: string})?.code === 'DIRECTORY_CONFIRMATION_REQUIRED') {
                setInspectToken(token => token + 1);
            }
        }
    }

    const providerField = <div className="add-project-field">
        <span>Provider</span>
        <Menu label="Provider" value={providerId} ariaLabel="项目使用的 Provider"
              placeholder={providers.length === 0 ? '无可用 Provider' : '选择 Provider…'}
              disabled={providers.length === 0}
              items={providers.map(item => ({id: item.providerId, label: item.displayName, hint: item.providerId}))}
              onChange={next => {
                  setProviderId(next);
                  // A new provider is a new import intent: the old key must not answer for it.
                  forgetDraft();
              }}/>
    </div>;

    const failed = operation?.stage === 'FAILED' ? operation : null;
    // Only an operation that never recorded a provider may be repaired, and only once: after that the
    // server has a selection, so the form has nothing left to ask.
    const needsSelection = Boolean(failed && failed.failureCode === 'MISSING_IMPORT_SELECTION'
        && !failed.requestedProviderId);
    const providerUnavailable = failed?.failureCode === 'PROVIDER_UNAVAILABLE';
    // An operation that is neither failed nor registered is still the server's to finish: the button may
    // read the operation, never submit the import again.
    const running = Boolean(operation && operation.stage !== 'FAILED' && operation.stage !== 'REGISTERED');
    const canStart = !busy && (running || unconfirmed || Boolean(url.trim() && providerId));

    // The view is derived, never stored: an answer only renders while its name is still the field's.
    const folderCheck = validateFolderName(folderName);
    const folderValue = folderCheck.ok ? folderCheck.value : '';
    const currentInspection = inspection && typeof inspection.folderName === 'string'
        && inspection.folderName.trim() === folderValue ? inspection : null;
    const view = inspectionView(currentInspection?.state ?? null, folderValue, providers);
    // No answer, no submit: the button must never create a folder the user has not been told about.
    const canCreate = !directoryBusy && !inspecting && currentInspection !== null
        && (!view.providerRequired || Boolean(providerId));

    return <section className="add-project" aria-label="添加项目">
        <header>
            <div className="segmented">
                <button className={tab === 'url' ? 'selected' : ''} onClick={() => setTab('url')}>Git 仓库</button>
                <button className={tab === 'directory' ? 'selected' : ''} onClick={() => setTab('directory')}>本地目录</button>
            </div>
            <button className="icon-button" aria-label="收起" onClick={onCancel}><Icon name="close" size={15}/></button>
        </header>
        {tab === 'url'
            ? <div className="add-project-body">
                {providerField}
                <label>仓库地址<input value={url} placeholder="https://… 或 git@…" autoFocus
                                      onChange={event => { setUrl(event.target.value); forgetDraft(); }}/></label>
                <label>分支（可选）<input value={branch} placeholder="默认分支"
                                          onChange={event => { setBranch(event.target.value); forgetDraft(); }}/></label>
                <label>项目名（可选）<input value={name} placeholder="取仓库名"
                                            onChange={event => { setName(event.target.value); forgetDraft(); }}/></label>
                {operation && <p className="add-project-stage">
                    <span className={`stage-dot stage-${operation.stage.toLowerCase()}`} aria-hidden="true"/>
                    {stageLabel(operation)} · {operation.targetDirectory}
                </p>}
                {unconfirmed && <p className="add-project-note" role="status">
                    上次导入未确认：请求可能已被受理。重新发送会复用同一个幂等键，不会克隆两份。
                </p>}
                {failed && <div className="import-failure">
                    <p className="add-project-note" role="alert">
                        失败原因：<code>{failed.failureCode ?? 'IMPORT_FAILED'}</code>
                        {failed.failureDetail ? ` · ${failed.failureDetail}` : ''}
                    </p>
                    {providerUnavailable && <p className="add-project-note">
                        记录的 Provider 已不在注册表中。不能替换厂商：请开始一次新的导入。
                    </p>}
                    {needsSelection && <div className="import-repair">
                        <p className="add-project-note">
                            这次导入没有记录 Provider。补选一次即可继续；克隆目录已保留，不会重新克隆。
                        </p>
                        <label>Provider<select value={repairProviderId}
                                              onChange={event => setRepairProviderId(event.target.value)}>
                            {providers.length === 0
                                ? <option value="">无可用 Provider</option>
                                : <>
                                    {!repairProviderId && <option value="">选择 Provider…</option>}
                                    {providers.map(item => <option key={item.providerId} value={item.providerId}>
                                        {item.displayName}
                                    </option>)}
                                </>}
                        </select></label>
                        <label>项目名（可选）<input value={repairName} placeholder="取仓库名"
                                                   onChange={event => setRepairName(event.target.value)}/></label>
                        <button className="secondary-button" disabled={busy || !repairProviderId}
                                onClick={() => void retry({providerId: repairProviderId,
                                    name: repairName.trim() || null})}>
                            补选并重试
                        </button>
                    </div>}
                    {!needsSelection && !providerUnavailable
                        && <button className="secondary-button" disabled={busy} onClick={() => void retry()}>
                            重试导入
                        </button>}
                    <button className="secondary-button" disabled={busy} onClick={beginNewImport}>
                        开始新导入
                    </button>
                </div>}
                <button className="primary-button" onClick={() => void startImport()} disabled={!canStart}>
                    {busy ? '正在导入…' : running ? '刷新状态' : unconfirmed ? '重新发送并确认'
                        : failed ? '开始新的导入' : '克隆并登记'}
                </button>
                {providers.length === 0 && <p className="add-project-note" role="status">
                    服务器没有注册任何 Provider，暂时不能登记项目；请先让运维确认 Provider 安装。
                </p>}
            </div>
            : <div className="add-project-body">
                <label>文件夹名<input value={folderName} placeholder="my-project" autoFocus
                                      onChange={event => {
                                          setFolderName(event.target.value);
                                          setDirectoryError('');
                                      }}/></label>
                {!folderCheck.ok && folderCheck.reason !== 'EMPTY'
                    && <p className="form-error" role="alert">{folderProblem(folderCheck.reason)}</p>}
                {inspecting && <p className="add-project-note" role="status">检查中…</p>}
                {!inspecting && view.note && <p className="add-project-note" role="status">{view.note}</p>}
                {view.fieldsVisible && <>
                    {providerField}
                    <label>项目名（可选）<input value={name} placeholder="取文件夹名"
                                                onChange={event => setName(event.target.value)}/></label>
                </>}
                <button className="primary-button" onClick={() => void createLocal()} disabled={!canCreate}>
                    {directoryBusy ? '正在创建…' : view.buttonLabel}
                </button>
                {view.fieldsVisible && providers.length === 0 && <p className="add-project-note" role="status">
                    服务器没有注册任何 Provider，暂时不能创建项目；请先让运维确认 Provider 安装。
                </p>}
                {directoryError && <p className="form-error" role="alert">{directoryError}</p>}
            </div>}
        {error && <p className="form-error" role="alert">{error}</p>}
    </section>;
}

function stageLabel(operation: ImportOperation): string {
    return {REQUESTED: '准备中', CLONING: '正在克隆', CLONED: '克隆完成，登记中', REGISTERED: '已登记', FAILED: '导入失败'}[operation.stage];
}

/** What the user can change, in the words of the step that failed; never a raw git exit code. */
function failure(operation: ImportOperation): string {
    const known: Record<string, string> = {
        AUTH_REQUIRED: '仓库需要凭据：服务器上没有可用的密钥或令牌。',
        BRANCH_NOT_FOUND: '该分支在仓库里不存在。',
        REPOSITORY_NOT_FOUND: '仓库地址不存在或无权限访问。',
        NETWORK: '网络不可达，稍后可以重试。',
        TARGET_EXISTS: '目标目录已被占用，换一个新目录重试。',
        IMPORT_INTERRUPTED: '克隆过程中服务重启，状态未知；请重试或人工检查目录。',
        CLONE_FAILED: '克隆失败。',
        REGISTRATION_FAILED: '克隆已完成，但登记项目失败；重试会补登记而不会重新克隆。',
        MISSING_IMPORT_SELECTION: '这次导入没有记录 Provider 选择；补选一次即可继续，不会重新克隆。',
        PROVIDER_UNAVAILABLE: '记录的 Provider 已不在注册表中；不能替换厂商，请开始一次新的导入。',
    };
    const code = operation.failureCode ?? '';
    return (known[code] ?? '导入失败') + (operation.failureDetail ? `（${operation.failureDetail}）` : '');
}

function message(cause: unknown): string {
    const code = (cause as {code?: string})?.code ?? '';
    const known: Record<string, string> = {
        IDEMPOTENCY_CONFLICT: '同一个请求已经用过不同的内容，请刷新后重试。',
        STATE_CONFLICT: '这个导入的状态已经变了，请刷新后再操作。',
        NOT_FOUND: '找不到这个对象，可能已经被删除。',
        INVALID_REQUEST: '请求内容不合法，请检查后重试。',
        RATE_LIMITED: '操作太频繁，请稍后重试。',
        // The four directory answers (defect 5a): "the directory does not exist" and "you may not write
        // there" used to be the same 400, which told the user nothing about what to change.
        DIRECTORY_NOT_FOUND: '服务器上没有这个目录。',
        DIRECTORY_NOT_A_DIRECTORY: '这是一个文件，不是目录。',
        DIRECTORY_UNREADABLE: '服务账户读不到这个目录。',
        DIRECTORY_OUTSIDE_ROOT: '只能在服务器配置的项目根目录下创建目录。',
    };
    return known[code] ?? (cause instanceof Error ? cause.message : '操作失败');
}

/** Why the field cannot be sent, in the words of the fix. */
function folderProblem(reason: FolderNameReason): string {
    const known: Record<FolderNameReason, string> = {
        EMPTY: '请填写文件夹名。',
        SEPARATOR: '只填一层文件夹名，不能包含 / 或 \\。',
        DOTS: '文件夹名不能是 . 或 ..。',
        ABSOLUTE: '这里只填文件夹名，不要填完整路径。',
        TOO_LONG: '文件夹名最长 255 个字符。',
        WHITESPACE: '文件夹名不能包含换行、制表符或其他不可见字符。',
    };
    return known[reason];
}

/**
 * The folder endpoint's refusals, in the words of what to change.
 *
 * <p>Kept apart from {@link message}: the import tab's wording is part of its own flow, and adding a
 * directory code there would change sentences the import path already relies on. The confirmation case
 * is not expected from the button — it sends `acceptExisting` — but a folder that appeared after the
 * check must still be explainable.
 */
function directoryMessage(cause: unknown): string {
    const code = (cause as {code?: string})?.code ?? '';
    const known: Record<string, string> = {
        DIRECTORY_NAME_INVALID: '文件夹名不合法：只填一层名称，不能包含路径、“.” 或 “..”。',
        DIRECTORY_CONFIRMATION_REQUIRED: '这个文件夹在检查之后才出现。已重新检查；确认使用它时再点一次“确认创建”。',
        DIRECTORY_NOT_FOUND: '服务器上没有这个文件夹，也没有创建成功。',
        DIRECTORY_NOT_A_DIRECTORY: '同名的对象是文件，不是文件夹。',
        DIRECTORY_UNREADABLE: '服务账户读不到这个文件夹。',
        DIRECTORY_OUTSIDE_ROOT: '只能在服务器配置的项目文件夹下创建。',
        INVALID_REQUEST: '请求内容不合法，请检查文件夹名后重试。',
        NOT_FOUND: '找不到这个项目，可能已经被删除。',
        RATE_LIMITED: '操作太频繁，请稍后重试。',
        STATE_CONFLICT: '这个状态已经变了，请刷新后再操作。',
    };
    return known[code] ?? (cause instanceof Error ? cause.message : '操作失败');
}
