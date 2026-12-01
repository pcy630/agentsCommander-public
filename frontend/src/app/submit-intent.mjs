/**
 * One message intent, kept until the server says it became a run.
 *
 * <p>A submit is a request whose answer can be lost: the server may have committed the run and the
 * response may never arrive. The page therefore freezes the request *before* the first attempt and keeps
 * it in sessionStorage. A retry then sends exactly the same key and body — which the server already treats
 * as a replay — instead of inventing a second message the user never wrote.
 *
 * <p>The key is the identity of one intent. Editing the text, changing the execution choices, changing the
 * attachments, or writing a new message produces a new intent with a new key; an old key is never reused
 * for different content, because the server refuses that as a conflict (design §6.3).
 */

/** The storage prefix: one pending intent per conversation, replaced only by a newer intent. */
const PREFIX = 'am.submit-intent.';

/** The two statuses an intent can have locally. Only PENDING is ever sent again. */
export const PENDING = 'PENDING';
export const ACCEPTED = 'ACCEPTED';

/**
 * Freezes one request. The body is copied, so a later keystroke or mode change cannot rewrite what a retry
 * would send.
 *
 * <p>`attachments` appears only when the caller chose files: an intent written before attachments existed
 * is still replayed byte-for-byte, and a message with none keeps the exact body it always had. The ids
 * are the server's; the names and sizes are kept because a message that has not been confirmed yet must
 * still be able to say what it carries after a reload.
 */
export function createIntent(conversationId, body, key) {
    if (!conversationId) throw new Error('conversationId is required');
    if (!key) throw new Error('key is required');
    const text = typeof body?.text === 'string' ? body.text : '';
    const execution = body?.execution && typeof body.execution === 'object' ? body.execution : {};
    const frozen = {text, execution: Object.freeze({...execution})};
    if (Array.isArray(body?.attachments)) {
        frozen.attachments = Object.freeze(body.attachments.map(attachment => Object.freeze({
            attachmentId: attachment?.attachmentId ?? '',
            fileName: attachment?.fileName ?? '',
            sizeBytes: Number(attachment?.sizeBytes ?? 0),
            mime: attachment?.mime ?? '',
            kind: attachment?.kind ?? 'file',
        })));
    }
    return {
        conversationId,
        key,
        status: PENDING,
        // Frozen for real: a retry must send what the user wrote, and an accidental mutation would turn
        // the same key into a different request the server has to refuse.
        body: Object.freeze(frozen),
    };
}

/** Stores the intent as this conversation's pending one. The key is the conversation, not the message. */
export function savePending(storage, intent) {
    if (!storage || !intent || intent.status !== PENDING) return;
    storage.setItem(PREFIX + intent.conversationId, JSON.stringify(intent));
}

/** The pending intent of one conversation, or null when there is none to retry. */
export function loadPending(storage, conversationId) {
    if (!storage || !conversationId) return null;
    const raw = storage.getItem(PREFIX + conversationId);
    if (!raw) return null;
    let parsed;
    try {
        parsed = JSON.parse(raw);
    } catch {
        // A truncated entry is not an intent; forgetting it is safer than sending half a request.
        storage.removeItem(PREFIX + conversationId);
        return null;
    }
    if (!parsed || parsed.status !== PENDING || parsed.conversationId !== conversationId || !parsed.key
        || typeof parsed.body?.text !== 'string') {
        storage.removeItem(PREFIX + conversationId);
        return null;
    }
    // An entry written before attachments existed has no field at all and stays valid; anything that is
    // present but not a list — or names a file without an id — cannot be replayed faithfully.
    const attachments = parsed.body.attachments;
    if (attachments !== undefined && (!Array.isArray(attachments) || attachments.some(
        attachment => !attachment || typeof attachment.attachmentId !== 'string' || !attachment.attachmentId))) {
        storage.removeItem(PREFIX + conversationId);
        return null;
    }
    return parsed;
}

/** Forgets the conversation's pending intent: it was accepted, or the user abandoned it. */
export function clearPending(storage, conversationId) {
    if (!storage || !conversationId) return;
    storage.removeItem(PREFIX + conversationId);
}

/**
 * Forgets the slot only while it still holds this intent's key.
 *
 * <p>An accepted intent clears what it wrote, never a newer message that replaced it while the answer
 * was in flight. An empty slot is left empty: nothing proves this attempt still owns it.
 */
export function clearPendingIfOwner(storage, intent) {
    if (!storage || !intent) return false;
    const current = loadPending(storage, intent.conversationId);
    if (!current || current.key !== intent.key) return false;
    storage.removeItem(PREFIX + intent.conversationId);
    return true;
}

/**
 * The intent after the server answered.
 *
 * <p>Acceptance is final for this intent: it is no longer retryable, even if the refresh that follows
 * fails. That failure is a read problem, not a reason to submit the same message a second time.
 */
export function markAccepted(intent, receipt) {
    return {...intent, status: ACCEPTED, receipt: receipt ?? null};
}
