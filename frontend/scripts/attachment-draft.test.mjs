import test from 'node:test';
import assert from 'node:assert/strict';
import {
    addFiles, attachmentSummary, canSend, extensionOf, fileKind, formatBytes, markFailed, markProgress,
    markReady, readyIds, removeByIds, removeDraft, replaceDraft, validateFile,
} from '../src/app/attachment-draft.mjs';

/** The server's own policy, at the sizes the contract documents. */
const policy = () => ({
    maxFilesPerMessage: 8,
    maxFileBytes: 10 * 1024 * 1024,
    maxMessageBytes: 32 * 1024 * 1024,
    maxImageBytes: 4 * 1024 * 1024,
    draftTtlSeconds: 86400,
    imageMimeTypes: ['image/png', 'image/jpeg', 'image/webp'],
    fileExtensions: ['.txt', '.md', '.zip', '.ts', '.json'],
});

const KB = 1024;
const MB = 1024 * KB;

/** A browser File, reduced to the three fields this module reads. */
const blob = (name, size = 120, type = '') => ({name, size, type});

/** One pick: the caller's key plus the bytes. */
const pick = (key, name, size = 120, type = '') => ({key, file: blob(name, size, type)});

/** A draft in the state the pure helpers expect. */
const draft = (key, overrides = {}) => ({
    key,
    name: `${key}.txt`,
    size: 120,
    kind: 'file',
    status: 'uploading',
    progress: 0,
    attachmentId: null,
    error: null,
    contentType: 'text/plain',
    ...overrides,
});

test('an empty file is refused before anything else', () => {
    assert.deepEqual(validateFile(blob('empty.txt', 0, 'text/plain'), policy()), {ok: false, reason: 'empty'});
});

test('a file over the byte limit is refused by size', () => {
    assert.deepEqual(validateFile(blob('big.txt', 10 * MB + 1, 'text/plain'), policy()), {ok: false, reason: 'size'});
    assert.deepEqual(validateFile(blob('ok.txt', 10 * MB, 'text/plain'), policy()), {ok: true});
});

test('an extension the policy does not list is refused by type', () => {
    assert.deepEqual(validateFile(blob('report.exe', 100, 'application/octet-stream'), policy()),
        {ok: false, reason: 'type'});
});

test('an image is recognised by its media type and gets the smaller image limit', () => {
    // 5 MiB is a fine text file but too large for an image the model receives natively.
    const shot = blob('capture', 5 * MB, 'image/png');
    assert.equal(fileKind(shot, policy()), 'image');
    assert.deepEqual(validateFile(shot, policy()), {ok: false, reason: 'size'});
    assert.deepEqual(validateFile(blob('capture', 4 * MB, 'image/png'), policy()), {ok: true});
});

test('an image is recognised by its extension when the browser reports no media type', () => {
    assert.equal(fileKind(blob('photo.PNG', 200, ''), policy()), 'image');
    assert.deepEqual(validateFile(blob('photo.PNG', 200, ''), policy()), {ok: true});
});

test('a dotfile is a name, not an extension', () => {
    assert.equal(extensionOf('.bashrc'), '');
    assert.equal(extensionOf('notes.TXT'), '.txt');
    assert.deepEqual(validateFile(blob('.bashrc', 100, ''), policy()), {ok: false, reason: 'type'});
});

test('the eighth file fits and the ninth is rejected by count', () => {
    const picks = Array.from({length: 9}, (_, index) => pick(`k${index}`, `f${index}.txt`));
    const result = addFiles([], picks, policy());
    assert.equal(result.drafts.length, 8);
    assert.deepEqual(result.rejected, [{name: 'f8.txt', reason: 'count'}]);
    assert.deepEqual(result.drafts.map(item => item.key), ['k0', 'k1', 'k2', 'k3', 'k4', 'k5', 'k6', 'k7']);
});

test('the cap counts the drafts already in the tray', () => {
    const existing = Array.from({length: 7}, (_, index) => draft(`old${index}`));
    const result = addFiles(existing, [pick('a', 'a.txt'), pick('b', 'b.txt')], policy());
    assert.equal(result.drafts.length, 8);
    assert.deepEqual(result.rejected, [{name: 'b.txt', reason: 'count'}]);
});

test('each file is validated on its own and the input list is left alone', () => {
    const existing = [draft('a')];
    const result = addFiles(existing, [
        pick('b', 'notes.md', 300, 'text/markdown'),
        pick('c', 'tool.exe', 300, 'application/octet-stream'),
        pick('d', 'empty.zip', 0, 'application/zip'),
    ], policy());
    assert.equal(existing.length, 1, 'the array it was given is never mutated');
    assert.deepEqual(result.drafts.map(item => item.key), ['a', 'b']);
    assert.deepEqual(result.rejected, [
        {name: 'tool.exe', reason: 'type'},
        {name: 'empty.zip', reason: 'empty'},
    ]);
});

test('a draft starts uploading with the caller key and the server kind', () => {
    const result = addFiles([], [
        pick('img', 'shot.webp', 900, 'image/webp'),
        pick('arc', 'src.zip', 2048, 'application/zip'),
        pick('txt', 'notes.ts', 300, 'text/plain'),
    ], policy());
    assert.deepEqual(result.drafts[0], {
        key: 'img', name: 'shot.webp', size: 900, kind: 'image', status: 'uploading', progress: 0,
        attachmentId: null, error: null, contentType: 'image/webp',
    });
    assert.equal(result.drafts[1].kind, 'archive');
    assert.equal(result.drafts[2].kind, 'file');
});

test('a pick without a caller key is a programming error, not a silent draft', () => {
    assert.throws(() => addFiles([], [{file: blob('a.txt')}], policy()), /key/);
});

test('progress is clamped and returns a new list', () => {
    const before = [draft('a'), draft('b')];
    const next = markProgress(before, 'a', 1.4);
    assert.notEqual(next, before);
    assert.equal(next[0].progress, 1);
    assert.equal(before[0].progress, 0, 'the previous list is untouched');
    assert.equal(markProgress(before, 'a', -1)[0].progress, 0);
    assert.equal(markProgress(before, 'a', Number.NaN)[0].progress, 0);
    assert.equal(markProgress(before, 'missing', 0.5).length, 2, 'an unknown key changes nothing');
});

test('a ready draft carries the stored id and a full bar', () => {
    const before = [draft('a'), draft('b')];
    const next = markReady(before, 'b', {attachmentId: 'att-9'});
    assert.equal(next[1].status, 'ready');
    assert.equal(next[1].attachmentId, 'att-9');
    assert.equal(next[1].progress, 1);
    assert.equal(next[1].error, null);
    assert.equal(before[1].status, 'uploading');
});

test('a 2xx without an attachment id is a failure a person can retry', () => {
    const next = markReady([draft('a')], 'a', {});
    assert.equal(next[0].status, 'failed');
    assert.equal(next[0].attachmentId, null);
    assert.match(next[0].error, /附件编号/);
});

test('a failure keeps the draft and its reason', () => {
    const before = [draft('a', {progress: 0.4})];
    const next = markFailed(before, 'a', '网络中断');
    assert.equal(next[0].status, 'failed');
    assert.equal(next[0].error, '网络中断');
    assert.equal(next[0].progress, 0.4, 'the card still shows how far it got');
    assert.equal(before[0].status, 'uploading');
    assert.equal(markFailed(before, 'a', '')[0].error, '上传失败', 'an empty reason still says something');
});

test('removing one draft leaves the others in order', () => {
    const before = [draft('a'), draft('b'), draft('c')];
    const next = removeDraft(before, 'b');
    assert.deepEqual(next.map(item => item.key), ['a', 'c']);
    assert.equal(before.length, 3);
});

test('accepting a message drops only the drafts it carried', () => {
    const before = [
        draft('sent-a', {status: 'ready', attachmentId: 'att-a'}),
        draft('added-later'),
        draft('sent-c', {status: 'ready', attachmentId: 'att-c'}),
    ];
    const next = removeByIds(before, ['att-a', 'att-c']);
    assert.deepEqual(next.map(item => item.key), ['added-later']);
    assert.equal(before.length, 3, 'the tray it was given is untouched');
});

test('removeByIds ignores ids with no draft and drafts with no id', () => {
    const before = [draft('a', {status: 'ready', attachmentId: 'att-a'}), draft('b')];
    const untouched = removeByIds(before, ['att-x', '', null, undefined]);
    assert.deepEqual(untouched.map(item => item.key), ['a', 'b']);
    assert.deepEqual(removeByIds(before, []).map(item => item.key), ['a', 'b'],
        'an intent without files releases nothing');
    assert.deepEqual(removeByIds(before, ['att-a']).map(item => item.key), ['b']);
});

test('a retry replaces a draft where it stood', () => {
    const before = [draft('a'), draft('b'), draft('c')];
    const next = replaceDraft(before, 'b', draft('fresh'));
    assert.deepEqual(next.map(item => item.key), ['a', 'fresh', 'c']);
    assert.equal(before[1].key, 'b');
});

test('ready ids keep the order the person arranged', () => {
    const drafts = [
        draft('a', {status: 'ready', attachmentId: 'att-a'}),
        draft('b', {status: 'failed'}),
        draft('c', {status: 'ready', attachmentId: 'att-c'}),
        draft('d', {status: 'uploading'}),
    ];
    assert.deepEqual(readyIds(drafts), ['att-a', 'att-c']);
});

test('an empty message with no ready attachment cannot be sent', () => {
    assert.deepEqual(canSend('   ', []), {ok: false, reason: 'empty'});
    assert.deepEqual(canSend('', []), {ok: false, reason: 'empty'});
});

test('the state of a file outranks the empty box as the reason', () => {
    assert.deepEqual(canSend('', [draft('a')]), {ok: false, reason: 'uploading'});
    assert.deepEqual(canSend('   ', [draft('a', {status: 'failed'})]), {ok: false, reason: 'failed'});
});

test('an attachment alone is a complete message', () => {
    assert.deepEqual(canSend('', [draft('a', {status: 'ready', attachmentId: 'att-a'})], policy()), {ok: true});
    assert.deepEqual(canSend('看看这个', [draft('a', {status: 'ready', attachmentId: 'att-a'})], policy()), {ok: true});
});

test('a message with text and no files is still a message', () => {
    assert.deepEqual(canSend('改一下登录页', []), {ok: true});
});

test('an upload in flight holds the send button and says so', () => {
    const drafts = [draft('a', {status: 'ready', attachmentId: 'att-a'}), draft('b')];
    assert.deepEqual(canSend('看看', drafts), {ok: false, reason: 'uploading'});
});

test('a failed upload holds the send button and says so', () => {
    const drafts = [draft('a', {status: 'failed', error: '网络中断'})];
    assert.deepEqual(canSend('看看', drafts), {ok: false, reason: 'failed'});
});

test('the frozen summary is ready-only and in tray order', () => {
    const drafts = [
        draft('a', {status: 'ready', attachmentId: 'att-a', name: 'shot.png', size: 900, kind: 'image',
            contentType: 'image/png'}),
        draft('b', {status: 'failed'}),
        draft('c', {status: 'ready', attachmentId: 'att-c', name: 'src.zip', size: 2048, kind: 'archive',
            contentType: 'application/zip'}),
    ];
    assert.deepEqual(attachmentSummary(drafts), [
        {attachmentId: 'att-a', fileName: 'shot.png', sizeBytes: 900, mime: 'image/png', kind: 'image'},
        {attachmentId: 'att-c', fileName: 'src.zip', sizeBytes: 2048, mime: 'application/zip', kind: 'archive'},
    ]);
});

test('sizes are shown in the units the limits are written in', () => {
    assert.equal(formatBytes(0), '0 B');
    assert.equal(formatBytes(900), '900 B');
    assert.equal(formatBytes(2048), '2.0 KB');
    assert.equal(formatBytes(10 * MB), '10.0 MB');
});
