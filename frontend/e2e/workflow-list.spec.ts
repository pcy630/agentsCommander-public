import {expect, test, type Page, type Route} from '@playwright/test';
import type {WorkflowListItem} from '../src/api/workflow-list';
import {API_FIXTURES, PROJECT_IDS} from './fixtures';
import {capabilities, eventPage, snapshotPage1, workflow, WORKFLOW_IDS} from './workflow.fixture';

const [projectId, otherProject] = PROJECT_IDS;
const base = `/projects/${projectId}/workflows`;
const api = `/api${base}`;
const makeItem = (n: number, title: string | null, day: number): WorkflowListItem => ({
    workflowId: `00000000-0000-4000-8000-${String(n).padStart(12, '0')}`, title,
    lifecycle: 'DRAFT', pinned: false, createdAt: `2026-11-${day}T00:00:00Z`,
});
const first = makeItem(201, '最新草稿', 30);
const second = makeItem(202, '需要置顶的旧草稿', 29);
const unnamed = makeItem(203, null, 28);
const recycled = makeItem(204, '已移入回收站的草稿', 27);
const other = makeItem(205, '另一项目草稿', 26);

async function host(page: Page) {
    let active = [first, second, unnamed];
    let trash = [recycled];
    let holdRead = false;
    let heldRead: {route: Route; items: WorkflowListItem[]} | null = null;
    let holdPin = false;
    let heldPin: {route: Route; item: WorkflowListItem} | null = null;
    let refuseDelete = false;
    let failNextList = false;
    const writes: {method: string; path: string; csrf?: string; body: unknown}[] = [];

    await page.route('**/api/**', async route => {
        const request = route.request();
        const url = new URL(request.url());
        const path = url.pathname;
        const method = request.method();
        if (path === '/api/auth/session') return route.fulfill({json: API_FIXTURES.session});
        if (path === '/api/setup/status') return route.fulfill({json: {initialized: true}});
        if (path === '/api/workflow-capabilities') return route.fulfill({json: {schemaVersion: 1,
            hostId: WORKFLOW_IDS.hostId, supportedProtocolVersions: [1],
            capabilities: [{...capabilities.unavailable, name: 'WORKFLOW_COMMAND_WRITE'}]}});
        if (path === `/api/projects/${otherProject}/workflows`) return route.fulfill({json: {items: [other]}});
        if (path === api) {
            if (url.searchParams.get('view') === 'trash') return route.fulfill({json: {items: trash}});
            if (failNextList) {
                failNextList = false;
                return route.fulfill({status: 503, json: {code: 'UNAVAILABLE'}});
            }
            if (holdRead) {
                holdRead = false;
                heldRead = {route, items: structuredClone(active)};
                return;
            }
            return route.fulfill({json: {items: active}});
        }

        const [id, action] = path.slice(api.length + 1).split('/');
        const row = active.find(item => item.workflowId === id);
        if (row && method === 'GET' && action === 'snapshot') return route.fulfill({json: {
            ...snapshotPage1, workflowId: id, complete: true, nextCursor: null,
            expiresAt: '2099-01-01T00:00:00Z',
            items: [{kind: 'WORKFLOW', value: {...workflow, projectId, workflowId: id,
                lifecycle: 'DRAFT', phase: 'PREPARATION', activeCount: 0, allowedActions: []}}],
        }});
        if (row && method === 'GET' && action === 'events') return route.fulfill({json: {
            ...eventPage, workflowId: id, afterSeq: url.searchParams.get('afterSeq'),
            complete: true, nextCursor: null, events: [], expiresAt: '2099-01-01T00:00:00Z',
        }});
        if (method !== 'GET') writes.push({method, path, body: request.postDataJSON(), csrf: request.headers()['x-csrf-token']});
        if (row && method === 'PUT' && action === 'pin') {
            const updated = {...row, pinned: request.postDataJSON().pinned};
            active = active.map(item => item === row ? updated : item)
                .sort((a, b) => Number(b.pinned) - Number(a.pinned) || b.createdAt.localeCompare(a.createdAt));
            if (holdPin) {
                holdPin = false;
                heldPin = {route, item: updated};
                return;
            }
            return route.fulfill({json: updated});
        }
        if (row && method === 'DELETE') {
            if (refuseDelete) return route.fulfill({status: 409, json: {code: 'STATE_CONFLICT'}});
            active = active.filter(item => item !== row);
            trash = [row, ...trash];
            return route.fulfill({status: 204});
        }
        const stored = trash.find(item => item.workflowId === id);
        if (stored && method === 'POST' && action === 'restore') {
            active = [...active, stored].sort((a, b) => b.createdAt.localeCompare(a.createdAt));
            trash = trash.filter(item => item !== stored);
            return route.fulfill({json: stored});
        }
        return route.fulfill({status: 404, json: {code: 'NOT_FOUND'}});
    });

    return {
        writes,
        refuse: (value: boolean) => { refuseDelete = value; },
        failList: () => { failNextList = true; },
        holdRead: () => { holdRead = true; },
        readHeld: () => Boolean(heldRead),
        releaseRead: async () => {
            if (heldRead) await heldRead.route.fulfill({json: {items: heldRead.items}}).catch(() => {});
        },
        holdPin: () => { holdPin = true; },
        pinHeld: () => Boolean(heldPin),
        releasePin: async () => {
            if (heldPin) await heldPin.route.fulfill({json: heldPin.item}).catch(() => {});
        },
    };
}

const heading = (page: Page) => page.getByRole('heading', {level: 1});
const list = (page: Page) => page.getByRole('navigation', {name: '项目工作流列表'});
const link = (page: Page, item: WorkflowListItem) =>
    list(page).getByRole('link', {name: item.title ?? '未命名工作流', exact: true});
const more = (page: Page, item: WorkflowListItem) =>
    list(page).getByRole('button', {name: `${item.title} 的操作`, exact: true});
const confirm = (page: Page) => page.getByRole('dialog', {name: '移入回收站', exact: true});

async function remove(page: Page, item: WorkflowListItem) {
    await more(page, item).press('Enter');
    await page.getByRole('option', {name: '移入回收站'}).click();
}

test('the project list remains beside named details; pin toggles persist and selected route survives reload', async ({page}) => {
    const apiHost = await host(page);
    await page.goto(base);
    await expect(list(page).getByRole('link', {name: '最新草稿'})).toBeVisible();
    await expect(page.getByText('选择工作流以查看详情。')).toBeVisible();
    await expect(link(page, unnamed)).toBeVisible();
    await link(page, first).press('Enter');
    await expect(heading(page)).toHaveText(first.title!);
    await expect(heading(page)).toBeFocused();
    await expect(link(page, first)).toHaveAttribute('aria-current', 'page');
    await more(page, second).press('Enter');
    await page.getByRole('listbox').press('Enter');
    await expect(list(page).locator('li').first()).toContainText(second.title!);
    await expect(link(page, second)).toHaveAccessibleDescription('已置顶');
    await expect(more(page, second)).toBeFocused();
    await expect(heading(page)).toHaveText(first.title!);
    await page.reload();
    await expect(heading(page)).toHaveText(first.title!);
    await expect(list(page).locator('li').first()).toContainText(second.title!);
    await more(page, second).press('Enter');
    await page.getByRole('option', {name: '取消置顶'}).click();
    await expect(list(page).locator('li').first()).toContainText(first.title!);
    await expect(link(page, second)).not.toHaveAttribute('aria-describedby');
    expect(apiHost.writes).toEqual([true, false].map(pinned => ({method: 'PUT', path: `${api}/${second.workflowId}/pin`,
        body: {pinned}, csrf: API_FIXTURES.session.csrfToken})));
});

test('cancel, conflict, late active read, deletion, stale deep link, and restoration keep the correct rows', async ({page}) => {
    const apiHost = await host(page);
    await page.goto(`${base}/${first.workflowId}`);
    await expect(link(page, first)).toBeVisible();
    await remove(page, first);
    await expect(confirm(page).getByRole('button', {name: '取消'})).toBeFocused();
    await page.keyboard.press('Escape');
    await expect(confirm(page)).toHaveCount(0);
    await expect(more(page, first)).toBeFocused();
    expect(apiHost.writes).toHaveLength(0);

    apiHost.refuse(true);
    await remove(page, first);
    await confirm(page).getByRole('button', {name: '移入回收站'}).click();
    await expect(page.getByRole('alert').filter({hasText: '运行中或待执行'})).toBeVisible();
    await expect(link(page, first)).toHaveAttribute('aria-current', 'page');
    apiHost.refuse(false);

    apiHost.holdRead();
    await page.evaluate(() => window.dispatchEvent(new Event('focus')));
    await expect.poll(apiHost.readHeld).toBe(true);
    await remove(page, first);
    await confirm(page).getByRole('button', {name: '移入回收站'}).click();
    await expect(page).toHaveURL(new RegExp(`${base}$`));
    await expect(link(page, second)).toBeFocused();
    await apiHost.releaseRead();
    await expect(link(page, first)).toHaveCount(0);
    expect(apiHost.writes.at(-1)).toMatchObject({method: 'DELETE', path: `${api}/${first.workflowId}`, csrf: API_FIXTURES.session.csrfToken});
    await page.goto(`${base}/${first.workflowId}`);
    await expect(page.getByRole('alert').filter({hasText: '找不到此工作流'})).toBeVisible();
    await expect(page.getByRole('region', {name: '工作流操作'})).toHaveCount(0);
    await list(page).getByRole('button', {name: '工作流回收站'}).click();
    const dialog = page.getByRole('dialog', {name: '工作流回收站'});
    await dialog.getByRole('button', {name: `恢复「${first.title}」`}).click();
    await expect(dialog.getByRole('status')).toContainText('已恢复');
    await expect(dialog.getByRole('button', {name: `恢复「${recycled.title}」`})).toBeFocused();
    expect(apiHost.writes.at(-1)).toMatchObject({method: 'POST', path: `${api}/${first.workflowId}/restore`, csrf: API_FIXTURES.session.csrfToken});
    await page.keyboard.press('Escape');
    await expect(dialog).toHaveCount(0);
    await expect(link(page, first)).toHaveAttribute('aria-current', 'page');
    await expect(page.locator('.wf-summary')).toBeVisible();
});

test('initial read failure can retry and a write finishing after switching projects does not leak old state', async ({page}) => {
    const apiHost = await host(page);
    apiHost.failList();
    await page.goto(base);
    await expect(list(page).getByRole('alert')).toContainText('工作流列表加载失败');
    await list(page).getByRole('button', {name: '重试'}).click();
    await expect(link(page, first)).toBeVisible();
    apiHost.holdPin();
    await more(page, second).press('Enter');
    await page.getByRole('option', {name: '置顶', exact: true}).click();
    await expect.poll(apiHost.pinHeld).toBe(true);
    await page.evaluate(path => {
        history.pushState(null, '', path);
        window.dispatchEvent(new PopStateEvent('popstate'));
    }, `/projects/${otherProject}/workflows`);
    await expect(link(page, other)).toBeVisible();
    await apiHost.releasePin();
    await expect(link(page, second)).toHaveCount(0);
    await expect(page.getByText(`已置顶「${second.title}」。`)).toHaveCount(0);
    await page.goBack();
    await expect(link(page, second)).toHaveAccessibleDescription('已置顶');
});

for (const width of [320, 360]) {
    test.describe(`mobile ${width}px with touch`, () => {
        test.use({viewport: {width, height: 800}, isMobile: true, hasTouch: true});

        test('the header fits on one line and detail and draft return focus to the list', async ({page}) => {
            const apiHost = await host(page);
            await page.goto(base);
            await expect(list(page)).toBeVisible();
            const header = list(page).locator('header');
            const title = header.getByRole('heading', {name: '工作流', exact: true});
            const controls = header.locator('a, button');
            await expect(controls).toHaveCount(3);
            const titleGeometry = await title.evaluate(element => {
                const heading = element.getBoundingClientRect();
                const text = document.createRange();
                text.selectNodeContents(element);
                const lineTops = [...text.getClientRects()].filter(rect => rect.width > 0).map(rect => rect.top);
                return {width: heading.width, centerY: heading.top + heading.height / 2,
                    textWidth: text.getBoundingClientRect().width, lines: new Set(lineTops).size};
            });
            expect(titleGeometry.lines).toBe(1);
            expect(titleGeometry.textWidth).toBeGreaterThan(0);
            expect(titleGeometry.width).toBeGreaterThanOrEqual(titleGeometry.textWidth);

            const controlGeometry = await controls.evaluateAll(elements => elements.map(element => {
                const bounds = element.getBoundingClientRect();
                return {centerY: bounds.top + bounds.height / 2, width: bounds.width, height: bounds.height};
            }));
            for (const control of controlGeometry) {
                expect(control.width).toBeGreaterThanOrEqual(44);
                expect(control.height).toBeGreaterThanOrEqual(44);
                expect(Math.abs(control.centerY - titleGeometry.centerY)).toBeLessThan(2);
            }
            const viewport = () => page.evaluate(() => ({
                documentWidth: document.documentElement.scrollWidth, bodyWidth: document.body.scrollWidth,
            }));
            expect(await viewport()).toEqual({documentWidth: width, bodyWidth: width});

            await link(page, first).tap();
            await expect(heading(page)).toHaveText(first.title!);
            await expect(list(page)).toBeHidden();
            expect(await viewport()).toEqual({documentWidth: width, bodyWidth: width});
            const back = page.getByRole('link', {name: '返回列表'});
            await back.tap();
            await expect(link(page, first)).toBeFocused();
            const add = list(page).getByRole('button', {name: '新建工作流'});
            await add.tap();
            await expect(page.getByLabel('标题', {exact: true})).toBeFocused();
            expect(await viewport()).toEqual({documentWidth: width, bodyWidth: width});
            await back.tap();
            await expect(add).toBeFocused();
            expect(apiHost.writes).toHaveLength(0);
        });
    });
}
