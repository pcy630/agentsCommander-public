import {defineConfig} from 'vite';
import react from '@vitejs/plugin-react';
import {resolve} from 'node:path';
import {fileURLToPath} from 'node:url';

/** Separate entry for the FE-11 read-only fixture. The production App is not changed or routed. */
const root = fileURLToPath(new URL('.', import.meta.url));
export default defineConfig({
    root,
    plugins: [react()],
    build: {
        outDir: 'dist-workflow-preview',
        emptyOutDir: true,
        rollupOptions: {input: resolve(root, 'workflow-preview.html')},
    },
});
