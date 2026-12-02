import {expect, test, type Page} from '@playwright/test';
import {workflowCommandDigestSync, type WorkflowCommand, type WorkflowCommandReceipt} from '../src/api/workflow';
import {API_FIXTURES, PROJECT_IDS} from './fixtures';
import {capabilities, eventPage, receipt, snapshotPage1, workflow, WORKFLOW_IDS} from './workflow.fixture';

const [projectId, otherProject] = PROJECT_IDS;
const existingTitle = '已有工作流';
const projectPath = `/projects/${projectId}/workflows`;
const csrf = API_FIXTURES.session.csrfToken;
type Create = Extract<WorkflowCommand, {type: 'CREATE_WORKFLOW'}>;
type Submission = {path: string; body: Create; csrf?: string};

async function host(page: Page, mode: 'normal' | 'lost' | 'mismatch' | 'hold' | 'disabled' = 'normal') {
    const posts: Submission[] = [];
    const reads: string[] = [];
    let saved: WorkflowCommandReceipt | undefined;
    let savedTitle: string | undefined;
    const receiptVisible = mode !== 'mismatch' && mode !== 'lost';
    let release = () => {};
    const gate = new Promise<void>(resolve => { release = resolve; });

    await page.route('**/api/**', async route => {
        const request = route.request();
        const {pathname, searchParams} = new URL(request.url());
        if (pathname === '/api/auth/session') return route.fulfill({json: API_FIXTURES.session});
        if (pathname === '/api/setup/status') return route.fulfill({json: {initialized: true}});
        if (pathname === '/api/setup/result') return route.fulfill({status: 404, json: {code: 'NOT_FOUND'}});
        if (pathname === '/api/projects') return route.fulfill({json: API_FIXTURES.projects});
        if (pathname === '/api/providers') return route.fulfill({json: {providers: API_FIXTURES.providers}});
        if (pathname === '/api/queue') return route.fulfill({json: API_FIXTURES.queue});
        if (pathname === '/api/attachment-policy') return route.fulfill({json: API_FIXTURES.attachmentPolicy});
        if (/\/conversations$/.test(pathname)) return route.fulfill({json: []});
        if (pathname === '/api/workflow-capabilities') return route.fulfill({json: {
            schemaVersion: 1, hostId: WORKFLOW_IDS.hostId, supportedProtocolVersions: [1],
            capabilities: [{...capabilities.unavailable, name: 'WORKFLOW_COMMAND_WRITE', featureEnabled: mode !== 'disabled'}],
        }});

        if (pathname === `/api${projectPath}`) {
            const draft = {lifecycle: 'DRAFT', pinned: false, createdAt: '2026-11-30T00:00:00Z'};
            return route.fulfill({json: {items: [
                ...(saved ? [{...draft, workflowId: saved.workflowId, title: savedTitle}] : []),
                {...draft, workflowId: WORKFLOW_IDS.workflowId, title: existingTitle},
            ]}});
        }
        if (pathname === `/api/projects/${otherProject}/workflows`) return route.fulfill({json: {items: []}});

        const match = /^\/api\/projects\/([^/]+)\/workflows\/([^/]+)\/(commands|snapshot|events)(?:\/([^/]+))?$/.exec(pathname);
        if (!match) return route.fulfill({status: 404, json: {code: 'NOT_FOUND'}});
        const [, project, id, resource, commandId] = match;
        if (resource === 'commands' && request.method() === 'POST') {
            const body = request.postDataJSON() as Create;
            posts.push({path: pathname, body, csrf: request.headers()['x-csrf-token']});
            savedTitle = body.payload.title;
            saved = {...receipt, projectId: project, workflowId: id, commandId: body.commandId,
                payloadDigest: workflowCommandDigestSync(body), entityRevision: '0', workflowSeq: '1',
                receiptUrl: `${pathname}/${body.commandId}`};
            if (mode === 'hold') await gate;
            if (mode === 'lost' && posts.length === 1) return route.abort('failed');
            if (mode === 'mismatch' && posts.length === 1) {
                return route.fulfill({status: 202, json: {...saved, workflowId: WORKFLOW_IDS.workflowId}});
            }
            return route.fulfill({status: 202, json: saved}).catch(() => { /* Originating page may cancel the request. */ });
        }
        if (resource === 'commands') {
            reads.push(pathname);
            if (receiptVisible && saved?.receiptUrl === pathname && saved.commandId === commandId) {
                return route.fulfill({json: saved});
            }
            return route.fulfill({status: 404, json: {code: 'NOT_FOUND'}});
        }
        if (resource === 'snapshot') return route.fulfill({json: {...snapshotPage1, workflowId: id,
            appliedWorkflowSeq: '1', complete: true, nextCursor: null, expiresAt: '2099-01-01T00:00:00Z',
            items: [{kind: 'WORKFLOW', value: {...workflow, projectId: project, workflowId: id,
                lifecycle: 'DRAFT', phase: 'PREPARATION', entityRevision: '0', activeCount: 0, allowedActions: []}}],
        }});
        return route.fulfill({json: {...eventPage, workflowId: id, afterSeq: searchParams.get('afterSeq') ?? '1',
            complete: true, nextCursor: null, events: [], expiresAt: '2099-01-01T00:00:00Z'}});
    });
    return {posts, reads, release, saved: () => saved};
}

const create = (page: Page) => page.getByRole('region', {name: '新建工作流'})
    .getByRole('button', {name: '新建工作流', exact: true});
const newDraft = (page: Page) => page.getByRole('navigation', {name: '项目工作流列表'})
    .getByRole('button', {name: '新建工作流', exact: true});

async function fillDraft(page: Page, title = '发布前验证') {
    await page.getByLabel('标题', {exact: true}).fill(title);
    await page.getByLabel('目标与授权范围').fill('整理验收清单');
}

test('the sidebar link opens a keyboard-accessible draft form under unverified execution qualification', async ({page}) => {
    const backend = await host(page);
    await page.goto('/');
    const entry = page.getByRole('link', {name: '打开工作流', exact: true});
    await expect(entry).toHaveAttribute('href', projectPath);
    await expect(entry).toHaveCSS('text-decoration-line', 'none');
    await entry.press('Enter');
    await expect(page.getByRole('heading', {name: '工作流', exact: true})).toBeFocused();
    await expect(page.getByLabel('标题', {exact: true})).toHaveCount(0);
    await newDraft(page).press('Enter');
    await expect(page.getByLabel('标题', {exact: true})).toBeFocused();
    await expect(create(page)).toBeDisabled();
    await fillDraft(page, '  ');
    await expect(create(page)).toBeDisabled();
    await page.getByLabel('标题', {exact: true}).fill('发布前验证');
    const calls = page.getByLabel('调用次数');
    const wall = page.getByLabel('用时（秒）');
    const bytes = page.getByLabel('产物大小（字节）');
    await calls.fill('2147483648');
    await expect(create(page)).toBeDisabled();
    await calls.fill('10001');
    await wall.fill('9007199254740992');
    await expect(create(page)).toBeDisabled();
    await wall.fill('9007199254740991');
    await bytes.fill('9223372036854775808');
    await expect(create(page)).toBeDisabled();
    await bytes.fill('9223372036854775807');
    await expect(create(page)).toBeEnabled();
    await create(page).evaluate(node => {
        const form = (node as HTMLButtonElement).form!;
        form.requestSubmit();
        form.requestSubmit();
    });
    await expect(page.getByText('草稿（DRAFT）', {exact: false})).toBeVisible();
    expect(backend.posts).toHaveLength(1);
    const [{body, path, csrf: supplied}] = backend.posts;
    expect(supplied).toBe(csrf);
    expect(body).toMatchObject({schemaVersion: 1, expectedEntityRevision: '0', type: 'CREATE_WORKFLOW',
        payload: {projectId, title: '发布前验证', authorization: {approvedScope: '整理验收清单', maxCalls: 10001,
            maxAttempts: 5, maxWallSeconds: Number.MAX_SAFE_INTEGER, maxTasks: 5, maxArtifactBytes: '9223372036854775807',
            maxContextTokens: null, maxCost: null, currency: null}}});
    const {goalLineageId, authorizationGrantId, budgetScopeId} = body.payload.authorization;
    const workflowId = path.split('/').at(-2)!;
    const keys = [workflowId, body.commandId, goalLineageId, authorizationGrantId, budgetScopeId];
    expect(new Set(keys).size).toBe(keys.length);
    keys.forEach(key => expect(key).toMatch(/^[0-9a-f-]{36}$/));
    await expect(page).toHaveURL(new RegExp(`${projectPath}/${workflowId}$`));
    const row = page.getByRole('link', {name: '发布前验证'});
    await expect(row).toHaveAttribute('aria-current', 'page');
    await expect(page.getByRole('heading', {level: 1})).toHaveText('发布前验证');
    await page.getByRole('link', {name: '返回列表'}).click();
    await row.click();
    await expect(page).toHaveURL(new RegExp(`${projectPath}/${workflowId}$`));
});

for (const mode of ['lost', 'mismatch'] as const) {
    test(`${mode} response survives reload and a 404 check; replay uses the original body and route`, async ({page}) => {
        const backend = await host(page, mode);
        await page.setViewportSize({width: 320, height: 800});
        await page.goto(projectPath);
        await newDraft(page).click();
        await fillDraft(page);
        expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(320);
        await create(page).click();
        await expect(page.getByRole('alert')).toContainText('尚未收到有效的 Host 回执');
        await expect(page).toHaveURL(new RegExp(`${projectPath}\\?create=1$`));
        await page.reload();
        await expect(page.getByText('本次草稿：发布前验证')).toBeVisible();
        await page.getByRole('button', {name: '核对回执'}).click();
        await expect(page.getByRole('alert')).toContainText('已保留');
        await expect(page).toHaveURL(new RegExp(`${projectPath}\\?create=1$`));
        expect(backend.reads).toEqual([backend.saved()!.receiptUrl]);
        expect(backend.posts).toHaveLength(1);
        await page.getByRole('button', {name: '重试原提交'}).click();
        await expect(page.getByText('草稿（DRAFT）', {exact: false})).toBeVisible();
        expect(backend.posts).toHaveLength(2);
        expect(backend.posts[1]).toEqual(backend.posts[0]);
    });
}

test('a late receipt from another project does not navigate; returning can reconcile the original command', async ({page}) => {
    const backend = await host(page, 'hold');
    await page.goto(projectPath);
    await newDraft(page).click();
    await fillDraft(page);
    await create(page).click();
    await expect.poll(() => backend.posts.length).toBe(1);
    await page.evaluate(path => {
        history.pushState(null, '', path);
        window.dispatchEvent(new PopStateEvent('popstate'));
    }, `/projects/${otherProject}/workflows`);
    await expect(page.getByLabel('标题', {exact: true})).toHaveCount(0);
    backend.release();
    await expect(page).toHaveURL(new RegExp(`/projects/${otherProject}/workflows$`));
    await page.goBack();
    await page.getByRole('button', {name: '核对回执'}).click();
    await expect(page.getByText('草稿（DRAFT）', {exact: false})).toBeVisible();
    expect(backend.posts).toHaveLength(1);
});

test('a Host with writes disabled still lets the user open a workflow from the list', async ({page}) => {
    const backend = await host(page, 'disabled');
    await page.goto(projectPath);
    await newDraft(page).click();
    await fillDraft(page);
    await expect(page.getByText('此 Host 尚未启用工作流写入。')).toBeVisible();
    await expect(create(page)).toBeDisabled();
    await page.getByRole('link', {name: existingTitle}).click();
    await expect(page).toHaveURL(new RegExp(WORKFLOW_IDS.workflowId + '$'));
    expect(backend.posts).toHaveLength(0);
});
