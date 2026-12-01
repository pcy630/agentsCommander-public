import test from 'node:test';
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {readFile} from 'node:fs/promises';
import {
    isKnownWorkflowEntityKind,
    validateWorkflowSchema,
} from '../src/api/workflow-runtime-validator.mjs';
import {
    WORKFLOW_SCHEMA,
    WORKFLOW_SCHEMA_SHA256,
    WORKFLOW_SCHEMA_INPUT_SHA256,
} from '../src/api/workflow-runtime-schema.mjs';
import {
    conflictError,
    deliveries,
    nativeDecisions,
    receipt,
    snapshotPage1,
    eventPage,
    workflowEvent,
} from '../e2e/workflow.fixture.ts';

const root = new URL('../../', import.meta.url);
const openapiText = await readFile(new URL('contracts/openapi.yaml', root), 'utf8');
const eventText = await readFile(new URL('contracts/events/workflow-v1.schema.json', root), 'utf8');
const openapi = JSON.parse(openapiText);
const eventSchema = JSON.parse(eventText);

function rewriteRefs(value) {
    if (Array.isArray(value)) return value.map(rewriteRefs);
    if (value === null || typeof value !== 'object') return value;
    return Object.fromEntries(Object.entries(value).map(([key, child]) => [
        key,
        key === '$ref' && typeof child === 'string'
            ? child.replaceAll('#/components/schemas/', '#/$defs/')
            : rewriteRefs(child),
    ]));
}

test('generated runtime schema is bound to the frozen candidate.4 inputs', () => {
    const normalized = JSON.stringify({$defs: rewriteRefs(openapi.components.schemas)});
    const expected = createHash('sha256').update(normalized).digest('hex');
    assert.equal(WORKFLOW_SCHEMA_SHA256, expected);
    assert.equal(JSON.stringify(WORKFLOW_SCHEMA), normalized);
    const inputs = createHash('sha256').update(JSON.stringify([
        createHash('sha256').update(openapiText).digest('hex'),
        createHash('sha256').update(eventText).digest('hex'),
    ])).digest('hex');
    assert.equal(WORKFLOW_SCHEMA_INPUT_SHA256, inputs);
});

test('full receipt and page schemas accept actual positive fixtures', () => {
    for (const [name, value] of [['WorkflowCommandReceipt', receipt],
        ['SnapshotPage', snapshotPage1], ['EventPage', eventPage],
        ['WorkflowEvent', workflowEvent], ['WorkflowError', conflictError],
        ['NativeDecision', nativeDecisions.numberZero], ['NativeDecision', nativeDecisions.stringZero]]) {
        const result = validateWorkflowSchema(name, value);
        assert.equal(result.ok, true, `${name}: ${JSON.stringify(result.errors.slice(0, 3))}`);
    }
});

test('business rejection reasons belong only to rejected deliveries in snapshots and events', () => {
    const rejected = {...deliveries.boundary, businessAcceptance: 'REJECTED', acceptanceReceipt: null};
    function valid(value, expected) {
        const entity = {kind: 'DELIVERY', value};
        assert.equal(validateWorkflowSchema('SnapshotEntity', entity).ok, expected);
        assert.equal(validateWorkflowSchema('WorkflowEvent', {...workflowEvent, entity}).ok, expected);
    }
    valid(rejected, true);
    valid(deliveries.boundary, true);
    for (const businessRejectionReason of ['ARTIFACT_FILE_MISSING', 'MANIFEST_INCOMPLETE', 'ARTIFACT_BUDGET_EXCEEDED']) {
        valid({...rejected, businessRejectionReason}, true);
        valid({...deliveries.boundary, businessRejectionReason}, false);
        valid({...deliveries.claimed, businessRejectionReason}, false);
    }
    valid({...rejected, businessRejectionReason: 'UNKNOWN_INTERNAL_ERROR'}, false);
});

test('known entity branches reject partial/malformed values and keep unknown kinds raw-compatible', () => {
    assert.equal(isKnownWorkflowEntityKind('TASK'), true);
    assert.equal(isKnownWorkflowEntityKind('FUTURE_KIND'), false);
    assert.equal(validateWorkflowSchema('SnapshotEntity',
        {kind: 'TASK', value: {taskId: '00000000-0000-4000-8000-000000000011'}}).ok, false);
    assert.equal(validateWorkflowSchema('WorkflowEvent', {
        ...workflowEvent,
        entity: {kind: 'TASK', value: {taskId: '00000000-0000-4000-8000-000000000011'}},
    }).ok, false);
});

test('a managed repair successor identifies a queued rework and older receipts remain readable', () => {
    const successorWorkflowId = '00000000-0000-4000-8000-000000000021';
    const rework = {...receipt, commandType: 'REQUEST_REWORK'};
    const queued = {...rework, successorWorkflowId,
        messageId: '00000000-0000-4000-8000-000000000022', queueItemId: '00000000-0000-4000-8000-000000000023'};
    const valid = value => validateWorkflowSchema('WorkflowCommandReceipt', value).ok;
    assert.equal(valid(rework), true);
    assert.equal(valid(queued), true);
    for (const invalid of [{...queued, commandType: 'TAKE_OVER'}, {...queued, queueItemId: null},
        {...queued, messageId: null}, {...queued, successorWorkflowId: 'invalid'}]) {
        assert.equal(valid(invalid), false);
    }
});

test('receipt schema enforces date/UUID/bounds/status and native typed zero stays typed', () => {
    const bad = {
        ...receipt,
        persistedAt: 'not-a-date-time',
        messageId: 'not-a-uuid',
        queueItemId: 'also-not-a-uuid',
        receiptUrl: 'x'.repeat(4097),
    };
    assert.equal(validateWorkflowSchema('WorkflowCommandReceipt', bad).ok, false);
    assert.equal(validateWorkflowSchema('WorkflowCommandReceipt',
        {...receipt, persistedAt: '2026-02-30T12:00:00Z'}).ok, false,
    'calendar-invalid RFC3339 must be rejected');
    assert.equal(validateWorkflowSchema('WorkflowCommandReceipt',
        {...receipt, persistedAt: '2026-11-07t08:00:00z'}).ok, true,
    'lowercase RFC3339 offsets remain valid (Ajv format semantics)');
    assert.equal(validateWorkflowSchema('WorkflowCommandReceipt',
        {...receipt, messageId: '00000000-0000-0000-0000-000000000000'}).ok, true,
    'nil UUID is a valid UUID format');
    assert.equal(validateWorkflowSchema('WorkflowCommandReceipt',
        {...receipt, messageId: '00000000-0000-7000-8000-000000000000'}).ok, true,
    'UUIDv7 remains valid');
    assert.equal(validateWorkflowSchema('NativeDecision', nativeDecisions.numberZero).ok, true);
    assert.equal(validateWorkflowSchema('NativeDecision', nativeDecisions.stringZero).ok, true);
    assert.equal(typeof nativeDecisions.numberZero.nativeRef, 'number');
    assert.equal(typeof nativeDecisions.stringZero.nativeRef, 'string');
});

test('recursive CatalogEntry validation is not a ref-only shortcut and unknown roots are rejected', () => {
    const invalid = {id: 'provider', label: 'Provider', isDefault: false,
        thoughtLevels: [{id: 'model', label: 'Model', isDefault: false, thoughtLevels: [{}]}]};
    assert.equal(validateWorkflowSchema('CatalogEntry', invalid).ok, false);
    assert.equal(validateWorkflowSchema('NoSuchRoot', {}).ok, false);
});
