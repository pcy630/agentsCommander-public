import {useEffect, useRef, useState, type KeyboardEvent} from 'react';
import {handleModalKey} from './modal-focus.mjs';

/**
 * The one confirmation for an action that cannot be undone.
 *
 * <p>A destructive request is confirmed against the object the user is looking at: when `requireText` is
 * given, the confirm button stays disabled until that exact text is typed. That is the whole safety
 * mechanism — there is no undo, so the second step has to be deliberate rather than a reflex on the
 * primary button.
 *
 * <p>It is a real modal, not only `aria-modal`: Escape closes this layer and is consumed here so it can
 * never also close the mobile drawer underneath, Tab stays inside the dialog, and closing returns focus to
 * whatever opened it (the page does that part, because it knows the trigger). While a request is running
 * Escape does nothing — the answer is not known yet, and closing would look like the action was undone.
 */
export function ConfirmDialog({title, body, confirmLabel, requireText, busy = false, onConfirm, onCancel}: {
    title: string;
    /** What will happen, and what will not; plain sentences, shown before the button. */
    body: string[];
    confirmLabel: string;
    /** When set, the user must type exactly this before the action is enabled. */
    requireText?: string | null;
    busy?: boolean;
    onConfirm: () => void;
    onCancel: () => void;
}) {
    const [typed, setTyped] = useState('');
    const armed = !requireText || typed.trim() === requireText;
    const dialog = useRef<HTMLElement | null>(null);
    /** The newest render's values, read from a document listener that outlives it. */
    const newest = useRef({busy, onCancel});
    newest.current = {busy, onCancel};

    // Escape may arrive while focus sits on body (a click on the backdrop area): the dialog's own handler
    // would never see it, so this listens in the capture phase and stops the event here.
    useEffect(() => {
        const keys = (event: globalThis.KeyboardEvent) => {
            if (event.key !== 'Escape' || event.defaultPrevented) return;
            event.preventDefault();
            event.stopPropagation();
            if (!newest.current.busy) newest.current.onCancel();
        };
        document.addEventListener('keydown', keys, true);
        return () => document.removeEventListener('keydown', keys, true);
    }, []);

    /** Tab is confined to this layer; the last control wraps to the first and back. */
    function keydown(event: KeyboardEvent<HTMLElement>) {
        if (event.key !== 'Tab') return;
        if (handleModalKey(event, {root: dialog.current, onClose: () => {}})) {
            // The event was consumed by the wrap; nothing else may act on it.
            event.stopPropagation();
        }
    }

    return <div className="dialog-overlay" role="dialog" aria-modal="true" aria-label={title}
                onKeyDown={keydown}>
        <section className="dialog" ref={dialog}>
            <h2>{title}</h2>
            {body.map(line => <p key={line} className="dialog-body">{line}</p>)}
            {requireText && <label className="dialog-confirm-text">
                输入 <code>{requireText}</code> 确认
                <input value={typed} onChange={event => setTyped(event.target.value)} autoFocus
                       spellCheck={false} aria-label={`输入 ${requireText} 确认`}/>
            </label>}
            <div className="dialog-actions">
                {/* 可恢复的操作不是陷阱：默认焦点落在“取消”，Enter 不会直接把它移走。 */}
                <button className="secondary-button" onClick={onCancel} disabled={busy}
                        autoFocus={!requireText}>取消</button>
                <button className="danger-button" onClick={onConfirm} disabled={busy || !armed}>{confirmLabel}</button>
            </div>
        </section>
    </div>;
}
