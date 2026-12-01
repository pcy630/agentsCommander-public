import test from 'node:test';
import assert from 'node:assert/strict';
import {
    FAILED, STARTED, clearImportIntent, createImportIntent, loadImportIntent, markFailed, markStarted,
    retryRequest, saveImportIntent, startRequest,
} from '../src/app/import-intent.mjs';

/** sessionStorage is a map of strings; the module never touches the DOM itself. */
function memory(seed = {}) {
    const values = new Map(Object.entries(seed));
    return {
        values,
        getItem: key => (values.has(key) ? values.get(key) : null),
        setItem: (key, value) => values.set(key, String(value)),
        removeItem: key => values.delete(key),
    };
}

const body = () => ({url: 'https://git.example.com/acme/app.git', branch: 'main', name: 'app',
    providerId: 'codex'});

/** The operation as GET /api/import-operations/{id} answers it, reduced to what this module reads. */
const operation = (stage, extra = {}) => ({operationId: 'operation-1', stage, ...extra});

test('lostImportResponseReusesKey', async () => {
    const storage = memory();
    const draft = body();
    saveImportIntent(storage, createImportIntent(draft, 'import-key-1'));

    // The server may have admitted the import, then the response was lost on the way back. The page
    // retries the request it froze, with the key the server may already have seen.
    const attempt = async () => { throw new Error('network down'); };
    await assert.rejects(attempt);

    const restored = loadImportIntent(storage);
    assert.equal(restored.key, 'import-key-1', 'a retry reuses the key the server may already have seen');
    assert.equal(restored.operationId, null, 'nothing was confirmed, so there is no operation to poll yet');
    assert.deepEqual(restored.body, {url: 'https://git.example.com/acme/app.git', branch: 'main',
        name: 'app', providerId: 'codex'}, 'the body is the frozen one, not whatever the form says now');
    assert.deepEqual(startRequest(restored), {key: 'import-key-1', body: restored.body},
        'the only thing a lost response may send again is the same key and body');

    // Editing the form afterwards must not rewrite what the pending retry would send.
    draft.url = 'https://git.example.com/acme/other.git';
    draft.providerId = 'acp';
    assert.deepEqual(loadImportIntent(storage).body, {url: 'https://git.example.com/acme/app.git',
        branch: 'main', name: 'app', providerId: 'codex'});
    assert.equal(Object.isFrozen(loadImportIntent(storage).body), true,
        'a loaded body is frozen too, so a caller cannot mutate the stored request');
});

test('reloadRestoresFailedOperation', () => {
    const first = memory();
    saveImportIntent(first, markStarted(createImportIntent(body(), 'import-key-1'), operation('CLONING')));

    // A reload keeps sessionStorage but loses every in-memory reference: the operation id is the only
    // way back to the server's record, so the page continues with GET instead of cloning again.
    const afterReload = memory(Object.fromEntries(first.values));
    const running = loadImportIntent(afterReload);
    assert.equal(running.operationId, 'operation-1');
    assert.equal(running.status, STARTED);
    assert.equal(running.key, 'import-key-1');
    assert.equal(startRequest(running), null, 'an admitted import is never sent through start again');

    // The next poll says the operation failed. The failure stays attached to the same operation.
    saveImportIntent(afterReload, markFailed(running, operation('FAILED', {failureCode: 'REGISTRATION_FAILED',
        failureDetail: 'provider rejected the project'})));
    const failed = loadImportIntent(memory(Object.fromEntries(afterReload.values)));
    assert.equal(failed.status, FAILED);
    assert.equal(failed.operationId, 'operation-1', 'a failed operation is resumed by id, not by a new start');
    assert.equal(failed.key, 'import-key-1');
    assert.deepEqual(retryRequest(failed), {operationId: 'operation-1'});
});

test('retryDoesNotCloneCompletedDirectory', () => {
    const storage = memory();
    const admitted = markStarted(createImportIntent(body(), 'import-key-1'), operation('CLONING'));
    saveImportIntent(storage, markFailed(admitted, operation('FAILED', {
        failureCode: 'REGISTRATION_FAILED'})));

    const failed = loadImportIntent(storage);
    assert.equal(startRequest(failed), null,
        'an operation id means the import was admitted: retrying must not start a second clone');
    assert.deepEqual(retryRequest(failed), {operationId: 'operation-1'},
        'the retry path carries the operation id and nothing a start would need');
    assert.equal(storage.values.size, 1, 'a failed import keeps exactly one stored intent');
    assert.equal(loadImportIntent(storage).key, 'import-key-1', 'a retry invents no second key');

    // Retrying and failing again is still the same operation and the same key.
    saveImportIntent(storage, markFailed(failed, operation('FAILED', {failureCode: 'CLONE_FAILED'})));
    assert.equal(loadImportIntent(storage).key, 'import-key-1');
    assert.equal(loadImportIntent(storage).operationId, 'operation-1');

    // Only "start a new import" clears the slot and gets a fresh key.
    clearImportIntent(storage);
    assert.equal(loadImportIntent(storage), null, 'a new import starts from an empty slot');
    const fresh = createImportIntent(body(), 'import-key-2');
    saveImportIntent(storage, fresh);
    assert.deepEqual(loadImportIntent(storage), fresh);
    assert.notEqual(loadImportIntent(storage).key, 'import-key-1',
        'a new import is a new request, so it needs a key the server has not seen');
    assert.equal(startRequest(loadImportIntent(storage)).key, 'import-key-2');
});

test('registeredImportLeavesNoRetrySlot', () => {
    const storage = memory();
    saveImportIntent(storage, markStarted(createImportIntent(body(), 'import-key-1'), operation('CLONING')));

    // REGISTERED is final: a refresh that fails afterwards is a read problem, not a reason to import again.
    clearImportIntent(storage);
    assert.equal(loadImportIntent(storage), null);
    assert.equal(storage.values.size, 0, 'an accepted import leaves no retry slot behind');
});

test('brokenEntriesAreForgottenInsteadOfBeingSent', () => {
    const key = 'am.import-intent';
    const broken = [
        '{"key":"import-key-1"',
        'null',
        JSON.stringify({key: '', body: body(), operationId: null, status: 'PENDING'}),
        JSON.stringify({key: 'import-key-1', body: {url: '', providerId: 'codex'}, operationId: null,
            status: 'PENDING'}),
        JSON.stringify({key: 'import-key-1', body: body(), operationId: null, status: 'STARTED'}),
        JSON.stringify({key: 'import-key-1', body: body(), operationId: 'operation-1', status: 'UNKNOWN'}),
    ];

    for (const raw of broken) {
        const storage = memory({[key]: raw});
        assert.equal(loadImportIntent(storage), null, `a broken entry is not an intent: ${raw}`);
        assert.equal(storage.values.size, 0, 'the broken entry is removed instead of lying around');
    }
});
