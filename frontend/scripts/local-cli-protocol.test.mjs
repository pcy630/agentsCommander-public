import test from 'node:test';
import assert from 'node:assert/strict';
import { EventEmitter } from 'node:events';
import { PassThrough, Writable } from 'node:stream';
import { spawn } from 'node:child_process';

// Child processes are the external boundary: use real stream parsing and manager state.
import { createCodeBuddyManager } from '../local-cli/codebuddy.mjs';
import { createMetadataProtocol } from '../local-cli/protocol.mjs';
const tick = () => new Promise(resolve => setImmediate(resolve));
const modelRows = [{ id: 'a', name: 'Alpha', vendor: 'j', supportsImages: true, apiKey: 'fixture-secret', account: 'private' }, { id: 'b', name: 'Beta' }];
function fakeChild(handler) {
  const child = new EventEmitter();
  child.stdout = new PassThrough(); child.stderr = new PassThrough(); child.requests = []; child.killed = false;
  child.stdin = new Writable({ write(chunk, encoding, done) {
    const request = JSON.parse(chunk.toString()); child.requests.push(request);
    queueMicrotask(() => handler?.(request, child)); done();
  } });
  child.reply = (request, body, subtype = 'success') => child.stdout.write(JSON.stringify({ type: 'control_response', response: { request_id: request.request_id, subtype, response: body } }) + '\n');
  child.kill = () => { child.killed = true; queueMicrotask(() => child.emit('close', 0)); return true; };
  return child;
}
function normal(request, child) {
  const kind = request.request.subtype;
  if (kind === 'initialize') child.reply(request, { account: { token: 'fixture-secret' }, currentModelId: 'a', models: modelRows });
  if (kind === 'get_available_models') child.reply(request, { availableModels: [{ modelId: 'a', name: 'Alpha' }, { modelId: 'b', name: 'Beta' }], rawModels: modelRows });
  if (kind === 'set_model') child.reply(request, { session_id: request.request.session_id, model: request.request.model });
}
function setup(handler = normal, options = {}) {
  const children = [], launches = [];
  const manager = createCodeBuddyManager({ launcherPath: '/fake/codebuddy', nodePath: process.execPath, ...options, spawnProcess(exe, args, config) {
    const child = fakeChild(handler); children.push(child); launches.push({ exe, args, config }); return child;
  } });
  return { manager, children, launches };
}

test('execution configuration retains the connected profile until reconnect and never enters metadata', async t => {
  let saved = {cwd:process.cwd(),env:{AGENTS_MASTER_MODEL_KEY:'synthetic-original'},settings:{},model:'a'};
  const {manager}=setup(normal,{runtimeProfile:async()=>structuredClone(saved)});t.after(()=>manager.disconnect());
  await manager.connect({profileId:'fixture'});
  assert.equal(typeof manager.executionConfig,'function','Host-only connected runtime snapshot is missing');
  saved={...saved,env:{AGENTS_MASTER_MODEL_KEY:'synthetic-edited'}};
  assert.equal(manager.executionConfig().runtime.env.AGENTS_MASTER_MODEL_KEY,'synthetic-original');
  assert.doesNotMatch(JSON.stringify(manager.status()),/synthetic-original|synthetic-edited/);
  await manager.connect({profileId:'fixture'});assert.equal(manager.executionConfig().runtime.env.AGENTS_MASTER_MODEL_KEY,'synthetic-edited');
  await manager.disconnect();assert.throws(()=>manager.executionConfig(),/NOT_CONNECTED/);
});

test('connect obtains only sanitized metadata and launches with bounded safe flags', async t => {
  assert.equal(typeof createCodeBuddyManager, 'function', 'metadata manager must exist');
  const { manager, children, launches } = setup(); t.after(() => manager.disconnect());
  const status = await manager.connect();
  assert.equal(status.state, 'connected'); assert.equal(status.authPresent, true); assert.equal(status.currentModel, 'a');
  assert.deepEqual(status.models, [{ id: 'a', name: 'Alpha', provider: 'j', supportsImages: true }, { id: 'b', name: 'Beta' }]);
  assert.doesNotMatch(JSON.stringify(status), /fixture-secret|account|apiKey/);
  assert.deepEqual(children[0].requests.map(r => r.request.subtype), ['initialize', 'get_available_models']);
  assert.deepEqual(children[0].requests[0].request, { subtype: 'initialize', hooks: {}, hasPrompt: false });
  const { args, config } = launches[0];
  assert.ok(args.includes('--no-session-persistence')); assert.equal(args[args.indexOf('--tools') + 1], '');
  assert.equal(args[args.indexOf('--setting-sources') + 1], 'none');
  assert.equal(args[args.indexOf('--mcp-config') + 1], '{"mcpServers":{}}');
  assert.equal(JSON.parse(args[args.indexOf('--settings') + 1]).disableAllHooks, true);
  assert.equal(config.shell, false); assert.equal(config.windowsHide, true); assert.equal(config.env.NODE_OPTIONS, undefined);
  status.models[0].id = 'mutated'; assert.equal(manager.status().models[0].id, 'a');
});

test('setModel accepts a matching acknowledgement and rejects unknown IDs before sending', async t => {
  const { manager, children } = setup(); t.after(() => manager.disconnect()); await manager.connect();
  await assert.rejects(manager.setModel('unknown'), { code: 'UNKNOWN_MODEL' }); assert.equal(children[0].requests.length, 2);
  const switched = await manager.setModel('b'); assert.equal(switched.currentModel, 'b');
  assert.equal(children[0].requests[2].request.session_id, 'metadata-controlled-session');
  assert.equal((await manager.refreshModels()).models.length, 2);
});

test('wrong model acknowledgement fails without changing the confirmed model', async t => {
  const { manager } = setup((request, child) => request.request.subtype === 'set_model' ? child.reply(request, { model: 'a', session_id: request.request.session_id }) : normal(request, child));
  t.after(() => manager.disconnect()); await manager.connect();
  await assert.rejects(manager.setModel('b'), { code: 'INVALID_ACK' }); assert.equal(manager.status().currentModel, 'a');
});

test('native errors expose only stable codes and preserve the confirmed model', async t => {
  const { manager, children } = setup((request, child) => request.request.subtype === 'set_model' ? child.reply(request, { error: 'fixture-secret', token: 'fixture-secret' }, 'error') : normal(request, child));
  t.after(() => manager.disconnect()); await manager.connect();
  await assert.rejects(manager.setModel('b'), error => error.code === 'CLI_REJECTED' && !JSON.stringify(error).includes('fixture-secret') && !error.message.includes('fixture-secret'));
  assert.equal(manager.status().currentModel, 'a'); assert.ok(children[0].killed); assert.doesNotMatch(JSON.stringify(manager.status()), /fixture-secret/);
});

test('disconnect cancels pending controls and old epoch replies cannot alter a new connection', async t => {
  const { manager, children } = setup((request, child) => request.request.subtype !== 'set_model' && normal(request, child));
  t.after(() => manager.disconnect()); await manager.connect();
  const oldEpoch = manager.status().epoch; const set = manager.setModel('b'); const rejected = assert.rejects(set, { code: 'DISCONNECTED' }); await tick();
  const oldRequest = children[0].requests.at(-1); await manager.disconnect(); await rejected;
  assert.ok(children[0].killed); assert.equal(manager.status().state, 'disconnected'); await manager.connect();
  children[0].reply(oldRequest, { model: 'b', session_id: oldRequest.request.session_id }); await tick();
  assert.equal(manager.status().currentModel, 'a'); assert.ok(manager.status().epoch > oldEpoch);
});

test('child exit changes status and cancels outstanding requests', async t => {
  const { manager, children } = setup((request, child) => request.request.subtype !== 'set_model' && normal(request, child));
  t.after(() => manager.disconnect()); await manager.connect(); const pending = manager.setModel('b');
  const rejected = assert.rejects(pending, { code: 'CLI_EXITED' }); await tick(); children[0].emit('close', 1); await rejected;
  assert.equal(manager.status().state, 'error'); assert.equal(manager.status().errorCode, 'CLI_EXITED');
});

test('profile resolution is host-only and removes competing inherited authentication', async t => {
  const keys = ['CODEBUDDY_AUTH_TOKEN', 'CODEBUDDY_API_KEY', 'CODEBUDDY_BASE_URL', 'CODEBUDDY_INTERNET_ENVIRONMENT', 'CODEBUDDY_INTERNET_ENVIROMENT', 'CODEBUDDY_COPILOT_INTERNET_ENVIRONMENT', 'CODEBUDDY_CUSTOM_HEADERS', 'CODEBUDDY_API_KEY_DISABLED', 'CODEBUDDY_API_KEY_HELPER_DISABLED', 'CODEBUDDY_CONFIG_DIR', 'CODEBUDDY_PROJECT_CONFIG_DIR', 'WORKBUDDY_CONFIG_DIR', 'CODEBUDDY_ENV_FILE', 'AGENTS_MASTER_MODEL_KEY'];
  const before = Object.fromEntries(keys.map(key => [key, process.env[key]]));
  for (const key of keys) process.env[key] = 'inherited-fixture';
  t.after(() => { for (const key of keys) before[key] === undefined ? delete process.env[key] : process.env[key] = before[key]; });
  const resolved = [];
  const { manager, launches } = setup(normal, { runtimeProfile: async id => { resolved.push(id); return { cwd: process.cwd(), env: { CODEBUDDY_CONFIG_DIR: '/isolated/config', CODEBUDDY_API_KEY: 'profile-fixture' }, settings: {}, model: 'a' }; } });
  t.after(() => manager.disconnect()); await manager.connect({ profileId: 'local-profile' });
  assert.deepEqual(resolved, ['local-profile']); const { config, args } = launches[0];
  assert.equal(config.env.CODEBUDDY_API_KEY, 'profile-fixture'); assert.equal(config.env.CODEBUDDY_AUTH_TOKEN, undefined);
  assert.equal(config.env.CODEBUDDY_BASE_URL, undefined); assert.equal(config.env.CODEBUDDY_INTERNET_ENVIRONMENT, undefined);
  assert.equal(config.env.AGENTS_MASTER_MODEL_KEY, undefined); assert.equal(args[args.indexOf('--model') + 1], 'a');
  for (const key of keys.filter(key => !['CODEBUDDY_API_KEY', 'CODEBUDDY_CONFIG_DIR'].includes(key))) assert.equal(config.env[key], undefined, key);
  assert.doesNotMatch(JSON.stringify(manager.status()), /profile-fixture|isolated/);
});

test('disconnect during profile resolution prevents a stale child spawn', async () => {
  let finish; const profile = new Promise(resolve => { finish = resolve; });
  const { manager, children } = setup(normal, { runtimeProfile: () => profile });
  const connecting = manager.connect({ profileId: 'pending' }); const rejected = assert.rejects(connecting, { code: 'DISCONNECTED' });
  await tick(); await manager.disconnect(); finish({ cwd: process.cwd(), env: {}, settings: {} }); await rejected; await tick();
  assert.equal(children.length, 0); assert.equal(manager.status().state, 'disconnected');
});

test('protocol correlates nested IDs, ignores late responses and never sends prompt APIs', async () => {
  assert.equal(typeof createMetadataProtocol, 'function', 'bounded protocol must exist');
  const child = fakeChild(); const protocol = createMetadataProtocol({ child, epoch: 7 });
  const pending = protocol.request({ subtype: 'get_available_models' }); const request = child.requests[0];
  child.reply({ request_id: 'wrong' }, { value: 'wrong' }); let completed = false; pending.then(() => { completed = true; }); await tick(); assert.equal(completed, false);
  child.reply(request, { value: 'right' }); assert.deepEqual(await pending, { value: 'right' });
  child.reply(request, { value: 'late' });
  await assert.rejects(protocol.request({ subtype: 'user', prompt: 'never' }), { code: 'UNSUPPORTED_CONTROL' }); assert.equal(child.requests.length, 1); protocol.close();
});

test('control timeout is bounded and late replies do not revive it', async () => {
  const child = fakeChild(); const fatal = [];
  const protocol = createMetadataProtocol({ child, epoch: 1, requestTimeoutMs: 10, onFatal: code => fatal.push(code) });
  const pending = protocol.request({ subtype: 'get_available_models' }); const request = child.requests[0];
  await assert.rejects(pending, { code: 'CONTROL_TIMEOUT' }); child.reply(request, {}); assert.deepEqual(fatal, ['CONTROL_TIMEOUT']); protocol.close();
});

for (const [label, frame, code] of [['invalid JSON', '{bad}\n', 'INVALID_FRAME'], ['oversized complete frame', ' '.repeat(2 * 1024 * 1024 + 1) + '\n', 'FRAME_TOO_LARGE'], ['oversized unfinished frame', ' '.repeat(2 * 1024 * 1024 + 1), 'FRAME_TOO_LARGE']]) {
  test(`protocol rejects ${label} without leaking raw output`, async () => {
    const child = fakeChild(); const protocol = createMetadataProtocol({ child, epoch: 1 });
    const pending = protocol.request({ subtype: 'get_available_models' }); const rejected = assert.rejects(pending, { code }); child.stdout.write(frame); await rejected; protocol.close();
  });
}

test('fatal protocol errors reap the manager child', async () => {
  const { manager, children } = setup((request, child) => child.stdout.write('{fixture-secret}\n'));
  await assert.rejects(manager.connect(), { code: 'INVALID_FRAME' }); assert.equal(manager.status().errorCode, 'INVALID_FRAME'); assert.ok(children[0].killed); await manager.disconnect();
});

test('45 second connect deadline bounds a resolver that never completes', async t => {
  t.mock.timers.enable({ apis: ['setTimeout'] });
  const { manager, children } = setup(normal, { runtimeProfile: () => new Promise(() => {}) });
  const connecting = manager.connect({ profileId: 'pending' }); const rejected = assert.rejects(connecting, { code: 'CONNECT_TIMEOUT' });
  await tick(); t.mock.timers.tick(45_000); await rejected;
  assert.equal(manager.status().errorCode, 'CONNECT_TIMEOUT'); assert.equal(children.length, 0); await manager.disconnect();
});

test('control deadline reaps the manager child without changing the confirmed model', async t => {
  const { manager, children } = setup((request, child) => request.request.subtype !== 'set_model' && normal(request, child));
  await manager.connect(); t.mock.timers.enable({ apis: ['setTimeout'] });
  const pending = manager.setModel('b'); const rejected = assert.rejects(pending, { code: 'CONTROL_TIMEOUT' });
  await tick(); t.mock.timers.tick(15_000); await rejected;
  assert.equal(manager.status().currentModel, 'a'); assert.ok(children[0].killed); await manager.disconnect();
});

test('bounded stderr is discarded and an excessive stream closes the owned child', async () => {
  const { manager, children } = setup(); await manager.connect();
  children[0].stderr.write('fixture-secret'); assert.doesNotMatch(JSON.stringify(manager.status()), /fixture-secret/);
  children[0].stderr.write(Buffer.alloc(2 * 1024 * 1024)); await tick();
  assert.equal(manager.status().errorCode, 'STDERR_LIMIT'); assert.ok(children[0].killed); await manager.disconnect();
});

test('spawn failures contain no filesystem or provider secret details', async () => {
  const manager = createCodeBuddyManager({ launcherPath: '/fake/codebuddy', spawnProcess() { throw new Error('fixture-secret'); } });
  await assert.rejects(manager.connect(), { code: 'CLI_SPAWN_FAILED', message: 'CLI_SPAWN_FAILED' });
  assert.doesNotMatch(JSON.stringify(manager.status()), /fixture-secret/); await manager.disconnect();
});

test('cleanup failures expose a stable code and keep the owned child available for retry', async () => {
  const { manager, children } = setup(); await manager.connect();
  const kill = children[0].kill; children[0].kill = () => { throw new Error('fixture-secret'); };
  await assert.rejects(manager.disconnect(), { code: 'CLEANUP_FAILED', message: 'CLEANUP_FAILED' });
  assert.equal(manager.status().state, 'error'); assert.equal(manager.status().errorCode, 'CLEANUP_FAILED');
  children[0].kill = kill; await manager.disconnect(); assert.ok(children[0].killed); assert.equal(manager.status().state, 'disconnected');
});

test('reconnect cannot forget an older child when its cleanup fails', async () => {
  const { manager, children } = setup(); await manager.connect();
  const kill = children[0].kill; children[0].kill = () => { throw new Error('fixture-secret'); };
  await assert.rejects(manager.connect(), { code: 'CLEANUP_FAILED', message: 'CLEANUP_FAILED' });
  assert.equal(children.length, 1); assert.equal(manager.status().state, 'error');
  children[0].kill = kill; await manager.disconnect(); assert.ok(children[0].killed);
});

test('overlapping disconnect and connect retain a child whose first cleanup fails', async t => {
  const { manager, children } = setup(); t.after(() => manager.disconnect()); await manager.connect();
  const oldChild = children[0], kill = oldChild.kill;
  t.after(() => { if (!oldChild.killed) kill(); });
  let failFirst = true;
  oldChild.kill = () => { if (failFirst) { failFirst = false; throw new Error('fixture-secret'); } return kill(); };
  const disconnecting = manager.disconnect(); const reconnecting = manager.connect();
  const [disconnected, reconnected] = await Promise.allSettled([disconnecting, reconnecting]);
  assert.equal(disconnected.status, 'rejected'); assert.equal(disconnected.reason.code, 'CLEANUP_FAILED');
  if (reconnected.status === 'fulfilled') assert.ok(oldChild.killed, 'a new connection must first reap the earlier owned child');
  else assert.equal(reconnected.reason.code, 'CLEANUP_FAILED');
  await manager.disconnect(); assert.ok(oldChild.killed, 'later disconnect must retain the earlier cleanup obligation');
  assert.ok(children.every(child => child.killed)); assert.equal(manager.status().state, 'disconnected');
});

test('overlapping reconnect waits until earlier disconnect has actually reaped its child', async t => {
  let resolverCalls = 0;
  const { manager, children } = setup(normal, { runtimeProfile: async () => { resolverCalls += 1; return { cwd: process.cwd(), env: {}, settings: {} }; } }); await manager.connect();
  const oldChild = children[0], kill = oldChild.kill;
  oldChild.kill = () => true;
  t.after(async () => { oldChild.kill = kill; if (!oldChild.killed) kill(); await manager.disconnect(); });
  const disconnecting = manager.disconnect(); const reconnecting = manager.connect({ profileId: 'selected' });
  const settled = Promise.allSettled([disconnecting, reconnecting]); t.after(() => settled);
  await tick(); assert.equal(resolverCalls, 0, 'pending cleanup must block later profile resolution');
  assert.equal(children.length, 1, 'pending cleanup must block new child creation');
  oldChild.kill = kill; kill(); await disconnecting; assert.equal((await reconnecting).state, 'connected');
  assert.equal(children.length, 2); await manager.disconnect(); assert.ok(children.every(child => child.killed));
});

test('two simultaneous model selections confirm in send order', async t => {
  const held = [];
  const { manager, children } = setup((request, child) => request.request.subtype === 'set_model' ? held.push(request) : normal(request, child));
  t.after(() => manager.disconnect()); await manager.connect();
  const first = manager.setModel('b'); const second = manager.setModel('a'); await tick(); assert.equal(held.length, 1);
  children[0].reply(held[0], { model: 'b', session_id: held[0].request.session_id }); assert.equal((await first).currentModel, 'b');
  await tick(); assert.equal(held.length, 2); children[0].reply(held[1], { model: 'a', session_id: held[1].request.session_id }); assert.equal((await second).currentModel, 'a');
});

test('catalog allowlist ignores secrets, malformed capabilities and unavailable raw models', async t => {
  const { manager } = setup((request, child) => request.request.subtype === 'get_available_models' ? child.reply(request, {
    availableModels: [{ modelId: 'a', name: 'Alpha' }, { modelId: 'a', name: 'Duplicate' }, { modelId: 'x'.repeat(129) }],
    rawModels: [{ id: 'a', apiKey: 'fixture-secret', url: 'fixture-secret', providerError: 'fixture-secret', supportsImages: 'yes', maxInputTokens: -1, maxOutputTokens: 42 }, { id: 'private', name: 'Unavailable' }],
  }) : normal(request, child));
  t.after(() => manager.disconnect()); const connected = await manager.connect();
  assert.deepEqual(connected.models, [{ id: 'a', name: 'Alpha', maxOutputTokens: 42 }]);
});

test('owned Windows process trees are terminated, including child descendants', { skip: process.platform !== 'win32' }, async t => {
  let child, descendantPid;
  const fixture = `const {spawn}=require('node:child_process'); const readline=require('node:readline');
    const descendant=spawn(process.execPath,['-e','setInterval(()=>{},1000)'],{stdio:'ignore',windowsHide:true});
    process.send(descendant.pid);
    readline.createInterface({input:process.stdin}).on('line',line=>{
      const r=JSON.parse(line),kind=r.request.subtype;
      const body=kind==='initialize'?{currentModelId:'a',account:null}:kind==='get_available_models'?{availableModels:[{modelId:'a',name:'Alpha'}]}:{model:r.request.model,session_id:r.request.session_id};
      process.stdout.write(JSON.stringify({type:'control_response',response:{subtype:'success',request_id:r.request_id,response:body}})+'\\n');
    });`;
  const manager = createCodeBuddyManager({ launcherPath: '/fixture/codebuddy', spawnProcess(exe, args, options) {
    child = spawn(process.execPath, ['-e', fixture], { ...options, stdio: ['pipe', 'pipe', 'pipe', 'ipc'] });
    child.once('message', pid => { descendantPid = pid; }); return child;
  } });
  t.after(async () => { await manager.disconnect(); if (descendantPid) { try { process.kill(descendantPid); } catch {} } });
  await manager.connect(); assert.ok(descendantPid > 0); assert.ok(child.pid > 0);
  await manager.disconnect();
  assert.throws(() => process.kill(child.pid, 0), { code: 'ESRCH' }); assert.throws(() => process.kill(descendantPid, 0), { code: 'ESRCH' });
});
