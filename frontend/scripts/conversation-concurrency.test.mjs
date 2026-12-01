import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {createRequire} from 'node:module';
import * as lifecycle from '../src/app/conversation-lifecycle.mjs';
import * as decisionForm from '../src/app/decision-form.mjs';
import {createAnswerSender} from '../src/app/decision-form.mjs';
import {answerBlock} from '../src/app/projection.mjs';
import {lockedRuns, recordStop, refuseStop, releaseEnded, unacceptedStop} from '../src/app/stop-attempts.mjs';
import {createSnapshotGuard} from '../src/app/navigation-generation.mjs';

// The contracts toolchain pins a TypeScript build with the classic compiler API; the workspace's own
// `typescript` is the newer native build, whose JS surface no longer exposes `createSourceFile`.
const require = createRequire(import.meta.url);
const ts = require('../tools/contracts/node_modules/typescript/lib/typescript.js');

/**
 * 并发与归属的回归测试（审查 R-01–R-05 + UX-01 两个反例）。
 *
 * <p>这里跑的是**当前 App.tsx 的真实函数体**：用 TypeScript 的 AST 取出命名函数/`useCallback` 的箭头
 * 函数，配真实的 `conversation-lifecycle.mjs` / `decision-form.mjs`，再用受控 Promise 驱动状态写入。
 * 不启动 React、Vite、浏览器或后端，也不改产品文件。这样修的是生产代码，不是让旧快照脚本变绿。
 *
 * <p>每个用例对应一条已确认的并发反例：
 * <ul>
 *   <li>R-01 切项目后旧项目的回收站不能留下；</li>
 *   <li>R-02 未知删除必须拿到一次删除之后的权威读取，并完成选中/本地工作对账；</li>
 *   <li>R-03 打开的回包乱序时按服务端 `lastUsedAt` 排序，旧回包不能降级；</li>
 *   <li>R-04 审核响应丢失是“待确认”，要主动重读，不是可重试的失败；</li>
 *   <li>R-05 旧项目的读取失败不能改新项目的列表状态；</li>
 *   <li>UX-01 恢复的对账子读取受恢复归属约束，且忙槽也要真的补读。</li>
 * </ul>
 */

const source = readFileSync(new URL('../src/app/App.tsx', import.meta.url), 'utf8');
const ast = ts.createSourceFile('App.tsx', source, ts.ScriptTarget.Latest, true, ts.ScriptKind.TSX);

/** 取出一个生产函数体：函数声明本身，或 `const x = useCallback(<arrow>, [...])` 的箭头函数。 */
function production(name) {
    let found;
    const visit = node => {
        if (ts.isFunctionDeclaration(node) && node.name?.getText(ast) === name) found = node;
        if (ts.isVariableDeclaration(node) && node.name?.getText(ast) === name
            && node.initializer && ts.isCallExpression(node.initializer)) {
            found = node.initializer.arguments[0];
        }
        ts.forEachChild(node, visit);
    };
    visit(ast);
    assert.ok(found, `App.tsx 里存在生产函数 ${name}`);
    return found.getText(ast);
}

/** 项目切换的 effect：它的函数体里有 `lists.enter(projectId)`。 */
function projectEffect() {
    let found;
    const visit = node => {
        if (ts.isCallExpression(node) && node.expression.getText(ast) === 'useEffect'
            && node.arguments[0]?.getText(ast).includes('lists.enter(projectId)')) found = node.arguments[0];
        ts.forEachChild(node, visit);
    };
    visit(ast);
    assert.ok(found, '项目列表 effect 存在');
    return found.getText(ast);
}

/** 列表轮询 + 页面可见性 effect：它的函数体里有 `visibilitychange`。 */
function visibilityEffect() {
    let found;
    const visit = node => {
        if (ts.isCallExpression(node) && node.expression.getText(ast) === 'useEffect'
            && node.arguments[0]?.getText(ast).includes("addEventListener('visibilitychange'")) {
            found = node.arguments[0];
        }
        ts.forEachChild(node, visit);
    };
    visit(ast);
    assert.ok(found, '可见性重读 effect 存在');
    return found.getText(ast);
}

/** 导航 effect：切项目/切会话时作废离开页的忙态票据。 */
function busyEffect() {
    let found;
    const visit = node => {
        if (ts.isCallExpression(node) && node.expression.getText(ast) === 'useEffect'
            && node.arguments[0]?.getText(ast).includes('releaseBusy()')) found = node.arguments[0];
        ts.forEachChild(node, visit);
    };
    visit(ast);
    assert.ok(found, '导航释放忙态的 effect 存在');
    return found.getText(ast);
}

function compile(text, env) {
    const js = ts.transpileModule(`const probe = ${text};`, {
        compilerOptions: {target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.None},
    }).outputText;
    return new Function(...Object.keys(env), `${js}\nreturn probe;`)(...Object.values(env));
}

const deferred = () => {
    let resolve;
    let reject;
    const promise = new Promise((done, fail) => {
        resolve = done;
        reject = fail;
    });
    return {promise, resolve, reject};
};

const row = (id, extra = {}) => ({conversationId: id, projectId: 'A', title: id, titleSource: 'AUTO',
    lastUsedAt: '2026-10-29T00:00:00Z', createdAt: '2026-10-29T00:00:00Z', deletedAt: null,
    awaitingReview: false, executionState: 'LOCKED', executionRevision: 1, archived: false, ...extra});

/**
 * 一页的状态与写入口，形状和 `App` 里的一模一样；`writes` 记录每次状态写入，用来断言“什么都没写”。
 */
function harness(core = {}) {
    const state = {
        projectId: 'A',
        conversations: [row('a'), row('b')],
        conversationId: 'a',
        trash: [row('trash-A', {deletedAt: '2026-10-29T01:00:00Z'})],
        phases: {active: 'ready', trash: 'ready'},
        stale: {active: false, trash: false},
        sync: {},
        error: '', notice: '', trashNotice: '', restoreState: null, trashOpen: false,
        busy: false, drafts: {d: {answers: {}}}, pending: null, unconfirmed: {}, answerNotice: null,
        stopPending: {},
        writes: [], forgotten: [], refreshes: 0, listRefreshes: 0,
    };
    const setter = key => value => {
        state.writes.push(key);
        state[key] = typeof value === 'function' ? value(state[key]) : value;
    };
    const env = {
        ...lifecycle,
        ...decisionForm,
        core: {
            listConversations: async () => [],
            restoreConversation: async () => row('trash-A'),
            trashConversation: async () => {},
            answerDecision: async () => ({}),
            ...core,
        },
        projectRef: {current: state.projectId},
        conversationsRef: {current: state.conversations},
        conversationIdRef: {current: state.conversationId},
        targetRef: {current: null},
        // The answer entry reads the run that owns a question; this harness answers questions whose run it
        // does not model, so the snapshot stays empty and the entry behaves exactly as before.
        snapshotRef: {current: {runs: [], decisions: [], closedDecisions: []}},
        stopPendingRef: {current: {}},
        answerBlock,
        /** 停止事实是按 run 记录的表，连同它的小函数一起给真生产代码用。 */
        recordStop,
        refuseStop,
        releaseEnded,
        lockedRuns,
        unacceptedStop,
        stopAttempts: {current: 0},
        /** 停止的目标 run：真实组件里由 `stopTarget` 从快照算出来。 */
        stoppable: {runId: 'r1'},
        trashRef: {current: state.trash},
        lists: lifecycle.createListGuard(),
        restores: lifecycle.createRestoreGuard(),
        listReads: {current: new Map()},
        listPhaseRef: {current: state.phases},
        listStaleRef: {current: state.stale},
        trashEntryTrigger: {current: null},
        snapshots: createSnapshotGuard(),
        unconfirmedRef: {current: state.unconfirmed},
        busyOps: {current: {seq: 0, active: new Set()}},
        trashBusy: false,
        setListPhases: setter('phases'),
        setListSync: setter('sync'),
        setListStale: setter('stale'),
        setConversations: setter('conversations'),
        setConversationId: setter('conversationId'),
        setTrash: setter('trash'),
        setProjectId: setter('projectId'),
        setSnapshot: setter('snapshot'),
        setTrashOpen: setter('trashOpen'),
        setTrashing() {},
        setNotice: setter('notice'),
        setAnswerNotice: setter('answerNotice'),
        setError: setter('error'),
        setRestoreState: setter('restoreState'),
        setTrashNotice: setter('trashNotice'),
        setTrashBusy: setter('trashBusy'),
        setBusy: setter('busy'),
        setDrafts: setter('drafts'),
        setPending: setter('pending'),
        setUnconfirmedState: setter('unconfirmed'),
        setStopPending: setter('stopPending'),
        setDeliveryBusy() {},
        forgetConversationWork: id => state.forgotten.push(id),
        focusAfterTrash() {},
        closeTrashConfirm() {},
        setNav() {},
        selectConversation: () => 'closed',
        message: error => error?.message ?? 'error',
        refresh: async () => { state.refreshes += 1; return true; },
        refreshConversations: async () => { state.listRefreshes += 1; },
        core_: null,
    };
    env.setListPhase = compile(production('setListPhase'), env);
    env.beginBusy = compile(production('beginBusy'), env);
    env.endBusy = compile(production('endBusy'), env);
    env.releaseBusy = compile(production('releaseBusy'), env);
    env.exitDirectedAnswer = compile(production('exitDirectedAnswer'), env);
    // React 每次渲染把 state 同步到 ref；这里用 setter 模拟那次渲染，好让 sender 的 blocked 谓词
    // 读到和页面一样的最新值。
    env.setUnconfirmed = value => {
        env.setUnconfirmedState(value);
        env.unconfirmedRef.current = state.unconfirmed;
    };
    env.reconcileSelection = compile(production('reconcileSelection'), env);
    env.readConversations = compile(production('readConversations'), env);
    env.settleRestored = compile(production('settleRestored'), env);
    env.settleReconciled = compile(production('settleReconciled'), env);
    env.reconcileTrash = compile(production('reconcileTrash'), env);
    env.recheckRestore = compile(production('recheckRestore'), env);
    env.lists.enter('A');
    env.snapshots.enter('a');
    return {env, state};
}

test('R-01：新项目首读失败时不能展示上一个项目的回收站', async () => {
    const {env, state} = harness({listConversations: async () => {
        throw new Error('B unavailable');
    }});
    compile(production('chooseProject'), env)('B');
    env.projectRef.current = 'B'; // React 在 effect 之前先更新 ref。
    compile(projectEffect(), {...env, projectId: 'B'})();
    await new Promise(resolve => setImmediate(resolve));

    assert.deepEqual(state.trash, [], '切项目时清空：B 首读失败也只显示 B 的错误，不显示 A 的条目');
    assert.equal(state.phases.trash, 'error');
    assert.equal(state.phases.active, 'error');
});

test('R-02：未知删除遇到在飞列表时仍拿到删除之后的权威读取，并完成对账', async () => {
    const oldList = deferred();
    let activeReads = 0;
    const {env, state} = harness({listConversations: async (_project, deleted) => {
        if (deleted) return [row('a', {deletedAt: '2026-10-29T01:00:00Z'})];
        activeReads += 1;
        return activeReads === 1 ? oldList.promise : [row('b')];
    }});
    const oldRead = env.readConversations(lifecycle.LIST_ACTIVE);
    await compile(production('reconcileTrash'), env)('a'); // 服务端已删除，响应丢了。
    oldList.resolve([row('a'), row('b')]);
    await oldRead;

    assert.equal(state.conversationId, 'b', '确认已删除后选中剩下的首条');
    assert.deepEqual(state.forgotten, ['a'], '本地工作按成功移入的规则停掉');
    assert.deepEqual(state.conversations.map(item => item.conversationId), ['b'],
        '删除前的旧列表答案不能复活条目');
    assert.ok(activeReads > 1, '对账必须真的补读，不能把被跳过的读取当成服务端事实');
});

test('R-02b：移入返回 404 时也立即对账，而不是只提示“会重新读取”', async () => {
    let activeReads = 0;
    const {env, state} = harness({
        trashConversation: async () => {
            const error = new Error('gone');
            error.status = 404;
            error.code = 'NOT_FOUND';
            throw error;
        },
        listConversations: async (_project, deleted) => {
            if (deleted) return [];
            activeReads += 1;
            return [row('b')];
        },
    });
    await compile(production('moveToTrash'), env)(row('a'));

    assert.ok(activeReads > 0, '404 之后要读一次服务端，而不是停在文案上');
    assert.equal(state.conversationId, 'b', '列表里没有 a 了，选中跟着列表走');
    assert.deepEqual(state.forgotten, ['a']);
});

test('R-03：点击会话只改选中，不发任何请求、不重排列表', async () => {
    const {env, state} = harness({});
    const before = state.conversations.map(item => [item.conversationId, item.lastUsedAt]);
    compile(production('openConversation'), env)('b');

    assert.equal(state.conversationId, 'b', '选中跟着点击走');
    assert.deepEqual(state.conversations.map(item => [item.conversationId, item.lastUsedAt]), before,
        '打开不是使用：顺序与使用时间都不变');
    assert.deepEqual(state.writes.filter(key => key === 'conversations'), [], '打开不写列表');
});

test('R-03a：旧的列表读取不能覆盖更新的列表事实（标题/红点/时间）', async () => {
    const held = deferred();
    const {env, state} = harness({listConversations: async () => held.promise});
    const stale = env.readConversations(lifecycle.LIST_ACTIVE, {fresh: true});
    await new Promise(resolve => setImmediate(resolve));

    // 更新的权威读取先提交：新标题、红点、时间。
    state.conversations = [row('a', {lastUsedAt: '2026-10-29T05:00:00Z', title: '服务器上更新的标题',
        awaitingReview: true}), row('b')];
    env.conversationsRef.current = state.conversations;
    env.lists.enter('A');
    const newer = deferred();
    env.core.listConversations = async () => [row('a', {lastUsedAt: '2026-10-29T05:00:00Z',
        title: '服务器上更新的标题', awaitingReview: true}), row('b')];
    await env.readConversations(lifecycle.LIST_ACTIVE, {fresh: true});

    const acceptedSync = state.sync.active;
    assert.equal(acceptedSync.projectId, 'A');
    const syncWrites = state.writes.filter(key => key === 'sync').length;
    // 放回旧正文：它比新读取旧，不得把行事实改回去。
    held.resolve([row('a', {lastUsedAt: '2026-10-29T01:00:00Z', title: '旧标题', awaitingReview: false}), row('b')]);
    assert.equal(await stale, null, '旧代次的答案不提交');
    assert.equal(state.sync.active, acceptedSync);
    assert.equal(state.writes.filter(key => key === 'sync').length, syncWrites);
    const a = state.conversations.find(item => item.conversationId === 'a');
    assert.equal(a.lastUsedAt, '2026-10-29T05:00:00Z', '旧读取不能把时间改回去');
    assert.equal(a.title, '服务器上更新的标题', '旧读取不能把标题改回去');
    assert.equal(a.awaitingReview, true, '旧读取不能清掉较新的红点');
});

test('R-04：审核响应丢失是“待确认”，要重读而不是宣布失败', async () => {
    let posts = 0;
    const {env, state} = harness({answerDecision: async () => {
        posts += 1;
        throw new TypeError('Failed to fetch');
    }});
    env.refresh = async () => { state.refreshes += 1; return false; }; // 核对读也失败
    const answer = compile(production('answer'), env);
    const sender = createAnswerSender(answer, {blocked: id => Boolean(env.unconfirmedRef.current[id])});
    const decision = {decisionId: 'd', deliveryState: 'QUEUED', options: [{id: 'yes', label: 'Yes'}]};
    const result = await sender(decision, {optionId: 'yes', answers: {}});

    assert.equal(posts, 1);
    assert.equal(result.status, 'UNKNOWN', '响应丢失不等于被拒绝');
    assert.ok(state.refreshes > 0, '必须主动核对服务端事实');
    assert.ok(state.unconfirmed.d, '结果待确认的决策被记住，卡片保持锁定');
    // 待确认提示走自己的状态，不借用页面错误条（核对失败/成功不能抹掉其它操作的错误）。
    assert.equal(state.answerNotice.decisionId, 'd');
    assert.equal(state.answerNotice.failed, true, '核对失败后提示变为“请重新核对”');
    assert.doesNotMatch(state.error, /核对|待确认/, '页面错误条不被这条提示占用');
    assert.deepEqual(Object.keys(state.drafts), ['d'], '草稿保留，不因未知结果被清掉');

    // R-04a：核对失败后，第二次提交必须被 sender 自己拒绝（不产生第二次 POST）。
    const again = await sender(decision, {optionId: 'yes', answers: {}});
    assert.equal(again.status, 'BUSY', '结果待确认期间不重发');
    assert.equal(posts, 1, '第二次点击没有发出 POST');
});

test('R-04a：核对成功并确认仍可回答后才解锁', async () => {
    let posts = 0;
    let snapshots = 0;
    const {env, state} = harness({answerDecision: async () => {
        posts += 1;
        throw new TypeError('Failed to fetch');
    }});
    // 第一次核对失败，第二次成功：锁在成功之前不会释放。
    env.refresh = async () => { state.refreshes += 1; return ++snapshots > 1; };
    const answer = compile(production('answer'), env);
    const sender = createAnswerSender(answer, {blocked: id => Boolean(env.unconfirmedRef.current[id])});
    const decision = {decisionId: 'd', deliveryState: 'QUEUED', options: [{id: 'yes', label: 'Yes'}]};
    await sender(decision, {optionId: 'yes', answers: {}});
    assert.ok(state.unconfirmed.d, '核对失败时锁保持');

    // 解锁只能由一次成功的 snapshot 完成：这里模拟 applySnapshot 的清理。
    const snapshotGuard = env.snapshots;
    const ticket = snapshotGuard.begin();
    assert.equal(snapshotGuard.commit(ticket), true);
    env.setUnconfirmed({});
    assert.equal((await sender(decision, {optionId: 'yes', answers: {}})).status, 'UNKNOWN');
    assert.equal(posts, 2, '确认仍可回答后，用户可以有意重答一次');
});

test('R-04b：旧会话的未知回执不污染新页面，也不把新页面读取当作核对', async () => {
    const held = deferred();
    let posts = 0;
    const {env, state} = harness({answerDecision: async () => {
        posts += 1;
        return held.promise;
    }});
    const answer = compile(production('answer'), env);
    const sender = createAnswerSender(answer);
    const pending = sender({decisionId: 'd', deliveryState: 'QUEUED', options: [{id: 'yes', label: 'Yes'}]},
        {optionId: 'yes', answers: {}});
    await new Promise(resolve => setImmediate(resolve));

    // The page moves to another conversation before the answer comes back.
    env.conversationIdRef.current = 'b';
    env.snapshots.enter('b');
    state.error = '';
    state.refreshes = 0;
    state.listRefreshes = 0;
    held.reject(new TypeError('Failed to fetch'));
    const result = await pending;

    assert.equal(posts, 1);
    assert.equal(result.status, 'UNKNOWN');
    assert.equal(state.error, '', '旧会话的失败不写到新页面的错误条');
    assert.equal(state.refreshes, 0, '不把新页面的快照当作旧答案的核对');
    assert.equal(state.listRefreshes, 0, '不为旧答案读新页面的列表');
    assert.ok(state.unconfirmed.d, '锁按 decision 记住，回到旧会话时仍然有效');
});

test('D7-2：待确认提示由锁派生，核对成功后自动消失且不占用页面错误条', () => {
    // 渲染条件：提示的会话、锁记录的会话、当前会话三者一致，且该 decision 仍待确认。
    // 锁被成功快照解开后提示自然不再出现；错误的元数据也不能把提示贴到别的页面上。
    assert.match(source,
        /answerNotice && unconfirmed\[answerNotice\.decisionId\]\s*&& unconfirmed\[answerNotice\.decisionId\]\.conversationId === answerNotice\.conversationId\s*&& answerNotice\.conversationId === conversationId/,
        '提示必须同时受“仍待确认”和“仍是当前会话（且与锁记录一致）”约束');
    // 核对路径不再写 error：成功/失败都不能抹掉其它操作的错误。
    assert.doesNotMatch(source, /setError\(ANSWER_UNCONFIRMED_TEXT\)/);
    assert.doesNotMatch(source, /setError\(ANSWER_RECHECK_FAILED_TEXT\)/);
    assert.doesNotMatch(production('recheckAnswer'), /setError/, '重新核对不动页面错误条');
});

test('D8-M1：切项目后迟到的“重新核对”不写新页面提示、不替它读列表，锁留在原会话', async () => {
    const held = deferred();
    let reads = 0;
    const {env, state} = harness({answerDecision: async () => {
        throw new TypeError('Failed to fetch');
    }});
    // 第一次核对（answer 内自动）失败；第二次（手动“重新核对”）挂起。
    env.refresh = async () => { reads += 1; return reads > 1 ? held.promise : false; };
    const answer = compile(production('answer'), env);
    const sender = createAnswerSender(answer, {blocked: id => Boolean(env.unconfirmedRef.current[id])});
    const decision = {decisionId: 'd', deliveryState: 'QUEUED', options: [{id: 'yes', label: 'Yes'}]};
    await sender(decision, {optionId: 'yes', answers: {}});
    assert.equal(state.answerNotice.failed, true, '核对失败后提示变为“请重新核对”');

    const recheck = compile(production('recheckAnswer'), env)('d');
    await new Promise(resolve => setImmediate(resolve));

    // A → B 并选中 b：真实 chooseProject + React 式的 ref 同步 + 真实 snapshot 代次。
    compile(production('chooseProject'), env)('B');
    env.projectRef.current = 'B';
    state.conversationId = 'b';
    env.conversationIdRef.current = 'b';
    env.snapshots.enter('b');
    state.listRefreshes = 0;
    const marker = state.writes.length;

    held.resolve(false); // 旧 refresh 因代次失效返回 false
    await recheck;

    assert.deepEqual(state.writes.slice(marker), [], '迟到续体一条状态都不写（提示/忙态都不碰新页面）');
    assert.equal(state.answerNotice, null, 'B 上不显示 A 的提示');
    assert.equal(state.listRefreshes, 0, '旧续体不为 B 发起列表补读');
    assert.equal(state.busy, false, '不在 B 上留忙态');
    assert.equal(state.error, '');
    assert.ok(state.unconfirmed.d, 'A 的锁保留');
    assert.equal(state.unconfirmed.d.conversationId, 'a', '锁仍归属原会话');
    assert.equal(state.unconfirmed.d.projectId, 'A', '锁仍归属原项目');
});

test('D8-M2：迟到的受理成功按 decision 归属保留锁，重建卡片不能再发，有效快照解锁', async () => {
    const held = deferred();
    let posts = 0;
    const {env, state} = harness({answerDecision: async () => {
        posts += 1;
        return held.promise;
    }});
    env.refresh = async () => true;
    env.newestRef = {current: ''};
    env.setChangesRevision = () => {};
    const applySnapshot = compile(production('applySnapshot'), env);
    const answer = compile(production('answer'), env);
    const decision = {decisionId: 'd', deliveryState: 'QUEUED', options: [{id: 'yes', label: 'Yes'}]};
    const first = answer('d', {optionId: 'yes', answers: {}});
    await new Promise(resolve => setImmediate(resolve));

    // A→B→A：代次变了；返回页的读取发生在 POST 被受理之前，所以它读到的还是 QUEUED。
    env.snapshots.enter('b');
    env.conversationIdRef.current = 'b';
    env.snapshots.enter('a');
    env.conversationIdRef.current = 'a';
    state.conversationId = 'a';
    applySnapshot(env.snapshots.begin(), {conversation: {conversationId: 'a'},
        decisions: [{decisionId: 'd', deliveryState: 'QUEUED'}], closedDecisions: []});
    assert.equal(state.unconfirmed.d, undefined, '受理之前还没有锁');

    // 旧 POST 现在被受理成功：不写页面，但受理事实按原会话留下来。
    held.resolve({});
    await first;
    assert.equal(posts, 1);
    assert.ok(state.unconfirmed.d, '受理事实按 decision 记住');
    assert.equal(state.unconfirmed.d.conversationId, 'a', '归属原会话，不是当前页面的推断');

    // 重建的卡片（新实例、没有 sent 记忆）：页面锁让第二个 POST 被 sender 拒掉。
    const rebuilt = createAnswerSender(compile(production('answer'), env),
        {blocked: id => Boolean(env.unconfirmedRef.current[id])});
    assert.equal((await rebuilt(decision, {optionId: 'yes', answers: {}})).status, 'BUSY');
    assert.equal(posts, 1, 'ABA 返回后没有第二次 POST');

    // 回到原会话的有效新快照（服务端已 SENDING）解开锁：不会永久锁死。
    applySnapshot(env.snapshots.begin(), {conversation: {conversationId: 'a'},
        decisions: [{decisionId: 'd', deliveryState: 'SENDING'}], closedDecisions: []});
    assert.equal(state.unconfirmed.d, undefined, '有效新快照解开锁');
    // 快照仍说 QUEUED 且答案为空时也解锁（那次 POST 真的没落地）。
    env.setUnconfirmed({d: {projectId: 'A', conversationId: 'a',
        generation: env.snapshots.generation(), since: 0}});
    applySnapshot(env.snapshots.begin(), {conversation: {conversationId: 'a'},
        decisions: [{decisionId: 'd', deliveryState: 'QUEUED'}], closedDecisions: []});
    assert.equal(state.unconfirmed.d, undefined, 'QUEUED 空答案的新快照也能解锁');
});

test('D9-R1a：重入会话后手动核对失败，忙态必须收束且按钮可再点', async () => {
    const held = deferred();
    let reads = 0;
    const {env, state} = harness({answerDecision: async () => {
        throw new TypeError('Failed to fetch');
    }});
    env.refresh = async () => { reads += 1; return reads === 1 ? false : held.promise; };
    await compile(production('answer'), env)('d', {optionId: 'yes', answers: {}}).catch(() => undefined);
    assert.equal(state.busy, false, '自动核对结束时忙态已收束');
    assert.ok(state.unconfirmed.d);

    // A→B→A：真实的 conversation effect 跑两次，当前代次前进，锁里仍是旧代次。
    const navigate = compile(busyEffect(), env);
    env.snapshots.enter('b'); state.conversationId = 'b'; env.conversationIdRef.current = 'b'; navigate();
    env.snapshots.enter('a'); state.conversationId = 'a'; env.conversationIdRef.current = 'a'; navigate();
    assert.notEqual(env.snapshots.generation(), state.unconfirmed.d.generation, '锁记录的是旧代次');

    const recheck = compile(production('recheckAnswer'), env)('d');
    await new Promise(resolve => setImmediate(resolve));
    assert.equal(state.busy, true, '核对在飞时页面忙');
    held.resolve(false);
    await recheck;
    assert.equal(state.busy, false, '失败核对后忙态收束（不依赖锁的代次）');
    assert.equal(state.answerNotice.failed, true, '失败后仍给出“重新核对”');
    assert.ok(state.unconfirmed.d, '锁保留');

    // 可再点：第二次核对真的发出请求，并再次收束。
    env.refresh = async () => true;
    await compile(production('recheckAnswer'), env)('d');
    assert.equal(state.busy, false, '再次核对后忙态仍然收束');
});

test('D9-R1b：重入会话后手动核对成功读到 QUEUED，锁解开且忙态收束', async () => {
    let reads = 0;
    const {env, state} = harness({answerDecision: async () => {
        throw new TypeError('Failed to fetch');
    }});
    env.newestRef = {current: ''};
    env.setChangesRevision = () => {};
    const applySnapshot = compile(production('applySnapshot'), env);
    env.refresh = async () => {
        reads += 1;
        if (reads === 1) return false; // 自动核对失败
        applySnapshot(env.snapshots.begin(), {conversation: {conversationId: 'a'},
            decisions: [{decisionId: 'd', deliveryState: 'QUEUED'}], closedDecisions: []});
        return true;
    };
    await compile(production('answer'), env)('d', {optionId: 'yes', answers: {}}).catch(() => undefined);
    const navigate = compile(busyEffect(), env);
    env.snapshots.enter('b'); state.conversationId = 'b'; env.conversationIdRef.current = 'b'; navigate();
    env.snapshots.enter('a'); state.conversationId = 'a'; env.conversationIdRef.current = 'a'; navigate();

    await compile(production('recheckAnswer'), env)('d');
    assert.equal(state.unconfirmed.d, undefined, '成功读到 QUEUED 空答案：锁解开');
    assert.equal(state.busy, false, '成功核对后忙态收束');
    assert.equal(Boolean(state.unconfirmed[state.answerNotice?.decisionId]), false,
        '锁已解开：提示不再渲染');
});

/** 真实 JSX 条件：提示只在“锁记录、提示、当前会话”三者一致时渲染。 */
const noticeVisible = state => Boolean(state.answerNotice
    && state.unconfirmed[state.answerNotice.decisionId]
    && state.unconfirmed[state.answerNotice.decisionId].conversationId === state.answerNotice.conversationId
    && state.answerNotice.conversationId === state.conversationId);

test('D9-R1c：同项目切到另一个会话，离开页的忙态立即释放，旧续体不写新页', async () => {
    const held = deferred();
    let reads = 0;
    const {env, state} = harness({answerDecision: async () => {
        throw new TypeError('Failed to fetch');
    }});
    env.refresh = async () => { reads += 1; return reads === 1 ? false : held.promise; };
    await compile(production('answer'), env)('d', {optionId: 'yes', answers: {}}).catch(() => undefined);

    const recheck = compile(production('recheckAnswer'), env)('d');
    await new Promise(resolve => setImmediate(resolve));
    assert.equal(state.busy, true);

    // 同项目 A→B：真实 openConversation + conversation effect。
    compile(production('openConversation'), env)('b');
    state.conversationId = 'b';
    env.conversationIdRef.current = 'b';
    env.snapshots.enter('b');
    compile(busyEffect(), env)();
    assert.equal(state.busy, false, 'B 上没有正在进行的写操作：输入必须可用');

    const marker = state.writes.length;
    held.resolve(false);
    await recheck;
    assert.deepEqual(state.writes.slice(marker), [], '旧续体不在 B 上写任何状态');
    assert.equal(state.busy, false, '旧票据不能把 B 弄忙，也不能再写忙态');
    assert.equal(state.answerNotice?.conversationId, 'a', '提示仍归 A');
    assert.equal(noticeVisible(state), false, 'B 上不渲染 A 的提示');
});

test('D9-R2：A 的旧答案回执不能解开 B 正在进行的操作', async () => {
    const heldA = deferred();
    const heldB = deferred();
    const {env, state} = harness({answerDecision: async (decisionId) =>
        (decisionId === 'a-decision' ? heldA.promise : heldB.promise)});
    env.refresh = async () => true;
    const answer = compile(production('answer'), env);

    const pendingA = answer('a-decision', {optionId: 'yes', answers: {}});
    await new Promise(resolve => setImmediate(resolve));
    assert.equal(state.busy, true);

    // A→项目 B：chooseProject 作废 A 的票据。
    compile(production('chooseProject'), env)('B');
    env.projectRef.current = 'B';
    state.projectId = 'B';
    state.conversationId = 'b';
    env.conversationIdRef.current = 'b';
    env.snapshots.enter('b');
    compile(busyEffect(), env)();
    assert.equal(state.busy, false, '切走后 B 可用');

    // B 上发起自己的答案请求：它才是现在该忙的那个。
    const pendingB = answer('b-decision', {optionId: 'yes', answers: {}});
    await new Promise(resolve => setImmediate(resolve));
    assert.equal(state.busy, true, 'B 的操作在飞');

    // A 的旧回执现在到达：它只能结算自己那张已被作废的票据。
    heldA.resolve({});
    await pendingA;
    assert.equal(state.busy, true, 'B 的操作仍然忙，不被 A 的旧回执解开');

    heldB.resolve({});
    await pendingB;
    assert.equal(state.busy, false, 'B 自己的操作结束时才收束');
});

test('R-05：旧项目的读取失败不能把新项目的列表标成过期', async () => {
    const older = deferred();
    const {env, state} = harness({listConversations: async () => older.promise});
    const oldRead = env.readConversations(lifecycle.LIST_ACTIVE); // 显式刷新没有 signal。
    env.lists.enter('B');
    env.projectRef.current = 'B';
    older.reject(new Error('old A failed'));
    await oldRead;

    assert.equal(state.stale.active, false, '过期的失败和过期的成功用同一个许可');
    assert.equal(state.phases.active, 'ready', '旧项目的失败不能把新项目改成 error');
});

test('UX-01a：恢复关闭后，它的对账子读取不能再写任何状态', async () => {
    const pendingTrash = deferred();
    const {env, state} = harness({
        restoreConversation: async () => {
            throw new TypeError('Failed to fetch');
        },
        listConversations: async (_project, deleted) => (deleted ? pendingTrash.promise : []),
    });
    const restore = compile(production('restoreFromTrash'), env)(state.trash[0]);
    await new Promise(resolve => setImmediate(resolve));
    assert.equal(state.restoreState.phase, 'unknown');

    compile(production('closeTrash'), env)();
    const marker = state.writes.length;
    pendingTrash.resolve([]);
    await restore;

    assert.deepEqual(state.writes.slice(marker), [], '关闭面板之后，恢复派生的读取一条都不能提交');
});

test('UX-01b：恢复对账遇到在飞的回收站读取时仍补读一次，不用旧列表', async () => {
    const oldTrash = deferred();
    let trashReads = 0;
    const {env, state} = harness({
        restoreConversation: async () => {
            throw new TypeError('Failed to fetch');
        },
        listConversations: async (_project, deleted) => {
            if (!deleted) return [];
            trashReads += 1;
            return trashReads === 1 ? oldTrash.promise : [];
        },
    });
    const oldRead = env.readConversations(lifecycle.LIST_TRASH);
    await compile(production('restoreFromTrash'), env)(state.trash[0]);
    oldTrash.resolve([row('trash-A', {deletedAt: '2026-10-29T01:00:00Z'})]);
    await oldRead;

    assert.ok(trashReads > 1, '忙槽不是对账结果：必须真的再读一次');
    assert.deepEqual(state.trash.map(item => item.conversationId), [], '服务端说已恢复，条目就移除');
    assert.match(state.trashNotice, /已恢复/, '面板内说明恢复结果');
});

test('UX-01d：恢复对账读失败（null）不等于“仍在回收站”，保持待确认', async () => {
    const {env, state} = harness({
        restoreConversation: async () => {
            throw new TypeError('Failed to fetch');
        },
        listConversations: async () => {
            throw Object.assign(new Error('503'), {status: 503});
        },
    });
    await compile(production('restoreFromTrash'), env)(state.trash[0]);

    assert.equal(state.restoreState.phase, 'unknown', 'null 不是“仍在回收站”的证据');
    assert.match(state.restoreState.message, /未能确认/, '保留待确认与重新核对');
    assert.doesNotMatch(state.restoreState.message, /没有完成|仍在回收站/);
    assert.deepEqual(state.trash.map(item => item.conversationId), ['trash-A'], '条目保留');
});

test('UX-01e：更新的 trash 读取含有效行时，旧外层续体不得移除它', async () => {
    const held = deferred();
    let trashReads = 0;
    const {env, state} = harness({
        restoreConversation: async () => {
            throw new TypeError('Failed to fetch');
        },
        listConversations: async (_project, deleted) => {
            if (!deleted) return [];
            trashReads += 1;
            return trashReads === 1 ? held.promise : [row('trash-A', {deletedAt: '2026-10-29T02:00:00Z'})];
        },
    });
    const restore = compile(production('restoreFromTrash'), env)(state.trash[0]);
    await new Promise(resolve => setImmediate(resolve));

    // 另一个标签页又把它移入回收站：更新的读取先提交。
    await env.readConversations(lifecycle.LIST_TRASH, {fresh: true});
    assert.ok(state.trash.some(item => item.conversationId === 'trash-A'), '新事实已上屏');
    held.resolve([]);
    await restore;

    assert.ok(state.trash.some(item => item.conversationId === 'trash-A'),
        '旧数组的外层续体不能用它删掉更新的行');
    assert.doesNotMatch(state.trashNotice, /已恢复/, '不能宣告一次被取代的恢复成功');
});

test('D6-4：页面重新可见时的 trash 重读不被在飞派生读吞掉，旧空 payload 不删新行', async () => {
    const held = deferred();
    const requests = [];
    const {env, state} = harness({
        listConversations: async (_project, deleted) => {
            if (!deleted) return [];
            requests.push(Date.now());
            // 第一次是恢复的派生对账读（挂起，payload 是 retrash 之前的空列表）；之后是可见性重读。
            return requests.length === 1
                ? held.promise
                : [row('trash-A', {deletedAt: '2026-10-29T03:00:00Z'})];
        },
    });
    // 派生对账读 T 先占住 trash 槽。
    const restoreToken = env.restores.begin('A');
    const owns = () => env.restores.accepts('A', restoreToken);
    const pendingT = env.readConversations(lifecycle.LIST_TRASH, {fresh: true, allow: owns});
    await new Promise(resolve => setImmediate(resolve));
    assert.equal(requests.length, 1, 'T 已发出并挂起');

    // 真正的可见性 effect（产品代码）：页面重新可见时必须发出新的 trash 读取。
    const handlers = new Map();
    const fakeDocument = {
        visibilityState: 'visible',
        addEventListener: (name, handler) => handlers.set(name, handler),
        removeEventListener: name => handlers.delete(name),
    };
    const dispose = compile(visibilityEffect(), {...env, document: fakeDocument, trashOpen: true,
        projectId: 'A', LIST_POLL_MS: lifecycle.LIST_POLL_MS})();
    assert.ok(handlers.get('visibilitychange'), '可见性监听已注册');
    handlers.get('visibilitychange')();
    await new Promise(resolve => setImmediate(resolve));
    assert.equal(requests.length, 2, '可见性重读必须真的发出（fresh，不被忙槽吞掉）');
    assert.ok(state.trash.some(item => item.conversationId === 'trash-A'), '最新行已上屏');

    // 释放旧 T（空 payload）：它已经比新读取旧，不能删掉新行。
    held.resolve([]);
    assert.equal(await pendingT, null, '旧 payload 不提交（序号已被新读取超过）');
    await env.settleReconciled('trash-A', 'A', null);
    assert.ok(state.trash.some(item => item.conversationId === 'trash-A'), '旧空 payload 不能移除新行');
    assert.doesNotMatch(state.trashNotice, /已恢复/);
    dispose?.();
});

test('UX-01f：同项目重开面板必须得到一次新的 trash 读取', async () => {
    const held = deferred();
    let reads = 0;
    const {env} = harness({listConversations: async (_project, deleted) => {
        if (!deleted) return [];
        reads += 1;
        return reads === 1 ? held.promise : [];
    }});
    const stale = env.readConversations(lifecycle.LIST_TRASH, {fresh: true});
    // 旧读取占槽时，重开面板的读取仍必须发出（fresh 不被忙槽挡住）。
    const reopened = env.readConversations(lifecycle.LIST_TRASH, {fresh: true});
    await reopened;
    assert.ok(reads > 1, '旧子读取占槽不能挡新面板的唯一读');
    held.resolve([]);
    await stale;
});

test('UX-01c：恢复结果未知且仍在回收站时说明没有完成，并保留可重试的行', async () => {
    const {env, state} = harness({
        restoreConversation: async () => {
            throw new TypeError('Failed to fetch');
        },
        listConversations: async (_project, deleted) => (deleted
            ? [row('trash-A', {deletedAt: '2026-10-29T01:00:00Z'})] : []),
    });
    await compile(production('restoreFromTrash'), env)(state.trash[0]);

    assert.equal(state.restoreState.phase, 'failed', '重读后确认还在回收站：这次恢复没完成');
    assert.match(state.restoreState.message, /仍在回收站/, '不把未知说成成功');
    assert.deepEqual(state.trash.map(item => item.conversationId), ['trash-A'], '条目保留，可以重试');
});

/* ------------ Q: 停止锁——请求发出前就有锁，未知结果不解锁，只由权威读取或明确拒绝解锁 ------------ */

/** 一个 run 行加一条仍挂在它上面的审批：停止锁针对的是“这个 run 的审批”。 */
const waitingSnapshot = (runId, decisionId, state = 'WAITING') => ({
    runs: [{runId, state}],
    decisions: [{decisionId, runId, deliveryState: 'QUEUED', options: [{id: 'allow', label: '允许'}]}],
    closedDecisions: [],
});

test('Q-1：停止请求尚未返回，同一 run 的旧审批就已经不能再发', async () => {
    const answered = [];
    const held = deferred();
    const {env, state} = harness({
        stopRun: () => held.promise,
        answerDecision: async decisionId => {
            answered.push(decisionId);
            return {};
        },
    });
    env.snapshotRef.current = waitingSnapshot('r1', 'd1');
    const stop = compile(production('stop'), env);
    const answer = compile(production('answer'), env);

    const inFlight = stop();
    // 关键：请求还没回来，真实 answer 入口已经能同步看到锁。
    assert.ok(env.stopPendingRef.current.r1, '发请求之前锁就已经在本地');

    await answer('d1', {optionId: 'allow', answers: {}});
    assert.deepEqual(answered, [], '停止结果未知时不发答案');
    assert.match(state.error, /停止/, '页面说明了为什么不能答');

    held.resolve({runId: 'r1', status: 'unconfirmed'});
    await inFlight;
    assert.ok(env.stopPendingRef.current.r1, 'unconfirmed 回执不解锁');
    assert.equal(state.refreshes, 1, '未知结果只做一次权威重读');
});

test('Q-2：停止响应丢失（TypeError）后锁仍在，旧 WAITING 审批不能发送', async () => {
    const answered = [];
    const {env} = harness({
        stopRun: async () => {
            throw new TypeError('Failed to fetch');
        },
        answerDecision: async decisionId => {
            answered.push(decisionId);
            return {};
        },
    });
    env.snapshotRef.current = waitingSnapshot('r1', 'd1');
    await compile(production('stop'), env)();
    assert.ok(env.stopPendingRef.current.r1, '丢响应不等于没停');

    await compile(production('answer'), env)('d1', {optionId: 'allow', answers: {}});
    assert.deepEqual(answered, [], '锁没解开之前不发答案');
});

test('Q-3：401/403（controller 之前拒绝）才解锁；审批仍然可以回答', async () => {
    for (const status of [401, 403]) {
        const answered = [];
        const {env} = harness({
            stopRun: async () => {
                throw Object.assign(new Error('forbidden'), {status, code: 'FORBIDDEN'});
            },
            answerDecision: async decisionId => {
                answered.push(decisionId);
                return {};
            },
        });
        env.snapshotRef.current = waitingSnapshot('r1', 'd1');
        await compile(production('stop'), env)();
        assert.deepEqual(env.stopPendingRef.current, {}, `${status} 证明这次没被受理，可以重试`);

        await compile(production('answer'), env)('d1', {optionId: 'allow', answers: {}});
        assert.deepEqual(answered, ['d1'], '没停下来的 run 的审批仍然可回答');
    }
});

test('Q-3b：无法证明未受理的 4xx（如 409）保持锁定，不猜阶段', async () => {
    const answered = [];
    const {env} = harness({
        stopRun: async () => {
            throw Object.assign(new Error('conflict'), {status: 409, code: 'STATE_CONFLICT'});
        },
        answerDecision: async decisionId => {
            answered.push(decisionId);
            return {};
        },
    });
    env.snapshotRef.current = waitingSnapshot('r1', 'd1');
    await compile(production('stop'), env)();
    assert.ok(env.stopPendingRef.current.r1, 'stop 路由没有正常 409 分支：不能当成“没在停”');

    await compile(production('answer'), env)('d1', {optionId: 'allow', answers: {}});
    assert.deepEqual(answered, [], '保守保留到权威快照说它结束');
});

test('Q-4：权威 STOPPING/ENDED 本身禁止回答，正常的 WAITING 仍可回答', async () => {
    const answered = [];
    const {env, state} = harness({answerDecision: async decisionId => {
        answered.push(decisionId);
        return {};
    }});
    const answer = compile(production('answer'), env);

    env.snapshotRef.current = waitingSnapshot('r1', 'd1', 'STOPPING');
    await answer('d1', {optionId: 'allow', answers: {}});
    assert.deepEqual(answered, [], 'STOPPING 不发');
    assert.match(state.error, /停止/);

    env.snapshotRef.current = waitingSnapshot('r1', 'd1', 'ENDED');
    await answer('d1', {optionId: 'allow', answers: {}});
    assert.deepEqual(answered, [], 'ENDED 不发');
    assert.match(state.error, /结束/);

    env.snapshotRef.current = waitingSnapshot('r1', 'd1', 'WAITING');
    await answer('d1', {optionId: 'allow', answers: {}});
    assert.deepEqual(answered, ['d1'], '正常 WAITING 仍然可以回答');
});

test('Q-5：为另一个 run 建立的停止锁不影响本会话的正常审批', async () => {
    const answered = [];
    const {env} = harness({answerDecision: async decisionId => {
        answered.push(decisionId);
        return {};
    }});
    env.stopPendingRef.current = {r9: {attempt: 1}};
    env.snapshotRef.current = waitingSnapshot('r2', 'd2', 'WAITING');
    await compile(production('answer'), env)('d2', {optionId: 'allow', answers: {}});
    assert.deepEqual(answered, ['d2'], '锁只属于它自己那个 run');
});

/* -------------- Q-6…Q-11：停止事实按 run 归属，回执/错误/重读不跨页面 -------------- */

/** 两个项目、两个 run 的受控停止世界：每个 stop 回执都是可以晚点再拒绝的 promise。 */
function stopWorld() {
    const stops = [];
    const answered = [];
    const {env, state} = harness({
        stopRun: runId => {
            const stage = deferred();
            stops.push({runId, ...stage});
            return stage.promise;
        },
        answerDecision: async decisionId => {
            answered.push(decisionId);
            return {};
        },
    });
    const stop = compile(production('stop'), env);
    const answer = compile(production('answer'), env);
    /** 像真实导航一样进入一个项目/会话，并把那个 run 的旧 WAITING 审批放到快照里。 */
    function enter(project, conversation, runId) {
        env.projectRef.current = project;
        env.conversationIdRef.current = conversation;
        env.snapshots.enter(conversation);
        env.stoppable.runId = runId;
        env.snapshotRef.current = waitingSnapshot(runId, `d${runId}`, 'WAITING');
    }
    return {env, state, stops, answered, stop, answer, enter};
}

test('Q-6：A 的 403 不能删掉另一个项目里 B 仍在进行的停止锁', async () => {
    const world = stopWorld();
    world.enter('pA', 'A', 'rA');
    const a = world.stop();
    world.enter('pB', 'B', 'rB');
    const b = world.stop();
    assert.equal(world.stops.length, 2, '两个不同 run 各自发了一次停止');

    world.stops[0].reject(Object.assign(new Error('forbidden'), {status: 403, code: 'FORBIDDEN'}));
    await a;

    await world.answer('drB', {optionId: 'allow', answers: {}});
    assert.deepEqual(world.answered, [], 'B 的停止还没确认，审批不能发');

    world.stops[1].resolve({runId: 'rB', status: 'unconfirmed'});
    await b;
});

test('Q-7：A 的未知停止事实在 B 停下之后回到 A 仍然生效', async () => {
    const world = stopWorld();
    world.enter('pA', 'A', 'rA');
    const a = world.stop();
    world.stops[0].reject(new TypeError('lost A'));
    await a;

    world.enter('pB', 'B', 'rB');
    const b = world.stop();
    world.enter('pA', 'A', 'rA');   // 回到 A：快照仍是旧的 WAITING，权威读还没说 ENDED
    await world.answer('drA', {optionId: 'allow', answers: {}});
    assert.deepEqual(world.answered, [], 'A 的未知停止不能被 B 的记录覆盖');

    world.stops[1].resolve({runId: 'rB', status: 'unconfirmed'});
    await b;
});

test('Q-8：同一 run 重复停止只发一次请求，后到的拒绝不否定前一次未知', async () => {
    const world = stopWorld();
    world.enter('pA', 'A', 'rA');
    const first = world.stop();
    const second = world.stop();     // 用户又点了一次
    assert.equal(world.stops.length, 1, '同一 run 只发一次 stop');

    world.stops[0].resolve({runId: 'rA', status: 'unconfirmed'});
    await first;
    await second;
    await world.answer('drA', {optionId: 'allow', answers: {}});
    assert.deepEqual(world.answered, [], 'unconfirmed 的停止事实仍然锁着审批');
});

test('Q-9：明确拒绝后可重试，且旧尝试的拒绝不删除新尝试', async () => {
    const world = stopWorld();
    world.enter('pA', 'A', 'rA');
    const first = world.stop();
    world.stops[0].reject(Object.assign(new Error('forbidden'), {status: 403, code: 'FORBIDDEN'}));
    await first;

    const second = world.stop();     // 这次没被受理，可以重试
    assert.equal(world.stops.length, 2, '拒绝后允许一次新的尝试');

    world.stops[1].reject(new TypeError('lost retry'));
    await second;
    await world.answer('drA', {optionId: 'allow', answers: {}});
    assert.deepEqual(world.answered, [], '重试未知时审批仍然锁着');
});

test('Q-10：A 的迟到停止错误不写 B 的页面，也不替 B 发起重读', async () => {
    const world = stopWorld();
    world.enter('pA', 'A', 'rA');
    const a = world.stop();
    world.enter('pB', 'B', 'rB');
    const refreshesBefore = world.state.refreshes;

    world.stops[0].reject(new TypeError('OLD_A_STOP_ERROR'));
    await a;

    assert.equal(world.state.error, '', '旧页面的停止错误不能写到新页面');
    assert.equal(world.state.refreshes, refreshesBefore, '不替新页面发读');
});

test('Q-11：A 的停止成功回执也不在 B 上触发重读', async () => {
    const world = stopWorld();
    world.enter('pA', 'A', 'rA');
    const a = world.stop();
    world.enter('pB', 'B', 'rB');
    const refreshesBefore = world.state.refreshes;

    world.stops[0].resolve({runId: 'rA', status: 'stopped'});
    await a;

    assert.equal(world.state.refreshes, refreshesBefore, 'A 的回执不在 B 上重读');
});
