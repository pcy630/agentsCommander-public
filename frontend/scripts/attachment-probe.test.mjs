import test from 'node:test';
import assert from 'node:assert/strict';
import {
    applyProbe, createProbeGuard, loadDrafts, probedDraft, readyIds, saveDrafts,
} from '../src/app/attachment-draft.mjs';
import {readAttachment} from '../src/api/core.ts';

/** One fixed clock: an expiry decision has to be reproducible, not wall-clock dependent. */
const NOW = 1_700_000_000_000;
const HOUR = 60 * 60 * 1000;
const iso = milliseconds => new Date(milliseconds).toISOString();

/** sessionStorage is a map of strings; the module never touches a browser. */
function memory(seed = {}) {
    const values = new Map(Object.entries(seed));
    return {
        values,
        getItem: key => (values.has(key) ? values.get(key) : null),
        setItem: (key, value) => values.set(key, String(value)),
        removeItem: key => values.delete(key),
    };
}

/** A ready card as the page holds it. */
const ready = (attachmentId, overrides = {}) => ({
    key: `upload-${attachmentId}`,
    name: `${attachmentId}.txt`,
    size: 120,
    kind: 'file',
    status: 'ready',
    progress: 1,
    attachmentId,
    error: null,
    contentType: 'text/plain',
    ...overrides,
});

/** The contract's `AttachmentView`, one field at a time overridable. */
const view = (overrides = {}) => ({
    attachmentId: 'att-1',
    fileName: 'att-1.txt',
    kind: 'file',
    mime: 'text/plain',
    sizeBytes: 120,
    sha256: 'a'.repeat(64),
    status: 'READY',
    expiresAt: iso(NOW + HOUR),
    ...overrides,
});

const ids = drafts => drafts.map(draft => draft.attachmentId);

test('a confirmed draft keeps its card, corrected from the server’s own metadata', () => {
    const local = ready('att-1', {name: 'old-name.txt', size: 120, kind: 'file', contentType: 'text/plain'});
    const other = ready('att-2');
    const tray = [local, other];

    const next = applyProbe(tray, local, {
        ok: true,
        attachment: view({fileName: 'server-name.png', sizeBytes: 2048, kind: 'image', mime: 'image/png'}),
    }, {now: NOW});

    assert.notEqual(next, tray, 'a correction is a new list, so React sees the change');
    assert.deepEqual(next[0], {
        ...local, name: 'server-name.png', size: 2048, kind: 'image', contentType: 'image/png',
    });
    assert.equal(next[1], other, 'the other cards are not rebuilt');
    assert.equal(local.name, 'old-name.txt', 'the tray given to the function is not mutated');
    assert.deepEqual(readyIds(next), ['att-1', 'att-2'], 'a corrected card is still sendable in place');

    // The server already agrees with the card: no new array, so no needless state/storage write.
    assert.equal(applyProbe(tray, local, {ok: true, attachment: view({fileName: 'old-name.txt'})},
        {now: NOW}), tray);
});

test('a draft the server no longer has leaves the tray and the stored slot', () => {
    const storage = memory();
    saveDrafts(storage, 'conversation-1', [ready('att-1'), ready('att-2')], {now: NOW});
    const restored = loadDrafts(storage, 'conversation-1', {now: NOW});

    const gone = applyProbe(restored, restored[0], {ok: false, cause: {status: 404, code: 'NOT_FOUND'}});
    assert.deepEqual(ids(gone), ['att-2'], 'a 404 is proof the stored draft is gone, not a transient failure');
    assert.equal(saveDrafts(storage, 'conversation-1', gone, {now: NOW + 1000}), true,
        'the slot is rewritten from the tray the page now shows');
    assert.deepEqual(ids(loadDrafts(storage, 'conversation-1', {now: NOW + 1000})), ['att-2'],
        'the missing card does not come back on the next reload');

    const empty = applyProbe(gone, gone[0], {ok: false, cause: {status: 410}});
    assert.deepEqual(empty, [], '410 is the same verdict');
    saveDrafts(storage, 'conversation-1', empty, {now: NOW + 2000});
    assert.equal(storage.values.size, 0, 'the last card leaving clears the slot entirely');
    assert.deepEqual(loadDrafts(storage, 'conversation-1', {now: NOW + 2000}), []);
});

test('a read that proves nothing keeps the card for the next restore', () => {
    const tray = [ready('att-1')];
    for (const cause of [
        {status: 0, code: 'NETWORK_ERROR'},
        {status: 503, code: 'RUNTIME_UNAVAILABLE'},
        {status: 401},
        new TypeError('Failed to fetch'),
        undefined,
    ]) {
        assert.equal(applyProbe(tray, tray[0], {ok: false, cause}), tray,
            `a failure without a "gone" status keeps the card: ${String(cause?.status ?? cause)}`);
    }
    assert.equal(applyProbe(tray, tray[0], {ok: true, attachment: null}), tray,
        'a 2xx without the record proves nothing, so it cannot delete the card either');
});

test('a deleted or expired draft is not offered as a sendable card', () => {
    const tray = [ready('att-1'), ready('att-2')];
    assert.deepEqual(ids(applyProbe(tray, tray[0], {ok: true, attachment: view({status: 'DELETED'})},
        {now: NOW})), ['att-2'], 'a DELETED row is gone whatever the slot remembered');

    assert.deepEqual(ids(applyProbe(tray, tray[0], {ok: true, attachment: view({expiresAt: iso(NOW)})},
        {now: NOW})), ['att-2'], 'an expired draft has already been collected');

    assert.equal(probedDraft(tray[0], view({expiresAt: iso(NOW + 1)}), {now: NOW})?.name, 'att-1.txt',
        'one millisecond before the deadline is still a draft');
});

test('a late answer is discarded instead of editing the tray that moved on', () => {
    const card = ready('att-1');
    const separate = [ready('att-2')];
    assert.equal(applyProbe(separate, card, {ok: true, attachment: view()}, {now: NOW}), separate,
        'the card the read was about is no longer in the tray');

    const replaced = [ready('att-9', {key: card.key})];
    assert.equal(applyProbe(replaced, card, {ok: false, cause: {status: 404}}), replaced,
        'the same key under another server id is a different card');

    const guard = createProbeGuard();
    guard.enter('conversation-1');
    const ticket = guard.begin();
    assert.equal(guard.accepts(ticket), true);

    guard.enter('conversation-1');
    assert.equal(guard.accepts(ticket), true,
        'StrictMode re-entering the same conversation must not void the reads it started');
    guard.enter('conversation-2');
    assert.equal(guard.accepts(ticket), false,
        'an answer issued for another conversation may not write this one’s tray');
    guard.enter('conversation-1');
    assert.equal(guard.accepts(ticket), false, 'coming back is still a new generation');
});

/** Replaces the one global the client uses, recording the exact request it was given. */
function stubFetch(answer) {
    const calls = [];
    const original = globalThis.fetch;
    globalThis.fetch = async (url, init) => {
        calls.push({url, init});
        return answer();
    };
    return {calls, restore: () => {globalThis.fetch = original;}};
}

test('readAttachment reads the contract route and returns the generated view', async () => {
    const body = view();
    const stub = stubFetch(() => new Response(JSON.stringify(body),
        {status: 200, headers: {'Content-Type': 'application/json'}}));
    try {
        const signal = new AbortController().signal;
        assert.deepEqual(await readAttachment('conversation/1', 'attachment 1', signal), body);
        assert.equal(stub.calls.length, 1);
        assert.equal(stub.calls[0].url,
            '/api/conversations/conversation%2F1/attachments/attachment%201',
            'both path segments are encoded, so an id can never select another route');
        assert.equal(stub.calls[0].init.method, 'GET');
        assert.equal(stub.calls[0].init.credentials, 'same-origin');
        assert.equal(stub.calls[0].init.signal, signal, 'the caller’s abort signal travels');
        assert.equal(stub.calls[0].init.body, undefined, 'a read carries no body');
        assert.equal(stub.calls[0].init.headers['X-CSRF-Token'], undefined,
            'a read is not a write, so it carries no CSRF token');
    } finally {
        stub.restore();
    }
});

test('readAttachment keeps the status of a missing or failing attachment', async () => {
    const missing = stubFetch(() => new Response(JSON.stringify({code: 'NOT_FOUND'}),
        {status: 404, headers: {'Content-Type': 'application/json'}}));
    try {
        await assert.rejects(() => readAttachment('conversation-1', 'att-1'), error => {
            assert.equal(error.name, 'HttpError');
            assert.equal(error.status, 404);
            assert.equal(error.code, 'NOT_FOUND');
            return true;
        });
    } finally {
        missing.restore();
    }

    const broken = stubFetch(() => new Response('<html>bad gateway</html>', {status: 503}));
    try {
        await assert.rejects(() => readAttachment('conversation-1', 'att-1'), error => error.status === 503);
    } finally {
        broken.restore();
    }
});
