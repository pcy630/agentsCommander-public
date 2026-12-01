import {useEffect, useLayoutEffect, useRef, useState} from 'react';
import type {ReactElement} from 'react';
import {attachmentContentUrl, type Decision, type DecisionAnswerInput, type Message,
    type Snapshot} from '../api/core';
import {formatBytes} from './attachment-draft.mjs';
import type {DecisionFields} from './decision-form.mjs';
import {decisionStateLabel} from './decision-form.mjs';
import {Icon} from './Icon';
import type {TextSegment, Tail} from './projection.mjs';
import {activeRun, answerBlock} from './projection.mjs';
import {conversationTurns, isFinalPhase, messageSegments, segmentPhaseLabel} from './session-turns.mjs';
import type {DisplaySegment, TimelineMessage, Turn, TurnProcess} from './session-turns.mjs';
import {DecisionCard} from './DecisionCard';
import {ProcessDisclosure} from './ProcessDisclosure';
import {Markdown} from './Markdown';

function isInCommentary(root: HTMLElement, node: Node | null) {
    if (!node) return false;
    const element = node.nodeType === Node.ELEMENT_NODE ? node as Element : node.parentElement;
    return Boolean(element && root.contains(element) && element.closest('.work-notes, .process-notes'));
}

function hasCommentarySelection(root: HTMLElement) {
    const selection = window.getSelection();
    return Boolean(selection && !selection.isCollapsed && selection.rangeCount > 0
        && isInCommentary(root, selection.getRangeAt(0).commonAncestorContainer));
}

/**
 * The conversation itself: the rows the server stored, in the order it stored them.
 *
 * <p>Each turn is「你的输入 → 工作过程 → 回复」. A bubble is a `message` row, never a render of a stream:
 * while a run is going, the answer is shown as a live draft from the tail and is replaced by the stored
 * row when the run closes. Questions the CLI asked appear where they were asked — after the last message
 * of their run — because a decision is part of the conversation, not a notification about it.
 *
 * <p>Public commentary stays in the main timeline while the run is producing text; only a turn with an
 * explicit final answer folds it into the work disclosure. Unknown-phase text is never folded and never
 * labelled as a final answer.
 *
 * <p>Scroll position belongs to the reader. New output follows the bottom only while the reader is at the
 * bottom; reading old turns never gets yanked back by a token, and a visible「回到最新」action restores the
 * follow deliberately.
 *
 * <p>The drafts are keyed by decision id one level up: a card for one request can never show the answer
 * someone started typing for another.
 */
export function MessageTimeline({snapshot, tail, busy, drafts, unconfirmed, stopPendingRunIds = [],
                                  processes = {}, processLoading = {}, processError = {}, processOpen = {},
                                  processHold = {}, onProcessToggle = () => {}, onProcessEngaged = () => {},
                                  onLoadProcess, onField, onAnswer, onRecheck}: {
    snapshot: Snapshot;
    tail: Tail | null;
    busy: boolean;
    drafts: Record<string, DecisionFields>;
    /** decisionId → 结果待确认：卡片保持锁定，直到服务端确认它仍可回答。 */
    unconfirmed?: Record<string, unknown>;
    /** The runs this page asked to stop but has not seen confirmed; their open questions stay locked. */
    stopPendingRunIds?: readonly string[];
    /** Runs whose bounded history read already returned their frames, keyed by run id. */
    processes?: Record<string, TurnProcess>;
    /** Run ids whose history read is in flight. */
    processLoading?: Record<string, boolean>;
    /** Run ids whose history read failed last time; the loaded rows, if any, stay visible. */
    processError?: Record<string, 'first' | 'more'>;
    /** conversationId:runId → the reader's fold choice; kept by the page so a switch does not reset it. */
    processOpen?: Record<string, boolean>;
    /** Turns the reader has focused/selected; their commentary must not be moved under them. */
    processHold?: Record<string, boolean>;
    onProcessToggle?: (key: string, open: boolean) => void;
    onProcessEngaged?: (key: string) => void;
    /** Loads one ended run's process on demand; absent means history reads are not wired yet. */
    onLoadProcess?: (runId: string) => void;
    onField: (decisionId: string, fields: DecisionFields) => void;
    onAnswer: (decisionId: string, answer: DecisionAnswerInput) => Promise<void>;
    onRecheck?: (decisionId: string) => void;
}) {
    const messages = snapshot.messages ?? [];
    const turns = conversationTurns({
        messages: messages as TimelineMessage[],
        runs: snapshot.runs,
        tail,
        processes,
    });
    const open = (snapshot.decisions ?? []).filter(decision => isOpen(decision));
    const active = activeRun(snapshot.runs);
    // Closed questions are the server's bounded tail of history: shown as a list, never as cards, because
    // an expired or delivered question cannot be answered any more.
    const closed = snapshot.closedDecisions ?? [];
    const closedTitle = closed.every(decision => decision.deliveryState === 'DELIVERED') ? '已回应的提问'
        : closed.every(decision => decision.deliveryState === 'EXPIRED') ? '已失效的提问' : '已结束的提问';
    const knownRunIds = new Set(turns.map(turn => turn.runId).filter(Boolean));
    const orphanQuestions = open.filter(decision => !knownRunIds.has(decision.runId));

    const scrollRef = useRef<HTMLDivElement | null>(null);
    const followingRef = useRef(true);
    const lastScrollTop = useRef(0);
    const [following, setFollowing] = useState(true);
    const conversationId = snapshot.conversation?.conversationId ?? '';
    const lastMessage = messages[messages.length - 1];
    const contentKey = `${conversationId}|${messages.length}|${lastMessage?.messageId ?? ''}|${tail?.runId ?? ''}`
        + `|${tail?.text.length ?? 0}|${tail?.steps.length ?? 0}|${open.map(item => item.decisionId).join(',')}`;

    // A conversation opens at its newest row. This is a layout effect so the first frame is already at the
    // bottom instead of visibly jumping after paint.
    useLayoutEffect(() => {
        followingRef.current = true;
        setFollowing(true);
        const node = scrollRef.current;
        if (node) {
            node.scrollTop = node.scrollHeight;
            lastScrollTop.current = node.scrollTop;
        }
    }, [conversationId]);

    // New content follows only while the reader is following. Reading a long history is a deliberate act:
    // a token that arrives meanwhile must not take the scroll position away from it.
    useLayoutEffect(() => {
        if (!followingRef.current) return;
        const node = scrollRef.current;
        if (!node) return;
        // A programmatic scroll may not have delivered its scroll event yet when the next token arrives.
        // Comparing with the last known position catches that race: a position that moved away from the
        // bottom without the handler running is still the reader's move, not permission to jump.
        if (Math.abs(node.scrollTop - lastScrollTop.current) > 1) {
            const atBottom = node.scrollHeight - node.scrollTop - node.clientHeight <= 80;
            lastScrollTop.current = node.scrollTop;
            if (!atBottom) {
                followingRef.current = false;
                setFollowing(false);
                return;
            }
        }
        // A reader can be focused on a note even while the timeline is within the follow band.
        // Keep their position through this update, and resume following once they leave the note.
        if (isInCommentary(node, document.activeElement) || hasCommentarySelection(node)) return;
        node.scrollTop = node.scrollHeight;
        lastScrollTop.current = node.scrollTop;
    }, [contentKey]);

    function onScroll() {
        const node = scrollRef.current;
        if (!node) return;
        lastScrollTop.current = node.scrollTop;
        // 80px of slack is the design's "near the bottom" band: a paragraph-height back is still following,
        // while a deliberate scroll up is not.
        const atBottom = node.scrollHeight - node.scrollTop - node.clientHeight <= 80;
        if (atBottom !== followingRef.current) {
            followingRef.current = atBottom;
            setFollowing(atBottom);
        }
    }

    function latest() {
        const node = scrollRef.current;
        if (!node) return;
        followingRef.current = true;
        setFollowing(true);
        node.scrollTop = node.scrollHeight;
        lastScrollTop.current = node.scrollTop;
    }

    /** The newest open question is the reason the entry exists; go to the card, not merely to the bottom. */
    function goToQuestion() {
        const cards = scrollRef.current?.querySelectorAll<HTMLElement>('.decision-card');
        const card = cards && cards.length > 0 ? cards[cards.length - 1] : null;
        if (card) card.scrollIntoView({block: 'center'});
        else latest();
    }

    const card = (decision: Decision) => <DecisionCard key={decision.decisionId} decision={decision}
                                                       busy={busy} fields={drafts[decision.decisionId]}
                                                       unconfirmed={Boolean(unconfirmed?.[decision.decisionId])}
                                                       runBlock={answerBlock(decision, snapshot.runs, stopPendingRunIds)}
                                                       onField={onField} onAnswer={onAnswer} onRecheck={onRecheck}/>;

    return <div className="timeline-shell">
        <div className="timeline" ref={scrollRef} onScroll={onScroll}>
            {messages.length === 0 && !active && <div className="timeline-empty">
                <h2>这个会话还没有消息</h2>
                <p>在下面写第一句话。发送只落一条排队记录，进程什么时候起来由队列决定。</p>
            </div>}
            {turns.map(turn => <TurnView key={turn.key} turn={turn}
                                         decisions={turn.primary
                                             ? open.filter(decision => decision.runId === turn.runId) : []}
                                         card={card}
                                         processLoading={Boolean(turn.runId && processLoading[turn.runId])}
                                         processError={turn.runId ? processError[turn.runId] ?? null : null}
                                         processKey={turn.runId ? `${conversationId}:${turn.runId}` : ''}
                                         processOpen={processOpen}
                                         processHold={processHold}
                                         reading={!following}
                                         onProcessToggle={onProcessToggle}
                                         onProcessEngaged={onProcessEngaged}
                                         stopPending={Boolean(turn.runId && stopPendingRunIds.includes(turn.runId))}
                                         onLoadProcess={onLoadProcess}/>)}
            {orphanQuestions.map(card)}
            {closed.length > 0 && <details className="answered-decisions">
                <summary>{closedTitle} · {closed.length}</summary>
                <ul>{closed.map(decision => <li key={decision.decisionId}>
                    <span>{decision.question}</span>
                    <small>{closedLabel(decision.deliveryState)}</small>
                </li>)}</ul>
            </details>}
        </div>
        {/* A reserved row above the composer: the entry never floats over the last readable lines. Its
            height does not depend on the button, so showing or hiding it cannot move the reader's anchor. */}
        <div className="timeline-actions">
            {!following && <button className="timeline-latest" onClick={open.length > 0 ? goToQuestion : latest}>
                <Icon name={open.length > 0 ? 'warning' : 'restore'} size={13}/>
                {open.length > 0 ? '有待回答的问题 · 前往回答' : '有新内容 · 回到最新'}
            </button>}
        </div>
    </div>;
}

/**
 * One turn: what the user sent, the work it caused, and what came back.
 *
 * <p>`timeline-entry` stays one node per message, exactly as before: the process is a sibling between the
 * input and the reply, not a wrapper that changes the number of message entries probes count.
 */
function TurnView({turn, decisions, card, processLoading, processError, processKey, processOpen, processHold,
                     reading, onProcessToggle, onProcessEngaged, stopPending, onLoadProcess}: {
    turn: Turn;
    decisions: Decision[];
    card: (decision: Decision) => ReactElement;
    processLoading: boolean;
    processError: 'first' | 'more' | null;
    processKey: string;
    processOpen: Record<string, boolean>;
    processHold: Record<string, boolean>;
    reading: boolean;
    onProcessToggle: (key: string, open: boolean) => void;
    onProcessEngaged: (key: string) => void;
    stopPending: boolean;
    onLoadProcess?: (runId: string) => void;
}) {
    const firstUser = turn.messages.findIndex(message => message.role === 'user');
    const split = firstUser >= 0 ? firstUser + 1 : 0;
    const before = turn.messages.slice(0, split);
    const after = turn.messages.slice(split);
    const terminal = turn.process?.terminal ?? null;
    const runEnded = turn.run?.state === 'ENDED';
    const receivedEnding = runEnded || Boolean(terminal);
    const running = turn.live && !terminal && (turn.run ? turn.run.state !== 'ENDED' : true);
    const draft = splitDraft(turn.draft);
    const stored = storedCommentary(after);
    const liveFinal = draft.answer.some(segment => isFinalPhase(segment.phase));
    const held = Boolean(processKey && processHold[processKey]);
    // The run row is the authority for "this turn ended". A terminal frame alone is not: the snapshot can
    // still say RUNNING for one poll, and the plan forbids folding on "some ending" rather than a run that
    // actually closed. Only then does an explicit final answer let commentary move into the work log — and
    // only when that log exists; otherwise the text is the only reply a person has and stays outside.
    const foldNotes = Boolean(turn.process) && runEnded && (liveFinal || stored.hasFinal) && !held && !reading;
    // The saved row is authoritative for every commentary revision it already covers; the live draft only
    // carries the revisions not covered by any saved segment. Both use the same identity key
    // (`native:<messageId>:<firstRevision>`), so a reader's focused/selected note node can be reconciled in
    // place, while a newly saved later note is appended instead of hidden. No text comparison is involved.
    const folded = foldNotes ? mergeAuthoritative(stored.notes, draft.commentary) : [];
    const outsideNotes = foldNotes ? [] : mergeAuthoritative(stored.notes, draft.commentary);
    const hidden = stored.notes.length > 0 ? stored.hidden : EMPTY_HIDDEN;
    const turnRef = useRef<HTMLElement | null>(null);
    // Moving a note into the fold replaces its DOM nodes. A focused link or a live text selection inside
    // those nodes would move to BODY and lose the reader's place, so such a turn keeps its notes outside for
    // the rest of its life. This is a reading guard, not a preference: no toolbar and no reset control.
    useEffect(() => {
        const root = turnRef.current;
        if (!root || !processKey || held) return;
        const checkFocus = () => {
            if (isInCommentary(root, document.activeElement)) onProcessEngaged(processKey);
        };
        const checkSelection = () => {
            if (hasCommentarySelection(root)) onProcessEngaged(processKey);
        };
        document.addEventListener('focusin', checkFocus);
        document.addEventListener('selectionchange', checkSelection);
        return () => {
            document.removeEventListener('focusin', checkFocus);
            document.removeEventListener('selectionchange', checkSelection);
        };
    }, [processKey, held, onProcessEngaged]);
    return <section className={`turn${turn.live ? ' live' : ''}`} ref={turnRef}
                    data-run-id={turn.runId ?? undefined}
                    aria-label={turn.runId ? '这一轮' : undefined}>
        {before.map(message => <MessageRow key={message.messageId} message={message} toolCount={toolCountOf(turn)}
                                           hidden={EMPTY_HIDDEN}/>)}
        {turn.primary && <TurnStatus run={turn.run} stopPending={stopPending}/>}
        {outsideNotes.length > 0 && <WorkNotes notes={outsideNotes}/>}
        {turn.primary && <TurnProcess turn={turn} running={running} ended={receivedEnding}
                     notes={folded}
                     loading={processLoading} error={processError}
                     open={processKey ? processOpen[processKey] : undefined}
                     onToggle={open => processKey && onProcessToggle(processKey, open)}
                     onLoadProcess={onLoadProcess}/>}
        {after.map(message => <MessageRow key={message.messageId} message={message} toolCount={toolCountOf(turn)}
                                          hidden={hidden}/>)}
        {draft.answer.length > 0 && <DraftBubble segments={draft.answer} streaming={running}
                                                   incomplete={runEnded && turn.run?.outputComplete === false}/>}
        {turn.primary && turn.live && running && draft.answer.length === 0 && draft.commentary.length === 0
            && after.length === 0
            && <p className="run-hint">正在执行，收到说明后会显示在这里。</p>}
        {decisions.map(card)}
    </section>;
}

const EMPTY_HIDDEN: ReadonlySet<string> = new Set();

/**
 * Saved commentary that belongs to a turn whose final answer came from storage.
 *
 * <p>Keys are `row:segment` so two messages in one run cannot hide each other's segment. Segments are only
 * folded when the full message is present; the body fallback never hides anything because it has no phase.
 */
function storedCommentary(messages: Message[]): {
    notes: DisplaySegment[];
    hidden: Set<string>;
    hasFinal: boolean;
} {
    const notes: DisplaySegment[] = [];
    const hidden = new Set<string>();
    let hasFinal = false;
    for (const message of messages) {
        if (message.role !== 'agent') continue;
        messageSegments(message as TimelineMessage).forEach((segment, index) => {
            if (isFinalPhase(segment.phase)) hasFinal = true;
            if (segment.phase !== 'commentary') return;
            // The same native id and first event revision as the live segment: a saved takeover then updates
            // the existing note node instead of replacing it. A later segment of the same native message
            // has a different firstRevision and therefore its own key.
            const base = noteKey(segment.messageId, segment.firstRevision, index);
            const key = notes.some(note => note.key === base) ? `${base}:${segment.key}` : base;
            hidden.add(`${message.messageId}:${segment.key}`);
            notes.push({...segment, key});
        });
    }
    return {notes, hidden, hasFinal};
}

/**
 * Combine the authoritative saved notes with the live notes the draft still carries.
 *
 * <p>Whether a live delta is already saved is decided by draftSegments from native identity and run
 * revisions; the renderer must not repeat that decision. Every saved note is kept and every live note the
 * draft retained is kept. A display-key collision only gets a local suffix so React sees two nodes; it
 * never drops either source.
 */
function mergeAuthoritative(saved: DisplaySegment[], live: DisplaySegment[]): DisplaySegment[] {
    const merged = [...saved];
    const used = new Set(saved.map(note => note.key));
    for (const note of live) {
        let key = note.key;
        let suffix = 2;
        while (used.has(key)) key = `${note.key}#live${suffix++}`;
        used.add(key);
        merged.push(key === note.key ? note : {...note, key});
    }
    merged.sort((left, right) => {
        const a = typeof left.firstRevision === 'number' ? left.firstRevision : Number.POSITIVE_INFINITY;
        const b = typeof right.firstRevision === 'number' ? right.firstRevision : Number.POSITIVE_INFINITY;
        return a - b;
    });
    return merged;
}

/** Identity key shared by a live and a saved note: the first event revision is stable across takeover. */
function noteKey(messageId: string | null, firstRevision: number | null | undefined, index: number): string {
    if (typeof firstRevision === 'number') return `rev:${firstRevision}`;
    return messageId ? `native:${messageId}` : `anon:${index}`;
}

/** A history read that has not happened yet must not look like "zero tool calls". */
function toolCountOf(turn: Turn): number | null {
    return turn.process ? turn.toolCount : null;
}

/**
 * The run's own ending, outside the fold.
 *
 * <p>An incomplete output or an abnormal ending is a fact about this turn, not a detail of how it worked;
 * it stays visible even when the process is collapsed. A normal completion adds no banner: the header
 * phase already says it, and repeating it would read as a platform verdict on the agent's answer.
 */
function TurnStatus({run, stopPending}: {run: Turn['run']; stopPending: boolean}) {
    if (stopPending || run?.state === 'STOPPING') {
        return <p className="turn-status" role="status">已请求停止，正在等待确认。</p>;
    }
    if (!run) return null;
    if (run.state !== 'ENDED') return null;
    if (run.outputComplete === false) {
        return <p className="turn-status warn" role="status">输出不完整，以下是已收到的内容。</p>;
    }
    switch (run.endReason) {
        case 'COMPLETED':
            return null;
        case 'FAILED':
            return <p className="turn-status danger" role="status">本轮失败：执行没有完成。</p>;
        case 'CONFIG_MISMATCH':
            return <p className="turn-status danger" role="status">本轮失败：执行配置与要求不一致。</p>;
        case 'UNSUPPORTED':
            return <p className="turn-status danger" role="status">本轮失败：当前部署不支持这次执行。</p>;
        case 'CRASHED':
            return <p className="turn-status danger" role="status">进程已退出。</p>;
        case 'INTERRUPTED':
            return <p className="turn-status" role="status">本轮已中断。</p>;
        case 'CANCELLED':
            return <p className="turn-status" role="status">本轮已取消。</p>;
        case 'OUTPUT_LOST':
            return <p className="turn-status warn" role="status">输出丢失，已收到的内容仍保留。</p>;
        default:
            return <p className="turn-status" role="status">本轮已结束，结果未知。</p>;
    }
}

/** Commentary that is not folded: readable in place, at the same left edge as the answer. */
function WorkNotes({notes}: {notes: DisplaySegment[]}) {
    return <section className="work-notes" aria-label="工作说明">
        {notes.map(note => <div className="work-note" key={note.key}>
            {segmentPhaseLabel(note.phase) && <span className="work-note-label">
                {segmentPhaseLabel(note.phase)}
            </span>}
            <Markdown className="bubble-body" text={note.text}/>
        </div>)}
    </section>;
}

/** The folded work of one run: live frames, a loaded history read, or an explicit on-demand entry. */
function TurnProcess({turn, running, ended, notes, loading, error, open, onToggle, onLoadProcess}: {
    turn: Turn;
    running: boolean;
    ended: boolean;
    notes: DisplaySegment[];
    loading: boolean;
    error: 'first' | 'more' | null;
    open?: boolean;
    onToggle: (open: boolean) => void;
    onLoadProcess?: (runId: string) => void;
}) {
    if (turn.process) {
        return <>
            <ProcessDisclosure steps={turn.process.steps} notes={notes} running={running} ended={ended}
                               partial={Boolean(turn.process.hasMore)} runId={turn.process.runId}
                               open={open} onToggle={onToggle}/>
            {turn.process.hasMore && loadRow(turn.runId, loading, error, onLoadProcess, '加载更多过程')}
        </>;
    }
    const runId = turn.runId;
    if (!runId || !onLoadProcess) return null;
    if (loading) return <p className="process-loading" role="status">正在读取工作过程…</p>;
    if (error) return <div className="process-failed" role="status">
        <span>工作过程暂时无法读取。</span>
        <button className="process-load" onClick={() => onLoadProcess(runId)}>重试读取</button>
    </div>;
    if (turn.run?.state === 'QUEUED') return <p className="run-hint">这一轮还在排队，还没有工作过程。</p>;
    return <button className="process-load" onClick={() => onLoadProcess(runId)}>
        <Icon name="clock" size={13}/>查看工作过程
    </button>;
}

function loadRow(runId: string | null, loading: boolean, error: 'first' | 'more' | null,
                 onLoadProcess: ((runId: string) => void) | undefined, label: string): ReactElement | null {
    if (!runId || !onLoadProcess) return null;
    if (loading) return <p className="process-loading" role="status">正在读取更多过程…</p>;
    if (error) return <div className="process-failed" role="status">
        <span>后续记录暂时无法读取。</span>
        <button className="process-load" onClick={() => onLoadProcess(runId)}>重试加载</button>
    </div>;
    return <button className="process-load" onClick={() => onLoadProcess(runId)}>{label}</button>;
}

/**
 * The received answer, before or after settlement.
 *
 * <p>While text is still arriving the segment is a live draft; once the run ended without a stored row the
 * same text is "已收到的内容" and no caret is shown. The role never claims a final answer for text the
 * protocol did not label as one.
 */
function DraftBubble({segments, streaming, incomplete}: {
    segments: TextSegment[];
    streaming: boolean;
    incomplete: boolean;
}) {
    const hasFinal = segments.some(segment => isFinalPhase(segment.phase));
    const role = streaming
        ? (hasFinal ? 'Agent 回复 · 正在输出' : 'Agent 内容')
        : (incomplete ? 'Agent 回复 · 已收到的内容' : 'Agent 回复');
    return <article className={`bubble agent${streaming ? ' streaming' : ''}${incomplete ? ' incomplete' : ''}`}
                    aria-live={streaming ? 'polite' : undefined}>
        <span className="bubble-role">{role}</span>
        {segments.map((segment, index) => <Markdown key={`${segment.messageId ?? 'live'}-${index}`}
                                                    className="bubble-body" text={segment.text}/>)}
        {streaming && <span className="stream-caret" aria-hidden="true"/>}
    </article>;
}

/** Split a live draft into commentary (readable in the process log) and the answer itself. */
function splitDraft(segments: TextSegment[]): {commentary: DisplaySegment[]; answer: TextSegment[]} {
    const commentary: DisplaySegment[] = [];
    const answer: TextSegment[] = [];
    segments.forEach((segment, index) => {
        if (segment.phase === 'commentary') {
            commentary.push({
                key: noteKey(segment.messageId, segment.firstRevision, index),
                messageId: segment.messageId, phase: segment.phase, text: segment.text,
                firstRevision: segment.firstRevision,
            });
        } else {
            answer.push(segment);
        }
    });
    return {commentary, answer};
}

function MessageRow({message, toolCount, hidden}: {
    message: Message;
    toolCount: number | null;
    hidden: ReadonlySet<string>;
}) {
    if (!messageHasContent(message, hidden)) return null;
    return <div className="timeline-entry">
        <MessageBubble message={message} toolCount={toolCount} hidden={hidden}/>
    </div>;
}

/** A folded commentary-only bubble has nothing left to read; its attachments still keep it visible. */
function messageHasContent(message: Message, hidden: ReadonlySet<string>): boolean {
    if ((message.attachments ?? []).length > 0) return true;
    if (message.role !== 'agent') return true;
    return messageSegments(message as TimelineMessage)
        .some(segment => !hidden.has(`${message.messageId}:${segment.key}`));
}

/**
 * An agent message is the agent's report, not the console's verdict: the page marks it as such and
 * points at the process log instead of restating the claim ("tests pass") as a checked fact.
 */
function MessageBubble({message, toolCount, hidden}: {
    message: Message;
    toolCount: number | null;
    hidden: ReadonlySet<string>;
}) {
    const role = message.role === 'user' ? '你' : message.role === 'agent' ? 'Agent 报告' : '系统';
    const attached = message.attachments ?? [];
    const segments = messageSegments(message as TimelineMessage)
        .filter(segment => !hidden.has(`${message.messageId}:${segment.key}`));
    const phased = segments.some(segment => segmentPhaseLabel(segment.phase));
    return <article className={`bubble ${message.role}${phased ? ' phased' : ''}`}>
        <span className="bubble-role">{role}
            {message.role === 'agent' && toolCount !== null
                && <span className="bubble-evidence">
                    {toolCount > 0 ? `· ${toolCount} 次工具调用` : '· 无工具调用记录'}
                </span>}
        </span>
        {phased
            ? segments.map(segment => {
                const label = segmentPhaseLabel(segment.phase);
                return label
                    ? <section className={`bubble-segment phase-${segment.phase}`} key={segment.key}>
                        <span className="bubble-segment-label">{label}</span>
                        <Markdown className="bubble-body" text={segment.text}/>
                    </section>
                    : <Markdown key={segment.key} className="bubble-body" text={segment.text}/>;
            })
            : segments.map(segment => <Markdown key={segment.key} className="bubble-body" text={segment.text}/>)}
        {attached.length > 0 && <div className="message-attachments">
            {attached.map(attachment => <MessageAttachment key={attachment.attachmentId}
                                                           conversationId={message.conversationId}
                                                           attachment={attachment}/>)}
        </div>}
        {message.createdAt && <time className="bubble-time">{clock(message.createdAt)}</time>}
    </article>;
}

/**
 * One stored attachment of a sent message.
 *
 * <p>The link is the server's content route, resolved from the id: this side never names a storage path.
 * An image is shown as its own thumbnail because the bytes are an image; every other file is a download
 * under the name the server kept, with its size visible so a person knows what they are about to open.
 */
function MessageAttachment({conversationId, attachment}: {
    conversationId: string;
    attachment: Message['attachments'][number];
}) {
    const url = attachmentContentUrl(conversationId, attachment.attachmentId);
    if (attachment.kind === 'image') {
        return <a className="message-attachment image" href={url} target="_blank" rel="noreferrer"
                  title={attachment.fileName}>
            <img src={url} alt={attachment.fileName} loading="lazy"/>
            <span className="message-attachment-name">{attachment.fileName}</span>
        </a>;
    }
    return <a className="message-attachment" href={url} download={attachment.fileName}
              title={attachment.fileName}>
        <Icon name="file" size={14}/>
        <span className="message-attachment-name">{attachment.fileName}</span>
        <small>{formatBytes(attachment.sizeBytes)}</small>
        <span className="message-attachment-action">下载</span>
    </a>;
}

/** A decision is open while it can still be answered; a delivered one is history. */
function isOpen(decision: Decision): boolean {
    return decision.deliveryState === 'QUEUED' || decision.deliveryState === 'SENDING';
}

/**
 * A closed question's own word for its state, from the one table the card uses too.
 *
 * <p>A closed question was delivered to the process that asked it, expired with its run, or was never
 * answerable here at all. None of the three is rewritten as "answered", and `UNSUPPORTED` is not read as
 * an expiry: it means this deployment could not answer that native request.
 */
function closedLabel(state: Decision['deliveryState']): string {
    return decisionStateLabel(state);
}

function clock(iso: string): string {
    const at = new Date(iso);
    return Number.isNaN(at.getTime()) ? '' : at.toLocaleTimeString('zh-CN', {hour12: false});
}
