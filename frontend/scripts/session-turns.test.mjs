import test from 'node:test';
import assert from 'node:assert/strict';
import {createTail, draftSegments, reduceTail} from '../src/app/projection.mjs';
import {
    conversationTurns, groupToolSteps, isFinalPhase, messageSegments, segmentPhaseLabel,
    toolLabel, toolOutcome, toolPhase, toolStatusLabel,
} from '../src/app/session-turns.mjs';

const textFrame = (revision, payload) => ({
    eventId: `event-${revision}`, runId: 'run-1', revision, type: 'run.text.delta',
    occurredAt: `2026-11-02T10:00:0${revision}Z`, payload,
});

const toolFrame = (revision, payload) => ({
    eventId: `event-${revision}`, runId: 'run-1', revision, type: 'run.tool',
    occurredAt: `2026-11-02T10:00:0${revision}Z`, payload,
});

const reduce = (frames, runId = 'run-1') => frames.reduce((tail, frame) => reduceTail(tail, {...frame, runId}),
    createTail(runId));

test('a stored message without segments is one body segment; mismatched segments fall back', () => {
    assert.deepEqual(messageSegments({body: '整段'}), [
        {key: 'body', messageId: null, phase: null, text: '整段', firstRevision: null, lastRevision: null},
    ]);
    assert.deepEqual(messageSegments({body: '整段', segments: []}), [
        {key: 'body', messageId: null, phase: null, text: '整段', firstRevision: null, lastRevision: null},
    ]);
    const mismatched = messageSegments({
        body: '整段',
        segments: [{segmentId: 's1', text: '整'}, {segmentId: 's2', text: '别的'}],
    });
    assert.deepEqual(mismatched.map(segment => segment.text), ['整段'],
        'a segment list that does not reproduce the body is not used');
    const exact = messageSegments({
        body: '说明答复',
        segments: [
            {segmentId: 's1', messageId: 'm1', phase: 'commentary', text: '说明', firstRevision: 1, lastRevision: 2},
            {segmentId: 's2', messageId: 'm2', phase: 'final_answer', text: '答复', firstRevision: 3, lastRevision: 4},
        ],
    });
    assert.deepEqual(exact.map(segment => segment.key), ['s1', 's2'], 'segmentId is the stable key');
});

test('three native phases keep their own meaning', () => {
    assert.equal(segmentPhaseLabel('commentary'), '工作说明');
    assert.equal(segmentPhaseLabel('partial_answer'), '部分回复');
    assert.equal(segmentPhaseLabel('final_answer'), '回复');
    assert.equal(segmentPhaseLabel('something_new'), null, 'an unknown phase gets no invented label');
    assert.equal(isFinalPhase('final_answer'), true);
    assert.equal(isFinalPhase('partial_answer'), false, 'a partial answer is not final');
    assert.equal(isFinalPhase('commentary'), false);
    assert.equal(isFinalPhase(null), false);
});

test('one tool item inside one run is one activity, keyed by run and item', () => {
    const started = toolFrame(1, {itemId: 'call-1', kind: 'commandExecution', text: 'commandExecution: started',
        lifecycle: 'started'});
    const completed = toolFrame(2, {itemId: 'call-1', kind: 'commandExecution', text: 'commandExecution: completed',
        lifecycle: 'completed'});
    const steps = reduce([started, completed]).steps;
    const a = groupToolSteps(steps, 'run-1');
    assert.equal(a.activities.length, 1);
    assert.equal(a.activities[0].frames, 2);
    assert.equal(a.activities[0].phase, 'completed');
    assert.equal(a.activities[0].key, 'item:run-1:call-1');
    assert.equal(toolStatusLabel(a.activities[0].phase, a.activities[0].outcome, false), '已结束',
        'a generic completion is an end, not a success');
    const b = groupToolSteps(steps, 'run-2');
    assert.equal(b.activities[0].key, 'item:run-2:call-1',
        'the same native id in another run is another call');
});

test('a late start frame cannot move a completed call backwards', () => {
    const completed = toolFrame(1, {itemId: 'call-1', kind: 'fileChange', lifecycle: 'completed'});
    const lateStart = toolFrame(2, {itemId: 'call-1', kind: 'fileChange', lifecycle: 'started'});
    const steps = reduce([completed, lateStart]).steps;
    const {activities} = groupToolSteps(steps, 'run-1');
    assert.equal(activities[0].phase, 'completed');
});

test('native outcome is shown as its own fact and never derived from lifecycle', () => {
    assert.equal(toolPhase('started'), 'started');
    assert.equal(toolPhase('completed'), 'completed');
    assert.equal(toolOutcome('failed'), 'failed');
    assert.equal(toolOutcome('declined'), 'declined');
    assert.equal(toolOutcome('completed'), null, 'a lifecycle is not an outcome');
    assert.equal(toolStatusLabel('completed', null, false), '已结束');
    assert.equal(toolStatusLabel('completed', 'failed', true), '失败');
    assert.equal(toolStatusLabel('completed', 'declined', true), '被拒绝');
    assert.equal(toolStatusLabel('started', null, true), '未收到结束状态',
        'an ended run must not keep a start-only call "running" forever');
    assert.equal(toolStatusLabel('started', null, false), '进行中');
    assert.equal(toolStatusLabel(null, null, true), '未收到结束状态');
    assert.equal(toolStatusLabel('something_new', null, false), '状态未知');
    assert.equal(toolLabel('commandExecution'), '命令执行');
    assert.equal(toolLabel('Bash'), 'Bash', 'an unmapped native tool name stays verbatim');
});

test('a frame without an item id stays an activity but never becomes a merged call', () => {
    const loose = toolFrame(1, {kind: 'mcpToolCall', lifecycle: 'completed'});
    const {activities} = groupToolSteps(reduce([loose]).steps, 'run-1');
    assert.equal(activities.length, 1);
    assert.equal(activities[0].itemId, null);
    assert.equal(activities[0].key, 'event:event-1');
});

test('messages keep their order and a run with several blocks gets one process', () => {
    const messages = [
        {messageId: 'u1', runId: 'run-1', role: 'user', body: '输入'},
        {messageId: 's1', runId: null, role: 'system', body: '系统消息'},
        {messageId: 'a1', runId: 'run-1', role: 'agent', body: '回复'},
        {messageId: 'u2', runId: 'run-2', role: 'user', body: '下一轮'},
    ];
    let tail = createTail('run-1');
    tail = reduceTail(tail, textFrame(1, {messageId: 'm1', text: '回复'}));
    const turns = conversationTurns({
        messages,
        runs: [{runId: 'run-1', state: 'ENDED'}, {runId: 'run-2', state: 'RUNNING'}],
        tail,
    });
    assert.deepEqual(turns.map(turn => turn.messages.map(message => message.messageId)),
        [['u1'], ['s1'], ['a1'], ['u2']], 'stored order and the run-less system row survive');
    assert.equal(turns[0].process, null, 'only the run\'s last block carries the process');
    assert.ok(turns[2].process, 'the agent block carries the folded process');
    assert.equal(turns[3].process, null, 'a different run does not inherit it');
});

test('a later metadata phase wins when several parts of one native message merge', () => {
    let tail = createTail('run-1');
    tail = reduceTail(tail, textFrame(1, {messageId: 'native-a', text: 'A', phase: 'commentary'}));
    tail = reduceTail(tail, textFrame(2, {messageId: 'native-a', text: 'B', phase: 'commentary'}));
    tail = reduceTail(tail, textFrame(3, {messageId: 'native-a', text: '', mode: 'metadata',
        phase: 'final_answer'}));
    const segments = draftSegments(tail, []);
    assert.equal(segments.length, 1);
    assert.equal(segments[0].text, 'AB');
    assert.equal(segments[0].phase, 'final_answer', 'the corrected phase survives part merging');
    // The same correction from partial_answer to final_answer is another real native path.
    let partial = createTail('run-1');
    partial = reduceTail(partial, textFrame(1, {messageId: 'native-b', text: 'A',
        phase: 'partial_answer'}));
    partial = reduceTail(partial, textFrame(2, {messageId: 'native-b', text: 'B',
        phase: 'partial_answer'}));
    partial = reduceTail(partial, textFrame(3, {messageId: 'native-b', text: '', mode: 'metadata',
        phase: 'final_answer'}));
    assert.equal(draftSegments(partial, [])[0].phase, 'final_answer');
});

test('a run split into several blocks has unique keys and one primary process owner', () => {
    const turns = conversationTurns({
        messages: [
            {messageId: 'u-a', runId: 'run-a', role: 'user', body: 'A 输入'},
            {messageId: 'u-b', runId: 'run-b', role: 'user', body: 'B 排队'},
            {messageId: 'a-a', runId: 'run-a', role: 'agent', body: 'A 回复'},
        ],
        runs: [{runId: 'run-a', state: 'ENDED'}, {runId: 'run-b', state: 'QUEUED'}],
        processes: {'run-a': {runId: 'run-a', steps: [], segments: [], text: '', terminal: 'run.turn.completed'}},
    });
    assert.deepEqual(turns.map(turn => turn.key), ['run:run-a:u-a', 'run:run-b:live', 'run:run-a:live']);
    assert.deepEqual(turns.map(turn => turn.primary), [false, true, true]);
    assert.equal(turns[0].process, null, 'the early block of run A owns no process entry');
    assert.ok(turns[2].process, 'only the run\'s actual carrier shows the process');
});

test('a synthetic live turn keeps its key when its first saved block arrives', () => {
    const live = conversationTurns({messages: [], runs: [{runId: 'run-a', state: 'RUNNING'}],
        tail: {...createTail('run-a'), text: 'half'}});
    const saved = conversationTurns({messages: [{messageId: 'a-a', runId: 'run-a', role: 'agent',
        body: 'final'}], runs: [{runId: 'run-a', state: 'ENDED'}]});
    assert.equal(live[0].key, 'run:run-a:live');
    assert.equal(saved[0].key, 'run:run-a:live',
        'the turn survives the saved-row takeover instead of remounting');
});

test('anonymous tool activities stay readable but are not counted as calls', () => {
    let tail = createTail('run-1');
    tail = reduceTail(tail, toolFrame(1, {kind: 'mcpToolCall', lifecycle: 'completed'}));
    const turns = conversationTurns({
        messages: [{messageId: 'u1', runId: 'run-1', role: 'user', body: '输入'}],
        runs: [{runId: 'run-1', state: 'ENDED'}],
        tail,
    });
    assert.equal(turns[0].toolCount, 0, 'no itemId means no pairable call');
    assert.equal(groupToolSteps(tail.steps, 'run-1').activities.length, 1,
        'the anonymous record is still shown');
});

test('a historical run missing from the recent run window keeps its identity', () => {
    const turns = conversationTurns({
        messages: [{messageId: 'u1', runId: 'old-run', role: 'user', body: '很久以前'}],
        runs: [],
    });
    assert.equal(turns.length, 1);
    assert.equal(turns[0].runId, 'old-run');
    assert.equal(turns[0].run, null, 'the row is absent, not invented');
});

test('the live draft is attached to the last block of its run only', () => {
    let tail = createTail('run-1');
    tail = reduceTail(tail, textFrame(1, {messageId: 'm1', phase: 'commentary', text: '说明'}));
    tail = reduceTail(tail, textFrame(2, {messageId: 'm2', phase: 'partial_answer', text: '片段'}));
    const turns = conversationTurns({
        messages: [
            {messageId: 'u1', runId: 'run-1', role: 'user', body: '输入'},
            {messageId: 's1', runId: null, role: 'system', body: '系统'},
        ],
        runs: [{runId: 'run-1', state: 'RUNNING'}],
        tail,
    });
    assert.equal(turns[0].draft.length, 2, 'the live draft belongs to the run\'s last block');
    assert.equal(turns[1].draft.length, 0, 'no duplicate draft on the following run-less row');
    assert.deepEqual(turns[0].draft.map(segment => segment.phase), ['commentary', 'partial_answer']);
    assert.equal(turns[0].live, true);
});

test('a folded history read carries hasMore without claiming the whole run', () => {
    const turns = conversationTurns({
        messages: [{messageId: 'u1', runId: 'old-run', role: 'user', body: '输入'}],
        runs: [{runId: 'old-run', state: 'ENDED'}],
        processes: {
            'old-run': {runId: 'old-run', steps: [], segments: [], text: '', terminal: 'run.turn.completed',
                hasMore: true, complete: false},
        },
    });
    assert.equal(turns[0].process.hasMore, true);
    assert.equal(turns[0].process.complete, false);
});
