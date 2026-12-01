import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import os from 'node:os';
import { randomBytes, createCipheriv, createDecipheriv } from 'node:crypto';
import { createProfileStore } from '../local-cli/profiles.mjs';

const fakeKey = 'synthetic-test-credential-never-valid';
const cryptoKey = randomBytes(32);
const protect = async (value) => {
  const iv = randomBytes(12);
  const cipher = createCipheriv('aes-256-gcm', cryptoKey, iv);
  const encrypted = Buffer.concat([cipher.update(value, 'utf8'), cipher.final()]);
  return Buffer.concat([iv, cipher.getAuthTag(), encrypted]).toString('base64');
};
const unprotect = async (blob) => {
  const bytes = Buffer.from(blob, 'base64');
  const cipher = createDecipheriv('aes-256-gcm', cryptoKey, bytes.subarray(0, 12));
  cipher.setAuthTag(bytes.subarray(12, 28));
  return Buffer.concat([cipher.update(bytes.subarray(28)), cipher.final()]).toString('utf8');
};
const official = (extra = {}) => ({ name: 'Test profile', agent: 'codebuddy', kind: 'official', region: 'international', modelIds: [], apiKey: fakeKey, ...extra });
const custom = (extra = {}) => ({ name: 'Custom test', agent: 'codebuddy', kind: 'custom', provider: 'gateway', protocol: 'openai-completions', baseUrl: 'http://127.0.0.1:9/v1/chat/completions', modelIds: ['synthetic-model'], apiKey: fakeKey, ...extra });
async function fixture(t, options = {}) {
  const root = await fs.mkdtemp(path.join(os.tmpdir(), 'agents-master-profiles-'));
  t.after(() => fs.rm(root, { recursive: true, force: true }));
  return { root, store: createProfileStore({ root, protect, unprotect, ...options }) };
}
async function fileBytes(root) {
  const result = [];
  for (const item of await fs.readdir(root, { withFileTypes: true })) {
    const location = path.join(root, item.name);
    if (item.isDirectory()) result.push(...await fileBytes(location));
    else result.push(await fs.readFile(location));
  }
  return result;
}

test('save, restart and list expose descriptors and never persisted plaintext', async (t) => {
  const { root, store } = await fixture(t);
  const saved = await store.save(official());
  assert.match(saved.id, /^[a-f0-9-]{36}$/);
  assert.equal(saved.hasApiKey, true);
  assert.equal('apiKey' in saved, false);
  assert.equal('secretRef' in saved, false);
  const restarted = createProfileStore({ root, protect, unprotect });
  assert.deepEqual(await restarted.list(), [saved]);
  for (const bytes of await fileBytes(root)) assert.equal(bytes.includes(Buffer.from(fakeKey)), false);
});

test('omitted key retains, replacement changes runtime key, invalid key cannot erase, delete removes', async (t) => {
  const { store } = await fixture(t);
  const saved = await store.save(official());
  const update = { ...official(), id: saved.id, name: 'Edited' }; delete update.apiKey;
  await store.save(update);
  assert.equal((await store.runtime(saved.id)).env.CODEBUDDY_API_KEY, fakeKey);
  for (const apiKey of ['', '   ', null, 42]) await assert.rejects(store.save({ ...update, apiKey }), { code: 'INVALID_PROFILE' });
  await store.save({ ...update, apiKey: 'synthetic-replacement-only' });
  assert.equal((await store.runtime(saved.id)).env.CODEBUDDY_API_KEY, 'synthetic-replacement-only');
  await store.remove(saved.id);
  assert.deepEqual(await store.list(), []);
  await assert.rejects(store.runtime(saved.id), { code: 'PROFILE_NOT_FOUND' });
});

test('rejects forbidden fields, invalid agent, model IDs, and URL credential channels', async (t) => {
  const { store } = await fixture(t);
  const bad = [official({ agent: 'shell' }), official({ cwd: 'C:/other' }), official({ env: {} }), official({ settings: {} }), official({ apiKeyHelper: 'run' }), official({ hooks: {} }), official({ provider: 'gateway' }), official({ region: 'unknown' }), official({ region: 'selfhosted' }), official({ modelIds: ['x'.repeat(129)] }), custom({ modelIds: [] }), custom({ modelIds: ['--model'] }), custom({ modelIds: ['same', 'same'] }), custom({ protocol: 'anthropic-messages' }), custom({ baseUrl: 'https://host/v1' }), custom({ baseUrl: 'file:///v1/chat/completions' }), custom({ baseUrl: 'https://user:pass@host/v1/chat/completions' }), custom({ baseUrl: 'https://host/v1/chat/completions?apiKey=secret' }), custom({ baseUrl: 'https://host/v1/chat/completions#secret' }), custom({ baseUrl: 'https://host/' + 'x'.repeat(2048) }), custom({ provider: '../escape' })];
  for (const input of bad) await assert.rejects(store.save(input), { code: 'INVALID_PROFILE' });
  assert.deepEqual(await store.list(), []);
});

test('rejects URLs expanded beyond 2048 by normalization and retains prior usable profiles', async (t) => {
  const { store } = await fixture(t);
  const saved = await store.save(official());
  const expanded = `https://gateway.example/${'模'.repeat(230)}/chat/completions`;
  assert.ok(expanded.length < 2048);
  assert.ok(new URL(expanded).toString().length > 2048);
  await assert.rejects(store.save(custom({ baseUrl: expanded })), { code: 'INVALID_PROFILE' });
  await assert.rejects(store.save(official({ id: saved.id, region: 'selfhosted', baseUrl: expanded })), { code: 'INVALID_PROFILE' });
  assert.deepEqual(await store.list(), [saved]);
  assert.equal((await store.runtime(saved.id)).env.CODEBUDDY_API_KEY, fakeKey);
});

test('limits profiles to 32 while allowing updates and serializes concurrent saves', async (t) => {
  const { store } = await fixture(t);
  const saved = await Promise.all(Array.from({ length: 32 }, (_, i) => store.save(official({ name: `Test ${i}` }))));
  assert.equal((await store.list()).length, 32);
  await assert.rejects(store.save(official()), { code: 'PROFILE_LIMIT' });
  await store.save(official({ id: saved[0].id, name: 'Updated at limit' }));
  assert.equal((await store.list()).length, 32);
});

test('atomic index write failure preserves earlier descriptors and credentials', async (t) => {
  const { root, store } = await fixture(t);
  const saved = await store.save(official());
  const originalRename = fs.rename;
  const renameMock = t.mock.method(fs, 'rename', async (from, to) => {
    if (path.basename(to) === 'profiles.json') throw Object.assign(new Error('synthetic write failure'), { code: 'EIO' });
    return originalRename(from, to);
  });
  await assert.rejects(store.save(official({ id: saved.id, name: 'Uncommitted', apiKey: 'synthetic-new' })), { code: 'PROFILE_STORE_ERROR' });
  renameMock.mock.restore();
  assert.deepEqual(await store.list(), [saved]);
  const restarted = createProfileStore({ root, protect, unprotect });
  assert.equal((await restarted.runtime(saved.id)).env.CODEBUDDY_API_KEY, fakeKey);
});

test('corrupt persisted secret fields and path references fail safely without exposing data', async (t) => {
  const { root, store } = await fixture(t);
  await store.save(official());
  const index = path.join(root, 'profiles.json');
  const original = await fs.readFile(index, 'utf8');
  for (const injected of [{ apiKey: fakeKey }, { secretRef: '../outside' }, { env: { SECRET: fakeKey } }]) {
    const records = JSON.parse(original); Object.assign(records[0], injected);
    await fs.writeFile(index, JSON.stringify(records));
    await assert.rejects(store.list(), (cause) => cause.code === 'PROFILE_STORE_ERROR' && !cause.message.includes(fakeKey));
  }
  await fs.writeFile(index, original);
});

test('runtime owns isolated cwd/config and writes only native environment references', async (t) => {
  const { root, store } = await fixture(t);
  const profile = await store.save(custom());
  const runtime = await store.runtime(profile.id);
  assert.ok(runtime.cwd.startsWith(root + path.sep));
  assert.ok(runtime.env.CODEBUDDY_CONFIG_DIR.startsWith(root + path.sep));
  assert.equal(runtime.env.CODEBUDDY_PROJECT_CONFIG_DIR, path.join(runtime.cwd, '.codebuddy'));
  assert.equal(runtime.env.AGENTS_MASTER_MODEL_KEY, fakeKey);
  assert.equal(runtime.env.CODEBUDDY_API_KEY, fakeKey);
  assert.equal(runtime.env.CODEBUDDY_API_KEY_HELPER_DISABLED, '1');
  assert.equal(runtime.settings.apiKeyHelper, null);
  assert.equal(runtime.model, 'custom-local:synthetic-model');
  const models = JSON.parse(await fs.readFile(path.join(runtime.cwd, '.codebuddy/models.json'), 'utf8'));
  assert.deepEqual(models.availableModels, ['synthetic-model']);
  assert.deepEqual(models.models, [{ id: 'synthetic-model', name: 'synthetic-model', vendor: 'gateway', apiKey: '${AGENTS_MASTER_MODEL_KEY}', url: 'http://127.0.0.1:9/v1/chat/completions' }]);
  for (const bytes of await fileBytes(root)) assert.equal(bytes.includes(Buffer.from(fakeKey)), false);
  assert.equal('cwd' in profile, false);
  assert.equal('env' in profile, false);
});

test('official region is explicit and enterprise endpoint uses temporary native settings', async (t) => {
  const { store } = await fixture(t);
  for (const region of ['international', 'internal', 'ioa', 'cloudhosted', 'selfhosted']) {
    const profile = await store.save(official({ region, ...(['cloudhosted', 'selfhosted'].includes(region) ? { baseUrl: 'https://enterprise.example' } : {}) }));
    const runtime = await store.runtime(profile.id);
    assert.equal(runtime.env.CODEBUDDY_INTERNET_ENVIRONMENT, region === 'international' ? undefined : region);
    assert.equal(runtime.settings.endpoint, ['cloudhosted', 'selfhosted'].includes(region) ? 'https://enterprise.example/' : undefined);
  }
});

test('custom native IDs stay within 128 characters and retain existing canonical prefix', async (t) => {
  const { store } = await fixture(t);
  const longest = await store.save(custom({ modelIds: ['x'.repeat(115)] }));
  assert.equal((await store.runtime(longest.id)).model.length, 128);
  await assert.rejects(store.save(custom({ modelIds: ['x'.repeat(116)] })), { code: 'INVALID_PROFILE', message: 'Custom model IDs must fit 128 characters including the custom-local: prefix' });
  const canonical = await store.save(custom({ modelIds: ['custom-local:synthetic-model'] }));
  assert.equal((await store.runtime(canonical.id)).model, 'custom-local:synthetic-model');
});

test('dsh configurations retain fixed native protocols without fabricated installation or catalogs', async (t) => {
  const { store } = await fixture(t);
  for (const protocol of ['openai-completions', 'openai-responses', 'anthropic-messages']) {
    const profile = await store.save(custom({ agent: 'dsh', protocol, baseUrl: 'https://gateway.example/v1' }));
    assert.equal(profile.protocol, protocol);
    assert.equal('models' in profile, false);
    await assert.rejects(store.runtime(profile.id), { code: 'DSH_NOT_INSTALLED' });
  }
  const builtin = await store.save({ name: 'dsh official', agent: 'dsh', kind: 'official', provider: 'openai', modelIds: [], apiKey: fakeKey });
  assert.equal(builtin.provider, 'openai');
  await assert.rejects(store.save(custom({ agent: 'dsh', protocol: 'shell' })), { code: 'INVALID_PROFILE' });
});

test('DPAPI CurrentUser roundtrip and restart leave no test key in persistent bytes', { skip: process.platform !== 'win32' }, async (t) => {
  const { root, store } = await fixture(t, { protect: undefined, unprotect: undefined });
  const saved = await store.save(custom());
  const restarted = createProfileStore({ root });
  assert.deepEqual(await restarted.list(), [saved]);
  assert.equal((await restarted.runtime(saved.id)).env.AGENTS_MASTER_MODEL_KEY, fakeKey);
  const all = await fileBytes(root);
  assert.ok(all.length >= 3);
  for (const bytes of all) assert.equal(bytes.includes(Buffer.from(fakeKey)), false);
  await restarted.remove(saved.id);
  assert.deepEqual(await restarted.list(), []);
});
