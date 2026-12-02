import {
    canonicalWorkflowJson,
    materializeWorkflowJson,
    readWorkflowCommandReceipt,
    receiptMatches,
    submitWorkflowCommand,
    workflowCommandDigest,
    workflowCommandDigestSync,
} from '../../api/workflow.ts';

/**
 * One frozen workflow command, kept across a lost response.
 *
 * <p>The record is written before the first POST. If that write fails, the caller must not send: a retry
 * would have no frozen identity. Once written, the commandId and canonical body are immutable. A response
 * that is not a matching PERSISTED receipt leaves the record UNKNOWN; it never becomes "rejected" merely
 * because an HTTP status or reasonCode looked like a conflict.
 */
export const PENDING = 'PENDING';
export const SUBMITTING = 'SUBMITTING';
export const UNKNOWN = 'UNKNOWN';
export const RECEIPT = 'RECEIPT';

export const COMMAND_STORAGE_PREFIX = 'am.workflow-commands.';

export function workflowActorStorage(actorId) {
    const prefix = `workflow-ui:${actorId}:`;
    const prefixKey = key => prefix + key;
    // The controller uses keyed access only. Keep drafts and receipts scoped to the signed-in actor.
    return {
        getItem: key => window.sessionStorage.getItem(prefixKey(key)),
        setItem: (key, value) => window.sessionStorage.setItem(prefixKey(key), value),
        removeItem: key => window.sessionStorage.removeItem(prefixKey(key)),
        clear: () => { throw new Error('Scoped storage requires a key'); },
        key: () => null,
        length: 0,
    };
}

export class CommandStorageError extends Error {
    constructor(message, options = {}) {
        super(message, options.cause === undefined ? undefined : {cause: options.cause});
        this.name = 'CommandStorageError';
        this.code = 'COMMAND_STORAGE_FAILED';
    }
}

export class CommandConflictError extends Error {
    constructor(message) {
        super(message);
        this.name = 'CommandConflictError';
        this.code = 'COMMAND_KEY_CONFLICT';
    }
}

export class CommandNotFoundError extends Error {
    constructor(message) {
        super(message);
        this.name = 'CommandNotFoundError';
        this.code = 'COMMAND_NOT_FOUND';
    }
}

function scopeKey(scope) {
    return `${encodeURIComponent(scope.hostId)}.${encodeURIComponent(scope.projectId)}.${encodeURIComponent(scope.workflowId)}`;
}

export function commandStorageKey(scope) {
    return `${COMMAND_STORAGE_PREFIX}${scopeKey(scope)}`;
}

function assertScope(scope) {
    if (!scope || typeof scope.hostId !== 'string' || !scope.hostId
        || typeof scope.projectId !== 'string' || !scope.projectId
        || typeof scope.workflowId !== 'string' || !scope.workflowId) {
        throw new TypeError('workflow scope requires hostId, projectId and workflowId');
    }
}

function cloneValidJson(value) {
    return materializeWorkflowJson(value);
}

function deepFreeze(value) {
    if (!value || typeof value !== 'object' || Object.isFrozen(value)) return value;
    for (const child of Object.values(value)) deepFreeze(child);
    return Object.freeze(value);
}

function nowIso(now) {
    const value = typeof now === 'function' ? now() : now;
    if (typeof value !== 'string' || !value) throw new TypeError('now must return an ISO timestamp string');
    return value;
}

function emptyStore() {
    return {version: 1, commands: {}};
}

function readStore(storage, scope) {
    if (!storage || typeof storage.getItem !== 'function') {
        throw new CommandStorageError('sessionStorage is unavailable');
    }
    let raw;
    try {
        raw = storage.getItem(commandStorageKey(scope));
    } catch (cause) {
        throw new CommandStorageError('could not read workflow command storage', {cause});
    }
    if (!raw) return emptyStore();
    let parsed;
    try {
        parsed = JSON.parse(raw);
    } catch {
        try { storage.removeItem(commandStorageKey(scope)); } catch { /* best effort */ }
        return emptyStore();
    }
    if (!parsed || parsed.version !== 1 || !parsed.commands || typeof parsed.commands !== 'object'
        || Array.isArray(parsed.commands)) {
        try { storage.removeItem(commandStorageKey(scope)); } catch { /* best effort */ }
        return emptyStore();
    }
    return parsed;
}

function writeStore(storage, scope, store) {
    if (!storage || typeof storage.setItem !== 'function') {
        throw new CommandStorageError('sessionStorage is unavailable');
    }
    try {
        storage.setItem(commandStorageKey(scope), JSON.stringify(store));
    } catch (cause) {
        throw new CommandStorageError('could not save the frozen workflow command', {cause});
    }
}

function validStatus(status) {
    return status === PENDING || status === SUBMITTING || status === UNKNOWN || status === RECEIPT;
}

function validRecord(record, scope, commandId) {
    const expected = {
        hostId: scope.hostId,
        projectId: scope.projectId,
        workflowId: scope.workflowId,
        commandId,
        commandType: record?.commandType,
        payloadDigest: record?.bodyDigest,
    };
    let canonicalBody = null;
    let expectedBodyDigest = null;
    try {
        canonicalBody = canonicalWorkflowJson(record?.body);
        expectedBodyDigest = workflowCommandDigestSync(record?.body);
    } catch { return false; }
    const bodyCanonicalOk = record?.bodyCanonical === undefined
        || record.bodyCanonical === canonicalBody;
    const receiptValid = record?.status === RECEIPT && receiptMatches(record.receipt, scope, expected);
    return Boolean(record)
        && record.version === 1
        && record.scope?.hostId === scope.hostId
        && record.scope?.projectId === scope.projectId
        && record.scope?.workflowId === scope.workflowId
        && record.commandId === commandId
        && typeof record.commandType === 'string'
        && record.body && typeof record.body === 'object' && !Array.isArray(record.body)
        && record.body.commandId === commandId
        && record.body.type === record.commandType
        && bodyCanonicalOk
        && typeof record.bodyDigest === 'string' && /^sha256:[0-9a-f]{64}$/.test(record.bodyDigest)
        && record.bodyDigest === expectedBodyDigest
        && validStatus(record.status)
        && (record.status === RECEIPT ? receiptValid : record.receipt === null);
}

function freezeRecord(scope, command, bodyDigest, now) {
    return deepFreeze({
        version: 1,
        scope: {hostId: scope.hostId, projectId: scope.projectId, workflowId: scope.workflowId},
        commandId: command.commandId,
        commandType: command.type,
        body: command,
        bodyCanonical: canonicalWorkflowJson(command),
        bodyDigest,
        status: PENDING,
        receipt: null,
        lastAttemptAt: null,
        lastError: null,
        frozenAt: now,
    });
}

/** Computes the canonical SHA-256 and freezes the command body without touching storage or the network. */
export async function freezeWorkflowCommand(scope, command, {now = () => new Date().toISOString(),
    digest = workflowCommandDigest} = {}) {
    assertScope(scope);
    if (!command || typeof command.commandId !== 'string' || !command.commandId
        || typeof command.type !== 'string' || !command.type) {
        throw new TypeError('workflow command requires commandId and type');
    }
    if (command.type === 'CREATE_WORKFLOW' && command.payload?.projectId !== scope.projectId) {
        throw new TypeError('CREATE_WORKFLOW payload.projectId must match the workflow scope');
    }
    const body = cloneValidJson(command);
    const bodyDigest = await digest(body);
    return freezeRecord(scope, body, bodyDigest, nowIso(now));
}

/** Saves one record; any failure is raised before a caller may send. */
export function saveFrozenCommand(storage, record) {
    assertScope(record?.scope);
    if (!record.commandId || !record.bodyDigest) throw new TypeError('a frozen command needs identity and digest');
    const store = readStore(storage, record.scope);
    store.commands[record.commandId] = record;
    writeStore(storage, record.scope, store);
    return record;
}

export function loadFrozenCommand(storage, scope, commandId) {
    assertScope(scope);
    const store = readStore(storage, scope);
    const record = store.commands[commandId];
    if (!record) return null;
    if (!validRecord(record, scope, commandId)) {
        delete store.commands[commandId];
        writeStore(storage, scope, store);
        return null;
    }
    return record;
}

/** Every record that is not a proven receipt; these are what a page reload must surface as unresolved. */
export function loadPendingCommands(storage, scope) {
    assertScope(scope);
    const store = readStore(storage, scope);
    return Object.entries(store.commands)
        .filter(([commandId, record]) => validRecord(record, scope, commandId)
            && record.status !== RECEIPT)
        .map(([, record]) => record);
}

/** Removes a record only while it still has the identity the caller froze. */
export function removeCommandIfOwner(storage, scope, commandId, bodyDigest) {
    assertScope(scope);
    const store = readStore(storage, scope);
    const record = store.commands[commandId];
    if (!record || record.bodyDigest !== bodyDigest) return false;
    delete store.commands[commandId];
    writeStore(storage, scope, store);
    return true;
}

function publicError(error) {
    return {
        code: typeof error?.code === 'string' ? error.code : 'NETWORK_ERROR',
        status: Number.isInteger(error?.status) ? error.status : null,
        reasonCode: typeof error?.reasonCode === 'string' ? error.reasonCode : null,
        message: typeof error?.message === 'string' ? error.message : 'workflow command outcome is unknown',
    };
}

/**
 * The command controller. `submit`/`readReceipt` default to the real API wrapper; tests may inject them,
 * but no production path uses a test helper. There is deliberately no automatic retry after UNKNOWN.
 */
export function createWorkflowCommandController({
    storage,
    submit = submitWorkflowCommand,
    readReceipt = readWorkflowCommandReceipt,
    digest = workflowCommandDigest,
    now = () => new Date().toISOString(),
} = {}) {
    const inflight = new Map();
    const freezeLocks = new Map();
    const reconcileInflight = new Map();
    const keyOf = (scope, commandId) => `${scopeKey(scope)}.${commandId}`;

    async function persist(record) {
        saveFrozenCommand(storage, record);
        return record;
    }

    function send(record, {signal} = {}) {
        const key = keyOf(record.scope, record.commandId);
        if (inflight.has(key)) return inflight.get(key);
        const promise = (async () => {
            const latest = loadFrozenCommand(storage, record.scope, record.commandId);
            if (latest?.status === RECEIPT) return latest;
            const submitting = {...record, status: SUBMITTING, lastAttemptAt: nowIso(now), lastError: null};
            // This storage write failure happens before submit: no request is made without the record.
            await persist(submitting);
            try {
                const receipt = await submit(record.scope, record.body, {
                    signal,
                    expectedDigest: record.bodyDigest,
                });
                const accepted = {...submitting, status: RECEIPT, receipt, lastError: null};
                // A receipt is final even if persisting its status fails; storage failure must not turn a
                // valid receipt into UNKNOWN or cause a second submission.
                try {
                    await persist(accepted);
                } catch {
                    return {...accepted, storageDegraded: true};
                }
                return accepted;
            } catch (error) {
                // A receipt that was already persisted is monotonic; a late error must not downgrade it.
                const after = loadFrozenCommand(storage, record.scope, record.commandId);
                if (after?.status === RECEIPT) return after;
                const unknown = {...submitting, status: UNKNOWN, lastError: publicError(error)};
                try {
                    await persist(unknown);
                } catch {
                    // The frozen body is still in storage; the caller keeps the UNKNOWN result.
                }
                return unknown;
            }
        })().finally(() => {
            inflight.delete(key);
        });
        inflight.set(key, promise);
        return promise;
    }

    function withFreezeLock(key, work) {
        const previous = freezeLocks.get(key) ?? Promise.resolve();
        const run = previous.then(work, work);
        const gate = run.catch(() => {}).finally(() => {
            if (freezeLocks.get(key) === gate) freezeLocks.delete(key);
        });
        freezeLocks.set(key, gate);
        return run;
    }

    /**
     * Freezes, stores and (only for a brand-new record) sends one command. A second click with the same
     * key joins the first attempt. An existing UNKNOWN/PENDING record is returned without an implicit
     * resend; the caller must choose `replay` explicitly.
     */
    async function freezeAndSend(scope, command, {signal} = {}) {
        assertScope(scope);
        if (!command || typeof command.commandId !== 'string' || !command.commandId) {
            throw new TypeError('workflow command requires commandId');
        }
        const key = keyOf(scope, command.commandId);
        const body = cloneValidJson(command);
        return withFreezeLock(key, async () => {
            const existing = loadFrozenCommand(storage, scope, command.commandId);
            if (existing) {
                if (inflight.has(key)) return inflight.get(key);
                const candidateDigest = await digest(body);
                if (existing.bodyDigest !== candidateDigest) {
                    throw new CommandConflictError('the commandId is already frozen with different payload');
                }
                return existing;
            }
            const bodyDigest = await digest(body);
            const frozen = freezeRecord(scope, body, bodyDigest, nowIso(now));
            await persist(frozen);
            return send(frozen, {signal});
        });
    }

    /**
     * Queries the original receipt key. It never creates another command and never replays automatically;
     * a failed read leaves the record UNKNOWN (or PENDING if it was never sent) with the original body.
     */
    async function reconcile(scope, commandId, {signal} = {}) {
        assertScope(scope);
        const key = keyOf(scope, commandId);
        if (reconcileInflight.has(key)) return reconcileInflight.get(key);
        const promise = (async () => {
            const record = loadFrozenCommand(storage, scope, commandId);
            if (!record) throw new CommandNotFoundError('no frozen command exists for this key');
            if (record.status === RECEIPT) return record;
            let receipt;
            try {
                receipt = await readReceipt(record.scope, record.commandId, {
                    commandType: record.commandType,
                    payloadDigest: record.bodyDigest,
                }, {signal});
            } catch (error) {
                const latest = loadFrozenCommand(storage, scope, commandId) ?? record;
                if (latest.status === RECEIPT) return latest;
                const next = {...latest, lastAttemptAt: nowIso(now), lastError: publicError(error)};
                try { await persist(next); } catch { /* keep unresolved evidence in memory */ }
                return next;
            }
            // Re-read after the await: a concurrent send/reconcile may already have valid evidence. Never
            // replace it with an older read that completed later.
            const latest = loadFrozenCommand(storage, scope, commandId) ?? record;
            if (latest.status === RECEIPT) return latest;
            const accepted = {...latest, status: RECEIPT, receipt, lastAttemptAt: nowIso(now),
                lastError: null, storageDegraded: false};
            try {
                await persist(accepted);
            } catch (error) {
                // A valid GET is still a known fact. Storage degradation must be visible without turning the
                // read into a failure or inviting a replay.
                return {...accepted, storageDegraded: true, lastError: publicError(error)};
            }
            return accepted;
        })().finally(() => {
            reconcileInflight.delete(key);
        });
        reconcileInflight.set(key, promise);
        return promise;
    }

    /** Explicit same-key replay with the original frozen body. Never invoked by a read or error path. */
    async function replay(scope, commandId, {signal} = {}) {
        assertScope(scope);
        const record = loadFrozenCommand(storage, scope, commandId);
        if (!record) throw new CommandNotFoundError('no frozen command exists for this key');
        if (record.status === RECEIPT) return record;
        return send(record, {signal});
    }

    return {
        freezeAndSend,
        reconcile,
        replay,
        loadPending: scope => loadPendingCommands(storage, scope),
        load: (scope, commandId) => loadFrozenCommand(storage, scope, commandId),
    };
}
