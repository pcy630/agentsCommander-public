import test from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import { once } from 'node:events';
const module = await import('../local-cli/http.mjs').catch(() => ({}));
const id = '12345678-1234-4123-8123-123456789abc';
const other = '12345678-1234-4123-8123-123456789def';
const profile = { id, name: 'Fixture', agent: 'codebuddy', kind: 'official', region: 'international', modelIds: [], hasApiKey: true };
const input = { name: 'Fixture', agent: 'codebuddy', kind: 'official', region: 'international', modelIds: [], apiKey: 'synthetic-never-valid' };
async function fixture(t) {
  assert.equal(typeof module.createLocalCliHandler, 'function', 'Guarded HTTP implementation is missing');
  const calls = [];
  let state = { state: 'disconnected', epoch: 0, models: [] };
  let failModel = false;
  const manager = {
    status: () => ({ ...state, account: { token: 'raw-secret' }, errorCode: state.errorCode }),
    async connect(body) { calls.push(['connect', body]); state = { state: 'connected', epoch: state.epoch + 1, currentModel: 'one', authPresent: true, models: [{ id: 'one', name: 'One', secret: 'raw-secret' }, { id: 'two', name: 'Two' }] }; return state; },
    async refreshModels() { calls.push(['catalog']); return state; },
    async setModel(model) { calls.push(['model', model]); if (failModel) throw Object.assign(new Error('raw-secret'), { code: 'CLI_REJECTED' }); state = { ...state, currentModel: model }; return state; },
    async disconnect() { calls.push(['disconnect']); state = { state: 'disconnected', epoch: state.epoch + 1, models: [] }; return state; },
  };
  const store = { async list() { return [{ ...profile, apiKey: 'raw-secret' }, { ...profile, id: other, agent: 'dsh' }]; }, async save(body) { calls.push(['save', body]); return { ...profile, apiKey: body.apiKey }; }, async remove(value) { calls.push(['delete', value]); } };
  const handler = module.createLocalCliHandler({ manager, profileStore: store, allowedHosts: ['127.0.0.1:fixture'], allowedOrigins: ['http://127.0.0.1:fixture'], token: 'fixture-csrf' });
  const server = http.createServer((req, res) => void handler(req, res)); server.listen(0, '127.0.0.1'); await once(server, 'listening');
  t.after(() => new Promise(resolve => { server.close(resolve); server.closeAllConnections(); }));
  async function request(path, body, headers = {}) {
    return new Promise((resolve, reject) => {
      const raw = typeof body === 'string' ? body : body === undefined ? undefined : JSON.stringify(body);
      const req = http.request({ hostname: '127.0.0.1', port: server.address().port, path: '/api/local-cli/' + path, method: body === undefined ? 'GET' : 'POST', headers: { Host: '127.0.0.1:fixture', Origin: 'http://127.0.0.1:fixture', 'Content-Type': 'application/json', 'X-CSRF-Token': 'fixture-csrf', ...headers } }, res => { let text = ''; res.on('data', chunk => text += chunk); res.on('end', () => resolve({ status: res.statusCode, body: JSON.parse(text), raw: text, headers: res.headers })); });
      req.on('error', reject); req.end(raw);
    });
  }
  return { request, calls, manager, server, failModel: () => { failModel = true; } };
}
test('bootstrap allowlists status, profiles and capability fields without secrets', async t => {
  const f = await fixture(t); const r = await f.request('bootstrap'); assert.equal(r.status, 200); assert.equal(r.body.csrfToken, 'fixture-csrf'); assert.equal(r.body.capabilities.dsh.installed, false); assert.equal(r.raw.includes('raw-secret'), false); assert.equal(r.headers['cache-control'], 'no-store'); assert.equal(r.headers['access-control-allow-origin'], undefined); assert.deepEqual(f.calls, []);
});
test('Host, Origin, media type and CSRF rejection perform no mutation', async t => {
  const f = await fixture(t);
  for (const [headers, status] of [[{ Host: 'evil.test' }, 403], [{ Origin: 'https://evil.test' }, 403], [{ Origin: '' }, 403], [{ 'Content-Type': 'text/plain' }, 415], [{ 'X-CSRF-Token': '' }, 403], [{ 'X-CSRF-Token': 'wrong' }, 403]]) {
    assert.equal((await f.request('codebuddy/connect', {}, headers)).status, status);
  }
  assert.equal((await f.request('bootstrap', undefined, { Host: 'evil.test' })).status, 403); assert.deepEqual(f.calls, []);
});
test('bounded JSON object bodies reject malformed, oversized and forbidden inputs before mutation', async t => {
  const f = await fixture(t);
  for (const [path, body, status] of [['codebuddy/connect', '{', 400], ['codebuddy/connect', '[]', 400], ['codebuddy/connect', ' '.repeat(32769), 413], ['codebuddy/connect', { launcherPath: 'evil' }, 400], ['codebuddy/connect', { profileId: '../evil' }, 400], ['profiles', { ...input, modelIds: ['x'.repeat(129)] }, 400], ['profiles', { ...input, baseUrl: 'https://u:p@evil.test' }, 400], ['profiles', { ...input, apiKey: '' }, 400], ['profiles', { ...input, apiKey: undefined }, 400], ['profiles', { ...input, kind: 'custom', region: undefined, provider: 'local', protocol: 'openai-completions', baseUrl: 'http://localhost/chat/completions', modelIds: ['x'.repeat(116)] }, 400], ['codebuddy/model', { modelId: 'absent' }, 400]]) {
    assert.equal((await f.request(path, body)).status, status, path);
  }
  assert.deepEqual(f.calls, []);
});
test('connect, profile switch, catalog, acknowledged model, and disconnect use fixed endpoints', async t => {
  const f = await fixture(t); assert.equal((await f.request('codebuddy/connect', {})).body.status.state, 'connected');
  assert.equal((await f.request('codebuddy/connect', { profileId: id })).status, 200);
  assert.equal((await f.request('codebuddy/connect', { profileId: other })).status, 400);
  assert.equal((await f.request('codebuddy/catalog', {})).status, 200);
  assert.equal((await f.request('codebuddy/model', { modelId: 'two' })).body.status.currentModel, 'two');
  assert.equal((await f.request('codebuddy/disconnect', {})).body.status.state, 'disconnected');
  assert.deepEqual(f.calls, [['connect', {}], ['connect', { profileId: id }], ['catalog'], ['model', 'two'], ['disconnect']]);
});
test('failed model selection preserves confirmed model and suppresses secret-bearing errors', async t => {
  const f = await fixture(t); await f.request('codebuddy/connect', {}); f.failModel(); const r = await f.request('codebuddy/model', { modelId: 'two' }); assert.equal(r.status, 502); assert.equal(r.body.code, 'CLI_REJECTED'); assert.equal(r.body.status.currentModel, 'one'); assert.equal(r.raw.includes('raw-secret'), false);
});
test('profile create, retained-key edit and remove expose descriptors only', async t => {
  const f = await fixture(t); const saved = await f.request('profiles', input); assert.equal(saved.status, 200); assert.equal(saved.raw.includes(input.apiKey), false); const { apiKey, ...retained } = input;
  assert.equal((await f.request('profiles', { ...retained, id })).status, 200); assert.equal((await f.request(`profiles/${id}/delete`, {})).status, 200); assert.equal((await f.request('profiles/nope/delete', {})).status, 400); assert.equal(f.calls.length, 3);
});
test('unknown dependency errors never return their code, message or credentials', async t => {
  const f = await fixture(t); f.manager.connect = async () => { throw Object.assign(new Error('raw-secret'), { code: 'raw-secret' }); };
  const r = await f.request('codebuddy/connect', {}); assert.equal(r.status, 502); assert.equal(r.body.code, 'LOCAL_CLI_ERROR'); assert.equal(r.raw.includes('raw-secret'), false);
});
test('aborted partial write never reaches mutation methods', async t => {
  const f = await fixture(t);
  const received = once(f.server, 'request');
  const req = http.request({ host: '127.0.0.1', port: f.server.address().port, method: 'POST', path: '/api/local-cli/codebuddy/connect', headers: { Host: '127.0.0.1:fixture', Origin: 'http://127.0.0.1:fixture', 'Content-Type': 'application/json', 'X-CSRF-Token': 'fixture-csrf', 'Content-Length': 30 } });
  req.on('error', () => {}); req.write('{');
  const [incoming] = await received;
  const aborted = once(incoming, 'aborted'); req.destroy(); await aborted;
  await new Promise(resolve => setImmediate(resolve));
  assert.deepEqual(f.calls, []);
});
test('host-only state override rejects traversal and paths before initialization', async () => {
  assert.equal(typeof module.createHostLocalCli, 'function');
  for (const stateSubdir of ['../escape', '.', '', 'C:\\outside', '/outside', 'child/grandchild', 'x'.repeat(81)]) {
    await assert.rejects(module.createHostLocalCli({ stateSubdir }), /Invalid host-only/);
  }
});
test('JSON at the exact 32 KiB bound is accepted, one byte over rejects', async t => {
  const f = await fixture(t);
  assert.equal((await f.request('codebuddy/connect', '{}'.padEnd(32768))).status, 200);
  assert.equal((await f.request('codebuddy/connect', '{}'.padEnd(32769))).status, 413);
  assert.equal(f.calls.length, 1);
});
