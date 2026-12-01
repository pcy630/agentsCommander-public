import {formatBytes, type AttachmentDraft} from './attachment-draft.mjs';
import {Icon} from './Icon';

/**
 * The files chosen for the message in the box.
 *
 * <p>One card per file, in the order they will be bound: a thumbnail once the image is stored, the name
 * and size, and exactly one state — waiting, uploading with a bar, ready, or failed with the server's
 * reason. A failed card offers retry (the same bytes under a new upload key, in the same position) and a
 * remove control; a ready card offers remove, which also deletes the stored draft.
 *
 * <p>A card whose id is already frozen into a pending message is locked: the request that will be replayed
 * still names that id, so removing or retrying it would break the retry. Abandoning that message releases
 * the card. While a send is in flight every control waits for the answer, because the frozen body and the
 * tray must not disagree.
 *
 * <p>Every control is a real button, so the tray is usable with the keyboard and on a phone: nothing here
 * depends on hover. One polite status line carries the transitions (a card's visible text updates every
 * progress tick, which is too noisy to announce).
 */
export function AttachmentTray({drafts, lockedIds, busy, onRemove, onRetry, contentUrl}: {
    drafts: AttachmentDraft[];
    /** Attachment ids quoted by a pending message: those cards are read-only for now. */
    lockedIds: string[];
    /** A send is in flight: remove and retry are disabled until it settles. */
    busy: boolean;
    onRemove: (key: string) => void;
    onRetry: (key: string) => void;
    /** Resolves one stored attachment to its same-origin content URL; never a storage path. */
    contentUrl: (attachmentId: string) => string;
}) {
    if (drafts.length === 0) return null;
    return <>
        {/* One region, statuses only: progress percentages would otherwise be announced on every tick. */}
        <p className="attachment-status" role="status" aria-live="polite">{announcement(drafts)}</p>
        <ul className="attachment-tray" aria-label="这条消息的附件">
            {drafts.map(draft => {
                const locked = draft.attachmentId !== null && lockedIds.includes(draft.attachmentId);
                return <li key={draft.key} className={`attachment-card ${draft.status}${locked ? ' locked' : ''}`}>
                    {draft.kind === 'image' && draft.status === 'ready' && draft.attachmentId
                        // The visible name beside it is the accessible name; an alt would say it twice.
                        ? <img className="attachment-thumb" src={contentUrl(draft.attachmentId)} alt=""/>
                        : <span className="attachment-thumb placeholder" aria-hidden="true">
                            <Icon name="file" size={16}/>
                          </span>}
                    <span className="attachment-body">
                        {/* 两行是名字的上限：再长的路径不能把移除按钮挤出卡片。 */}
                        <span className="attachment-name" title={draft.name}>{draft.name}</span>
                        <span className="attachment-meta">{formatBytes(draft.size)} · {statusText(draft)}</span>
                        {locked && <span className="attachment-locked">已包含在待发送消息中</span>}
                        {draft.status === 'uploading' && <span className="attachment-progress" role="progressbar"
                            aria-label={`${draft.name} 上传进度`} aria-valuemin={0} aria-valuemax={100}
                            aria-valuenow={Math.round(draft.progress * 100)}>
                            <span style={{width: `${Math.round(draft.progress * 100)}%`}}/>
                        </span>}
                    </span>
                    {!locked && draft.status === 'failed' && <button type="button"
                        className="text-button attachment-retry" disabled={busy}
                        onClick={() => onRetry(draft.key)}>重试</button>}
                    {!locked && <button type="button" className="attachment-remove"
                        aria-label={`移除 ${draft.name}`} title="移除" disabled={busy}
                        onClick={() => onRemove(draft.key)}>
                        <Icon name="close" size={14}/>
                    </button>}
                </li>;
            })}
        </ul>
    </>;
}

/** The one line under the size: what this card is doing right now. */
function statusText(draft: AttachmentDraft): string {
    if (draft.status === 'ready') return '已就绪';
    if (draft.status === 'failed') return draft.error || '上传失败';
    return draft.progress > 0 ? `上传中 ${Math.round(draft.progress * 100)}%` : '等待上传';
}

/**
 * What a screen reader hears as cards change state.
 *
 * <p>Counts only, and no percentages: the visible line already shows progress, and announcing every tick
 * would make the tray unusable with a screen reader.
 */
function announcement(drafts: AttachmentDraft[]): string {
    const counts = {uploading: 0, ready: 0, failed: 0};
    for (const draft of drafts) counts[draft.status] += 1;
    const parts: string[] = [];
    if (counts.uploading > 0) parts.push(`${counts.uploading} 个上传中`);
    if (counts.ready > 0) parts.push(`${counts.ready} 个已就绪`);
    if (counts.failed > 0) parts.push(`${counts.failed} 个上传失败`);
    return `共 ${drafts.length} 个附件：${parts.join('，')}。`;
}
