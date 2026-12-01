import {defineConfig} from '@playwright/test';

// This workspace has no `@types/node` (tsconfig only covers `src/**`), and the config needs exactly one
// Node global. Declaring it here keeps `tsc` clean on the e2e tree without adding a dependency for it.
declare const process: {env: Record<string, string | undefined>};

/**
 * Browser acceptance for the production usability fixes (task T8).
 *
 * <p>One worker and no retries on purpose: the value of this suite is that a red run means a real
 * layout/interaction regression, so a flaky retry would hide exactly what it is for. It talks to one
 * process only — `e2e/fixture-server.mjs` on loopback serving `frontend/dist` — and the REST surface is
 * answered by an in-page stub (`e2e/api-stub.ts`). No deployment, no credentials, no production host.
 *
 * <p>`PW_CHANNEL=msedge` runs the same suite against the system Edge install (a local fallback); the
 * default is the pinned Playwright chromium. `/api/**` never reaches the fixture server: the stub is
 * installed before the application's modules load.
 */
const PORT = Number(process.env.E2E_PORT ?? 4318);
const BASE_URL = `http://127.0.0.1:${PORT}`;
const channel = process.env.PW_CHANNEL;

export default defineConfig({
    testDir: './e2e',
    testIgnore: '**/workflow-m1.spec.ts',
    // One browser, one page at a time: geometry assertions must not compete for CPU with a parallel
    // viewport, and the fixture data is shared by every spec.
    fullyParallel: false,
    workers: 1,
    retries: 0,
    forbidOnly: Boolean(process.env.CI),
    timeout: 90_000,
    expect: {timeout: 10_000},
    reporter: [
        ['list'],
        // Machine-readable result of the whole run: per-test status plus the measurements recorded as
        // annotations, written under the gitignored test-results directory.
        ['json', {outputFile: 'test-results/e2e-results.json'}],
    ],
    outputDir: 'test-results/artifacts',
    use: {
        baseURL: BASE_URL,
        headless: true,
        locale: 'zh-CN',
        // A failed viewport keeps its screenshot and trace under test-results/ for the report.
        screenshot: 'only-on-failure',
        trace: 'retain-on-failure',
        video: 'off',
    },
    projects: [
        {
            name: 'chromium',
            use: {
                browserName: 'chromium',
                ...(channel ? {channel} : {}),
            },
        },
    ],
    webServer: {
        // The `test:e2e` script builds first; this only starts the static fixture.
        command: 'node e2e/fixture-server.mjs',
        url: BASE_URL,
        reuseExistingServer: false,
        timeout: 30_000,
        env: {...(process.env as Record<string, string>), E2E_PORT: String(PORT)},
        stdout: 'pipe',
        stderr: 'pipe',
    },
});
