import test from 'node:test';
import assert from 'node:assert/strict';
import {
    activeRun, answerBlock, createTail, decisionOptions, draftSegments, draftText, endLabel, phaseLabel,
    reduceTail, stopTarget, tailTarget,
} from '../src/app/projection.mjs';
import {messageSegments} from '../src/app/message-segments.mjs';

const frame = (revision, type, payload = {}, occurredAt = '2026-10-21T10:00:00Z') => ({
    eventId: `00000000-0000-0000-0000-${String(revision).padStart(12, '0')}`,
    runId: 'run-1', revision, type, occurredAt, payload,
});

/** R1a-FU-m1：问题行仍是 QUEUED，但所属 run 已经不能答（STOPPING/ENDED/未开始）。 */
const question = (overrides = {}) => ({decisionId: 'd1', runId: 'r1', deliveryState: 'QUEUED', ...overrides});
const runRow = (state, runId = 'r1') => ({runId, state});

test('an open question stays answerable while its run is running or waiting', () => {
    assert.equal(answerBlock(question(), [runRow('RUNNING')]), null);
    assert.equal(answerBlock(question(), [runRow('WAITING')]), null);
    assert.equal(answerBlock(question(), [runRow('RUNNING')], 'another-run'), null);
});

test('a stopping run locks the question it still reports as open', () => {
    const block = answerBlock(question(), [runRow('STOPPING')]);
    assert.match(block, /停止/, 'the reason names the stop, not the question');
    assert.match(block, /不能/);
});

test('an ended, queued or missing run locks the question', () => {
    assert.match(answerBlock(question(), [runRow('ENDED')]), /已经结束/);
    assert.match(answerBlock(question(), []), /不在了|结束/);
    assert.match(answerBlock(question(), null), /不在了|结束/);
    assert.match(answerBlock(question(), [runRow('QUEUED')]), /还没有开始|暂时/);
});

test('a requested stop holds the lock until the run is observed as ended', () => {
    // The page asked to stop; the row still says RUNNING because the regulator has not confirmed.
    assert.match(answerBlock(question(), [runRow('RUNNING')], 'r1'), /停止/);
    // A later read that says ENDED keeps it locked, with the authoritative reason.
    assert.match(answerBlock(question(), [runRow('ENDED')], 'r1'), /已经结束/);
});

test('closed questions keep their own rules; the run state does not reopen them', () => {
    for (const deliveryState of ['SENDING', 'DELIVERED', 'EXPIRED', 'UNSUPPORTED']) {
        assert.equal(answerBlock(question({deliveryState}), [runRow('RUNNING')]), null, deliveryState);
    }
});

test('a repeated frame is the same frame: identity is the stored event id, not the revision', () => {
    const first = reduceTail(createTail('run-1'), frame(1, 'run.text.delta', {text: '你'}));
    const again = reduceTail(first, frame(1, 'run.text.delta', {text: '你'}));
    assert.equal(again, first, 'the identical frame must not allocate a second timeline entry');
    assert.equal(again.text, '你');
});

test('text deltas concatenate in arrival order and the cursor only moves forward', () => {
    let tail = createTail('run-1');
    for (const part of ['a', 'b', 'c']) tail = reduceTail(tail, frame(tail.cursor + 1, 'run.text.delta', {text: part}));
    assert.equal(tail.text, 'abc');
    assert.equal(tail.cursor, 3);
    const late = reduceTail(tail, {...frame(2, 'run.text.delta', {text: 'x'}),
        eventId: '00000000-0000-0000-0000-00000000ffff'});
    assert.equal(late, tail, 'a revision at or below the cursor was already applied');
    assert.equal(late.cursor, 3, 'an out-of-order revision never rewinds the cursor');
    assert.equal(late.text, 'abc');
});

test('tool, progress and turn frames fold into the process log, not into the answer', () => {
    let tail = createTail('run-1');
    tail = reduceTail(tail, frame(1, 'run.turn.started', {}));
    tail = reduceTail(tail, frame(2, 'run.tool', {kind: 'commandExecution', text: 'npm test'}));
    tail = reduceTail(tail, frame(3, 'run.progress', {phase: 'thinking'}));
    tail = reduceTail(tail, frame(4, 'run.turn.completed', {detail: 'ok'}));
    assert.equal(tail.text, '');
    assert.deepEqual(tail.steps.map(step => step.label),
        ['开始这一轮', '命令执行', '进度 · thinking', '这一轮结束']);
    assert.equal(tail.steps[1].detail, 'npm test');
    assert.equal(tail.terminal, 'run.turn.completed');
});

test('an unknown event type is counted as a gap in the log rather than rendered as an answer', () => {
    const tail = reduceTail(createTail('run-1'), frame(1, 'vendor.raw.frame', {text: 'secret'}));
    assert.equal(tail.gaps, 1);
    assert.equal(tail.text, '');
    assert.equal(tail.steps.length, 0);
});

test('the tailed run is the newest one the server has not closed', () => {
    const runs = [
        {runId: 'b', state: 'RUNNING'},
        {runId: 'a', state: 'ENDED'},
    ];
    assert.equal(activeRun(runs).runId, 'b');
    assert.equal(activeRun([{runId: 'a', state: 'ENDED'}]), null);
    assert.equal(activeRun(undefined), null);
    assert.equal(activeRun([{runId: 'c', state: 'STOPPING'}]).runId, 'c', 'stopping still produces frames');
});

test('stopTargetsRunningBeforeTwentyOneQueued', () => {
    // The page tails the first row it has not seen close, which is the newest admission. With 21 queued
    // successors that row is QUEUED, and stopping it would cancel the wrong run: the one writing is the
    // running row further down the newest-first list.
    const runs = [
        ...Array.from({length: 21}, (_, index) => ({runId: `queued-${index}`, state: 'QUEUED'})),
        {runId: 'running', state: 'RUNNING'},
        {runId: 'ended', state: 'ENDED'},
    ];
    assert.equal(activeRun(runs).runId, 'queued-0', 'the display target keeps its meaning');
    assert.equal(stopTarget(runs).runId, 'running', 'the stop target is the run that produces output');
    assert.equal(stopTarget([{runId: 'queued', state: 'QUEUED'}]), null,
        'nothing is running, so there is nothing to stop');
    assert.equal(stopTarget([{runId: 'queued', state: 'QUEUED'}, {runId: 'waiting', state: 'WAITING'}]).runId,
        'waiting', 'a run waiting for an answer is still the run to stop');
    assert.equal(stopTarget([{runId: 'stopping', state: 'STOPPING'}]).runId, 'stopping',
        'a stop already requested keeps writing; the button must still target it');
    assert.equal(stopTarget([]), null);
    assert.equal(stopTarget(undefined), null);
});

test('a phase is the stored state, and an ending is never dressed up as success', () => {
    assert.equal(phaseLabel(null), '空闲');
    assert.equal(phaseLabel({state: 'QUEUED'}), '排队中');
    assert.equal(phaseLabel({state: 'WAITING'}), '等待回应');
    assert.equal(phaseLabel({state: 'ENDED', endReason: 'COMPLETED', outputComplete: true}), '已完成');
    assert.equal(phaseLabel({state: 'ENDED', endReason: 'COMPLETED', outputComplete: false}), '已完成 · 输出不完整');
    assert.equal(phaseLabel({state: 'ENDED', endReason: 'CRASHED', outputComplete: false}), '进程崩溃 · 输出不完整');
    assert.equal(endLabel('UNKNOWN', true), '结局未知');
    assert.equal(endLabel(null, true), '已结束');
});

test('decision options keep the native value as the answer, never the rendered label', () => {
    const native = decisionOptions({options: [
        {optionId: 'opt-1', name: '允许一次'},
        {optionId: 0, name: '拒绝'},
        '总是允许',
    ]});
    assert.deepEqual(native.map(option => option.value), ['opt-1', 0, '总是允许']);
    assert.deepEqual(native.map(option => option.label), ['允许一次', '拒绝', '总是允许']);
    assert.deepEqual(decisionOptions({options: null}), []);
    assert.deepEqual(decisionOptions(null), []);
});

test('a frame from another run cannot be folded into this tail', () => {
    const tail = createTail('run-1');
    const other = {...frame(1, 'run.text.delta', {text: 'x'}), runId: 'run-2'};
    assert.equal(reduceTail(tail, other), tail, 'the run id is part of the frame identity');
});

test('queuedSuccessorDoesNotReplaceActiveTail', () => {
    const runs = [
        {runId: 'queued-next', state: 'QUEUED'},
        {runId: 'waiting', state: 'WAITING'},
        {runId: 'running', state: 'RUNNING'},
    ];
    assert.equal(tailTarget(runs).runId, 'waiting', 'a live run outranks a newer admission');
    assert.equal(tailTarget([{runId: 'queued-next', state: 'QUEUED'}, {runId: 'done', state: 'ENDED'}]).runId,
        'done', 'with nothing live the most recent ending is the record to show');
    assert.equal(tailTarget([{runId: 'queued-next', state: 'QUEUED'}]).runId, 'queued-next',
        'a pure queued row is still a target: it has nothing to tail, but it is what the page shows');
    assert.equal(tailTarget([]), null);
    assert.equal(tailTarget(undefined), null);
});

test('agentMessageReplacesOnlySameRunDraft', () => {
    const text = '半句话';
    const parts = [{revision: 1, messageId: null, stream: 'stdout', phase: null, text}];
    const segments = [{messageId: null, stream: 'stdout', phase: null, text,
        firstRevision: 1, lastRevision: 1}];
    const tail = {...createTail('run-1'), text, segments, parts};
    const stored = {runId: 'run-1', role: 'agent', body: text, runRevision: 1};
    assert.equal(draftText(tail, []), '半句话', 'no stored row yet: the draft is the answer so far');
    assert.equal(draftText(tail, [{runId: 'run-2', role: 'agent', body: '别处的话', runRevision: 1}]), '半句话',
        'a message from another run must not erase the draft it did not produce');
    assert.equal(draftText(tail, [{...stored, body: ''}]), '',
        'runRevision covers the delta even when the body is not useful for comparison');
    assert.equal(draftText(tail, [{...stored, body: '别处的话'}]), '',
        'coverage is by revision, never by body text');
    assert.equal(draftText(tail, [{...stored, runRevision: null}]), '半句话',
        'without runRevision coverage is not proven');
    assert.equal(draftText(tail, [stored]), '',
        'the proven aggregate row covers the draft');
    assert.equal(draftText({...createTail('run-1'), text: ''}, []), '');
    assert.equal(draftText(null, []), '');
});

test('only the saved native identity is removed from the draft', () => {
    let tail = createTail('run-1');
    tail = reduceTail(tail, frame(1, 'run.text.delta', {messageId: 'native-1', text: '过程'}));
    tail = reduceTail(tail, frame(2, 'run.text.delta', {messageId: 'native-2', text: '最终答复'}));
    const stored = [{messageId: 'db-row', runId: 'run-1', role: 'agent', body: '过程', runRevision: 1,
        segments: [{segmentId: 's1', messageId: 'native-1', text: '过程', firstRevision: 1, lastRevision: 1}]}];
    assert.deepEqual(draftSegments(tail, stored).map(segment => segment.text), ['最终答复'],
        'native-1 is saved; native-2 has no stored counterpart and stays visible');
    assert.equal(draftText(tail, stored), '最终答复');
});

test('the same text under two native identities is not deduplicated by content', () => {
    let tail = createTail('run-1');
    tail = reduceTail(tail, frame(1, 'run.text.delta', {messageId: 'native-1', text: '同一句'}));
    tail = reduceTail(tail, frame(2, 'run.text.delta', {messageId: 'native-2', text: '同一句'}));
    const stored = [{messageId: 'db-row', runId: 'run-1', role: 'agent', body: '同一句', runRevision: 2,
        segments: [{segmentId: 's1', messageId: 'native-1', text: '同一句', firstRevision: 1, lastRevision: 1}]}];
    assert.deepEqual(draftSegments(tail, stored).map(segment => segment.text), ['同一句'],
        'only the identity that was saved disappears; the other identical text remains');
});

test('a saved native segment covers only its own identity and revision range', () => {
    let tail = createTail('run-1');
    tail = reduceTail(tail, frame(1, 'run.text.delta', {messageId: 'native-1', text: '已存'}));
    tail = reduceTail(tail, frame(2, 'run.text.delta', {messageId: 'native-1', text: '续'}));
    tail = reduceTail(tail, frame(3, 'run.text.delta', {messageId: 'native-2', text: '未存'}));
    const stored = [{runId: 'run-1', role: 'agent', body: '已存', runRevision: 3,
        segments: [{segmentId: 's1', messageId: 'native-1', text: '已存', firstRevision: 1, lastRevision: 1}]}];
    assert.deepEqual(draftSegments(tail, stored).map(segment => segment.text), ['续', '未存'],
        'revision 2 is after the saved range; native-2 is a different identity despite runRevision 3');
});

test('a fallback body uses runRevision for every delta, native id or not', () => {
    let tail = createTail('run-1');
    tail = reduceTail(tail, frame(1, 'run.text.delta', {messageId: 'native-1', text: '甲'}));
    tail = reduceTail(tail, frame(2, 'run.text.delta', {messageId: 'native-2', text: '乙'}));
    const mismatched = [{runId: 'run-1', role: 'agent', body: '完整正文', runRevision: 2,
        segments: [{segmentId: 'x', text: '不一致'}]}];
    assert.deepEqual(draftSegments(tail, mismatched).map(segment => segment.text), [],
        'unusable segments mean the whole saved row covers revisions 1..2');
    assert.deepEqual(draftSegments(tail, [{...mismatched[0], runRevision: 1}])
        .map(segment => segment.text), ['乙'], 'coverage ends at the stored runRevision');
});

test('a metadata revision cannot cover another unsaved native message', () => {
    let tail = createTail('run-1');
    tail = reduceTail(tail, frame(1, 'run.text.delta', {messageId: 'native-1', text: '甲'}));
    tail = reduceTail(tail, frame(2, 'run.text.delta', {messageId: 'native-1', text: '', mode: 'metadata',
        phase: 'final_answer'}));
    tail = reduceTail(tail, frame(3, 'run.text.delta', {messageId: 'native-2', text: '乙'}));
    const stored = [{runId: 'run-1', role: 'agent', body: '甲', runRevision: 2,
        segments: [{segmentId: 's1', messageId: 'native-1', text: '甲', firstRevision: 1, lastRevision: 2}]}];
    assert.deepEqual(draftSegments(tail, stored).map(segment => segment.text), ['乙'],
        'the metadata revision belongs to native-1 only');
});

test('a legacy aggregate row covers the revisions its runRevision names', () => {
    let tail = createTail('run-1');
    tail = reduceTail(tail, frame(1, 'run.text.delta', {messageId: 'native-1', text: '过程'}));
    tail = reduceTail(tail, frame(2, 'run.text.delta', {messageId: 'native-2', text: '最终答复'}));
    assert.deepEqual(draftSegments(tail, [{runId: 'run-1', role: 'agent', body: '过程', runRevision: 1}])
        .map(segment => segment.text), ['最终答复'], 'a saved revision is not dropped');
    assert.deepEqual(draftSegments(tail, [{runId: 'run-1', role: 'agent', body: '程', runRevision: 1}])
        .map(segment => segment.text), ['最终答复'],
    'coverage is the stored revision range, not the body wording');
    assert.deepEqual(draftSegments(tail, [{runId: 'run-1', role: 'agent', body: '过程最终答复', runRevision: 2}])
        .map(segment => segment.text), [], 'the whole aggregate row covers the whole draft');
    assert.deepEqual(draftSegments(tail, [{runId: 'run-1', role: 'agent', body: '过程最终答复'}])
        .map(segment => segment.text), ['过程', '最终答复'], 'without runRevision coverage is not proven');
});

test('valid names cannot prove coverage without the row runRevision', () => {
    let tail = createTail('run-1');
    tail = reduceTail(tail, frame(1, 'run.text.delta', {messageId: 'native-1', text: 'A'}));
    tail = reduceTail(tail, frame(2, 'run.text.delta', {messageId: 'native-2', text: 'B'}));
    const row = {runId: 'run-1', role: 'agent', body: 'AB', runRevision: null, segments: [
        {segmentId: 's1', messageId: 'native-1', text: 'A', firstRevision: 1, lastRevision: 1},
        {segmentId: 's2', messageId: 'native-2', text: 'B', firstRevision: 2, lastRevision: 2},
    ]};
    assert.equal(draftText(tail, [row]), 'AB',
        'a missing runRevision means nothing is proven saved, even with matching segments');
    assert.equal(draftText(tail, [{...row, runRevision: 2}]), '',
        'with runRevision the same segments cover both identities');
});

test('append order is preserved across anonymous and named text pieces', () => {
    let tail = createTail('run-1');
    tail = reduceTail(tail, frame(1, 'run.text.delta', {text: 'A'}));
    tail = reduceTail(tail, frame(2, 'run.text.delta', {messageId: 'native-b', text: 'B'}));
    tail = reduceTail(tail, frame(3, 'run.text.delta', {text: 'C'}));
    assert.deepEqual(draftSegments(tail, []).map(segment => segment.text), ['A', 'B', 'C'],
        'the live append keeps the order the events arrived in');
    const stored = {runId: 'run-1', role: 'agent', body: 'ABC', runRevision: 3, segments: [
        {segmentId: 's1', messageId: null, text: 'A', firstRevision: 1, lastRevision: 1},
        {segmentId: 's2', messageId: 'native-b', text: 'B', firstRevision: 2, lastRevision: 2},
        {segmentId: 's3', messageId: null, text: 'C', firstRevision: 3, lastRevision: 3},
    ]};
    assert.deepEqual(messageSegments(stored).map(segment => segment.text), ['A', 'B', 'C'],
        'the saved segments keep the same order after refresh');
    assert.deepEqual(draftSegments(tail, [stored]), [], 'the saved row covers the same ordered text');
});

test('an anonymous saved segment does not cover identified deltas', () => {
    let tail = createTail('run-1');
    tail = reduceTail(tail, frame(1, 'run.text.delta', {messageId: 'native-1', text: 'A'}));
    tail = reduceTail(tail, frame(2, 'run.text.delta', {messageId: 'native-2', text: 'B'}));
    const stored = [{runId: 'run-1', role: 'agent', body: 'whatever the saved body says', runRevision: 2, segments: [
        {segmentId: 'rev:1', phase: 'commentary', text: 'whatever the saved body says',
            firstRevision: 1, lastRevision: 1},
    ]}];
    assert.deepEqual(draftSegments(tail, stored).map(segment => segment.text), ['A', 'B'],
        'only a same-native segment can cover an identified delta');
});

test('usable segments without a runRevision never clear the draft', () => {
    let tail = createTail('run-1');
    tail = reduceTail(tail, frame(1, 'run.text.delta', {messageId: 'native-1', text: 'A'}));
    const stored = [{runId: 'run-1', role: 'agent', body: 'A', segments: [
        {segmentId: 'native-1', messageId: 'native-1', phase: 'commentary', text: 'A',
            firstRevision: 1, lastRevision: 1},
    ]}];
    assert.deepEqual(draftSegments(tail, stored).map(segment => segment.text), ['A'],
        'no saved version means no coverage proof');
});

test('a phase that arrives after its text updates the same native segment', () => {
    let tail = createTail('run-1');
    tail = reduceTail(tail, frame(1, 'run.text.delta', {messageId: 'native-1', text: '答案'}));
    tail = reduceTail(tail, frame(2, 'run.text.delta',
        {mode: 'metadata', text: '', messageId: 'native-1', phase: 'final_answer'}));
    assert.equal(tail.text, '答案', 'a metadata phase update never appends text');
    assert.equal(tail.segments.length, 1);
    assert.equal(tail.segments[0].phase, 'final_answer');
    assert.equal(tail.segments[0].lastRevision, 2, 'metadata is part of the segment coverage');
});

test('a metadata phase that arrives before the text is attached to the first delta', () => {
    let tail = createTail('run-1');
    tail = reduceTail(tail, frame(1, 'run.text.delta',
        {mode: 'metadata', text: '', messageId: 'native-1', phase: 'commentary'}));
    tail = reduceTail(tail, frame(2, 'run.text.delta', {messageId: 'native-1', text: '说明'}));
    assert.equal(tail.segments.length, 1);
    assert.equal(tail.segments[0].phase, 'commentary');
    assert.equal(tail.text, '说明');
});

test('a text delta without metadata mode is an append, never a replacement', () => {
    let tail = createTail('run-1');
    tail = reduceTail(tail, frame(1, 'run.text.delta', {messageId: 'native-1', text: '先到'}));
    tail = reduceTail(tail, frame(2, 'run.text.delta', {messageId: 'native-1', text: '后到', mode: 'replace'}));
    assert.equal(tail.text, '先到后到', 'only mode=metadata is non-appending');
});

test('reasoning text is not part of the public answer or its segments', () => {
    let tail = createTail('run-1');
    tail = reduceTail(tail, frame(1, 'run.text.delta', {stream: 'thought', messageId: 'm1', text: '私有推理'}));
    tail = reduceTail(tail, frame(2, 'run.text.delta', {stream: 'stdout', messageId: 'm2', text: '公开'}));
    assert.equal(tail.text, '公开');
    assert.deepEqual(tail.segments.map(segment => segment.text), ['公开']);
});

test('terminalBeforeSnapshotDoesNotBlankReply', () => {
    // The terminal frame arrives 600 ms before the row it settles; the snapshot that carries the stored
    // agent message is still one poll away. The reply must not disappear in between.
    const tail = reduceTail({...createTail('run-1'), text: 'finished answer', cursor: 4}, frame(5, 'run.turn.completed'));
    assert.equal(tail.terminal, 'run.turn.completed');
    assert.equal(draftText(tail, []), 'finished answer', 'an ending is not a stored answer');
});
