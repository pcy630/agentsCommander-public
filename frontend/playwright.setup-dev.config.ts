import {defineConfig} from '@playwright/test';
import base from './playwright.config';

declare const process: {env: Record<string, string | undefined>};

const PORT = Number(process.env.E2E_SETUP_DEV_PORT ?? 4319);
const BASE_URL = `http://127.0.0.1:${PORT}`;
/** Real development React StrictMode double effects, against local source and isolated API doubles. */
export default defineConfig({...base,
 testMatch:'setup.spec.ts',
 metadata:{developmentStrictMode:true},
 outputDir:'test-results/setup-dev-artifacts',
 reporter:[['list'],['json',{outputFile:'test-results/setup-dev-results.json'}]],
 use:{...base.use,baseURL:BASE_URL},
 webServer:{command:`pnpm exec vite --host 127.0.0.1 --port ${PORT} --strictPort`,url:BASE_URL,reuseExistingServer:false,timeout:30000},
});
