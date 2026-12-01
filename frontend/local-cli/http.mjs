import { randomBytes, timingSafeEqual } from 'node:crypto';
import path from 'node:path';
import { access } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import { createCodeBuddyManager } from './codebuddy.mjs';
import { createProfileStore, validateProfileInput } from './profiles.mjs';
import { validModelId } from './catalog.mjs';
const uuid = /^[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}$/;
const messages = {
  FORBIDDEN: '本地请求校验失败，请刷新页面后重试', UNSUPPORTED_MEDIA_TYPE: '请求必须使用 JSON', BODY_TOO_LARGE: '请求超过 32 KiB 限制', INVALID_REQUEST: '请求参数无效', INVALID_PROFILE: '配置无效，请检查区域、地址、模型标识和 Key', PROFILE_LIMIT: '最多保存 32 个配置', PROFILE_NOT_FOUND: '本机配置不存在', PROFILE_STORE_ERROR: '本机配置操作失败', DSH_NOT_INSTALLED: 'dsh 本机未安装，配置可保存', CLI_NOT_INSTALLED: '未找到本机 CodeBuddy 安装', UNKNOWN_MODEL: '请选择当前目录中的模型', NOT_FOUND: '本地接口不存在', NOT_CONNECTED: '请先连接本机 CodeBuddy', LOCAL_CLI_ERROR: '本机 CLI 操作失败',
};
for (const code of ['DISCONNECTED', 'PROFILE_UNAVAILABLE', 'CLI_SPAWN_FAILED', 'CONNECT_TIMEOUT', 'CONTROL_TIMEOUT', 'INVALID_FRAME', 'FRAME_TOO_LARGE', 'STDERR_LIMIT', 'CLI_REJECTED', 'CLI_EXITED', 'CLI_IO_ERROR', 'CLEANUP_FAILED', 'CLI_CONNECT_FAILED', 'CLI_CONTROL_FAILED', 'INVALID_ACK']) messages[code] = '本机 CLI 未完成操作，请检查连接后重试';
const fail = (code) => { throw Object.assign(new Error(messages[code]), { code }); };
const fields = (input, allowed) => { if (!input || typeof input !== 'object' || Array.isArray(input) || Object.keys(input).some(key => !allowed.includes(key))) fail('INVALID_REQUEST'); };
const pick = (input, names) => Object.fromEntries(names.filter(key => input?.[key] !== undefined).map(key => [key, input[key]]));
function safeStatus(manager) {
  const raw = manager.status();
  const status = pick(raw, ['state', 'epoch', 'version', 'authPresent', 'currentModel']);
  status.models = (raw.models ?? []).map(model => pick(model, ['id', 'name', 'provider', 'supportsToolCall', 'supportsImages', 'supportsReasoning', 'maxInputTokens', 'maxOutputTokens']));
  if (Object.hasOwn(messages, raw.errorCode)) status.errorCode = raw.errorCode;
  return status;
}
const safeProfile = raw => pick(raw, ['id', 'name', 'agent', 'kind', 'region', 'provider', 'protocol', 'baseUrl', 'modelIds', 'hasApiKey']);
export function createLocalCliHandler({ manager, profileStore, allowedHosts, allowedOrigins, token = randomBytes(32).toString('hex'), installed = true }) {
  const hosts = new Set(allowedHosts), origins = new Set(allowedOrigins);
  let connectionProfileId;
  const capabilities = { codebuddy: { installed, source: '本机 CLI 元数据 / 生成任务开始前', scope: '本工作台启动的单个全局 CLI 进程' }, dsh: { installed: false, source: '固定发布版配置格式', scope: '仅保存配置，等待安装与连接' } };
  function send(res, code, body) { if (res.destroyed || res.writableEnded) return; res.writeHead(code, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store', 'X-Content-Type-Options': 'nosniff' }); res.end(JSON.stringify(body)); }
  const snapshot = () => ({ status: safeStatus(manager), ...(connectionProfileId ? { connectionProfileId } : {}) });
  return async function handle(req, res) {
    let pathname;
    try { pathname = new URL(req.url, 'http://127.0.0.1').pathname; } catch { return false; }
    if (!pathname.startsWith('/api/local-cli/')) return false;
    try {
      if (!hosts.has(req.headers.host) || (req.headers.origin !== undefined && !origins.has(req.headers.origin))) fail('FORBIDDEN');
      if (req.method === 'GET' && pathname === '/api/local-cli/bootstrap') {
        send(res, 200, { ...snapshot(), profiles: (await profileStore.list()).map(safeProfile), capabilities, csrfToken: token }); return true;
      }
      if (req.method !== 'POST') fail('NOT_FOUND');
      if (!origins.has(req.headers.origin)) fail('FORBIDDEN');
      if (!/^application\/json(?:\s*;\s*charset=utf-8)?$/i.test(req.headers['content-type'] ?? '')) fail('UNSUPPORTED_MEDIA_TYPE');
      const supplied = req.headers['x-csrf-token'];
      if (typeof supplied !== 'string' || Buffer.byteLength(supplied) !== Buffer.byteLength(token) || !timingSafeEqual(Buffer.from(supplied), Buffer.from(token))) fail('FORBIDDEN');
      const chunks = []; let size = 0;
      for await (const chunk of req) { size += chunk.length; if (size > 32_768) fail('BODY_TOO_LARGE'); chunks.push(chunk); }
      if (req.aborted || !req.complete || res.destroyed) return true;
      let body; try { body = JSON.parse(Buffer.concat(chunks).toString('utf8')); } catch { fail('INVALID_REQUEST'); }
      fields(body, pathname === '/api/local-cli/profiles' ? ['id', 'name', 'agent', 'kind', 'region', 'provider', 'protocol', 'baseUrl', 'modelIds', 'apiKey'] : pathname.endsWith('/connect') ? ['profileId'] : pathname.endsWith('/model') ? ['modelId'] : []);
      if (pathname === '/api/local-cli/codebuddy/connect') {
        if (body.profileId !== undefined) {
          if (typeof body.profileId !== 'string' || !uuid.test(body.profileId)) fail('INVALID_REQUEST');
          const profile = (await profileStore.list()).find(item => item.id === body.profileId);
          if (!profile) fail('PROFILE_NOT_FOUND'); if (profile.agent !== 'codebuddy') fail('DSH_NOT_INSTALLED');
        }
        if (!installed) fail('CLI_NOT_INSTALLED');
        await manager.connect(body); connectionProfileId = body.profileId;
      } else if (pathname === '/api/local-cli/codebuddy/disconnect') { await manager.disconnect(); connectionProfileId = undefined;
      } else if (pathname === '/api/local-cli/codebuddy/catalog') { await manager.refreshModels();
      } else if (pathname === '/api/local-cli/codebuddy/model') {
        if (!validModelId(body.modelId) || !manager.status().models.some(model => model.id === body.modelId)) fail('UNKNOWN_MODEL');
        await manager.setModel(body.modelId);
      } else if (pathname === '/api/local-cli/profiles') {
        validateProfileInput(body); if (!body.id && !Object.hasOwn(body, 'apiKey')) fail('INVALID_PROFILE');
        await profileStore.save(body);
      } else {
        const deletion = pathname.match(/^\/api\/local-cli\/profiles\/([^/]+)\/delete$/);
        if (!deletion) fail('NOT_FOUND'); if (!uuid.test(deletion[1])) fail('INVALID_REQUEST');
        await profileStore.remove(deletion[1]);
      }
      send(res, 200, { ...snapshot(), profiles: (await profileStore.list()).map(safeProfile) });
    } catch (cause) {
      const code = Object.hasOwn(messages, cause?.code) ? cause.code : 'LOCAL_CLI_ERROR';
      const status = code === 'FORBIDDEN' ? 403 : code === 'UNSUPPORTED_MEDIA_TYPE' ? 415 : code === 'BODY_TOO_LARGE' ? 413 : code === 'NOT_FOUND' ? 404 : ['INVALID_REQUEST', 'INVALID_PROFILE', 'PROFILE_LIMIT', 'PROFILE_NOT_FOUND', 'DSH_NOT_INSTALLED', 'UNKNOWN_MODEL'].includes(code) ? 400 : 502;
      send(res, status, { code, message: messages[code], ...snapshot() });
    }
    return true;
  };
}
/** Host-only override; never read from an HTTP request. */
export async function createHostLocalCli({ previewPort = 5173, mockPort = 4318, stateSubdir = process.env.LOCAL_CLI_STATE_SUBDIR } = {}) {
  const root = fileURLToPath(new URL('../../.local/cli-bridge/', import.meta.url));
  if (stateSubdir !== undefined && !/^[a-zA-Z0-9][a-zA-Z0-9_-]{0,79}$/.test(stateSubdir)) throw new Error('Invalid host-only local CLI state subdirectory');
  const profileStore = createProfileStore({ root: stateSubdir ? path.join(root, stateSubdir) : root });
  const launcherPath = path.join(process.env.APPDATA || '', 'npm', 'node_modules', '@tencent-ai', 'codebuddy-code', 'bin', 'codebuddy');
  let installed = false; try { await access(launcherPath); installed = true; } catch {}
  const manager = createCodeBuddyManager({ launcherPath, runtimeProfile: id => profileStore.runtime(id) });
  const handler = createLocalCliHandler({ manager, profileStore, installed, allowedHosts: [`127.0.0.1:${previewPort}`, `127.0.0.1:${mockPort}`], allowedOrigins: [`http://127.0.0.1:${previewPort}`] });
  return { handler, close: () => manager.disconnect(), connect: () => manager.connect(),
    executionConfig: () => manager.executionConfig()
  };
}
