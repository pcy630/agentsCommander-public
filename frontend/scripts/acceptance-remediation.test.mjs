import test from 'node:test';
import assert from 'node:assert/strict';
import {executionDraft, freezeExecution, nextCatalogRequest, effortOptionsFor} from '../src/app/execution-selection.mjs';
import {addFiles, canSend, markReady, removeDraft, restoreDrafts, draftEntry} from '../src/app/attachment-draft.mjs';
import {placeMenu} from '../src/app/menu-position.mjs';

const conversation = {executionState: 'EDITABLE', executionRevision: 0, modelId: null, thoughtLevel: null};
const level = {id: 'low', label: 'low', isDefault: true};
const catalog = {state: 'READY', modelId: null, stale: false,
    models: [{id: 'real', label: 'real', isDefault: true, thoughtLevels: [level]}], thoughtLevels: [level]};
const policy = {maxFilesPerMessage: 8, maxFileBytes: 10 * 1024 ** 2, maxMessageBytes: 32 * 1024 ** 2,
    maxImageBytes: 4 * 1024 ** 2, imageMimeTypes: ['image/png'], fileExtensions: ['.txt']};
const pick = (key, mb, image = false) => ({key, file: {name: `${key}.${image ? 'png' : 'txt'}`,
    size: mb * 1024 ** 2, type: image ? 'image/png' : 'text/plain'}});
const ready = (picks) => {
    let drafts = addFiles([], picks, {...policy, maxImageBytes: Infinity, maxMessageBytes: Infinity}).drafts;
    for (const item of picks) drafts = markReady(drafts, item.key, {attachmentId: item.key});
    return drafts;
};

test('cold default model requests discovery even though requestedModelId is null', () => {
    assert.equal(nextCatalogRequest(conversation, {...catalog, state: 'NOT_OBSERVED'}).refresh, true);
});
for (const state of ['FAILED', 'READY']) test(`manual retry refreshes ${state} catalog`, () => {
    assert.equal(nextCatalogRequest(conversation, {...catalog, state, stale: true}, {retry: true}).refresh, true);
});
test('first send freezes the observed concrete defaults', () => {
    const draft = executionDraft(conversation, {catalog});
    assert.deepEqual(freezeExecution(draft), {requestedModelId: 'real', thoughtLevel: 'low',
        approvalMode: null, selectionRevision: 0});
    assert.equal(draft.sendable, true);
});
test('unknown defaults and failed observations cannot freeze an editable conversation', () => {
    assert.equal(executionDraft(conversation, {catalog: {...catalog, models: []}}).sendable, false);
    assert.equal(executionDraft(conversation, {catalog: {...catalog, state: 'FAILED'}}).sendable, false);
    assert.equal(executionDraft(conversation, {catalog: {...catalog, models: [{...catalog.models[0],
        thoughtLevels: [{...level, isDefault: false}]}]}}).sendable, false);
});
test('another models unobserved effort never borrows the default models list', () => {
    const other = {...catalog, models: [...catalog.models, {id: 'other', label: 'other', isDefault: false}]};
    assert.deepEqual(effortOptionsFor(other, 'other'), []);
    assert.equal(executionDraft(conversation, {modelId: 'other', catalog: other}).sendable, false);
});

test('a requested model context cannot borrow efforts when the CLI stayed on another model', () => {
    const refused = {...catalog, modelId: 'requested', models: [
        {id: 'requested', label: 'requested', isDefault: false}, ...catalog.models]};
    assert.deepEqual(effortOptionsFor(refused, 'requested'), []);
    assert.equal(executionDraft(conversation, {modelId: 'requested', catalog: refused}).sendable, false);
});
test('an explicit empty effort list is confirmed unsupported', () => {
    const draft = executionDraft(conversation, {catalog: {...catalog,
        models: [{...catalog.models[0], thoughtLevels: []}]}});
    assert.equal(draft.sendable, true);
    assert.equal(draft.thoughtLevel, null);
});
test('missing nested efforts plus an empty context list does not prove unsupported', () => {
    const unknown = {...catalog, models: [{id: 'real', label: 'real', isDefault: true}], thoughtLevels: []};
    assert.equal(executionDraft(conversation, {catalog: unknown}).sendable, false);
    assert.equal(executionDraft(conversation, {catalog: {...unknown, modelId: 'real'}}).sendable, false);
});
test('two individually valid images cannot exceed the aggregate native image limit', () => {
    const result = addFiles([], [pick('a', 3, true), pick('b', 3, true)], policy);
    assert.equal(result.drafts.length, 1);
    assert.equal(result.rejected[0]?.reason, 'image-total');
});
test('adding another batch includes the files already in the tray', () => {
    const existing = addFiles([], [pick('a', 3, true)], policy).drafts;
    assert.equal(addFiles(existing, [pick('b', 3, true)], policy).rejected[0]?.reason, 'image-total');
    assert.equal(addFiles(ready([pick('a', 10), pick('b', 10), pick('c', 10)]), [pick('d', 3)], policy)
        .rejected[0]?.reason, 'message-total');
});
test('restored ready attachments are revalidated and removable after an aggregate refusal', () => {
    const drafts = ready([pick('a', 3, true), pick('b', 3, true)]);
    const raw = JSON.stringify(draftEntry(drafts, {conversationId: 'c', now: 1000}));
    const restored = restoreDrafts(raw, {conversationId: 'c', now: 2000});
    assert.equal(canSend('', restored, policy).reason, 'image-total');
    assert.equal(canSend('', removeDraft(restored, restored[0].key), policy).ok, true);
    assert.equal(canSend('', ready([pick('a', 10), pick('b', 10), pick('c', 10), pick('d', 3)]), policy)
        .reason, 'message-total');
});
test('ready attachments wait for server limits while text-only messages can still send', () => {
    assert.equal(canSend('', ready([pick('a', 1)])).reason, 'policy');
    assert.equal(canSend('text', [], null).ok, true);
});
for (const top of [-200, 526]) test(`offscreen trigger at ${top} keeps its popup inside visual viewport`, () => {
    const result = placeMenu({anchor: {top, bottom: top + 34, left: 12, right: 100},
        popup: {width: 230, height: 190}, viewport: {top: 20, left: 0, width: 320, height: 320}, preferred: 'top-start'});
    assert.ok(result.top >= 28);
    assert.ok(result.top + result.maxHeight <= 332);
});
