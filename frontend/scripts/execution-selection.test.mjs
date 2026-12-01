import test from 'node:test';
import assert from 'node:assert/strict';
import {createIntent, loadPending, savePending} from '../src/app/submit-intent.mjs';
import {
    catalogPhase, effortOptionsFor, executionDraft, freezeExecution, modelCatalogEmptiness, nextCatalogRequest,
    observedAtMinute,
} from '../src/app/execution-selection.mjs';

const level = (id, label = id) => ({id, label, isDefault: false});

function catalog(overrides = {}) {
    return {
        state: 'READY',
        stale: false,
        error: null,
        modelId: null,
        models: [],
        thoughtLevels: [level('low'), level('medium'), level('high')],
        observedAt: '2026-10-24T08:00:00Z',
        ...overrides,
    };
}

function conversation(overrides = {}) {
    return {
        executionState: 'EDITABLE',
        executionRevision: 4,
        modelId: null,
        thoughtLevel: null,
        ...overrides,
    };
}

test('switchingModelDropsEffortTheNewModelDoesNotOffer', () => {
    const ready = catalog({
        modelId: 'model-a',
        models: [
            {id: 'model-a', label: 'A', isDefault: true, thoughtLevels: [level('low'), level('high')]},
            {id: 'model-b', label: 'B', isDefault: false, thoughtLevels: [level('low')]},
        ],
    });
    const editable = conversation({modelId: 'model-a', thoughtLevel: 'high'});

    // Same model: the stored effort is still one of its own levels.
    assert.equal(executionDraft(editable, {modelId: 'model-a', catalog: ready}).thoughtLevel, 'high');

    // Switching to B, which does not list "high": the draft drops it instead of sending a refusal.
    const switched = executionDraft(editable, {modelId: 'model-b', catalog: ready});
    assert.equal(switched.requestedModelId, 'model-b');
    assert.equal(switched.thoughtLevel, null);

    // A level B does list survives the switch.
    assert.equal(executionDraft(editable, {
        modelId: 'model-b', thoughtLevel: 'low', catalog: ready,
    }).thoughtLevel, 'low');
});

test('draftCarriesTheConversationRevision', () => {
    const draft = executionDraft(conversation({executionRevision: 11}), {
        modelId: 'model-a',
        thoughtLevel: 'low',
        approvalMode: 'on-request',
        catalog: catalog({models: [
            {id: 'model-a', label: 'A', isDefault: true, thoughtLevels: [level('low')]},
        ]}),
    });
    assert.equal(draft.selectionRevision, 11, 'the send edited against this revision, not a copy of it');
    assert.equal(draft.approvalMode, 'on-request');
    assert.equal(draft.readOnly, false);
    assert.equal(draft.effortKnown, true);
});

test('retriedSubmitKeepsTheFrozenBodyAndKey', () => {
    const values = new Map();
    const storage = {
        getItem: key => (values.has(key) ? values.get(key) : null),
        setItem: (key, value) => values.set(key, String(value)),
        removeItem: key => values.delete(key),
    };
    const execution = freezeExecution(executionDraft(conversation({executionRevision: 12}), {
        modelId: 'model-a',
        thoughtLevel: 'high',
        approvalMode: 'full-access',
        catalog: catalog({models: [
            {id: 'model-a', label: 'A', isDefault: true, thoughtLevels: [level('high')]},
        ]}),
    }));
    const intent = createIntent('conversation-1', {text: '跑一遍测试', execution}, 'key-7');
    savePending(storage, intent);

    const retried = loadPending(storage, 'conversation-1');
    assert.equal(retried.key, 'key-7', 'the same key the server may already have seen');
    assert.deepEqual(retried.body.execution, {
        requestedModelId: 'model-a',
        thoughtLevel: 'high',
        approvalMode: 'full-access',
        selectionRevision: 12,
    }, 'the retry re-sends the frozen revision, not the page’s current state');
});

test('legacyKeepsTheOldSendShape', () => {
    const draft = executionDraft(conversation({executionState: 'LEGACY', modelId: 'old', thoughtLevel: 'high'}), {
        modelId: 'model-b', thoughtLevel: 'low', approvalMode: 'read-only', catalog: catalog(),
    });
    assert.equal(draft.readOnly, false, 'legacy is not frozen');
    assert.equal(draft.requestedModelId, null, 'legacy sends no explicit model, as before');
    assert.equal(draft.thoughtLevel, null, 'legacy sends no explicit effort, as before');
    assert.equal(draft.selectionRevision, null, 'legacy has no revision requirement');
    assert.equal(draft.approvalMode, 'read-only');
});

test('lockedConversationIsAnExplicitReadOnlyMarker', () => {
    const locked = conversation({
        executionState: 'LOCKED', executionRevision: 9, modelId: 'frozen-model', thoughtLevel: 'high',
    });
    const draft = executionDraft(locked, {
        modelId: 'another-model', thoughtLevel: 'low', approvalMode: 'full-access', catalog: catalog(),
    });
    assert.equal(draft.readOnly, true);
    assert.equal(draft.requestedModelId, 'frozen-model', 'the frozen value is displayed, not the draft');
    assert.equal(draft.thoughtLevel, 'high');
    assert.equal(draft.approvalMode, 'full-access', 'approval mode is still per message');
    assert.equal(draft.selectionRevision, 9);

    const frozen = freezeExecution(draft);
    assert.deepEqual({...frozen}, {
        requestedModelId: 'frozen-model',
        thoughtLevel: 'high',
        approvalMode: 'full-access',
        selectionRevision: 9,
    });
    assert.ok(Object.isFrozen(frozen));
    assert.deepEqual(Object.keys(frozen).sort(),
        ['approvalMode', 'requestedModelId', 'selectionRevision', 'thoughtLevel'],
        'only submit-body fields are frozen, no presentation state');
});

test('effortOptionsComeFromTheSelectedModelOnly', () => {
    const top = [level('medium')];
    const ready = catalog({
        thoughtLevels: top,
        models: [
            {id: 'own', label: 'Own', isDefault: true, thoughtLevels: [level('low'), level('high')]},
            {id: 'silent', label: 'Silent', isDefault: false},
            {id: 'none', label: 'None', isDefault: false, thoughtLevels: []},
        ],
    });

    assert.deepEqual(effortOptionsFor(ready, 'own').map(item => item.id), ['low', 'high']);
    assert.deepEqual(effortOptionsFor(ready, 'silent'), [],
        'an unreported model cannot borrow another models context list');
    assert.deepEqual(effortOptionsFor(ready, 'none'), [], 'an explicit empty list is "unsupported"');
    assert.deepEqual(effortOptionsFor(ready, 'absent'), [], 'an unknown model borrows nothing');
    assert.deepEqual(effortOptionsFor(ready, null).map(item => item.id), ['medium'],
        'no model chosen: the context default list');
    assert.deepEqual(effortOptionsFor(null, 'own'), []);

    // A model that declares no levels sends null even when the conversation had an effort stored.
    const draft = executionDraft(conversation({modelId: 'none', thoughtLevel: 'high'}), {
        modelId: 'none', catalog: ready,
    });
    assert.equal(draft.thoughtLevel, null);
    assert.equal(draft.effortKnown, true, 'observed and known to be none, not unknown');
});

test('catalogPhasesAreDistinct', () => {
    assert.equal(catalogPhase(null), 'unobserved');
    assert.equal(catalogPhase(catalog({state: 'NOT_OBSERVED', stale: true})), 'unobserved');
    assert.equal(catalogPhase(catalog({state: 'LOADING'})), 'loading');
    assert.equal(catalogPhase(catalog({state: 'WAITING'})), 'waiting');
    assert.equal(catalogPhase(catalog({state: 'FAILED', error: 'timeout'})), 'failed');
    assert.equal(catalogPhase(catalog({state: 'READY'})), 'ready');
    assert.equal(catalogPhase(catalog({state: 'READY', stale: true})), 'stale');
});

test('unresolvedCatalogStillProducesADefaultDraftMarkedUnconfirmed', () => {
    const failed = catalog({state: 'FAILED', error: 'vendor refused'});
    const draft = executionDraft(conversation({modelId: null, thoughtLevel: null}), {
        approvalMode: 'on-request', catalog: failed,
    });
    assert.equal(draft.requestedModelId, null, 'the CLI default may still be sent');
    assert.equal(draft.thoughtLevel, null);
    assert.equal(draft.effortKnown, false, 'but it is reported as unconfirmed');
    assert.equal(draft.selectionRevision, 4);

    assert.equal(executionDraft(conversation(), {}).effortKnown, false, 'no catalog at all is unconfirmed');
});

test('nextCatalogRequestDecidesPollAndRefresh', () => {
    assert.deepEqual(nextCatalogRequest(conversation({modelId: 'model-a'}), null),
        {poll: false, refresh: false, refreshModelId: null}, 'the first read is still in flight');

    assert.deepEqual(nextCatalogRequest(conversation({modelId: 'model-a'}),
        catalog({state: 'NOT_OBSERVED'})),
    {poll: false, refresh: true, refreshModelId: 'model-a'}, 'a new conversation starts discovery for its model');

    assert.deepEqual(nextCatalogRequest(conversation(), catalog({state: 'LOADING'})),
        {poll: true, refresh: false, refreshModelId: null}, 'loading is polled, not restarted');
    assert.deepEqual(nextCatalogRequest(conversation(), catalog({state: 'WAITING'})),
        {poll: true, refresh: false, refreshModelId: null}, 'waiting means a run owns the project: keep polling');
    assert.deepEqual(nextCatalogRequest(conversation(), catalog({state: 'FAILED'})),
        {poll: false, refresh: false, refreshModelId: null}, 'failure waits for the user, no hot loop');
    assert.deepEqual(nextCatalogRequest(conversation(), catalog({state: 'READY'})),
        {poll: false, refresh: false, refreshModelId: null});
    assert.deepEqual(nextCatalogRequest(conversation(), catalog({state: 'READY', stale: true})),
        {poll: false, refresh: false, refreshModelId: null});

    assert.deepEqual(nextCatalogRequest(conversation({executionState: 'LOCKED'}), catalog({state: 'NOT_OBSERVED'})),
        {poll: false, refresh: false, refreshModelId: null}, 'locked has nothing left to choose');
    assert.deepEqual(nextCatalogRequest(conversation({executionState: 'LEGACY'}), catalog({state: 'NOT_OBSERVED'})),
        {poll: false, refresh: false, refreshModelId: null}, 'legacy keeps the stored list without discovery');
});

/**
 * 裁定 D3：`READY + models=[]` 是「已观察到空目录」，与未观察/加载失败/服务端检查中（WAITING）是四件事。
 * 修复前这里没有区分，界面只能显示看似可发送的「默认模型」。
 */
test('an observed but empty model directory is its own state', () => {
    const empty = catalog({models: [], thoughtLevels: []});
    assert.equal(catalogPhase(empty), 'ready', 'the observation itself succeeded');
    assert.equal(modelCatalogEmptiness(empty), 'observed-empty');
    assert.equal(modelCatalogEmptiness(catalog({models: [], thoughtLevels: [], stale: true})), 'observed-empty',
        'a stale but observed empty list is still observed');

    assert.equal(modelCatalogEmptiness(catalog({state: 'NOT_OBSERVED', models: []})), 'unobserved');
    assert.equal(modelCatalogEmptiness(catalog({state: 'LOADING', models: []})), 'unobserved');
    assert.equal(modelCatalogEmptiness(catalog({state: 'WAITING', models: []})), 'unobserved');
    assert.equal(modelCatalogEmptiness(catalog({state: 'FAILED', models: []})), 'unobserved');
    assert.equal(modelCatalogEmptiness(null), 'unobserved');

    const listed = catalog({models: [{id: 'm', label: 'M', isDefault: true, thoughtLevels: []}]});
    assert.equal(modelCatalogEmptiness(listed), 'models');
});

test('an empty observed directory blocks the send with its own reason', () => {
    const draft = executionDraft(conversation(), {catalog: catalog({models: [], thoughtLevels: []})});
    assert.equal(draft.sendable, false, 'nothing concrete can be frozen, so nothing is sent');
    assert.equal(draft.problemCode, 'NO_MODELS', 'the page can say which state this is, not just "choose a model"');
    assert.match(draft.problem, /已观察/);
    assert.match(draft.problem, /没有.*可用模型/);
    assert.equal(draft.requestedModelId, null);
    assert.equal(draft.thoughtLevel, null);
});

test('unobserved and failed directories keep their own reasons', () => {
    for (const state of ['NOT_OBSERVED', 'LOADING', 'WAITING', 'FAILED']) {
        const draft = executionDraft(conversation(), {catalog: catalog({state, models: [], thoughtLevels: []})});
        assert.notEqual(draft.problemCode, 'NO_MODELS', `${state} is not an observed empty directory`);
        assert.equal(draft.sendable, false);
    }
    assert.equal(executionDraft(conversation(), {}).problemCode, 'MODEL_UNKNOWN', 'no catalog at all is not observed-empty');
});

test('a single observed default model still freezes and sends', () => {
    const ready = catalog({models: [{id: 'only', label: 'Only', isDefault: true,
        thoughtLevels: [{id: 'low', label: 'Low', isDefault: true}]}]});
    const draft = executionDraft(conversation(), {catalog: ready});
    assert.equal(draft.problemCode, null);
    assert.equal(draft.sendable, true);
    assert.equal(draft.requestedModelId, 'only');
    assert.equal(draft.thoughtLevel, 'low');
    assert.equal(draft.effortKnown, true);
});

test('an empty directory that is stale says so instead of reading as a fresh answer', () => {
    // R1a m1：observed-empty 保留，但“旧的空”与“刚刚的空”不能同一句话。
    const fresh = catalog({models: [], thoughtLevels: [], observedAt: '2026-10-31T01:20:00Z'});
    const stale = catalog({models: [], thoughtLevels: [], stale: true, observedAt: '2026-10-30T17:20:00Z'});

    assert.equal(modelCatalogEmptiness(stale), 'observed-empty', 'stale is still an observation, not "unobserved"');

    const freshDraft = executionDraft(conversation(), {catalog: fresh});
    const staleDraft = executionDraft(conversation(), {catalog: stale});

    assert.equal(freshDraft.problemCode, 'NO_MODELS');
    assert.notEqual(staleDraft.problemCode, null, 'a stale empty directory still has a reason');
    assert.notEqual(staleDraft.problemCode, freshDraft.problemCode, 'and it is a different reason');
    assert.match(staleDraft.problem, /过期/, 'the stale one names its age');
    assert.match(staleDraft.problem, /上次读取/);
    assert.doesNotMatch(freshDraft.problem, /过期|上次读取/, 'a fresh answer must not claim to be old');
    assert.equal(freshDraft.sendable, false);
    assert.equal(staleDraft.sendable, false, 'neither of them may send a fabricated default');
});

test('failed and unobserved empty directories are not reported as an observed empty one', () => {
    for (const [name, state] of [['FAILED', 'FAILED'], ['NOT_OBSERVED', 'NOT_OBSERVED']]) {
        const draft = executionDraft(conversation(), {catalog: catalog({
            state, error: 'offline', models: [], thoughtLevels: [],
            ...(state === 'NOT_OBSERVED' ? {observedAt: null} : {}),
        })});
        assert.notEqual(draft.problemCode, 'NO_MODELS', name);
        assert.notEqual(draft.problemCode, 'NO_MODELS_STALE', name);
        assert.equal(draft.sendable, false, name);
        assert.equal(modelCatalogEmptiness(catalog({state, models: [], thoughtLevels: []})), 'unobserved', name);
    }
});

/**
 * 裁定 M2：原生思考选项 `""` 是一个真实可选 token，null/省略是"未指定"，选项不存在是"当前模型没有该控件"。
 * 这三种情况必须可区分；下列用例在修复前会失败（旧实现用 `||` 与 truthiness，把 `""` 折成 null）。
 */
const emptyToken = (overrides = {}) => ({id: '', label: 'Provider 默认', isDefault: true, ...overrides});

function emptyTokenCatalog(modelOverrides = {}) {
    return catalog({
        models: [{
            id: 'route/alpha', label: 'Alpha', isDefault: true,
            thoughtLevels: [emptyToken(), level('high')],
            ...modelOverrides,
        }],
        thoughtLevels: [emptyToken(), level('high')],
    });
}

test('an empty-string effort is a real choice and survives the draft and the frozen body', () => {
    const ready = emptyTokenCatalog();
    assert.deepEqual(effortOptionsFor(ready, 'route/alpha').map(option => option.id), ['', 'high'],
        'the empty token is offered as itself, not filtered out');

    const draft = executionDraft(conversation({modelId: 'route/alpha'}), {
        modelId: 'route/alpha', thoughtLevel: '', catalog: ready,
    });
    assert.equal(draft.thoughtLevel, '', 'an explicitly chosen empty token stays empty, not null');
    assert.equal(draft.problemCode, null, 'and it is a complete choice, not a missing one');
    assert.equal(draft.sendable, true);
    assert.equal(freezeExecution(draft).thoughtLevel, '', 'the frozen body carries the exact token');
});

test('a unique empty-string default resolves to the exact token', () => {
    const draft = executionDraft(conversation({modelId: 'route/alpha'}), {
        modelId: 'route/alpha', catalog: emptyTokenCatalog(),
    });
    assert.equal(draft.thoughtLevel, '', 'the provider default is concrete even when its id is empty');
    assert.equal(draft.sendable, true);
    assert.equal(draft.problemCode, null);
    assert.equal(draft.effortKnown, true);
});

test('null stays "unspecified" and is never turned into the empty token', () => {
    // Two options, neither marked default: nothing may be assumed, the person must choose.
    const noDefault = catalog({models: [{
        id: 'route/alpha', label: 'Alpha', isDefault: true,
        thoughtLevels: [emptyToken({isDefault: false}), level('high')],
    }]});
    const draft = executionDraft(conversation({modelId: 'route/alpha'}), {
        modelId: 'route/alpha', catalog: noDefault,
    });
    assert.equal(draft.thoughtLevel, null, 'no unique default means unspecified, not ""');
    assert.equal(draft.problemCode, 'EFFORT_UNSPECIFIED');
    assert.equal(draft.sendable, false);
});

test('a directory without an empty-string option never invents one', () => {
    const withoutEmpty = catalog({models: [{
        id: 'route/alpha', label: 'Alpha', isDefault: true,
        thoughtLevels: [{id: 'low', label: 'Low', isDefault: true}],
    }]});
    assert.deepEqual(effortOptionsFor(withoutEmpty, 'route/alpha').map(option => option.id), ['low']);
    // A selection the directory does not declare cannot be sent as-is; it falls back to the real default.
    const draft = executionDraft(conversation({modelId: 'route/alpha'}), {
        modelId: 'route/alpha', thoughtLevel: '', catalog: withoutEmpty,
    });
    assert.equal(draft.thoughtLevel, 'low');
    assert.notEqual(draft.thoughtLevel, '', 'the console must not fabricate an undeclared token');
});

test('a locked conversation shows an empty-string effort instead of dropping it', () => {
    const locked = conversation({executionState: 'LOCKED', modelId: 'route/alpha', thoughtLevel: ''});
    const draft = executionDraft(locked, {catalog: null});
    assert.equal(draft.readOnly, true);
    assert.equal(draft.thoughtLevel, '', 'the frozen token is displayed, not replaced by "CLI 默认"');
    assert.equal(draft.requestedModelId, 'route/alpha');
    assert.equal(freezeExecution(draft).thoughtLevel, '');
});

test('switching back to the provider default writes the empty string', () => {
    const ready = emptyTokenCatalog();
    const stored = conversation({modelId: 'route/alpha', thoughtLevel: 'high'});
    assert.equal(executionDraft(stored, {modelId: 'route/alpha', catalog: ready}).thoughtLevel, 'high');
    const back = executionDraft(stored, {modelId: 'route/alpha', thoughtLevel: '', catalog: ready});
    assert.equal(back.thoughtLevel, '', 'high -> provider default is a real write, not a clear');
});

test('switching to a model without effort options clears the level', () => {
    const mixed = catalog({models: [
        {id: 'route/alpha', label: 'Alpha', isDefault: true, thoughtLevels: [emptyToken(), level('high')]},
        {id: 'route/beta', label: 'Beta', isDefault: false, thoughtLevels: []},
    ]});
    const draft = executionDraft(conversation({modelId: 'route/alpha'}), {
        modelId: 'route/beta', thoughtLevel: '', catalog: mixed,
    });
    assert.equal(draft.requestedModelId, 'route/beta');
    assert.equal(draft.thoughtLevel, null, 'the old token does not follow the person to another model');
    assert.equal(draft.effortKnown, true, 'an explicit empty list is "this model has no control"');
});

test('same label with different ids is never crossed', () => {
    const two = catalog({models: [{
        id: 'route/alpha', label: 'Alpha', isDefault: true,
        thoughtLevels: [emptyToken({label: '高'}), level('high', '高', false)],
    }]});
    const empty = executionDraft(conversation({modelId: 'route/alpha'}), {
        modelId: 'route/alpha', thoughtLevel: '', catalog: two,
    });
    const high = executionDraft(conversation({modelId: 'route/alpha'}), {
        modelId: 'route/alpha', thoughtLevel: 'high', catalog: two,
    });
    assert.equal(empty.thoughtLevel, '');
    assert.equal(high.thoughtLevel, 'high', 'the label is not the identity');
});

test('the observation time is rendered deterministically in UTC', () => {
    assert.equal(observedAtMinute('2026-10-30T17:20:07.235247+00:00'), '2026-10-30 17:20');
    assert.equal(observedAtMinute('2026-10-31T01:20:00Z'), '2026-10-31 01:20');
    assert.equal(observedAtMinute(null), null);
    assert.equal(observedAtMinute('not a date'), null, 'an unreadable time is omitted, not invented');
});

test('legacy and locked keep their own rules under an empty directory', () => {
    const empty = catalog({models: [], thoughtLevels: []});
    const legacy = executionDraft(conversation({executionState: 'LEGACY'}), {catalog: empty});
    assert.equal(legacy.sendable, true, 'legacy sends no model and keeps its stored defaults');
    assert.equal(legacy.problem, null);
    assert.equal(legacy.problemCode, null);

    const locked = executionDraft(conversation({executionState: 'LOCKED', modelId: 'frozen',
        thoughtLevel: 'high'}), {catalog: empty});
    assert.equal(locked.readOnly, true);
    assert.equal(locked.sendable, true, 'a locked conversation is already frozen; nothing is chosen here');
    assert.equal(locked.requestedModelId, 'frozen');
    assert.equal(locked.problemCode, null);
});
