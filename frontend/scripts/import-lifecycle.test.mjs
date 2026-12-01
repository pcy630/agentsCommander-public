import test from 'node:test';
import assert from 'node:assert/strict';
import {
    createImportIntent, createImportLifecycle, loadImportIntent, markStarted, saveImportIntent,
} from '../src/app/import-intent.mjs';

/**
 * The lifecycle AddProject drives: one generation per mounted panel, one poll chain, one session slot.
 *
 * <p>The two defects these tests pin down are ordering defects, so they need the promises and the timer
 * to be controllable; everything else — the generation gate, the persisted intent, the poll chain — is the
 * production implementation, not a copy of it.
 */

function memory(seed = {}) {
    const values = new Map(Object.entries(seed));
    return {
        values,
        getItem: key => (values.has(key) ? values.get(key) : null),
        setItem: (key, value) => values.set(key, String(value)),
        removeItem: key => values.delete(key),
    };
}

/** setTimeout/clearTimeout that only fire when the test says so. */
function clock() {
    let sequence = 0;
    const timers = new Map();
    return {
        schedule(tick, delay) {
            const id = ++sequence;
            timers.set(id, {tick, delay});
            return id;
        },
        cancel(id) { timers.delete(id); },
        pending: () => timers.size,
        fire() {
            const due = [...timers.values()];
            timers.clear();
            for (const entry of due) entry.tick();
            return due.length;
        },
    };
}

/** Lets every promise callback queued by a fired tick run. */
const flush = () => new Promise(resolve => setImmediate(resolve));

const body = path => ({url: `https://git.example.com/acme/${path}.git`, providerId: 'codex'});

/** The operation as GET /api/import-operations/{id} answers it, reduced to what the lifecycle reads. */
const operation = (stage, operationId = 'operation-1') => ({operationId, stage});

function lifecycle(storage, ticker, read, onOperation = () => {}) {
    return createImportLifecycle({
        storage,
        read,
        interval: 1200,
        schedule: ticker.schedule,
        cancel: ticker.cancel,
        onOperation,
        onError: error => { throw error; },
    });
}

test('lateAnswerFromAClosedImportDoesNotReplaceTheIntentOpenedAfterIt', async () => {
    const storage = memory();
    const ticker = clock();
    const read = async () => operation('CLONING');

    // Panel A: the user submits and the answer has not arrived yet.
    const panelA = lifecycle(storage, ticker, read);
    const intentA = createImportIntent(body('a'), 'import-key-a');
    assert.equal(panelA.remember(intentA), true);

    // The user closes A and opens B, which freezes its own request in the same session slot.
    panelA.close();
    const panelB = lifecycle(storage, ticker, read);
    const intentB = createImportIntent(body('b'), 'import-key-b');
    assert.equal(panelB.remember(intentB), true);
    assert.equal(loadImportIntent(storage).key, 'import-key-b');

    // A's admission answer finally arrives. It is an answer to a request the user replaced.
    const admittedA = markStarted(intentA, {operationId: 'operation-a'});
    assert.equal(panelA.remember(admittedA), false,
        'a late answer from a closed panel must not overwrite the current intent');
    assert.equal(panelA.follow('operation-a'), false, 'and it must not start polling over panel B');
    assert.equal(ticker.pending(), 0, 'no poll chain was armed for the closed panel');

    assert.equal(loadImportIntent(storage).key, 'import-key-b', 'B is still what the session would resume');
    assert.equal(loadImportIntent(storage).operationId, null, 'B has not been admitted, so it has no operation');
    assert.equal(panelB.owns(), true);
    // B's own answer is written: the gate rejects the stale panel, not every second write.
    assert.equal(panelB.remember(markStarted(intentB, {operationId: 'operation-b'})), true);
    assert.equal(loadImportIntent(storage).operationId, 'operation-b');
});

test('secondSetupResumesThePollingTheCleanupCancelled', async () => {
    const storage = memory();
    saveImportIntent(storage, markStarted(createImportIntent(body('a'), 'import-key-a'),
        operation('CLONING')));
    const ticker = clock();
    const seen = [];
    let reads = 0;
    const read = async () => { reads += 1; return operation('REGISTERED'); };

    // Setup #1 of a StrictMode mount: the stored operation is resumed and a tick is armed.
    const first = lifecycle(storage, ticker, read, next => seen.push(next));
    assert.equal(first.resume(), true);
    assert.equal(ticker.pending(), 1, 'resuming an unfinished operation schedules the next poll');

    // StrictMode cleanup, then setup #2. The cleanup cancels the tick; the second setup has to rebuild it.
    first.close();
    assert.equal(ticker.pending(), 0, 'cleanup cancels the pending poll');
    assert.equal(first.owns(), false, 'cleanup invalidates the generation it belonged to');

    const second = lifecycle(storage, ticker, read, next => seen.push(next));
    assert.equal(second.resume(), true, 'the second setup resumes the stored operation again');
    assert.equal(ticker.pending(), 1, 'the poll chain is rebuilt, not only the intent');

    ticker.fire();
    await flush();
    assert.equal(reads, 1, 'exactly one poll ran: the cancelled one and the rebuilt one are not duplicates');
    assert.deepEqual(seen.map(item => item.stage), ['REGISTERED'],
        'the answer is delivered to the live generation');
    assert.equal(ticker.pending(), 0, 'a terminal stage does not schedule another tick by itself');
});

test('anAnswerForAReplacedOperationIsDropped', async () => {
    const storage = memory();
    const ticker = clock();
    const releases = [];
    const seen = [];
    const read = () => new Promise(resolve => releases.push(resolve));

    const panel = lifecycle(storage, ticker, read, next => seen.push(next));
    panel.follow('operation-1');
    ticker.fire(); // the read for operation-1 is now in flight

    // The panel moved on (a retry, or a new import) before the answer came back.
    panel.follow('operation-2');
    releases[0](operation('FAILED', 'operation-1'));
    await flush();
    assert.deepEqual(seen, [], 'a poll answer is applied only to the operation the panel is following');

    ticker.fire();
    releases[1](operation('CLONING', 'operation-2'));
    await flush();
    assert.deepEqual(seen.map(item => item.operationId), ['operation-2']);
});
