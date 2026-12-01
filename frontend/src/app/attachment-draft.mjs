/**
 * The files a message is about to carry: what may be added, and when the message may be sent.
 *
 * <p>The page keeps one draft list per conversation, but none of the rules about that list live in a
 * component: validation, the per-message cap, the upload lifecycle and the one send decision are all
 * functions here, so `node --test` drives them without a browser. No DOM, no fetch, no `crypto` — a draft
 * key is always supplied by the caller, because a pure function must not invent an identity that the
 * upload and the retry depend on.
 *
 * <p>Every function that edits a list returns a new array. A React state update that compared two
 * references would otherwise miss a change, and a status written in place could make an old render look
 * current.
 *
 * <p>What survives a reload is a different thing from what is on screen. The page cannot keep a `File`
 * or a `blob:` preview URL, but the server already holds the bytes behind every ready card: that list
 * is kept in session storage as plain metadata, by the functions at the end of this module, so the one
 * rule about what may be remembered is driven by `node --test` rather than by a component.
 */

/** Extensions that make a file an image even when the browser reports no media type at all. */
const IMAGE_EXTENSIONS = ['.png', '.jpg', '.jpeg', '.webp'];

/** Extensions the console labels as archives; the policy still decides whether they may be added. */
const ARCHIVE_EXTENSIONS = ['.zip', '.tar', '.gz', '.tgz', '.7z', '.rar'];

function lower(value) {
    return typeof value === 'string' ? value.toLowerCase() : '';
}

function listOf(value) {
    return Array.isArray(value) ? value : [];
}

/**
 * The lowercased extension of a display name, including the dot, or `''` when it has none.
 *
 * <p>The first character is excluded on purpose: a dotfile such as `.bashrc` is a name, not an extension,
 * and treating it as one would let an unsupported file pass the allowlist check by pretending its whole
 * name was its type.
 */
export function extensionOf(name) {
    const flat = typeof name === 'string' ? name : '';
    const cut = flat.lastIndexOf('.');
    return cut <= 0 ? '' : flat.slice(cut).toLowerCase();
}

/** Whether the file is one of the policy's images: by media type, or by the extension the server accepts. */
export function isImageFile(file, policy) {
    const type = lower(file?.type);
    const images = listOf(policy?.imageMimeTypes).map(lower);
    return (type !== '' && images.includes(type)) || IMAGE_EXTENSIONS.includes(extensionOf(file?.name));
}

/** The kind the server will store: images get a native preview, archives get their own icon. */
export function fileKind(file, policy) {
    if (isImageFile(file, policy)) return 'image';
    return ARCHIVE_EXTENSIONS.includes(extensionOf(file?.name)) ? 'archive' : 'file';
}

/**
 * One file against the server's policy.
 *
 * <p>Emptiness is decided first because a zero-byte upload is never useful, and the type before the size
 * because a file the server does not accept at all should not be reported as merely too large. Images use
 * their own (smaller) byte limit: they travel to the model natively, other files do not.
 */
export function validateFile(file, policy) {
    if (!policy) return {ok: false, reason: 'type'};
    const size = Number(file?.size ?? 0);
    if (!(size > 0)) return {ok: false, reason: 'empty'};
    if (isImageFile(file, policy)) {
        const limit = Number(policy.maxImageBytes ?? policy.maxFileBytes ?? 0);
        return size > limit ? {ok: false, reason: 'size'} : {ok: true};
    }
    const extension = extensionOf(file?.name);
    if (!extension || !listOf(policy.fileExtensions).map(lower).includes(extension)) {
        return {ok: false, reason: 'type'};
    }
    return size > Number(policy.maxFileBytes ?? 0) ? {ok: false, reason: 'size'} : {ok: true};
}

/**
 * Adds the picked files to one conversation's drafts.
 *
 * <p>`picks` carries the key each draft will be known by; the caller makes it (`crypto.randomUUID()`), so
 * a retry can tell "this upload" from "the retry of this upload". Files beyond `policy.maxFilesPerMessage`
 * are rejected as `count` instead of being silently dropped: the person chose them and must be told why
 * they are not here.
 *
 * @returns {{drafts: object[], rejected: {name: string, reason: string}[]}}
 */
export function addFiles(drafts, picks, policy) {
    const list = listOf(drafts).slice();
    const rejected = [];
    const limit = Number(policy?.maxFilesPerMessage ?? 0);
    for (const pick of listOf(picks)) {
        const key = pick?.key;
        if (typeof key !== 'string' || key === '') throw new Error('each pick needs its own key');
        const file = pick?.file ?? null;
        const name = typeof file?.name === 'string' ? file.name : '未命名文件';
        if (list.length >= limit) {
            rejected.push({name, reason: 'count'});
            continue;
        }
        const verdict = validateFile(file, policy);
        if (!verdict.ok) {
            rejected.push({name, reason: verdict.reason});
            continue;
        }
        const budget = attachmentBudget([...list, {size: Number(file.size), kind: fileKind(file, policy)}], policy);
        if (!budget.ok) {
            rejected.push({name, reason: budget.reason});
            continue;
        }
        list.push({
            key,
            name,
            size: Number(file.size),
            kind: fileKind(file, policy),
            status: 'uploading',
            progress: 0,
            attachmentId: null,
            error: null,
            contentType: typeof file.type === 'string' ? file.type : '',
        });
    }
    return {drafts: list, rejected};
}

/** One progress sample for one draft; `progress` is a 0..1 fraction whatever the transport reported. */
export function markProgress(drafts, key, progress) {
    const value = Math.max(0, Math.min(1, Number(progress) || 0));
    return listOf(drafts).map(draft => (draft.key === key ? {...draft, progress: value} : draft));
}

/**
 * One upload finished and the server named the stored draft.
 *
 * <p>A 2xx without an id is not a ready attachment: nothing could bind it to a message, so it is reported
 * as a failure the person can retry rather than a card that looks sendable and is not.
 */
export function markReady(drafts, key, attachment) {
    const id = typeof attachment?.attachmentId === 'string' ? attachment.attachmentId : '';
    if (!id) return markFailed(drafts, key, '上传结果缺少附件编号');
    return listOf(drafts).map(draft => (draft.key === key
        ? {...draft, status: 'ready', progress: 1, attachmentId: id, error: null}
        : draft));
}

/** One upload failed. The draft stays, because a retry must send the same bytes the person chose. */
export function markFailed(drafts, key, message) {
    const error = typeof message === 'string' && message ? message : '上传失败';
    return listOf(drafts).map(draft => (draft.key === key ? {...draft, status: 'failed', error} : draft));
}

/** Drops one draft; the caller aborts its upload or deletes the stored one, this only forgets it. */
export function removeDraft(drafts, key) {
    return listOf(drafts).filter(draft => draft.key !== key);
}

/**
 * Drops the drafts whose stored attachment is one of `ids`.
 *
 * <p>Accepting a message is a fact about the ids it carried, not about the tray: a file added after the
 * message was frozen was never sent and must stay — with its upload still running — when the answer to
 * that older message arrives. A draft that has no id yet (uploading or failed) is never matched.
 */
export function removeByIds(drafts, ids) {
    const dropped = new Set(listOf(ids).filter(id => typeof id === 'string' && id !== ''));
    return listOf(drafts).filter(draft => !(draft.attachmentId && dropped.has(draft.attachmentId)));
}

/** Replaces one draft in place: a retry keeps the file where it was in the message's order. */
export function replaceDraft(drafts, key, draft) {
    return listOf(drafts).map(item => (item.key === key ? draft : item));
}

/** The ids to bind, in the order the person arranged the files. */
export function readyIds(drafts) {
    return listOf(drafts)
        .filter(draft => draft.status === 'ready' && draft.attachmentId)
        .map(draft => draft.attachmentId);
}

/**
 * Whether this message may be sent, and if not, the one reason worth showing.
 *
 * <p>The state of the files wins over the empty box: a blank composer with one upload in flight is
 * "still uploading", not "nothing to send", because waiting is what the person has to do and the words
 * are optional anyway. An upload in flight and a failed upload both hold the button — sending now would
 * either lose the file the person is waiting for or send a message that silently carries fewer files
 * than it shows. Text is not required when a ready attachment exists — an image alone is a message.
 */
export function canSend(text, drafts, policy) {
    const list = listOf(drafts);
    if (list.some(draft => draft.status === 'uploading')) return {ok: false, reason: 'uploading'};
    if (list.some(draft => draft.status === 'failed')) return {ok: false, reason: 'failed'};
    const blank = typeof text !== 'string' || text.trim() === '';
    const ready = list.filter(draft => draft.status === 'ready' && draft.attachmentId);
    if (blank && ready.length === 0) return {ok: false, reason: 'empty'};
    const budget = attachmentBudget(ready, policy);
    if (!budget.ok) return budget;
    return {ok: true};
}

/** Checks the whole tray, including cards restored before the current policy was loaded. */
function attachmentBudget(drafts, policy) {
    if (drafts.length === 0) return {ok: true};
    if (!policy) return {ok: false, reason: 'policy'};
    if (drafts.length > policy.maxFilesPerMessage) return {ok: false, reason: 'count'};
    const bytes = drafts.reduce((sum, draft) => sum + Number(draft.size), 0);
    const images = drafts.filter(draft => draft.kind === 'image').reduce((sum, draft) => sum + Number(draft.size), 0);
    if (bytes > policy.maxMessageBytes) return {ok: false, reason: 'message-total'};
    if (images > policy.maxImageBytes) return {ok: false, reason: 'image-total'};
    return {ok: true};
}

/**
 * The frozen metadata kept with the intent: ids in user order, plus what the pending line shows.
 *
 * <p>The server binds exactly these ids; the names and sizes never travel to it, they exist so a message
 * that has not been confirmed yet can still say what it carries after a reload.
 */
export function attachmentSummary(drafts) {
    return listOf(drafts)
        .filter(draft => draft.status === 'ready' && draft.attachmentId)
        .map(draft => ({
            attachmentId: draft.attachmentId,
            fileName: draft.name,
            sizeBytes: draft.size,
            mime: draft.contentType,
            kind: draft.kind,
        }));
}

/**
 * The ready cards one conversation may still show after the page reloads.
 *
 * <p>A `File` cannot outlive the page it was picked in, and a `blob:` preview URL dies with it. What can
 * outlive a reload is what the server already stored: an opaque id plus the metadata a card shows. Every
 * ready card is therefore written to session storage as five plain values, and the bytes stay where they
 * always were — on the server.
 *
 * <p>Nothing else is kept. An upload in flight or a failed one has bytes but no server id, so a reload
 * cannot honour it; it is dropped instead of being shown as a card that could never be sent.
 *
 * <p>The slot belongs to one conversation, is rewritten only when the ready set changes, and is
 * forgotten as a whole when it is unreadable or older than the server's draft lifetime. Storage is a
 * convenience here: a browser that refuses it costs a refresh, never the page, so every function below
 * answers instead of throwing.
 */

/** One slot per conversation, beside — never instead of — that conversation's pending-intent slot. */
const DRAFT_PREFIX = 'am.attachment-draft.';

/** The only version this module writes; an unknown one is forgotten rather than guessed at. */
const DRAFT_VERSION = 1;

/**
 * What to assume about a draft's lifetime when the policy could not be read.
 *
 * <p>The server owns the real number (`draftTtlSeconds`); this is the design's suggested 24 hours, and
 * it only decides how long a restored card may still be offered. The server refuses an expired draft at
 * send time whatever this page believes.
 */
export const DRAFT_TTL_SECONDS = 24 * 60 * 60;

/** A restored card is known by its server id, so restoring the same id twice cannot show two cards. */
const RESTORED_PREFIX = 'restored:';

/**
 * The serializable slot of one conversation, or null when no card could be restored from it.
 *
 * <p>Only `status:'ready'` drafts with an id are taken, in tray order: those are exactly the drafts the
 * server can still honour. The five stored fields are copied one by one — never spread from the draft —
 * so a `File`, a Blob, a data URL or an accidental `blob:` preview URL in the page cannot reach storage.
 *
 * @returns {{version: number, conversationId: string, savedAt: number, expiresAt: number,
 *     drafts: {attachmentId: string, name: string, sizeBytes: number, kind: string,
 *     contentType: string}[]} | null}
 */
export function draftEntry(drafts, options = {}) {
    const {conversationId, now = Date.now(), ttlSeconds = DRAFT_TTL_SECONDS, maxFiles = Infinity} = options;
    if (typeof conversationId !== 'string' || conversationId === '') return null;
    const stored = storedAttachments(drafts, maxFiles);
    if (stored.length === 0) return null;
    const savedAt = milliseconds(now);
    if (savedAt === null) return null;
    return {
        version: DRAFT_VERSION,
        conversationId,
        savedAt,
        expiresAt: savedAt + seconds(ttlSeconds) * 1000,
        drafts: stored,
    };
}

/**
 * The cards one stored value describes, in the order they were kept.
 *
 * <p>Pure: the caller reads the value, this decides what it may show. An entry of another conversation
 * is not this conversation's tray, and an entry whose lifetime has passed describes drafts the server
 * has already collected. Both answer an empty list.
 */
export function restoreDrafts(raw, options = {}) {
    const {conversationId, now = Date.now(), ttlSeconds = DRAFT_TTL_SECONDS, maxFiles = Infinity} = options;
    const entry = parseEntry(raw);
    if (!entry || entry.conversationId !== conversationId) return [];
    if (expired(entry, now, ttlSeconds)) return [];
    return restoredAttachments(entry.drafts, maxFiles);
}

/**
 * The live tray plus the cards a reload restored.
 *
 * <p>The live list comes first and wins: a card already in the page is the current upload, and a stored
 * copy of the same id is only what the page knew before the reload. A restored card that is not ready is
 * ignored, so a card whose bytes are gone is never appended.
 */
export function mergeDrafts(drafts, restored) {
    const list = listOf(drafts).slice();
    const known = new Set(list.filter(draft => draft?.attachmentId).map(draft => draft.attachmentId));
    for (const draft of listOf(restored)) {
        if (draft?.status !== 'ready' || !draft.attachmentId || known.has(draft.attachmentId)) continue;
        known.add(draft.attachmentId);
        list.push(draft);
    }
    return list;
}

/**
 * Writes one conversation's ready drafts, or forgets the slot when none are left.
 *
 * <p>Idempotent by content: an unchanged ready set is not written again, so an upload's progress ticks
 * cost nothing and a card restored a minute ago keeps the save time that decides its lifetime. Returns
 * whether the slot changed; a missing or refusing storage answers false instead of throwing.
 */
export function saveDrafts(storage, conversationId, drafts, options = {}) {
    if (typeof conversationId !== 'string' || conversationId === '') return false;
    const {now = Date.now(), ttlSeconds = DRAFT_TTL_SECONDS, maxFiles = Infinity} = options;
    try {
        const entry = draftEntry(drafts, {conversationId, now, ttlSeconds, maxFiles});
        if (!entry) return removeSlot(storage, conversationId);
        const previous = parseEntry(readSlot(storage, conversationId));
        if (previous && sameAttachments(previous, entry)) return false;
        return setSlot(storage, conversationId, JSON.stringify(entry));
    } catch {
        return false;
    }
}

/**
 * The cards this conversation may still show after a reload; an unreadable or expired slot is removed.
 *
 * <p>Reading is not a reason to fail the page: a throwing `sessionStorage` answers an empty tray, which
 * is exactly what a browser without one has.
 */
export function loadDrafts(storage, conversationId, options = {}) {
    if (typeof conversationId !== 'string' || conversationId === '') return [];
    const {now = Date.now(), ttlSeconds = DRAFT_TTL_SECONDS, maxFiles = Infinity} = options;
    let raw;
    try {
        raw = readSlot(storage, conversationId);
    } catch {
        return [];
    }
    if (!raw) return [];
    const drafts = restoreDrafts(raw, {conversationId, now, ttlSeconds, maxFiles});
    if (drafts.length > 0) return drafts;
    // Unreadable, expired or empty: forgetting it keeps the next load from re-reading what cannot be used.
    try {
        removeSlot(storage, conversationId);
    } catch {
        // The empty answer already said everything the page needs.
    }
    return [];
}

/** Forgets one conversation's slot: its project was deleted, or its cards were sent and are gone. */
export function clearDrafts(storage, conversationId) {
    if (typeof conversationId !== 'string' || conversationId === '') return false;
    try {
        return removeSlot(storage, conversationId);
    } catch {
        return false;
    }
}

/**
 * The answer to one "is this restored card still there?" question.
 *
 * <p>A slot can outlive the server's copy: the draft may have expired, been deleted from another tab or
 * been bound to a message since the page wrote it. Offering such a card as sendable only fails at submit,
 * so the page reads each restored id back from the contract's own route and these functions decide what
 * one answer means — keep the card (with the server's metadata) or forget it.
 */

/**
 * Whether a failed read means the draft is gone, rather than that the answer could not be read.
 *
 * <p>404 is the contract's one answer for "no row, another conversation, another actor"; 410 is an
 * explicit "gone" some proxies add. Everything else — offline, a 5xx, a broken body — proves nothing,
 * so the card stays and the next restore asks again.
 */
function probeGone(cause) {
    const status = Number(cause?.status);
    return status === 404 || status === 410;
}

/**
 * The card one successful read confirms, or null when the server says the draft is gone.
 *
 * <p>The server's five display fields win over the ones the slot remembered, because the slot is a
 * snapshot of an older page: a rename/kind/size correction must reach the card. A `DELETED` row or an
 * `expiresAt` that has passed describes bytes the server has already collected. An answer about another
 * id (or one without an id) proves nothing about this card and leaves it untouched.
 */
export function probedDraft(draft, attachment, options = {}) {
    if (!draft || typeof draft !== 'object') return null;
    // A 2xx without the record proves nothing about this card; the client's body rule would already
    // have rejected it, and guessing "gone" here would delete a card on a broken answer.
    if (!attachment || typeof attachment !== 'object') return draft;
    if (attachment.status === 'DELETED') return null;
    if (probeExpired(attachment.expiresAt, options.now)) return null;
    const attachmentId = typeof attachment.attachmentId === 'string' ? attachment.attachmentId : '';
    if (attachmentId !== draft.attachmentId) return draft;
    const size = Number(attachment.sizeBytes);
    return {
        ...draft,
        name: typeof attachment.fileName === 'string' && attachment.fileName !== ''
            ? attachment.fileName : draft.name,
        size: Number.isFinite(size) && size >= 0 ? size : draft.size,
        kind: attachment.kind === 'image' || attachment.kind === 'archive' || attachment.kind === 'file'
            ? attachment.kind : draft.kind,
        contentType: typeof attachment.mime === 'string' ? attachment.mime : draft.contentType,
    };
}

/**
 * The tray after one probe answer — or `drafts` itself when the answer may not write anything.
 *
 * <p>A late answer is dropped whole: the card it asked about must still be in the tray under the same
 * server id, so a card the user removed, sent or replaced meanwhile is never resurrected or edited. A
 * successful answer corrects the card (and returns a new list only when something actually changed); a
 * 404/410 removes it, which the caller also rewrites the durable slot from, so the next reload cannot
 * bring the missing draft back. Any other failure keeps the tray untouched.
 */
export function applyProbe(drafts, expected, answer, options = {}) {
    const list = Array.isArray(drafts) ? drafts : [];
    const index = list.findIndex(item => item?.key === expected?.key
        && item?.attachmentId === expected?.attachmentId);
    if (index < 0) return drafts;
    if (answer?.ok === true) {
        const confirmed = probedDraft(list[index], answer.attachment, options);
        if (!confirmed) return list.filter((_, at) => at !== index);
        return sameCard(list[index], confirmed) ? drafts
            : list.map((item, at) => (at === index ? confirmed : item));
    }
    return probeGone(answer?.cause) ? list.filter((_, at) => at !== index) : drafts;
}

/**
 * The generation of the restore probes: which conversation's answer may still write the tray.
 *
 * <p>Entering the same conversation again is not a new generation: React StrictMode mounts every effect
 * twice in development, and the second mount must not void the reads the first one started. Entering a
 * different conversation is: every answer still in flight belongs to a tray the user has left, so it is
 * dropped instead of being applied to the one on screen.
 */
export function createProbeGuard() {
    let conversationId = '';
    let generation = 0;
    return {
        enter(id) {
            const next = typeof id === 'string' ? id : '';
            if (next !== conversationId) {
                conversationId = next;
                generation += 1;
            }
            return generation;
        },
        begin() {
            return {conversationId, generation};
        },
        accepts(ticket) {
            return Boolean(ticket)
                && ticket.conversationId === conversationId
                && ticket.generation === generation;
        },
    };
}

/** Whether one probe answer's `expiresAt` has already passed, in the caller's clock. */
function probeExpired(expiresAt, now) {
    // `Date.parse` answers NaN for a missing or malformed deadline; that is not proof of expiry.
    const at = Date.parse(expiresAt);
    const current = Number(now ?? Date.now());
    return Number.isFinite(at) && Number.isFinite(current) && at <= current;
}

/** Whether the server's metadata is already what the card shows, so no state write is needed. */
function sameCard(left, right) {
    return left?.name === right?.name && left?.size === right?.size
        && left?.kind === right?.kind && left?.contentType === right?.contentType;
}

/** The metadata of the ready drafts, in order, deduplicated by id and bounded by the server's cap. */
function storedAttachments(drafts, maxFiles) {
    const cap = capOf(maxFiles);
    const seen = new Set();
    const stored = [];
    for (const draft of listOf(drafts)) {
        const attachmentId = draft?.attachmentId;
        if (draft?.status !== 'ready' || typeof attachmentId !== 'string' || attachmentId === '') continue;
        if (seen.has(attachmentId)) continue;
        seen.add(attachmentId);
        stored.push({
            attachmentId,
            name: typeof draft.name === 'string' && draft.name !== '' ? draft.name : '未命名文件',
            sizeBytes: Number.isFinite(Number(draft.size)) && Number(draft.size) > 0 ? Number(draft.size) : 0,
            kind: draft.kind === 'image' || draft.kind === 'archive' ? draft.kind : 'file',
            contentType: typeof draft.contentType === 'string' ? draft.contentType : '',
        });
        if (stored.length >= cap) break;
    }
    return stored;
}

/** The ready cards of a stored list: a bad item is skipped on its own, never the whole tray with it. */
function restoredAttachments(items, maxFiles) {
    const cap = capOf(maxFiles);
    const seen = new Set();
    const drafts = [];
    for (const item of listOf(items)) {
        const draft = restoredCard(item);
        if (!draft || seen.has(draft.attachmentId)) continue;
        seen.add(draft.attachmentId);
        drafts.push(draft);
        if (drafts.length >= cap) break;
    }
    return drafts;
}

/** One stored item as a ready card; null when it does not describe a message the page could send. */
function restoredCard(item) {
    if (!item || typeof item !== 'object') return null;
    const attachmentId = typeof item.attachmentId === 'string' ? item.attachmentId : '';
    const name = typeof item.name === 'string' ? item.name : '';
    const size = Number(item.sizeBytes);
    if (attachmentId === '' || name === '' || !Number.isFinite(size) || size < 0) return null;
    return {
        key: RESTORED_PREFIX + attachmentId,
        name,
        size,
        kind: item.kind === 'image' || item.kind === 'archive' ? item.kind : 'file',
        status: 'ready',
        progress: 1,
        attachmentId,
        error: null,
        contentType: typeof item.contentType === 'string' ? item.contentType : '',
    };
}

/** A parsed entry of the shape this module writes; anything else is not a slot to restore from. */
function parseEntry(raw) {
    if (typeof raw !== 'string' || raw === '') return null;
    let parsed;
    try {
        parsed = JSON.parse(raw);
    } catch {
        return null;
    }
    if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) return null;
    if (parsed.version !== DRAFT_VERSION) return null;
    if (typeof parsed.conversationId !== 'string' || parsed.conversationId === '') return null;
    if (!Array.isArray(parsed.drafts)) return null;
    return parsed;
}

/**
 * Whether a slot describes drafts that can no longer be trusted.
 *
 * <p>Two clocks are involved: the one that wrote the slot and this page's. A slot stamped in the future
 * says the machine's clock moved, and a draft that has outlived the server's lifetime has been collected
 * whatever the page would like; both are treated as expired instead of being offered.
 */
function expired(entry, now, ttlSeconds) {
    const at = milliseconds(now);
    const savedAt = milliseconds(entry?.savedAt);
    if (at === null || savedAt === null || savedAt > at) return true;
    const deadline = savedAt + seconds(ttlSeconds) * 1000;
    const stored = milliseconds(entry?.expiresAt);
    return at >= (stored === null ? deadline : Math.min(deadline, stored));
}

/** Whether two entries describe the same ready set, so rewriting one would only reset its clock. */
function sameAttachments(left, right) {
    if (left.conversationId !== right.conversationId) return false;
    const before = listOf(left.drafts);
    const after = listOf(right.drafts);
    if (before.length !== after.length) return false;
    return before.every((item, index) => item?.attachmentId === after[index]?.attachmentId
        && item?.name === after[index]?.name && item?.sizeBytes === after[index]?.sizeBytes
        && item?.kind === after[index]?.kind && item?.contentType === after[index]?.contentType);
}

/** Epoch milliseconds, or null when the caller's clock is not a number this module can reason about. */
function milliseconds(value) {
    const number = Number(value);
    return Number.isFinite(number) && number > 0 ? number : null;
}

/** A positive lifetime in seconds, or the module's own fallback. */
function seconds(value) {
    const number = Number(value);
    return Number.isFinite(number) && number > 0 ? number : DRAFT_TTL_SECONDS;
}

/** The server's per-message cap as a slice bound; anything unusable means "no cap known". */
function capOf(maxFiles) {
    const number = Number(maxFiles);
    return Number.isFinite(number) && number > 0 ? Math.floor(number) : Infinity;
}

/** A storage-shaped object; a browser that refuses to expose one is simply "no storage". */
function usableStorage(storage) {
    return storage
        && typeof storage.getItem === 'function'
        && typeof storage.setItem === 'function'
        && typeof storage.removeItem === 'function'
        ? storage
        : null;
}

function readSlot(storage, conversationId) {
    const target = usableStorage(storage);
    return target ? target.getItem(DRAFT_PREFIX + conversationId) : null;
}

/** Writes the slot, answering whether a storage was there to write it; an absent one changes nothing. */
function setSlot(storage, conversationId, value) {
    const target = usableStorage(storage);
    if (!target) return false;
    target.setItem(DRAFT_PREFIX + conversationId, value);
    return true;
}

/** Removes the slot, answering whether there was one; an absent storage has nothing to forget. */
function removeSlot(storage, conversationId) {
    const target = usableStorage(storage);
    if (!target) return false;
    if (target.getItem(DRAFT_PREFIX + conversationId) === null) return false;
    target.removeItem(DRAFT_PREFIX + conversationId);
    return true;
}

/** A byte count a person can read; binary units, because that is what the limits are written in. */
export function formatBytes(bytes) {
    const value = Number(bytes);
    if (!Number.isFinite(value) || value <= 0) return '0 B';
    const units = ['B', 'KB', 'MB', 'GB', 'TB'];
    let size = value;
    let unit = 0;
    while (size >= 1024 && unit < units.length - 1) {
        size /= 1024;
        unit += 1;
    }
    const text = unit === 0 ? String(Math.round(size)) : size >= 100 ? size.toFixed(0) : size.toFixed(1);
    return `${text} ${units[unit]}`;
}
