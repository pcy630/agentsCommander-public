import fs from 'node:fs/promises';
import path from 'node:path';
import { randomUUID } from 'node:crypto';
import { fileURLToPath } from 'node:url';
import { protect as dpapiProtect, unprotect as dpapiUnprotect } from './dpapi.mjs';

const idPattern = /^[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}$/;
const fields = new Set(['id', 'name', 'agent', 'kind', 'region', 'provider', 'protocol', 'baseUrl', 'modelIds', 'apiKey']);
const regions = new Set(['international', 'internal', 'ioa', 'cloudhosted', 'selfhosted']);
const protocols = new Set(['openai-completions', 'openai-responses', 'anthropic-messages']);
const customModelId = (id) => id.startsWith('custom-local:') ? id : `custom-local:${id}`;
const defaultRoot = fileURLToPath(new URL('../../.local/cli-bridge/', import.meta.url));
const error = (code) => Object.assign(new Error({ INVALID_PROFILE: 'Invalid local profile', PROFILE_LIMIT: 'Local profile limit reached', PROFILE_NOT_FOUND: 'Local profile not found', PROFILE_STORE_ERROR: 'Local profile operation failed', DSH_NOT_INSTALLED: 'dsh is not installed locally' }[code]), { code });
const invalid = () => { throw error('INVALID_PROFILE'); };
const text = (value, max) => typeof value === 'string' && value.length > 0 && value.length <= max && value === value.trim() && !/[\x00-\x1f\x7f]/.test(value);
function url(value) {
  if (!text(value, 2048)) invalid();
  let parsed;
  try { parsed = new URL(value); } catch { invalid(); }
  if (!['http:', 'https:'].includes(parsed.protocol) || !parsed.hostname || parsed.username || parsed.password || parsed.search || parsed.hash) invalid();
  const normalized = parsed.toString();
  if (normalized.length > 2048) invalid();
  return normalized;
}
export function validateProfileInput(input) {
  if (!input || typeof input !== 'object' || Array.isArray(input) || Object.keys(input).some((key) => !fields.has(key))) invalid();
  try { if (Buffer.byteLength(JSON.stringify(input), 'utf8') > 32_768) invalid(); } catch { invalid(); }
  if (input.id !== undefined && !idPattern.test(input.id)) invalid();
  if (!text(input.name, 128) || !['codebuddy', 'dsh'].includes(input.agent) || !['official', 'custom'].includes(input.kind)) invalid();
  if (!Array.isArray(input.modelIds) || input.modelIds.length > 32 || new Set(input.modelIds).size !== input.modelIds.length || input.modelIds.some((id) => !text(id, 128) || id.startsWith('-') || /\s/.test(id))) invalid();
  if (Object.hasOwn(input, 'apiKey') && (typeof input.apiKey !== 'string' || !input.apiKey.trim() || input.apiKey.length > 8192 || /[\x00-\x1f\x7f]/.test(input.apiKey))) invalid();
  const descriptor = { name: input.name, agent: input.agent, kind: input.kind, modelIds: [...input.modelIds] };
  if (input.agent === 'codebuddy' && input.kind === 'official') {
    if (!regions.has(input.region) || input.provider !== undefined || input.protocol !== undefined) invalid();
    descriptor.region = input.region;
    const enterprise = ['cloudhosted', 'selfhosted'].includes(input.region);
    if (enterprise) descriptor.baseUrl = url(input.baseUrl);
    else if (input.baseUrl !== undefined) invalid();
  } else {
    if (!text(input.provider, 64) || !/^[a-zA-Z0-9][a-zA-Z0-9._-]*$/.test(input.provider) || input.provider.includes('..') || input.region !== undefined) invalid();
    descriptor.provider = input.provider;
    if (input.kind === 'custom') {
      if (!protocols.has(input.protocol) || (input.agent === 'codebuddy' && input.protocol !== 'openai-completions') || !input.modelIds.length) invalid();
      if (input.agent === 'codebuddy' && input.modelIds.some((id) => customModelId(id).length > 128)) {
        const cause = error('INVALID_PROFILE');
        cause.message = 'Custom model IDs must fit 128 characters including the custom-local: prefix';
        throw cause;
      }
      descriptor.protocol = input.protocol;
      descriptor.baseUrl = url(input.baseUrl);
      if (input.agent === 'codebuddy' && !new URL(descriptor.baseUrl).pathname.endsWith('/chat/completions')) invalid();
    } else if (input.protocol !== undefined || input.baseUrl !== undefined) invalid();
  }
  return descriptor;
}
function view(record) {
  const descriptor = {};
  for (const key of ['id', 'name', 'agent', 'kind', 'region', 'provider', 'protocol', 'baseUrl']) {
    if (Object.hasOwn(record, key)) descriptor[key] = record[key];
  }
  return { ...descriptor, modelIds: [...record.modelIds], hasApiKey: !!record.secretRef };
}

export function createProfileStore({ root = defaultRoot, protect = dpapiProtect, unprotect = dpapiUnprotect } = {}) {
  const ownedRoot = path.resolve(root);
  const indexPath = path.join(ownedRoot, 'profiles.json');
  const secrets = path.join(ownedRoot, 'secrets');
  let queue = Promise.resolve();
  function serial(operation) {
    const pending = queue.then(operation).catch((cause) => {
      if (['INVALID_PROFILE', 'PROFILE_LIMIT', 'PROFILE_NOT_FOUND', 'DSH_NOT_INSTALLED'].includes(cause?.code)) throw cause;
      throw error('PROFILE_STORE_ERROR');
    });
    queue = pending.catch(() => {});
    return pending;
  }
  async function read() {
    let data;
    try { data = JSON.parse(await fs.readFile(indexPath, 'utf8')); }
    catch (cause) { if (cause.code === 'ENOENT') return []; throw cause; }
    if (!Array.isArray(data) || data.length > 32) throw error('PROFILE_STORE_ERROR');
    for (const record of data) {
      const { secretRef, ...descriptor } = record;
      if (Object.hasOwn(descriptor, 'apiKey')) throw error('PROFILE_STORE_ERROR');
      try { validateProfileInput(descriptor); } catch { throw error('PROFILE_STORE_ERROR'); }
      if (!idPattern.test(record.id) || !idPattern.test(secretRef)) throw error('PROFILE_STORE_ERROR');
    }
    return data;
  }
  async function atomic(location, value) {
    const temporary = `${location}.${randomUUID()}.tmp`;
    try {
      await fs.writeFile(temporary, value, { encoding: 'utf8', flag: 'wx', mode: 0o600 });
      await fs.rename(temporary, location);
    } finally { await fs.rm(temporary, { force: true }).catch(() => {}); }
  }
  const secretPath = (ref) => path.join(secrets, `${ref}.blob`);
  return {
    list: () => serial(async () => (await read()).map(view)),
    save: (input) => serial(async () => {
      const descriptor = validateProfileInput(input);
      const records = await read();
      const previous = input.id ? records.find((record) => record.id === input.id) : undefined;
      if (input.id && !previous) throw error('PROFILE_NOT_FOUND');
      if (!previous && records.length >= 32) throw error('PROFILE_LIMIT');
      if (!previous && !Object.hasOwn(input, 'apiKey')) invalid();
      let secretRef = previous?.secretRef;
      let freshSecret;
      await fs.mkdir(secrets, { recursive: true });
      try {
        if (Object.hasOwn(input, 'apiKey')) {
          const blob = await protect(input.apiKey);
          if (typeof blob !== 'string' || !blob.length || blob.length > 65_536) throw error('PROFILE_STORE_ERROR');
          secretRef = randomUUID();
          freshSecret = secretPath(secretRef);
          await atomic(freshSecret, blob);
        }
        const record = { id: previous?.id ?? randomUUID(), ...descriptor, secretRef };
        const next = previous ? records.map((item) => item.id === previous.id ? record : item) : [...records, record];
        await atomic(indexPath, JSON.stringify(next));
        if (previous && previous.secretRef !== secretRef) await fs.rm(secretPath(previous.secretRef), { force: true }).catch(() => {});
        return view(record);
      } catch (cause) {
        if (freshSecret) await fs.rm(freshSecret, { force: true }).catch(() => {});
        throw cause;
      }
    }),
    remove: (id) => serial(async () => {
      if (typeof id !== 'string' || !idPattern.test(id)) invalid();
      const records = await read();
      const previous = records.find((record) => record.id === id);
      if (!previous) throw error('PROFILE_NOT_FOUND');
      await atomic(indexPath, JSON.stringify(records.filter((record) => record.id !== id)));
      await fs.rm(secretPath(previous.secretRef), { force: true }).catch(() => {});
    }),
    runtime: (id) => serial(async () => {
      if (typeof id !== 'string' || !idPattern.test(id)) invalid();
      const record = (await read()).find((record) => record.id === id);
      if (!record) throw error('PROFILE_NOT_FOUND');
      if (record.agent === 'dsh') throw error('DSH_NOT_INSTALLED');
      const key = await unprotect(await fs.readFile(secretPath(record.secretRef), 'utf8'));
      if (typeof key !== 'string' || !key.trim()) throw error('PROFILE_STORE_ERROR');
      const directory = path.join(ownedRoot, 'runtime', randomUUID());
      const cwd = path.join(directory, 'workspace');
      const config = path.join(directory, 'config');
      const projectConfig = path.join(cwd, '.codebuddy');
      await fs.mkdir(projectConfig, { recursive: true });
      await fs.mkdir(config, { recursive: true });
      const env = { CODEBUDDY_CONFIG_DIR: config, CODEBUDDY_PROJECT_CONFIG_DIR: projectConfig, CODEBUDDY_API_KEY_HELPER_DISABLED: '1', CODEBUDDY_API_KEY: key };
      const settings = { apiKeyHelper: null };
      if (record.kind === 'custom') {
        env.AGENTS_MASTER_MODEL_KEY = key;
        await atomic(path.join(projectConfig, 'models.json'), JSON.stringify({ models: record.modelIds.map((id) => ({ id, name: id, vendor: record.provider, apiKey: '${AGENTS_MASTER_MODEL_KEY}', url: record.baseUrl })), availableModels: record.modelIds }));
      } else {
        if (record.region !== 'international') env.CODEBUDDY_INTERNET_ENVIRONMENT = record.region;
        if (record.baseUrl) settings.endpoint = record.baseUrl;
      }
      return { cwd, env, settings, ...(record.modelIds.length ? { model: record.kind === 'custom' ? customModelId(record.modelIds[0]) : record.modelIds[0] } : {}) };
    }),
  };
}
