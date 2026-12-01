/**
 * The only server the browser acceptance suite is allowed to talk to.
 *
 * <p>It serves the production build in `frontend/dist` and nothing else: no application code, no
 * database, no credentials, no route that could reach a real deployment. `/api/**` is answered by the
 * in-page fetch stub (`e2e/api-stub.ts`); if a request ever escapes that stub it lands here and gets a
 * 503 that names itself, so "the fixture missed an endpoint" fails loudly instead of quietly reading
 * whatever this process happens to have.
 *
 * <p>Binding: 127.0.0.1 only, one port from `E2E_PORT` (default 4318). A missing build is a startup
 * error, not an empty page that fails every assertion for the wrong reason.
 */
import {createServer} from 'node:http';
import {readFile, stat} from 'node:fs/promises';
import {dirname, extname, join, normalize, resolve, sep} from 'node:path';
import {fileURLToPath} from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
const FRONTEND = resolve(HERE, '..');
const DIST = resolve(FRONTEND, process.env.E2E_DIST ?? 'dist');
const INDEX = join(DIST, process.env.E2E_INDEX ?? 'index.html');
const HOST = '127.0.0.1';
const PORT = Number(process.env.E2E_PORT ?? 4318);

/** What `index.html` and the bundle can legitimately ask for. */
const MIME = {
    '.css': 'text/css; charset=utf-8',
    '.html': 'text/html; charset=utf-8',
    '.ico': 'image/x-icon',
    '.js': 'text/javascript; charset=utf-8',
    '.json': 'application/json; charset=utf-8',
    '.map': 'application/json; charset=utf-8',
    '.png': 'image/png',
    '.svg': 'image/svg+xml',
    '.webp': 'image/webp',
    '.woff2': 'font/woff2',
};

const root = DIST.endsWith(sep) ? DIST : DIST + sep;

/** Resolves a request path to a file under `dist`, or null when it leaves the build directory. */
function fileFor(pathname) {
    const candidate = normalize(join(DIST, pathname));
    if (candidate !== DIST && !candidate.startsWith(root)) return null;
    return candidate;
}

async function isFile(path) {
    try {
        return (await stat(path)).isFile();
    } catch {
        return false;
    }
}

async function sendFile(res, file) {
    const body = await readFile(file);
    res.writeHead(200, {
        'Content-Type': MIME[extname(file).toLowerCase()] ?? 'application/octet-stream',
        'Cache-Control': 'no-store',
    });
    res.end(body);
}

const server = createServer(async (req, res) => {
    if (!req.url) {
        res.writeHead(400).end('bad request');
        return;
    }
    let pathname;
    try {
        pathname = decodeURIComponent(new URL(req.url, `http://${HOST}:${PORT}`).pathname);
    } catch {
        res.writeHead(400).end('bad url');
        return;
    }

    // The suite stubs every API call in the page. Anything arriving here is a fixture gap, and a 200
    // would hide it behind plausible data.
    if (pathname.startsWith('/api/')) {
        res.writeHead(503, {'Content-Type': 'application/json; charset=utf-8'});
        res.end(JSON.stringify({
            code: 'E2E_FIXTURE_API_NOT_STUBBED',
            message: `${req.method ?? 'GET'} ${pathname} reached the static fixture server; the browser stub did not answer it`,
            retryable: false,
        }));
        console.error(`[fixture-server] API request escaped the browser stub: ${req.method ?? 'GET'} ${pathname}`);
        return;
    }

    // Chromium asks every page for /favicon.ico; a 404 would show up as a console error and pollute
    // the "no page errors" assertion for a file the console does not ship.
    if (pathname === '/favicon.ico') {
        res.writeHead(204).end();
        return;
    }

    try {
        const candidate = fileFor(pathname);
        if (!candidate) {
            res.writeHead(403).end('forbidden');
            return;
        }
        if (await isFile(candidate)) {
            await sendFile(res, candidate);
            return;
        }
        // A missing bundle asset means `dist` is stale or half-built: report it instead of answering
        // index.html and letting the page fail with a syntax error.
        if (pathname.startsWith('/assets/') || extname(pathname)) {
            res.writeHead(404).end(`not found: ${pathname}`);
            return;
        }
        // Everything else is the single-page app's own route.
        await sendFile(res, INDEX);
    } catch (cause) {
        res.writeHead(500).end(String(cause));
    }
});

const index = INDEX;
if (!(await isFile(index))) {
    console.error(`[fixture-server] ${index} is missing. Run the build (the test script does it first).`);
    process.exit(1);
}

server.on('error', cause => {
    console.error(`[fixture-server] cannot listen on ${HOST}:${PORT}: ${cause.message}`);
    process.exit(1);
});

server.listen(PORT, HOST, () => {
    console.log(`[fixture-server] serving ${DIST} at http://${HOST}:${PORT}`);
});

/** Playwright stops the web server by killing it; close the listener so the port is free at once. */
function stop() {
    server.close(() => process.exit(0));
    setTimeout(() => process.exit(0), 2000).unref();
}
process.on('SIGINT', stop);
process.on('SIGTERM', stop);
