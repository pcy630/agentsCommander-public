import assert from 'node:assert/strict';
import test from 'node:test';
import {installApiStub} from '../e2e/api-stub.ts';
import {API_FIXTURES} from '../e2e/fixtures.ts';

/**
 * The common e2e stub's own answers (compatibility review F1–F3, C-03).
 *
 * <p>The stub is the authority the browser suite reads, so its answers have to match the frozen contract
 * and the real controllers: a refused request must not write anything, a locked conversation refuses a
 * configuration change, a stop answers the contract's StopReceipt, and an answer is accepted with 202.
 * When the stub is wrong, a green browser run proves nothing — these cases keep that from happening
 * silently.
 *
 * <p>Same harness as the compatibility suite: the stub is installed over a fake `window.fetch` that
 * refuses the network, so nothing here can reach a real deployment.
 */
function fixtureApi(t, customize = () => {}) {
    const data = structuredClone(API_FIXTURES);
    customize(data);
    const previousWindow = globalThis.window;
    const previousLocation = globalThis.location;
    globalThis.window = {fetch: async () => { throw new Error('fixture must not use the network'); }};
    globalThis.location = {origin: 'http://127.0.0.1:4318'};
    t.after(() => {
        globalThis.window = previousWindow;
        globalThis.location = previousLocation;
    });
    installApiStub(data);
    const call = (path, method = 'GET', body, key) => window.fetch(`/api${path}`, {
        method, headers: key ? {'Idempotency-Key': key} : {},
        ...(body === undefined ? {} : {body: JSON.stringify(body)}),
    });
    const first = data.conversationsByProject[data.projects[0].projectId][0];
    return {data, call, first, snapshot: data.snapshotsByConversation[first.conversationId]};
}

/** One RUNNING run and one answerable permission request on the first conversation. */
function withOpenDecision(data, first) {
    const snapshot = data.snapshotsByConversation[first.conversationId];
    snapshot.runs = [{runId: 'run-open', conversationId: first.conversationId, projectId: first.projectId,
        admissionSeq: 1, state: 'RUNNING', revision: 4, outputComplete: false}];
    snapshot.decisions = [{decisionId: 'decision-open', runId: 'run-open', kind: 'permission',
        question: '允许执行这条命令吗？', options: [{id: 'allow_once', label: '允许一次'},
            {id: 'reject', label: '拒绝'}], questions: [], deliveryState: 'QUEUED', answer: null}];
    return snapshot;
}

test('anEmptyOrKeylessTurnIsRefusedAndNeverTouchesTheConversation', async t => {
    const {call, first, snapshot} = fixtureApi(t);
    const before = first.lastUsedAt;
    const runs = snapshot.runs.length;
    const messages = snapshot.messages.length;

    const empty = await call(`/conversations/${first.conversationId}/messages`, 'POST',
        {text: '   ', execution: {}, attachmentIds: []}, 'key-empty');
    assert.equal(empty.status, 400, '空消息不是一次受理：服务端返回 400');
    const keyless = await call(`/conversations/${first.conversationId}/messages`, 'POST',
        {text: '这条消息没有幂等键', execution: {}, attachmentIds: []});
    assert.equal(keyless.status, 400, '没有 Idempotency-Key 的请求不受理');

    assert.equal(first.lastUsedAt, before, '被拒绝的消息不刷新用户操作时间');
    assert.equal(snapshot.runs.length, runs, '被拒绝的消息不产生运行');
    assert.equal(snapshot.messages.length, messages, '被拒绝的消息不产生消息行');
});

test('aLockedConversationRefusesAConfigurationChangeWithoutChangingAnything', async t => {
    const {call, first} = fixtureApi(t, data => {
        data.conversationsByProject[data.projects[0].projectId][0].executionState = 'LOCKED';
    });
    const before = {modelId: first.modelId, thoughtLevel: first.thoughtLevel,
        revision: first.executionRevision, lastUsedAt: first.lastUsedAt};

    const refused = await call(`/conversations/${first.conversationId}/execution`, 'PUT',
        {modelId: 'another-model', thoughtLevel: 'high'});
    assert.equal(refused.status, 409, '第一个被受理的消息已经冻结了配置');
    assert.equal((await refused.json()).code, 'CONVERSATION_EXECUTION_LOCKED');
    assert.deepEqual({modelId: first.modelId, thoughtLevel: first.thoughtLevel,
        revision: first.executionRevision, lastUsedAt: first.lastUsedAt}, before,
        '被拒绝的配置变更不改值、不改版本、不改使用时间');
});

test('aStopAnswersTheContractsOwnReceiptAndAnUnconfirmedStopKeepsTheRun', async t => {
    const stopped = fixtureApi(t, (data) => {
        const first = data.conversationsByProject[data.projects[0].projectId][0];
        data.snapshotsByConversation[first.conversationId].runs = [{runId: 'run-stop',
            conversationId: first.conversationId, projectId: first.projectId, admissionSeq: 1,
            state: 'RUNNING', revision: 2, outputComplete: false}];
    });
    const first = await stopped.call('/runs/run-stop/stop', 'POST', {});
    assert.equal(first.status, 202);
    assert.equal((await first.json()).status, 'stopped', 'StopReceipt 的已停止状态');
    const again = await stopped.call('/runs/run-stop/stop', 'POST', {});
    assert.equal((await again.json()).status, 'already-ended', '重复停止是已结束，不是再次受理');

    const unconfirmed = fixtureApi(t, (data) => {
        data.stopUnconfirmed = true;
        const row = data.conversationsByProject[data.projects[0].projectId][0];
        data.snapshotsByConversation[row.conversationId].runs = [{runId: 'run-stuck',
            conversationId: row.conversationId, projectId: row.projectId, admissionSeq: 1,
            state: 'RUNNING', revision: 2, outputComplete: false}];
    });
    const receipt = await unconfirmed.call('/runs/run-stuck/stop', 'POST', {});
    assert.equal((await receipt.json()).status, 'unconfirmed', '进程没有被证明结束');
    assert.equal(unconfirmed.snapshot.runs[0].state, 'RUNNING', 'unconfirmed 不改运行状态');
    const refused = await unconfirmed.call(`/conversations/${unconfirmed.first.conversationId}`, 'DELETE');
    assert.equal(refused.status, 409, '未结束的运行仍然拒绝移入回收站');
});

test('anAnswerIsAcceptedWith202AndNeverReplayedAsASecondAcceptance', async t => {
    const {call, first, data, snapshot} = fixtureApi(t, (data) => {
        withOpenDecision(data, data.conversationsByProject[data.projects[0].projectId][0]);
    });
    const before = first.lastUsedAt;

    const accepted = await call('/decisions/decision-open/answer', 'POST', {answer: {optionId: 'allow_once'}});
    assert.equal(accepted.status, 202, '审核接受是 202，不是 200');
    assert.equal((await accepted.json()).state, 'SENDING');
    // 审核回答不是“使用”：受理不改会话使用时间（用户口径 2026-10-30）。
    const acceptedAt = first.lastUsedAt;
    assert.equal(acceptedAt, before, '审核受理不更新用户操作时间');

    const sending = await call('/decisions/decision-open/answer', 'POST', {answer: {optionId: 'allow_once'}});
    assert.equal(sending.status, 409, 'SENDING 已经接受过，再答是冲突');
    assert.equal(first.lastUsedAt, acceptedAt, '重放不刷新用户操作时间');

    snapshot.decisions[0].deliveryState = 'DELIVERED';
    const replay = await call('/decisions/decision-open/answer', 'POST', {answer: {optionId: 'allow_once'}});
    assert.equal(replay.status, 202, '已送达 + 相同答案是成功的重放');
    assert.equal((await replay.json()).state, 'DELIVERED');
    assert.equal(first.lastUsedAt, acceptedAt, '成功重放也不刷新用户操作时间');

    const different = await call('/decisions/decision-open/answer', 'POST', {answer: {optionId: 'reject'}});
    assert.equal(different.status, 409, '已送达但答案不同是冲突');
    assert.equal(first.lastUsedAt, acceptedAt);
    assert.equal(data.snapshotsByConversation[first.conversationId].decisions[0].answer.optionId, 'allow_once',
        '存的仍是第一次被接受的答案');
});
