import test from 'node:test';
import assert from 'node:assert/strict';
import {
    CommandConflictError,
    CommandStorageError,
    COMMAND_STORAGE_PREFIX,
    commandStorageKey,
    createWorkflowCommandController,
    loadFrozenCommand,
    loadPendingCommands,
    removeCommandIfOwner,
    UNKNOWN,
    RECEIPT,
} from '../src/app/workflow/workflow-command.mjs';
import {WorkflowCommandUnknownError, CanonicalJsonError, canonicalWorkflowJson,
    workflowCommandDigest, workflowCommandDigestSync} from '../src/api/workflow.ts';
import {createCommand, receipt, WORKFLOW_IDS} from '../e2e/workflow.fixture.ts';

const scope = {hostId: WORKFLOW_IDS.hostId, projectId: WORKFLOW_IDS.projectId,
    workflowId: WORKFLOW_IDS.workflowId};
const digest = await workflowCommandDigest(createCommand);
assert.equal(workflowCommandDigestSync(createCommand), digest,
    'synchronous SHA-256 must agree with Web Crypto for the frozen example');

function memory(seed = {}) {
    const values = new Map(Object.entries(seed));
    return {
        values,
        getItem: key => (values.has(key) ? values.get(key) : null),
        setItem: (key, value) => values.set(key, String(value)),
        removeItem: key => values.delete(key),
    };
}

function validReceipt(bodyDigest = digest, commandId = createCommand.commandId) {
    return {...receipt, commandId, payloadDigest: bodyDigest};
}

function deferred() {
    let resolve;
    let reject;
    const promise = new Promise((res, rej) => { resolve = res; reject = rej; });
    return {promise, resolve, reject};
}

async function settle(rounds = 8) {
    for (let i = 0; i < rounds; i += 1) await new Promise(resolve => setImmediate(resolve));
}

test('storage failure means zero requests and no retry slot', async () => {
    let submissions = 0;
    const failing = {
        getItem: () => null,
        setItem: () => { throw new Error('quota'); },
        removeItem: () => {},
    };
    const controller = createWorkflowCommandController({
        storage: failing,
        submit: async () => { submissions += 1; return validReceipt(); },
    });
    await assert.rejects(() => controller.freezeAndSend(scope, createCommand), CommandStorageError);
    assert.equal(submissions, 0, 'the command must not leave the browser without a frozen record');
});

test('invalid canonical input never freezes, stores or sends; the draft object is untouched', async () => {
    const storage = memory();
    let submissions = 0;
    const controller = createWorkflowCommandController({
        storage,
        submit: async () => { submissions += 1; return validReceipt(); },
    });
    const invalid = {...createCommand,
        payload: {...createCommand.payload, title: '\ud800'}};
    await assert.rejects(() => controller.freezeAndSend(scope, invalid), CanonicalJsonError);
    assert.equal(submissions, 0);
    assert.equal(storage.values.size, 0, 'no frozen record means no retry that could lose the draft');
    assert.equal(invalid.payload.title, '\ud800', 'the caller draft is not JSON-washed or mutated');
    assert.equal(loadFrozenCommand(storage, scope, createCommand.commandId), null);
});

test('accessor input is rejected before any fetch/storage and the getter is not read twice', async () => {
    const storage = memory();
    let submissions = 0;
    let getterReads = 0;
    const payload = {...createCommand.payload};
    Object.defineProperty(payload, 'title', {
        enumerable: true,
        configurable: true,
        get() { getterReads += 1; return getterReads === 1 ? 'body' : 'digest'; },
    });
    const controller = createWorkflowCommandController({
        storage,
        submit: async () => { submissions += 1; return validReceipt(); },
    });
    await assert.rejects(() => controller.freezeAndSend(scope, {...createCommand, payload}),
        CanonicalJsonError);
    assert.equal(getterReads, 0, 'the accessor is rejected by descriptor, not sampled');
    assert.equal(submissions, 0);
    assert.equal(storage.values.size, 0);
});

test('a toJSON accessor is rejected before invocation and never reaches storage/network', async () => {
    const storage = memory();
    let reads = 0;
    let submissions = 0;
    const command = structuredClone(createCommand);
    Object.defineProperty(command.payload, 'toJSON', {
        enumerable: true,
        configurable: true,
        get() { reads += 1; return undefined; },
    });
    const controller = createWorkflowCommandController({
        storage,
        submit: async () => { submissions += 1; return validReceipt(); },
    });
    await assert.rejects(() => controller.freezeAndSend(scope, command), CanonicalJsonError);
    assert.equal(reads, 0, 'the toJSON descriptor must be inspected without calling its getter');
    assert.equal(submissions, 0);
    assert.equal(storage.values.size, 0);
});

test('the captured POST body hashes to the expected digest', async () => {
    const storage = memory();
    let captured = null;
    const controller = createWorkflowCommandController({
        storage,
        submit: async (_scope, body, options) => {
            captured = {body, actualDigest: await workflowCommandDigest(body),
                expectedDigest: options.expectedDigest};
            return validReceipt(captured.actualDigest);
        },
    });
    await controller.freezeAndSend(scope, createCommand);
    assert.equal(captured.expectedDigest, captured.actualDigest);
    assert.deepEqual(captured.body, createCommand);
});

test('mutating the caller object after the call cannot change the frozen body', async () => {
    const storage = memory();
    let captured = null;
    const controller = createWorkflowCommandController({
        storage,
        submit: async (_scope, body, options) => {
            captured = body;
            return validReceipt(options.expectedDigest);
        },
    });
    const command = {...createCommand, payload: {...createCommand.payload, title: 'original'}};
    const attempt = controller.freezeAndSend(scope, command);
    command.payload.title = 'mutated';
    await attempt;
    assert.equal(captured.payload.title, 'original');
    assert.equal(loadFrozenCommand(storage, scope, createCommand.commandId).body.payload.title, 'original');
});

test('a stored RECEIPT with an empty or schema-invalid receipt is not final evidence', () => {
    const storage = memory();
    const record = {version: 1, scope, commandId: createCommand.commandId,
        commandType: createCommand.type, body: structuredClone(createCommand), bodyDigest: digest,
        status: RECEIPT, receipt: {}, lastAttemptAt: null, lastError: null,
        frozenAt: '2026-11-07T00:00:00Z'};
    storage.setItem(commandStorageKey(scope), JSON.stringify({version: 1,
        commands: {[createCommand.commandId]: record}}));
    const controller = createWorkflowCommandController({storage});
    assert.equal(controller.load(scope, createCommand.commandId), null);
    assert.equal(loadFrozenCommand(storage, scope, createCommand.commandId), null);

    const tampered = {...record, receipt: validReceipt(), bodyCanonical: '{}'};
    storage.setItem(commandStorageKey(scope), JSON.stringify({version: 1,
        commands: {[createCommand.commandId]: tampered}}));
    assert.equal(loadFrozenCommand(storage, scope, createCommand.commandId), null,
        'body canonical text must still describe the stored body');

    const wrongDigest = {...record, receipt: validReceipt(),
        bodyCanonical: canonicalWorkflowJson(record.body),
        bodyDigest: `sha256:${'0'.repeat(64)}`};
    storage.setItem(commandStorageKey(scope), JSON.stringify({version: 1,
        commands: {[createCommand.commandId]: wrongDigest}}));
    assert.equal(loadFrozenCommand(storage, scope, createCommand.commandId), null,
        'the stored digest must be recomputed from the stored body');
});

test('a valid receipt is stored with the original key and body', async () => {
    const storage = memory();
    const calls = [];
    const controller = createWorkflowCommandController({
        storage,
        submit: async (requestedScope, body, options) => {
            calls.push({requestedScope, body, options});
            return validReceipt(options.expectedDigest);
        },
    });
    const record = await controller.freezeAndSend(scope, createCommand);
    assert.equal(record.status, RECEIPT);
    assert.equal(record.commandId, createCommand.commandId);
    assert.equal(record.bodyDigest, digest);
    assert.deepEqual(record.body, createCommand);
    assert.equal(record.receipt.commandId, createCommand.commandId);
    assert.equal(calls.length, 1);
    assert.equal(calls[0].requestedScope.projectId, scope.projectId);
    assert.deepEqual(calls[0].body, createCommand);
    assert.equal(loadFrozenCommand(storage, scope, createCommand.commandId).status, RECEIPT);
    assert.equal(loadPendingCommands(storage, scope).length, 0);
});

test('a lost/unknown answer keeps the frozen key and body but does not auto-replay', async () => {
    const storage = memory();
    let submissions = 0;
    const controller = createWorkflowCommandController({
        storage,
        submit: async () => {
            submissions += 1;
            throw new WorkflowCommandUnknownError('lost', {status: 502, reasonCode: null});
        },
    });
    const record = await controller.freezeAndSend(scope, createCommand);
    assert.equal(record.status, UNKNOWN);
    assert.equal(record.commandId, createCommand.commandId);
    assert.deepEqual(record.body, createCommand);
    assert.equal(record.lastError.status, 502);
    assert.equal(submissions, 1);

    // A second click with the same key is not a silent replay.
    const again = await controller.freezeAndSend(scope, createCommand);
    assert.equal(again.status, UNKNOWN);
    assert.equal(submissions, 1, 'freezeAndSend must not resend an UNKNOWN record');
    assert.equal(loadPendingCommands(storage, scope).length, 1);
});

test('concurrent clicks with the same key merge into one request', async () => {
    const storage = memory();
    const gate = deferred();
    let submissions = 0;
    const controller = createWorkflowCommandController({
        storage,
        submit: async (_scope, _body, options) => {
            submissions += 1;
            await gate.promise;
            return validReceipt(options.expectedDigest);
        },
    });
    const first = controller.freezeAndSend(scope, createCommand);
    const second = controller.freezeAndSend(scope, createCommand);
    for (let i = 0; i < 20 && submissions === 0; i += 1) {
        await new Promise(resolve => setImmediate(resolve));
    }
    assert.equal(submissions, 1, 'the second click joins the in-flight command');
    gate.resolve();
    const [a, b] = await Promise.all([first, second]);
    assert.equal(a.status, RECEIPT);
    assert.equal(b.status, RECEIPT);
    assert.equal(a.commandId, b.commandId);
    assert.equal(submissions, 1);
});

test('the same commandId with different payload is a conflict and sends nothing', async () => {
    const storage = memory();
    let submissions = 0;
    const controller = createWorkflowCommandController({
        storage,
        submit: async (_scope, _body, options) => {
            submissions += 1;
            return validReceipt(options.expectedDigest);
        },
    });
    await controller.freezeAndSend(scope, createCommand);
    const changed = {...createCommand, payload: {...createCommand.payload, title: 'different'}};
    await assert.rejects(() => controller.freezeAndSend(scope, changed), CommandConflictError);
    assert.equal(submissions, 1);
    assert.deepEqual(loadFrozenCommand(storage, scope, createCommand.commandId).body, createCommand);
});

test('reconcile queries the original receipt key and does not create another command', async () => {
    const storage = memory();
    let submissions = 0;
    let reads = 0;
    let failSubmit = true;
    const controller = createWorkflowCommandController({
        storage,
        submit: async (_scope, _body, options) => {
            submissions += 1;
            if (failSubmit) throw new WorkflowCommandUnknownError('unknown', {status: 503});
            return validReceipt(options.expectedDigest);
        },
        readReceipt: async (requestedScope, commandId, expected) => {
            reads += 1;
            assert.equal(requestedScope.projectId, scope.projectId);
            assert.equal(commandId, createCommand.commandId);
            assert.equal(expected.payloadDigest, digest);
            return validReceipt(expected.payloadDigest);
        },
    });
    const unknown = await controller.freezeAndSend(scope, createCommand);
    assert.equal(unknown.status, UNKNOWN);
    const recovered = await controller.reconcile(scope, createCommand.commandId);
    assert.equal(recovered.status, RECEIPT);
    assert.equal(recovered.commandId, createCommand.commandId);
    assert.equal(submissions, 1);
    assert.equal(reads, 1);

    const after = await controller.reconcile(scope, createCommand.commandId);
    assert.equal(after.status, RECEIPT);
    assert.equal(reads, 1, 'a known receipt is monotonic and needs no further read');
});

test('concurrent reconcile calls coalesce to one original-key read and keep the receipt', async () => {
    const storage = memory();
    const gate = deferred();
    let reads = 0;
    const controller = createWorkflowCommandController({
        storage,
        submit: async () => { throw new WorkflowCommandUnknownError('unknown', {status: 502}); },
        readReceipt: async () => {
            reads += 1;
            return gate.promise;
        },
    });
    await controller.freezeAndSend(scope, createCommand);
    const first = controller.reconcile(scope, createCommand.commandId);
    const second = controller.reconcile(scope, createCommand.commandId);
    await settle(2);
    assert.equal(reads, 1, 'same scope/key reconcile is coalesced, not two racing writes');
    gate.resolve(validReceipt());
    const [a, b] = await Promise.all([first, second]);
    assert.equal(a.status, RECEIPT);
    assert.equal(b.status, RECEIPT);
    assert.equal(a.receipt.workflowSeq, b.receipt.workflowSeq);
    await controller.reconcile(scope, createCommand.commandId);
    assert.equal(reads, 1, 'a known receipt is not re-read or downgraded');
});

test('a valid GET survives local storage failure as known evidence, visibly degraded', async () => {
    const values = new Map();
    let failWrites = false;
    const storage = {
        getItem: key => (values.has(key) ? values.get(key) : null),
        setItem: (key, value) => {
            if (failWrites) throw new Error('quota');
            values.set(key, String(value));
        },
        removeItem: key => values.delete(key),
    };
    const controller = createWorkflowCommandController({
        storage,
        submit: async () => { throw new WorkflowCommandUnknownError('unknown', {status: 502}); },
        readReceipt: async () => validReceipt(),
    });
    await controller.freezeAndSend(scope, createCommand);
    failWrites = true;
    const record = await controller.reconcile(scope, createCommand.commandId);
    assert.equal(record.status, RECEIPT);
    assert.equal(record.storageDegraded, true);
    assert.equal(record.receipt.commandId, createCommand.commandId);
});

test('a failed reconcile preserves the original record and never replays', async () => {
    const storage = memory();
    let submissions = 0;
    let reads = 0;
    const controller = createWorkflowCommandController({
        storage,
        submit: async () => {
            submissions += 1;
            throw new WorkflowCommandUnknownError('unknown', {status: 502});
        },
        readReceipt: async () => {
            reads += 1;
            throw new Error('receipt unavailable');
        },
    });
    await controller.freezeAndSend(scope, createCommand);
    const record = await controller.reconcile(scope, createCommand.commandId);
    assert.equal(record.status, UNKNOWN);
    assert.deepEqual(record.body, createCommand);
    assert.equal(submissions, 1);
    assert.equal(reads, 1);
});

test('explicit replay uses the same key and frozen body', async () => {
    const storage = memory();
    const bodies = [];
    let fail = true;
    const controller = createWorkflowCommandController({
        storage,
        submit: async (_scope, body, options) => {
            bodies.push(body);
            if (fail) throw new WorkflowCommandUnknownError('unknown', {status: 504});
            return validReceipt(options.expectedDigest);
        },
    });
    await controller.freezeAndSend(scope, createCommand);
    fail = false;
    const replayed = await controller.replay(scope, createCommand.commandId);
    assert.equal(replayed.status, RECEIPT);
    assert.equal(bodies.length, 2);
    assert.deepEqual(bodies[0], createCommand);
    assert.deepEqual(bodies[1], createCommand, 'explicit replay keeps the original body');
    assert.equal(replayed.commandId, createCommand.commandId);
});

test('a reload restores unresolved records and ownership removal is identity-checked', async () => {
    const storage = memory();
    const controller = createWorkflowCommandController({
        storage,
        submit: async () => { throw new WorkflowCommandUnknownError('unknown', {status: 502}); },
    });
    await controller.freezeAndSend(scope, createCommand);
    const reloaded = createWorkflowCommandController({storage});
    const pending = reloaded.loadPending(scope);
    assert.equal(pending.length, 1);
    assert.equal(pending[0].commandId, createCommand.commandId);
    assert.equal(removeCommandIfOwner(storage, scope, createCommand.commandId, `sha256:${'0'.repeat(64)}`),
        false);
    assert.equal(removeCommandIfOwner(storage, scope, createCommand.commandId, digest), true);
    assert.equal(loadFrozenCommand(storage, scope, createCommand.commandId), null);
    assert.equal(Object.keys(storage.values).some(key => key.startsWith(COMMAND_STORAGE_PREFIX)), false);
});
