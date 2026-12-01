import { randomUUID } from 'node:crypto';
import { TextDecoder } from 'node:util';
import { validModelId } from './catalog.mjs';

export const PROTOCOL_LINE_LIMIT = 2 * 1024 * 1024;
export const CONTROL_TIMEOUT_MS = 15_000;
export const CONNECT_TIMEOUT_MS = 45_000;
export const METADATA_SESSION_ID = 'metadata-controlled-session';
export function cliError(code) {
  return Object.assign(new Error(code), { code });
}

function allowedRequest(request) {
  if (!request || typeof request !== 'object') return false;
  const keys = Object.keys(request);
  if (request.subtype === 'initialize') return keys.every(key => ['subtype', 'hooks', 'hasPrompt'].includes(key)) && request.hasPrompt === false && request.hooks && Object.keys(request.hooks).length === 0;
  if (request.subtype === 'get_available_models') return keys.length === 1;
  return request.subtype === 'set_model' && keys.length === 3 && keys.every(key => ['subtype', 'session_id', 'model'].includes(key)) && request.session_id === METADATA_SESSION_ID && validModelId(request.model);
}

// Metadata controls only: there is intentionally no user-message or prompt transport.
export function createMetadataProtocol({ child, epoch, requestTimeoutMs = CONTROL_TIMEOUT_MS, onFatal = () => {} }) {
  const pending = new Map();
  const prefix = `${epoch}-${randomUUID()}`;
  let sequence = 0, closed = false, fragments = [], frameBytes = 0, stderrBytes = 0;
  const decoder = new TextDecoder('utf-8', { fatal: true });
  function close(code = 'DISCONNECTED') {
    if (closed) return;
    closed = true; fragments = []; frameBytes = 0;
    for (const waiter of pending.values()) { clearTimeout(waiter.timer); waiter.reject(cliError(code)); }
    pending.clear();
    child.stdout.off('data', onData); child.stderr.off('data', onStderr);
    // Keep stream error listeners until the process closes: destruction can emit EPIPE.
  }
  function fatal(code) {
    if (closed) return;
    close(code); onFatal(code);
  }
  function message(line) {
    if (line.length === 0 || (line.length === 1 && line[0] === 13)) return;
    let frame;
    try { frame = JSON.parse(decoder.decode(line)); } catch { return fatal('INVALID_FRAME'); }
    if (!frame || typeof frame !== 'object' || Array.isArray(frame)) return fatal('INVALID_FRAME');
    if (frame.type !== 'control_response') return;
    const envelope = frame.response;
    if (!envelope || typeof envelope.request_id !== 'string') return fatal('INVALID_FRAME');
    const waiter = pending.get(envelope.request_id);
    if (!waiter) return; // Mismatched, duplicate and late responses never change state.
    if (envelope.subtype === 'error') return fatal('CLI_REJECTED');
    if (envelope.subtype !== 'success' || !envelope.response || typeof envelope.response !== 'object' || Array.isArray(envelope.response)) return fatal('INVALID_FRAME');
    pending.delete(envelope.request_id); clearTimeout(waiter.timer); waiter.resolve(envelope.response);
  }
  function onData(chunk) {
    if (closed) return;
    const data = Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk);
    let start = 0;
    while (start < data.length && !closed) {
      const newline = data.indexOf(10, start);
      const end = newline < 0 ? data.length : newline;
      const piece = data.subarray(start, end);
      if (frameBytes + piece.length > PROTOCOL_LINE_LIMIT) return fatal('FRAME_TOO_LARGE');
      fragments.push(piece); frameBytes += piece.length;
      if (newline < 0) return;
      const line = Buffer.concat(fragments, frameBytes); fragments = []; frameBytes = 0;
      message(line); start = newline + 1;
    }
  }
  function onStderr(chunk) {
    stderrBytes += Buffer.byteLength(chunk);
    if (stderrBytes > PROTOCOL_LINE_LIMIT) fatal('STDERR_LIMIT');
  }
  child.stdout.on('data', onData); child.stderr.on('data', onStderr);
  child.on('error', () => fatal('CLI_SPAWN_FAILED'));
  child.on('close', () => fatal('CLI_EXITED'));
  child.stdin.on('error', () => fatal('CLI_IO_ERROR'));
  child.stdout.on('error', () => fatal('CLI_IO_ERROR'));
  child.stderr.on('error', () => fatal('CLI_IO_ERROR'));
  return {
    close,
    request(request, { timeoutMs = requestTimeoutMs } = {}) {
      if (!allowedRequest(request)) return Promise.reject(cliError('UNSUPPORTED_CONTROL'));
      if (closed) return Promise.reject(cliError('DISCONNECTED'));
      const requestId = `${prefix}-${++sequence}`;
      return new Promise((resolve, reject) => {
        const timer = setTimeout(() => fatal('CONTROL_TIMEOUT'), timeoutMs);
        pending.set(requestId, { resolve, reject, timer });
        try {
          child.stdin.write(JSON.stringify({ type: 'control_request', request_id: requestId, request }) + '\n', error => { if (error) fatal('CLI_IO_ERROR'); });
        } catch { fatal('CLI_IO_ERROR'); }
      });
    },
  };
}
