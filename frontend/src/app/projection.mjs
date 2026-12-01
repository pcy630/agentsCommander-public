/**
 * The run tail: one run's stored frames folded into the two things the page shows.
 *
 * <p>Everything here is a pure function of the frames the server already committed. The page never
 * invents a state: `state` and `endReason` come from the run row, the live text from `run.text.delta`,
 * and a frame that arrives twice is the same frame (the server's `event_id` is the dedup key, not a
 * timestamp and not a local counter).
 */

import {messageSegments, usableSegments} from './message-segments.mjs';

/** Event types that belong to the folded process log rather than the answer itself. */
export const PROCESS_TYPES = Object.freeze({
    STARTED: 'run.turn.started',
    TOOL: 'run.tool',
    DECISION: 'run.decision',
    COMPLETED: 'run.turn.completed',
    FAILED: 'run.turn.failed',
    INTERRUPTED: 'run.turn.interrupted',
    PROGRESS: 'run.progress',
    TEXT: 'run.text.delta',
});

/**
 * A fresh tail for one run. `cursor` is the last revision already applied, so a reconnect asks for
 * `after=cursor` and receives each event exactly once.
 *
 * <p>`text` is what a person may read, and `segments` keeps the native message boundaries that text was
 * made of. A native `messageId` is an identity, never a guess: two deltas with the same id are one
 * segment, and a delta without an id is its own anonymous segment rather than being merged into a
 * neighbour it cannot be proven to continue. Reasoning (`stream=thought`) is not part of either: the
 * console has never had a public reasoning view and this projection must not add one.
 */
export function createTail(runId, revision = 0) {
    return {runId, cursor: revision, seen: new Set(), text: '', segments: [], parts: [], steps: [],
        terminal: null, gaps: 0, pendingPhases: {}};
}

/** Folds one frame. A repeated `eventId` — or anything at or below the cursor — is already applied. */
export function reduceTail(tail, frame) {
    if (frame.runId && frame.runId !== tail.runId) return tail;
    if (tail.seen.has(frame.eventId) || frame.revision <= tail.cursor) return tail;
    const next = {
        runId: tail.runId,
        cursor: Math.max(tail.cursor, frame.revision),
        seen: new Set(tail.seen).add(frame.eventId),
        text: tail.text,
        segments: tail.segments ?? [],
        parts: tail.parts ?? [],
        steps: tail.steps,
        terminal: tail.terminal,
        gaps: tail.gaps,
        pendingPhases: tail.pendingPhases ?? {},
    };
    const payload = frame.payload ?? {};
    if (frame.type === PROCESS_TYPES.TEXT) {
        const stream = typeof payload.stream === 'string' ? payload.stream : 'stdout';
        const phase = typeof payload.phase === 'string' && payload.phase.length > 0 ? payload.phase : null;
        const messageId = typeof payload.messageId === 'string' && payload.messageId.length > 0
            ? payload.messageId : null;
        const text = typeof payload.text === 'string' ? payload.text : '';
        // Reasoning is stored as a text delta too; it has never been part of the public answer and this
        // projection must not become the place that starts showing it. Its phase, if any, is ignored too.
        if (stream === 'thought') return next;
        // The contract's one non-append mode: an empty-text metadata frame declares the native phase of a
        // message whose text already arrived. It updates that identity and never adds characters. A phase
        // that arrives before the text is cached and attached when the segment first appears.
        if (payload.mode === 'metadata') {
            if (messageId && phase) {
                next.pendingPhases = {...next.pendingPhases, [messageId]: phase};
                next.segments = setSegmentPhase(next.segments, messageId, phase, frame.revision);
            }
            return next;
        }
        if (text.length > 0) next.text = tail.text + text;
        if (text.length > 0 || phase) {
            const effective = phase ?? (messageId ? next.pendingPhases[messageId] ?? null : null);
            if (phase && messageId) next.pendingPhases = {...next.pendingPhases, [messageId]: phase};
            if (text.length > 0) {
                next.parts = [...next.parts, {revision: frame.revision, messageId, stream, text,
                    phase: effective}];
            }
            next.segments = appendSegment(next.segments,
                {messageId, stream, phase: effective, text, firstRevision: frame.revision,
                    lastRevision: frame.revision});
        }
        return next;
    }
    if (frame.type === PROCESS_TYPES.TOOL || frame.type === PROCESS_TYPES.PROGRESS
        || frame.type === PROCESS_TYPES.STARTED || frame.type === PROCESS_TYPES.DECISION) {
        next.steps = [...tail.steps, step(frame, payload)];
        return next;
    }
    if (frame.type === PROCESS_TYPES.COMPLETED || frame.type === PROCESS_TYPES.FAILED
        || frame.type === PROCESS_TYPES.INTERRUPTED) {
        next.terminal = frame.type;
        next.steps = [...tail.steps, step(frame, payload)];
        return next;
    }
    next.gaps = tail.gaps + 1;
    return next;
}

function appendSegment(segments, incoming) {
    const last = segments[segments.length - 1];
    if (last && last.messageId === incoming.messageId && last.stream === incoming.stream) {
        return [...segments.slice(0, -1), {
            ...last,
            text: last.text + incoming.text,
            // A later structured phase belongs to the same native message. It updates that segment and
            // never splits it or changes its identity.
            phase: incoming.phase ?? last.phase ?? null,
            firstRevision: last.firstRevision ?? incoming.firstRevision ?? null,
            lastRevision: incoming.lastRevision ?? last.lastRevision ?? null,
        }];
    }
    if (incoming.text.length === 0) return segments;
    return [...segments, incoming];
}

/**
 * Applies a phase to an existing native identity without touching its text.
 *
 * <p>This is the entrance for `mode=metadata`. A phase that arrives before any text is remembered by
 * `reduceTail` in `pendingPhases` and attached when the first delta creates the segment. An unknown or
 * missing phase is stored as-is; nothing is inferred. The metadata revision is part of the segment's
 * coverage: the backend's `lastRevision` includes metadata, so a stored segment can prove it covers the
 * live one even when its text did not change.
 */
export function setSegmentPhase(segments, messageId, phase, revision = null) {
    if (typeof messageId !== 'string' || messageId.length === 0) return segments;
    if (typeof phase !== 'string' || phase.length === 0) return segments;
    let changed = false;
    const next = segments.map(segment => {
        if (segment.messageId !== messageId) return segment;
        changed = true;
        return {...segment, phase,
            lastRevision: typeof revision === 'number'
                ? Math.max(segment.lastRevision ?? revision, revision)
                : segment.lastRevision ?? null};
    });
    return changed ? next : segments;
}

/**
 * One folded frame in the process log.
 *
 * <p>A tool frame keeps the structured lifecycle facts the backend projected (`itemId`, `kind` and the
 * raw lifecycle word). `text` is only the human-readable sentence; it is never parsed back into a
 * status, so a frame that carries no structured lifecycle word stays `phase: null`.
 */
function step(frame, payload) {
    return {
        eventId: frame.eventId,
        type: frame.type,
        at: frame.occurredAt,
        revision: frame.revision,
        label: stepLabel(frame.type, payload),
        detail: typeof payload.text === 'string' ? payload.text
            : typeof payload.detail === 'string' ? payload.detail
                : typeof payload.kind === 'string' ? payload.kind : '',
        itemId: typeof payload.itemId === 'string' ? payload.itemId : null,
        kind: typeof payload.kind === 'string' ? payload.kind : null,
        // Contract field first; `phase`/`status` are accepted only as structured fallbacks for a frame
        // recorded before the lifecycle field existed. `text` is never inspected here.
        phase: typeof payload.lifecycle === 'string' ? payload.lifecycle
            : typeof payload.phase === 'string' ? payload.phase
                : typeof payload.status === 'string' ? payload.status : null,
        outcome: typeof payload.outcome === 'string' ? payload.outcome : null,
    };
}

/** One short line per folded frame; the raw type stays in `data-type` for anyone debugging. */
export function stepLabel(type, payload) {
    if (type === PROCESS_TYPES.STARTED) return '开始这一轮';
    if (type === PROCESS_TYPES.COMPLETED) return '这一轮结束';
    if (type === PROCESS_TYPES.FAILED) return '这一轮失败';
    if (type === PROCESS_TYPES.INTERRUPTED) return '这一轮被中断';
    if (type === PROCESS_TYPES.DECISION) return 'Agent 提出问题';
    if (type === PROCESS_TYPES.PROGRESS) return payload.phase ? `进度 · ${payload.phase}` : '进度更新';
    const kind = typeof payload.kind === 'string' ? payload.kind : '';
    const names = {commandExecution: '命令执行', fileChange: '文件修改', mcpToolCall: '工具调用'};
    return names[kind] ?? (kind || '工具活动');
}

/**
 * The run the page tails: the newest one the server has not closed yet. A run that is `STOPPING` still
 * produces frames, so it stays tailed until the row says `ENDED`.
 */
export function activeRun(runs) {
    return (runs ?? []).find(run => run.state !== 'ENDED') ?? null;
}

/**
 * Why an open question may not be answered right now, or null when it may.
 *
 * <p>The authority is the run row, not the question row. A stopping or ended run keeps a `QUEUED` decision
 * until settlement, and answering it would authorize work on a process the user already asked to stop — so the
 * card and the actual answer entry both consult this one rule. A page that has <em>requested</em> a stop holds
 * the same lock until the run is observed as ended: "the stop was sent" is not evidence that the process
 * stopped, and a lost receipt must not reopen an approval.
 *
 * <p>It says nothing about questions that are already closed: `SENDING`, `DELIVERED`, `EXPIRED` and
 * `UNSUPPORTED` keep their own rules, which this function never relaxes.
 *
 * @returns a user-readable reason to refuse, or null when the question is answerable now
 */
export function answerBlock(decision, runs, stopPending = null) {
    if (!decision || decision.deliveryState !== 'QUEUED') return null;
    const list = Array.isArray(runs) ? runs : [];
    const run = list.find(item => item && item.runId === decision.runId) ?? null;
    if (!run) return '这一轮的执行记录已经不在了，因此这个提问不能再回答。';
    if (run.state === 'ENDED') return '这一轮已经结束，这个提问不能再回答。';
    if (run.state === 'STOPPING') return '这一轮正在停止；在停止确认前不能再回答它。';
    if (run.state !== 'RUNNING' && run.state !== 'WAITING') {
        return '这一轮还没有开始执行，这个提问暂时不能回答。';
    }
    if (stopPendingRuns(stopPending).has(run.runId)) {
        return '已请求停止这一轮；在停止确认前不能再回答它。';
    }
    return null;
}

/**
 * “已经请求过停止”的 run 集合：一次调用可能只是一个 id，也可能是按 run 记的表。
 *
 * <p>停止事实是按 run 累加的（同页两个项目、两个 run 各自停在半路），所以这里的输入是集合而不是
 * 单个 id；旧的单 id 形状也接受，免得调用方复制一份看法。
 */
function stopPendingRuns(stopPending) {
    if (typeof stopPending === 'string') return new Set([stopPending]);
    if (Array.isArray(stopPending)) return new Set(stopPending);
    if (stopPending instanceof Set) return stopPending;
    return new Set();
}

/**
 * The run a stop action may name: the newest row that is actually producing or holding output.
 *
 * <p>Display and stop are different questions. `activeRun` follows the newest admission, which is what the
 * timeline shows next; but with a long queue that row is `QUEUED`, and it has no process to interrupt. A
 * stop request aimed at it would cancel work that never started and leave the running row untouched, so
 * the stop action reads this function instead. `QUEUED` is never a stop target: cancelling a queued
 * admission is its own action, never a side effect of "stop".
 */
export function stopTarget(runs) {
    return (runs ?? []).find(run => run.state === 'RUNNING' || run.state === 'WAITING'
        || run.state === 'STOPPING') ?? null;
}

/**
 * Which run the process log follows, in the order the design fixes (design §6.4).
 *
 * <p>A live run first — that is where output is still arriving. When nothing is live, the most recent
 * ending, because its frames are the record of how the last answer was produced. Only then a pure queued
 * placeholder, which has no frames at all. Picking `runs[0]` instead would let a queued successor replace
 * the run that is actually producing text, which is the one thing the page exists to show.
 */
export function tailTarget(runs) {
    const list = runs ?? [];
    const live = list.find(run => run.state === 'RUNNING' || run.state === 'WAITING' || run.state === 'STOPPING');
    if (live) return live;
    const ended = list.find(run => run.state === 'ENDED');
    if (ended) return ended;
    return list[0] ?? null;
}

/**
 * The live answer text, or nothing when the stored row already carries it.
 *
 * <p>Two runs can have text at once in the page's memory — the one that just closed and the one that
 * replaced it — so the check is per run id: an agent message for a *different* run must not erase the
 * draft that has not been stored yet. And a terminal frame can arrive before the snapshot that contains
 * the message it closes; hiding the draft on "the run ended" would blank the reply for one poll interval,
 * so the condition is the stored row, not the phase.
 */
/**
 * The live answer text, empty once a stored row provably carries it.
 *
 * <p>This is the plain-string view of {@link draftSegments}; the segment form is what the page renders
 * because it can keep the unsaved identities visible beside the saved ones.
 */
export function draftText(tail, messages) {
    return draftSegments(tail, messages).map(segment => segment.text).join('');
}

/**
 * The live draft at native-message granularity, minus the part the stored rows already carry.
 *
 * <p>Coverage is decided by identity and revision, never by text:
 *
 * <ul>
 *   <li>A delta keeps its own event revision. A delta with a native message id is covered only when a
 *       stored segment carries that same id and the delta's revision is at or before that segment's
 *       `lastRevision`. Metadata revisions are inside that range; another native message is untouched.</li>
 *   <li>A message without segments is a legacy aggregate row. Its `runRevision` says which revisions its
 *       body was projected from, so deltas at or before it are covered. A snapshot without that number
 *       proves nothing and the draft stays whole.</li>
 *   <li>No text equality, prefix or substring is used: two different identities may legally carry the same
 *       words, and a partial match cannot prove which one was saved.</li>
 * </ul>
 */
export function draftSegments(tail, messages) {
    if (!tail || !tail.text) return [];
    const parts = Array.isArray(tail.parts) && tail.parts.map(part => part.text).join('') === tail.text
        ? tail.parts
        : [{revision: null, messageId: null, stream: 'stdout', text: tail.text}];
    const replies = (messages ?? []).filter(message => message.runId === tail.runId && message.role === 'agent');
    if (replies.length === 0) return partsToSegments(parts, tail.pendingPhases);
    // The common condition: without the saved row's runRevision, nothing is proven saved — even when a
    // segment with the same native id has a revision. A missing version must never clear the draft.
    const segmented = replies.filter(message => usableSegments(message)
        && revisionOf(message.runRevision) !== null);
    const segmentedRevision = maxRevision(segmented.map(message => message.runRevision));
    let remaining = coverByIdentity(parts, segmented.flatMap(message => messageSegments(message)));
    // A delta with no native identity has nothing to match; the saved row's own runRevision is the only
    // coverage statement. An identified delta never borrows this branch: a different native message may be
    // unsaved even though its revision is inside the row's range.
    if (segmentedRevision !== null) {
        remaining = remaining.filter(part => {
            if (part.messageId) return true;
            const revision = revisionOf(part.revision);
            return revision === null || revision > segmentedRevision;
        });
    }
    remaining = coverLegacyRows(remaining, replies.filter(message => !usableSegments(message)));
    return partsToSegments(remaining, tail.pendingPhases);
}

/**
 * Removes only deltas whose own revision is inside a saved segment of the same native identity.
 *
 * <p>The delta revision is the stored event revision; it is not reconstructed from text length. A stored
 * segment with no `lastRevision` cannot prove coverage and removes nothing.
 */
function coverByIdentity(parts, stored) {
    const saved = new Map();
    for (const segment of stored) {
        if (!segment.messageId) continue;
        const last = revisionOf(segment.lastRevision);
        if (last === null) continue;
        saved.set(segment.messageId, Math.max(saved.get(segment.messageId) ?? last, last));
    }
    if (saved.size === 0) return parts;
    return parts.filter(part => {
        const last = part.messageId ? saved.get(part.messageId) : undefined;
        if (last === undefined) return true;
        const revision = revisionOf(part.revision);
        if (revision === null) return true;
        return revision > last;
    });
}

/**
 * A fallback row (empty/missing/mismatched segments) covers every delta up to its `runRevision`.
 *
 * <p>The body is the whole saved reply for that range; no text comparison is involved. When there are
 * several such rows, each row's range is a fact and the widest range is the union. A row without
 * `runRevision` proves no coverage.
 */
function coverLegacyRows(parts, messages) {
    const runRevision = maxRevision(messages.map(message => message.runRevision));
    if (runRevision === null) return parts;
    return parts.filter(part => {
        const revision = revisionOf(part.revision);
        return revision === null || revision > runRevision;
    });
}

function maxRevision(values) {
    let max = null;
    for (const value of values) {
        const revision = revisionOf(value);
        if (revision === null) continue;
        max = max === null ? revision : Math.max(max, revision);
    }
    return max;
}

/** Merge adjacent deltas of one native identity back into display segments. */
function partsToSegments(parts, pendingPhases) {
    const segments = [];
    for (const part of parts) {
        const messageId = part.messageId ?? null;
        const stream = part.stream ?? 'stdout';
        // The resolved phase (possibly corrected by a later metadata event) is authoritative. A later
        // part's original inline phase must not restore the earlier value when the parts are merged.
        const phase = (messageId ? pendingPhases?.[messageId] ?? null : null) ?? part.phase ?? null;
        const last = segments[segments.length - 1];
        if (last && last.messageId === messageId && last.stream === stream) {
            last.text += part.text;
            if (phase) last.phase = phase;
            if (typeof part.revision === 'number') last.lastRevision = part.revision;
            continue;
        }
        segments.push({messageId, stream, phase, text: part.text,
            firstRevision: typeof part.revision === 'number' ? part.revision : null,
            lastRevision: typeof part.revision === 'number' ? part.revision : null});
    }
    return segments;
}

function revisionOf(value) {
    return typeof value === 'number' && Number.isFinite(value) ? value : null;
}

/** The five-value phase in the words the console uses; never a derived "done". */
export function phaseLabel(run) {
    if (!run) return '空闲';
    switch (run.state) {
        case 'QUEUED': return '排队中';
        case 'RUNNING': return '执行中';
        case 'WAITING': return '等待回应';
        case 'STOPPING': return '正在停止';
        default: return endLabel(run.endReason, run.outputComplete);
    }
}

export function endLabel(endReason, outputComplete) {
    const base = {
        COMPLETED: '已完成',
        FAILED: '失败',
        CANCELLED: '已取消',
        INTERRUPTED: '被中断',
        CRASHED: '进程崩溃',
        OUTPUT_LOST: '输出丢失',
        CONFIG_MISMATCH: '配置不匹配',
        UNSUPPORTED: '不支持',
        UNKNOWN: '结局未知',
    }[endReason] ?? '已结束';
    return outputComplete ? base : `${base} · 输出不完整`;
}

/** `run.decision` carries the options the CLI offered; the card renders them, it never invents one. */
export function decisionOptions(decision) {
    const options = decision?.options;
    if (!Array.isArray(options)) return [];
    return options.map((option, index) => {
        if (typeof option === 'string') return {value: option, label: option, index};
        const value = option && typeof option === 'object'
            ? option.optionId ?? option.id ?? option.value ?? option.label ?? index
            : index;
        const label = option && typeof option === 'object'
            ? option.name ?? option.label ?? option.title ?? String(value)
            : String(option);
        return {value, label, index};
    });
}
