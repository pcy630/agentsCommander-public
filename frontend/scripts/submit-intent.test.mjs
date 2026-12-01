import test from 'node:test';
import assert from 'node:assert/strict';
import {
    ACCEPTED, PENDING, clearPending, createIntent, loadPending, markAccepted, savePending,
} from '../src/app/submit-intent.mjs';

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

const body = () => ({text: '把登录页的按钮改成主色', execution: {approvalMode: 'on-request'}});

test('lostResponseRetriesOriginalIntent', async () => {
    const storage = memory();
    const draft = body();
    const intent = createIntent('conversation-1', draft, 'key-1');
    savePending(storage, intent);

    // The server committed the run, then the response was lost. The page retries the frozen request.
    const attempt = async () => { throw new Error('network down'); };
    await assert.rejects(attempt);

    const retried = loadPending(storage, 'conversation-1');
    assert.equal(retried.key, 'key-1', 'a retry reuses the key the server may already have seen');
    assert.deepEqual(retried.body, {text: '把登录页的按钮改成主色', execution: {approvalMode: 'on-request'}},
        'the body is the frozen one, not whatever the composer says now');

    // Editing the message must not rewrite what the pending retry would send.
    draft.execution.approvalMode = 'full-access';
    draft.text = 'something else';
    assert.deepEqual(loadPending(storage, 'conversation-1').body,
        {text: '把登录页的按钮改成主色', execution: {approvalMode: 'on-request'}});
});

test('reloadRestoresPendingIntent', () => {
    const first = memory();
    savePending(first, createIntent('conversation-1', body(), 'key-1'));

    // A reload keeps sessionStorage but loses every in-memory reference to the intent.
    const afterReload = memory(Object.fromEntries(first.values));
    const restored = loadPending(afterReload, 'conversation-1');
    assert.equal(restored.key, 'key-1');
    assert.equal(restored.status, PENDING);
    assert.equal(restored.body.text, '把登录页的按钮改成主色');
    assert.equal(loadPending(afterReload, 'conversation-2'), null, 'another conversation has no pending intent');
});

test('acceptedThenRefreshFailureDoesNotResubmit', () => {
    const storage = memory();
    const intent = createIntent('conversation-1', body(), 'key-1');
    savePending(storage, intent);

    // The submit returned 202; the snapshot refresh right after it failed. That is a read problem.
    const accepted = markAccepted(intent, {runId: 'run-1', admissionSeq: 4});
    assert.equal(accepted.status, ACCEPTED);
    assert.deepEqual(accepted.receipt, {runId: 'run-1', admissionSeq: 4});

    // The page clears the slot as soon as the 202 arrives, before it reads the snapshot, so a refresh
    // that fails afterwards has nothing left to retry.
    savePending(storage, accepted);
    clearPending(storage, 'conversation-1');
    assert.equal(loadPending(storage, 'conversation-1'), null);
    assert.equal(storage.values.size, 0, 'an accepted intent leaves no retry slot behind');
});

test('editedBodyRequiresNewIntent', () => {
    const storage = memory();
    const first = createIntent('conversation-1', body(), 'key-1');
    savePending(storage, first);

    // The user edits the text and sends again while the first one is still unconfirmed: a new intent,
    // a new key, and it replaces the retry slot instead of retrying the old words.
    const second = createIntent('conversation-1', {...body(), text: '改个说法'}, 'key-2');
    savePending(storage, second);
    assert.equal(loadPending(storage, 'conversation-1').key, 'key-2');
    assert.equal(loadPending(storage, 'conversation-1').body.text, '改个说法');

    // An explicit execution change is also a different request, so it must carry its own key.
    const third = createIntent('conversation-1', {...body(), execution: {approvalMode: 'read-only'}}, 'key-3');
    savePending(storage, third);
    assert.equal(loadPending(storage, 'conversation-1').key, 'key-3');
    assert.deepEqual(loadPending(storage, 'conversation-1').body.execution, {approvalMode: 'read-only'});
});

test('a broken entry is forgotten instead of being sent', () => {
    const storage = memory({'am.submit-intent.conversation-1': '{"conversationId":"conversation-1"'});
    assert.equal(loadPending(storage, 'conversation-1'), null);
    assert.equal(storage.values.size, 0);
});

/** Two ready attachments as the tray froze them: ids in the order the person chose, metadata for the line. */
const attached = () => [
    {attachmentId: 'att-1', fileName: 'shot.png', sizeBytes: 900, mime: 'image/png', kind: 'image'},
    {attachmentId: 'att-2', fileName: 'src.zip', sizeBytes: 2048, mime: 'application/zip', kind: 'archive'},
];

test('attachment ids are frozen in the chosen order', () => {
    const picked = attached();
    const intent = createIntent('conversation-1',
        {text: '看看这两份', execution: {}, attachments: picked}, 'key-1');

    // The tray is a live array in the page; the intent must hold its own copy, in its own order.
    picked.reverse();
    picked.push({attachmentId: 'att-3', fileName: 'late.txt', sizeBytes: 1, mime: 'text/plain', kind: 'file'});
    assert.deepEqual(intent.body.attachments.map(attachment => attachment.attachmentId), ['att-1', 'att-2']);
    assert.ok(Object.isFrozen(intent.body.attachments), 'the list a retry would send cannot be edited');
    assert.ok(Object.isFrozen(intent.body.attachments[0]));
});

test('a reload restores the same attachment ids in the same order', () => {
    const first = memory();
    savePending(first, createIntent('conversation-1',
        {text: '看看这两份', execution: {}, attachments: attached()}, 'key-1'));

    const afterReload = memory(Object.fromEntries(first.values));
    const restored = loadPending(afterReload, 'conversation-1');
    assert.deepEqual(restored.body.attachments.map(attachment => attachment.attachmentId), ['att-1', 'att-2']);
    assert.equal(restored.body.attachments[1].fileName, 'src.zip', 'the pending line can still name the file');
});

test('a message may be attachments only', () => {
    const storage = memory();
    savePending(storage, createIntent('conversation-1',
        {text: '', execution: {}, attachments: attached()}, 'key-1'));
    const restored = loadPending(storage, 'conversation-1');
    assert.equal(restored.body.text, '', 'an empty body is legal when files carry the message');
    assert.equal(restored.body.attachments.length, 2);
});

test('a message with no files keeps the body it always had', () => {
    const storage = memory();
    savePending(storage, createIntent('conversation-1', body(), 'key-1'));
    const restored = loadPending(storage, 'conversation-1');
    assert.equal('attachments' in restored.body, false,
        'an intent written before attachments existed is replayed byte for byte');
});

test('an empty attachment list is valid and stays empty', () => {
    const storage = memory();
    savePending(storage, createIntent('conversation-1', {...body(), attachments: []}, 'key-1'));
    assert.deepEqual(loadPending(storage, 'conversation-1').body.attachments, []);
});

test('a list that is not a list is forgotten instead of being replayed', () => {
    const storage = memory();
    savePending(storage, createIntent('conversation-1',
        {text: '看看', execution: {}, attachments: attached()}, 'key-1'));
    const raw = JSON.parse(storage.values.get('am.submit-intent.conversation-1'));
    raw.body.attachments = 'att-1';
    storage.setItem('am.submit-intent.conversation-1', JSON.stringify(raw));
    assert.equal(loadPending(storage, 'conversation-1'), null);
    assert.equal(storage.values.size, 0);
});

test('an attachment without an id cannot be replayed', () => {
    const storage = memory();
    savePending(storage, createIntent('conversation-1',
        {text: '看看', execution: {}, attachments: attached()}, 'key-1'));
    const raw = JSON.parse(storage.values.get('am.submit-intent.conversation-1'));
    raw.body.attachments = [{fileName: 'lost.png', sizeBytes: 1, mime: 'image/png', kind: 'image'}];
    storage.setItem('am.submit-intent.conversation-1', JSON.stringify(raw));
    assert.equal(loadPending(storage, 'conversation-1'), null);
});
