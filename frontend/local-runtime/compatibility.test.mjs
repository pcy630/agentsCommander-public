import assert from 'node:assert/strict';
import {once} from 'node:events';
import {request} from 'node:http';
import test from 'node:test';
import {installApiStub} from '../e2e/api-stub.ts';
import {API_FIXTURES} from '../e2e/fixtures.ts';
import {createLocalStore} from './store.mjs';
import {createLocalRuntimeServer} from './http.mjs';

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
    return {data, call, first: data.conversationsByProject[data.projects[0].projectId][0],
        second: data.conversationsByProject[data.projects[0].projectId][1]};
}

test('fixture usage time: only the first acceptance of a new message moves it; touch is read-only', async t => {
    const {data, call, first, second} = fixtureApi(t);
    const listPath = `/projects/${first.projectId}/conversations`;
    // 兼容路由只读：旧客户端的 touch 不再写使用时间（用户口径 2026-10-30）。
    const touchedResponse = await call(`/conversations/${second.conversationId}/touch`, 'POST', {});
    assert.equal(touchedResponse.status, 200);
    assert.equal((await touchedResponse.json()).lastUsedAt, second.lastUsedAt);
    assert.equal((await (await call(listPath)).json())[0].conversationId, first.conversationId);
    const untouched = (await (await call(`/conversations/${second.conversationId}`)).json()).lastUsedAt;
    await call(`/conversations/${second.conversationId}/events`);
    await call(`/conversations/${second.conversationId}/execution`, 'PUT', {modelId: 'changed', thoughtLevel: null});
    assert.equal((await (await call(`/conversations/${second.conversationId}`)).json()).lastUsedAt, untouched);
    const body = {text: 'accepted once', execution: {}, attachmentIds: []};
    assert.equal((await call(`/conversations/${first.conversationId}/messages`, 'POST', body, 'once')).status, 202);
    const accepted = (await (await call(listPath)).json())[0];
    assert.equal(accepted.conversationId, first.conversationId);
    const replay = await (await call(`/conversations/${first.conversationId}/messages`, 'POST', body, 'once')).json();
    assert.equal(replay.replay, true);
    assert.equal((await (await call(listPath)).json())[0].lastUsedAt, accepted.lastUsedAt);
    data.submitError = {status: 409, code: 'STATE_CONFLICT'};
    assert.equal((await call(`/conversations/${second.conversationId}/messages`, 'POST', body, 'failed')).status, 409);
    assert.equal((await (await call(`/conversations/${second.conversationId}`)).json()).lastUsedAt, untouched);
    assert.deepEqual(window.__e2eApi.unexpected, []);
});

test('fixture recycle bin hides contents and writes, preserves history, and restores without touching', async t => {
    const {call, first, second} = fixtureApi(t);
    const path = `/conversations/${first.conversationId}`;
    const listPath = `/projects/${first.projectId}/conversations`;
    const before = await (await call(`${path}/events`)).json();
    assert.equal((await call(path, 'DELETE')).status, 204);
    const deleted = await (await call(`${listPath}?deleted=true`)).json();
    assert.equal(deleted.length, 1);
    assert.equal(deleted[0].conversationId, first.conversationId);
    assert.ok(deleted[0].deletedAt);
    assert.equal((await call(path, 'DELETE')).status, 204);
    assert.equal((await (await call(`${listPath}?deleted=true`)).json())[0].deletedAt, deleted[0].deletedAt);
    assert.ok((await (await call(listPath)).json()).every(c => c.conversationId !== first.conversationId));
    for (const [suffix, method, body] of [['', 'GET'], ['/events', 'GET'], ['/history', 'GET'],
        ['/touch', 'POST', {}], ['/execution', 'PUT', {}], ['/messages', 'POST', {}],
        ['/attachments', 'POST', {}], ['/attachments/missing', 'GET']]) {
        assert.equal((await call(`${path}${suffix}`, method, body)).status, 404, `${method} ${suffix}`);
    }
    assert.equal((await call(`${path}/restore`, 'POST', {})).status, 200);
    const after = await (await call(`${path}/events`)).json();
    assert.deepEqual(after.messages, before.messages);
    assert.equal(after.conversation.lastUsedAt, before.conversation.lastUsedAt);
    assert.equal(after.conversation.deletedAt, null);
    assert.equal((await call(`${path}/restore`, 'POST', {})).status, 200);
    assert.equal((await call('/conversations/missing', 'DELETE')).status, 404);
    assert.equal((await call(`${listPath}?deleted=invalid`)).status, 400);
    assert.equal((await call(`/conversations/${second.conversationId}/events`)).status, 200);
    assert.deepEqual(window.__e2eApi.unexpected, []);
});

test('fixture review fact follows answerable QUEUED decisions and clears only after all accepts', async t => {
    const {data, call, first} = fixtureApi(t, data => {
        const snapshot = Object.values(data.snapshotsByConversation)[0];
        snapshot.runs = [{runId: 'run-review', projectId: snapshot.conversation.projectId,
            conversationId: snapshot.conversation.conversationId, admissionSeq: 1,
            state: 'WAITING', revision: 1, outputComplete: false}];
        snapshot.decisions = ['one', 'two'].map(decisionId => ({decisionId, runId: 'run-review',
            kind: 'permission', question: 'Proceed?', options: [{id: 'yes', label: 'Yes'}],
            answer: null, deliveryState: 'QUEUED'}));
    });
    const path = `/conversations/${first.conversationId}`;
    const view = async () => (await (await call(path)).json());
    assert.equal((await view()).awaitingReview, true);
    await call(`${path}/touch`, 'POST', {});
    assert.equal((await view()).awaitingReview, true);
    assert.equal((await call(path, 'DELETE')).status, 409);
    data.answerError = {status: 503, code: 'UNAVAILABLE'};
    assert.equal((await call('/decisions/one/answer', 'POST', {answer: {optionId: 'yes'}})).status, 503);
    assert.equal((await view()).awaitingReview, true);
    assert.equal((await call('/decisions/one/answer', 'POST', {answer: {optionId: 'yes'}})).status, 202);
    assert.equal((await view()).awaitingReview, true);
    // A claimed (SENDING) answer is not re-answerable, even with the same body; it is not a delivery replay.
    assert.equal((await call('/decisions/one/answer', 'POST', {answer: {optionId: 'yes'}})).status, 409);
    assert.equal((await view()).awaitingReview, true);
    assert.equal((await call('/decisions/two/answer', 'POST', {answer: {optionId: 'yes'}})).status, 202);
    const accepted = await view();
    assert.equal(accepted.awaitingReview, false);
    const snapshot = await (await call(`${path}/events`)).json();
    assert.ok(snapshot.decisions.every(d => d.deliveryState === 'SENDING'));
    assert.equal((await call('/decisions/two/answer', 'POST', {answer: {optionId: 'yes'}})).status, 409);
    assert.equal((await view()).lastUsedAt, accepted.lastUsedAt);
    assert.deepEqual(window.__e2eApi.unexpected, []);
});

test('fixture review replay mirrors the server: DELIVERED same answer 202, different answer 409', async t => {
    const {data, call, first} = fixtureApi(t, data => {
        const snapshot = Object.values(data.snapshotsByConversation)[0];
        snapshot.closedDecisions = [{decisionId: 'done', runId: 'run-review', kind: 'permission',
            question: 'Proceed?', options: [{id: 'yes', label: 'Yes'}, {id: 'no', label: 'No'}],
            answer: {kind: 'permission', optionId: 'yes'}, deliveryState: 'DELIVERED'}];
    });
    const path = `/conversations/${first.conversationId}`;
    const before = (await (await call(path)).json()).lastUsedAt;
    const replay = await call('/decisions/done/answer', 'POST', {answer: {optionId: 'yes'}});
    assert.equal(replay.status, 202);
    assert.equal((await replay.json()).state, 'DELIVERED');
    assert.equal((await call('/decisions/done/answer', 'POST', {answer: {optionId: 'no'}})).status, 409);
    assert.equal((await (await call(path)).json()).lastUsedAt, before,
        'a replay is not a second acceptance and must not move the order time');
    assert.deepEqual(window.__e2eApi.unexpected, []);
});

function localStore(t, run = async ({onEvent}) => onEvent({kind: 'assistant', id: 'answer', text: 'kept'})) {
    let tick = Date.parse('2026-10-29T00:00:00Z');
    const store = createLocalStore({root: process.cwd(), now: () => new Date(tick).toISOString(),
        runner: {describe: () => ({}), validate() {}, run, async close() {}}});
    t.after(() => store.close());
    return {store, advance: value => {tick += value;}};
}

test('legacy local preview soft deletion retains transcript; failed/replayed submits do not touch', async t => {
    const {store, advance} = localStore(t);
    const session = store.snapshot().sessions[0];
    assert.equal(session.deletedAt, null);
    assert.equal(session.awaitingReview, false); // This runner exposes no decision-answer workflow.
    advance(1000);
    const body = {text: 'retained user message', approvalMode: 'read-only'};
    const receipt = store.submit(session.sessionId, body, 'one');
    await new Promise(resolve => setImmediate(resolve));
    const acceptedAt = store.snapshot().sessions.find(s => s.sessionId === session.sessionId).lastUsedAt;
    advance(1000);
    store.submit(session.sessionId, body, 'one');
    assert.throws(() => store.submit(session.sessionId, {text: ''}, 'bad'));
    assert.equal(store.snapshot().sessions.find(s => s.sessionId === session.sessionId).lastUsedAt, acceptedAt);
    const before = store.snapshot();
    store.trashSession(session.sessionId);
    assert.ok(!store.snapshot().sessions.some(s => s.sessionId === session.sessionId));
    assert.ok(!store.snapshot().events.some(e => e.sessionId === session.sessionId));
    const deleted = store.listSessions(true)[0];
    assert.ok(deleted.deletedAt);
    store.trashSession(session.sessionId);
    assert.equal(store.listSessions(true)[0].deletedAt, deleted.deletedAt);
    assert.throws(() => store.touchSession(session.sessionId), error => error.safeStatus === 404);
    assert.throws(() => store.task(receipt.taskId), error => error.safeStatus === 404);
    assert.throws(() => store.submit(session.sessionId, body, 'new'), error => error.safeStatus === 404);
    const restored = store.restoreSession(session.sessionId);
    assert.equal(restored.lastUsedAt, acceptedAt);
    assert.deepEqual(store.snapshot().events, before.events);
    assert.deepEqual(store.task(receipt.taskId), before.tasks[0]);
    advance(-10000);
    assert.equal(store.touchSession(session.sessionId).lastUsedAt, acceptedAt,
        'legacy open/touch is read-only and must not move the order time');
    assert.equal(store.listSessions()[0].lastUsedAt, acceptedAt);
});

test('legacy local preview refuses running and stopping tasks until cleanup finishes', async t => {
    let release;
    const {store} = localStore(t, ({signal}) => new Promise(resolve => {
        release = resolve;
        signal.addEventListener('abort', resolve, {once: true});
    }));
    const sessionId = store.snapshot().sessions[0].sessionId;
    const receipt = store.submit(sessionId, {text: 'running'}, 'one');
    await new Promise(resolve => setImmediate(resolve));
    assert.throws(() => store.trashSession(sessionId), error => error.safeStatus === 409);
    store.cancel(receipt.taskId);
    assert.throws(() => store.trashSession(sessionId), error => error.safeStatus === 409);
    release();
    await new Promise(resolve => setImmediate(resolve));
    store.trashSession(sessionId);
    assert.equal(store.listSessions(true).length, 1);
});

test('legacy local HTTP keeps CSRF protection and returns empty 204 for repeat soft deletion', async t => {
    const {store} = localStore(t);
    const server = createLocalRuntimeServer({store, allowedHosts: ['127.0.0.1'],
        allowedOrigins: ['http://127.0.0.1'], token: 'test-csrf'});
    server.listen(0, '127.0.0.1');
    await once(server, 'listening');
    t.after(() => new Promise(resolve => server.close(resolve)));
    const base = `http://127.0.0.1:${server.address().port}`;
    const sessionId = store.snapshot().sessions[0].sessionId;
    const acceptedAt = store.snapshot().sessions[0].lastUsedAt;
    const call = (path, method = 'GET', csrf = 'test-csrf') => new Promise((resolve, reject) => {
        const req = request(base + path, {method, headers: {
            Host: '127.0.0.1', Origin: 'http://127.0.0.1', 'X-CSRF-Token': csrf,
            'Content-Type': 'application/json'}}, res => {
            const chunks = [];
            res.on('data', chunk => chunks.push(chunk));
            res.on('end', () => resolve(new Response(res.statusCode === 204 ? null : Buffer.concat(chunks),
                {status: res.statusCode, headers: res.headers})));
        });
        req.on('error', reject);
        req.end(method === 'POST' ? '{}' : undefined);
    });
    assert.equal((await call(`/api/sessions/${sessionId}/touch`, 'POST')).status, 200);
    assert.equal((await (await call('/api/sessions')).json())[0].lastUsedAt, acceptedAt,
        'the legacy HTTP touch route is a read-only compatibility response');
    assert.equal((await call(`/api/sessions/${sessionId}`, 'DELETE', 'bad')).status, 403);
    for (let i = 0; i < 2; i++) {
        const response = await call(`/api/sessions/${sessionId}`, 'DELETE');
        assert.equal(response.status, 204);
        assert.equal(await response.text(), '');
    }
    assert.equal((await (await call('/api/sessions?deleted=true')).json()).length, 1);
    assert.equal((await call(`/api/sessions/${sessionId}/touch`, 'POST')).status, 404);
    assert.equal((await call(`/api/sessions/${sessionId}/restore`, 'POST')).status, 200);
    assert.equal((await call('/api/sessions/missing', 'DELETE')).status, 404);
});
