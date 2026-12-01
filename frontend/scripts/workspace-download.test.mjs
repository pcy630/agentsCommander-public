import test from 'node:test';
import assert from 'node:assert/strict';
import * as http from '../src/api/http-client.mjs';

test('download preserves binary, UTF-8 filename, shared CSRF, and abort signal', async () => {
    assert.equal(typeof http.download, 'function', 'the HTTP client must expose binary download');
    const old = globalThis.fetch; const controller = new AbortController();
    http.setCsrfToken('shared-token');
    globalThis.fetch = async (path, init) => {
        assert.equal(path, '/files/download'); assert.equal(init.method, 'POST');
        assert.equal(init.credentials, 'same-origin'); assert.equal(init.signal, controller.signal);
        assert.equal(init.headers['X-CSRF-Token'], 'shared-token');
        assert.equal(init.body, '{"paths":[" 空格.bin"]}');
        return new Response(new Uint8Array([0, 255, 13, 10]), {headers: {
            'Content-Type': 'application/octet-stream',
            'Content-Disposition': "attachment; filename=fallback.bin; filename*=UTF-8''%E6%96%87%E4%BB%B6.bin"}});
    };
    try {
        const result = await http.download('/files/download', {paths: [' 空格.bin']}, controller.signal);
        assert.equal(result.fileName, '文件.bin');
        assert.deepEqual(new Uint8Array(await result.blob.arrayBuffer()), new Uint8Array([0, 255, 13, 10]));
    } finally {globalThis.fetch = old; http.setCsrfToken('');}
});

for (const status of [401, 409, 413, 503, 200]) test(`download rejects JSON ${status} without saving a file`, async () => {
    assert.equal(typeof http.download, 'function', 'binary errors must reject');
    const old = globalThis.fetch; const oldWindow = globalThis.window; const events = [];
    globalThis.window = {dispatchEvent: event => events.push(event.type)};
    globalThis.fetch = async () => new Response('{"code":"FILES_CHANGED","message":"changed"}', {
        status, headers: {'Content-Type': 'application/json'}});
    try {
        await assert.rejects(() => http.download('/files/download', {paths: ['a']}),
            error => error instanceof http.HttpError && error.status === status
                && error.code === (status === 200 ? 'INVALID_RESPONSE' : 'FILES_CHANGED'));
        assert.deepEqual(events, status === 401 ? ['console-auth-expired'] : []);
    } finally {globalThis.fetch = old; if (oldWindow === undefined) delete globalThis.window; else globalThis.window = oldWindow;}
});
