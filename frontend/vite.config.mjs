import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';
import { thirdPartyNotices } from './tools/third-party-notices.mjs';

// `pnpm dev` serves the console and proxies `/api` to the application, so the page talks to exactly
// one origin in development and in production alike.
const application = `http://127.0.0.1:${process.env.AGENTSMASTER_PORT || 8080}`;
export default defineConfig({
    plugins: [react(), thirdPartyNotices()],
    server: {
        host: '127.0.0.1',
        port: Number(process.env.PREVIEW_PORT || 5173),
        strictPort: true,
        proxy: { '/api': { target: application, changeOrigin: false } },
    },
});
