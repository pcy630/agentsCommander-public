import test from 'node:test';
import assert from 'node:assert/strict';
import {
    CanonicalJsonError,
    WorkflowCommandUnknownError,
    WorkflowQueryError,
    WorkflowReadError,
    receiptMatches,
    canonicalWorkflowJson,
    readWorkflowCommandReceipt,
    readWorkflowEventsPage,
    readWorkflowSnapshotPage,
    submitWorkflowCommand,
    workflowCommandDigest,
} from '../src/api/workflow.ts';
import {createWorkflowProjection} from '../src/app/workflow/workflow-projection.mjs';
import {setCsrfToken} from '../src/api/http-client.mjs';
import {
    createCommand,
    receipt,
    snapshotPage1,
    eventPage,
    WORKFLOW_IDS,
    workflowEvent,
} from '../e2e/workflow.fixture.ts';

const scope = {hostId: WORKFLOW_IDS.hostId, projectId: WORKFLOW_IDS.projectId,
    workflowId: WORKFLOW_IDS.workflowId};
const otherWorkflowId = '00000000-0000-4000-8000-000000009999';

function json(status, value) {
    return new Response(JSON.stringify(value), {
        status,
        headers: {'Content-Type': 'application/json'},
    });
}

/** Records the real request and returns one response; no production function is replaced. */
function stubFetch(makeResponse) {
    const calls = [];
    const original = globalThis.fetch;
    globalThis.fetch = async (url, init) => {
        calls.push({url: String(url), init});
        return makeResponse(String(url), init);
    };
    return {calls, restore: () => { globalThis.fetch = original; }};
}

const commandDigest = await workflowCommandDigest(createCommand);

function matchingReceipt(digest = commandDigest) {
    return {...receipt, payloadDigest: digest};
}

test('canonical command digest matches the published example', async () => {
    assert.equal(commandDigest,
        'sha256:6fdc52a4fc3fd7122244e254d1e473c766ecbbf81b21f92fd79da5f7ab79d9c2');
});

test('RFC 8785 keys, Unicode, numbers, arrays and typed zero vectors', () => {
    assert.equal(canonicalWorkflowJson({'2': 2, '10': 10}), '{"10":10,"2":2}');
    assert.equal(canonicalWorkflowJson({value: -0}), '{"value":0}');
    assert.equal(canonicalWorkflowJson({value: '\ud83d\ude00'}), '{"value":"😀"}');
    assert.equal(canonicalWorkflowJson({value: 'e\u0301'}) === canonicalWorkflowJson({value: 'é'}), false,
        'Unicode must not be normalized');
    assert.equal(canonicalWorkflowJson({a: 0, b: -0, c: 1e-7, d: 1e21}),
        '{"a":0,"b":0,"c":1e-7,"d":1e+21}');
    assert.equal(canonicalWorkflowJson({a: 0, b: '0'}) === canonicalWorkflowJson({a: '0', b: 0}), false,
        'typed native 0 and string "0" are different JSON values');
    assert.equal(canonicalWorkflowJson([3, 1, 2]), '[3,1,2]');

    const rfcKeys = {'\u20ac': 'Euro Sign', '\r': 'Carriage Return', '\ufb33': 'Hebrew Letter Dalet With Dagesh',
        '1': 'One', '\ud83d\ude00': 'Emoji: Grinning Face', '\u0080': 'Control',
        '\u00f6': 'Latin Small Letter O With Diaeresis'};
    assert.equal(canonicalWorkflowJson(rfcKeys),
        '{"\\r":"Carriage Return","1":"One","\u0080":"Control","ö":"Latin Small Letter O With Diaeresis",'
        + '"€":"Euro Sign","😀":"Emoji: Grinning Face","\ufb33":"Hebrew Letter Dalet With Dagesh"}');
});

test('RFC 8785 invalid data is rejected, never JSON-roundtripped to null', async () => {
    for (const value of [{value: '\ud800'}, {'\udc00': 'value'}, {value: NaN},
        {value: Infinity}, {value: -Infinity}, {value: undefined}, [1, , 3], {value: 1n},
        {value: {toJSON: () => 'washed'}}]) {
        assert.throws(() => canonicalWorkflowJson(value), CanonicalJsonError);
    }
    await assert.rejects(() => workflowCommandDigest({...createCommand,
        payload: {...createCommand.payload, title: NaN}}), CanonicalJsonError);
});

test('invalid canonical input is rejected before any command fetch', async () => {
    const stub = stubFetch(() => json(202, matchingReceipt()));
    try {
        for (const invalid of [
            {...createCommand, payload: {...createCommand.payload, title: '\ud800'}},
            {...createCommand, payload: {...createCommand.payload, title: NaN}},
            {...createCommand, payload: {...createCommand.payload, title: undefined}},
        ]) {
            await assert.rejects(() => submitWorkflowCommand(scope, invalid), CanonicalJsonError);
        }
        assert.equal(stub.calls.length, 0, 'canonical rejection must happen before POST');
    } finally {
        stub.restore();
    }
});

test('submit posts the original body and returns only a matching receipt', async () => {
    const digest = await workflowCommandDigest(createCommand);
    const valid = matchingReceipt(digest);
    const stub = stubFetch(() => json(202, valid));
    setCsrfToken('csrf-workflow');
    try {
        const answer = await submitWorkflowCommand(scope, createCommand, {expectedDigest: digest});
        assert.deepEqual(answer, valid);
        assert.equal(stub.calls.length, 1);
        assert.equal(stub.calls[0].init.method, 'POST');
        assert.equal(stub.calls[0].url,
            `/api/projects/${scope.projectId}/workflows/${scope.workflowId}/commands`);
        assert.deepEqual(JSON.parse(stub.calls[0].init.body), createCommand);
        assert.equal(await workflowCommandDigest(JSON.parse(stub.calls[0].init.body)), digest,
            'the captured HTTP POST body must hash to the expected receipt digest');
        assert.equal(stub.calls[0].init.headers['X-CSRF-Token'], 'csrf-workflow');
    } finally {
        setCsrfToken('');
        stub.restore();
    }
});

test('all non-2xx submit answers are unknown, not a definite rejection', async () => {
    for (const [status, body] of [[409, {schemaVersion: 1, code: 'STATE_CONFLICT',
        reasonCode: 'VERSION_CONFLICT', message: 'changed', retryable: false,
        currentEntityRevision: '2', currentFacts: null, allowedActions: [], receiptUrl: null,
        requestId: 'r'}], [502, '<html>proxy</html>']]) {
        const stub = stubFetch(() => new Response(typeof body === 'string' ? body : JSON.stringify(body),
            {status, headers: {'Content-Type': 'application/json'}}));
        try {
            await assert.rejects(() => submitWorkflowCommand(scope, createCommand), error => {
                assert.ok(error instanceof WorkflowCommandUnknownError);
                assert.equal(error.unknown, true);
                assert.equal(error.status, status);
                if (status === 409) assert.equal(error.reasonCode, 'VERSION_CONFLICT');
                return true;
            });
        } finally {
            stub.restore();
        }
    }
});

test('a 2xx with missing, wrong-key or wrong-scope receipt is unknown', async () => {
    const digest = await workflowCommandDigest(createCommand);
    const valid = matchingReceipt(digest);
    const cases = [
        {},
        {...valid, hostId: '00000000-0000-4000-8000-000000000099'},
        {...valid, commandId: '00000000-0000-4000-8000-000000000099'},
        {...valid, workflowId: '00000000-0000-4000-8000-000000000098'},
        {...valid, payloadDigest: `sha256:${'0'.repeat(64)}`},
        {...valid, commandType: 'POST_MESSAGE'},
        {...valid, status: 'PENDING'},
    ];
    for (const body of cases) {
        const stub = stubFetch(() => json(202, body));
        try {
            await assert.rejects(() => submitWorkflowCommand(scope, createCommand,
                {expectedDigest: digest}), error => {
                assert.ok(error instanceof WorkflowCommandUnknownError);
                assert.equal(error.invalidResponse, true);
                return true;
            });
        } finally {
            stub.restore();
        }
    }
});

test('receipt read uses the original key and only accepts a matching receipt', async () => {
    const digest = await workflowCommandDigest(createCommand);
    const valid = matchingReceipt(digest);
    const stub = stubFetch(() => json(200, valid));
    try {
        const answer = await readWorkflowCommandReceipt(scope, createCommand.commandId,
            {commandType: 'CREATE_WORKFLOW', payloadDigest: digest});
        assert.deepEqual(answer, valid);
        assert.equal(stub.calls[0].init.method, 'GET');
        assert.equal(stub.calls[0].url,
            `/api/projects/${scope.projectId}/workflows/${scope.workflowId}/commands/${createCommand.commandId}`);
    } finally {
        stub.restore();
    }

    const notFound = stubFetch(() => json(404, {
        schemaVersion: 1, code: 'NOT_FOUND', reasonCode: 'NOT_FOUND', message: 'no visible receipt',
        currentEntityRevision: null, currentFacts: null, allowedActions: [], receiptUrl: null,
        retryable: false, requestId: 'req-404',
    }));
    try {
        await assert.rejects(() => readWorkflowCommandReceipt(scope, createCommand.commandId,
            {commandType: 'CREATE_WORKFLOW', payloadDigest: digest}), error => {
            assert.ok(error instanceof WorkflowReadError);
            assert.equal(error.status, 404);
            assert.equal(error.reasonCode, 'NOT_FOUND');
            assert.equal(error.unknown, true);
            return true;
        });
    } finally {
        notFound.restore();
    }

    const wrong = stubFetch(() => json(200, {...valid, payloadDigest: `sha256:${'1'.repeat(64)}`}));
    try {
        await assert.rejects(() => readWorkflowCommandReceipt(scope, createCommand.commandId,
            {commandType: 'CREATE_WORKFLOW', payloadDigest: digest}),
        error => error instanceof WorkflowReadError && error.invalidResponse === true);
    } finally {
        wrong.restore();
    }

    const otherHost = stubFetch(() => json(200, valid));
    try {
        await assert.rejects(() => readWorkflowCommandReceipt(
            {...scope, hostId: '00000000-0000-4000-8000-000000000099'}, createCommand.commandId,
            {commandType: 'CREATE_WORKFLOW', payloadDigest: digest}),
        error => error instanceof WorkflowReadError && error.invalidResponse === true);
    } finally {
        otherHost.restore();
    }
});

test('receipt matching enforces the complete frozen schema, not just identity', () => {
    const expected = {hostId: scope.hostId, projectId: scope.projectId, workflowId: scope.workflowId,
        commandId: receipt.commandId, commandType: receipt.commandType, payloadDigest: receipt.payloadDigest};
    assert.equal(receiptMatches(receipt, scope, expected), true);
    for (const invalid of [
        {...receipt, persistedAt: 'not-a-date-time'},
        {...receipt, messageId: 'not-a-uuid'},
        {...receipt, queueItemId: 'also-not-a-uuid'},
        {...receipt, receiptUrl: 'x'.repeat(4097)},
        {...receipt, status: 'PENDING'},
        {...receipt, entityRevision: '01'},
        {...receipt, schemaVersion: 2},
    ]) {
        assert.equal(receiptMatches(invalid, scope, expected), false,
            `invalid receipt must not match: ${JSON.stringify(invalid).slice(0, 120)}`);
    }
});

test('API rejects a schema-invalid receipt before exposing it as success', async () => {
    const digest = await workflowCommandDigest(createCommand);
    const valid = matchingReceipt(digest);
    const stub = stubFetch(() => json(200, {...valid, persistedAt: 'not-a-date-time'}));
    try {
        await assert.rejects(() => readWorkflowCommandReceipt(scope, createCommand.commandId,
            {commandType: 'CREATE_WORKFLOW', payloadDigest: digest}),
        error => error instanceof WorkflowReadError && error.invalidResponse === true);
    } finally {
        stub.restore();
    }
});

test('partial known TASK page/entity is rejected and cannot reach projection state', async () => {
    const partial = {kind: 'TASK', value: {taskId: WORKFLOW_IDS.taskId}};
    const invalidSnapshot = {...structuredClone(snapshotPage1), items: [partial],
        complete: true, nextCursor: null};
    const stub = stubFetch(() => json(200, invalidSnapshot));
    const state = createWorkflowProjection(scope);
    try {
        await assert.rejects(() => readWorkflowSnapshotPage(scope),
            error => error instanceof WorkflowReadError && error.invalidResponse === true);
        assert.equal(state.snapshotComplete, false);
        assert.deepEqual(Object.values(state.entities), []);
        assert.equal(state.eventCursor, '0');
    } finally {
        stub.restore();
    }

    const partialEvent = {...structuredClone(eventPage), events: [{
        ...structuredClone(workflowEvent), entity: partial,
    }]};
    const eventStub = stubFetch(() => json(200, partialEvent));
    try {
        await assert.rejects(() => readWorkflowEventsPage(scope, {afterSeq: '9007199254740993'}),
            error => error instanceof WorkflowReadError && error.invalidResponse === true);
    } finally {
        eventStub.restore();
    }
});

test('snapshot coverage enum/unique/minimum and event count are structural constraints', async () => {
    for (const invalid of [
        {...structuredClone(snapshotPage1), coverage: []},
        {...structuredClone(snapshotPage1), coverage: ['WORKFLOW', 'WORKFLOW']},
        {...structuredClone(snapshotPage1), coverage: ['NOT_A_KIND']},
    ]) {
        const stub = stubFetch(() => json(200, invalid));
        try {
            await assert.rejects(() => readWorkflowSnapshotPage(scope),
                error => error instanceof WorkflowReadError && error.invalidResponse === true);
        } finally {
            stub.restore();
        }
    }
});

test('page item limits are enforced independently of entity branches', async () => {
    const item = {kind: 'WORKFLOW', value: structuredClone(snapshotPage1.items[0].value)};
    const oversizedSnapshot = {...structuredClone(snapshotPage1), items: Array.from({length: 101}, () => item),
        complete: true, nextCursor: null};
    const snapshotStub = stubFetch(() => json(200, oversizedSnapshot));
    try {
        await assert.rejects(() => readWorkflowSnapshotPage(scope),
            error => error instanceof WorkflowReadError && error.invalidResponse === true);
    } finally {
        snapshotStub.restore();
    }
    const oversizedEvents = {...structuredClone(eventPage),
        events: Array.from({length: 101}, () => structuredClone(workflowEvent))};
    const eventStub = stubFetch(() => json(200, oversizedEvents));
    try {
        await assert.rejects(() => readWorkflowEventsPage(scope, {afterSeq: '9007199254740993'}),
            error => error instanceof WorkflowReadError && error.invalidResponse === true);
    } finally {
        eventStub.restore();
    }
});

test('workflow recovery trust requires a full error at the expected operation/status', async () => {
    const trustedBody = {
        schemaVersion: 1, code: 'GONE', reasonCode: 'CURSOR_EXPIRED', message: 'expired',
        currentEntityRevision: null, currentFacts: null, allowedActions: [], receiptUrl: null,
        retryable: false, requestId: 'req-expired',
    };
    for (const [status, body, trusted] of [[410, trustedBody, true], [500, trustedBody, true],
        [410, {reasonCode: 'CURSOR_EXPIRED'}, false], [410, {...trustedBody, schemaVersion: 2}, false]]) {
        const stub = stubFetch(() => json(status, body));
        try {
            await assert.rejects(() => readWorkflowEventsPage(scope, {afterSeq: '0'}), error => {
                assert.ok(error instanceof WorkflowReadError);
                assert.equal(error.trustedWorkflowError, trusted);
                assert.equal(error.operation, 'events');
                assert.equal(error.status, status);
                return true;
            });
        } finally {
            stub.restore();
        }
    }
});

test('page envelopes must match the requested host and workflow scope before returning', async () => {
    const snapshotStub = stubFetch(() => json(200, {...structuredClone(snapshotPage1),
        workflowId: otherWorkflowId}));
    try {
        await assert.rejects(() => readWorkflowSnapshotPage(scope),
            error => error instanceof WorkflowReadError && error.invalidResponse === true);
    } finally {
        snapshotStub.restore();
    }
    const eventStub = stubFetch(() => json(200, {...structuredClone(eventPage),
        workflowId: otherWorkflowId, events: []}));
    try {
        await assert.rejects(() => readWorkflowEventsPage(scope, {afterSeq: eventPage.afterSeq}),
            error => error instanceof WorkflowReadError && error.invalidResponse === true);
    } finally {
        eventStub.restore();
    }
});

test('snapshot page is validated and uses only its own cursor', async () => {
    const stub = stubFetch(() => json(200, snapshotPage1));
    try {
        const answer = await readWorkflowSnapshotPage(scope, {limit: 50});
        assert.equal(answer.snapshotId, snapshotPage1.snapshotId);
        assert.equal(stub.calls[0].url,
            `/api/projects/${scope.projectId}/workflows/${scope.workflowId}/snapshot?limit=50`);
    } finally {
        stub.restore();
    }

    const invalid = stubFetch(() => json(200, {...snapshotPage1, complete: true, nextCursor: 'still-more'}));
    try {
        await assert.rejects(() => readWorkflowSnapshotPage(scope),
            error => error instanceof WorkflowReadError && error.invalidResponse === true);
    } finally {
        invalid.restore();
    }
});

test('events query refuses both/neither and malformed afterSeq before fetch', async () => {
    const stub = stubFetch(() => json(200, eventPage));
    try {
        for (const query of [{}, {afterSeq: '1', cursor: 'opaque'},
            {afterSeq: 1}, {afterSeq: '01'}, {afterSeq: '9223372036854775808'}]) {
            await assert.rejects(() => readWorkflowEventsPage(scope, query),
                error => error instanceof WorkflowQueryError);
        }
        assert.equal(stub.calls.length, 0, 'local XOR/Seq gate must not issue a request');
    } finally {
        stub.restore();
    }
});

test('events pages use afterSeq first and cursor only for continuation', async () => {
    const stub = stubFetch(() => json(200, eventPage));
    try {
        await readWorkflowEventsPage(scope, {afterSeq: '9007199254740993'});
        await readWorkflowEventsPage(scope, {cursor: 'opaque-page-2'});
        assert.match(stub.calls[0].url, /afterSeq=9007199254740993/);
        assert.match(stub.calls[1].url, /cursor=opaque-page-2/);
        assert.doesNotMatch(stub.calls[1].url, /afterSeq=/);
    } finally {
        stub.restore();
    }
});

test('unknown event vocabulary stays in the page for the projection to reject, not silently applied', async () => {
    const future = {...eventPage, events: [{...workflowEvent, type: 'FUTURE_ENTITY_UPSERTED',
        schemaVersion: 2}]};
    const stub = stubFetch(() => json(200, future));
    try {
        const page = await readWorkflowEventsPage(scope, {afterSeq: '9007199254740993'});
        assert.equal(page.events[0].type, 'FUTURE_ENTITY_UPSERTED');
    } finally {
        stub.restore();
    }
});
