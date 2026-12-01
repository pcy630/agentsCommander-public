import test from 'node:test';
import assert from 'node:assert/strict';
import {
    applyEventPage,
    applySnapshotPage,
    beginSnapshotRefetch,
    compareProjectionSeq,
    createWorkflowProjection,
    isProjectionSeq,
    projectionEntities,
} from '../src/app/workflow/workflow-projection.mjs';
import {isWorkflowSchemaValid} from '../src/api/workflow-runtime-validator.mjs';
import {
    WORKFLOW_IDS,
    snapshotPage1,
    snapshotPage2,
    workflow,
    workflowEvent,
} from '../e2e/workflow.fixture.ts';

const scope = {hostId: WORKFLOW_IDS.hostId, projectId: WORKFLOW_IDS.projectId,
    workflowId: WORKFLOW_IDS.workflowId};
const page = overrides => ({...structuredClone(snapshotPage1), complete: true, nextCursor: null, ...overrides});
const eventPage = (events, overrides = {}) => ({
    schemaVersion: 1,
    hostId: WORKFLOW_IDS.hostId,
    workflowId: WORKFLOW_IDS.workflowId,
    afterSeq: '100',
    events,
    nextCursor: null,
    complete: true,
    expiresAt: '2026-11-07T00:15:00Z',
    ...overrides,
});
const withSeq = (seq, overrides = {}) => ({
    ...structuredClone(workflowEvent),
    workflowSeq: seq,
    eventId: `00000000-0000-4000-8000-${String(seq).padStart(12, '0')}`,
    ...overrides,
});
const entity = (kind, value) => ({kind, value});
const validPage = pageValue => {
    assert.equal(isWorkflowSchemaValid('SnapshotPage', pageValue), true,
        JSON.stringify(pageValue).slice(0, 1200));
};

function loaded() {
    return applySnapshotPage(createWorkflowProjection(scope), page({
        appliedWorkflowSeq: '100',
        items: [entity('WORKFLOW', {...workflow, activeCount: 3})],
    })).state;
}

test('activeCount is unknown before the Workflow entity, not zero', () => {
    const state = createWorkflowProjection(scope);
    assert.equal(state.activeCount, null);
    assert.equal(state.activeCountKnown, false);
    assert.equal(state.snapshotComplete, false);
});

test('an incomplete snapshot is staged and does not erase old facts or turn a missing count into zero', () => {
    const first = applySnapshotPage(createWorkflowProjection(scope), page({
        complete: false,
        nextCursor: 'page-2',
        appliedWorkflowSeq: '100',
        items: [entity('WORKFLOW', {...workflow, activeCount: 2})],
    }));
    assert.equal(first.rejected, null);
    assert.equal(first.state.snapshotComplete, false);
    assert.equal(first.state.activeCount, null, 'an unfinished snapshot is not complete data');
    const second = applySnapshotPage(first.state, page({
        complete: true,
        nextCursor: null,
        appliedWorkflowSeq: '100',
        items: [entity('WORKFLOW', {...workflow, activeCount: 2}),
            entity('TASK', {taskId: WORKFLOW_IDS.taskId, workflowId: scope.workflowId,
                lifecycle: 'ACTIVE', entityRevision: '1'})],
    }));
    assert.equal(second.rejected, null);
    assert.equal(second.state.snapshotComplete, true);
    assert.equal(second.state.activeCount, 2);
    assert.equal(projectionEntities(second.state).length, 2);
    assert.equal(second.state.eventCursor, '100');
});

test('a complete snapshot that withdraws the Workflow entity makes the current count unknown, not stale-authoritative', () => {
    const state = loaded();
    const nextPage = page({
        snapshotId: '00000000-0000-4000-8000-000000000088',
        appliedWorkflowSeq: '101',
        coverage: ['DELIVERY'],
        items: [],
    });
    validPage(nextPage);
    const next = applySnapshotPage(beginSnapshotRefetch(state), nextPage);
    assert.equal(next.rejected, null);
    assert.equal(next.state.snapshotComplete, true);
    assert.equal(next.state.activeCount, null, 'a missing current Workflow is not the old authoritative count');
    assert.equal(next.state.activeCountKnown, false);
    assert.equal(projectionEntities(next.state).length, 0);
    assert.equal(next.state.snapshotWatermark, '101');

    const backwards = applySnapshotPage(next.state, page({
        appliedWorkflowSeq: '100', coverage: ['WORKFLOW'],
        items: [entity('WORKFLOW', {...workflow, activeCount: 9})],
    }));
    assert.equal(backwards.rejected, 'watermark-backwards');
    assert.equal(backwards.state.activeCount, null, 'a rejected old watermark cannot restore the count');
});

test('same-watermark refresh and a later coverage recovery install the new authoritative count', () => {
    const state = loaded();
    const refreshed = page({
        snapshotId: '00000000-0000-4000-8000-000000000089',
        appliedWorkflowSeq: '100', coverage: ['WORKFLOW'],
        items: [entity('WORKFLOW', {...workflow, activeCount: 4})],
    });
    validPage(refreshed);
    const afterRefresh = applySnapshotPage(state, refreshed);
    assert.equal(afterRefresh.rejected, null);
    assert.equal(afterRefresh.state.activeCount, 4);
    assert.equal(afterRefresh.state.activeCountKnown, true);

    const recovered = page({
        snapshotId: '00000000-0000-4000-8000-000000000090',
        appliedWorkflowSeq: '102', coverage: ['WORKFLOW'],
        items: [entity('WORKFLOW', {...workflow, activeCount: 5})],
    });
    validPage(recovered);
    const afterRecovery = applySnapshotPage(afterRefresh.state, recovered);
    assert.equal(afterRecovery.rejected, null);
    assert.equal(afterRecovery.state.activeCount, 5);
    assert.equal(afterRecovery.state.activeCountKnown, true);
});

test('an incomplete refresh retains old facts only as staged/stale state, then accepts its new count', () => {
    const state = loaded();
    const refetch = beginSnapshotRefetch(state);
    const stagedPage = page({
        snapshotId: '00000000-0000-4000-8000-000000000091',
        complete: false, nextCursor: 'page-2', appliedWorkflowSeq: '101',
        coverage: ['WORKFLOW'], items: [entity('WORKFLOW', {...workflow, activeCount: 4})],
    });
    validPage(stagedPage);
    const staged = applySnapshotPage(refetch, stagedPage);
    assert.equal(staged.rejected, null);
    assert.equal(staged.state.snapshotComplete, false);
    assert.equal(staged.state.activeCount, 3, 'unfinished data does not replace the committed count');
    assert.equal(staged.state.snapshotStaging.id, '00000000-0000-4000-8000-000000000091');

    const finalPage = page({
        snapshotId: '00000000-0000-4000-8000-000000000091',
        complete: true, nextCursor: null, appliedWorkflowSeq: '101',
        coverage: ['WORKFLOW'], items: [entity('WORKFLOW', {...workflow, activeCount: 4})],
    });
    validPage(finalPage);
    const completed = applySnapshotPage(staged.state, finalPage);
    assert.equal(completed.rejected, null);
    assert.equal(completed.state.snapshotComplete, true);
    assert.equal(completed.state.activeCount, 4);
    assert.equal(completed.state.activeCountKnown, true);
    assert.equal(completed.state.needsSnapshot, false);
    assert.equal(completed.state.refetching, false);
});

test('paged completion of a WORKFLOW-withdrawing snapshot also clears the current count', () => {
    const state = loaded();
    const partialPage = page({
        snapshotId: '00000000-0000-4000-8000-000000000092',
        complete: false, nextCursor: 'page-2', appliedWorkflowSeq: '102',
        coverage: ['DELIVERY'], items: [],
    });
    const finalPage = page({
        snapshotId: '00000000-0000-4000-8000-000000000092',
        complete: true, nextCursor: null, appliedWorkflowSeq: '102',
        coverage: ['DELIVERY'], items: [],
    });
    validPage(partialPage);
    validPage(finalPage);
    const partial = applySnapshotPage(beginSnapshotRefetch(state), partialPage);
    assert.equal(partial.rejected, null);
    assert.equal(partial.state.activeCount, 3, 'incomplete replacement keeps the old stale view');
    assert.equal(partial.state.snapshotComplete, false);
    const completed = applySnapshotPage(partial.state, finalPage);
    assert.equal(completed.rejected, null);
    assert.equal(completed.state.snapshotWatermark, '102');
    assert.equal(completed.state.snapshotComplete, true);
    assert.equal(completed.state.activeCount, null);
    assert.equal(completed.state.activeCountKnown, false);
    assert.equal(projectionEntities(completed.state).length, 0);
});

test('a complete PROFILE/BINDING coverage withdrawal drops old entities and the old count', () => {
    const profile = {
        profileSnapshotId: '00000000-0000-4000-8000-000000000031', harness: 'fixture',
        harnessVersion: '1', model: 'fixture', acceptanceMode: 'TOOL_ACK', facts: [],
        capabilityEvidenceRefs: [],
    };
    const binding = {
        bindingId: '00000000-0000-4000-8000-000000000017', generation: '2', role: 'DEVELOPER',
        profileSnapshotId: profile.profileSnapshotId, conversationId: null,
        workspaceId: '00000000-0000-4000-8000-000000000018', executionContextId: null,
    };
    const firstPage = page({
        appliedWorkflowSeq: '100', coverage: ['WORKFLOW', 'PROFILE', 'BINDING'],
        items: [entity('WORKFLOW', {...workflow, activeCount: 3}),
            entity('PROFILE', profile), entity('BINDING', binding)],
    });
    validPage(firstPage);
    const first = applySnapshotPage(createWorkflowProjection(scope), firstPage);
    assert.equal(first.rejected, null);
    assert.equal(projectionEntities(first.state).length, 3);

    const withdrawn = page({
        snapshotId: '00000000-0000-4000-8000-000000000093',
        appliedWorkflowSeq: '101', coverage: ['PROFILE', 'BINDING'], items: [],
    });
    validPage(withdrawn);
    const next = applySnapshotPage(first.state, withdrawn);
    assert.equal(next.rejected, null);
    assert.equal(projectionEntities(next.state).length, 0, 'old PROFILE/BINDING entities are withdrawn');
    assert.equal(next.state.activeCount, null);
    assert.equal(next.state.activeCountKnown, false);
});

test('scope and backwards watermark answers are refused whole', () => {
    const state = loaded();
    const foreign = applySnapshotPage(state, page({
        workflowId: '00000000-0000-4000-8000-000000000099',
        appliedWorkflowSeq: '101',
    }));
    assert.equal(foreign.rejected, 'stale-scope');
    assert.equal(foreign.state, state);

    const foreignHost = applySnapshotPage(state, page({
        hostId: '00000000-0000-4000-8000-000000000099',
        appliedWorkflowSeq: '101',
    }));
    assert.equal(foreignHost.rejected, 'stale-scope');
    assert.equal(foreignHost.state, state);

    const backwards = applySnapshotPage(state, page({appliedWorkflowSeq: '99'}));
    assert.equal(backwards.rejected, 'watermark-backwards');
    assert.equal(backwards.state, state);
});

test('events apply in exact decimal order and duplicates/old frames are ignored', () => {
    const state = loaded();
    const first = withSeq('101', {entity: entity('WORKFLOW',
        {workflowId: scope.workflowId, activeCount: 4, entityRevision: '2'})});
    const applied = applyEventPage(state, eventPage([first]));
    assert.deepEqual(applied.applied, [first.eventId]);
    assert.equal(applied.state.eventCursor, '101');
    assert.equal(applied.state.activeCount, 4, 'a Workflow event updates the authoritative count too');

    const duplicate = applyEventPage(applied.state, eventPage([first]));
    assert.deepEqual(duplicate.applied, []);
    assert.deepEqual(duplicate.ignored.map(item => item.reason), ['duplicate']);
    assert.equal(duplicate.state.eventCursor, '101');

    const stale = applyEventPage(applied.state, eventPage([withSeq('100')]));
    assert.deepEqual(stale.ignored.map(item => item.reason), ['stale']);
    assert.equal(stale.state.eventCursor, '101');
});

test('a sequence gap stops the watermark and asks for a snapshot instead of guessing', () => {
    const state = loaded();
    const gap = applyEventPage(state, eventPage([withSeq('102')]));
    assert.equal(gap.rejected, null);
    assert.deepEqual(gap.applied, []);
    assert.equal(gap.state.eventCursor, '100');
    assert.equal(gap.state.needsSnapshot, true);
    assert.equal(projectionEntities(gap.state).length, projectionEntities(state).length);
});

test('unknown event version/type is preserved raw and does not advance the watermark', () => {
    const state = loaded();
    const future = applyEventPage(state, eventPage([withSeq('101', {
        schemaVersion: 2,
        type: 'FUTURE_ENTITY_UPSERTED',
    })]));
    assert.deepEqual(future.applied, []);
    assert.equal(future.state.eventCursor, '100');
    assert.equal(future.state.needsUpgrade, true);
    assert.equal(future.state.uninterpreted.at(-1).source, 'event');

    const unknownType = applyEventPage(state, eventPage([withSeq('101', {type: 'OTHER'})]));
    assert.equal(unknownType.state.eventCursor, '100');
    assert.equal(unknownType.state.uninterpreted.at(-1).source, 'event');
});

test('events from another scope are ignored without touching entities', () => {
    const state = loaded();
    const foreign = applyEventPage(state, eventPage([withSeq('101', {
        workflowId: WORKFLOW_IDS.projectId,
    })]));
    assert.deepEqual(foreign.applied, []);
    assert.deepEqual(foreign.ignored.map(item => item.reason), ['stale-scope']);
    assert.equal(foreign.state.eventCursor, '100');

    const foreignHost = applyEventPage(state, eventPage([withSeq('101', {
        hostId: '00000000-0000-4000-8000-000000000099',
    })]));
    assert.deepEqual(foreignHost.ignored.map(item => item.reason), ['stale-scope']);
    assert.equal(foreignHost.state.eventCursor, '100');
});

test('event entityRevision is replacement data, not a cross-object ordering key', () => {
    const state = loaded();
    const event = withSeq('101', {
        entity: entity('WORKFLOW', {workflowId: scope.workflowId, activeCount: 9, entityRevision: '1'}),
    });
    const applied = applyEventPage(state, eventPage([event]));
    assert.deepEqual(applied.applied, [event.eventId]);
    assert.equal(projectionEntities(applied.state).find(item => item.kind === 'WORKFLOW')
        .value.activeCount, 9, 'the fixture entity is applied as replacement; entityRevision is not compared');
    assert.equal(applied.state.activeCount, 9, 'the count follows the complete Workflow entity');
});

test('decimal Seq supports >2^53 and rejects non-canonical/overflow values', () => {
    assert.equal(isProjectionSeq('9007199254740993'), true);
    assert.equal(compareProjectionSeq('9007199254740993', '9007199254740994'), -1);
    assert.equal(isProjectionSeq('9223372036854775807'), true);
    assert.equal(isProjectionSeq('9223372036854775808'), false);
    assert.equal(isProjectionSeq('01'), false);
    assert.equal(isProjectionSeq(9007199254740993), false);
    const above = loaded();
    const applied = applyEventPage(above, eventPage([withSeq('9007199254740994')]));
    assert.equal(applied.rejected, null);
    assert.equal(applied.state.needsSnapshot, true, 'a jump is still a gap even above 2^53');
});

test('cursor expiry keeps last facts visible while a new snapshot is required', () => {
    const state = loaded();
    const refetch = beginSnapshotRefetch(state);
    assert.equal(refetch.needsSnapshot, true);
    assert.equal(refetch.refetching, true);
    assert.equal(refetch.snapshotComplete, false);
    assert.equal(refetch.activeCount, 3);
    assert.equal(projectionEntities(refetch).length, 1);
});
