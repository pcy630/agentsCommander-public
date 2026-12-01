import test from 'node:test';
import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
import {
    createClaim,
    createHistoryPager,
    createSnapshotGuard,
    mergeHistoryPage,
    settleCreate,
} from '../src/app/navigation-generation.mjs';

/**
 * The guards the page uses to decide whether an answer may still be written. These are the same
 * functions `App.tsx` and `HistoryArchive.tsx` call — the components only supply the request and the
 * state setters — so a passing test here is the page's ordering, not a second description of it.
 */

test('lateSnapshotAfterABAIsIgnored', () => {
    const guard = createSnapshotGuard();
    guard.enter('conv-a');
    const lateA = guard.begin();
    guard.enter('conv-b');
    guard.enter('conv-a');
    const freshA = guard.begin();

    assert.equal(guard.commit(freshA), true, 'the snapshot of the page on screen is written');
    assert.equal(guard.commit(lateA), false, 'the A frame from before the switch must not roll the page back');
});

test('olderPollCannotReplaceNewRefresh', () => {
    const guard = createSnapshotGuard();
    guard.enter('conv-a');
    const poll = guard.begin();
    const refresh = guard.begin();

    assert.equal(guard.commit(refresh), true, 'the newer request owns the page');
    assert.equal(guard.commit(poll), false, 'a slower, older request cannot replace what was already committed');
    assert.equal(guard.commit(refresh), false, 'the same request is never committed twice');
    assert.equal(guard.accepts(poll), false);
});

test('snapshotOfAnotherConversationIsIgnored', () => {
    const guard = createSnapshotGuard();
    guard.enter('conv-a');
    const ticket = guard.begin();
    guard.enter('conv-b');
    assert.equal(guard.commit(ticket), false);
    assert.equal(guard.commit(null), false, 'a missing ticket is not an answer this page asked for');
});

test('lateCreateCannotMixProjectLists', () => {
    // The click happened while project A was on screen; by the time the answer arrives the rail shows B.
    const claim = createClaim('project-a');
    const created = {conversationId: 'conv-a2', projectId: 'project-a', title: 'A 的新会话'};

    assert.equal(settleCreate({
        claim,
        projectId: 'project-b',
        conversations: [{conversationId: 'conv-b1', projectId: 'project-b'}],
        created,
    }), null, 'the answer is dropped whole: no insert into B, no selection');

    const settled = settleCreate({
        claim,
        projectId: 'project-a',
        conversations: [{conversationId: 'conv-a1', projectId: 'project-a'}],
        created,
    });
    assert.deepEqual(settled?.conversations.map(item => item.conversationId), ['conv-a2', 'conv-a1'],
        'the new conversation is the first row of its own project');
    assert.equal(settled?.conversationId, 'conv-a2', 'navigation and insert are one result');

    assert.equal(settleCreate({
        claim: createClaim(''), projectId: '', conversations: [], created,
    }), null, 'a create without a project is not a navigation');
    assert.equal(settleCreate({claim, projectId: 'project-a', conversations: [], created: null}), null);
});

/** One page of a newest-first transcript, exactly as `GET /history` answers it. */
function pageOf(messages, before, limit) {
    const rows = messages
        .filter(message => before === null || message.ordinal < before)
        .sort((left, right) => right.ordinal - left.ordinal);
    const slice = rows.slice(0, limit);
    return {messages: slice, nextBefore: slice.length < limit ? null : slice[slice.length - 1].ordinal};
}

const transcript = Array.from({length: 120}, (_, index) => ({
    messageId: `00000000-0000-0000-0000-${String(index + 1).padStart(12, '0')}`,
    conversationId: 'conv-a',
    role: index % 2 === 0 ? 'user' : 'agent',
    body: `第 ${index + 1} 条`,
    ordinal: index + 1,
}));

test('historyThreePagesAreMonotonicAndLatePageIsIgnored', () => {
    const pager = createHistoryPager();
    pager.enter('conv-a');

    const first = pager.begin();
    const page1 = pager.commit(first, [], pageOf(transcript, null, 50));
    assert.equal(page1?.messages.length, 50);
    assert.equal(page1?.nextBefore, 71);

    const second = pager.begin();
    const page2 = pager.commit(second, page1?.messages, pageOf(transcript, page1?.nextBefore, 50));
    const third = pager.begin();
    const page3 = pager.commit(third, page2?.messages, pageOf(transcript, page2?.nextBefore, 50));

    assert.equal(page3?.messages.length, 120, 'three pages cover all 120 messages');
    const ordinals = page3?.messages.map(message => message.ordinal);
    assert.deepEqual(ordinals, Array.from({length: 120}, (_, index) => 120 - index),
        'the archive is globally ordered newest-first, whatever page arrived last');
    assert.equal(page3?.nextBefore, null, 'the oldest page is the end of the record');
    assert.equal(new Set(page3?.messages.map(message => message.messageId)).size, 120,
        'no message is shown twice');

    // The user switches away while the third page is still in flight; the answer must not touch the new
    // conversation's archive.
    pager.enter('conv-b');
    assert.equal(pager.commit(third, page3?.messages, pageOf(transcript, 20, 50)), null);
    assert.equal(pager.accepts(third), false);
});

test('historyPageThatBreaksTheOrderIsNotMerged', () => {
    const pager = createHistoryPager();
    pager.enter('conv-a');
    const first = pager.commit(pager.begin(), [], pageOf(transcript, null, 50));

    // A page whose rows are not the server's descending order would corrupt the list if merged.
    const shuffled = {messages: [transcript[9], transcript[100]], nextBefore: 9};
    assert.equal(pager.commit(pager.begin(), first?.messages, shuffled)?.messages, first?.messages,
        'a malformed page leaves the archive exactly as it was');

    // Re-reading a page already shown adds nothing, and repeating the oldest page never re-appends it.
    const repeated = pager.commit(pager.begin(), first?.messages, pageOf(transcript, null, 50));
    assert.equal(repeated?.messages.length, 50, 'duplicates are dropped by message id');
    assert.equal(new Set(repeated?.messages.map(message => message.messageId)).size, 50);
});

test('historyOverlapIsDedupedBeforeThePageIsKept', () => {
    const current = [transcript[119], transcript[118], transcript[117]];
    // The boundary row repeats the newest message of the archive; only the two older ones are new.
    const overlapping = {messages: [transcript[117], transcript[116], transcript[115]], nextBefore: 115};
    const merged = mergeHistoryPage(current, overlapping.messages);
    assert.deepEqual(merged.map(message => message.ordinal), [120, 119, 118, 117, 116]);
    assert.equal(mergeHistoryPage(current, [{...transcript[0], ordinal: 121}]).length, 3,
        'a row that is not older than the archive is not inserted in the middle');
});

/**
 * A helper can be perfect while one call site still writes state the old way; these two checks read the
 * components so a leftover unguarded path fails the suite instead of only being visible in a browser.
 */
test('everySnapshotThePageShowsGoesThroughTheGuard', async () => {
    const source = await readFile(new URL('../src/app/App.tsx', import.meta.url), 'utf8');
    assert.equal((source.match(/snapshots\.begin\(\)/g) ?? []).length, 3,
        'the initial read, the explicit refresh and the poll each take a ticket');
    assert.equal((source.match(/applySnapshot\(ticket,/g) ?? []).length, 3,
        'and each answer is committed through the one guarded writer');
    assert.equal((source.match(/setSnapshot\(next\)/g) ?? []).length, 1,
        'no answer reaches the snapshot state without the guard');
    // 停止的目标仍来自 `stoppable`（不是展示用的 active run），只是先取成 runId 再按 run 记账。
    assert.match(source, /const runId = stoppable\.runId/, 'the stop action names the stop target');
    assert.match(source, /core\.stopRun\(runId\)/, 'the request uses that same target');
    assert.doesNotMatch(source, /core\.stopRun\(active\.runId\)/,
        'the display target is never what a stop interrupts');
    assert.doesNotMatch(source, /conversationRef/, 'the old id-compare race guard is gone, not doubled');
});

test('theHistoryArchiveMergesThroughThePager', async () => {
    const source = await readFile(new URL('../src/app/HistoryArchive.tsx', import.meta.url), 'utf8');
    assert.match(source, /pager\.enter\(conversationId\)/);
    assert.match(source, /pager\.commit\(ticket,/, 'a page is merged by the pager, not concatenated here');
    assert.ok(!source.includes('[...page.messages, ...current]'), 'the raw prepend that broke the order is gone');
});
