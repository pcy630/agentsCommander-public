import test from 'node:test';
import assert from 'node:assert/strict';
import {createTailer} from '../src/app/tailer.mjs';

const frame = (revision, type, payload = {}) => ({
    eventId: `00000000-0000-0000-0000-${String(revision).padStart(12, '0')}`,
    runId: 'run-1', revision, type, occurredAt: '2026-10-21T10:00:00Z', payload,
});
const delta = (revision, text) => frame(revision, 'run.text.delta', {text});
const done = revision => frame(revision, 'run.turn.completed', {detail: 'ok'});
const settle = () => new Promise(resolve => setImmediate(resolve));

/** A manual clock: retries run only when the test says so, which is what a real 3 s backoff would do. */
function clock() {
    const jobs = [];
    return {
        timer: work => { jobs.push(work); return jobs.length; },
        clear: () => jobs.splice(0, jobs.length),
        async run() {
            const due = jobs.splice(0, jobs.length);
            for (const work of due) work();
            await settle();
        },
        pending: () => jobs.length,
    };
}

/** A transport that hands out the frames it was given, then behaves as instructed. */
function transport(frames, {failOnce = false} = {}) {
    const calls = [];
    let failed = false;
    return {
        calls,
        open: async ({after, onFrame}) => {
            calls.push(after);
            for (const event of frames) if (event.revision > after) onFrame(event);
            if (failOnce && !failed) { failed = true; throw new Error('stream dropped'); }
        },
    };
}

test('a dropped stream is retried from the last applied revision, so nothing is replayed twice', async () => {
    const wire = transport([delta(1, 'a'), delta(2, 'b')], {failOnce: true});
    const time = clock();
    const tailer = createTailer({open: wire.open, timer: time.timer, clear: time.clear});
    tailer.follow('run-1');
    await settle();
    assert.equal(tailer.current().text, 'ab');
    assert.equal(tailer.current().cursor, 2);
    assert.equal(time.pending(), 1, 'a dropped stream schedules exactly one retry');

    await time.run();
    assert.deepEqual(wire.calls, [0, 2], 'the retry asks for what it does not have');
    assert.equal(tailer.current().text, 'ab', 'reconnecting does not duplicate the text');
    tailer.stop();
});

test('frames that arrive during the outage are delivered once on reconnect', async () => {
    const time = clock();
    let open = async ({after, onFrame}) => {
        for (const event of [delta(1, 'a')]) if (event.revision > after) onFrame(event);
        throw new Error('down');
    };
    const tailer = createTailer({open: request => open(request), timer: time.timer, clear: time.clear});
    tailer.follow('run-1');
    await settle();
    open = async ({after, onFrame}) => {
        for (const event of [delta(2, 'b'), delta(3, 'c')]) if (event.revision > after) onFrame(event);
    };
    await time.run();
    assert.equal(tailer.current().text, 'abc');
    tailer.stop();
});

test('retainedTailResumesAtAppliedCursor', async () => {
    const wire = transport([delta(1, 'a'), frame(2, 'run.tool', {kind: 'commandExecution', text: 'npm test'})]);
    const time = clock();
    const tailer = createTailer({open: wire.open, timer: time.timer, clear: time.clear});
    tailer.follow('run-1');
    await settle();
    // The page hands the tail it already folded back to the store for the same run: it continues from
    // its own applied cursor, and neither the text nor the process log is replayed into a second copy.
    tailer.follow('run-1', tailer.current());
    await settle();
    assert.equal(tailer.current().steps.length, 1, 'the process log survives a re-follow of the same run');
    assert.equal(tailer.current().text, 'a');
    assert.deepEqual(wire.calls, [0, 2], 'the resumed stream asks for what it does not have');
    tailer.stop();
});

test('a different run starts from a clean tail', async () => {
    const wire = transport([delta(1, 'a')]);
    const time = clock();
    const tailer = createTailer({open: wire.open, timer: time.timer, clear: time.clear});
    tailer.follow('run-1');
    await settle();
    // A tail belongs to its run: handing another run's tail over is ignored, not merged.
    tailer.follow('run-2', tailer.current());
    await settle();
    assert.equal(tailer.current().runId, 'run-2');
    assert.equal(tailer.current().text, '', 'frames of the previous run do not leak into the new tail');
    assert.deepEqual(wire.calls, [0, 0], 'a new run replays from its own first revision');
    tailer.stop();
});

test('coldTailStartsAtZeroDespiteSnapshotCursor', async () => {
    // The snapshot said the server had written 12 revisions, but this run's stream only holds 1..5: the
    // client has applied none of them. Starting at the snapshot's cursor would silently drop the prefix.
    const prefix = ['你', '好', '，', '世', '界'];
    const wire = transport(prefix.map((part, index) => delta(index + 1, part)));
    const time = clock();
    const tailer = createTailer({open: wire.open, timer: time.timer, clear: time.clear});
    tailer.follow('run-1');
    await settle();
    assert.deepEqual(wire.calls, [0], 'a cold tail asks for revision 0, not for the snapshot cursor');
    assert.equal(tailer.current().text, prefix.join(''));
    assert.equal(tailer.current().cursor, 5);
    tailer.stop();
});

test('lateSnapshotCannotReplaceCurrentConversation', async () => {
    const published = [];
    const seen = [];
    const time = clock();
    // A transport that keeps its onFrame so the test can deliver a frame after the page moved on.
    const held = [];
    const tailer = createTailer({
        open: async ({runId, after, onFrame}) => { seen.push(`${runId}@${after}`); held.push(onFrame); },
        publish: tail => published.push(tail),
        timer: time.timer, clear: time.clear,
    });
    tailer.follow('run-a');
    await settle();
    tailer.follow('run-b');
    await settle();
    // The old stream was aborted, but a frame already in flight can still be delivered here.
    held[0](delta(7, 'from the old stream'));
    assert.equal(tailer.current().runId, 'run-b');
    assert.equal(tailer.current().text, '', 'a frame from the superseded run never reaches the page');
    assert.equal(published.at(-1).runId, 'run-b');
    assert.deepEqual(seen, ['run-a@0', 'run-b@0']);
    tailer.stop();
});

test('an old stream that errors after the page moved on never reconnects or publishes', async () => {
    const time = clock();
    const opened = [];
    const published = [];
    const held = [];
    const make = runId => createTailer({
        open: async ({runId: target, after, onFrame, signal}) => {
            opened.push(`${target}@${after}`);
            held.push({onFrame, signal});
            // Keep the stream open until the test decides; a late rejection models a dropped connection
            // whose error callback only reaches the client after the user switched conversation.
            await new Promise((resolve, reject) => {
                signal.addEventListener('abort', () => resolve(), {once: true});
                held.at(-1).fail = reject;
            });
        },
        publish: tail => published.push(tail?.runId ?? null),
        timer: time.timer, clear: time.clear,
    });

    const frameFor = (runId, revision, text) => ({
        eventId: `00000000-0000-0000-0000-${String(revision).padStart(12, '0')}`,
        runId, revision, type: 'run.text.delta', occurredAt: '2026-10-21T10:00:00Z', payload: {text},
    });

    const first = make('run-a');
    first.follow('run-a');
    await settle();
    assert.deepEqual(opened, ['run-a@0']);

    // The page leaves: the old tailer is stopped before the new one exists (what App's cleanup does).
    first.stop();
    const second = make('run-b');
    second.follow('run-b');
    await settle();

    // The old stream now errors and tries to deliver a frame; neither may affect the page or the wire.
    held[0].fail(new Error('dropped'));
    held[0].onFrame(frameFor('run-a', 9, 'from the old stream'));
    await settle();
    assert.equal(time.pending(), 0, 'a stopped tailer schedules no retry after a late error');
    assert.deepEqual(opened, ['run-a@0', 'run-b@0'], 'the late error opens nothing with another run');
    assert.equal(second.current().runId, 'run-b');
    assert.equal(second.current().text, '', 'the old frame never reaches the new tail');
    assert.equal(published.at(-1), 'run-b');

    // The new stream still delivers its own frames.
    held[1].onFrame(frameFor('run-b', 1, 'b'));
    await settle();
    assert.equal(second.current().text, 'b', 'the live stream keeps delivering after the old error');
    second.stop();
    first.close();
});

test('a closed run stops reading at its terminal frame', async () => {
    let opened = 0;
    const wire = transport([delta(1, 'a'), done(2)]);
    const time = clock();
    const tailer = createTailer({
        open: request => { opened += 1; return wire.open(request); },
        timer: time.timer, clear: time.clear, stopOnTerminal: true,
    });
    tailer.follow('run-1');
    await settle();
    assert.equal(tailer.current().terminal, 'run.turn.completed');
    assert.equal(opened, 1, 'a terminal frame ends the subscription instead of polling forever');
    assert.equal(time.pending(), 0, 'nothing is scheduled after the terminal frame');
});

test('a closed run whose frames are already folded opens no stream at all', async () => {
    let opened = 0;
    const time = clock();
    const tailer = createTailer({
        open: async () => { opened += 1; },
        timer: time.timer, clear: time.clear, stopOnTerminal: true,
    });
    tailer.follow('run-1');
    await settle();
    // Pretend the terminal frame is already folded: re-following must not reconnect.
    tailer.current().terminal = done(9);
    tailer.follow('run-1', tailer.current());
    await settle();
    assert.equal(opened, 1);
});

test('stop cancels the retry and ignores a late frame', async () => {
    const time = clock();
    const tailer = createTailer({
        open: async () => { throw new Error('down'); },
        timer: time.timer, clear: time.clear,
    });
    tailer.follow('run-1');
    await settle();
    assert.equal(time.pending(), 1, 'a failed open schedules exactly one retry');
    tailer.stop();
    assert.equal(time.pending(), 0, 'stop clears the pending retry');
    await time.run();
    assert.equal(tailer.current().text, '');
});

test('close forgets the tail so the panel cannot show another conversation’s run', async () => {
    const wire = transport([delta(1, 'a')]);
    const published = [];
    const time = clock();
    const tailer = createTailer({
        open: wire.open, publish: tail => published.push(tail),
        timer: time.timer, clear: time.clear,
    });
    tailer.follow('run-1');
    await settle();
    tailer.close();
    assert.equal(tailer.current(), null);
    assert.equal(published.at(-1), null);
});
