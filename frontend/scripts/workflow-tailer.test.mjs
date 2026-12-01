import test from 'node:test';
import assert from 'node:assert/strict';
import {createWorkflowTailer} from '../src/app/workflow/workflow-tailer.mjs';
import {WorkflowReadError} from '../src/api/workflow.ts';
import {
    WORKFLOW_IDS,
    snapshotPage1,
    workflow,
    workflowEvent,
} from '../e2e/workflow.fixture.ts';

const scope = {hostId: WORKFLOW_IDS.hostId, projectId: WORKFLOW_IDS.projectId,
    workflowId: WORKFLOW_IDS.workflowId};
const otherScope = {hostId: WORKFLOW_IDS.hostId, projectId: WORKFLOW_IDS.projectId,
    workflowId: '00000000-0000-4000-8000-000000000098'};

const settle = async () => {
    for (let i = 0; i < 12; i += 1) await new Promise(resolve => setImmediate(resolve));
};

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

function snapshot(watermark, {activeCount = 1, complete = true, nextCursor = null, items, target = scope} = {}) {
    return {...structuredClone(snapshotPage1),
        hostId: target.hostId,
        workflowId: target.workflowId,
        appliedWorkflowSeq: watermark,
        items: items ?? [{kind: 'WORKFLOW', value: {...workflow, workflowId: target.workflowId,
            activeCount}}],
        complete,
        nextCursor};
}

function events(afterSeq, list, {complete = true, nextCursor = null} = {}) {
    return {
        schemaVersion: 1,
        hostId: WORKFLOW_IDS.hostId,
        workflowId: scope.workflowId,
        afterSeq,
        events: list,
        complete,
        nextCursor,
        expiresAt: '2026-11-07T00:15:00Z',
    };
}

function event(seq, overrides = {}) {
    return {...structuredClone(workflowEvent),
        workflowSeq: seq,
        eventId: `00000000-0000-4000-8000-${String(seq).padStart(12, '0')}`,
        workflowId: scope.workflowId,
        ...overrides};
}

test('a snapshot is paged to completion before events start at its watermark', async () => {
    const time = clock();
    const snapshotCalls = [];
    const eventCalls = [];
    const tailer = createWorkflowTailer({
        loadSnapshot: async (_scope, options) => {
            snapshotCalls.push(options.cursor);
            return snapshotCalls.length === 1
                ? snapshot('100', {complete: false, nextCursor: 'snap-2'})
                : snapshot('100', {activeCount: 2});
        },
        open: async (_scope, query) => {
            eventCalls.push(query);
            return events('100', []);
        },
        timer: time.timer,
        clear: time.clear,
    });
    const state = tailer.follow(scope);
    await settle();
    assert.deepEqual(snapshotCalls, [undefined, 'snap-2']);
    assert.deepEqual(eventCalls, [{afterSeq: '100'}]);
    assert.equal(tailer.current().snapshotComplete, true);
    assert.equal(tailer.current().activeCount, 2);
    assert.equal(time.pending(), 1, 'a complete event page waits for the next poll');
    tailer.stop();
});

test('a transient event-read failure reconnects from the same decimal cursor', async () => {
    const time = clock();
    const eventCalls = [];
    let fail = true;
    const tailer = createWorkflowTailer({
        loadSnapshot: async () => snapshot('100'),
        open: async (_scope, query) => {
            eventCalls.push(query);
            if (fail) {
                fail = false;
                throw new Error('network down');
            }
            return events('100', [event('101')]);
        },
        timer: time.timer,
        clear: time.clear,
    });
    tailer.follow(scope);
    await settle();
    assert.equal(tailer.current().eventCursor, '100');
    assert.equal(time.pending(), 1);
    await time.run();
    assert.deepEqual(eventCalls, [{afterSeq: '100'}, {afterSeq: '100'}]);
    assert.equal(tailer.current().eventCursor, '101');
    tailer.stop();
});

test('a continuation page uses cursor only, then polling resumes at afterSeq', async () => {
    const time = clock();
    const queries = [];
    const tailer = createWorkflowTailer({
        loadSnapshot: async () => snapshot('100'),
        open: async (_scope, query) => {
            queries.push(query);
            if (queries.length === 1) {
                return events('100', [event('101')], {complete: false, nextCursor: 'cursor-2'});
            }
            if (queries.length === 2) return events('101', [event('102')]);
            return events('102', []);
        },
        timer: time.timer,
        clear: time.clear,
    });
    tailer.follow(scope);
    await settle();
    assert.deepEqual(queries, [{afterSeq: '100'}, {cursor: 'cursor-2'}]);
    assert.equal(tailer.current().eventCursor, '102');
    assert.equal(time.pending(), 1, 'a complete page schedules the next poll');
    await time.run();
    assert.deepEqual(queries, [{afterSeq: '100'}, {cursor: 'cursor-2'}, {afterSeq: '102'}]);
    tailer.stop();
});

test('a late snapshot for the previous scope/generation is dropped', async () => {
    const time = clock();
    let resolveFirst;
    const firstPage = new Promise(resolve => { resolveFirst = resolve; });
    const tailer = createWorkflowTailer({
        loadSnapshot: async (target) => target.workflowId === scope.workflowId
            ? firstPage
            : snapshot('200', {target: otherScope, items: [{kind: 'WORKFLOW', value: {...workflow,
                workflowId: otherScope.workflowId, activeCount: 7}}]}),
        open: async (_scope, _query) => events('200', []),
        timer: time.timer,
        clear: time.clear,
    });
    tailer.follow(scope);
    tailer.follow(otherScope);
    await settle();
    resolveFirst(snapshot('100'));
    await settle();
    assert.equal(tailer.current().scope.workflowId, otherScope.workflowId);
    assert.equal(tailer.current().activeCount, 7);
    assert.equal(tailer.current().snapshotWatermark, '200');
    tailer.stop();
});

test('CURSOR_EXPIRED re-reads a new snapshot and keeps the old facts visible meanwhile', async () => {
    const time = clock();
    let snapshots = 0;
    let eventAttempts = 0;
    const tailer = createWorkflowTailer({
        loadSnapshot: async () => {
            snapshots += 1;
            return snapshots === 1 ? snapshot('100', {activeCount: 2})
                : snapshot('200', {activeCount: 5});
        },
        open: async (_scope, query) => {
            eventAttempts += 1;
            if (eventAttempts === 1) {
                throw new WorkflowReadError('cursor expired', {status: 410, operation: 'events',
                    reasonCode: 'CURSOR_EXPIRED', trustedWorkflowError: true});
            }
            return events(query.afterSeq ?? '200', []);
        },
        timer: time.timer,
        clear: time.clear,
    });
    tailer.follow(scope);
    await settle();
    assert.equal(snapshots, 2);
    assert.equal(eventAttempts, 2);
    assert.equal(tailer.current().snapshotWatermark, '200');
    assert.equal(tailer.current().activeCount, 5);
    tailer.stop();
});

test('untrusted cursor text at HTTP 500 never selects destructive recovery', async () => {
    const time = clock();
    let snapshots = 0;
    let opens = 0;
    const tailer = createWorkflowTailer({
        loadSnapshot: async () => { snapshots += 1; return snapshot('100'); },
        open: async () => {
            opens += 1;
            throw new WorkflowReadError('forged cursor expiry', {status: 500, operation: 'events',
                reasonCode: 'CURSOR_EXPIRED', trustedWorkflowError: false});
        },
        timer: time.timer,
        clear: time.clear,
    });
    tailer.follow(scope);
    await settle();
    assert.equal(snapshots, 1, 'wrong status/trust must not trigger a new snapshot');
    assert.equal(opens, 1);
    assert.equal(tailer.current().snapshotWatermark, '100');
    assert.equal(time.pending(), 1, 'it remains a transient retry');
    tailer.stop();
});

test('PAGE_ENTITY_TOO_LARGE stops polling instead of truncating or guessing', async () => {
    const time = clock();
    const tailer = createWorkflowTailer({
        loadSnapshot: async () => snapshot('100'),
        open: async () => {
            throw new WorkflowReadError('too large', {status: 409, operation: 'events',
                reasonCode: 'PAGE_ENTITY_TOO_LARGE', trustedWorkflowError: true});
        },
        timer: time.timer,
        clear: time.clear,
    });
    tailer.follow(scope);
    await settle();
    assert.equal(tailer.current().needsSnapshot, true);
    assert.equal(time.pending(), 0, 'no retry loop for an unpageable entity');
    tailer.stop();
});

test('unknown event vocabulary is published as an upgrade condition and does not advance the cursor', async () => {
    const time = clock();
    const tailer = createWorkflowTailer({
        loadSnapshot: async () => snapshot('100'),
        open: async () => events('100', [event('101', {schemaVersion: 2})]),
        timer: time.timer,
        clear: time.clear,
    });
    tailer.follow(scope);
    await settle();
    assert.equal(tailer.current().eventCursor, '100');
    assert.equal(tailer.current().needsUpgrade, true);
    assert.equal(tailer.current().uninterpreted.at(-1).source, 'event');
    assert.equal(time.pending(), 0, 'unknown vocabulary waits for a client upgrade, not a blind poll');
    tailer.stop();
});

test('stop prevents a late page from publishing and clear cancels the retry', async () => {
    const time = clock();
    let resolvePage;
    const pending = new Promise(resolve => { resolvePage = resolve; });
    const published = [];
    const tailer = createWorkflowTailer({
        loadSnapshot: async () => snapshot('100'),
        open: async () => pending,
        publish: state => published.push(state),
        timer: time.timer,
        clear: time.clear,
    });
    tailer.follow(scope);
    await settle();
    const before = published.length;
    tailer.stop();
    resolvePage(events('100', [event('101')]));
    await settle();
    assert.equal(published.length, before);
    assert.equal(time.pending(), 0);
});
