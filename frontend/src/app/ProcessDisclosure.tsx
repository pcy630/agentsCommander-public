import type {Step} from './projection.mjs';
import {groupToolSteps, toolStatusLabel} from './session-turns.mjs';
import type {DisplaySegment} from './session-turns.mjs';
import {Markdown} from './Markdown';

/**
 * The work behind an answer, folded by default.
 *
 * <p>Tool frames are grouped by the native item id inside one run, so a started/completed pair is one
 * activity rather than two lines. The summary carries the count and nothing that claims success: an
 * outcome the native side named is shown (失败/被拒绝); a `completed` without one is只有「已结束」;
 * a call that only ever started says the end was not received once the run is over.
 *
 * <p>Commentary is only placed here when this turn has an explicit final answer; while a run is still
 * producing text it stays in the main timeline, because an explanation is content a person may be reading.
 * The disclosure is uncontrolled: new tokens and snapshot refreshes cannot reset a reader's open/closed
 * choice.
 */
export function ProcessDisclosure({steps, notes = [], running, ended = false, partial = false, runId = '',
                                      open, onToggle}: {
    steps: Step[];
    notes?: DisplaySegment[];
    running: boolean;
    ended?: boolean;
    /** The history read has a next page; the count is what is loaded, not the whole run. */
    partial?: boolean;
    runId?: string;
    /** Controlled by the page so a conversation/run keeps its choice across unmounts. */
    open?: boolean;
    onToggle?: (open: boolean) => void;
}) {
    const {activities, events} = groupToolSteps(steps, runId);
    if (activities.length === 0 && events.length === 0 && notes.length === 0) return null;
    const failed = activities.filter(activity => activity.outcome === 'failed' || activity.phase === 'failed').length;
    const declined = activities.filter(activity => activity.outcome === 'declined').length;
    // An activity without a native itemId cannot be called a tool call: it has no identity to pair start
    // and end with. It is still shown as the record it is, and never counted as one call.
    const calls = activities.filter(activity => activity.itemId).length;
    const records = activities.length - calls + events.length;
    const count = calls > 0
        ? `${partial ? '已加载 ' : ''}${calls} 次工具调用`
            + (failed > 0 ? ` · 含 ${failed} 次失败` : '')
            + (declined > 0 ? ` · 含 ${declined} 次被拒绝` : '')
        : records > 0 ? `${records} 条活动记录` : '';
    // One chronological list. A tool's start/end is one activity placed where its first frame arrived, so
    // the disclosure never puts a later tool above an earlier turn boundary just because it is a card.
    const entries = [
        ...activities.map(activity => ({kind: 'activity' as const, revision: activity.firstRevision, activity})),
        ...events.map(step => ({kind: 'event' as const, revision: step.revision, step})),
    ].sort((left, right) => left.revision - right.revision);
    return <details className="process" open={open} onToggle={event => onToggle?.(event.currentTarget.open)}>
        <summary>
            <span className={`process-dot${running ? ' live' : ''}`} aria-hidden="true"/>
            工作过程{count ? ` · ${count}` : ''}{running ? ' · 进行中' : ''}
        </summary>
        {notes.length > 0 && <div className="process-notes">
            {notes.map(note => <Markdown key={note.key} className="process-note bubble-body" text={note.text}/>)}
        </div>}
        {entries.length > 0 && <ol className="process-entries process-activities process-events">
            {entries.map(entry => entry.kind === 'activity'
                ? <li key={entry.activity.key} data-kind="activity" data-type="run.tool"
                      data-item-id={entry.activity.itemId ?? undefined}
                      data-phase={entry.activity.phase ?? undefined}
                      data-outcome={entry.activity.outcome ?? undefined}>
                    <span className="process-time">{clock(entry.activity.firstAt)}</span>
                    <span className="process-label">{entry.activity.label}</span>
                    <span className={`process-status status-${entry.activity.outcome ?? entry.activity.phase ?? 'unreported'}`}>
                        {toolStatusLabel(entry.activity.phase, entry.activity.outcome, ended)}
                    </span>
                    {entry.activity.summary && <span className="process-detail">{entry.activity.summary}</span>}
                </li>
                : <li key={entry.step.eventId} data-kind="event" data-type={entry.step.type}>
                    <span className="process-time">{clock(entry.step.at)}</span>
                    <span className="process-label">{entry.step.label}</span>
                    {entry.step.detail && <span className="process-detail">{entry.step.detail}</span>}
                </li>)}
        </ol>}
    </details>;
}

function clock(iso: string): string {
    const at = new Date(iso);
    return Number.isNaN(at.getTime()) ? '' : at.toLocaleTimeString('zh-CN', {hour12: false});
}
