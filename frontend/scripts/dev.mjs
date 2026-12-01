import { createServer } from 'vite';

// The console is one page against one server: there is no mock mode and no second local runtime to
// choose between. `/api` is proxied to the application (see vite.config.mjs), so what the browser
// renders is always the server's own projection.
const server = await createServer();
await server.listen();
server.printUrls();
process.once('SIGINT', () => void server.close());
process.once('SIGTERM', () => void server.close());
