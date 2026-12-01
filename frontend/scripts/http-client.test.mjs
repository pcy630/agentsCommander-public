import test from 'node:test';
import assert from 'node:assert/strict';
import {request, requestMultipart} from '../src/api/http-client.mjs';

/** Replaces the one global the client uses, and restores whatever was there before. */
function stubFetch(response) {
    const original = globalThis.fetch;
    globalThis.fetch = async () => response;
    return () => { globalThis.fetch = original; };
}

test('truncatedSuccessBodyIsNotAnEmptyAnswer', async () => {
    const restore = stubFetch(new Response('{"runId":"run-1"',
        {status: 202, headers: {'Content-Type': 'application/json'}}));
    try {
        await assert.rejects(() => request('/api/x', {}),
            error => error.code === 'INVALID_RESPONSE',
            'a 2xx whose JSON body is incomplete is a failure, not {}');
    } finally {
        restore();
    }
});

test('nonJsonSuccessBodyIsRejected', async () => {
    const restore = stubFetch(new Response('proxy said ok', {status: 200}));
    try {
        await assert.rejects(() => request('/api/x', {}), error => error.code === 'INVALID_RESPONSE');
    } finally {
        restore();
    }
});

test('noContentIsExplicitlyEmptyInsteadOfAnObject', async () => {
    const restore = stubFetch(new Response(null, {status: 204}));
    try {
        assert.equal(await request('/api/x', {}), null,
            'the no-body contract is explicit null, never a made-up {}');
    } finally {
        restore();
    }
});

test('errorResponsesKeepTheirStatusCodeWhenTheBodyIsNotJson', async () => {
    const restore = stubFetch(new Response('<html>bad gateway</html>',
        {status: 502, headers: {'Content-Type': 'text/html'}}));
    try {
        await assert.rejects(() => request('/api/x', {}),
            error => error.status === 502 && error.details === null && typeof error.message === 'string');
    } finally {
        restore();
    }
});

test('readable workflow errors keep structured facts beside the legacy status/code', async () => {
    const body = {schemaVersion: 1, code: 'STATE_CONFLICT', reasonCode: 'VERSION_CONFLICT',
        message: 'changed', retryable: false, currentEntityRevision: '2', currentFacts: null,
        allowedActions: [], receiptUrl: null, requestId: 'req-1'};
    const restore = stubFetch(new Response(JSON.stringify(body), {status: 409,
        headers: {'Content-Type': 'application/json'}}));
    try {
        await assert.rejects(() => request('/api/x', {}), error => {
            assert.equal(error.status, 409);
            assert.equal(error.code, 'STATE_CONFLICT');
            assert.equal(error.details.reasonCode, 'VERSION_CONFLICT');
            assert.equal(error.details.currentEntityRevision, '2');
            return true;
        });
    } finally {
        restore();
    }
});

/** A response whose body stream fails before any text can be read. */
function failingBody(status) {
    const stream = new ReadableStream({
        start(controller) { controller.error(new Error('body stream failed')); },
    });
    return new Response(stream, {status});
}

/** The client reports an expired session through window; Node has no window unless a test provides one. */
function withWindow() {
    const events = [];
    const original = globalThis.window;
    globalThis.window = {dispatchEvent: event => events.push(event.type)};
    return {
        events,
        restore: () => {
            if (original === undefined) delete globalThis.window;
            else globalThis.window = original;
        },
    };
}

test('requestKeeps401AndNotifiesOnceWhenTheBodyStreamFails', async () => {
    const restore = stubFetch(failingBody(401));
    const window = withWindow();
    try {
        await assert.rejects(() => request('/api/x', {}), error => error.status === 401);
        assert.deepEqual(window.events, ['console-auth-expired'], 'the session notice is exactly once');
    } finally {
        restore();
        window.restore();
    }
});

test('requestKeeps502WhenTheBodyStreamFails', async () => {
    const restore = stubFetch(failingBody(502));
    try {
        await assert.rejects(() => request('/api/x', {}), error => error.status === 502);
    } finally {
        restore();
    }
});

test('multipartKeeps401AndNotifiesOnceWhenTheBodyStreamFails', async () => {
    const restore = stubFetch(failingBody(401));
    const window = withWindow();
    try {
        await assert.rejects(() => requestMultipart('/api/x', new FormData()),
            error => error.status === 401);
        assert.deepEqual(window.events, ['console-auth-expired'], 'the session notice is exactly once');
    } finally {
        restore();
        window.restore();
    }
});

test('multipartKeeps502WhenTheBodyStreamFails', async () => {
    const restore = stubFetch(failingBody(502));
    try {
        await assert.rejects(() => requestMultipart('/api/x', new FormData()),
            error => error.status === 502);
    } finally {
        restore();
    }
});
