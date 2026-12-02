import {lazy, Suspense, useCallback, useEffect, useMemo, useRef, useState} from 'react';
import {APP_NAME, BRAND_MARK} from './brand';
import {AuthenticationGate} from './AuthenticationGate';
import {parseWorkflowAnswer, parseWorkflowRoute, workflowPath, type Navigate, type WorkflowAnswerTarget} from './workflow/workflow-route';
import {answerableWorkflowDecisions, scopeWorkflowAnswerSnapshot} from './workflow/workflow-answer';
import {readWorkflowReadiness} from '../api/workflow';
import {createWorkflowTailer} from './workflow/workflow-tailer.mjs';
import {boundWorkspace} from './workflow/workflow-evidence';
import type {WorkflowProjectionState} from './workflow/workflow-projection.mjs';
import {AddProject} from './AddProject';
import {AdvancedPanel} from './AdvancedPanel';
import {ChangesPanel} from './ChangesPanel';
import {Composer, type ComposerDraft} from './Composer';
import {ConfirmDialog} from './ConfirmDialog';
import {ExecutionChips} from './ExecutionChips';
import {catalogAdmissionMessage, executionAdmissionMessage} from './execution-admission-message.mjs';
import {Menu} from './Menu';
import {ConversationList} from './ConversationList';
import {ConversationTrash, type RestoreState} from './ConversationTrash';
import {Icon} from './Icon';
import {MobileNavigation} from './MobileNavigation';
import {
    afterBreakpoint,
    backToProjects,
    closeDrawer,
    isDrawerOpen,
    openConversations,
    selectConversation,
    toggleDrawer,
    type NavState,
} from './mobile-navigation.mjs';
import {MessageTimeline} from './MessageTimeline';
import type {DecisionFields} from './decision-form.mjs';
import {
    addFiles,
    applyProbe,
    attachmentSummary,
    canSend,
    clearDrafts,
    createProbeGuard,
    loadDrafts,
    markFailed,
    markProgress,
    markReady,
    mergeDrafts,
    removeByIds,
    removeDraft,
    replaceDraft,
    saveDrafts,
    type AttachmentDraft,
    type AttachmentRejection,
    type ProbeAnswer,
} from './attachment-draft.mjs';
import {catalogPhase, effortOptionsFor, executionDraft, freezeExecution, nextCatalogRequest}
    from './execution-selection.mjs';
import type {CatalogPhase, ExecutionSelection} from './execution-selection.mjs';
import {answerBlock, createTail, phaseLabel, reduceTail, stopTarget, tailTarget, type Tail}
    from './projection.mjs';
import {createClaim, createSnapshotGuard, settleCreate, type SnapshotTicket} from './navigation-generation.mjs';
import {initialProviderId, providerUnavailableReason} from './provider-selection.mjs';
import {pendingApprovalRefusal} from './approval-selection.mjs';
import {lockedRuns, recordStop, refuseStop, releaseEnded, unacceptedStop} from './stop-attempts.mjs';
import type {StopRecords} from './stop-attempts.mjs';
import {
    conversationTitle,
    createListGuard,
    createRestoreGuard,
    LIST_ACTIVE,
    LIST_POLL_MS,
    LIST_TRASH,
    RESTORE_DONE_TEXT,
    RESTORE_NOT_DONE_TEXT,
    RESTORE_UNKNOWN_TEXT,
    restoreFailure,
    outcomeUnknown,
    TRASH_REJECTED_TEXT,
    TRASH_UNKNOWN_TEXT,
    trashFailure,
    trashOutcome,
    trashUnknown,
    withoutConversation,
} from './conversation-lifecycle.mjs';
import type {ListPhase} from './conversation-lifecycle.mjs';
import {ANSWER_RECHECK_FAILED_TEXT, ANSWER_UNCONFIRMED_TEXT} from './decision-form.mjs';
import {abandonIntent, browserStorage, createDeliveryGuard, deliverIntent, enterConversation} from './message-delivery.mjs';
import {createIntent, clearPending, loadPending, type SubmitIntent} from './submit-intent.mjs';
import {createTailer} from './tailer.mjs';
import * as core from '../api/core';
import {logout} from '../api/client';

const WorkflowPage = lazy(() => import('./workflow/WorkflowPage').then(module => ({default: module.WorkflowPage})));

/** The poll that notices a run ended even when the stream's last frame was lost. */
const END_POLL_MS = 4000;

/** The queue is durable state a page must re-read: paused/ready change without any run of this tab. */
const QUEUE_POLL_MS = 5000;

type VersionedComposerDraft = ComposerDraft & {version: symbol};
const EMPTY_COMPOSER_DRAFT: ComposerDraft = {text: '', start: 0, end: 0, direction: 'none'};

/** One finished run's folded process, read through the bounded JSON page route. */
type LoadedRunProcess = {
    runId: string;
    run: core.Run | null;
    steps: Tail['steps'];
    segments: Tail['segments'];
    parts: Tail['parts'];
    text: string;
    terminal: string | null;
    cursor: number;
    nextAfter: number;
    hasMore: boolean;
    complete: boolean;
    pendingPhases: Tail['pendingPhases'];
};

/** How often a new conversation re-reads a discovery it started; the whole wait is capped. */
const CATALOG_POLL_MS = 800;
const CATALOG_TIMEOUT_MS = 35000;

/**
 * The console: projects, one conversation, its timeline, its changes.
 *
 * <p>There is exactly one authority in this tree — the server's snapshot plus the run's stored frames.
 * The page keeps no second copy of a run's state, derives no "done" from a timestamp, and re-reads the
 * snapshot after a submit or a close so what is on screen is a row, not an expectation.
 */
export function App() {
    return <AuthenticationGate>{session => <ConsoleRoute key={session.actorId} actorId={session.actorId ?? ''}/>}</AuthenticationGate>;
}

const consolePath = () => window.location.pathname + window.location.search;

function ConsoleRoute({actorId}: {actorId: string}) {
    const [path, setPath] = useState(consolePath);
    const currentPath = useRef(path);
    const [workbenchKey, setWorkbenchKey] = useState(0);
    const [returnProjectId, setReturnProjectId] = useState<string | null>(null);
    const [returnWorkflowId, setReturnWorkflowId] = useState<string | null>(null);
    useEffect(() => {
        const update = () => activate(consolePath());
        window.addEventListener('popstate', update);
        return () => window.removeEventListener('popstate', update);
    }, []);

    function activate(next: string) {
        const before = currentPath.current;
        const previous = parseWorkflowRoute(before);
        if (before !== next && (parseWorkflowAnswer(before) || parseWorkflowAnswer(next))) {
            setWorkbenchKey(key => key + 1);
        }
        currentPath.current = next;
        setReturnProjectId(previous && !parseWorkflowRoute(next) ? previous.projectId : null);
        setReturnWorkflowId(previous && !parseWorkflowRoute(next) ? previous.workflowId : null);
        setPath(next);
    }

    function open(next: string, replace = false) {
        if (next === consolePath()) return;
        if (replace) window.history.replaceState(null, '', next);
        else window.history.pushState(null, '', next);
        activate(next);
        window.scrollTo(0, 0);
    }

    const navigate: Navigate = event => {
        if (event.defaultPrevented || event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
        event.preventDefault();
        open(event.currentTarget.pathname + event.currentTarget.search);
    };
    function leaveAnswer() {
        // Explicit drawer navigation continues in the same workbench with the user's selected row.
        window.history.replaceState(null, '', '/');
        currentPath.current = '/';
        setPath('/');
    }
    const route = parseWorkflowRoute(path);
    if (route) return <Suspense fallback={<main role="status">正在打开工作流…</main>}>
        <WorkflowPage route={route} actorId={actorId} navigate={navigate} open={open}/>
    </Suspense>;
    const answerTarget = parseWorkflowAnswer(path);
    return <Workbench key={workbenchKey} navigate={navigate}
                      returnProjectId={returnProjectId} returnWorkflowId={returnWorkflowId}
                      answerTarget={answerTarget} leaveAnswer={leaveAnswer}/>;
}

function Workbench({navigate, returnProjectId, returnWorkflowId, answerTarget, leaveAnswer}: {
    navigate: Navigate; returnProjectId: string | null; returnWorkflowId: string | null; answerTarget: WorkflowAnswerTarget | null;
    leaveAnswer: () => void;
}) {
    const targetRef = useRef(answerTarget);
    const focusedAnswer = useRef<HTMLElement | null>(null);
    const [answerLinkRead, setAnswerLinkRead] = useState<{issue: string; delivered?: boolean}>({issue: ''});
    const [answerLinkReceipt, setAnswerLinkReceipt] = useState<WorkflowAnswerTarget | null>(null);
    const [projects, setProjects] = useState<core.Project[]>([]);
    const navigationToggle = useRef<HTMLButtonElement>(null);
    const workflowEntry = useRef<HTMLAnchorElement>(null);
    const addProjectButton = useRef<HTMLButtonElement>(null);
    const focusRestored = useRef(false);
    const [providers, setProviders] = useState<core.Provider[]>([]);
    /**
     * The registry has been read at least once (even if it answered with an empty list).
     *
     * <p>Only after this read is an unlisted `providerId` evidence of a removed executor; before it the
     * page simply has no answer yet and must not accuse the deployment of anything.
     */
    const [providersRead, setProvidersRead] = useState(false);
    const [projectId, setProjectId] = useState('');
    const [conversations, setConversations] = useState<core.Conversation[]>([]);
    const [conversationId, setConversationId] = useState('');
    /** The project's trash: rows moved away, still complete and restorable. Read per project and on open. */
    const [trash, setTrash] = useState<core.Conversation[]>([]);
    /** The trash panel is open. */
    const [trashOpen, setTrashOpen] = useState(false);
    /** The conversation a confirmation is open for; null when nothing is being moved away. */
    const [trashing, setTrashing] = useState<core.Conversation | null>(null);
    /** A move or a restore is waiting for the server; both are one request at a time. */
    const [trashBusy, setTrashBusy] = useState(false);
    /**
     * 两个列表各自的状态：首次读取中、读到过、首次读取失败。
     *
     * <p>“没有会话”和“没读到会话”是两件事：前者是空态，后者是失败加一个重试入口。
     */
    const [listPhases, setListPhases] = useState<{active: ListPhase; trash: ListPhase}>({
        active: 'loading', trash: 'loading'});
    /** 已有内容、但最近一次刷新没读到：保留列表，只轻量提示。 */
    const [listStale, setListStale] = useState<{active: boolean; trash: boolean}>({
        active: false, trash: false});
    /** 一次成功操作的一句话结果（移入、恢复）：不是错误，所以不用错误横幅。 */
    const [notice, setNotice] = useState('');
    /**
     * 结果待确认的审核答案：decisionId → 它属于哪个项目/会话。
     *
     * <p>响应丢了不等于被拒绝，存储里的 QUEUED 也不能证明“还能再答”。卡片会一直锁定，直到一次
     * **成功且属于同一会话的 snapshot** 确认这个 decision 仍是 QUEUED 且答案为空，才释放重答。
     */
    const [unconfirmed, setUnconfirmed] = useState<Record<string, {projectId: string; conversationId: string;
        generation: number; since: number}>>({});
    /** 同一个表的最新值，给事件回调和 sender 的 blocked 谓词读。 */
    const unconfirmedRef = useRef(unconfirmed);
    unconfirmedRef.current = unconfirmed;
    /**
     * 页面级忙态的**归属**：每个操作领一张自己的票据。
     *
     * <p>`busy` 是一个页面状态，但“谁在忙”不是：一个晚到的旧操作既不能替新页面解开忙态，也不能
     * 清掉别的操作的忙态。导航（切项目/切会话）作废离开那一页的票据并立即释放它的忙态。
     */
    const busyOps = useRef({seq: 0, active: new Set<number>()});
    /** 开始一次页面级操作：返回它的票据，忙态由票据集合决定。 */
    function beginBusy(): number {
        const token = ++busyOps.current.seq;
        busyOps.current.active.add(token);
        setBusy(true);
        return token;
    }
    /** 结束**自己**这次操作；只要还有别的操作在飞，页面仍然忙。 */
    function endBusy(token: number): void {
        // 导航已作废的票据不是自己的：它不能写忙态，更不能解开新页面上正在进行的操作。
        if (!busyOps.current.active.delete(token)) return;
        setBusy(busyOps.current.active.size > 0);
    }
    /** 导航：离开这一页的操作不再属于这里，它们的票据一并作废。 */
    function releaseBusy(): void {
        busyOps.current.active.clear();
        setBusy(false);
    }
    /**
     * “审核答案结果待确认”的页面级提示。
     *
     * <p>它有自己的状态，不借用 `error`：核对失败或成功都不能抹掉其它操作（停止、发送、移入）的错误。
     * 提示只属于发起它的那个会话，并且只在该 decision 仍处于待确认时显示 —— 一次成功的快照解开锁之后，
     * 它自动消失（核对成功就不再需要“正在核对”）。
     */
    const [answerNotice, setAnswerNotice] = useState<{decisionId: string; conversationId: string;
        failed: boolean} | null>(null);
    /** 回收站面板内的结果/待确认提示：恢复的反馈要留在面板里，不能让用户关掉面板才看得到。 */
    const [trashNotice, setTrashNotice] = useState('');
    /** 目标行的恢复状态：只有这一行显示“正在恢复…”，失败与结果未知也留在这一行。 */
    const [restoreState, setRestoreState] = useState<RestoreState | null>(null);
    const [newProviderId, setNewProviderId] = useState('');
    const [snapshot, setSnapshot] = useState<core.Snapshot | null>(null);
    /**
     * The snapshot the newest render holds, readable from an answer that outlives its render.
     *
     * <p>`answer()` decides whether an approval may still be posted by looking at the <em>run</em> row that
     * owns it; a closure over the render's state would decide on a projection the user has already left.
     */
    const snapshotRef = useRef<core.Snapshot | null>(null);
    snapshotRef.current = snapshot;
    /**
     * The runs this page asked to stop and has not yet seen end, one fact per run.
     *
     * <p>A stop is not a page-level switch: two runs (different projects or conversations) can be stopping at
     * once, and their receipts are independent. A receipt, a refusal and a lost response each belong to the
     * run — and the attempt — that produced them, so no late answer can release another run's lock or reopen
     * an approval this page already asked to stop.
     */
    const [stopPending, setStopPending] = useState<StopRecords>({});
    const stopPendingRef = useRef<StopRecords>({});
    stopPendingRef.current = stopPending;
    /** 每次停止尝试的身份：旧回执不能删掉同一 run 上更新的尝试。 */
    const stopAttempts = useRef(0);
    const [tail, setTail] = useState<Tail | null>(null);
    const [adding, setAdding] = useState(false);
    const [showChanges, setShowChanges] = useState(false);
    const [managedChanges, setManagedChanges] = useState<{key: string; projection: WorkflowProjectionState} | null>(null);
    /** 手机上抽屉停在哪一层；桌面布局下永远是 closed（断点变化时由 `afterBreakpoint` 收起）。 */
    const [nav, setNav] = useState<NavState>('closed');
    /** 非空时打开“完整会话标题”的只读弹层：手机上标题只有一行，hover 提示又不存在。 */
    const [peekTitle, setPeekTitle] = useState('');
    /** 打开弹层前焦点在哪：弹层关掉后还回去，键盘用户不会掉到 body。 */
    const peekTrigger = useRef<HTMLElement | null>(null);
    /** 弹层本身：Tab 的最小焦点环只在它内部循环。 */
    const peekDialog = useRef<HTMLElement | null>(null);
    /** 打开“删除项目”确认框前焦点在哪：关掉后还回去（这个弹层现在也能用 Escape 关）。 */
    const deleteTrigger = useRef<HTMLElement | null>(null);
    /** 打开“移入回收站”确认框前焦点在哪：关掉后还回去，键盘用户不会掉到 body。 */
    const trashTrigger = useRef<HTMLElement | null>(null);
    /** 打开回收站面板前焦点在哪：关掉后还回去，而不是掉到 body。 */
    const trashEntryTrigger = useRef<HTMLElement | null>(null);
    /** 每次恢复一个令牌：旧回执不能写新项目、新面板的列表、错误或忙态。 */
    const restoreToken = useRef(0);
    const [composerDrafts, setComposerDrafts] = useState(() => new Map<string, VersionedComposerDraft>());
    const composerDraft = composerDrafts.get(conversationId);
    const [listSync, setListSync] = useState<Partial<Record<'active' | 'trash', {projectId: string; at: string}>>>({});
    const [advanced, setAdvanced] = useState(false);
    const [changesRevision, setChangesRevision] = useState(0);
    const [queue, setQueue] = useState<core.QueueState | null>(null);
    const [busy, setBusy] = useState(false);
    /**
     * The first-message draft of a new conversation. Undefined means "not chosen": the conversation's
     * stored default, if it has one, is the draft. Only the four values a submit carries leave here.
     */
    const [selection, setSelection] = useState<ExecutionSelection>({});
    /** What the CLI last reported for this conversation's provider and project; null until read. */
    const [catalog, setCatalog] = useState<core.ProviderCatalog | null>(null);
    /** Discovery's own failure text (a network error, a timeout), kept apart from page-level errors. */
    const [catalogProblem, setCatalogProblem] = useState('');
    const [catalogTimedOut, setCatalogTimedOut] = useState(false);
    /** The model whose own levels are being observed; undefined means "not chosen yet, use the row's". */
    const [observedModel, setObservedModel] = useState<string | null | undefined>(undefined);
    /** Bumped by the retry control: a fresh read is a new effect run, not a new poll loop. */
    const [catalogAttempt, setCatalogAttempt] = useState(0);
    const catalogRetryRequested = useRef(false);
    /** A legacy PUT is in flight; it disables the chips but not the composer. */
    const [executionBusy, setExecutionBusy] = useState(false);
    /** The project a confirmation is open for; null when nothing is being deleted. */
    const [deleting, setDeleting] = useState<core.Project | null>(null);
    /**
     * The send that is still waiting for its receipt, kept apart from the other page operations: a
     * conversation switch releases this spinner without enabling or cancelling a create/resume.
     */
    const [deliveryBusy, setDeliveryBusy] = useState(false);
    const [error, setError] = useState('');
    /**
     * The answers people are typing, keyed by decision id. A form belongs to one native request: reusing
     * it for the next request would answer a question the agent did not ask, so the draft never travels
     * with a selection or with a refresh of another decision.
     */
    const [drafts, setDrafts] = useState<Record<string, DecisionFields>>({});
    /**
     * The one message this conversation has not had confirmed yet. It is read back from the browser's
     * session storage on every switch, so a reload offers "retry the original message" instead of asking
     * the user to retype what the server may already have.
     */
    const [pending, setPending] = useState<SubmitIntent | null>(null);
    /**
     * The files chosen for each conversation's next message, keyed by conversation.
     *
     * <p>This cannot live in the composer: it remounts with `key={conversationId}`, and a draft has to
     * survive a conversation switch, a send retry and a failed delivery. Only an accepted message clears
     * one conversation's list.
     */
    const [attachments, setAttachments] = useState<Map<string, AttachmentDraft[]>>(new Map());
    /**
     * The server's own limits. Null means the read failed: adding files is disabled (this page will not
     * invent a limit), while typing and sending a text message keep working.
     */
    const [attachmentPolicy, setAttachmentPolicy] = useState<core.AttachmentPolicy | null>(null);
    /** Which conversation and generation the visible pending/error/busy line belongs to. */
    const [guard] = useState(createDeliveryGuard);
    /**
     * Which conversation's restore probes may still write: a read answers about one conversation at one
     * moment, and a card that is no longer on screen must not be brought back by a late answer.
     */
    const [probes] = useState(createProbeGuard);

    const tailRef = useRef<Tail | null>(null);
    tailRef.current = tail;
    const tailer = useRef<ReturnType<typeof createTailer> | null>(null);
    /**
     * One ended run's folded frames, read on demand through the bounded JSON page route.
     *
     * <p>This cache is per conversation: switching away clears it, and a late answer whose conversation is
     * no longer selected is dropped instead of landing in another conversation's timeline.
     */
    const [runProcesses, setRunProcesses] = useState<Record<string, LoadedRunProcess>>({});
    const runProcessesRef = useRef<Record<string, LoadedRunProcess>>({});
    runProcessesRef.current = runProcesses;
    const [processLoading, setProcessLoading] = useState<Record<string, boolean>>({});
    const [processError, setProcessError] = useState<Record<string, 'first' | 'more'>>({});
    /** conversationId:runId → the reader's fold choice; deliberately kept across same-page switches. */
    const [processOpen, setProcessOpen] = useState<Record<string, boolean>>({});
    /**
     * Turns whose public notes the reader has focused, selected or expanded. Their commentary is not moved
     * into the fold automatically: hiding the node under a live selection is not a fold, it is data loss for
     * the person reading it. Kept per conversation and run, so switching away and back does not reset it.
     */
    const [processHold, setProcessHold] = useState<Record<string, boolean>>({});
    const holdProcess = useCallback((key: string) => {
        setProcessHold(current => current[key] ? current : {...current, [key]: true});
    }, []);
    const processRequests = useRef(new Set<string>());
    /** The newest run's identity+state at the last poll, so a close is noticed exactly once. */
    const newestRef = useRef('');
    /**
     * The project and the list currently on screen, read at answer time rather than at click time: a
     * create issued in one project must not land in the list of another one that was selected meanwhile.
     */
    const projectRef = useRef('');
    projectRef.current = projectId;
    const conversationsRef = useRef<core.Conversation[]>([]);
    conversationsRef.current = conversations;
    /** The selected conversation as the newest render knows it: a trash answer must not act on an old one. */
    const conversationIdRef = useRef('');
    conversationIdRef.current = conversationId;
    const trashRef = useRef<core.Conversation[]>([]);
    trashRef.current = trash;
    /**
     * Which list answer may still be written: its project, its generation and its order. A poll, a project
     * switch, a move to the trash and an explicit open can all be in flight at once, and only the newest
     * answer for the project on screen is allowed to land.
     */
    const [lists] = useState(createListGuard);
    /** 一次恢复的回执只在同一项目、同一次恢复里才能写页面。 */
    const [restores] = useState(createRestoreGuard);
    /** The in-flight read of each list of each project, so a slow read is never overlapped. */
    const listReads = useRef(new Map<string, number>());
    /** The same two phases as a ref, so a read's own completion can read what was on screen before it. */
    const listPhaseRef = useRef<{active: ListPhase; trash: ListPhase}>({active: 'loading', trash: 'loading'});
    const listStaleRef = useRef<{active: boolean; trash: boolean}>({active: false, trash: false});
    /**
     * Which snapshot answer may still be shown: its conversation, its generation and its order. Every
     * read of the projection goes through it, because a late answer outlives the page that asked.
     */
    const [snapshots] = useState(createSnapshotGuard);
    /**
     * The same draft map, readable from an upload completion that outlives the render that started it.
     *
     * <p>Every write goes through `commitAttachments`, which updates this first, so a click and a late
     * progress event can never interleave on a stale list. A completion for a key that is no longer there
     * — removed, retried under a new key, or cleared by an accepted message — is dropped whole.
     */
    const attachmentsRef = useRef<Map<string, AttachmentDraft[]>>(attachments);
    /**
     * The policy as the newest render knows it: the durable draft slot's lifetime and cap come from the
     * server, and a completion that started in an older render must still write the current numbers.
     */
    const attachmentPolicyRef = useRef<core.AttachmentPolicy | null>(attachmentPolicy);
    attachmentPolicyRef.current = attachmentPolicy;
    /** The bytes behind each draft key: "retry" re-uploads the same file under a new key. */
    const attachmentFiles = useRef(new Map<string, File>());
    /** The in-flight upload of each draft key, so removing a card can abort it. */
    const attachmentUploads = useRef(new Map<string, AbortController>());
    const uploadQueue = useRef<Array<{conversationId: string; key: string; file: File}>>([]);
    const uploadsRunning = useRef(0);

    const project = useMemo(() => projects.find(item => item.projectId === projectId) ?? null, [projects, projectId]);
    /**
     * The row the header and chips read.
     *
     * <p>The list is the usual source, but admission is a fact the snapshot already carries: a submit
     * that locked the conversation must flip the chips even when the list re-read is slow or fails. The
     * revision is the server's own order, so a higher snapshot revision wins for the same conversation.
     */
    const conversation = useMemo(() => {
        const listed = conversations.find(item => item.conversationId === conversationId) ?? null;
        const fromSnapshot = snapshot?.conversation ?? null;
        if (!listed) return fromSnapshot;
        if (fromSnapshot?.conversationId === listed.conversationId
            && fromSnapshot.executionRevision > listed.executionRevision) return fromSnapshot;
        return listed;
    }, [conversations, conversationId, snapshot]);
    // A directory label and file endpoint must describe the same selected project/conversation.
    const changesConversation = conversation?.conversationId === conversationId
        && conversation.projectId === projectId ? conversation : null;
    const directoryUnverified = changesConversation?.executionState === 'LOCKED'
        && !changesConversation.executionLockedByRunId && changesConversation.executionRevision === 0;
    const changesScope = showChanges && changesConversation && returnWorkflowId && returnProjectId === projectId
        ? `${projectId}/${returnWorkflowId}/${conversationId}` : null;
    useEffect(() => {
        setManagedChanges(null);
        if (!changesScope || !returnWorkflowId) return;
        const controller = new AbortController();
        const {signal} = controller;
        const unclear = () => {if (!signal.aborted) setManagedChanges(null);};
        const tailer = createWorkflowTailer({
            publish: projection => {
                if (signal.aborted) return;
                if (navigator.onLine && projection?.snapshotComplete && !projection.needsSnapshot && !projection.needsUpgrade) {
                    setManagedChanges({key: changesScope, projection});
                } else unclear();
            },
            onError: unclear,
        });
        void readWorkflowReadiness(signal).then(({hostId}) => {
            if (!signal.aborted) tailer.follow({hostId, projectId, workflowId: returnWorkflowId});
        }).catch(unclear);
        window.addEventListener('offline', unclear);
        return () => {controller.abort(); tailer.stop(); window.removeEventListener('offline', unclear);};
    }, [changesScope, projectId, returnWorkflowId]);
    const changesWorkspace = changesScope && managedChanges?.key === changesScope
        ? boundWorkspace(managedChanges.projection, conversationId) : null;
    const provider = useMemo(
        () => providers.find(item => item.providerId === conversation?.providerId) ?? null,
        [providers, conversation]);
    /**
     * Why this conversation has no executor any more, or null while its provider is registered.
     *
     * <p>An existing conversation keeps the provider id it was created with. If that id is no longer in the
     * registry, the work cannot run: a new message and a model/effort write are both refused, and the page
     * never treats the absence as permission to use some default. The read has to have happened first, so
     * an unfinished `GET /api/providers` is not mistaken for a removed provider.
     */
    const executionUnavailable = providersRead
        ? providerUnavailableReason(conversation?.providerId ?? null, providers) : null;
    // Stop and display are different questions: the page shows the newest admission, but only a row that
    // is running, waiting or stopping has a process to interrupt (a queued row is not a stop target).
    const stoppable = stopTarget(snapshot?.runs);
    // The tail target is "the run producing output", not "the newest row": a queued successor must not
    // take the process log away from the run that is still writing (design §6.4).
    const target = tailTarget(snapshot?.runs);
    const newest = snapshot?.runs?.[0] ?? null;
    /**
     * 流的目标必须属于**当前会话**。
     *
     * <p>A→B 切换的那一帧里 `conversationId` 已经是 B，而 `snapshot` 还是 A 的（它在下一次渲染才清空）。
     * 直接用 `latestId` 打开就会发出 `path=B 的会话 + query=A 的 run` 这种交错请求，服务端只能回
     * NOT_FOUND。所以流只信“与当前会话同属”的快照：新会话的快照还没到时宁可不订阅。
     */
    const tailSnapshot = snapshot?.conversation?.conversationId === conversationId ? snapshot : null;
    const tailRun = tailTarget(tailSnapshot?.runs);
    const latestId = tailRun?.runId ?? '';
    const targetEnded = tailRun?.state === 'ENDED';

    /**
     * The phase the chips speak in. A legacy conversation keeps the stored list and has nothing to
     * discover; a locked one has nothing left to choose. Only a new conversation waits for discovery,
     * and a timeout offers retry while keeping an unconfirmed configuration from being frozen.
     */
    const editing = conversation?.executionState === 'EDITABLE';
    const readPhase = catalog ? catalogPhase(catalog) : 'unobserved';
    // A read that is known to have failed is a failure even when the last answer was "not observed":
    // otherwise the page would wait for a discovery nobody is running.
    const phase: CatalogPhase = !editing
        ? 'ready'
        : catalogTimedOut ? 'failed'
            : catalogProblem && readPhase !== 'ready' && readPhase !== 'stale' ? 'failed'
                : readPhase;
    const catalogMessage = catalogAdmissionMessage(catalog) || catalogProblem || (catalogTimedOut
        ? '读取 CLI 能力超时；重新读取并确认具体模型和思考强度后才能发送。'
        // The provider's own reported reason (bounded, server-side text) is the most useful sentence a
        // failed discovery has; without it the page can only say "failed" while the cause is already known.
        : catalog?.state === 'FAILED' && catalog.error ? catalog.error : '');
    /**
     * The first message freezes concrete observed values. Pending/failed discovery and an unresolved
     * default hold sending until the person can confirm a model and its own effort.
     */
    const currentExecution = conversation ? executionDraft(conversation, {...selection, catalog}) : null;
    const sendBlockedReason = executionUnavailable ?? (!editing ? null
        : phase === 'unobserved' || phase === 'loading' || phase === 'waiting'
            ? (phase === 'waiting'
            ? '服务端正在检查这个项目的能力，结果回来后会继续读取…'
            : '正在读取 CLI 能力…')
            : phase === 'failed' ? catalogMessage || '读取 CLI 能力失败；重新读取并确认具体配置后才能发送。'
                : currentExecution?.problem ?? null);
    // The composer is remounted per conversation, so its tray is read from the page's per-conversation map.
    const attachmentDrafts = attachments.get(conversationId) ?? NO_DRAFTS;
    /**
     * The attachment ids a pending message already carries. Those cards may not be removed or retried:
     * the frozen request would still name them, and a retry would send ids whose stored draft was deleted.
     * "放弃" releases them, because it drops the intent that quotes them.
     */
    const lockedAttachmentIds = pending?.status === 'PENDING'
        ? (pending.body.attachments ?? []).map(attachment => attachment.attachmentId)
        : NO_IDS;

    /**
     * The one place an answer becomes the snapshot on screen.
     *
     * <p>A response is not evidence about the page it arrives on: the user can have switched conversation
     * (or come back to the same one) while it was in flight, and two reads of one conversation can finish
     * out of order. The guard decides; a refused answer is dropped whole, so a slow older frame can never
     * roll the timeline back.
     */
    const applySnapshot = useCallback((ticket: SnapshotTicket, next: core.Snapshot) => {
        if (!snapshots.commit(ticket)) return false;
        const target = targetRef.current;
        if (target) {
            const {view, issue, delivered} = scopeWorkflowAnswerSnapshot(next, target);
            setAnswerLinkRead({issue, delivered});
            // An already-dispatched click must consult the scoped fact even before React paints it.
            snapshotRef.current = view;
            if (!view) {
                setSnapshot(null);
                setTail(null);
                return false;
            }
            next = view;
        }
        const newestRun = next.runs?.[0];
        const key = `${newestRun?.runId ?? ''}:${newestRun?.state ?? ''}`;
        if (key !== newestRef.current) {
            newestRef.current = key;
            // A run that closed is the moment the changes panel has something new to read.
            if (newestRun?.state === 'ENDED') setChangesRevision(value => value + 1);
        }
        setSnapshot(next);
        // 一次**成功且开始于未知结果之后**的快照是唯一能解开“结果待确认”的证据：服务端仍说 QUEUED
        // 且没有答案 → 可以重答；已是其它状态 → 卡片按服务端事实展示；不在快照里 → 卡片也不再存在。
        // 读失败不会走到这里，锁保持。
        setUnconfirmed(current => {
            const ids = Object.keys(current);
            if (ids.length === 0) return current;
            const open = next.decisions ?? [];
            const closed = next.closedDecisions ?? [];
            const conversationId = next.conversation?.conversationId ?? '';
            let changed = false;
            const remaining = {...current};
            for (const decisionId of Object.keys(current)) {
                const entry = current[decisionId];
                // Only this conversation's decisions.
                if (entry.conversationId !== conversationId) continue;
                // A snapshot that started *before* the unknown result may still describe the world before
                // the POST; one from a later visit of the conversation is authoritative again (the
                // sequence restarts when the page re-enters a conversation).
                if (ticket.generation === entry.generation && ticket.seq <= entry.since) continue;
                delete remaining[decisionId];
                changed = true;
            }
            return changed ? remaining : current;
        });
        return true;
    }, [snapshots]);

    const invalidateAnswerRead = useCallback((ticket: SnapshotTicket) => {
        if (!targetRef.current || !snapshots.commit(ticket)) return false;
        snapshotRef.current = null;
        setSnapshot(null);
        setTail(null);
        setAnswerLinkRead({issue: '未能核对链接所指的提问，请等待重新读取。'});
        return true;
    }, [snapshots]);

    useEffect(() => {
        void Promise.all([core.listProjects(), core.listProviders()])
            .then(([nextProjects, nextProviders]) => {
                setProviders(nextProviders);
                setProvidersRead(true);
                setProjects(nextProjects);
                if (!projectRef.current) {
                    const target = targetRef.current;
                    const preferred = nextProjects.find(item => item.projectId === (target?.projectId ?? returnProjectId));
                    if (target && !preferred) setAnswerLinkRead({issue: '无法打开待答提问所属项目。'});
                    else chooseProject(preferred?.projectId ?? nextProjects[0]?.projectId ?? '');
                }
            })
            .catch(cause => setError(message(cause)));
    }, []);

    // The upload limits belong to the deployment, so they are read once instead of being hard-coded here.
    // A failed read disables adding files; it is not a page-level error, because a message without files
    // still works and retrying the read would only matter to a feature the user may not want.
    useEffect(() => {
        const controller = new AbortController();
        core.attachmentPolicy(controller.signal)
            .then(next => { if (!controller.signal.aborted) setAttachmentPolicy(next); })
            .catch(() => { /* the "+" stays disabled and says so */ });
        return () => controller.abort();
    }, []);

    // The queue is read on its own cadence: `paused` and `ready` are server facts that no run frame
    // carries, and a page that only re-read them after its own actions would hide a restart.
    useEffect(() => {
        const controller = new AbortController();
        const read = () => core.queueState(controller.signal)
            .then(next => { if (!controller.signal.aborted) setQueue(next); })
            .catch(() => { /* the next tick retries; a failed read is not a page-level error */ });
        void read();
        const timer = setInterval(() => void read(), QUEUE_POLL_MS);
        return () => { controller.abort(); clearInterval(timer); };
    }, []);

    // 断点变化只做一件事：变宽时收起抽屉。变窄保留层级，用户转屏回来还在原来那一层；
    // 初始不必强制，因为导航状态本来就以 closed 开始。
    useEffect(() => {
        const query = window.matchMedia('(max-width:1080px)');
        // `matches` 才是“窄”：afterBreakpoint 的第二个参数是 narrow，不能取反。
        const change = (event: MediaQueryListEvent) => setNav(current => afterBreakpoint(current, event.matches));
        query.addEventListener('change', change);
        return () => query.removeEventListener('change', change);
    }, []);

    useEffect(() => {
        if (targetRef.current || !returnProjectId || focusRestored.current) return;
        if (document.activeElement !== document.body) {
            focusRestored.current = true;
            return;
        }
        const toggle = navigationToggle.current;
        const target = toggle?.getClientRects().length ? toggle
            : workflowEntry.current ?? (providersRead || error ? addProjectButton.current : null);
        if (!target) return;
        target.focus({preventScroll: true});
        focusRestored.current = document.activeElement === target;
    }, [returnProjectId, projectId, providersRead, error]);

    useEffect(() => {
        const target = targetRef.current;
        if (!target || snapshot?.conversation?.conversationId !== target.conversationId) return;
        if (!answerableWorkflowDecisions(snapshot, target).includes(target.decisionId)) return;
        const frame = requestAnimationFrame(() => {
            if (targetRef.current !== target || document.activeElement !== document.body) return;
            const current = snapshotRef.current;
            if (!current || !answerableWorkflowDecisions(current, target).includes(target.decisionId)) return;
            const card = document.getElementById(`decision-card-${target.decisionId}`);
            if (!card || card === focusedAnswer.current) return;
            card.focus({preventScroll: true});
            const timeline = card.closest<HTMLElement>('.timeline');
            const question = card.querySelector('.decision-question');
            if (timeline && question) {
                // Centering a tall card can clip its first question above the scrollport.
                const stem = question.getBoundingClientRect();
                const cardTop = card.getBoundingClientRect().top;
                const inset = 8;
                const top = stem.bottom - cardTop <= timeline.clientHeight - inset ? cardTop : stem.top;
                timeline.scrollTop += top - timeline.getBoundingClientRect().top - inset;
            }
            focusedAnswer.current = card;
        });
        return () => cancelAnimationFrame(frame);
    }, [snapshot, tail?.runId]);

    // A run this page asked to stop is released only by an authoritative read that says it ended: a lost
    // stop receipt must not leave approvals open forever, and it must not reopen them either. Only the run
    // that just ended loses its fact; another run's unknown stop stays exactly as it was.
    useEffect(() => {
        if (Object.keys(stopPending).length === 0) return;
        const settled = releaseEnded(stopPending, snapshot?.runs ?? []);
        if (settled === stopPending) return;
        stopPendingRef.current = settled;
        setStopPending(settled);
    }, [snapshot?.runs, stopPending]);

    // The provider the next conversation uses: a valid project default, else the only supported provider,
    // else nothing — a legacy project with no default has to be told which vendor to run.
    useEffect(() => {
        setNewProviderId(initialProviderId(providers, project?.defaultProviderId ?? null) ?? '');
    }, [projectId, providers, project?.defaultProviderId]);

    /**
     * Reads one of the project's two lists and writes it only while that answer is still current.
     *
     * <p>The ticket names the project the request must be made for, so a request can never be issued for
     * a list the guard no longer belongs to. Success and failure use the **same** permission
     * (`lists.current`): an answer — or a rejection — from a project the page has left may not write
     * anything, and an answer older than one already written is dropped whole.
     *
     * <p>Two kinds of read exist. A poll yields to an in-flight read of the same list (`null`), because
     * four seconds later there is another. A **fresh** read — the one a mutation needs — is never skipped:
     * it runs beside the older request and wins by sequence, so “the list after the change” is always a
     * read that started after the change. That is what makes an unknown delete's reconciliation real
     * instead of a `null` mistaken for a fact.
     *
     * <p>`allow` is the caller's own ownership check (a restore's derived reads): when it says no, nothing
     * is written even though the ticket is still current.
     *
     * <p>`adopt` is for the first read of a project: it selects the first row when nothing is selected.
     * A fresh read additionally reconciles the selection: the list and the selection may never disagree,
     * so a selected row the server no longer lists is treated exactly like a confirmed move (first
     * survivor, local work stopped, no touch). A poll does neither — polling never navigates.
     */
    const readConversations = useCallback(async (kind: string,
                                                options: {signal?: AbortSignal; adopt?: boolean;
                                                    fresh?: boolean; allow?: () => boolean} = {})
        : Promise<core.Conversation[] | null> => {
        const ticket = lists.begin(kind as 'active' | 'trash');
        if (!ticket.projectId) return null;        const slot = `${ticket.generation}\u0000${ticket.kind}`;
        // A poll never overlaps itself; a fresh read is exactly the read a mutation is waiting for.
        // The slot is counted per request, so one finishing request cannot release a slot another one
        // still occupies (that would let a poll overlap the request it was supposed to wait for).
        const busyCount = listReads.current.get(slot) ?? 0;
        if (busyCount > 0 && !options.fresh) return null;
        listReads.current.set(slot, busyCount + 1);
        // A list with no answer yet says “loading”; a list that already has rows keeps them while it is
        // re-read, because a poll must never blink the column empty.
        if (listPhaseRef.current[ticket.kind] !== 'ready') setListPhase(ticket.kind, 'loading');
        try {
            const next = await core.listConversations(ticket.projectId, ticket.kind === LIST_TRASH,
                options.signal);
            // An aborted read (the effect was cleaned up) is not an answer about this page either.
            if (options.signal?.aborted) return null;
            // The caller's own ownership (a restore that was closed) and the list's are both required.
            if (options.allow && !options.allow()) return null;
            if (!lists.commit(ticket)) return null;
            const at = new Date().toISOString();
            setListSync(current => ({...current, [ticket.kind]: {projectId: ticket.projectId, at}}));
            setListPhase(ticket.kind, 'ready');
            if (ticket.kind === LIST_TRASH) {
                setTrash(next);
                trashRef.current = next;
                return next;
            }
            setConversations(next);
            conversationsRef.current = next;
            if (options.adopt) {
                const target = targetRef.current;
                if (target?.projectId === ticket.projectId) {
                    const found = next.some(item => item.conversationId === target.conversationId);
                    setConversationId(found ? target.conversationId : '');
                    if (!found) setAnswerLinkRead({issue: '无法打开待答提问所属会话。'});
                } else setConversationId(current => next.some(item => item.conversationId === current)
                    ? current : next[0]?.conversationId ?? '');
                return next;
            }
            if (options.fresh) reconcileSelection(next);
            return next;
        } catch (cause) {
            if (options.signal?.aborted) return null;
            // R-05: an obsolete request's failure may not set the current project's error/stale state.
            if (!lists.current(ticket)) return null;
            if (options.allow && !options.allow()) return null;
            // A first read that fails is a failure, not an empty project; a refresh that fails keeps the
            // rows on screen and only says the list is not up to date. Neither pops a page-level alert.
            setListPhase(ticket.kind, listPhaseRef.current[ticket.kind] === 'ready' ? 'ready' : 'error',
                {stale: listPhaseRef.current[ticket.kind] === 'ready'});
            return null;
        } finally {
            const remaining = (listReads.current.get(slot) ?? 1) - 1;
            if (remaining > 0) listReads.current.set(slot, remaining);
            else listReads.current.delete(slot);
        }
    }, [lists]);

    /**
     * 服务端的列表已经不再列出当前会话：它不在了，页面不能继续拿它当正文。
     *
     * <p>按与“确认移入”完全相同的规则处理：选剩下的排序首条（空列表就清空选中），停掉它的本地工作
     * （上传、草稿、待确认消息），不 touch —— 自动首选不是一次打开。只在权威读取（`fresh`）里做，
     * 因为轮询不是导航。
     */
    function reconcileSelection(next: core.Conversation[]) {
        const selected = conversationIdRef.current;
        if (!selected || next.some(item => item.conversationId === selected)) return;
        if (targetRef.current?.conversationId === selected) {
            setConversationId('');
            setAnswerLinkRead({issue: '无法打开待答提问所属会话。'});
            return;
        }
        const settled = trashOutcome({conversations: next, selectedId: selected, conversationId: selected});
        setConversationId(settled.selectedId);
        forgetConversationWork(selected);
    }

    /** 一个列表的重试：只重新读取，不改选中，也不把失败当成空列表。 */
    function retryList(kind: 'active' | 'trash') {
        // A retry is the user asking for the server's current answer, so it must not be skipped behind a
        // poll that is already in flight; the first read may adopt the first row when nothing is selected.
        void readConversations(kind, {
            fresh: true,
            adopt: kind === LIST_ACTIVE && !conversationIdRef.current,
        });
    }

    /** 一个列表的状态；`stale` 只用于“已有内容、这次刷新没读到”。 */
    function setListPhase(kind: 'active' | 'trash', phase: 'loading' | 'ready' | 'error',
                          options: {stale?: boolean} = {}) {
        listPhaseRef.current = {...listPhaseRef.current, [kind]: phase};
        setListPhases(listPhaseRef.current);
        const stale = options.stale ?? false;
        listStaleRef.current = {...listStaleRef.current, [kind]: stale};
        setListStale(listStaleRef.current);
    }

    // The project's lists: the active one adopts its first row (a project switch is a navigation), the
    // trash is read here too so the entry can say how many rows it holds without being opened first.
    useEffect(() => {
        lists.enter(projectId);
        // A new project starts from “loading”: the previous project's rows must not stand in for it.
        setListPhase(LIST_ACTIVE, 'loading');
        setListPhase(LIST_TRASH, 'loading');
        if (!projectId) {
            setConversations([]);
            setConversationId('');
            setTrash([]);
            return;
        }
        const controller = new AbortController();
        void readConversations(LIST_ACTIVE, {signal: controller.signal, adopt: true});
        void readConversations(LIST_TRASH, {signal: controller.signal});
        return () => controller.abort();
    }, [projectId, lists, readConversations]);

    // 切会话（同项目内的 openConversation、创建后的新会话、对账选中）也是离开一页：那一页的忙态与
    // 在飞操作都不属于新页面。项目切换另有 chooseProject 的同一处理；这里是它没走 chooseProject 的补充。
    useEffect(() => {
        releaseBusy();
    }, [projectId, conversationId]);

    // The list has its own cadence, independent of the selected conversation: a dot, a title and an order
    // can change because another tab answered a question or the server accepted a message. A poll only
    // rewrites the list; it never changes the selection, and a request is never overlapped with itself.
    // Becoming visible reads at once, because a background tab's timers are throttled or stopped.
    useEffect(() => {
        if (!projectId) return;
        const controller = new AbortController();
        const read = () => {
            if (controller.signal.aborted) return;
            void readConversations(LIST_ACTIVE, {signal: controller.signal});
        };
        const timer = setInterval(read, LIST_POLL_MS);
        const visible = () => {
            if (document.visibilityState !== 'visible') return;
            read();
            // The trash is only re-read when the user can see it: its contents are not on a 4s cadence,
            // so this re-read is *fresh* — it must never be swallowed by a restore's derived read that
            // happens to be in flight (that answer was captured before this moment and is not the truth).
            if (trashOpen) void readConversations(LIST_TRASH, {fresh: true, signal: controller.signal});
        };
        document.addEventListener('visibilitychange', visible);
        return () => {
            controller.abort();
            clearInterval(timer);
            document.removeEventListener('visibilitychange', visible);
        };
    }, [projectId, trashOpen, readConversations]);

    // Opening the panel is an explicit read: another tab may have moved something away since the last one.
    // It is a *fresh* read, so a stale read left over from a closed restore cannot make the panel open with
    // no answer at all.
    useEffect(() => {
        if (!trashOpen || !projectId) return;
        const controller = new AbortController();
        void readConversations(LIST_TRASH, {fresh: true, signal: controller.signal});
        return () => controller.abort();
    }, [trashOpen, projectId, readConversations]);

    // A pending intent is per conversation: switching shows that conversation's own unconfirmed message,
    // never another one's, and never a draft the user already edited here.
    useEffect(() => {
        enterConversation({
            guard,
            storage: browserStorage(),
            conversationId,
            visible: {pending: setPending, busy: setDeliveryBusy},
        });
    }, [conversationId, guard]);

    // A restore probe belongs to the conversation that issued it. Entering another conversation voids
    // every answer still in flight; re-entering the same one does not, because StrictMode mounts this
    // effect twice and the reads the first mount started are still the right reads.
    useEffect(() => {
        probes.enter(conversationId);
    }, [conversationId, probes]);

    /**
     * A reload loses every byte, but not what the server already stored: this conversation's ready cards
     * are read back from session storage, so the message can be finished without choosing the files again.
     * Uploading and failed cards are not there on purpose — their bytes existed only in the page that is
     * gone, and a card without an id could not be sent.
     *
     * <p>The read happens once per conversation, and only when this page does not already own that list.
     * The policy may arrive after the first read; the effect runs again then, using the server's own draft
     * lifetime, and the "already owned" check keeps a re-read from resurrecting a card the user removed.
     *
     * <p>The cards are shown at once; the server is asked about each of them right after, because the slot
     * may describe a draft that has since been collected, deleted or bound.
     */
    useEffect(() => {
        if (!conversationId || attachmentsRef.current.has(conversationId)) return;
        const policy = attachmentPolicyRef.current;
        const restored = loadDrafts(browserStorage(), conversationId, {
            ttlSeconds: policy?.draftTtlSeconds,
            maxFiles: policy?.maxFilesPerMessage,
        });
        if (restored.length === 0) return;
        commitAttachments(conversationId, mergeDrafts([], restored));
        verifyRestored(conversationId, restored);
    }, [conversationId, attachmentPolicy]);

    useEffect(() => {
        setSnapshot(null);
        setTail(null);
        setRunProcesses({});
        setProcessLoading({});
        setProcessError({});
        // Switching conversations voids every answer still in flight, including this conversation's own
        // earlier frame when the user comes back to it (A→B→A).
        snapshots.enter(conversationId);
        if (!conversationId) return;
        const controller = new AbortController();
        const ticket = snapshots.begin();
        core.conversationSnapshot(ticket.conversationId, 50, controller.signal)
            .then(next => applySnapshot(ticket, next))
            .catch(cause => {
                if (!controller.signal.aborted && (!targetRef.current || invalidateAnswerRead(ticket))) {
                    setError(message(cause));
                }
            });
        return () => controller.abort();
    }, [conversationId, snapshots, applySnapshot, invalidateAnswerRead]);

    // A new conversation starts from no draft: its own stored model/effort (if any) is the draft, and
    // the observation must be made for it rather than inherited from the conversation the user left.
    useEffect(() => {
        setSelection({});
        setObservedModel(undefined);
        catalogRetryRequested.current = false;
        setCatalog(null);
        setCatalogProblem('');
        setCatalogTimedOut(false);
        setExecutionBusy(false);
    }, [conversationId]);

    /**
     * Reads what the CLI can run for this conversation's provider and project, and starts a discovery
     * when nothing has been observed yet.
     *
     * <p>A new conversation polls an observation every ~800ms until it resolves, because the effort
     * menu depends on the selected model's own levels. The whole wait is capped and offers retry on
     * failure. A legacy conversation keeps the single read it
     * always did — no refresh, no lock, no revision.
     */
    useEffect(() => {
        const current = conversation;
        if (!current?.providerId || current.executionState === 'LOCKED') return;
        // A conversation whose executor is gone has nothing to observe: the registry read is the answer,
        // and asking the server for a removed provider's catalog would only add a guaranteed 404.
        if (executionUnavailable) return;
        const editingNow = current.executionState === 'EDITABLE';
        const providerId = current.providerId;
        const projectId = current.projectId;
        // The conversation's current model, unless the user has already picked another one.
        const modelId = editingNow
            ? (observedModel !== undefined ? observedModel : (current.modelId ?? null))
            : null;
        // `nextCatalogRequest` reads the conversation's model; for an edited draft that is the model
        // the user just picked, not the (still empty) stored one.
        const view = editingNow ? {...current, modelId} : current;
        const controller = new AbortController();
        const deadline = Date.now() + CATALOG_TIMEOUT_MS;
        let refreshed = false;

        setCatalog(null);
        setCatalogProblem('');
        setCatalogTimedOut(false);

        const read = () => core.providerCatalog(providerId, projectId, modelId, controller.signal);

        const run = async () => {
            let next: core.ProviderCatalog;
            try {
                next = await read();
            } catch (cause) {
                if (!controller.signal.aborted) setCatalogProblem(message(cause));
                return;
            }
            for (;;) {
                if (controller.signal.aborted) return;
                setCatalog(next);
                // READY carrying a different model's levels is not an observation of the selected model.
                const wrongModel = editingNow && next.state === 'READY' && modelId !== null
                    && next.modelId !== modelId;
                const decision = nextCatalogRequest(view, next, {retry: catalogRetryRequested.current});
                if (!refreshed && editingNow && (decision.refresh || wrongModel)) {
                    refreshed = true;
                    try {
                        await core.refreshProviderCatalog(providerId,
                            {projectId, requestedModelId: modelId}, controller.signal);
                        if (!controller.signal.aborted) catalogRetryRequested.current = false;
                    } catch (cause) {
                        // A merged/losing refresh is not a dead end: the catalog read still reports progress.
                        if ((cause as {code?: string})?.code !== 'STATE_CONFLICT'
                            && !controller.signal.aborted) {
                            setCatalogProblem(message(cause));
                            return;
                        }
                    }
                } else if (!decision.poll && !wrongModel
                    && !(refreshed && next.state === 'NOT_OBSERVED')) {
                    return;
                }
                if (Date.now() >= deadline) {
                    if (!controller.signal.aborted) setCatalogTimedOut(true);
                    return;
                }
                await pause(CATALOG_POLL_MS, controller.signal);
                if (controller.signal.aborted) return;
                try {
                    next = await read();
                } catch (cause) {
                    if (!controller.signal.aborted) setCatalogProblem(message(cause));
                    return;
                }
            }
        };
        void run();
        return () => controller.abort();
    }, [conversation?.conversationId, conversation?.providerId, conversation?.projectId,
        conversation?.executionState, observedModel, catalogAttempt, executionUnavailable]);

    /**
     * Re-reads the conversation list of the project on screen.
     *
     * <p>An accepted submit can rename the conversation (the first message titles it) and lock it, and
     * the header reads the list item before the snapshot's copy. Without this the new name and the
     * locked chips would only appear after switching projects. It is not a navigation: the selection is
     * never touched, and an answer for another project (or an older one) is dropped by the guard.
     */
    const refreshConversations = useCallback(async () => {
        // A mutation just changed something: this read must be issued after it, never skipped behind a poll.
        await readConversations(LIST_ACTIVE, {fresh: true});
    }, [readConversations]);

    /**
     * Re-reads the authoritative projection; the only way this page learns that something changed.
     *
     * <p>Returns whether a valid, newer answer was actually applied. Callers that must not act on a guess
     * (an answer whose result is unconfirmed) depend on that: “I asked” is not “I know”.
     */
    const refresh = useCallback(async (): Promise<boolean> => {
        const ticket = snapshots.begin();
        if (!ticket.conversationId) return false;
        try {
            const next = await core.conversationSnapshot(ticket.conversationId);
            if (!snapshots.accepts(ticket)) return false;
            return applySnapshot(ticket, next);
        } catch (cause) {
            if (snapshots.accepts(ticket)) {
                invalidateAnswerRead(ticket);
                setError(message(cause));
            }
            return false;
        }
    }, [snapshots, applySnapshot, invalidateAnswerRead]);

    // One tail per target run, owned by the tailer. A run that just closed is the same tail it was while
    // it was running, so it is handed back and resumes at its own applied cursor; a new tail replays from
    // revision 0 and never from the snapshot's cursor, which says what the server wrote, not what this
    // page applied. The tailer is what decides when a dropped stream is retried.
    //
    // `latestId` only ever comes from a snapshot of this conversation (see `tailSnapshot`), so the pair the
    // client sends is always owned by one conversation; a switch closes the old tail instead of reusing it.
    useEffect(() => {
        if (!conversationId || !latestId) { tailer.current?.close(); setTail(null); return; }
        const ownedConversation = conversationId;
        const store = createTailer({
            open: ({runId, after, signal, onFrame}) => core.tailRun(ownedConversation, runId, after, signal, onFrame),
            publish: setTail,
            stopOnTerminal: targetEnded,
        });
        tailer.current = store;
        store.follow(latestId, tailRef.current?.runId === latestId ? tailRef.current : null);
        return () => store.stop();
    }, [conversationId, latestId, targetEnded]);

    /**
     * Reads one turn's stored process on demand.
     *
     * <p>History is a finite JSON page (`after`/`limit`), never an SSE subscription: an ended run's stream
     * would stay open and poll, and the deployment limits streams per actor. The first call reads a page; a
     * later call continues from this run's own `nextAfter`. Frames are folded by the same reducer as the
     * live tail, so a tool's start and end are one activity whether it arrived live or from storage.
     */
    const loadRunProcess = useCallback(async (runId: string) => {
        const ownedConversation = conversationIdRef.current;
        if (!ownedConversation) return;
        const key = `${ownedConversation}:${runId}`;
        if (processRequests.current.has(key)) return;
        const prior = runProcessesRef.current[runId];
        if (prior?.complete) return;
        processRequests.current.add(key);
        setProcessLoading(current => ({...current, [runId]: true}));
        setProcessError(current => {
            if (!current[runId]) return current;
            const next = {...current};
            delete next[runId];
            return next;
        });
        try {
            const page = await core.runEventsPage(ownedConversation, runId, prior?.nextAfter ?? 0, 100);
            if (conversationIdRef.current !== ownedConversation) return;
            let folded: Tail = prior
                ? {runId, cursor: prior.cursor, seen: new Set<string>(), text: prior.text,
                    segments: prior.segments, parts: prior.parts, steps: prior.steps, terminal: prior.terminal,
                    gaps: 0, pendingPhases: prior.pendingPhases ?? {}}
                : createTail(runId, 0);
            // The page is ascending and starts after what this run already folded; the reducer's event-id and
            // cursor rules keep a replayed page from duplicating text or moving the cursor backwards.
            for (const frame of page.events) folded = reduceTail(folded, frame);
            const loaded: LoadedRunProcess = {
                runId,
                run: page.run ?? prior?.run ?? null,
                steps: folded.steps,
                segments: folded.segments,
                parts: folded.parts,
                text: folded.text,
                terminal: folded.terminal,
                cursor: folded.cursor,
                nextAfter: page.nextAfter,
                hasMore: page.hasMore,
                complete: page.complete,
                pendingPhases: folded.pendingPhases,
            };
            setRunProcesses(current => ({...current, [runId]: loaded}));
        } catch {
            if (conversationIdRef.current === ownedConversation) {
                setProcessError(current => ({...current, [runId]: prior ? 'more' : 'first'}));
            }
        } finally {
            processRequests.current.delete(key);
            if (conversationIdRef.current === ownedConversation) {
                setProcessLoading(current => {
                    if (!current[runId]) return current;
                    const next = {...current};
                    delete next[runId];
                    return next;
                });
            }
        }
    }, []);

    // A terminal frame says the run is about to close; the row that closes it is written at settlement,
    // so one explicit re-read turns "the stream ended" into "the stored ending is on screen".
    useEffect(() => {
        if (!tail?.terminal) return;
        const timer = setTimeout(() => void refresh(), 600);
        return () => clearTimeout(timer);
    }, [tail?.terminal, refresh]);

    // The projection is re-read on a slow cadence whatever the run state: another tab can queue a run,
    // and a page that only polls while it already knows about a run would never learn that it started.
    // The stream carries the text; this loop carries "a run exists / a run closed".
    useEffect(() => {
        if (!conversationId) return;
        const timer = setInterval(() => {
            const ticket = snapshots.begin();
            void core.conversationSnapshot(ticket.conversationId)
                .then(next => applySnapshot(ticket, next))
                .catch(() => invalidateAnswerRead(ticket));
        }, END_POLL_MS);
        return () => clearInterval(timer);
    }, [conversationId, snapshots, applySnapshot, invalidateAnswerRead]);

    async function createConversation() {
        if (!projectId || !newProviderId || busy) return;
        // The answer belongs to the project the request was issued in, not to whichever project the rail
        // shows when it arrives.
        const claim = createClaim(projectId);
        const token = beginBusy();
        try {
            const created = await core.createConversation({projectId: claim.projectId, providerId: newProviderId});
            const settled = settleCreate({
                claim,
                projectId: projectRef.current,
                conversations: conversationsRef.current,
                created,
            });
            if (!settled) return;
            // Insert and navigate in one action: the header must never name a conversation the list lacks.
            setConversations(settled.conversations);
            setConversationId(settled.conversationId);
            setNav(selectConversation());
        } catch (cause) {
            setError(message(cause));
        } finally {
            endBusy(token);
        }
    }

    /**
     * The one place an explicit open is recorded: the user clicked a conversation (or its link).
     *
     * <p>Opening is reading, and reading is not using: the list's order is the server's
     * `lastUsedAt`, written only when a new message is first accepted. Clicking, browsing, answering a
     * review question, background output and replays never reorder the list, so this function changes
     * the selection and nothing else — it makes no request at all.
     */
    function openConversation(nextConversationId: string) {
        if (!nextConversationId) return;
        exitDirectedAnswer();
        // 打开另一个会话就是离开这一页：它的忙态不能跟着带过去。
        releaseBusy();
        setConversationId(nextConversationId);
        setNav(selectConversation());
    }

    function exitDirectedAnswer() {
        if (!targetRef.current) return;
        leaveAnswer();
        targetRef.current = null;
        setAnswerLinkRead({issue: ''});
        setAnswerLinkReceipt(null);
    }

    /**
    /**
     * 打开移入回收站的确认框，并记下焦点从哪里来。
     *
     * <p>确认框关掉之后（取消、失败、成功）都把焦点还回那个入口；如果入口已经随行一起消失，
     * 就交给 {@link focusAfterTrash} 去新选中的那一行。
     */
    function askTrash(item: core.Conversation) {
        trashTrigger.current = document.activeElement instanceof HTMLElement ? document.activeElement : null;
        setTrashing(item);
    }

    /** 关掉确认框并把焦点还回去；入口已卸载时什么也不做。 */
    function closeTrashConfirm() {
        const target = trashTrigger.current;
        trashTrigger.current = null;
        setTrashing(null);
        if (target?.isConnected) target.focus({preventScroll: true});
    }

    /** 删除项目是同一个确认弹层：Escape/取消之后，焦点也回到打开它的那一行。 */
    function closeDeleteConfirm() {
        const target = deleteTrigger.current;
        deleteTrigger.current = null;
        setDeleting(null);
        if (target?.isConnected) target.focus({preventScroll: true});
    }

    /** 被移走的正是当前会话时，焦点跟着选择走：新选中的行，或者列表为空时的新建入口。 */
    function focusAfterTrash() {
        requestAnimationFrame(() => {
            const row = document.querySelector<HTMLElement>('.conversation-item.selected');
            const create = document.querySelector<HTMLElement>('.conversation-list .icon-button[aria-label="新会话"]');
            (row ?? create)?.focus({preventScroll: true});
        });
    }

    /**
     * Moves one conversation into the trash, after the confirmation.
     *
     * <p>Nothing is deleted: the server keeps messages, runs, reviews and attachments, and the row can be
     * restored. What this page must do is stop working for that conversation — a stream, an upload or a
     * draft that outlived the move would only write into a conversation the user put away.
     *
     * <p>The selection follows the confirmed rule: if the current conversation was the one moved, the first
     * remaining row is selected; if it was another one, the selection does not move at all.
     */
    async function moveToTrash(item: core.Conversation) {
        if (trashBusy) return;
        setTrashBusy(true);
        try {
            await core.trashConversation(item.conversationId);
            const settled = trashOutcome({
                conversations: conversationsRef.current,
                selectedId: conversationIdRef.current,
                conversationId: item.conversationId,
            });
            conversationsRef.current = settled.conversations;
            setConversations(settled.conversations);
            if (settled.selectedId !== conversationIdRef.current) {
                setConversationId(settled.selectedId);
                // 自动首选不是一次打开：只移焦点，不记录使用时间。
                focusAfterTrash();
            }
            forgetConversationWork(item.conversationId);
            // Everything in flight about this list was decided before the move; the reads below replace it.
            lists.invalidate();
            void refreshConversations();
            void readConversations(LIST_TRASH, {fresh: true});
            setNotice('已移入回收站，可在回收站恢复。');
        } catch (cause) {
            const known = trashFailure(cause);
            if (known) {
                setError(known);
                // A 404 means the row is not there any more: reconcile instead of only promising a re-read.
                if ((cause as {status?: number})?.status === 404) await reconcileTrash(item.conversationId);
            } else if (trashUnknown(cause)) {
                // The request may or may not have committed. Say exactly that, then read the server's own
                // state and let it decide whether the row leaves the list — never guess either way.
                setError(TRASH_UNKNOWN_TEXT);
                await reconcileTrash(item.conversationId);
            } else {
                setError(TRASH_REJECTED_TEXT);
            }
        } finally {
            setTrashBusy(false);
            closeTrashConfirm();
        }
    }

    /**
     * A trash request whose outcome is unknown: read the list again and follow it.
     *
     * <p>Only the server's answer moves the row. If it is gone, the same selection rule as a confirmed
     * move applies (a current conversation is replaced by the first remaining one) and this page stops
     * working for it; if it is still there, the row stays and the user can try again.
     *
     * <p>The read is a **fresh** one: the delete may have committed while an older list request was in
     * flight, and that older answer describes the world before the delete. Invalidating first plus a fresh
     * read guarantees the answer this reconciliation acts on started after the delete — a skipped read
     * (`null`) is not evidence about the server.
     */
    async function reconcileTrash(conversationId: string) {
        lists.invalidate();
        const next = await readConversations(LIST_ACTIVE, {fresh: true});
        if (!next) {
            // No authoritative answer: keep the row and let the user retry; never guess either way.
            void readConversations(LIST_TRASH, {fresh: true});
            return;
        }
        if (next.some(item => item.conversationId === conversationId)) {
            void readConversations(LIST_TRASH, {fresh: true});
            return;
        }
        // The server confirms it is gone: the same settlement as a confirmed move (no touch).
        // The fresh read above already reconciled the selection (first survivor, local work stopped); a row
        // that was not selected still has its own drafts to release.
        if (conversationId !== conversationIdRef.current) forgetConversationWork(conversationId);
        focusAfterTrash();
        void readConversations(LIST_TRASH, {fresh: true});
    }

    /**
     * Takes one conversation out of the trash.
     *
     * <p>Restoring is not opening: the server keeps the old `lastUsedAt`, so the row comes back where the
     * user-operation order puts it, and nothing is selected or resumed. The list is re-read because only
     * the server knows that position.
     *
     * <p>Every outcome is shown inside the trash panel: the target row says it is restoring, and a failure
     * or an unknown result is written there too — closing the panel to read the page behind it is not an
     * acceptable way to find out whether the restore worked. An unknown result is never reported as either
     * success or failure: both lists are re-read and the server's own answer decides whether the row leaves.
     *
     * <p>The project and the restore token are captured before the request: a project switch, a newer
     * restore or a reopened panel voids this answer before it may write anything at all.
     */
    async function restoreFromTrash(item: core.Conversation) {
        if (trashBusy) return;
        const project = projectRef.current;
        const token = restores.begin(project);
        /** 这条回执还属于当前项目、当前一次恢复：任何写状态之前先问它。 */
        const owns = () => restores.accepts(projectRef.current, token);
        setTrashBusy(true);
        setTrashNotice('');
        setRestoreState({conversationId: item.conversationId, phase: 'busy', message: ''});
        try {
            const restored = await core.restoreConversation(item.conversationId);
            if (!owns()) return;
            await settleRestored(item.conversationId, restored?.projectId ?? project);
        } catch (cause) {
            if (!owns()) return;
            if (trashUnknown(cause)) {
                // The request may have committed. Say exactly that, then let the server's lists decide.
                setRestoreState({conversationId: item.conversationId, phase: 'unknown',
                    message: RESTORE_UNKNOWN_TEXT});
                // `allow` is the restore's own ownership: closing the panel or switching projects voids
                // these derived reads *before* they commit, not after.
                const stillTrashed = await readConversations(LIST_TRASH, {fresh: true, allow: owns});
                if (!owns()) return;
                await settleReconciled(item.conversationId, project, stillTrashed);
            } else {
                setRestoreState({conversationId: item.conversationId, phase: 'failed',
                    message: restoreFailure(cause) ?? message(cause)});
            }
        } finally {
            // A newer restore owns the busy flag; this one only clears it when it is still the current one.
            if (owns()) {
                setTrashBusy(false);
                setRestoreState(current => current && current.phase === 'busy' ? null : current);
            }
        }
    }

    /**
     * The reconciliation of an unknown restore, in three states — and never a fourth.
     *
     * <p>`rows === null` means **no valid read**: the request failed or a newer answer replaced it. That
     * is not “still in the trash”, so the row keeps its UNKNOWN state with a re-check action; claiming a
     * failure would invite a second restore of something that may already be back.
     *
     * <p>`rows` without the row means the server says it is restored — but only if the current trash list
     * still agrees: a newer read may have put the row back (another tab moved it again), and an older
     * array must not remove a newer authoritative row. That is why settlement re-checks the live list
     * instead of trusting the array this request happened to receive.
     */
    async function settleReconciled(conversationId: string, projectId: string,
                                     rows: core.Conversation[] | null) {
        if (!rows) {
            setRestoreState({conversationId, phase: 'unknown', message: RESTORE_UNKNOWN_TEXT});
            return;
        }
        if (rows.some(row => row.conversationId === conversationId)) {
            setRestoreState({conversationId, phase: 'failed', message: RESTORE_NOT_DONE_TEXT});
            return;
        }
        // 本次读取之后可能又有更新的权威读取：以当前列表为准再确认一次。
        if (trashRef.current.some(row => row.conversationId === conversationId)) {
            setRestoreState({conversationId, phase: 'unknown', message: RESTORE_UNKNOWN_TEXT});
            return;
        }
        await settleRestored(conversationId, projectId);
    }

    /**
     * 结果待确认的恢复：主动再核对一次服务端状态（不重发恢复）。
     */
    async function recheckRestore(conversationId: string) {
        if (trashBusy) return;
        const project = projectRef.current;
        const token = restores.begin(project);
        const owns = () => restores.accepts(projectRef.current, token);
        setTrashBusy(true);
        setRestoreState({conversationId, phase: 'busy', message: ''});
        try {
            const rows = await readConversations(LIST_TRASH, {fresh: true, allow: owns});
            if (!owns()) return;
            await settleReconciled(conversationId, project, rows);
        } finally {
            if (owns()) {
                setTrashBusy(false);
                setRestoreState(current => current && current.phase === 'busy' ? null : current);
            }
        }
    }

    /**
     * The server says the conversation is back in the list: drop the row, tell the user, re-read the order.
     *
     * <p>It is deliberately not an open: no `touch`, no selection change, no resume.
     */
    async function settleRestored(conversationId: string, projectId: string) {
        // The functional write keeps a poll that landed meanwhile: the row is removed from whatever the
        // list is now, not from a copy this request read before its answer arrived.
        setTrash(current => {
            const next = withoutConversation(current, conversationId);
            trashRef.current = next;
            return next;
        });
        setRestoreState(null);
        setTrashNotice(RESTORE_DONE_TEXT);
        setNotice(RESTORE_DONE_TEXT);
        if (projectId === projectRef.current) {
            lists.invalidate();
            // 恢复后的顺序只有服务端知道；这次读取必须发生在恢复之后，不能被在飞的轮询跳过。
            void readConversations(LIST_ACTIVE, {fresh: true});
        }
    }

    /** 打开回收站面板，并记下焦点从哪里来（关闭时还回去）。 */
    function openTrash() {
        trashEntryTrigger.current = document.activeElement instanceof HTMLElement ? document.activeElement : null;
        setTrashNotice('');
        setRestoreState(null);
        setTrashOpen(true);
    }

    /**
     * 关闭回收站面板：焦点回到打开它的入口；入口已卸载时什么也不做。
     *
     * <p>关面板让在飞的回执失效：它回来时不能再写错误、忙态或提示。服务端的事实不会丢 —— 下次打开会
     * 重新读回收站，活动列表也会按 4 秒的节奏重读。
     */
    function closeTrash() {
        const target = trashEntryTrigger.current;
        trashEntryTrigger.current = null;
        restores.invalidate();
        setTrashOpen(false);
        setTrashBusy(false);
        setRestoreState(null);
        if (target?.isConnected) target.focus({preventScroll: true});
    }

    /**
     * 移走这个会话会丢掉哪些本地还没发送的东西。
     *
     * <p>三类：这个会话的附件草稿卡、它存着的待确认消息、以及当前输入框里的正文。已保存的历史附件不算，
     * 它们属于会话记录，回收站会原样保留 —— 不能把“历史附件保留”误读成“本地临时状态也会回来”。
     */
    function hasUnsentWork(conversationId: string): boolean {
        if ((attachmentsRef.current.get(conversationId) ?? NO_DRAFTS).length > 0) return true;
        if (composerDrafts.get(conversationId)?.text.trim()) return true;
        try {
            return Boolean(loadPending(browserStorage(), conversationId));
        } catch {
            // 读不出来的槽不能被当成“有草稿”：确认框只提醒它确实知道的东西。
            return false;
        }
    }

    /**
     * Stops this page from working for a conversation that is no longer in the active list.
     *
     * <p>Queued uploads are dropped, in-flight ones are aborted, the draft cards and their stored slot go
     * away, and an unconfirmed message slot is cleared — all of it local. No attachment is deleted on the
     * server: the bytes belong to the conversation's history, which the trash keeps intact.
     */
    function forgetConversationWork(conversationId: string) {
        clearComposerDraft(conversationId);
        uploadQueue.current = uploadQueue.current.filter(item => item.conversationId !== conversationId);
        const keys = (attachmentsRef.current.get(conversationId) ?? NO_DRAFTS).map(draft => draft.key);
        for (const key of keys) {
            attachmentFiles.current.delete(key);
            const running = attachmentUploads.current.get(key);
            if (!running) continue;
            attachmentUploads.current.delete(key);
            running.abort();
        }
        // `forgetAttachments` only clears local cards and the stored slot; it never calls the delete route.
        forgetAttachments([conversationId]);
        clearPending(browserStorage(), conversationId);
        if (conversationId === conversationIdRef.current) {
            setPending(null);
            setDeliveryBusy(false);
        }
    }

    /**
     * A legacy conversation's chip change: a PUT whose answer is the row, taking effect next turn.
     *
     * <p>Only LEGACY reaches here. A new conversation keeps a draft until the first message is admitted;
     * a locked one is read-only and the server would refuse the write.
     */
    async function applyExecution(body: {modelId: string | null; thoughtLevel: string | null}) {
        if (!conversation || executionBusy) return;
        // A removed provider must not receive a configuration write: the row would be stored for an
        // executor that cannot run, and the next reader would take it as a valid default.
        if (executionUnavailable) return;
        setExecutionBusy(true);
        try {
            const next = await core.updateConversationExecution(conversation.conversationId, body);
            // The PUT answer is the row: replace it in the list the header reads, then let the next
            // snapshot poll confirm the same values.
            setConversations(current => current.map(item =>
                item.conversationId === next.conversationId ? next : item));
            void refreshConversations();
        } catch (cause) {
            // The chip keeps showing the stored value: a refused change is not a change.
            setError(message(cause));
        } finally {
            setExecutionBusy(false);
        }
    }

    /**
     * Picks a model.
     *
     * <p>An editable conversation keeps it as a draft and observes that model's own thinking levels;
     * until that answer arrives the effort chip is disabled. The effort is dropped when the new model
     * does not offer it, rather than left to be refused at submit time. A legacy conversation still
     * writes the conversation's default.
     */
    function selectModel(modelId: string | null) {
        if (!conversation || executionUnavailable) return;
        if (conversation.executionState === 'LEGACY') {
            void applyExecution({modelId, thoughtLevel: conversation.thoughtLevel ?? null});
            return;
        }
        if (conversation.executionState !== 'EDITABLE') return;
        setSelection(current => {
            const levels = effortOptionsFor(catalog, modelId);
            const chosen = current.thoughtLevel !== undefined
                ? current.thoughtLevel : conversation.thoughtLevel;
            // `??`/`includes`, not truthiness: a chosen empty-string token is a real choice to keep.
            const keep = chosen !== null && chosen !== undefined
                && levels.some(option => option.id === chosen) ? chosen : null;
            return {modelId, thoughtLevel: keep};
        });
        setObservedModel(modelId);
        setCatalogAttempt(value => value + 1);
    }

    /** Picks a thinking level for the current draft (editable) or the conversation default (legacy). */
    function selectLevel(thoughtLevel: string | null) {
        if (!conversation || executionUnavailable) return;
        if (conversation.executionState === 'LEGACY') {
            void applyExecution({modelId: conversation.modelId ?? null, thoughtLevel});
            return;
        }
        if (conversation.executionState !== 'EDITABLE') return;
        setSelection(current => ({...current, thoughtLevel}));
    }

    /** Re-reads the catalog: the explicit retry a failed, stale or waiting discovery offers. */
    function refreshCatalog() {
        catalogRetryRequested.current = true;
        setCatalogAttempt(value => value + 1);
    }

    /**
     * The one writer of the draft map: the ref moves first so an async completion sees the newest list.
     *
     * <p>The durable slot follows every write, but only the ready set is worth a write: an upload's
     * progress ticks change nothing there, and the bytes of an unfinished upload must never leave the
     * page. A message the server accepted therefore leaves exactly the ids it did not carry behind, and
     * an emptied tray leaves no slot at all.
     */
    function commitAttachments(conversationId: string, next: AttachmentDraft[]) {
        const previous = attachmentsRef.current.get(conversationId) ?? NO_DRAFTS;
        const map = new Map(attachmentsRef.current);
        if (next.length > 0) map.set(conversationId, next);
        else map.delete(conversationId);
        attachmentsRef.current = map;
        setAttachments(map);
        if (JSON.stringify(attachmentSummary(previous)) === JSON.stringify(attachmentSummary(next))) return;
        const policy = attachmentPolicyRef.current;
        saveDrafts(browserStorage(), conversationId, next, {
            ttlSeconds: policy?.draftTtlSeconds,
            maxFiles: policy?.maxFilesPerMessage,
        });
    }

    /**
     * Confirms every restored card with the server, once, without holding up the tray.
     *
     * <p>Session storage can outlive the server's copy: the draft may have expired, been deleted from
     * another tab or been bound to a message since the slot was written, and a card that cannot be sent is
     * worse than no card. Each answer either corrects the card from the server's own metadata or removes
     * it; a failure that proves nothing (offline, a 5xx) keeps the card and is not retried here — the next
     * restore asks again.
     *
     * <p>Nothing is written from a stale answer: the probe's generation must still be the page's, and the
     * card must still be in this conversation's tray under the same server id, so a card the user removed
     * or a conversation they left is never resurrected.
     */
    function verifyRestored(conversationId: string, cards: AttachmentDraft[]) {
        const ticket = probes.begin();
        const settle = (card: AttachmentDraft, answer: ProbeAnswer) => {
            if (!probes.accepts(ticket)) return;
            const list = attachmentsRef.current.get(conversationId);
            if (!list) return;
            const next = applyProbe(list, card, answer);
            // The same list means "nothing changed" or "the card is already gone"; either way there is
            // nothing to commit, and rewriting the slot would only reset its clock.
            if (next === list) return;
            commitAttachments(conversationId, next);
        };
        for (const card of cards) {
            if (!card.attachmentId) continue;
            core.readAttachment(conversationId, card.attachmentId)
                .then(attachment => settle(card, {ok: true, attachment}))
                .catch(cause => settle(card, {ok: false, cause}));
        }
    }

    /**
     * Drops every card of conversations that no longer exist: a deleted project takes its drafts with it,
     * and a stored slot must not bring the cards back on the next visit.
     */
    function forgetAttachments(conversationIds: string[]) {
        if (conversationIds.length === 0) return;
        const gone = new Set(conversationIds);
        const map = new Map([...attachmentsRef.current].filter(([id]) => !gone.has(id)));
        attachmentsRef.current = map;
        setAttachments(map);
        for (const id of conversationIds) clearDrafts(browserStorage(), id);
    }

    /**
     * Uploads one draft and records every step on that draft only.
     *
     * <p>A completion is applied only while the same key is still in the same conversation's list: a file
     * that was removed, retried under a new key, or cleared by an accepted message has no card to update,
     * and writing to one would resurrect a draft the user already let go.
     */
    async function uploadDraft(conversationId: string, key: string, file: File) {
        const started = attachmentsRef.current.get(conversationId) ?? [];
        // The card can be gone while this waits in the queue; nothing should be uploaded for it then.
        if (!started.some(draft => draft.key === key)) return;
        const controller = new AbortController();
        attachmentUploads.current.set(key, controller);
        const update = (change: (list: AttachmentDraft[]) => AttachmentDraft[]) => {
            const list = attachmentsRef.current.get(conversationId);
            if (!list || !list.some(draft => draft.key === key)) return;
            commitAttachments(conversationId, change(list));
        };
        try {
            const stored = await core.uploadAttachment(conversationId, file, key,
                progress => update(list => markProgress(list, key, progress)), controller.signal);
            update(list => markReady(list, key, stored));
        } catch (cause) {
            // An abort is the user's own removal, not a failure to report on a card that is gone.
            if (!controller.signal.aborted) update(list => markFailed(list, key, message(cause)));
        } finally {
            attachmentUploads.current.delete(key);
        }
    }

    /** Two uploads at a time: enough to overlap the wait without making every bar crawl. */
    function pumpUploads() {
        while (uploadsRunning.current < 2 && uploadQueue.current.length > 0) {
            const next = uploadQueue.current.shift();
            if (!next) continue;
            uploadsRunning.current += 1;
            void uploadDraft(next.conversationId, next.key, next.file).finally(() => {
                uploadsRunning.current -= 1;
                pumpUploads();
            });
        }
    }

    /**
     * Adds the picked files to this conversation's drafts and starts their uploads.
     *
     * <p>Validation and the per-message cap are the pure module's job; what is left here is identity (one
     * key per file) and the bytes a retry will need. Rejections are said out loud, because a file that
     * silently did not appear looks like a broken picker.
     */
    function attachFiles(picked: File[]) {
        if (!conversationId || !attachmentPolicy || picked.length === 0) return;
        const list = attachmentsRef.current.get(conversationId) ?? [];
        const picks = picked.map(file => ({key: crypto.randomUUID(), file}));
        const result = addFiles(list, picks, attachmentPolicy);
        if (result.rejected.length > 0) setError(rejectionText(result.rejected, attachmentPolicy));
        if (result.drafts.length === list.length) return;
        for (const draft of result.drafts.slice(list.length)) {
            const pick = picks.find(item => item.key === draft.key);
            if (!pick) continue;
            attachmentFiles.current.set(draft.key, pick.file);
            uploadQueue.current.push({conversationId, key: draft.key, file: pick.file});
        }
        commitAttachments(conversationId, result.drafts);
        pumpUploads();
    }

    /**
     * Removes one card, and with it whatever the server already holds.
     *
     * <p>An upload in flight is aborted; a stored draft is deleted. A 404 or 409 on that delete only means
     * the draft is already gone or already bound to a run, so the card still disappears locally — it is
     * history now, and the message it belongs to lives in the timeline.
     */
    function removeAttachment(key: string) {
        if (!conversationId) return;
        const list = attachmentsRef.current.get(conversationId) ?? [];
        const draft = list.find(item => item.key === key);
        if (!draft) return;
        commitAttachments(conversationId, removeDraft(list, key));
        attachmentFiles.current.delete(key);
        const running = attachmentUploads.current.get(key);
        if (running) {
            attachmentUploads.current.delete(key);
            running.abort();
        }
        if (draft.status === 'ready' && draft.attachmentId) {
            void core.deleteAttachment(conversationId, draft.attachmentId).catch(() => { /* 404/409 */ });
        }
    }

    /** Re-uploads the same file, in the same position, under a new key. */
    function retryAttachment(key: string) {
        if (!conversationId || !attachmentPolicy) return;
        const file = attachmentFiles.current.get(key);
        const list = attachmentsRef.current.get(conversationId) ?? [];
        if (!file || !list.some(item => item.key === key)) return;
        const nextKey = crypto.randomUUID();
        const fresh = addFiles(list.filter(item => item.key !== key), [{key: nextKey, file}], attachmentPolicy);
        const draft = fresh.drafts.find(item => item.key === nextKey);
        if (!draft) {
            setError(rejectionText(fresh.rejected, attachmentPolicy));
            return;
        }
        commitAttachments(conversationId, replaceDraft(list, key, draft));
        attachmentFiles.current.delete(key);
        attachmentFiles.current.set(nextKey, file);
        uploadQueue.current.push({conversationId, key: nextKey, file});
        pumpUploads();
    }

    /**
     * The message was accepted: the files it carried belong to the run, so exactly those cards leave.
     *
     * <p>Acceptance is about the ids in the frozen body, not about the tray. A file added after that
     * message was frozen was never part of it: it stays, and its upload keeps running, so a retry of an
     * older message cannot swallow a draft the person added meanwhile.
     */
    function clearAttachments(accepted: string, sent: string[]) {
        const list = attachmentsRef.current.get(accepted);
        if (!list || sent.length === 0) return;
        const ids = new Set(sent);
        for (const draft of list) {
            if (draft.attachmentId && ids.has(draft.attachmentId)) attachmentFiles.current.delete(draft.key);
        }
        commitAttachments(accepted, removeByIds(list, sent));
    }

    /**
     * Sends one frozen intent and records what happened to it.
     *
     * <p>The order matters: the request is written to browser storage before the POST, an accepted answer
     * clears the slot before the snapshot is read, and only then does the page refresh. A lost response
     * therefore leaves the original key and body behind for an explicit retry; an accepted submit whose
     * refresh fails leaves nothing to send again.
     */
    async function deliver(intent: SubmitIntent): Promise<boolean> {
        return deliverIntent({
            intent,
            storage: browserStorage(),
            guard,
            submit: item => core.submitMessage(item.conversationId, item.body.text,
                item.body.execution, (item.body.attachments ?? []).map(attachment => attachment.attachmentId),
                item.key),
            visible: {
                busy: setDeliveryBusy,
                pending: setPending,
                error: cause => setError(cause === null ? '' : message(cause)),
                // A rename lands in the list, not in the run snapshot: both reads are needed for the
                // header to show the new title without a manual refresh.
                accepted: () => { void refresh(); void refreshConversations(); },
            },
        });
    }

    /**
     * A new message is a new intent: new key, freshly frozen body.
     *
     * <p>The execution is read from the render the click happened in — the selection, the catalog and
     * the conversation's revision all at once — so a keystroke or a discovery answer cannot rewrite what
     * this message freezes. A locked conversation sends only approval and its revision; legacy sends only
     * approval, as it always did.
     *
     * <p>The attachments are frozen by id in the order the tray shows them. The tray is cleared only after
     * the server admitted this intent: a failed delivery keeps every card and every byte, so the retry
     * sends the same message rather than a text without the files the user chose.
     */
    async function send(text: string, approvalMode: string | null): Promise<boolean> {
        if (!conversation || !conversationId || deliveryBusy || sendBlockedReason) return false;
        // One unconfirmed message per conversation is the slot's contract: a second send would overwrite
        // the frozen request the retry line is offering. It has to be retried or abandoned first.
        if (pending?.status === 'PENDING') return false;
        const drafts = attachmentsRef.current.get(conversationId) ?? [];
        if (!canSend(text, drafts, attachmentPolicy).ok) return false;
        const draft = executionDraft(conversation, {
            modelId: selection.modelId,
            thoughtLevel: selection.thoughtLevel,
            approvalMode,
            catalog,
        });
        if (!draft.sendable) return false;
        const execution = freezeExecution(draft);
        const intent = createIntent(conversationId, {
            text,
            execution,
            attachments: attachmentSummary(drafts),
        }, crypto.randomUUID());
        const accepted = await deliver(intent);
        if (accepted) {
            if (composerDraft) clearComposerDraft(intent.conversationId, composerDraft.version);
            clearAttachments(intent.conversationId, sentIds(intent));
        }
        return accepted;
    }

    function rememberComposerDraft(id: string, draft: ComposerDraft) {
        setComposerDrafts(current => {
            const previous = current.get(id);
            const before = previous ?? EMPTY_COMPOSER_DRAFT;
            if (before.text === draft.text && before.start === draft.start && before.end === draft.end
                && before.direction === draft.direction) return current;
            const next = new Map(current);
            if (draft.text) next.set(id, {...draft, version: previous?.text === draft.text
                ? previous.version : Symbol()});
            else next.delete(id);
            return next;
        });
    }

    function clearComposerDraft(id: string, version?: symbol) {
        setComposerDrafts(current => {
            const draft = current.get(id);
            if (!draft || (version && draft.version !== version)) return current;
            const next = new Map(current);
            next.delete(id);
            return next;
        });
    }

    /** The only way an unconfirmed message is sent again: the same key, the same frozen body. */
    async function retryPending(): Promise<void> {
        if (!pending || pending.status !== 'PENDING' || busy || deliveryBusy) return;
        // A frozen message is still a send: an executor that left the registry must not receive it, and the
        // refusal is said out loud rather than swallowed by a button that appears to do nothing.
        if (executionUnavailable) {
            setError(executionUnavailable);
            return;
        }
        // The frozen approval mode is what travels on a retry, so it is validated against today's
        // declaration here as well: the button may have been force-enabled, or this page may have been
        // rendered before the provider narrowed. Refusing keeps the intent, its key and its body exactly as
        // they were — repairing it silently would send a different request than the one the user made.
        const refusal = pendingApprovalRefusal(pending.body.execution?.approvalMode,
            provider?.supportedApprovalModes ?? []);
        if (refusal) {
            setError(refusal);
            return;
        }
        // `deliver` owns the visible outcome under the page's generation/key guard; a late completion
        // here must not blank whatever conversation is on screen by then.
        const accepted = await deliver(pending);
        // Only the ids this intent carries leave the tray; a file added after it was frozen stays.
        if (accepted) clearAttachments(pending.conversationId, sentIds(pending));
    }

    async function stop() {
        // Never the queued successor: only a run that is already running can be interrupted.
        if (!stoppable) return;
        const runId = stoppable.runId;
        // Same run, one request: a stop already in flight or whose receipt was lost is the same fact, and a
        // second POST could only race its own predecessor (the reviewer's duplicate-stop failure).
        if (stopPendingRef.current[runId]) return;
        const project = projectRef.current;
        const conversationId = conversationIdRef.current;
        const generation = snapshots.generation();
        // The page this stop belongs to; a late receipt writes no error and starts no read anywhere else.
        const owns = () => projectRef.current === project && conversationIdRef.current === conversationId
            && snapshots.generation() === generation;
        const attempt = ++stopAttempts.current;
        // The fact exists before the request does: the real answer entry reads it synchronously, so a stop
        // still in flight — or one whose response is lost — cannot leave an older approval answerable.
        const recorded = recordStop(stopPendingRef.current, runId, attempt);
        stopPendingRef.current = recorded;
        setStopPending(recorded);
        try {
            await core.stopRun(runId);
        } catch (cause) {
            // The endpoint answers 202 for stopped/already-ended/unconfirmed; 401/403 are rejected before the
            // controller, so only those prove **this** attempt was not taken. A lost response, a 5xx, 408 or
            // an unclassified 4xx leaves the run possibly stopping: keep the fact until an authoritative
            // read says it ended. Withdrawing a refusal names its own attempt, never a newer or another run.
            if (unacceptedStop(cause)) {
                const settled = refuseStop(stopPendingRef.current, runId, attempt);
                stopPendingRef.current = settled;
                setStopPending(settled);
            }
            if (owns()) setError(message(cause));
        }
        if (owns()) await refresh();
    }

    /** "Continue the queue" is the only thing that resumes it; sending a message never does. */
    async function continueQueue() {
        const token = beginBusy();
        try {
            setQueue(await core.resumeQueue());
            await refresh();
        } catch (cause) {
            setError(message(cause));
            // A refused resume means the restart cannot be trusted yet; show the current facts again.
            try { setQueue(await core.queueState()); } catch { /* the poll will retry */ }
        } finally {
            endBusy(token);
        }
    }

    /**
     * Answers one decision with one request carrying the whole form.
     *
     * <p>The draft is dropped only after the server accepted the answer; a refused one (400/409) keeps
     * every field where the user left it, which is what the card says when the POST is refused.
     *
     * <p>A **lost response** is neither acceptance nor refusal: the answer may already be stored, so the
     * page does not announce a failure and does not invite a blind second submit. The decision is recorded
     * as unconfirmed and the card stays locked until a **successful** snapshot of the same conversation
     * shows it still QUEUED with no answer; if that re-read fails, the lock stays and the card offers
     * “重新核对” instead of a second POST.
     *
     * <p>The request belongs to the project, conversation and snapshot generation it started in: a late
     * answer from a page the user has left writes no visible state and re-reads nothing here.
     */
    async function answer(decisionId: string, value: core.DecisionAnswerInput): Promise<void> {
        const project = projectRef.current;
        const conversationId = conversationIdRef.current;
        // The real entry, not only the card's disabled state: an approval is refused here too when the run
        // that owns it is stopping, ended or gone, or when this page already asked to stop it.
        const current = snapshotRef.current;
        const directed = targetRef.current;
        if (directed && (project !== directed.projectId || conversationId !== directed.conversationId
            || decisionId !== directed.decisionId || !current
            || !answerableWorkflowDecisions(current, directed).includes(decisionId))) {
            throw new Error('此提问已无法作答。');
        }
        const target = [...(current?.decisions ?? []), ...(current?.closedDecisions ?? [])]
            .find(decision => decision.decisionId === decisionId) ?? null;
        const runReason = target && current
            ? answerBlock(target, current.runs, lockedRuns(stopPendingRef.current)) : null;
        if (runReason) {
            setError(runReason);
            return;
        }
        const generation = snapshots.generation();
        const owns = () => projectRef.current === project && conversationIdRef.current === conversationId
            && snapshots.generation() === generation;
        const token = beginBusy();
        try {
            const receipt = await core.answerDecision(decisionId, value);
            if (!owns()) {
                // 服务端已经受理，但这个页面已经不是它的页面。受理是**属于这个 decision 的事实**：
                // 按原会话记下“已受理、待核对”，回到原会话并读到有效快照之前，重建的旧卡片（快照还停在
                // QUEUED）不会变成第二次 POST。锁的归属是原项目/会话，不是现在屏幕上的页面。
                setUnconfirmed(current => ({...current,
                    [decisionId]: {projectId: project, conversationId,
                        generation: snapshots.generation(), since: snapshots.seq()}}));
                return;
            }
            if (directed && targetRef.current === directed && receipt?.decisionId === decisionId
                && receipt.state === 'DELIVERED' && receipt.deliveredNow && receipt.answer) {
                setAnswerLinkReceipt(directed);
            }
            setDrafts(current => {
                if (!(decisionId in current)) return current;
                const remaining = {...current};
                delete remaining[decisionId];
                return remaining;
            });
            // An accepted answer is the moment the dot may clear: the list's `awaitingReview` is the
            // server's own fact, so it is re-read instead of being guessed from the timeline.
            void refreshConversations();
            await refresh();
        } catch (cause) {
            if (outcomeUnknown(cause)) {
                // The lock is about the decision, not the page: record it even when the user has moved on,
                // so the card is never silently answerable again on a later visit.
                setUnconfirmed(current => ({...current,
                    [decisionId]: {projectId: project, conversationId,
                        generation: snapshots.generation(), since: snapshots.seq()}}));
                if (!owns()) throw cause;
                setAnswerNotice({decisionId, conversationId, failed: false});
                void refreshConversations();
                const checked = await refresh();
                if (!checked && owns()) {
                    setAnswerNotice(current => current && current.decisionId === decisionId
                        ? {...current, failed: true} : current);
                }
                throw cause;
            }
            if (owns()) {
                setError((cause as {code?: string})?.code === 'STATE_CONFLICT'
                    ? '这个提问已经不能回答了：它可能已被送达或随本轮结束失效。'
                    : message(cause));
            }
            // The card keeps the draft and tells the user it is still there; silence would suggest it was sent.
            throw cause;
        } finally {
            // 只结束自己的票据：晚到的旧答案不能把新页面正在进行的操作解开。
            endBusy(token);
        }
    }

    /**
     * 结果待确认时重新核对（只读，不重发答案）。
     *
     * <p>它自己的写入（提示、忙态、列表补读）只属于“发起核对的那个会话”：核对可能跑得比页面切换还慢，
     * 迟到的续体不能把旧会话的提示贴到新页面上，也不能替新页面读列表。原 decision 的锁与提示都留在
     * 原会话，回去时由那个会话自己的快照解开。
     *
     * <p>它自己不写页面错误条；通用读取失败仍按既有行为写（那是读失败的既有语义，不是这条提示借用）。
     */
    async function recheckAnswer(decisionId: string): Promise<void> {
        // 锁只提供“这个 decision 属于哪个项目/会话”（那是**历史事实**）；本次核对的归属由现在这一页
        // 自己决定 —— 不能拿锁记录时的 generation 去比现在的代次，否则重入会话后永远不属于自己。
        const lock = unconfirmedRef.current[decisionId];
        if (!lock) return;
        if (projectRef.current !== lock.projectId || conversationIdRef.current !== lock.conversationId) return;
        const generation = snapshots.generation();
        const token = beginBusy();
        try {
            const checked = await refresh();
            // 这次核对只对它开始时的那一页负责：换页之后既不改提示，也不替新页面读列表。
            if (projectRef.current !== lock.projectId || conversationIdRef.current !== lock.conversationId
                || snapshots.generation() !== generation) return;
            if (checked) return; // 成功：锁由快照解开，提示自动消失
            if (!unconfirmedRef.current[decisionId]) return; // 已经核对过，不再写提示
            void refreshConversations();
            // 提示可能已被“知道了”收起：核对失败要重新拿出来（仍只属于发起它的会话）。
            setAnswerNotice(current => (current && current.decisionId !== decisionId)
                ? current
                : {decisionId, conversationId: lock.conversationId, failed: true});
        } finally {
            // 票据只结算自己这一次操作：旧票据不会解开新页面的忙态，自己的忙态也不会被漏掉。
            endBusy(token);
        }
    }

    /**
     * Pins or unpins a project.
     *
     * <p>The list is re-read rather than reordered locally: the pinned block's order is the server's
     * timestamp, and a client-side sort would be a second opinion about it.
     */
    async function pin(item: core.Project, pinned: boolean) {
        try {
            await core.patchProject(item.projectId, pinned);
            setProjects(await core.listProjects());
        } catch (cause) {
            setError(message(cause));
        }
    }

    /**
     * Deletes the project and every row the console keeps for it. The directory on disk is untouched; the
     * dialog says so before the second click, and a project with an unfinished run is refused by the server.
     */
    async function removeProject(item: core.Project) {
        try {
            await core.deleteProject(item.projectId);
            // The conversations of the current project are the only ones this page can name, and with the
            // project gone their cards have nothing left to send to. Their stored slots go with them.
            const deleted = projectRef.current === item.projectId
                ? conversationsRef.current.map(conversation => conversation.conversationId)
                : NO_IDS;
            const remaining = projects.filter(candidate => candidate.projectId !== item.projectId);
            setProjects(remaining);
            if (projectRef.current === item.projectId) {
                chooseProject(remaining[0]?.projectId ?? '');
            }
            forgetAttachments(deleted);
        } catch (cause) {
            setError(message(cause));
        } finally {
            closeDeleteConfirm();
        }
    }

    async function created(next: core.Project, firstConversation: string | null) {
        setProjects(current => current.some(item => item.projectId === next.projectId)
            ? current : [next, ...current]);
        setAdding(false);
        chooseProject(next.projectId, firstConversation ?? '');
    }

    /** Reset the old target in the project-selection action, before any new list can resolve or fail. */
    function chooseProject(nextProjectId: string, firstConversationId?: string) {
        if (projectRef.current === nextProjectId && firstConversationId === undefined) return;
        setProjectId(nextProjectId);
        setConversations([]);
        setConversationId(firstConversationId ?? '');
        setSnapshot(null);
        // The trash belongs to the previous project: it is cleared here, not after the next read, so a
        // failed first read of the new project can never show the old project's rows.
        setTrash([]);
        trashRef.current = [];
        setTrashOpen(false);
        setTrashing(null);
        setNotice('');
        setAnswerNotice(null);
        // 页面级忙态属于被离开的那一页：旧续体可能永远回不来（或回得很晚），不能让它把新页面锁住。
        releaseBusy();
        // 在飞的恢复/移入属于上一个项目：它们的回执一条都不能写进新项目的列表或面板。
        restores.invalidate();
        lists.invalidate();
        setTrashBusy(false);
        setRestoreState(null);
        setTrashNotice('');
        setListPhase(LIST_ACTIVE, 'loading');
        setListPhase(LIST_TRASH, 'loading');
    }

    function openPeek(title: string) {
        peekTrigger.current = document.activeElement instanceof HTMLElement ? document.activeElement : null;
        setPeekTitle(title);
    }

    /** 关闭只读弹层；原触发按钮可能已经随会话切换卸载，只有仍在文档里才还焦点。 */
    function closePeek() {
        const target = peekTrigger.current;
        peekTrigger.current = null;
        setPeekTitle('');
        if (target?.isConnected) target.focus({preventScroll: true});
    }

    // 弹层的按键挂在 document 上：用户点正文 <p> 之后焦点落到 body，弹层自己的 onKeyDown
    // 收不到 Escape。capture 阶段先处理，并 preventDefault，抽屉的 document 兜底不会再把抽屉关掉、
    // 把弹层留在屏幕上。Tab 也只在该弹层内部循环（这里可聚焦的只有“关闭”）。
    useEffect(() => {
        if (!peekTitle) return;
        const keys = (event: globalThis.KeyboardEvent) => {
            if (event.key === 'Escape') {
                event.preventDefault();
                closePeek();
                return;
            }
            if (event.key !== 'Tab') return;
            const dialog = peekDialog.current;
            if (!dialog) return;
            const items = Array.from(dialog.querySelectorAll<HTMLElement>(
                'a[href], button:not([disabled]), input:not([disabled]), select:not([disabled]), '
                + 'textarea:not([disabled]), [tabindex]:not([tabindex="-1"])'))
                .filter(node => node.tabIndex >= 0 && node.getClientRects().length > 0);
            if (items.length === 0) {
                event.preventDefault();
                return;
            }
            const active = document.activeElement;
            const first = items[0];
            const last = items[items.length - 1];
            const inside = active instanceof Node && dialog.contains(active);
            if (!inside) {
                event.preventDefault();
                (event.shiftKey ? last : first).focus();
                return;
            }
            if (event.shiftKey ? active === first : active === last) {
                event.preventDefault();
                (event.shiftKey ? last : first).focus();
            }
        };
        document.addEventListener('keydown', keys, true);
        return () => document.removeEventListener('keydown', keys, true);
    }, [peekTitle]);

    return <div className={`shell${showChanges ? ' with-changes' : ''}`}>
        <MobileNavigation state={nav} onClose={() => setNav(closeDrawer())}
                          onBack={() => setNav(backToProjects())}>
            <aside className="rail">
                <div className="brand">
                    <span className="brand-mark">{BRAND_MARK}</span>
                    <span>{APP_NAME}</span>
                </div>
                <div className="rail-projects">
                    <div className="rail-heading">
                        <span>项目</span>
                        <button ref={addProjectButton} className="icon-button" aria-label="添加项目" onClick={() => setAdding(true)}>
                            <Icon name="plus" size={15}/>
                        </button>
                    </div>
                    {projects.length === 0 && !adding && <p className="rail-empty">还没有项目。粘贴一个 Git 地址，或登记服务器上的目录。</p>}
                    <ul>{projects.map(item => <li key={item.projectId} className="rail-project-row">
                        <button className={`rail-project${item.projectId === projectId ? ' selected' : ''}`}
                                title={item.canonicalDirectory}
                                onClick={() => {
                                    exitDirectedAnswer();
                                    chooseProject(item.projectId);
                                    // 桌面导航恒为 closed，点项目只换项目；手机上项目是抽屉的一级，
                                    // 点完进它的会话层。导航是否开着以 nav 为准，不再单独问断点。
                                    if (isDrawerOpen(nav)) setNav(openConversations(true));
                                }}>
                            <span>{item.name}</span>
                            <small>{short(item.canonicalDirectory)}</small>
                        </button>
                        <Menu variant="row" icon="more" label={`${item.name} 的操作`} align="end"
                              value="" items={[
                                  {id: 'pin', label: item.pinned ? '取消置顶' : '置顶'},
                                  {id: 'delete', label: '删除项目'}]}
                              onChange={action => {
                                  if (action === 'pin') void pin(item, !item.pinned);
                                  else {
                                      deleteTrigger.current = document.activeElement instanceof HTMLElement
                                          ? document.activeElement : null;
                                      setDeleting(item);
                                  }
                              }}/>
                    </li>)}</ul>
                    {adding && <AddProject providers={providers}
                                           onCreated={(next, first) => void created(next, first)}
                                           onCancel={() => setAdding(false)}/>}
                </div>
                <button className="rail-advanced" onClick={() => setAdvanced(true)}>
                    <Icon name="settings" size={14}/>高级与诊断
                </button>
                <button className="rail-logout" onClick={() => void logout()}>退出登录</button>
            </aside>

            <ConversationList conversations={conversations} selectedId={conversationId} busy={busy}
                              providers={providers} providerId={newProviderId}
                              trashBusy={trashBusy} phase={listPhases.active} stale={listStale.active}
                              lastSync={listSync.active?.projectId === projectId ? listSync.active.at : undefined}
                              trashCount={listPhases.trash === 'ready' ? trash.length : null}
                              onProviderChange={setNewProviderId}
                              onSelect={openConversation}
                              onCreate={() => void createConversation()}
                              onPeekTitle={openPeek}
                              onTrash={askTrash}
                              onOpenTrash={openTrash}
                              workflowEntry={projectId && <a ref={workflowEntry} href={workflowPath(projectId)}
                                  onClick={navigate}><Icon name="panel" size={15}/>打开工作流</a>}
                              onRetry={() => retryList(LIST_ACTIVE)}/>
        </MobileNavigation>

        <button ref={navigationToggle} className="rail-toggle" aria-label="项目与会话" aria-expanded={isDrawerOpen(nav)}
                onClick={() => setNav(toggleDrawer(nav, Boolean(projectId)))}>
            <Icon name="menu" size={17}/>
        </button>

        <main className="conversation">
            {answerLinkRead.delivered && answerLinkReceipt && answerLinkReceipt === targetRef.current
                && projectId === answerLinkReceipt.projectId && conversationId === answerLinkReceipt.conversationId
                ? <p className="notice-banner" role="status"><Icon name="check" size={15}/>你的回答已送达。</p>
                : answerLinkRead.issue && <p className="error-banner" role="status">{answerLinkRead.issue}</p>}
            {queue && (queue.paused || !queue.ready) && <div className="error-banner queue-banner" role="status">
                <Icon name="clock" size={15}/>
                <span>
                    {!queue.ready
                        ? <>队列正在核对上次运行留下的任务，暂时不能继续。已排队 {queue.queuedRuns} 条。</>
                        : <>
                            队列已暂停：重启后不会自动继续。已排队 {queue.queuedRuns} 条 · 占用
                            {' '}{queue.occupyingRuns} 个执行槽 · 待收尾 {queue.pendingCleanupRuns} 条。
                        </>}
                </span>
                <button className="text-button touch-target" disabled={!queue.ready || busy}
                        onClick={() => void continueQueue()}>
                    {queue.ready ? '继续队列' : '等待就绪'}
                </button>
            </div>}
            {error && <div className="error-banner" role="alert">
                <Icon name="warning" size={15}/><span>{error}</span>
                <button className="text-button" onClick={() => setError('')}>知道了</button>
            </div>}
            {notice && <div className="notice-banner" role="status">
                <Icon name="check" size={15}/><span>{notice}</span>
                {!trashOpen && <button className="text-button" onClick={() => setTrashOpen(true)}>查看回收站</button>}
                <button className="text-button" onClick={() => setNotice('')}>知道了</button>
            </div>}
            {/* 审核答案“结果待确认”：提示、锁记录和当前会话必须是同一个会话，三者任一不一致就不显示。
                核对成功（快照解开锁）后自动消失，不借用错误条，也不清除其它操作的错误。 */}
            {answerNotice && unconfirmed[answerNotice.decisionId]
                && unconfirmed[answerNotice.decisionId].conversationId === answerNotice.conversationId
                && answerNotice.conversationId === conversationId
                && <div className="notice-banner answer-banner" role="status">
                    <Icon name="clock" size={15}/>
                    <span>{answerNotice.failed ? ANSWER_RECHECK_FAILED_TEXT : ANSWER_UNCONFIRMED_TEXT}</span>
                    {answerNotice.failed && <button className="text-button" disabled={busy}
                                                     onClick={() => void recheckAnswer(answerNotice.decisionId)}>
                        重新核对
                    </button>}
                    <button className="text-button" onClick={() => setAnswerNotice(null)}>知道了</button>
                </div>}
            {!conversation
                ? <div className="conversation-empty-state">
                    <h1>{projects.length === 0 ? '先添加一个项目' : '选一个会话，或新建一个'}</h1>
                    <p>项目是一个真实目录；会话是其中一次持续的对话；每一轮执行都是会话里的一条记录。</p>
                </div>
                : <>
                    <header className="conversation-header">
                        <div className="conversation-heading">
                            <h1>
                                {/* 按钮的可访问名就是标题本身；aria-haspopup 与 title 说明它会打开只读弹层。 */}
                                <button className="conversation-title-button" aria-haspopup="dialog"
                                        title="查看完整标题"
                                        onClick={() => openPeek(conversation.title || '未命名会话')}>
                                    {conversation.title || '未命名会话'}
                                </button>
                            </h1>
                            <span className="conversation-sub">
                                {project?.name ?? snapshot?.project.name ?? ''}
                                {provider && <> · {provider.displayName}</>}
                            </span>
                        </div>
                        <ExecutionChips conversation={conversation} catalog={catalog} phase={phase}
                                        selection={selection} busy={executionBusy || deliveryBusy}
                                        problem={catalogMessage || null}
                                        unavailable={executionUnavailable}
                                        onSelectModel={selectModel} onSelectLevel={selectLevel}
                                        onRefresh={refreshCatalog}/>
                        <span className={`phase phase-${(target?.state ?? 'IDLE').toLowerCase()}`}>
                            {phaseLabel(target)}
                        </span>
                        <button className="icon-button conversation-changes-toggle" aria-label="变更"
                                onClick={() => setShowChanges(value => !value)}>
                            <Icon name="panel" size={16}/>
                        </button>
                    </header>
                    {snapshot
                        ? <MessageTimeline snapshot={snapshot} tail={tail} busy={busy} drafts={drafts}
                                           unconfirmed={unconfirmed}
                                           stopPendingRunIds={lockedRuns(stopPending)}
                                           processes={runProcesses} processLoading={processLoading}
                                           processError={processError} processOpen={processOpen}
                                           processHold={processHold}
                                           onProcessToggle={(key, open) => setProcessOpen(current => ({
                                               ...current, [key]: open}))}
                                           onProcessEngaged={holdProcess}
                                           onLoadProcess={runId => void loadRunProcess(runId)}
                                           onField={(id, value) => setDrafts(current => ({...current, [id]: value}))}
                                           onAnswer={answer} onRecheck={id => void recheckAnswer(id)}/>
                        : <p className="timeline-loading">正在读取会话…</p>}
                    <Composer key={conversationId} disabled={busy || deliveryBusy || !snapshot}
                              active={Boolean(stoppable)}
                              sendBlockedReason={sendBlockedReason}
                              approvalModes={provider?.supportedApprovalModes ?? []}
                              pending={pending?.status === 'PENDING' ? pending : null}
                              attachments={attachmentDrafts}
                              lockedAttachmentIds={lockedAttachmentIds}
                              attachmentsBusy={deliveryBusy}
                              policy={attachmentPolicy}
                              contentUrl={attachmentId => core.attachmentContentUrl(conversationId, attachmentId)}
                              onAddFiles={attachFiles}
                              onRemoveAttachment={removeAttachment}
                              onRetryAttachment={retryAttachment}
                              onRetry={() => void retryPending()}
                              onDismiss={() => {
                                  const failure = abandonIntent({
                                      guard,
                                      storage: browserStorage(),
                                      intent: pending,
                                      visible: {pending: setPending, busy: setDeliveryBusy},
                                  });
                                  if (failure) setError(message(failure));
                              }}
                              onSend={send} onStop={() => void stop()}
                              draft={composerDraft ?? EMPTY_COMPOSER_DRAFT}
                              onDraftChange={draft => rememberComposerDraft(conversationId, draft)}/>
                </>}
        </main>

        {showChanges && project && changesConversation && <ChangesPanel key={JSON.stringify([project.projectId,
            changesConversation.conversationId, changesWorkspace?.workspaceId, changesWorkspace?.bindingGeneration,
            changesWorkspace?.actualCwd])} conversationId={changesConversation.conversationId} revision={changesRevision}
                                                        directoryKind={changesWorkspace ? 'managed' : directoryUnverified ? 'unknown' : 'project'}
                                                        canonicalDirectory={changesWorkspace?.actualCwd ?? project.canonicalDirectory}
                                                        baseRevision={changesWorkspace?.baseRevision}
                                                        onClose={() => setShowChanges(false)}/>}
        {advanced && <AdvancedPanel providers={providers} providersRead={providersRead} latestRun={newest}
                                     conversationId={conversationId}
                                     projectId={projectId} providerId={conversation?.providerId ?? ''}
                                     modelId={currentExecution?.requestedModelId ?? null}
                                     onClose={() => setAdvanced(false)}/>}
        {deleting && <ConfirmDialog title="删除项目" requireText={deleting.name}
                                    confirmLabel="删除项目"
                                    body={[
                                        `「${deleting.name}」的内容、会话与运行记录会从控制台移除，不能撤销。`,
                                        '服务器上的目录不会被删除，代码和文件都还在原处。',
                                        '有未结束的运行时不能删除；先停止它。',
                                    ]}
                                    onCancel={() => closeDeleteConfirm()}
                                    onConfirm={() => void removeProject(deleting)}/>}
        {/* 移入回收站是可恢复的，所以不需要输入名字确认：只要说清“会发生什么”和“什么不会发生”。 */}
        {trashing && <ConfirmDialog title="移入回收站" confirmLabel="移入回收站" busy={trashBusy}
                                    body={[
                                        `「${conversationTitle(trashing)}」会从会话列表移到回收站，可以随时恢复。`,
                                        '消息、运行记录、审核记录和附件都会保留；服务器上的项目目录不会被删除。',
                                        // 本地未发送内容确实存在时才提醒：没有草稿时不摆一句无关的警告。
                                        ...(hasUnsentWork(trashing.conversationId)
                                            ? ['此会话尚未发送的草稿会被清除。'] : []),
                                        '有未结束的运行时不能移入：先停止它，等它结束。',
                                    ]}
                                    onCancel={() => closeTrashConfirm()}
                                    onConfirm={() => void moveToTrash(trashing)}/>}
        {trashOpen && <ConversationTrash conversations={trash} busy={trashBusy}
                                         phase={listPhases.trash} stale={listStale.trash}
                                         lastSync={listSync.trash?.projectId === projectId ? listSync.trash.at : undefined}
                                         restore={restoreState} notice={trashNotice}
                                         onRestore={item => void restoreFromTrash(item)}
                                         onRecheck={id => void recheckRestore(id)}
                                         onRetry={() => retryList(LIST_TRASH)}
                                         onClose={closeTrash}/>}
        {/* 手机上标题只能显示两行，hover 提示也不存在：点标题打开只读弹层，整段标题可选中阅读。 */}
        {peekTitle && <div className="dialog-overlay" role="dialog" aria-modal="true" aria-label="完整会话标题">
            <section className="dialog title-peek" ref={peekDialog}>
                <h2>完整会话标题</h2>
                <p className="title-peek-body">{peekTitle}</p>
                <div className="dialog-actions">
                    <button className="secondary-button" autoFocus onClick={closePeek}>关闭</button>
                </div>
            </section>
        </div>}
    </div>;
}

/** The empty tray of a conversation that has never had one; a stable identity for the common case. */
const NO_DRAFTS: AttachmentDraft[] = [];

/** The same, for a pending message that carries no files (or no pending message at all). */
const NO_IDS: string[] = [];

/** The attachment ids a frozen intent sends; accepting it releases exactly these drafts. */
function sentIds(intent: SubmitIntent): string[] {
    return (intent.body.attachments ?? []).map(attachment => attachment.attachmentId);
}

/**
 * A cancellable wait.
 *
 * <p>The catalog poll sleeps between reads; an aborted effect must not leave a timer that reads after
 * the page has moved to another conversation.
 */
function pause(ms: number, signal: AbortSignal): Promise<void> {
    return new Promise(resolve => {
        if (signal.aborted) { resolve(); return; }
        const done = () => {
            clearTimeout(timer);
            signal.removeEventListener('abort', done);
            resolve();
        };
        const timer = setTimeout(done, ms);
        signal.addEventListener('abort', done, {once: true});
    });
}

/** The tail of a directory, because the project name already carries the rest. */
function short(directory: string): string {    const parts = directory.split(/[\\/]/).filter(Boolean);
    return parts.length <= 2 ? directory : `…/${parts.slice(-2).join('/')}`;
}

/** The stop route answers 202 for `stopped`/`already-ended`/`unconfirmed`; whether a failure proves the
 * request was never taken is decided once, in `stop-attempts.mjs` (`unacceptedStop`). */

/** Server codes become what the user can do; an unknown failure keeps its own words. */
function message(cause: unknown): string {
    const code = (cause as {code?: string})?.code ?? '';
    const admissionMessage = executionAdmissionMessage(code);
    if (admissionMessage) return admissionMessage;
    const known: Record<string, string> = {
        UNAUTHENTICATED: '登录已失效，请重新登录。',
        NOT_FOUND: '这个对象已经不存在了。',
        STATE_CONFLICT: '当前状态不允许这个操作。',
        RATE_LIMITED: '操作太频繁，请稍后重试。',
        RUNTIME_UNAVAILABLE: '服务暂时不可用，请稍后重试。',
        STREAM_UNAVAILABLE: '事件流暂时不可用，正在重试。',
        INVALID_REQUEST: '请求内容不合法。',
        EXECUTION_MODEL_UNAVAILABLE: '这个模型不在当前 Provider 的清单里；换一个，或跑一轮让它重新观测。',
        EXECUTION_CONFIG_REQUIRED: '请确认并选择当前部署支持的模型、思考强度和审批模式。',
        EXECUTION_MODE_NOT_DECLARED: '这个审批模式不受当前部署支持，请明确选择支持的模式后重新发送。',
        DIRECTORY_NOT_FOUND: '服务器上没有这个目录。',
        DIRECTORY_NOT_A_DIRECTORY: '这是一个文件，不是目录。',
        DIRECTORY_UNREADABLE: '服务账户读不到这个目录。',
        DIRECTORY_OUTSIDE_ROOT: '只能在服务器配置的项目根目录下创建目录。',
        PAYLOAD_TOO_LARGE: '文件或消息太大，超过了服务端允许的大小。',
        MEDIA_TYPE_UNSUPPORTED: '服务端不接受这个文件类型。',
        ATTACHMENT_LIMIT_EXCEEDED: '附件数量或总大小超过了限制。',
        ATTACHMENT_NOT_READY: '附件还没准备好，请稍后重试。',
        ARTIFACT_EXPIRED: '这个附件已经过期：先放弃这条待确认消息，再移除并重新添加这个文件。',
        INVALID_RESPONSE: '服务返回了无法识别的内容，请重试。',
    };
    return known[code] ?? (cause instanceof Error ? cause.message : '操作失败');
}

/**
 * Why files did not join the tray, in the words the picker gives them.
 *
 * <p>The count rejection names the real limit: "too many" without a number cannot be acted on, and the
 * limit belongs to the server.
 */
function rejectionText(rejected: AttachmentRejection[], policy: core.AttachmentPolicy): string {
    const reasons: Record<AttachmentRejection['reason'], string> = {
        size: '超过大小限制',
        type: '类型不支持',
        empty: '是空文件',
        count: `一次最多 ${policy.maxFilesPerMessage} 个附件`,
        'message-total': '附件合计超过本条消息的总大小限制',
        'image-total': '图片合计超过原生图片大小限制',
    };
    const parts = rejected.map(item => `${item.name || '未命名文件'}（${reasons[item.reason] ?? '无法添加'}）`);
    return `有 ${rejected.length} 个文件没能加入：${parts.join('、')}。`;
}
