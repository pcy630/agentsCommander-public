/**
 * FE-00 contract checks: candidate.3 workflow shapes as runtime JSON Schema.
 *
 * <p>The fixtures are typed by the generated contract in `workflow.fixture.ts`; this file proves the same
 * fixtures also satisfy the candidate.3 schemas at runtime, and that malformed/unknown-version data and the
 * former known-invalid combinations are refused. No TypeScript cast is used to make a negative fixture pass.
 * candidate.3 fixes are asserted here as real rejections, not as "schema still accepts the bad shape".
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
import Ajv2020 from 'ajv/dist/2020.js';
import addFormats from 'ajv-formats';
import {
    allowedActions,
    budgets,
    candidates,
    capabilities,
    conflictError,
    createCommand,
    cursorExpiredError,
    deliveries,
    eventPage,
    eventsQueries,
    invalidFixtures,
    nativeDecisions,
    pageEntityTooLargeError,
    postMessageCommand,
    receipt,
    reviews,
    snapshotPage1,
    snapshotPage2,
    unknownReasonError,
    workflow,
    workflowEvent,
} from '../e2e/workflow.fixture.ts';
import {
    compareDecimal,
    createSchemaValidator,
    isCanonicalDecimal,
    readHttpAnswer,
    requireSuccessValue,
} from './workflow-fixture-support.mjs';

const root = new URL('../../', import.meta.url);
const openapi = JSON.parse(await readFile(new URL('contracts/openapi.yaml', root), 'utf8'));
const eventSchema = JSON.parse(await readFile(
    new URL('contracts/events/workflow-v1.schema.json', root), 'utf8'));
const validator = createSchemaValidator({Ajv2020, addFormats});

/** OpenAPI components use `#/components/schemas/...`; the standalone validator resolves a `$defs` copy. */
function rewriteRefs(value) {
    if (Array.isArray(value)) return value.map(rewriteRefs);
    if (value === null || typeof value !== 'object') return value;
    const next = {};
    for (const [key, child] of Object.entries(value)) {
        next[key] = key === '$ref' && typeof child === 'string'
            ? child.replaceAll('#/components/schemas/', '#/$defs/')
            : rewriteRefs(child);
    }
    return next;
}

const defs = rewriteRefs(openapi.components.schemas);
const component = name => ({
    $schema: 'https://json-schema.org/draft/2020-12/schema',
    $defs: defs,
    $ref: `#/$defs/${name}`,
});
const event = name => ({
    $schema: 'https://json-schema.org/draft/2020-12/schema',
    $defs: eventSchema.$defs,
    $ref: `#/$defs/${name}`,
});
const valid = (schema, value, label) => {
    const result = validator.validate(schema, value, label);
    assert.equal(result.ok, true, `${label}: ${JSON.stringify(result.issues.slice(0, 3))}`);
};
const invalid = (schema, value, label) => {
    const result = validator.validate(schema, value, label);
    assert.equal(result.ok, false, `${label} must be refused`);
};

test('positive fixtures satisfy the candidate.3 component schemas', () => {
    valid(component('Command'), createCommand, 'createCommand');
    valid(component('Command'), postMessageCommand, 'postMessageCommand');
    valid(component('WorkflowCommandReceipt'), receipt, 'receipt');
    valid(component('SnapshotPage'), snapshotPage1, 'snapshotPage1');
    valid(component('SnapshotPage'), snapshotPage2, 'snapshotPage2');
    valid(component('WorkflowEvent'), workflowEvent, 'workflowEvent (OpenAPI)');
    valid(eventSchema, workflowEvent, 'workflowEvent (standalone event schema)');
    valid(event('EventPage'), eventPage, 'eventPage');
    for (const [kind, candidate] of Object.entries(candidates)) {
        valid(component('Candidate'), candidate, `candidate:${kind}`);
    }
    for (const [kind, review] of Object.entries(reviews)) {
        valid(component('Review'), review, `review:${kind}`);
    }
    for (const [kind, budget] of Object.entries(budgets)) {
        valid(component('Budget'), budget, `budget:${kind}`);
    }
    for (const [kind, capability] of Object.entries(capabilities)) {
        valid(component('Capability'), capability, `capability:${kind}`);
    }
    for (const [kind, action] of Object.entries(allowedActions)) {
        valid(component('AllowedAction'), action, `allowedAction:${kind}`);
    }
    valid(component('Workflow'), workflow, 'workflow');
    valid(component('NativeDecision'), nativeDecisions.numberZero, 'nativeRef number 0');
    valid(component('NativeDecision'), nativeDecisions.stringZero, 'nativeRef string "0"');
    valid(component('WorkflowError'), conflictError, 'conflictError');
    valid(component('WorkflowError'), cursorExpiredError, 'cursorExpiredError');
    valid(component('WorkflowError'), unknownReasonError, 'unknownReasonError');
    valid(component('WorkflowError'), pageEntityTooLargeError, 'pageEntityTooLargeError');
});

test('all three legitimate Delivery modes pass their own schema, with matching source', () => {
    for (const [kind, delivery] of Object.entries(deliveries)) {
        valid(component('Delivery'), delivery, `delivery:${kind}`);
    }
    for (const kind of ['toolAck', 'boundary', 'restricted']) {
        const delivery = deliveries[kind];
        assert.equal(delivery.businessAcceptance, 'ACCEPTED', kind);
        assert.equal(delivery.dispatchPhase, 'EVIDENCE_RECORDED', kind);
        assert.ok(delivery.sendStartedAt, kind);
        assert.ok(delivery.acceptanceReceipt, kind);
        assert.equal(delivery.acceptanceMode, {
            toolAck: 'TOOL_ACK',
            boundary: 'BOUNDARY_MANIFEST',
            restricted: 'RESTRICTED_TWO_TURN',
        }[kind]);
        assert.equal(delivery.acceptanceReceipt.source, {
            toolAck: 'TOOL_ACK',
            boundary: 'BOUNDARY_MANIFEST',
            restricted: 'RESTRICTED_RECEIVE_TURN',
        }[kind]);
        assert.equal(delivery.requestedMode, 'NEXT_SAFE_BOUNDARY',
            'requestedMode is queue steering, not the acceptance mode');
    }
    for (const kind of ['claimed', 'sendStarted']) {
        assert.equal(deliveries[kind].businessAcceptance, 'PENDING', kind);
        assert.equal(deliveries[kind].acceptanceReceipt, null, kind);
    }
    assert.equal(deliveries.claimed.sendStartedAt, null);
    assert.ok(deliveries.sendStarted.sendStartedAt);
    assert.equal(deliveries.unknown.nativeEvidence, 'UNKNOWN');
    assert.equal(deliveries.unknown.businessAcceptance, 'PENDING');
    assert.equal(deliveries.unknown.acceptanceReceipt, null);
});

test('candidate.3 mode/source and dispatch-phase counterexamples are refused', () => {
    invalid(component('Delivery'), invalidFixtures.wrongDeliverySource,
        'BOUNDARY_MANIFEST with TOOL_ACK source');
    invalid(component('Delivery'), invalidFixtures.acceptedBeforeSend,
        'ACCEPTED while dispatch is still CLAIMED');
    invalid(component('Delivery'), invalidFixtures.sendMarkerWithoutTime,
        'SEND_STARTED without sendStartedAt');
    invalid(component('Delivery'), invalidFixtures.acceptedDeliveryWithoutReceipt,
        'ACCEPTED delivery without acceptanceReceipt');
});

test('review disposition, check vocabulary and closeout counterexamples are refused', () => {
    invalid(component('Review'), invalidFixtures.reviewFailedPass,
        'required FAIL accepted as PASSED');
    invalid(component('Review'), invalidFixtures.reviewUnwaivedException,
        'required FAIL accepted WITH_EXCEPTIONS without waiver');
    invalid(component('Review'), invalidFixtures.reviewUnclosed,
        'accepted review without execution closeout');
    invalid(component('Review'), invalidFixtures.reviewNotRunStatus,
        'NOT_RUN is not a Check status');
    assert.equal(reviews.historical.acceptanceDisposition, 'PASSED');
    assert.equal(reviews.current.acceptanceDisposition, null);
});

test('disabled actions need a reason and a capability cannot be available unverified', () => {
    invalid(component('AllowedAction'), invalidFixtures.disabledActionWithoutReason,
        'disabled AllowedAction with null reasonCode');
    invalid(component('Capability'), invalidFixtures.capabilityAvailableUnverified,
        'available capability with UNVERIFIED qualification');
    assert.equal(capabilities.unavailable.available, false);
    assert.ok(capabilities.unavailable.reasonCodes.length > 0);
});

test('Budget keeps unknown dimensions unknown instead of encoding them as zero', () => {
    assert.equal(budgets.unknown.usedWallSeconds, null);
    assert.equal(budgets.unknown.usedArtifactBytes, null);
    assert.equal(budgets.unknown.knownCost, null);
    assert.equal(budgets.reserved.reservedWallSeconds, 60);
    assert.equal(budgets.settled.usedCalls, 3);
    assert.equal(budgets.settled.reservedCalls, 0);
});

test('NativeDecision uses hostSessionId, not a provider/session alias', () => {
    assert.equal(nativeDecisions.numberZero.hostSessionId, nativeDecisions.stringZero.hostSessionId);
    assert.equal(nativeDecisions.numberZero.nativeRef, 0);
    assert.equal(nativeDecisions.stringZero.nativeRef, '0');
    assert.notEqual(nativeDecisions.numberZero.nativeRef, nativeDecisions.stringZero.nativeRef);
    invalid(component('NativeDecision'), invalidFixtures.oldNativeSessionField,
        'old sessionId field without hostSessionId');
});

test('events query requires exactly one of afterSeq/cursor; TypeScript needs an API wrapper', () => {
    valid(component('EventsQuery'), eventsQueries.first, 'events query afterSeq');
    valid(component('EventsQuery'), eventsQueries.next, 'events query cursor');
    invalid(component('EventsQuery'), invalidFixtures.eventsQueryBoth,
        'events query with both afterSeq and cursor');
    invalid(component('EventsQuery'), invalidFixtures.eventsQueryNeither,
        'events query with neither afterSeq nor cursor');

    // JSON Schema enforces XOR; TypeScript cannot. The OpenAPI operation must hand this schema to the future
    // API wrapper, and the wrapper must reject both/neither before building a request.
    const eventsOperation = openapi.paths['/api/projects/{projectId}/workflows/{workflowId}/events'].get;
    assert.deepEqual(eventsOperation['x-query-schema'],
        {$ref: '#/components/schemas/EventsQuery'});
    assert.match(eventsOperation.description, /Exactly one of afterSeq or cursor/);
});

test('page byte limits are a declared reference, not a fake HTTP success', () => {
    const eventsOperation = openapi.paths['/api/projects/{projectId}/workflows/{workflowId}/events'].get;
    const snapshotOperation = openapi.paths['/api/projects/{projectId}/workflows/{workflowId}/snapshot'].get;
    for (const operation of [eventsOperation, snapshotOperation]) {
        assert.match(operation.description, /262144 bytes/);
        assert.match(operation.description, /PAGE_ENTITY_TOO_LARGE/);
        assert.match(operation.description, /never silent truncation/);
    }
    valid(component('WorkflowError'), pageEntityTooLargeError, 'PAGE_ENTITY_TOO_LARGE error');
    assert.equal(pageEntityTooLargeError.code, 'STATE_CONFLICT');
});

test('2xx command success is gated by the real receipt schema and commandId', async () => {
    const validateReceipt = value => validator.validate(component('WorkflowCommandReceipt'), value,
        'HTTP WorkflowCommandReceipt').ok;
    const expectedReceipt = {
        hostId: receipt.hostId,
        projectId: receipt.projectId,
        workflowId: receipt.workflowId,
        commandId: receipt.commandId,
        commandType: receipt.commandType,
        payloadDigest: receipt.payloadDigest,
    };
    const options = {requiresBody: true, validateSuccess: validateReceipt, expectedReceipt};

    const good = await readHttpAnswer(new Response(JSON.stringify(receipt), {status: 202}), options);
    assert.equal(good.successValidated, true);
    assert.deepEqual(requireSuccessValue(good), receipt);

    const missingField = await readHttpAnswer(new Response(JSON.stringify({...receipt, status: undefined}),
        {status: 202}), options);
    assert.equal(missingField.successProblem, 'schema');
    assert.throws(() => requireSuccessValue(missingField), error => error.code === 'INVALID_RESPONSE');

    const wrongType = await readHttpAnswer(new Response(
        JSON.stringify({...receipt, workflowSeq: 9007199254740993}), {status: 202}), options);
    assert.equal(wrongType.successProblem, 'schema');
    assert.throws(() => requireSuccessValue(wrongType), error => error.code === 'INVALID_RESPONSE');

    const wrongCommand = await readHttpAnswer(new Response(JSON.stringify(receipt), {status: 202}),
        {...options, expectedReceipt: {...expectedReceipt,
            commandId: '00000000-0000-4000-8000-000000000099'}});
    assert.equal(wrongCommand.successProblem, 'identity-mismatch');
    assert.equal(wrongCommand.identityField, 'commandId');
    assert.throws(() => requireSuccessValue(wrongCommand), error => error.code === 'INVALID_RESPONSE');

    const errorObject = await readHttpAnswer(new Response(JSON.stringify(conflictError), {status: 202}),
        options);
    assert.equal(errorObject.successProblem, 'schema');
    assert.throws(() => requireSuccessValue(errorObject), error => error.code === 'INVALID_RESPONSE');

    const unvalidated = await readHttpAnswer(new Response(JSON.stringify(receipt), {status: 202}),
        {requiresBody: true});
    assert.equal(unvalidated.successProblem, 'unvalidated');
    assert.throws(() => requireSuccessValue(unvalidated), error => error.code === 'INVALID_RESPONSE');
});

test('receipt success requires all six frozen identity fields, not just commandId', async () => {
    const validateReceipt = value => validator.validate(component('WorkflowCommandReceipt'), value,
        'HTTP WorkflowCommandReceipt').ok;
    const expected = {
        hostId: receipt.hostId,
        projectId: receipt.projectId,
        workflowId: receipt.workflowId,
        commandId: receipt.commandId,
        commandType: receipt.commandType,
        payloadDigest: receipt.payloadDigest,
    };
    const options = {requiresBody: true, validateSuccess: validateReceipt, expectedReceipt: expected};
    assert.equal((await readHttpAnswer(new Response(JSON.stringify(receipt), {status: 202}),
        options)).successValidated, true);

    const missing = await readHttpAnswer(new Response(JSON.stringify(receipt), {status: 202}),
        {requiresBody: true, validateSuccess: validateReceipt});
    assert.equal(missing.successProblem, 'identity-unverified');
    assert.throws(() => requireSuccessValue(missing), error => error.code === 'INVALID_RESPONSE');

    for (const field of Object.keys(expected)) {
        const incomplete = {...expected};
        delete incomplete[field];
        const answer = await readHttpAnswer(new Response(JSON.stringify(receipt), {status: 202}),
            {...options, expectedReceipt: incomplete});
        assert.equal(answer.successProblem, 'identity-unverified', `missing ${field}`);
        assert.throws(() => requireSuccessValue(answer), error => error.code === 'INVALID_RESPONSE');
    }

    const wrongValue = field => field === 'commandType' ? 'POST_MESSAGE'
        : field === 'payloadDigest' ? `sha256:${'f'.repeat(64)}`
            : '00000000-0000-4000-8000-999999999999';
    for (const field of Object.keys(expected)) {
        const answer = await readHttpAnswer(new Response(JSON.stringify({...receipt,
            [field]: wrongValue(field)}), {status: 202}), options);
        assert.equal(answer.successProblem, 'identity-mismatch', `mismatch ${field}`);
        assert.equal(answer.identityField, field);
        assert.throws(() => requireSuccessValue(answer), error => error.code === 'INVALID_RESPONSE');
    }
});

test('console commands require CSRF while independent QA has its own authorization scheme', () => {
    const commandOperation = openapi.paths[
        '/api/projects/{projectId}/workflows/{workflowId}/commands'].post;
    const csrf = commandOperation.parameters.find(parameter => parameter.name === 'X-CSRF-Token');
    assert.ok(csrf, 'X-CSRF-Token must be declared');
    assert.equal(csrf.in, 'header');
    assert.equal(csrf.required, false);
    assert.match(csrf.description, /Required for console sessions/);
    assert.deepEqual(commandOperation.security, [{sessionCookie: []}, {workflowQa: []}]);
    assert.equal(openapi.components.securitySchemes.workflowQa.name, 'Authorization');
    assert.equal(openapi.components.securitySchemes.workflowQa.in, 'header');
});

test('missing fields, unknown versions/types and wrong numeric types are refused', () => {
    invalid(component('Command'), invalidFixtures.missingCommandId, 'missing commandId');
    invalid(component('Command'), invalidFixtures.numericExpectedRevision, 'numeric expectedEntityRevision');
    invalid(component('Command'), invalidFixtures.unknownCommandType, 'unknown command type');
    invalid(component('Command'), invalidFixtures.unknownCommandVersion, 'unknown command schemaVersion');
    invalid(component('WorkflowCommandReceipt'), invalidFixtures.missingReceiptStatus, 'missing receipt status');
    invalid(component('WorkflowCommandReceipt'), invalidFixtures.numericWorkflowSeq, 'numeric workflowSeq');
    invalid(eventSchema, invalidFixtures.unknownEventType, 'unknown event type');
    invalid(eventSchema, invalidFixtures.unknownEventVersion, 'unknown event schemaVersion');
    invalid(eventSchema, invalidFixtures.numericEventSeq, 'numeric event workflowSeq');
    invalid(component('SnapshotPage'), invalidFixtures.incompleteSnapshotWithCursor,
        'incomplete snapshot without nextCursor');
});

test('commands reject unknown fields instead of preserving them silently', () => {
    invalid(component('Command'), {...createCommand, extraField: true}, 'extra command field');
});

test('sequences above 2^53 stay exact canonical strings', () => {
    assert.equal(receipt.workflowSeq, '9007199254740993');
    assert.equal(workflowEvent.workflowSeq, '9007199254740994');
    assert.equal(isCanonicalDecimal(receipt.workflowSeq), true);
    assert.equal(compareDecimal(receipt.workflowSeq, workflowEvent.workflowSeq), -1);
    assert.equal(BigInt(receipt.workflowSeq), 9007199254740993n);
    assert.equal(Number(receipt.workflowSeq), 9007199254740992, 'Number would lose the last bit');
    invalid(component('WorkflowCommandReceipt'), invalidFixtures.numericWorkflowSeq, 'numeric seq');
    invalid(eventSchema, invalidFixtures.numericEventSeq, 'numeric event seq');
});

test('activeCount is a required authoritative count, not a page-derived placeholder', () => {
    assert.equal(typeof workflow.activeCount, 'number');
    assert.equal(workflow.activeCount, 1);
    assert.deepEqual(snapshotPage2.items, []);
    assert.equal(workflow.activeCount, 1,
        'a second page with no workflow entity must not rewrite the authoritative count to 0');
});

test('a historical review does not cover the current candidate', () => {
    assert.equal(reviews.historical.status, 'ACCEPTED');
    assert.equal(reviews.current.status, 'PENDING');
    assert.notEqual(reviews.historical.candidateRevision, candidates.current.candidateRevision);
    assert.equal(reviews.historical.reviewTargetTaskId, reviews.current.reviewTargetTaskId);
    assert.equal(reviews.current.reviewTargetTaskId, candidates.current.taskId);
});
