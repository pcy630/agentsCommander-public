import { spawn } from 'node:child_process';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const helper = fileURLToPath(new URL('./dpapi.ps1', import.meta.url));
const failure = () => Object.assign(new Error('Local credential encryption failed'), { code: 'DPAPI_ERROR' });
function run(action, input) {
  if (process.platform !== 'win32') return Promise.reject(failure());
  return new Promise((resolve, reject) => {
    let output = '';
    let settled = false;
    let timer;
    const finish = (error, result) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      output = '';
      error ? reject(error) : resolve(result);
    };
    const executable = path.join(process.env.SystemRoot || 'C:/Windows', 'System32/WindowsPowerShell/v1.0/powershell.exe');
    const child = spawn(executable, ['-NoLogo', '-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-File', helper, action], { shell: false, windowsHide: true, stdio: ['pipe', 'pipe', 'pipe'] });
    timer = setTimeout(() => { child.kill(); finish(failure()); }, 15_000);
    child.on('error', () => finish(failure()));
    child.stdin.on('error', () => finish(failure()));
    child.stderr.resume(); // Native errors are never surfaced or recorded.
    child.stdout.setEncoding('utf8');
    child.stdout.on('data', (chunk) => {
      output += chunk;
      if (output.length > 65_536) { child.kill(); finish(failure()); }
    });
    child.on('close', (code) => {
      if (code !== 0 || !/^[A-Za-z0-9+/]+={0,2}$/.test(output) || output.length % 4 !== 0) return finish(failure());
      finish(null, action === 'protect' ? output : Buffer.from(output, 'base64').toString('utf8'));
    });
    child.stdin.end(input);
  });
}

export const protect = (secret) => run('protect', Buffer.from(secret, 'utf8').toString('base64'));
export const unprotect = (blob) => run('unprotect', blob);
