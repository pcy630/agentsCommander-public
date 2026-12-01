import {useLayoutEffect, useRef, useState, type ClipboardEvent, type DragEvent, type KeyboardEvent} from 'react';
import {AttachmentTray} from './AttachmentTray';
import {canSend, type AttachmentDraft, type AttachmentPolicy, type SendReason} from './attachment-draft.mjs';
import {Icon} from './Icon';
import {Menu} from './Menu';
import {approvalSelection, pendingApprovalRefusal} from './approval-selection.mjs';
import type {SubmitIntent} from './submit-intent.mjs';

const MODES: Record<string, string> = {
    'on-request': '需要时询问',
    'read-only': '只读',
    'full-access': '完全访问',
};

export type ComposerDraft = {text: string; start: number; end: number; direction: 'forward' | 'backward' | 'none'};

/**
 * One box, one key, one fact: sending writes a queued run and returns.
 *
 * <p>The mode select chooses the native approval pair the server freezes at submit time; it is not
 * re-read later, so changing it after sending does not change the run that is already queued. While a
 * run is active the same box offers stop instead of send, because a second submit would only queue
 * behind the first.
 *
 * <p>Files are added three ways — the "+" button, a drop on the box, an image pasted from the clipboard —
 * and every one of them goes through the page, which owns the draft list: this component draws the cards
 * and asks for a change, it never decides that a file is acceptable. A message may be text, files, or
 * both; an upload still running or one that failed holds the send button rather than sending a message
 * that silently carries fewer files than it shows.
 *
 * <p>An unconfirmed message is shown as its own line above the box. Retrying it sends the frozen request
 * again; nothing here re-reads the textarea, because the words and files that must be retried are the ones
 * that were sent, not the ones the user has typed since.
 */
export function Composer({disabled, approvalModes, active, pending, sendBlockedReason = null,
                              attachments, lockedAttachmentIds, attachmentsBusy, policy, contentUrl,
                              onAddFiles, onRemoveAttachment, onRetryAttachment, onSend, onStop, onRetry,
                              onDismiss, draft, onDraftChange}: {
    disabled: boolean;
    approvalModes: string[];
    active: boolean;
    pending: SubmitIntent | null;
    /** Non-null disables only the send action (not typing) and says why: discovery is still resolving. */
    sendBlockedReason?: string | null;
    /** This conversation's drafts; the page owns them so a conversation switch keeps them. */
    attachments: AttachmentDraft[];
    /** Ids the pending message already quotes: their cards are read-only until it is retried/abandoned. */
    lockedAttachmentIds: string[];
    /** A send is in flight: adding, removing and retrying wait for its answer. */
    attachmentsBusy: boolean;
    /** Null when the limits could not be read: adding is disabled, typing and sending are not. */
    policy: AttachmentPolicy | null;
    /** Resolves one stored attachment to its same-origin content URL. */
    contentUrl: (attachmentId: string) => string;
    onAddFiles: (files: File[]) => void;
    onRemoveAttachment: (key: string) => void;
    onRetryAttachment: (key: string) => void;
    onSend: (text: string, approvalMode: string | null) => Promise<boolean>;
    onStop: () => void;
    onRetry: () => void;
    onDismiss: () => void;
    draft: ComposerDraft;
    onDraftChange: (draft: ComposerDraft) => void;
}) {
    const {text} = draft;
    const [mode, setMode] = useState<string>('');
    const [busy, setBusy] = useState(false);
    const [dragging, setDragging] = useState(false);
    const fileInput = useRef<HTMLInputElement | null>(null);
    const editor = useRef<HTMLTextAreaElement>(null);
    // App keys this component by conversation. Restore once on entry without taking keyboard focus.
    useLayoutEffect(() => {
        editor.current?.setSelectionRange(draft.start, draft.end, draft.direction);
    }, []);
    const approval = approvalSelection(mode, approvalModes);
    const modes = approval.modes;
    // Derived from what was actually declared (already normalised), never from a padded fallback list.
    const fullAccessOnly = modes.length === 1 && modes[0] === 'full-access';
    /**
     * An unconfirmed message is re-sent with its *frozen* body, so the frozen approval mode — not this
     * page's picker, which is empty after a reload — is what has to still be declared. The refusal is the
     * same one App's retry entry uses, so the button and the action cannot disagree.
     */
    const pendingRefusal = pending
        ? pendingApprovalRefusal(pending.body.execution?.approvalMode, approvalModes) : null;
    /** The native default is only forced to an explicit value by a `full-access`-only deployment. */
    const pendingUnsupported = Boolean(pendingRefusal);
    const modeProblem = approval.problem ?? pendingRefusal;
    // One answer for both the button and the line under it, so they can never say different things.
    // "Uploading" and "failed" are states of the files the person is looking at, so they win; "empty" is
    // the weakest reason and leaves the discovery notice where it was.
    const allowance = canSend(text.trim(), attachments, policy);
    const attachable = Boolean(policy) && !disabled && !attachmentsBusy;
    const blockedReason = !allowance.ok && allowance.reason !== 'empty'
        ? hintFor(allowance.reason)
        : modeProblem ?? sendBlockedReason ?? (pending
            ? '这条消息还没确认送达：先重试它，或放弃后再发送新消息。'
            : allowance.ok ? null : hintFor('empty'));

    async function send() {
        const body = text.trim();
        // A pending intent owns this conversation's slot; sending a second message would replace the
        // frozen request the retry line offers. It has to be retried or abandoned first.
        if (!allowance.ok || busy || disabled || sendBlockedReason || modeProblem || pending) return;
        setBusy(true);
        try {
            await onSend(body, approval.mode);
        } finally {
            setBusy(false);
        }
    }

    function rememberDraft(node: HTMLTextAreaElement) {
        onDraftChange({text: node.value, start: node.selectionStart, end: node.selectionEnd,
            direction: node.selectionDirection});
    }

    function key(event: KeyboardEvent<HTMLTextAreaElement>) {
        if (event.key === 'Enter' && !event.shiftKey && !event.nativeEvent.isComposing) {
            event.preventDefault();
            void send();
        }
    }

    /** A drop is always swallowed — otherwise the browser would navigate away from the console. */
    function dragOver(event: DragEvent<HTMLDivElement>) {
        event.preventDefault();
        if (attachable) setDragging(true);
    }

    /** Leaving for a child inside the box is not leaving the box: the textarea would blink the highlight. */
    function dragLeave(event: DragEvent<HTMLDivElement>) {
        const next = event.relatedTarget;
        if (next instanceof Node && event.currentTarget.contains(next)) return;
        setDragging(false);
    }

    function drop(event: DragEvent<HTMLDivElement>) {
        event.preventDefault();
        setDragging(false);
        if (!attachable) return;
        const files = Array.from(event.dataTransfer.files ?? []);
        if (files.length > 0) onAddFiles(files);
    }

    /** Only images are taken from the clipboard; any other paste stays the browser's own text paste. */
    function paste(event: ClipboardEvent<HTMLDivElement>) {
        if (!attachable) return;
        const images = Array.from(event.clipboardData?.files ?? []).filter(file => file.type.startsWith('image/'));
        if (images.length === 0) return;
        event.preventDefault();
        onAddFiles(images);
    }

    return <div className="composer">
        {pending && <div className="composer-pending" role="status">
            <Icon name="warning" size={14}/>
            <span>这条消息还没确认送达，内容已保留：{preview(pending.body.text, pending.body.attachments?.length ?? 0)}</span>
            <button className="text-button" onClick={onRetry} disabled={disabled || busy || pendingUnsupported}>重试原消息</button>
            <button className="text-button" onClick={onDismiss} disabled={busy}>放弃</button>
        </div>}
        <div className={`composer-input${dragging ? ' drag-over' : ''}`}
             onDragOver={dragOver} onDragLeave={dragLeave} onDrop={drop} onPaste={paste}>
            <textarea ref={editor} value={text} rows={3} maxLength={65536} disabled={disabled} onKeyDown={key}
                      placeholder={attachable
                          ? '写下这一轮要 Agent 做的事，或拖入/粘贴文件。Enter 发送，Shift+Enter 换行。'
                          : '写下这一轮要 Agent 做的事。Enter 发送，Shift+Enter 换行。'}
                      onChange={event => rememberDraft(event.currentTarget)}
                      onSelect={event => rememberDraft(event.currentTarget)}
                      onKeyUp={event => rememberDraft(event.currentTarget)}
                      onPointerUp={event => rememberDraft(event.currentTarget)}/>
        </div>
        <AttachmentTray drafts={attachments} lockedIds={lockedAttachmentIds} busy={attachmentsBusy}
                        contentUrl={contentUrl} onRemove={onRemoveAttachment} onRetry={onRetryAttachment}/>
        {/*
         * 为什么发不出去（包括执行器失效、审批模式不受支持）必须自己占一行。
         * `.composer-hint` 在 <=1080px 被隐藏，把原因只放在那里等于手机上看不到；这里不参与任何宽度折叠。
         */}
        {blockedReason && <p className="composer-blocked" role="status">
            <Icon name="warning" size={13}/><span>{blockedReason}</span>
        </p>}
        <div className="composer-bar">
            <input ref={fileInput} type="file" multiple hidden
                   accept={policy ? [...policy.imageMimeTypes, ...policy.fileExtensions].join(',') : undefined}
                   onChange={event => {
                       const files = Array.from(event.target.files ?? []);
                       // Clearing lets the same file be chosen again after a failed upload.
                       event.target.value = '';
                       // The button is disabled while a send is in flight; a dialog opened before it
                       // must not slip a file past the frozen body either.
                       if (attachable && files.length > 0) onAddFiles(files);
                   }}/>
            <button type="button" className="composer-attach" aria-label="添加附件"
                    title={attachable ? '添加附件' : '附件功能暂时不可用'}
                    disabled={!attachable} onClick={() => fileInput.current?.click()}>
                <Icon name="plus" size={15}/>
            </button>
            <span className="composer-mode">
                {/* 输入区在页面底部：默认向上展开，由 placeMenu 在空间不够时翻转。 */}
                <Menu label="审批" value={approval.mode ?? ''} ariaLabel="这一轮的审批模式" placeholder="CLI 默认"
                      placement="top-start" disabled={disabled || (fullAccessOnly && !approval.problem)}
                      items={[...(approval.problem ? [{id: mode, label: `${MODES[mode] ?? mode}（当前部署不支持）`, disabled: true}] : []),
                          ...(fullAccessOnly ? [] : [{id: '', label: 'CLI 默认'}]),
                          ...modes.map(item => ({id: item, label: MODES[item] ?? item}))]}
                      footer={fullAccessOnly ? '当前 Docker 部署仅支持完全访问；原生只读和工作区沙箱模式不可用。'
                          : modes.length === 0
                              ? '这个 Provider 没有声明任何审批模式；发送时不带模式，使用 CLI 自己的策略。'
                              : undefined}
                      onChange={setMode}/>
                {fullAccessOnly && <span className="composer-mode-note">Docker：仅完全访问</span>}
            </span>
            <span className="composer-hint">发送只落一条排队记录；进程由队列启动。</span>
            {active
                ? <button className="secondary-button" onClick={onStop} disabled={disabled}>
                    <Icon name="stop" size={14}/>停止
                </button>
                : <button className="primary-button" onClick={() => void send()}
                          disabled={disabled || busy || !allowance.ok || Boolean(sendBlockedReason)
                              || Boolean(pending) || Boolean(modeProblem)}
                          title={blockedReason ?? undefined}>
                    <Icon name="send" size={14}/>发送
                </button>}
        </div>
    </div>;
}

/** The one sentence that explains a held send button; the attachment reason outranks the generic hint. */
function hintFor(reason: SendReason): string {
    if (reason === 'uploading') return '附件还在上传，完成后才能发送。';
    if (reason === 'failed') return '有附件上传失败：重试或移除后再发送。';
    if (reason === 'message-total') return '附件合计超过本条消息的总大小限制，请移除部分附件。';
    if (reason === 'image-total') return '图片合计超过原生图片大小限制，请移除部分图片。';
    if (reason === 'count') return '附件数量超过本条消息的限制，请移除部分附件。';
    if (reason === 'policy') return '尚未读取附件限制，确认限制后才能发送附件。';
    return '写点内容，或添加一个已经上传完成的附件。';
}

/** One line of the frozen message, so the retry affordance says what it would resend. */
function preview(text: string, attached: number): string {
    const files = attached > 0 ? `${attached} 个附件` : '';
    const flat = text.replace(/\s+/g, ' ').trim();
    if (!flat) return files || '（空消息）';
    const line = flat.length <= 42 ? `“${flat}”` : `“${flat.slice(0, 42)}…”`;
    return files ? `${line} · ${files}` : line;
}
