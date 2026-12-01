import test from 'node:test';
import assert from 'node:assert/strict';
import {
    FOLDER_NAME_MAX, INSPECT_DEBOUNCE_MS, acceptInspection, createBody, inspectionView, validateFolderName,
} from '../src/app/local-project.mjs';

const provider = providerId => ({providerId, displayName: providerId});

test('one folder name is accepted: latin, Chinese, inner spaces, and a trimmed edge', () => {
    assert.deepEqual(validateFolderName('my-project'), {ok: true, value: 'my-project'});
    assert.deepEqual(validateFolderName('我的项目'), {ok: true, value: '我的项目'});
    assert.deepEqual(validateFolderName('my project'), {ok: true, value: 'my project'});
    assert.deepEqual(validateFolderName('  my-project  '), {ok: true, value: 'my-project'});
    assert.deepEqual(validateFolderName('项目 2026'), {ok: true, value: '项目 2026'});
});

test('the length limit counts the trimmed name', () => {
    assert.equal(validateFolderName('a'.repeat(FOLDER_NAME_MAX)).ok, true);
    assert.deepEqual(validateFolderName('a'.repeat(FOLDER_NAME_MAX + 1)),
        {ok: false, reason: 'TOO_LONG'});
    assert.equal(validateFolderName(`  ${'a'.repeat(FOLDER_NAME_MAX)}  `).ok, true);
});

test('an empty field is not an error to inspect, it is simply nothing to inspect', () => {
    assert.deepEqual(validateFolderName(''), {ok: false, reason: 'EMPTY'});
    assert.deepEqual(validateFolderName('   '), {ok: false, reason: 'EMPTY'});
    assert.deepEqual(validateFolderName(null), {ok: false, reason: 'EMPTY'});
    assert.deepEqual(validateFolderName(undefined), {ok: false, reason: 'EMPTY'});
    assert.deepEqual(validateFolderName(42), {ok: false, reason: 'EMPTY'});
});

test('a path is refused before its separators are even mentioned', () => {
    assert.deepEqual(validateFolderName('/srv/agentsmaster/projects/x'), {ok: false, reason: 'ABSOLUTE'});
    assert.deepEqual(validateFolderName('\\\\server\\share'), {ok: false, reason: 'ABSOLUTE'});
    assert.deepEqual(validateFolderName('C:\\projects\\x'), {ok: false, reason: 'ABSOLUTE'});
    assert.deepEqual(validateFolderName('C:x'), {ok: false, reason: 'ABSOLUTE'});
});

test('a separator inside a name is refused, both spellings', () => {
    assert.deepEqual(validateFolderName('a/b'), {ok: false, reason: 'SEPARATOR'});
    assert.deepEqual(validateFolderName('a\\b'), {ok: false, reason: 'SEPARATOR'});
    assert.deepEqual(validateFolderName('a/b/c'), {ok: false, reason: 'SEPARATOR'});
});

test('the two dot entries are refused', () => {
    assert.deepEqual(validateFolderName('.'), {ok: false, reason: 'DOTS'});
    assert.deepEqual(validateFolderName('..'), {ok: false, reason: 'DOTS'});
    assert.deepEqual(validateFolderName(' .. '), {ok: false, reason: 'DOTS'});
});

test('invisible characters are refused, including NUL', () => {
    assert.deepEqual(validateFolderName('a\u0000b'), {ok: false, reason: 'WHITESPACE'});
    assert.deepEqual(validateFolderName('\u0000'), {ok: false, reason: 'WHITESPACE'});
    assert.deepEqual(validateFolderName('a\nb'), {ok: false, reason: 'WHITESPACE'});
    assert.deepEqual(validateFolderName('a\tb'), {ok: false, reason: 'WHITESPACE'});
});

test('the three states have one button each', () => {
    assert.equal(inspectionView('MISSING', 'x', []).buttonLabel, '创建项目');
    assert.equal(inspectionView('EXISTS_UNREGISTERED', 'x', []).buttonLabel, '确认创建');
    assert.equal(inspectionView('REGISTERED', 'x', []).buttonLabel, '打开已有项目');
});

test('only an existing unregistered folder needs a confirmation note', () => {
    assert.equal(inspectionView('MISSING', 'x', []).note, null);
    assert.match(inspectionView('EXISTS_UNREGISTERED', 'x', []).note, /已存在/);
    assert.match(inspectionView('REGISTERED', 'x', []).note, /已有项目/);
});

test('a provider is required exactly when a project has to be created', () => {
    assert.equal(inspectionView('MISSING', 'x', []).providerRequired, true);
    assert.equal(inspectionView('EXISTS_UNREGISTERED', 'x', []).providerRequired, true);
    assert.equal(inspectionView('REGISTERED', 'x', []).providerRequired, false);
});

test('a registered folder hides the provider and project-name fields', () => {
    assert.equal(inspectionView('REGISTERED', 'x', []).fieldsVisible, false);
    assert.equal(inspectionView('MISSING', 'x', []).fieldsVisible, true);
    assert.equal(inspectionView('EXISTS_UNREGISTERED', 'x', []).fieldsVisible, true);
});

test('no answer yet keeps the form in its create shape and knows whether choosing is possible', () => {
    const view = inspectionView(null, 'x', [provider('codex')]);
    assert.equal(view.state, null);
    assert.equal(view.buttonLabel, '创建项目');
    assert.equal(view.providerRequired, true);
    assert.equal(view.fieldsVisible, true);
    assert.equal(view.note, null);
    assert.equal(view.providersAvailable, true);
    assert.equal(inspectionView(undefined, 'x', []).providersAvailable, false);
    assert.equal(inspectionView(undefined, 'x', null).providersAvailable, false);
});

test('a late answer is dropped when the field now holds another name', () => {
    const answer = {state: 'MISSING', folderName: 'alpha'};
    assert.equal(acceptInspection('alpha', 'beta', answer), null);
    assert.equal(acceptInspection('alpha', ' alpha ', answer), answer);
});

test('an answer about a different name is dropped even when the field did not change', () => {
    const answer = {state: 'MISSING', folderName: 'beta'};
    assert.equal(acceptInspection('alpha', 'alpha', answer), null);
});

test('a padded echo of the same name is still the same name', () => {
    const answer = {state: 'MISSING', folderName: ' alpha '};
    assert.equal(acceptInspection('alpha', 'alpha', answer), answer);
});

test('a stale or malformed answer can never reach the form', () => {
    assert.equal(acceptInspection('', '', null), null);
    assert.equal(acceptInspection('alpha', '', {state: 'MISSING', folderName: 'alpha'}), null);
    assert.equal(acceptInspection('alpha', 'alpha', null), null);
    assert.equal(acceptInspection('alpha', 'alpha', {state: 'SOMETHING', folderName: 'alpha'}), null);
    assert.equal(acceptInspection('alpha', 'alpha', {folderName: 'alpha'}), null);
});

test('a missing folder sends a provider, never a confirmation', () => {
    assert.deepEqual(createBody('MISSING', 'alpha', {providerId: 'codex'}),
        {folderName: 'alpha', providerId: 'codex'});
    assert.deepEqual(createBody('MISSING', ' alpha ', {name: '  ', providerId: 'codex'}),
        {folderName: 'alpha', providerId: 'codex'});
});

test('an existing unregistered folder sends the confirmation and the optional name', () => {
    assert.deepEqual(createBody('EXISTS_UNREGISTERED', 'alpha', {name: 'Alpha', providerId: 'codex'}),
        {folderName: 'alpha', providerId: 'codex', name: 'Alpha', acceptExisting: true});
});

test('a registered folder sends only the name: the server ignores everything else', () => {
    assert.deepEqual(createBody('REGISTERED', 'alpha', {name: 'Alpha', providerId: 'codex'}),
        {folderName: 'alpha'});
    assert.deepEqual(createBody('REGISTERED', 'alpha', null), {folderName: 'alpha'});
});

test('a request that would be refused is not built at all', () => {
    assert.equal(createBody('MISSING', 'alpha', {providerId: ''}), null);
    assert.equal(createBody('EXISTS_UNREGISTERED', 'alpha', null), null);
    assert.equal(createBody('MISSING', 'a/b', {providerId: 'codex'}), null);
    assert.equal(createBody('REGISTERED', '..', null), null);
    assert.equal(createBody(null, 'alpha', {providerId: 'codex'}), null);
    assert.equal(createBody('UNKNOWN', 'alpha', {providerId: 'codex'}), null);
    assert.equal(createBody('MISSING', '', {providerId: 'codex'}), null);
});

test('the debounce is the documented 350ms', () => {
    assert.equal(INSPECT_DEBOUNCE_MS, 350);
});
