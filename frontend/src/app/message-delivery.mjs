/**
 * The one submit lifecycle the page runs: freeze, persist, send, commit the receipt.
 *
 * <p>Extracted from `App.tsx` so the ordering that decides "was this message already accepted" is
 * executed by Node tests instead of being re-described in them. The page supplies storage, the POST and
 * its own state setters; this module owns the order and the ownership checks (design §6.3).
 */

import {PENDING, clearPending, clearPendingIfOwner, loadPending, markAccepted, savePending} from './submit-intent.mjs';

/** A 2xx body that is not an admitted run: the request may have committed, but this is not proof. */
export class ReceiptError extends Error {
    constructor(message) {
        super(message);
        this.name = 'ReceiptError';
        this.code = 'INVALID_RESPONSE';
    }
}

/** The durable slot could not be written, so this attempt never became a request. */
export class StorageError extends Error {
    constructor(message = '这条消息没能保存在浏览器里，因此没有发送。请检查存储空间或浏览器设置后重试。') {
        super(message);
        this.name = 'StorageError';
        this.code = 'INTENT_STORAGE_FAILED';
    }
}

/**
 * The run was admitted, but the local retry slot could not be cleared.
 *
 * <p>Acceptance stays the fact: the page must not send again just because cleanup failed. If a later
 * reload still offers the retry, it replays the same key, which the server already holds.
 */
export class CleanupError extends Error {
    constructor() {
        super('这条消息已被服务端受理，但本地待确认记录没能清除。若刷新后仍提示重试，会用同一请求安全重放。');
        this.name = 'CleanupError';
        this.code = 'INTENT_CLEANUP_FAILED';
    }
}

/**
 * The visible page's ownership and the settled facts of the intents it has seen.
 *
 * <p>Ordinary failure and the send spinner belong to the page generation that started the attempt: a
 * request from a previous generation must not disable or re-enable the page the user is on now. Admission
 * is different — it is a fact about the intent's key. Leaving and returning restores the same key, so a
 * receipt is merged by conversation+key and can settle the retry line even though the generation moved.
 */
export function createDeliveryGuard() {
    let conversationId = '';
    let generation = 0;
    let key = '';
    /** One settled receipt per intent; a retry of the same key shares this fact. */
    const admitted = new Map();
    const identity = intent => `${intent.conversationId}\u0000${intent.key}`;
    return {
        enter(id) {
            conversationId = id ?? '';
            generation += 1;
            key = '';
            return generation;
        },
        claim(intent) {
            key = intent?.key ?? '';
        },
        generation() {
            return generation;
        },
        conversationId() {
            return conversationId;
        },
        /** This attempt may write the page it started on: same generation, conversation and key. */
        owns(intent, startedAt) {
            return startedAt === generation && intent.conversationId === conversationId && intent.key === key;
        },
        /** The page currently shows this conversation's intent, whatever generation restored it. */
        settles(intent) {
            return conversationId === intent.conversationId && intent.key === key;
        },
        /** Acceptance is monotonic per intent: an admitted key is never downgraded by a later failure. */
        admit(intent, receipt) {
            admitted.set(identity(intent), receipt);
        },
        isAdmitted(intent) {
            return admitted.has(identity(intent));
        },
        admittedReceipt(intent) {
            return admitted.get(identity(intent));
        },
    };
}

/** The page's session storage, or null when the browser refuses to expose it at all. */
export function browserStorage() {
    try {
        return typeof sessionStorage === 'undefined' ? null : sessionStorage;
    } catch {
        return null;
    }
}

/**
 * Switches the page to one conversation: only that conversation's own pending intent is visible, and
 * every attempt started on the previous page has lost its claim. A slot that this page already knows was
 * admitted is shown as accepted, never as an offer to send the message again.
 */
export function enterConversation({guard, storage, conversationId, visible}) {
    guard.enter(conversationId);
    let restored = conversationId ? loadPendingSafely(storage, conversationId) : null;
    if (restored && guard.isAdmitted(restored)) {
        try {
            clearPendingIfOwner(storage, restored);
        } catch {
            // The admitted line is still shown; a later replay of the same key is safe.
        }
        restored = markAccepted(restored, guard.admittedReceipt(restored));
    }
    guard.claim(restored);
    visible.busy?.(false);
    visible.pending(restored);
    return restored;
}

/** A readable slot is not a reason to lose the page; an unreadable one is treated as no intent. */
function loadPendingSafely(storage, conversationId) {
    try {
        return loadPending(storage, conversationId);
    } catch {
        return null;
    }
}

/**
 * Gives up one pending intent: clear its slot, then release the page's visible ownership and spinner.
 *
 * <p>When the slot cannot be cleared nothing is hidden and nothing is released from the wrong state: the
 * returned error leaves the retry line in place. An abandoned send that is still in flight later finds
 * that it no longer owns the page, so it can neither re-lock the composer nor write a retry back.
 */
export function abandonIntent({guard, storage, intent, visible}) {
    if (!intent) return null;
    if (!writable(storage)) {
        return new StorageError('浏览器没有提供可用的会话存储，这条待确认消息仍然保留。');
    }
    try {
        clearPending(storage, intent.conversationId);
    } catch {
        return new StorageError('这条待确认消息没能从浏览器存储里删除，仍然保留，可以继续重试。');
    }
    guard.claim(null);
    visible.pending(null);
    visible.busy?.(false);
    return null;
}

/** The durable slot needs a real storage; a missing one is a refusal, not "no storage needed". */
function writable(storage) {
    return Boolean(storage) && typeof storage.getItem === 'function'
        && typeof storage.setItem === 'function' && typeof storage.removeItem === 'function';
}

/**
 * Validates the only answer that may clear a pending intent: one complete admitted run of this
 * conversation. Anything else — `{}` from a truncated body, another conversation's row, a half receipt —
 * leaves the frozen request in place for an explicit retry.
 */
export function requireAdmitted(receipt, conversationId) {
    if (!receipt || typeof receipt !== 'object' || Array.isArray(receipt)) {
        throw new ReceiptError('服务端没有返回明确的受理结果，这条消息仍待确认。');
    }
    const {runId, admissionSeq, replay} = receipt;
    if (receipt.conversationId !== conversationId || typeof runId !== 'string' || !runId
        || !Number.isInteger(admissionSeq) || admissionSeq < 1 || typeof replay !== 'boolean') {
        throw new ReceiptError('服务端返回的受理结果不完整，这条消息仍待确认。');
    }
    return receipt;
}

/**
 * Runs one attempt for a frozen intent.
 *
 * <p>The frozen request is written before the POST, and that write must succeed for the request to
 * start. A failed or unreadable answer never rewrites the slot: it already holds exactly this intent, and
 * rewriting it would resurrect a retry the user dismissed or replace a newer message.
 *
 * <p>Two attempts can be in flight for the same key (the first send and a retry after returning to the
 * conversation). Their outcomes are merged by intent: one admitted receipt settles the key, so a later
 * failure cannot turn a confirmed message back into a retry, and a known receipt is presented before any
 * storage or POST decision.
 *
 * @returns {Promise<boolean>} true when the intent was admitted by the server.
 */
export async function deliverIntent({intent, storage, submit, guard, visible}) {
    const startedAt = guard.generation();
    guard.claim(intent);
    const owns = () => guard.owns(intent, startedAt);
    const settles = () => guard.settles(intent);

    if (owns()) {
        visible.busy(true);
        visible.error(null);
    }
    try {
        // A settled fact outranks this attempt: no storage error or POST may downgrade it.
        if (guard.isAdmitted(intent)) return settleKnown(intent, guard, storage, settles, visible);
        if (!writable(storage)) {
            if (owns()) {
                visible.pending(intent);
                visible.error(new StorageError());
            }
            return false;
        }
        try {
            savePending(storage, intent);
        } catch {
            if (owns()) {
                visible.pending(intent);
                visible.error(new StorageError());
            }
            return false;
        }

        let receipt;
        try {
            receipt = await submit(intent);
        } catch (cause) {
            // The server may or may not have committed it. The slot already holds this intent; never
            // resend blindly and never rewrite the slot from a late answer.
            if (guard.isAdmitted(intent)) return settleKnown(intent, guard, storage, settles, visible);
            // This admission validation runs before any run/message write. Its explicit 400 proves
            // non-admission, so the person may remove files and create a new request with a new key.
            if (cause?.status === 400 && cause?.code === 'ATTACHMENT_LIMIT_EXCEEDED' && owns()) {
                try {
                    clearPendingIfOwner(storage, intent);
                    visible.pending(null);
                } catch {
                    visible.pending(intent);
                }
                visible.error(cause);
                return false;
            }
            if (owns()) {
                visible.pending(intent);
                visible.error(cause);
            }
            return false;
        }

        let admitted;
        try {
            admitted = requireAdmitted(receipt, intent.conversationId);
        } catch (cause) {
            if (guard.isAdmitted(intent)) return settleKnown(intent, guard, storage, settles, visible);
            if (owns()) {
                visible.pending(intent);
                visible.error(cause);
            }
            return false;
        }

        // A valid receipt settles this key even when another attempt already admitted it: the page may
        // still show a stale retry from the other completion order.
        const wasAdmitted = guard.isAdmitted(intent);
        guard.admit(intent, admitted);
        let cleaned = true;
        try {
            clearPendingIfOwner(storage, intent);
        } catch {
            cleaned = false;
        }
        if (settles()) {
            visible.error(cleaned ? null : new CleanupError());
            visible.pending(markAccepted(intent, admitted));
            if (!wasAdmitted) visible.accepted(intent, admitted);
        }
        return true;
    } finally {
        if (owns()) visible.busy(false);
    }
}

/**
 * Another attempt already admitted this intent: a failure here is not a downgrade. The known receipt
 * replaces any retry line still on screen, and the stale slot is removed best effort.
 */
function settleKnown(intent, guard, storage, settles, visible) {
    let cleaned = true;
    try {
        clearPendingIfOwner(storage, intent);
    } catch {
        cleaned = false;
    }
    if (settles()) {
        visible.error(cleaned ? null : new CleanupError());
        visible.pending(markAccepted(intent, guard.admittedReceipt(intent)));
    }
    return true;
}

export {PENDING};
