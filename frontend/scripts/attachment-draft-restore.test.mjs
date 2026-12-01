import test from 'node:test';
import assert from 'node:assert/strict';
import {
    DRAFT_TTL_SECONDS, canSend, clearDrafts, draftEntry, loadDrafts, mergeDrafts, readyIds, removeDraft,
    restoreDrafts, saveDrafts,
} from '../src/app/attachment-draft.mjs';

/** One fixed clock for every test: an expiry decision has to be reproducible, not wall-clock dependent. */
const NOW = 1_700_000_000_000;
const SECOND = 1000;
const HOUR = 60 * 60 * SECOND;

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

/** A ready card as the page holds it: the five fields below are the only ones storage may keep. */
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

/** A card whose bytes never reached the server: it has no id and cannot be restored. */
const uploading = (key, overrides = {}) => ({
    key,
    name: `${key}.txt`,
    size: 300,
    kind: 'file',
    status: 'uploading',
    progress: 0.4,
    attachmentId: null,
    error: null,
    contentType: 'text/plain',
    ...overrides,
});

/** The stored key of one conversation, spelled out so a test proves where the slot lives. */
const slot = conversationId => `am.attachment-draft.${conversationId}`;

test('storage keeps the five metadata fields and nothing that could be bytes', () => {
    const untouched = new Blob(['PNG'], {type: 'image/png'});
    const entry = draftEntry([
        ready('att-1', {
            name: 'shot.png',
            size: 900,
            kind: 'image',
            contentType: 'image/png',
            // Everything a page might hold for an upload. None of it may reach storage.
            file: new Blob(['PNG'], {type: 'image/png'}),
            blob: untouched,
            bytes: new Uint8Array([137, 80, 78, 71]),
            objectUrl: 'blob:http://localhost:3080/9f8e7d',
            preview: 'data:image/png;base64,iVBORw0KGgo=',
        }),
    ], {conversationId: 'conversation-1', now: NOW});

    assert.deepEqual(entry.drafts, [{
        attachmentId: 'att-1', name: 'shot.png', sizeBytes: 900, kind: 'image', contentType: 'image/png',
    }]);
    assert.deepEqual(Object.keys(entry).sort(),
        ['conversationId', 'drafts', 'expiresAt', 'savedAt', 'version']);
    assert.deepEqual(Object.keys(entry.drafts[0]).sort(),
        ['attachmentId', 'contentType', 'kind', 'name', 'sizeBytes']);

    const raw = JSON.stringify(entry);
    assert.equal(raw.includes('blob:'), false, 'an object URL is page state, never stored');
    assert.equal(raw.includes('data:'), false, 'a data URL is bytes in another costume');
    assert.equal(raw.includes('base64'), false);
    assert.equal(raw.includes('iVBORw0KGgo='), false);
    assert.equal(raw.includes('"bytes"'), false);
});

test('an upload in flight or a failure is not remembered at all', () => {
    const entry = draftEntry([
        uploading('live'),
        ready('att-1'),
        ready('att-2', {status: 'failed', attachmentId: null, error: '网络中断'}),
    ], {conversationId: 'conversation-1', now: NOW});
    assert.deepEqual(entry.drafts.map(item => item.attachmentId), ['att-1'],
        'only a card the server could still honour is stored');

    assert.equal(draftEntry([uploading('live')], {conversationId: 'conversation-1', now: NOW}), null,
        'nothing ready means nothing to write');
    assert.equal(draftEntry([ready('att-1')], {conversationId: '', now: NOW}), null,
        'a slot without a conversation would be shared by every conversation');
});

test('a reload restores the same ready cards, in the same order', () => {
    const first = memory();
    saveDrafts(first, 'conversation-1', [
        ready('att-1'),
        uploading('still-running'),
        ready('att-2', {name: 'shot.png', size: 2048, kind: 'image', contentType: 'image/png'}),
    ], {now: NOW});

    // A reload keeps sessionStorage and loses every in-memory card, key and file reference.
    const afterReload = memory(Object.fromEntries(first.values));
    assert.deepEqual(loadDrafts(afterReload, 'conversation-1', {now: NOW + SECOND}), [
        {
            key: 'restored:att-1', name: 'att-1.txt', size: 120, kind: 'file', status: 'ready',
            progress: 1, attachmentId: 'att-1', error: null, contentType: 'text/plain',
        },
        {
            key: 'restored:att-2', name: 'shot.png', size: 2048, kind: 'image', status: 'ready',
            progress: 1, attachmentId: 'att-2', error: null, contentType: 'image/png',
        },
    ]);
});

test('a slot older than the draft lifetime is ignored and forgotten', () => {
    const storage = memory();
    saveDrafts(storage, 'conversation-1', [ready('att-1')], {now: NOW, ttlSeconds: 3600});

    assert.equal(loadDrafts(storage, 'conversation-1', {now: NOW + 3599 * SECOND, ttlSeconds: 3600}).length, 1,
        'one second before the deadline the draft is still offerable');
    assert.deepEqual(loadDrafts(storage, 'conversation-1', {now: NOW + 3600 * SECOND, ttlSeconds: 3600}), [],
        'the server collects an expired draft; a card for it would only fail at send time');
    assert.equal(storage.values.size, 0, 'an expired slot is not left behind');
});

test('the fallback lifetime is the design’s 24 hours when the policy was never read', () => {
    assert.equal(DRAFT_TTL_SECONDS, 24 * 60 * 60);
    const storage = memory();
    saveDrafts(storage, 'conversation-1', [ready('att-1')], {now: NOW});

    assert.equal(loadDrafts(storage, 'conversation-1', {now: NOW + 23 * HOUR}).length, 1);
    assert.deepEqual(loadDrafts(storage, 'conversation-1', {now: NOW + 25 * HOUR}), []);
});

test('a slot stamped in the future is not trusted', () => {
    const raw = draftEntry([ready('att-1')], {conversationId: 'conversation-1', now: NOW + HOUR});
    const storage = memory({[slot('conversation-1')]: JSON.stringify(raw)});
    assert.deepEqual(loadDrafts(storage, 'conversation-1', {now: NOW}), [],
        'a clock that moved backwards must not keep a stale card forever');
    assert.equal(storage.values.size, 0);
});

test('a truncated or foreign slot is forgotten instead of restored', () => {
    const truncated = memory({[slot('conversation-1')]: '{"version":1,"conversationId":'});
    assert.deepEqual(loadDrafts(truncated, 'conversation-1', {now: NOW}), []);
    assert.equal(truncated.values.size, 0, 'half an entry is not an entry');

    const foreign = memory();
    saveDrafts(foreign, 'conversation-1', [ready('att-1')], {now: NOW});
    // The slot's own conversation is the authority: a value copied under another key is not that tray.
    foreign.setItem(slot('conversation-2'), foreign.values.get(slot('conversation-1')));
    assert.deepEqual(loadDrafts(foreign, 'conversation-2', {now: NOW}), []);
    assert.equal(foreign.values.has(slot('conversation-1')), true, 'the real slot is untouched');
});

test('an unknown version is discarded rather than guessed at', () => {
    const entry = draftEntry([ready('att-1')], {conversationId: 'conversation-1', now: NOW});
    const storage = memory({[slot('conversation-1')]: JSON.stringify({...entry, version: 99})});
    assert.deepEqual(loadDrafts(storage, 'conversation-1', {now: NOW}), []);
    assert.equal(storage.values.size, 0);
});

test('one broken item is dropped on its own, not the whole tray with it', () => {
    const entry = draftEntry([ready('att-1')], {conversationId: 'conversation-1', now: NOW});
    const storage = memory({[slot('conversation-1')]: JSON.stringify({
        ...entry,
        drafts: [
            entry.drafts[0],
            {name: 'no-id.txt', sizeBytes: 1},                        // no attachment id
            {attachmentId: 'att-3', name: '', sizeBytes: 1},          // no name to show
            {attachmentId: 'att-4', name: 'negative.txt', sizeBytes: -5},
            {attachmentId: 'att-5', name: 'nan.txt', sizeBytes: 'x'}, // no size
            {attachmentId: 'att-6', name: 'no-size.txt'},
            {attachmentId: 'att-7', name: 'odd.json', sizeBytes: 2, kind: 'strange', contentType: 42},
        ],
    })});

    assert.deepEqual(loadDrafts(storage, 'conversation-1', {now: NOW}).map(draft => draft.attachmentId),
        ['att-1', 'att-7']);
    const restored = loadDrafts(storage, 'conversation-1', {now: NOW});
    assert.equal(restored[1].kind, 'file', 'an unknown kind is shown as a plain file');
    assert.equal(restored[1].contentType, '', 'a non-string media type becomes no media type');
    assert.equal(storage.values.has(slot('conversation-1')), true,
        'a usable slot is kept, even when one of its items was not');
});

test('the server cap bounds both what is stored and what is restored', () => {
    const three = [ready('att-1'), ready('att-2'), ready('att-3')];
    assert.deepEqual(draftEntry(three, {conversationId: 'conversation-1', now: NOW, maxFiles: 2})
        .drafts.map(item => item.attachmentId), ['att-1', 'att-2']);

    const storage = memory();
    saveDrafts(storage, 'conversation-1', three, {now: NOW, maxFiles: 3});
    assert.equal(loadDrafts(storage, 'conversation-1', {now: NOW, maxFiles: 2}).length, 2,
        'a tray beyond the current cap could never be sent, so it is not offered whole');
});

test('the same attachment id is not written or restored twice', () => {
    const entry = draftEntry([ready('att-1'), ready('att-1', {key: 'other-key'})],
        {conversationId: 'conversation-1', now: NOW});
    assert.equal(entry.drafts.length, 1);
    const storage = memory();
    saveDrafts(storage, 'conversation-1', [ready('att-1')], {now: NOW});
    const raw = JSON.parse(storage.values.get(slot('conversation-1')));
    raw.drafts.push({...raw.drafts[0]});
    storage.setItem(slot('conversation-1'), JSON.stringify(raw));
    assert.equal(loadDrafts(storage, 'conversation-1', {now: NOW}).length, 1,
        'two cards for one stored draft would send the same file twice');
});

test('each conversation has its own slot and switching cannot leak cards', () => {
    const storage = memory();
    saveDrafts(storage, 'conversation-1', [ready('att-1')], {now: NOW});
    saveDrafts(storage, 'conversation-2', [ready('att-2')], {now: NOW});

    assert.deepEqual(loadDrafts(storage, 'conversation-1', {now: NOW}).map(draft => draft.attachmentId),
        ['att-1']);
    assert.deepEqual(loadDrafts(storage, 'conversation-2', {now: NOW}).map(draft => draft.attachmentId),
        ['att-2']);

    clearDrafts(storage, 'conversation-1');
    assert.deepEqual(loadDrafts(storage, 'conversation-1', {now: NOW}), []);
    assert.deepEqual(loadDrafts(storage, 'conversation-2', {now: NOW}).map(draft => draft.attachmentId),
        ['att-2'], 'clearing one conversation’s slot cannot clear another’s');
});

test('an accepted message clears exactly the ids it carried, then the slot', () => {
    const storage = memory();
    saveDrafts(storage, 'conversation-1', [ready('att-1'), ready('att-2')], {now: NOW});

    // att-1 was sent; att-2 was added after the message was frozen and is still a draft.
    assert.equal(saveDrafts(storage, 'conversation-1', [ready('att-2')], {now: NOW + SECOND}), true);
    assert.deepEqual(loadDrafts(storage, 'conversation-1', {now: NOW + SECOND}).map(draft => draft.attachmentId),
        ['att-2']);

    // The second message carried it: nothing ready is left, so nothing may be restored.
    assert.equal(saveDrafts(storage, 'conversation-1', [], {now: NOW + 2 * SECOND}), true);
    assert.equal(storage.values.size, 0);
    assert.deepEqual(loadDrafts(storage, 'conversation-1', {now: NOW + 2 * SECOND}), []);
});

test('a tray with only an upload in flight forgets a stored slot', () => {
    const storage = memory();
    saveDrafts(storage, 'conversation-1', [ready('att-1')], {now: NOW});
    assert.equal(saveDrafts(storage, 'conversation-1', [uploading('live')], {now: NOW + SECOND}), true,
        'the old card is gone from the tray, so its slot must go too');
    assert.equal(storage.values.size, 0);
});

test('writing the same ready set again does not move its saved time', () => {
    const storage = memory();
    saveDrafts(storage, 'conversation-1', [ready('att-1')], {now: NOW});
    const raw = storage.values.get(slot('conversation-1'));

    assert.equal(saveDrafts(storage, 'conversation-1', [ready('att-1')], {now: NOW + HOUR}), false);
    assert.equal(storage.values.get(slot('conversation-1')), raw,
        'an unchanged set is not rewritten, so its expiry does not slide forward');
    assert.equal(loadDrafts(storage, 'conversation-1', {now: NOW + 23 * HOUR}).length, 1);
});

test('a browser without usable storage degrades to no drafts instead of failing the page', () => {
    assert.deepEqual(loadDrafts(null, 'conversation-1', {now: NOW}), []);
    assert.equal(saveDrafts(null, 'conversation-1', [ready('att-1')], {now: NOW}), false);
    assert.equal(clearDrafts(null, 'conversation-1'), false);

    const refusing = {
        getItem() { throw new Error('SecurityError'); },
        setItem() { throw new Error('SecurityError'); },
        removeItem() { throw new Error('SecurityError'); },
    };
    assert.deepEqual(loadDrafts(refusing, 'conversation-1', {now: NOW}), []);
    assert.equal(saveDrafts(refusing, 'conversation-1', [ready('att-1')], {now: NOW}), false);
    assert.equal(clearDrafts(refusing, 'conversation-1'), false);

    // A quota error on write, a read that works: the card stays on screen, it just will not survive.
    const full = {
        getItem: () => null,
        setItem() { throw new Error('QuotaExceededError'); },
        removeItem: () => undefined,
    };
    assert.equal(saveDrafts(full, 'conversation-1', [ready('att-1')], {now: NOW}), false);

    const partial = {getItem: () => null};
    assert.equal(saveDrafts(partial, 'conversation-1', [ready('att-1')], {now: NOW}), false,
        'an object that is not storage-shaped is treated as no storage');
});

test('restored cards join a live tray without duplicates and without non-ready cards', () => {
    const live = [uploading('live'), ready('att-1', {name: 'live-name.png', key: 'upload-att-1'})];
    const restored = [
        ready('att-1', {name: 'stored-name.png', key: 'restored:att-1'}),
        ready('att-2', {key: 'restored:att-2'}),
        {...ready('att-3', {key: 'restored:att-3'}), status: 'failed'},
    ];
    const merged = mergeDrafts(live, restored);

    assert.deepEqual(merged.map(draft => draft.status), ['uploading', 'ready', 'ready']);
    assert.deepEqual(merged.map(draft => draft.attachmentId), [null, 'att-1', 'att-2']);
    assert.equal(merged[1].name, 'live-name.png', 'the card in the page is the current one');
    assert.equal(live.length, 2, 'the tray it was given is untouched');
    assert.notEqual(merged, live, 'a new list, so a React state update notices the change');
});

test('a restored tray can be sent as it is, in the stored order', () => {
    const storage = memory();
    saveDrafts(storage, 'conversation-1', [ready('att-1'), ready('att-2')], {now: NOW});
    const restored = loadDrafts(storage, 'conversation-1', {now: NOW + SECOND});

    assert.deepEqual(readyIds(restored), ['att-1', 'att-2'],
        'the message freezes exactly the ids the slot remembered, in their order');
    assert.deepEqual(canSend('', restored, {maxFilesPerMessage: 8, maxFileBytes: 10 * 1024 ** 2,
        maxMessageBytes: 32 * 1024 ** 2, maxImageBytes: 4 * 1024 ** 2,
        imageMimeTypes: ['image/png'], fileExtensions: ['.txt']}), {ok: true},
        'an attachment alone is a complete message, and a restored card is ready to send');
});

test('removing a restored card forgets it in storage too', () => {
    const storage = memory();
    saveDrafts(storage, 'conversation-1', [ready('att-1'), ready('att-2')], {now: NOW});
    const restored = loadDrafts(storage, 'conversation-1', {now: NOW + SECOND});

    // The page removes the card and deletes the stored draft; the slot is rewritten to match the tray.
    const next = removeDraft(restored, 'restored:att-1');
    assert.equal(saveDrafts(storage, 'conversation-1', next, {now: NOW + SECOND}), true);
    assert.deepEqual(
        loadDrafts(storage, 'conversation-1', {now: NOW + SECOND}).map(draft => draft.attachmentId),
        ['att-2'], 'a removed card must not come back on the next reload');
});

test('a value that is not this module’s shape restores nothing', () => {
    assert.deepEqual(restoreDrafts('', {conversationId: 'conversation-1', now: NOW}), []);
    assert.deepEqual(restoreDrafts('null', {conversationId: 'conversation-1', now: NOW}), []);
    assert.deepEqual(restoreDrafts('[]', {conversationId: 'conversation-1', now: NOW}), []);
    assert.deepEqual(restoreDrafts('{"version":1,"conversationId":"other","savedAt":1,"drafts":[]}',
        {conversationId: 'conversation-1', now: NOW}), []);
    assert.deepEqual(restoreDrafts('{"version":1,"conversationId":"conversation-1","savedAt":1,"drafts":{}}',
        {conversationId: 'conversation-1', now: NOW}), []);
});
