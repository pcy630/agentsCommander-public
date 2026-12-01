/**
 * One conversation as turns: the input, the work it caused, and the reply it produced.
 *
 * <p>Everything here is a pure projection of rows the server already stored plus the live tail. It never
 * invents a phase, a success or a message identity:
 *
 * <ul>
 *   <li>Messages stay in the order the server stored them. A run's own rows form one turn; a message
 *       without a run id stays its own turn, so a legacy row is never attached to work it did not cause.</li>
 *   <li>Tool frames collapse by the native `itemId` inside one run. A frame without one stays its own
 *       activity. A lifecycle word is read from the structured payload only — never parsed out of `text`.</li>
 *   <li>Saved segments are used only when they reproduce the stored body exactly; otherwise the body is
 *       the whole answer. The optional `MessageView.segments` field is read in `message-segments.mjs`
 *       alone, so the contract shape can change there and nowhere else.</li>
 * </ul>
 */

import {draftSegments} from './projection.mjs';
import {messageSegments} from './message-segments.mjs';

export {messageSegments};

const TOOL_LABELS = Object.freeze({
    commandExecution: '命令执行',
    fileChange: '文件修改',
    mcpToolCall: '工具调用',
});

/**
 * The phases that mean "this is the answer the agent chose to end with".
 *
 * <p>Codex's protocol has three values: `commentary`, `partial_answer` and `final_answer`. A partial
 * answer is a reply that may grow further; it is neither commentary to fold nor a final answer to
 * emphasise. Anything else — an unknown spelling or a missing field — stays unknown and fully visible.
 */
export function isFinalPhase(phase) {
    return phase === 'final_answer';
}

/** The page's own words for a native message phase; an unknown phase gets no invented label. */
export function segmentPhaseLabel(phase) {
    if (phase === 'commentary') return '工作说明';
    if (phase === 'partial_answer') return '部分回复';
    if (isFinalPhase(phase)) return '回复';
    return null;
}

/**
 * The lifecycle of one tool item, normalized once.
 *
 * <p>The backend is about to expose a structured lifecycle. This function is the only adapter between that
 * enum and the page's words, so a field or spelling change is a one-line edit here. It does not read
 * `text`: the sentence is for people, and treating it as protocol would make a wording change a status
 * change. `null` means "this frame carried no lifecycle word"; `unknown` means it carried one this page
 * does not recognise.
 *
 * <p>`completed` is only "the call ended". ACP's native `completed` status is a success signal, but only
 * the backend can say that the status came from ACP rather than from a generic item completion; until a
 * trusted success field travels with the frame, this function never promotes an end to a success.
 */
export function toolPhase(raw) {
    if (typeof raw !== 'string' || raw.length === 0) return null;
    const value = raw.toLowerCase();
    if (value === 'started' || value === 'in_progress' || value === 'running') return 'started';
    if (value === 'completed' || value === 'done') return 'completed';
    if (value === 'failed' || value === 'error') return 'failed';
    if (value === 'cancelled' || value === 'canceled') return 'cancelled';
    return 'unknown';
}

/** The native outcome the projection may carry; a generic completion never becomes one. */
export function toolOutcome(raw) {
    if (raw === 'failed' || raw === 'declined') return raw;
    return null;
}

const PHASE_RANK = {started: 1, completed: 2, failed: 2, cancelled: 2, unknown: 0};

/**
 * The words one tool row shows, from its structured lifecycle and outcome.
 *
 * <p>An outcome the native side named wins over the generic lifecycle: failed/declined are facts. A
 * `completed` with no outcome is only "已结束" — the public projection does not carry a success promise, so
 * the page never adds a check mark. A call that only ever started cannot keep saying 进行中 after its run
 * ended; it says the end was never received.
 */
export function toolStatusLabel(phase, outcome, ended) {
    if (outcome === 'failed' || phase === 'failed') return '失败';
    if (outcome === 'declined') return '被拒绝';
    if (phase === 'cancelled') return '已取消';
    if (phase === 'completed') return '已结束';
    if (phase === 'started') return ended ? '未收到结束状态' : '进行中';
    if (phase === 'unknown') return '状态未知';
    return ended ? '未收到结束状态' : '状态未知';
}

/** "completed" is an end, not a success: the caller must not promote it on its own. */
export function toolPhaseLabel(phase) {
    return toolStatusLabel(phase, null, false);
}

/** The tool's own kind as a readable label; an unmapped kind stays exactly as the protocol spelled it. */
export function toolLabel(kind) {
    if (typeof kind !== 'string' || kind.length === 0) return '工具活动';
    return TOOL_LABELS[kind] ?? kind;
}

/**
 * An optional public summary the frame carried, never the standard lifecycle sentence.
 *
 * <p>The adapters project `text` as `<kind>: started|completed`; the row already says the kind and the
 * status, so repeating that sentence would add noise without information. Anything else the projection
 * chose to publish is kept verbatim. This is presentation filtering, not status inference.
 */
function toolSummary(step) {
    const detail = typeof step.detail === 'string' ? step.detail.trim() : '';
    if (!detail) return '';
    return /^[^:]+:\s*(started|in_progress|running|completed|failed|cancelled|canceled)$/i.test(detail)
        ? '' : detail;
}

/**
 * Fold raw process frames into tool activities and the remaining lifecycle events.
 *
 * <p>One native item id inside one run is one activity no matter how many frames it produced (start,
 * progress, end). Frames are applied in revision order, and the last recognised lifecycle word wins; a
 * later frame without one does not erase the earlier fact. Activities keep first-seen order. The key
 * includes the run id because the same native item id in two runs is two calls.
 *
 * @param {import('./projection.mjs').Step[]} steps
 * @param {string} [runId]
 */
export function groupToolSteps(steps, runId = '') {
    const activities = [];
    const byItem = new Map();
    const events = [];
    for (const step of steps ?? []) {
        if (step.type !== 'run.tool') {
            events.push(step);
            continue;
        }
        const itemId = typeof step.itemId === 'string' && step.itemId.length > 0 ? step.itemId : null;
        const mapKey = itemId ? `${runId}\u0000${itemId}` : null;
        if (mapKey) {
            const existing = byItem.get(mapKey);
            if (existing) {
                existing.frames += 1;
                existing.lastAt = step.at;
                existing.lastRevision = Math.max(existing.lastRevision ?? step.revision, step.revision);
                const phase = toolPhase(step.phase);
                // The greatest lifecycle seen wins: a late start frame cannot move a completed call back to
                // "running", and an unknown word cannot erase a known lifecycle.
                if (phase && (PHASE_RANK[phase] ?? 0) >= (PHASE_RANK[existing.phase] ?? 0)) {
                    existing.phase = phase;
                }
                const outcome = toolOutcome(step.outcome);
                if (outcome) existing.outcome = outcome;
                if (step.kind) existing.kind = existing.kind || step.kind;
                if (!existing.summary) existing.summary = toolSummary(step);
                continue;
            }
        }
        const activity = {
            key: itemId ? `item:${runId}:${itemId}` : `event:${step.eventId}`,
            itemId,
            kind: typeof step.kind === 'string' ? step.kind : null,
            label: toolLabel(step.kind),
            // `phase: null` is a fact: this frame carried no structured lifecycle word. The page says
            // nothing about the status rather than reading it out of the frame's sentence.
            phase: toolPhase(step.phase),
            outcome: toolOutcome(step.outcome),
            // A public summary, when the projection carried one beyond the lifecycle sentence. The
            // standard sentence only repeats the kind and the word the row already shows.
            summary: toolSummary(step),
            firstAt: step.at,
            lastAt: step.at,
            firstRevision: step.revision,
            lastRevision: step.revision,
            frames: 1,
        };
        if (mapKey) byItem.set(mapKey, activity);
        activities.push(activity);
    }
    return {activities, events};
}

/**
 * The conversation as turns, in stored message order.
 *
 * <p>A run with no message row yet (the instant between admission and the next snapshot) is appended as a
 * live turn, so its work and draft are still visible. Messages whose `runId` is absent are never grouped
 * with a neighbour: unknown provenance stays its own readable block. If a system row splits one run into
 * several contiguous blocks, only the run's last block carries its process and draft, so the same work is
 * never repeated and no row changes order.
 *
 * @param {{messages?: any[], runs?: any[], tail?: any, processes?: Record<string, any>}} input
 */
export function conversationTurns({messages = [], runs = [], tail = null, processes = {}}) {
    const runById = new Map((runs ?? []).map(run => [run.runId, run]));
    const turns = [];
    const newTurn = (runId, keySuffix) => ({
        // A run may legitimately have several contiguous blocks when a queued successor's user message sits
        // between its input and its saved reply. Each block needs its own stable key: `run:<id>` alone would
        // make React siblings collide. The first message row id (or `live`) is stable and unique per block.
        key: runId ? `run:${runId}:${keySuffix}` : null,
        runId,
        run: runId ? runById.get(runId) ?? null : null,
        messages: [],
        process: null,
        draft: [],
        live: false,
        primary: false,
        toolCount: 0,
    });
    for (const message of messages ?? []) {
        const runId = typeof message?.runId === 'string' && message.runId.length > 0 ? message.runId : null;
        let turn = turns[turns.length - 1];
        if (!turn || turn.runId !== runId) {
            turn = newTurn(runId, message?.messageId ?? String(turns.length));
            if (!runId) turn.key = `message:${message.messageId}`;
            turns.push(turn);
        }
        turn.messages.push(message);
    }

    const tailRunId = tail?.runId ?? null;
    const lastByRun = new Map();
    for (const turn of turns) {
        if (turn.runId) lastByRun.set(turn.runId, turn);
    }
    let live = tailRunId ? lastByRun.get(tailRunId) ?? null : null;
    if (tailRunId && !live) {
        live = newTurn(tailRunId, 'live');
        turns.push(live);
        lastByRun.set(tailRunId, live);
    }

    for (const [runId, turn] of lastByRun) {
        // The block that carries the run's live/saved content keeps one key across the transition from a
        // synthetic live turn (no stored message yet) to the first saved agent block. Without that, React
        // remounts the turn and a focused/selected note node disappears even though the text remains.
        turn.key = `run:${runId}:live`;
        // Only the block that owns this run's process/draft may render the process entry or decisions.
        turn.primary = true;
        if (runId === tailRunId) {
            turn.process = {runId, steps: tail.steps ?? [], segments: tail.segments ?? [],
                text: tail.text ?? '', terminal: tail.terminal ?? null, hasMore: false, complete: false};
            turn.draft = draftSegments(tail, turn.messages);
            turn.live = true;
        } else if (processes?.[runId]) {
            const loaded = processes[runId];
            turn.run = turn.run ?? loaded.run ?? null;
            turn.process = {runId, steps: loaded.steps ?? [], segments: loaded.segments ?? [],
                text: loaded.text ?? '', terminal: loaded.terminal ?? null,
                hasMore: Boolean(loaded.hasMore), complete: Boolean(loaded.complete)};
        }
        if (turn.process) {
            // The badge says "tool calls", so it counts only activities with a pairable native item id.
            // Anonymous old records stay readable in the process list without becoming a call.
            turn.toolCount = groupToolSteps(turn.process.steps, runId)
                .activities.filter(activity => activity.itemId).length;
        }
    }
    return turns;
}
