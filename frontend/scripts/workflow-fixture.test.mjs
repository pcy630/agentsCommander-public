/**
 * FE-00 fixture behaviour: request vs business counts, validated 2xx success, corrupt 2xx/proxy failures,
 * receipt requirements, canonical decimal ordering and the unknown-reason fallback. These are transport/data
 * assertions; they do not need a browser and do not claim a backend exists.
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import {
    candidates,
    conflictError,
    corruptReceiptText,
    cursorExpiredError,
    pageEntityTooLargeError,
    proxyFailureBodies,
    receipt,
    reviews,
    snapshotPage2,
    unknownReasonError,
    workflow,
    workflowEvent,
} from '../e2e/workflow.fixture.ts';
import {
    activeCountOf,
    compareDecimal,
    createCountLedger,
    isCanonicalDecimal,
    readHttpAnswer,
    requireSuccessValue,
} from './workflow-fixture-support.mjs';
import {isKnownReason, workflowErrorText} from '../src/app/workflow/workflow-error.mjs';

const json = (status, value) => new Response(JSON.stringify(value), {
    status,
    headers: {'Content-Type': 'application/json'},
});

/** A deliberately small operation validator: the helper, not the test assert, must enforce it. */
const isReceipt = value => Boolean(value)
    && value.schemaVersion === 1
    && typeof value.hostId === 'string'
    && typeof value.projectId === 'string'
    && typeof value.workflowId === 'string'
    && typeof value.commandId === 'string'
    && typeof value.commandType === 'string'
    && typeof value.payloadDigest === 'string'
    && ['PERSISTED', 'REPLAYED'].includes(value.status)
    && typeof value.persistedAt === 'string'
    && typeof value.entityRevision === 'string'
    && typeof value.workflowSeq === 'string';

const receiptOptions = {
    requiresBody: true,
    validateSuccess: isReceipt,
    expectedReceipt: {
        hostId: receipt.hostId,
        projectId: receipt.projectId,
        workflowId: receipt.workflowId,
        commandId: receipt.commandId,
        commandType: receipt.commandType,
        payloadDigest: receipt.payloadDigest,
    },
};

const identity = (overrides = {}) => ({...receiptOptions.expectedReceipt, ...overrides});

test('a corrupt 2xx keeps the command pending and never becomes a business fact', async () => {
    const ledger = createCountLedger();
    const key = 'C1';
    ledger.noteRequest(key);
    const answer = await readHttpAnswer(new Response(corruptReceiptText, {status: 202}),
        {requiresBody: true, validateSuccess: isReceipt});
    assert.equal(answer.bodyReadable, false);
    assert.equal(answer.unknown, true);
    assert.equal(answer.committedUnknown, true);
    assert.throws(() => requireSuccessValue(answer), error => error.code === 'INVALID_RESPONSE');
    ledger.assertCounts(key, {requests: 1, business: 0});

    // The recovery read uses the same commandId; only its validated receipt adds the one business fact.
    ledger.noteRequest(key);
    const recovered = await readHttpAnswer(json(200, receipt), receiptOptions);
    assert.deepEqual(requireSuccessValue(recovered), receipt);
    ledger.noteBusiness(key);
    ledger.assertCounts(key, {requests: 2, business: 1});
});

test('502/504 proxy answers are unknown, not a definite rejection', async () => {
    for (const [kind, body] of Object.entries(proxyFailureBodies)) {
        const ledger = createCountLedger();
        const key = 'C1';
        ledger.noteRequest(key);
        const status = kind === 'html502' ? 502 : 504;
        const answer = await readHttpAnswer(new Response(body, {status}), receiptOptions);
        assert.equal(answer.ok, false);
        assert.equal(answer.rejection, 'unverified', `${kind} must not be a verified rejection`);
        assert.equal(answer.unknown, true);
        assert.equal(answer.committedUnknown, true);
        assert.throws(() => requireSuccessValue(answer), error => error.code === 'UNCONFIRMED');
        ledger.assertCounts(key, {requests: 1, business: 0});

        ledger.noteRequest(key);
        const recovered = await readHttpAnswer(json(200, receipt), receiptOptions);
        assert.equal(recovered.successValidated, true);
        ledger.noteBusiness(key);
        ledger.assertCounts(key, {requests: 2, business: 1});
    }
});

test('no 4xx/5xx status is a verified rejection without a frozen submit proof', async () => {
    for (const status of [400, 409, 422, 502]) {
        const answer = await readHttpAnswer(json(status, conflictError), receiptOptions);
        assert.equal(answer.rejection, 'unverified', `HTTP ${status} must stay unverified`);
        assert.equal(answer.unknown, true);
        assert.throws(() => requireSuccessValue(answer), error => error.code === 'UNCONFIRMED');
    }
});

test('2xx JSON is not success until an explicit validator and command identity pass', async () => {
    const unvalidated = await readHttpAnswer(json(202, receipt), {requiresBody: true});
    assert.equal(unvalidated.successProblem, 'unvalidated');
    assert.equal(unvalidated.unknown, true);
    assert.throws(() => requireSuccessValue(unvalidated), error => error.code === 'INVALID_RESPONSE');

    const emptyObject = await readHttpAnswer(json(202, {}), receiptOptions);
    assert.equal(emptyObject.successProblem, 'schema');
    assert.equal(emptyObject.unknown, true);
    assert.throws(() => requireSuccessValue(emptyObject), error => error.code === 'INVALID_RESPONSE');

    const missingStatus = await readHttpAnswer(json(202, {...receipt, status: undefined}), receiptOptions);
    assert.equal(missingStatus.successProblem, 'schema');
    assert.throws(() => requireSuccessValue(missingStatus), error => error.code === 'INVALID_RESPONSE');

    const wrongType = await readHttpAnswer(json(202, {...receipt, workflowSeq: 9007199254740993}),
        receiptOptions);
    assert.equal(wrongType.successProblem, 'schema');
    assert.throws(() => requireSuccessValue(wrongType), error => error.code === 'INVALID_RESPONSE');

    const wrongCommand = await readHttpAnswer(json(202, receipt),
        {...receiptOptions, expectedReceipt: identity({commandId: '00000000-0000-4000-8000-000000000099'})});
    assert.equal(wrongCommand.successProblem, 'identity-mismatch');
    assert.equal(wrongCommand.identityField, 'commandId');
    assert.throws(() => requireSuccessValue(wrongCommand), error => error.code === 'INVALID_RESPONSE');

    // A 2xx WorkflowError is not a command receipt, even though it is valid JSON and a valid error object.
    const errorAsSuccess = await readHttpAnswer(json(202, conflictError), receiptOptions);
    assert.equal(errorAsSuccess.successProblem, 'schema');
    assert.throws(() => requireSuccessValue(errorAsSuccess), error => error.code === 'INVALID_RESPONSE');

    const valid = await readHttpAnswer(json(202, receipt), receiptOptions);
    assert.equal(valid.successValidated, true);
    assert.equal(valid.successProblem, null);
    assert.equal(valid.unknown, false);
    assert.deepEqual(requireSuccessValue(valid), receipt);

    const generic = await readHttpAnswer(json(200, {ok: true}),
        {validateSuccess: value => value?.ok === true, successKind: 'generic'});
    assert.equal(generic.successValidated, true, 'a non-receipt API must opt into the generic path');
});

test('a receipt needs every original identity field and each mismatch is unknown', async () => {
    const missingIdentity = await readHttpAnswer(json(202, receipt),
        {requiresBody: true, validateSuccess: isReceipt});
    assert.equal(missingIdentity.successProblem, 'identity-unverified');
    assert.equal(missingIdentity.successValidated, false);
    assert.throws(() => requireSuccessValue(missingIdentity), error => error.code === 'INVALID_RESPONSE');

    for (const field of ['hostId', 'projectId', 'workflowId', 'commandId', 'commandType', 'payloadDigest']) {
        const expected = identity();
        delete expected[field];
        const missing = await readHttpAnswer(json(202, receipt),
            {...receiptOptions, expectedReceipt: expected});
        assert.equal(missing.successProblem, 'identity-unverified', `missing expected ${field}`);
        assert.equal(missing.identityField, field);
        assert.throws(() => requireSuccessValue(missing), error => error.code === 'INVALID_RESPONSE');

        const wrong = await readHttpAnswer(json(202, {...receipt, [field]: field === 'commandType'
            ? 'POST_MESSAGE' : field === 'payloadDigest' ? `sha256:${'f'.repeat(64)}`
                : '00000000-0000-4000-8000-999999999999'}),
        {...receiptOptions, expectedReceipt: identity()});
        assert.equal(wrong.successProblem, 'identity-mismatch', `mismatched ${field}`);
        assert.equal(wrong.identityField, field);
        assert.throws(() => requireSuccessValue(wrong), error => error.code === 'INVALID_RESPONSE');
    }

    for (const expected of [{}, null, {...identity(), hostId: 7},
        {...identity(), payloadDigest: 'not-a-digest'}]) {
        const answer = await readHttpAnswer(json(202, receipt),
            {...receiptOptions, expectedReceipt: expected});
        assert.equal(answer.successProblem, 'identity-unverified');
        assert.equal(answer.successValidated, false);
        assert.throws(() => requireSuccessValue(answer), error => error.code === 'INVALID_RESPONSE');
    }
});

test('generic 204/205 is usable without a body, but a receipt command cannot accept it', async () => {
    for (const status of [204, 205]) {
        const generic = await readHttpAnswer(new Response(null, {status}), {requiresBody: false});
        assert.equal(generic.kind, 'empty');
        assert.equal(generic.unknown, false);
        assert.equal(requireSuccessValue(generic), null);

        const receiptRequired = await readHttpAnswer(new Response(null, {status}), {requiresBody: true});
        assert.equal(receiptRequired.kind, 'empty');
        assert.equal(receiptRequired.bodyMissing, true);
        assert.equal(receiptRequired.unknown, true);
        assert.throws(() => requireSuccessValue(receiptRequired),
            error => error.code === 'INVALID_RESPONSE' && error.successProblem === null);
    }
});

test('a same-key replay is two requests but one business fact', () => {
    const ledger = createCountLedger();
    ledger.noteRequest('C1');
    ledger.noteBusiness('C1');
    ledger.noteRequest('C1'); // same commandId and same frozen body
    ledger.assertCounts('C1', {requests: 2, business: 1});
    assert.equal(receipt.commandId, '00000000-0000-4000-8000-000000000001');
    assert.equal(receipt.persistedAt, '2026-11-07T00:00:00Z');

    // A conflicting payload is still the same command identity; it must not add a second business fact.
    ledger.noteRequest('C1');
    ledger.assertCounts('C1', {requests: 3, business: 1});
});

test('watermarks above 2^53 compare exactly and malformed forms are refused', () => {
    assert.equal(compareDecimal(receipt.workflowSeq, workflowEvent.workflowSeq), -1);
    assert.equal(BigInt(receipt.workflowSeq) + 1n, BigInt(workflowEvent.workflowSeq));
    assert.equal(isCanonicalDecimal('9007199254740993'), true);
    assert.equal(isCanonicalDecimal('01'), false);
    assert.equal(isCanonicalDecimal(9007199254740993), false);
    assert.equal(Number(receipt.workflowSeq), 9007199254740992, 'the JSON-number form loses a bit');
});

test('activeCount is the authoritative workflow total and a page cannot overwrite it with zero', () => {
    assert.equal(activeCountOf(null), null, 'before loading, the local total is unknown, not 0');
    assert.equal(activeCountOf(workflow), 1);
    assert.equal(activeCountOf({...workflow, activeCount: 0}), 0,
        'a genuinely empty loaded workflow may be 0');
    assert.deepEqual(snapshotPage2.items, []);
    assert.equal(activeCountOf(workflow), 1,
        'a second page with no workflow entity must not rewrite the authoritative count to 0');
});

test('known error text does not claim rejection or retention without evidence', () => {
    const text = workflowErrorText(conflictError);
    assert.match(text, /对象版本已变化/);
    assert.match(text, /按原记录核对/);
    assert.doesNotMatch(text, /未提交|未受理|已保留原记录/);

    const retained = workflowErrorText(conflictError, {hasRetainedRecord: true});
    assert.match(retained, /已保留原记录/);
    assert.doesNotMatch(retained, /未提交|未受理/);
});

test('the same VERSION_CONFLICT body at 502 stays unknown and is not rendered as not submitted', async () => {
    const answer = await readHttpAnswer(json(502, conflictError), receiptOptions);
    assert.equal(answer.unknown, true);
    assert.equal(answer.rejection, 'unverified');
    const text = workflowErrorText(conflictError);
    assert.doesNotMatch(text, /未提交|未受理/);
});

test('prototype property names are never known reasons and every input returns a string', () => {
    for (const key of ['toString', 'constructor', '__proto__', 'hasOwnProperty', 'valueOf']) {
        assert.equal(isKnownReason(key), false, `${key} must not be inherited as a known reason`);
        const text = workflowErrorText({reasonCode: key});
        assert.equal(typeof text, 'string');
        assert.ok(text.includes(key));
        assert.doesNotMatch(text, /未被受理/);
    }
    for (const input of [null, undefined, {}, {reasonCode: ''}, {code: 'ONLY_CODE'}, 'text']) {
        assert.equal(typeof workflowErrorText(input), 'string');
    }
});

test('unknown reasonCode keeps the server reason and never says success or blind retry', () => {
    assert.equal(isKnownReason('VERSION_CONFLICT'), true);
    assert.equal(isKnownReason('PAGE_ENTITY_TOO_LARGE'), true);
    assert.equal(isKnownReason('SOME_NEW_REASON'), false);
    const unknown = workflowErrorText(unknownReasonError);
    assert.match(unknown, /VENDOR_NEW_REASON/);
    assert.doesNotMatch(unknown, /已提交|重试/);
    assert.match(workflowErrorText(pageEntityTooLargeError), /无法装入完整的一页/);
    assert.match(workflowErrorText(cursorExpiredError), /重新获取快照/);
});

test('current candidate review and historical QA stay distinct in the fixture', () => {
    assert.equal(candidates.current.candidateRevision, '5');
    assert.equal(candidates.previous.candidateRevision, '4');
    assert.equal(reviews.current.candidateRevision, candidates.current.candidateRevision);
    assert.equal(reviews.historical.candidateRevision, candidates.previous.candidateRevision);
    assert.equal(reviews.current.status, 'PENDING');
    assert.equal(reviews.historical.status, 'ACCEPTED');
    assert.equal(reviews.current.acceptanceDisposition, null);
    assert.equal(reviews.historical.acceptanceDisposition, 'PASSED');
});
