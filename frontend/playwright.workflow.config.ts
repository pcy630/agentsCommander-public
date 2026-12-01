import {defineConfig} from '@playwright/test';

declare const process: {env: Record<string, string | undefined>};

/**
 * FE-11 fixture-only browser entry. It is separate from the production console suite: this server serves
 * the preview build, contains no real API stub and never reaches a Host. Run `pnpm build:workflow-preview`
 * first (the package script `test:workflow` does).
 */
const PORT = Number(process.env.E2E_WORKFLOW_PORT ?? 4319);
const BASE_URL = `http://127.0.0.1:${PORT}`;

export default defineConfig({
    testDir: './e2e',
    testMatch: 'workflow-m1.spec.ts',
    fullyParallel: false,
    workers: 1,
    retries: 0,
    timeout: 90_000,
    expect: {timeout: 10_000},
    reporter: [
        ['list'],
        ['json', {outputFile: 'test-results/workflow/e2e-results.json'}],
    ],
    outputDir: 'test-results/workflow/artifacts',
    use: {
        baseURL: BASE_URL,
        headless: true,
        locale: 'zh-CN',
        screenshot: 'only-on-failure',
        trace: 'retain-on-failure',
        video: 'off',
    },
    projects: [{name: 'chromium', use: {browserName: 'chromium'}}],
    webServer: {
        command: 'node e2e/fixture-server.mjs',
        url: BASE_URL,
        reuseExistingServer: false,
        timeout: 30_000,
        env: {
            ...(process.env as Record<string, string>),
            E2E_DIST: 'dist-workflow-preview',
            E2E_INDEX: 'workflow-preview.html',
            E2E_PORT: String(PORT),
        },
        stdout: 'pipe',
        stderr: 'pipe',
    },
});
