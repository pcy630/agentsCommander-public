/**
 * One Git import intent, kept from the first `POST /api/projects` until the server says it is registered.
 *
 * <p>An import is a request whose answer can be lost: the server may have admitted the operation and the
 * response may never arrive. The page therefore freezes the request *before* the first attempt and keeps
 * it in sessionStorage. A retry then sends exactly the same key and body — which the server already treats
 * as a replay — instead of cloning the same repository into a second directory.
 *
 * <p>Once an operation id is known, the intent is never sent through start again: a refresh resumes with
 * `GET /api/import-operations/{id}` and a failure is retried through `/retry`, which reuses the clone that
 * already finished. Only "start a new import" clears the slot and invents a new key.
 */

/** One in-flight import per browser session: the slot is replaced only by a newer intent. */
const SLOT = 'am.import-intent';

/** The three statuses an intent can have locally. Only PENDING is ever sent through start again. */
export const PENDING = 'PENDING';
export const STARTED = 'STARTED';
export const FAILED = 'FAILED';

const STATUSES = [PENDING, STARTED, FAILED];

/**
 * The session slot has one owner at a time.
 *
 * <p>A panel is mounted, closed and mounted again — the user closes the form and opens it for another
 * repository, and React StrictMode mounts every effect twice in development. Each mount takes a
 * generation; only the newest generation may write the slot or deliver a poll answer. Without that, the
 * answer to a request whose panel is already gone overwrites the intent the user is watching now.
 */
let generation = 0;

function text(value) {
    return typeof value === 'string' ? value.trim() : '';
}

/** A nullable optional field: an empty input means "let the server decide", never an empty string. */
function optional(value) {
    const trimmed = text(value);
    return trimmed ? trimmed : null;
}

/**
 * Freezes one request. The body is copied, so a later keystroke or provider change cannot rewrite what a
 * retry would send.
 *
 * @param {{url?: unknown, branch?: unknown, name?: unknown, providerId?: unknown}} body
 * @param {string} key the idempotency key of this one intent
 */
export function createImportIntent(body, key) {
    if (typeof key !== 'string' || !key.trim()) throw new Error('key is required');
    const url = text(body?.url);
    const providerId = text(body?.providerId);
    if (!url) throw new Error('url is required');
    if (!providerId) throw new Error('providerId is required');
    return {
        key,
        status: PENDING,
        operationId: null,
        // Frozen for real: a retry must send what the user submitted, and an accidental mutation would turn
        // the same key into a different request the server has to refuse.
        body: Object.freeze({url, branch: optional(body?.branch), name: optional(body?.name), providerId}),
    };
}

/** Stores the intent as the session's in-flight import. */
export function saveImportIntent(storage, intent) {
    if (!storage || !intent || !intent.key) return;
    storage.setItem(SLOT, JSON.stringify(intent));
}

/** The session's in-flight import, or null when there is none to resume. */
export function loadImportIntent(storage) {
    if (!storage) return null;
    const raw = storage.getItem(SLOT);
    if (!raw) return null;
    let parsed;
    try {
        parsed = JSON.parse(raw);
    } catch {
        // A truncated entry is not an intent; forgetting it is safer than sending half a request.
        storage.removeItem(SLOT);
        return null;
    }
    if (!valid(parsed)) {
        storage.removeItem(SLOT);
        return null;
    }
    return {
        key: parsed.key,
        status: parsed.status,
        operationId: parsed.operationId ?? null,
        body: Object.freeze({url: parsed.body.url, branch: parsed.body.branch ?? null,
            name: parsed.body.name ?? null, providerId: parsed.body.providerId}),
    };
}

/** Forgets the session's import: the operation is registered, or the user started over. */
export function clearImportIntent(storage) {
    if (storage) storage.removeItem(SLOT);
}

/** The intent after the server admitted it: from here on the operation id is the way back. */
export function markStarted(intent, operation) {
    if (!operation?.operationId) throw new Error('operationId is required');
    return {...intent, status: STARTED, operationId: operation.operationId};
}

/** The intent after a poll said the operation failed: still the same operation, so still retryable. */
export function markFailed(intent, operation) {
    if (!operation?.operationId) throw new Error('operationId is required');
    return {...intent, status: FAILED, operationId: operation.operationId};
}

/**
 * What start may send again, or null when the server already has this import.
 *
 * <p>This is the one guard that keeps a failed operation from being cloned twice: a stored operation id
 * means "resume", never "admit again".
 */
export function startRequest(intent) {
    if (!intent || intent.operationId || !intent.key || !intent.body) return null;
    return {key: intent.key, body: intent.body};
}

/** What retry sends: the operation id, and nothing a start would need. */
export function retryRequest(intent) {
    if (!intent?.operationId) return null;
    return {operationId: intent.operationId};
}

/**
 * One panel's claim on the session slot, plus the poll chain that watches its operation.
 *
 * <p>The cleanup of a mount must not be the end of the import: it cancels this generation's timer, and
 * the next setup takes a new generation and resumes the stored operation. That is why the poll chain lives
 * here instead of in the component — a setup/cleanup/setup cycle has to rebuild it, and a rebuild that is
 * untested is the one that goes missing.
 *
 * @param {{
 *   storage?: object | null,
 *   read: (operationId: string) => Promise<object>,
 *   interval: number,
 *   schedule?: (tick: () => void, delay: number) => unknown,
 *   cancel?: (handle: unknown) => void,
 *   onOperation: (operation: object) => void,
 *   onError?: (cause: unknown) => void,
 * }} options
 */
export function createImportLifecycle(options) {
    const {storage, read, interval, schedule = setTimeout, cancel = clearTimeout, onOperation,
        onError} = options ?? {};
    if (typeof read !== 'function') throw new Error('read is required');
    if (typeof onOperation !== 'function') throw new Error('onOperation is required');

    const token = ++generation;
    let timer = null;
    let following = null;
    let closed = false;

    /** Whether this generation is still the one the session slot belongs to. */
    function owns() {
        return !closed && generation === token;
    }

    function stop() {
        if (timer !== null) { cancel(timer); timer = null; }
        following = null;
    }

    async function tick(operationId) {
        timer = null;
        if (!owns() || following !== operationId) return;
        let operation;
        try {
            operation = await read(operationId);
        } catch (cause) {
            // A failure of a panel that is gone is not the current panel's failure to show.
            if (!owns() || following !== operationId) return;
            if (onError) onError(cause);
            return;
        }
        // The answer belongs to the generation and the operation that asked for it.
        if (!owns() || following !== operationId) return;
        onOperation(operation);
    }

    /** Arms the next poll for this operation, replacing any pending one. */
    function follow(operationId) {
        if (!owns() || typeof operationId !== 'string' || !operationId) return false;
        stop();
        following = operationId;
        timer = schedule(() => { void tick(operationId); }, interval);
        return true;
    }

    return {
        token,
        owns,
        follow,
        stop,
        isFollowing: () => timer !== null,
        load: () => loadImportIntent(storage),
        /**
         * Writes the intent only when this generation still owns the slot and the write is about the
         * operation stored there. A late answer from a closed panel is dropped instead of replacing the
         * import the user opened afterwards.
         */
        remember(intent) {
            if (!owns()) return false;
            if (intent) {
                const stored = loadImportIntent(storage);
                const otherOperation = stored && intent.operationId
                    && stored.key !== intent.key && stored.operationId !== intent.operationId;
                if (otherOperation) return false;
            }
            if (intent) saveImportIntent(storage, intent);
            else clearImportIntent(storage);
            return true;
        },
        /** Resumes the stored operation, if there is one: the second half of a setup. */
        resume() {
            const stored = loadImportIntent(storage);
            return stored?.operationId ? follow(stored.operationId) : false;
        },
        close() {
            if (closed) return;
            closed = true;
            stop();
            if (generation === token) generation += 1;
        },
    };
}

function valid(value) {
    if (!value || typeof value !== 'object') return false;
    if (typeof value.key !== 'string' || !value.key) return false;
    if (!STATUSES.includes(value.status)) return false;
    const body = value.body;
    if (!body || typeof body !== 'object') return false;
    if (typeof body.url !== 'string' || !body.url.trim()) return false;
    if (typeof body.providerId !== 'string' || !body.providerId.trim()) return false;
    if (body.branch !== undefined && body.branch !== null && typeof body.branch !== 'string') return false;
    if (body.name !== undefined && body.name !== null && typeof body.name !== 'string') return false;
    const operationId = value.operationId ?? null;
    if (operationId !== null && (typeof operationId !== 'string' || !operationId)) return false;
    // A status and an operation id have to agree: PENDING has none, STARTED/FAILED resume one, and an
    // entry that claims either without the id would leave the page with nothing to poll.
    return value.status === PENDING ? operationId === null : operationId !== null;
}
