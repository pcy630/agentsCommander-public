import test from 'node:test';
import assert from 'node:assert/strict';
import {
    conversationTitle,
    createListGuard,
    createRestoreGuard,
    LIST_ACTIVE,
    LIST_POLL_MS,
    LIST_TRASH,
    relativeWhen,
    RESTORE_DONE_TEXT,
    RESTORE_UNKNOWN_TEXT,
    restoreFailure,
    REVIEW_DOT_TEXT,
    reviewDot,
    TRASH_REJECTED_TEXT,
    TRASH_UNKNOWN_TEXT,
    trashFailure,
    trashOutcome,
    trashUnknown,
    withoutConversation,
} from '../src/app/conversation-lifecycle.mjs';

/**
 * 会话列表的生命周期规则（设计 2026-10-29 §1–§3）。
 *
 * <p>这些用例覆盖用户确认的那几条口径：按用户操作时间排序、移入回收站后选谁、迟到答案不能复活条目、
 * 红点只跟服务端事实。页面本身不排序，所以这里验证的正是页面写列表之前的那一步。
 */

const row = (conversationId, extra = {}) => ({
    conversationId,
    projectId: 'project-a',
    providerId: 'codex',
    title: conversationId,
    titleSource: 'AUTO',
    executionState: 'LOCKED',
    executionRevision: 1,
    archived: false,
    lastUsedAt: '2026-10-29T10:00:00Z',
    deletedAt: null,
    awaitingReview: false,
    ...extra,
});

test('aReadIssuedForOneProjectNeverWritesAnotherProjectsList', () => {
    const guard = createListGuard();
    guard.enter('project-a');
    const ticket = guard.begin(LIST_ACTIVE);
    assert.equal(ticket.projectId, 'project-a', '票号自己带着这次请求必须属于哪个项目');

    guard.enter('project-b');
    assert.equal(guard.commit(ticket), false, '切了项目之后，上一个项目的答案一条都不能写');
    assert.equal(guard.commit(guard.begin(LIST_ACTIVE)), true, '当前项目的新答案可以写');
});

test('onlyTheNewestAnswerOfOneListIsWritten', () => {
    const guard = createListGuard();
    guard.enter('project-a');
    const first = guard.begin(LIST_ACTIVE);
    const second = guard.begin(LIST_ACTIVE);

    assert.equal(guard.commit(second), true, '后发的答案先回来，可以写');
    assert.equal(guard.commit(first), false, '先发后到的旧答案不能把列表回滚');
    assert.equal(guard.commit(second), false, '同一条答案不会写第二遍');
});

test('theActiveListAndTheTrashKeepTheirOwnOrder', () => {
    const guard = createListGuard();
    guard.enter('project-a');
    const active = guard.begin(LIST_ACTIVE);
    const trash = guard.begin(LIST_TRASH);

    assert.equal(guard.commit(trash), true, '回收站的答案不影响当前列表的序号');
    assert.equal(guard.commit(active), true);
    assert.equal(guard.commit(guard.begin(LIST_TRASH)), true);
});

test('aMoveToTheTrashVoidsEveryReadStillInFlight', () => {
    const guard = createListGuard();
    guard.enter('project-a');
    const beforeMove = guard.begin(LIST_ACTIVE);

    // 移入成功之后立刻作废：一个在移入之前发出的读取，回来时列表里还有这一条。
    guard.invalidate();
    assert.equal(guard.commit(beforeMove), false, '迟到的列表答案不能把移走的会话放回来');
    assert.equal(guard.commit(guard.begin(LIST_ACTIVE)), true, '移入之后重新读取的答案可以写');
});

test('movingAnotherConversationKeepsTheSelection', () => {
    const list = [row('a'), row('b'), row('c')];
    const settled = trashOutcome({conversations: list, selectedId: 'b', conversationId: 'a'});
    assert.equal(settled.removed, true);
    assert.equal(settled.selectedId, 'b', '删除不是导航：正在读的那一条不变');
    assert.deepEqual(settled.conversations.map(item => item.conversationId), ['b', 'c'],
        '剩下的顺序就是服务端的顺序，不在客户端重排');
});

test('movingTheSelectedConversationSelectsTheFirstRemainingRow', () => {
    const list = [row('a'), row('b'), row('c')];
    const settled = trashOutcome({conversations: list, selectedId: 'b', conversationId: 'b'});
    assert.deepEqual(settled.conversations.map(item => item.conversationId), ['a', 'c']);
    assert.equal(settled.selectedId, 'a', '当前会话被移走时，选剩下的排序首条（服务端顺序），而不是邻居或空');
});

test('movingTheLastConversationClearsTheSelection', () => {
    const settled = trashOutcome({conversations: [row('only')], selectedId: 'only', conversationId: 'only'});
    assert.deepEqual(settled.conversations, []);
    assert.equal(settled.selectedId, '', '空列表就清空选择，不留一个指向不存在会话的选中');
});

test('movingARowThatIsAlreadyGoneChangesNothing', () => {
    const list = [row('a'), row('b')];
    const settled = trashOutcome({conversations: list, selectedId: 'a', conversationId: 'z'});
    assert.equal(settled.removed, false, '重复移入是幂等的');
    assert.equal(settled.selectedId, 'a');
    assert.deepEqual(settled.conversations.map(item => item.conversationId), ['a', 'b']);
});

test('aRestoredRowLeavesTheTrash', () => {
    const list = [row('a', {deletedAt: '2026-10-29T11:00:00Z'}), row('b', {deletedAt: '2026-10-29T10:00:00Z'})];
    assert.deepEqual(withoutConversation(list, 'a').map(item => item.conversationId), ['b']);
    assert.deepEqual(withoutConversation(list, 'zzz').map(item => item.conversationId), ['a', 'b'],
        '恢复一条不在回收站里的记录不改动任何东西');
});

test('theDotFollowsOnlyTheServersAwaitingReviewFact', () => {
    assert.equal(reviewDot(row('a', {awaitingReview: true})), true, '仍有可回答的提问就亮');
    assert.equal(reviewDot(row('a', {awaitingReview: false})), false, '答案已被接受（SENDING）之后不亮');
    assert.equal(reviewDot(row('a')), false, '服务端没说，就当没有');
    assert.equal(reviewDot(row('a', {awaitingReview: true, deletedAt: '2026-10-29T11:00:00Z'})), false,
        '回收站里的会话不亮：它已经不能回答');
    assert.equal(reviewDot(null), false);
    assert.match(REVIEW_DOT_TEXT, /待回答/, '红点必须有读屏文本，不能只有颜色');
});

test('aPlaceholderTitleIsNotAnEmptyTitle', () => {
    assert.equal(conversationTitle(row('a', {titleSource: 'PLACEHOLDER', title: ''})), '新会话');
    assert.equal(conversationTitle(row('a', {titleSource: 'AUTO', title: '修一下登录'})), '修一下登录');
    assert.equal(conversationTitle(row('a', {titleSource: 'MANUAL', title: ''})), '未命名会话');
    assert.equal(conversationTitle(null), '');
});

test('readingATimeSaysHowLongAgoWithoutOrderingAnything', () => {
    const now = Date.parse('2026-10-29T12:00:00Z');
    assert.equal(relativeWhen('2026-10-29T11:59:30Z', now), '刚刚');
    assert.equal(relativeWhen('2026-10-29T11:57:00Z', now), '3 分钟前');
    assert.equal(relativeWhen('2026-10-29T09:00:00Z', now), '3 小时前');
    assert.notEqual(relativeWhen('2026-10-26T09:00:00Z', now), '', '更早的时间给一个日期，不空着');
    assert.equal(relativeWhen('not-a-time', now), '', '读不懂的时间不显示，也不抛错');
    assert.equal(relativeWhen(null, now), '');
});

test('aConflictOnTheTrashSaysToStopTheRunFirst', () => {
    const conflict = trashFailure({status: 409, code: 'STATE_CONFLICT'});
    assert.match(conflict, /停止/, '409 必须说清下一步：先停止运行');
    assert.match(trashFailure({code: 'STATE_CONFLICT'}), /停止/, '只有 code 也能认出冲突');
    assert.match(trashFailure({status: 404}), /不存在/);
    assert.equal(trashFailure({status: 500}), null, '其它失败交给页面自己的通用文案');
    assert.equal(trashFailure(null), null);
});

test('anUnknownTrashOutcomeIsNeitherSuccessNorFailure', () => {
    assert.equal(trashUnknown({status: 0, code: 'NETWORK_ERROR'}), true, '网络中断：请求可能已经写入');
    assert.equal(trashUnknown({code: 'ABORTED'}), true, '没有状态码就是结果未知');
    assert.equal(trashUnknown(null), true);
    assert.equal(trashUnknown({status: 409}), false, '有状态码的拒绝是已知结果');
    assert.equal(trashUnknown({status: 500}), false);
    assert.match(TRASH_UNKNOWN_TEXT, /未能确认/, '不能把未知结果说成已移入');
    assert.doesNotMatch(TRASH_UNKNOWN_TEXT, /已移入回收站，可/);
    assert.match(TRASH_REJECTED_TEXT, /无法移入/, '明确拒绝时才说拒绝');
    assert.match(RESTORE_DONE_TEXT, /已恢复/, '恢复成功要明说，并且不暗示自动打开');
});

test('aRestoreReceiptOnlyWritesTheProjectAndTheAttemptItBeganIn', () => {
    const guard = createRestoreGuard();
    const first = guard.begin('project-a');
    assert.equal(guard.accepts('project-a', first), true, '同项目、同一次恢复：可以写');
    assert.equal(guard.accepts('project-b', first), false, '切了项目：旧回执不能污染新项目的列表/错误/忙态');
    assert.equal(guard.accepts('project-a', first - 1), false, '更早的回执已经被这次恢复取代');

    const second = guard.begin('project-a');
    assert.equal(guard.accepts('project-a', first), false, '新一次恢复让上一条回执作废');
    assert.equal(guard.accepts('project-a', second), true);

    guard.invalidate();
    assert.equal(guard.accepts('project-a', second), false, '关面板/切项目之后，在飞的回执一条都不写');
});

test('aFailedRestoreSaysWhatHappenedWithoutClaimingSuccess', () => {
    assert.match(restoreFailure({status: 404}), /不在回收站/, '404 是“已经不在了”，不是“恢复成功”');
    assert.equal(restoreFailure({status: 500}), null, '其它失败交给页面通用文案');
    assert.equal(restoreFailure(null), null);
    assert.match(RESTORE_UNKNOWN_TEXT, /未能确认/, '结果未知不能当成成功或失败');
    assert.doesNotMatch(RESTORE_UNKNOWN_TEXT, /会话已回到列表/, '未知结果不能说成已回到列表');
});

test('theListHasItsOwnFourSecondCadence', () => {
    assert.equal(LIST_POLL_MS, 4000, '列表按 4000ms 独立刷新，不依赖选中会话的轮询');
});
