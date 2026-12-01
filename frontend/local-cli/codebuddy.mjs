import { spawn } from 'node:child_process';
import { readFile, mkdir, mkdtemp, rm } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { sanitizeCatalog, validModelId } from './catalog.mjs';
import { createMetadataProtocol, cliError, CONNECT_TIMEOUT_MS, METADATA_SESSION_ID } from './protocol.mjs';

const applicationRoot = fileURLToPath(new URL('../../.local/cli-bridge/', import.meta.url));
const safeSettings = { disableAllHooks: true, autoUpdates: false, promptSuggestionEnabled: false, apiKeyHelper: null, hooks: {}, statusLine: null };
const safeEnv = { DISABLE_TELEMETRY: '1', DISABLE_ERROR_REPORTING: '1', DISABLE_AUTOUPDATER: '1', CODEBUDDY_DISABLE_HOT_RELOAD: '1', CODEBUDDY_DISABLE_COMPILE_CACHE: '1', CODEBUDDY_DISABLE_SHELL_SNAPSHOT: '1', CODEBUDDY_DISABLE_CRON: '1', CODEBUDDY_CODE_DISABLE_BACKGROUND_TASKS: '1' };
const competingEnv = new Set(['CODEBUDDY_AUTH_TOKEN', 'CODEBUDDY_API_KEY', 'CODEBUDDY_BASE_URL', 'CODEBUDDY_INTERNET_ENVIRONMENT', 'CODEBUDDY_INTERNET_ENVIROMENT', 'CODEBUDDY_COPILOT_INTERNET_ENVIRONMENT', 'CODEBUDDY_CUSTOM_HEADERS', 'CODEBUDDY_API_KEY_DISABLED', 'CODEBUDDY_API_KEY_HELPER_DISABLED', 'CODEBUDDY_CONFIG_DIR', 'CODEBUDDY_PROJECT_CONFIG_DIR', 'WORKBUDDY_CONFIG_DIR', 'CODEBUDDY_ENV_FILE', 'AGENTS_MASTER_MODEL_KEY']);

function childOptions(profile, cwd) {
  const env = { ...process.env };
  // Windows environment names are case insensitive. Remove aliases before applying a key profile.
  for (const key of Object.keys(env)) {
    if (key.toUpperCase() === 'NODE_OPTIONS' || (profile && competingEnv.has(key.toUpperCase()))) delete env[key];
  }
  Object.assign(env, profile?.env ?? {}, safeEnv);
  const settings = { ...(profile?.settings ?? {}), ...safeSettings };
  const args = ['--input-format=stream-json', '--output-format=stream-json', '--verbose', '--no-session-persistence', '--tools', '', '--setting-sources', 'none', '--strict-mcp-config', '--mcp-config', '{"mcpServers":{}}', '--settings', JSON.stringify(settings)];
  if (profile?.model) args.push('--model', profile.model);
  return { args, options: { cwd, env, stdio: ['pipe', 'pipe', 'pipe'], shell: false, windowsHide: true } };
}

// The PID is taken only from a child this manager created, never from HTTP or a profile.
async function reap(session) {
  const child = session.child;
  if (!child || session.exited) return;
  if (process.platform === 'win32' && Number.isInteger(child.pid) && child.pid > 0) {
    await new Promise(resolve => {
      let finished = false;
      const killer = spawn(path.join(process.env.SystemRoot || 'C:/Windows', 'System32/taskkill.exe'), ['/PID', String(child.pid), '/T', '/F'], { windowsHide: true, shell: false, stdio: 'ignore' });
      const finish = failed => { if (finished) return; finished = true; clearTimeout(timer); if (failed && !session.exited) { try { child.kill('SIGKILL'); } catch {} } resolve(); };
      const timer = setTimeout(() => { killer.kill(); finish(true); }, 5_000);
      killer.once('error', () => finish(true)); killer.once('close', code => finish(code !== 0));
    });
  } else child.kill('SIGKILL');
  if (!session.exited) await new Promise((resolve, reject) => {
    const onClose = () => { clearTimeout(timer); resolve(); };
    const timer = setTimeout(() => { child.off('close', onClose); reject(cliError('CLEANUP_FAILED')); }, 1_000);
    child.once('close', onClose);
  });
}

/** Host-only runtimeProfile(id) resolves {cwd, env, settings, model?}; never returned in status. */
export function createCodeBuddyManager({ launcherPath, nodePath = process.execPath, runtimeProfile, spawnProcess = spawn }) {
  let epoch = 0, active;
  // Display selection can change before asynchronous cleanup finishes. Ownership cannot.
  const owned = new Set();
  let view = { state: 'disconnected', epoch, models: [] };
  const status = () => structuredClone(view);
  function current(session) { if (active !== session || session.epoch !== epoch) throw cliError('DISCONNECTED'); }
  function dispose(session, code = 'DISCONNECTED') {
    if (!session) return Promise.resolve();
    session.protocol?.close(code); session.cancel(cliError(code));
    if (!session.disposal) session.disposal = (async () => {
      await reap(session);
      if (session.ownedCwd) await rm(session.ownedCwd, { recursive: true, force: true });
      owned.delete(session);
    })().catch(() => {
      session.disposal = undefined; // Keep ownership so a later disconnect can retry cleanup.
      throw cliError('CLEANUP_FAILED');
    });
    return session.disposal;
  }
  async function disposeOwned(except) {
    const results = await Promise.allSettled([...owned].filter(session => session !== except).map(session => dispose(session)));
    if (results.some(result => result.status === 'rejected')) throw cliError('CLEANUP_FAILED');
  }
  function fail(session, code) {
    if (active === session && session.epoch === epoch) view = { ...view, state: 'error', errorCode: code };
    // Every rejection contains a stable code; raw native/provider errors are never retained.
    void dispose(session, code).catch(() => {
      if (active === session) view = { ...view, state: 'error', errorCode: 'CLEANUP_FAILED' };
    });
  }
  async function disconnect() {
    active = undefined; epoch += 1;
    view = { state: 'disconnected', epoch, models: [] };
    const disconnectEpoch = epoch;
    try { await disposeOwned(); }
    catch {
      if (!active && epoch === disconnectEpoch) view = { ...view, state: 'error', errorCode: 'CLEANUP_FAILED' };
      throw cliError('CLEANUP_FAILED');
    }
    return status();
  }
  async function connect({ profileId } = {}) {
    const session = { epoch: ++epoch, queue: Promise.resolve(), exited: false };
    const cancelled = new Promise((resolve, reject) => { session.cancel = reject; });
    owned.add(session);
    active = session; view = { state: 'connecting', epoch, models: [] };
    const timer = setTimeout(() => fail(session, 'CONNECT_TIMEOUT'), CONNECT_TIMEOUT_MS);
    const workflow = (async () => {
      await disposeOwned(session);
      current(session);
      let profile;
      if (profileId !== undefined) {
        if (typeof profileId !== 'string' || !runtimeProfile) throw cliError('PROFILE_UNAVAILABLE');
        try { profile = await runtimeProfile(profileId); } catch { throw cliError('PROFILE_UNAVAILABLE'); }
        current(session);
        if (!profile || typeof profile.cwd !== 'string' || !path.isAbsolute(profile.cwd) || !profile.env || typeof profile.env !== 'object' || !profile.settings || typeof profile.settings !== 'object' || (profile.model !== undefined && !validModelId(profile.model))) throw cliError('PROFILE_UNAVAILABLE');
      }
      let cwd = profile?.cwd;
      if (!cwd) {
        await mkdir(applicationRoot, { recursive: true }); current(session);
        cwd = await mkdtemp(path.join(applicationRoot, 'metadata-')); session.ownedCwd = cwd;
        try { current(session); } catch (error) { await rm(cwd, { recursive: true, force: true }); throw error; }
      }
      let version;
      try {
        const packageInfo = JSON.parse(await readFile(path.resolve(path.dirname(launcherPath), '../package.json'), 'utf8'));
        if (typeof packageInfo.version === 'string' && /^\d+\.\d+\.\d+(?:[-+][\w.-]+)?$/.test(packageInfo.version)) version = packageInfo.version;
      } catch { /* No raw filesystem error or arbitrary package metadata escapes. */ }
      current(session);
      session.runtimeProfile=profile?structuredClone(profile):undefined;
      const { args, options } = childOptions(profile, cwd);
      try { session.child = spawnProcess(nodePath, [launcherPath, ...args], options); } catch { throw cliError('CLI_SPAWN_FAILED'); }
      session.child.once('close', () => { session.exited = true; });
      session.protocol = createMetadataProtocol({ child: session.child, epoch: session.epoch, onFatal: code => fail(session, code) });
      const initialized = await session.protocol.request({ subtype: 'initialize', hooks: {}, hasPrompt: false }, { timeoutMs: CONNECT_TIMEOUT_MS });
      const authPresent = !!initialized.account; delete initialized.account;
      const currentModel = validModelId(initialized.currentModelId) ? initialized.currentModelId : undefined;
      current(session);
      const models = sanitizeCatalog(await session.protocol.request({ subtype: 'get_available_models' })); current(session);
      view = { state: 'connected', epoch: session.epoch, models, authPresent, ...(version ? { version } : {}), ...(currentModel ? { currentModel } : {}) };
      return status();
    })();
    try { return await Promise.race([workflow, cancelled]); }
    catch (error) {
      let code = ['DISCONNECTED', 'PROFILE_UNAVAILABLE', 'CLI_SPAWN_FAILED', 'CONNECT_TIMEOUT', 'CONTROL_TIMEOUT', 'INVALID_FRAME', 'FRAME_TOO_LARGE', 'STDERR_LIMIT', 'CLI_REJECTED', 'CLI_EXITED', 'CLI_IO_ERROR', 'CLEANUP_FAILED'].includes(error?.code) ? error.code : 'CLI_CONNECT_FAILED';
      fail(session, code);
      try { await dispose(session, code); } catch { code = 'CLEANUP_FAILED'; }
      throw cliError(code);
    } finally { clearTimeout(timer); }
  }
  function operation(run) {
    const session = active;
    if (!session || view.state !== 'connected') return Promise.reject(cliError('NOT_CONNECTED'));
    const result = session.queue.then(async () => {
      current(session);
      if (view.state !== 'connected') throw cliError('NOT_CONNECTED');
      try { return await run(session); }
      catch (error) {
        let code = error?.code ?? 'CLI_CONTROL_FAILED';
        if (code !== 'UNKNOWN_MODEL' && code !== 'DISCONNECTED') {
          fail(session, code);
          try { await dispose(session, code); } catch { code = 'CLEANUP_FAILED'; }
        }
        throw cliError(code);
      }
    });
    session.queue = result.catch(() => {});
    return result;
  }
  function refreshModels() {
    return operation(async session => {
      const models = sanitizeCatalog(await session.protocol.request({ subtype: 'get_available_models' })); current(session);
      view = { ...view, models }; return status();
    });
  }
  function setModel(modelId) {
    return operation(async session => {
      if (!validModelId(modelId) || !view.models.some(model => model.id === modelId)) throw cliError('UNKNOWN_MODEL');
      const reply = await session.protocol.request({ subtype: 'set_model', session_id: METADATA_SESSION_ID, model: modelId }); current(session);
      if (reply.model !== modelId || reply.session_id !== METADATA_SESSION_ID) throw cliError('INVALID_ACK');
      view = { ...view, currentModel: modelId }; return status();
    });
  }
  function executionConfig(){
    if(!active||view.state!=='connected')throw cliError('NOT_CONNECTED');
    return structuredClone({model:view.currentModel,models:view.models,runtime:active.runtimeProfile});
  }
  return { status, connect, refreshModels, setModel, disconnect, executionConfig };
}
