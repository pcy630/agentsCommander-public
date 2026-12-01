import {expect, test, type Page} from '@playwright/test';
import {readFile} from 'node:fs/promises';
import {installApiStub} from './api-stub';
import {API_FIXTURES} from './fixtures';

// Stored ZIP with two files, each containing the hand-checked bytes 00 ff 0d 0a.
const ZIP_BASE64 = 'UEsDBBQAAAgAAAAAIVyifKfKBAAAAAQAAAAKAAAA5paH5Lu2LmJpbgD/DQpQSwMEFAAAAAAAAAAhXKJ8p8oEAAAABAAAABMAAABoaWRkZW4vLmlnbm9yZWQuYmluAP8NClBLAQIUABQAAAgAAAAAIVyifKfKBAAAAAQAAAAKAAAAAAAAAAAAAACAAQAAAADmlofku7YuYmluUEsBAhQAFAAAAAAAAAAhXKJ8p8oEAAAABAAAABMAAAAAAAAAAAAAAIABLAAAAGhpZGRlbi8uaWdub3JlZC5iaW5QSwUGAAAAAAIAAgB5AAAAYQAAAAAA';

async function start(page: Page, options: {narrow?: boolean; fail?: boolean; limit?: boolean; delayed?: boolean; byteLimit?: boolean; listFail?: boolean; noGit?: boolean; projectList?: 'delayed' | '503'; pendingFileList?: boolean} = {}) {
    if (options.narrow) await page.setViewportSize({width: 320, height: 640});
    await page.addInitScript(installApiStub, API_FIXTURES);
    await page.addInitScript(options => {
        const base = window.fetch; const calls: string[] = []; const bodies: string[][] = [];
        const state = {calls, bodies, fail: options.fail, listFail: options.listFail, delayed: options.delayed, aborted: false,
            listAborted: false, projectListSeen: false, fileEndpoints: [] as string[]};
        (window as any).__files = state;
        const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), {status, headers: {'Content-Type': 'application/json'}});
        window.fetch = async (input, init) => {
            const url = new URL(String(input), location.origin);
            if (options.projectList && url.pathname === '/api/projects/22222222-2222-4222-8222-222222222222/conversations') {
                state.projectListSeen = true;
                if (options.projectList === '503') return json({code: 'UNAVAILABLE'}, 503);
                await new Promise(resolve => setTimeout(resolve, 2200));
                return base(input, init);
            }
            if (url.pathname.endsWith('/git/status')) {calls.push('status'); return options.noGit ? json({code: 'NOT_A_REPOSITORY'}, 400) : json({head: null, revision: 1, observedAt: '', truncated: false, changes: []});}
            if (url.pathname.endsWith('/files/download')) {
                bodies.push(JSON.parse(String(init?.body)).paths);
                if (state.delayed) return new Promise(resolve => {
                    // Deliberately resolve even after abort: stale results must also be guarded by the component.
                    init?.signal?.addEventListener('abort', () => {state.aborted = true;});
                    setTimeout(() => resolve(new Response(new Uint8Array([0, 255, 13, 10]), {headers: {'Content-Type': 'application/octet-stream', 'Content-Disposition': "attachment; filename*=UTF-8''late.bin"}})), 1500);
                });
                if (state.fail) {state.fail = false; return json({code: 'FILES_CHANGED', message: 'changed', retryable: true}, 409);}
                const multi = bodies.at(-1)!.length > 1;
                return new Response(multi ? Uint8Array.from(atob(options.zipBase64), char => char.charCodeAt(0)) : new Uint8Array([0,255,13,10]), {headers: {
                    'Content-Type': multi ? 'application/zip' : 'application/octet-stream',
                    'Content-Disposition': multi ? "attachment; filename*=UTF-8''workspace-files.zip" : "attachment; filename*=UTF-8''%E6%96%87%E4%BB%B6.bin"}});
            }
            if (url.pathname.endsWith('/files')) {
                state.fileEndpoints.push(url.pathname);
                const path = url.searchParams.get('path') ?? ''; const offset = Number(url.searchParams.get('offset'));
                calls.push(`list:${path}:${offset}`);
                if (state.listFail) {state.listFail = false; return json({code: 'FILES_UNAVAILABLE', retryable: true}, 503);}
                const entry = (name: string, kind = 'FILE', size = 4) => ({name, path: path ? `${path}/${name}` : name, kind,
                    sizeBytes: kind === 'FILE' ? size : null, downloadable: kind === 'FILE'});
                if (options.pendingFileList) {
                    init?.signal?.addEventListener('abort', () => {state.listAborted = true;});
                    await new Promise(resolve => setTimeout(resolve, 1500));
                }
                return json({path, entries: path === 'hidden' ? [entry('.ignored.bin')] : offset ? [entry(' second.bin')] : [entry('hidden', 'DIRECTORY'), entry('文件.bin'), entry('link', 'UNAVAILABLE')],
                    nextOffset: !path && !offset ? 200 : null, limits: {maxFiles: options.limit ? 1 : 100, maxTotalBytes: options.byteLimit ? 4 : 104857600}});
            }
            return base(input, init);
        };
    }, {...options, zipBase64: ZIP_BASE64});
    await page.goto('/'); await page.getByRole('button', {name: '变更', exact: true}).click();
}
const dialog = (page: Page) => page.getByRole('dialog', {name: '下载项目文件'});
const state = (page: Page) => page.evaluate(() => (window as any).__files);

test('empty staged tab explains how files enter the index', async ({page}) => {
    await start(page);
    await page.getByRole('button', {name: '暂存区', exact: true}).click();
    await expect(page.locator('.diff-viewer .download-empty')).toContainText('git add <文件路径>');
    await expect(page.locator('.diff-viewer .download-empty')).toContainText('加入暂存区');
    await expect(page.locator('.changes-explanation').first()).toContainText('对比 HEAD');
    await page.getByRole('button', {name: '工作区', exact: true}).click();
    await expect(page.locator('.diff-viewer .download-empty')).not.toContainText('git add');
});

test('refresh is distinct from download and project files remain available without Git', async ({page}) => {
    await start(page, {noGit: true}); await page.getByRole('button', {name: '重新读取变更'}).click();
    expect((await state(page)).bodies).toEqual([]);
    await expect(page.locator('.changes-panel')).toContainText('不是 Git 仓库');
    await expect(page.locator('.changes-panel')).toContainText('/srv/agentsmaster/projects/production-workbench-acceptance');
    await page.getByRole('button', {name: '下载项目文件', exact: true}).click();
    await expect(dialog(page).getByRole('button', {name: '打开目录 hidden'})).toBeVisible();
    await expect(dialog(page).getByLabel('选择 link')).toBeDisabled();
});
test('cross-folder selection and pagination download exact raw bytes then ZIP and retain selected files', async ({page}) => {
    await start(page); await page.getByRole('button', {name: '下载项目文件', exact: true}).click();
    await dialog(page).getByLabel('选择 文件.bin').check();
    const event = page.waitForEvent('download'); await dialog(page).getByRole('button', {name: '下载所选文件'}).click();
    const single = await event; expect(single.suggestedFilename()).toBe('文件.bin');
    expect([...await readFile((await single.path())!)]).toEqual([0,255,13,10]);
    await expect(dialog(page).getByLabel('选择 文件.bin')).toBeChecked();
    await dialog(page).getByRole('button', {name: '打开目录 hidden'}).click();
    await dialog(page).getByLabel('选择 .ignored.bin').check();
    const zipped = page.waitForEvent('download'); await dialog(page).getByRole('button', {name: '下载所选文件'}).click();
    const zip = await zipped; expect(zip.suggestedFilename()).toBe('workspace-files.zip');
    expect((await readFile((await zip.path())!)).toString('base64')).toBe(ZIP_BASE64);
    expect((await state(page)).bodies).toEqual([['文件.bin'], ['文件.bin', 'hidden/.ignored.bin']]);
    await dialog(page).getByRole('button', {name: '项目根目录'}).click();
    await dialog(page).getByRole('button', {name: '加载更多'}).click();
    await expect(dialog(page).getByLabel('选择  second.bin')).toBeVisible();
    await dialog(page).getByRole('button', {name: '清空选择'}).click();
    await expect(dialog(page).getByRole('button', {name: '下载所选文件'})).toBeDisabled();
});
test('error keeps selections for retry and Escape restores focus on a narrow screen', async ({page}) => {
    await start(page, {narrow: true, fail: true}); await page.getByRole('button', {name: '下载项目文件', exact: true}).click();
    await dialog(page).getByLabel('选择 文件.bin').check();
    await dialog(page).getByRole('button', {name: '下载所选文件'}).click();
    await expect(dialog(page).getByRole('alert')).toContainText('文件已变化');
    await expect(dialog(page).getByLabel('选择 文件.bin')).toBeChecked();
    const event = page.waitForEvent('download'); await dialog(page).getByRole('button', {name: '下载所选文件'}).click(); await event;
    const bounds = await dialog(page).boundingBox(); expect(bounds!.x).toBeGreaterThanOrEqual(0); expect(bounds!.width).toBeLessThanOrEqual(320);
    const downloadButton = dialog(page).getByRole('button', {name: '下载所选文件'});
    const buttonBounds = await downloadButton.boundingBox(); expect(buttonBounds!.y + buttonBounds!.height).toBeLessThanOrEqual(640);
    await dialog(page).getByRole('button', {name: '关闭下载'}).focus();
    await expect(dialog(page).getByRole('button', {name: '关闭下载'})).toBeFocused();
    await page.keyboard.press('Shift+Tab');
    await expect(downloadButton).toBeFocused();
    await page.keyboard.press('Tab'); await expect(dialog(page).getByRole('button', {name: '关闭下载'})).toBeFocused();
    await page.screenshot({path: 'test-results/download-narrow.png'});
    await page.keyboard.press('Escape'); await expect(dialog(page)).toHaveCount(0);
    await expect(page.getByRole('button', {name: '下载项目文件', exact: true})).toBeFocused();
});
test('selection limit blocks another file and closing cancels in-flight download', async ({page}) => {
    await start(page, {limit: true, delayed: true}); await page.getByRole('button', {name: '下载项目文件', exact: true}).click();
    await dialog(page).getByLabel('选择 文件.bin').check(); await dialog(page).getByRole('button', {name: '打开目录 hidden'}).click();
    await expect(dialog(page).getByLabel('选择 .ignored.bin')).toBeDisabled();
    await dialog(page).getByRole('button', {name: '下载所选文件'}).click(); await page.keyboard.press('Escape');
    await expect.poll(async () => (await state(page)).aborted).toBe(true);
    await page.getByRole('button', {name: '下载项目文件', exact: true}).click();
    await expect(dialog(page).getByLabel('选择 文件.bin')).not.toBeChecked();
});

test('list errors retry independently and byte budget spans directories', async ({page}) => {
    await start(page, {listFail: true, byteLimit: true});
    await page.getByRole('button', {name: '下载项目文件', exact: true}).click();
    await expect(dialog(page).getByRole('alert')).toContainText('项目文件暂时不可用');
    await dialog(page).getByRole('button', {name: '重新读取目录'}).click();
    await dialog(page).getByLabel('选择 文件.bin').check();
    await dialog(page).getByRole('button', {name: '打开目录 hidden'}).click();
    await expect(dialog(page).getByLabel('选择 .ignored.bin')).toBeDisabled();
    await dialog(page).getByRole('button', {name: '清空选择'}).click();
    await expect(dialog(page).getByLabel('选择 .ignored.bin')).toBeEnabled();
});

test('conversation switch aborts download, clears selection, and ignores a late response', async ({page}) => {
    await start(page, {delayed: true});
    let downloads = 0; page.on('download', () => {downloads++;});
    await page.getByRole('button', {name: '下载项目文件', exact: true}).click();
    await dialog(page).getByLabel('选择 文件.bin').check();
    await dialog(page).getByRole('button', {name: '下载所选文件'}).click();
    // A conversation can change through external app navigation while a native modal owns pointer focus.
    await page.evaluate(() => (document.querySelectorAll('.conversation-item')[1] as HTMLButtonElement).click());
    await expect(dialog(page)).toHaveCount(0);
    await expect.poll(async () => (await state(page)).aborted).toBe(true);
    await page.getByRole('button', {name: '下载项目文件', exact: true}).click();
    await expect(dialog(page).getByLabel('选择 文件.bin')).not.toBeChecked();
    await page.waitForTimeout(1700); expect(downloads).toBe(0);
});

for (const projectList of ['delayed', '503'] as const) for (const pending of ['listing', 'download'] as const) {
    test(`project switch isolates pending ${pending} while new conversation list is ${projectList}`, async ({page}) => {
        await start(page, {projectList, delayed: pending === 'download', pendingFileList: pending === 'listing'});
        let downloads = 0; page.on('download', () => {downloads++;});
        await page.getByRole('button', {name: '下载项目文件', exact: true}).click();
        if (pending === 'download') {
            await dialog(page).getByLabel('选择 文件.bin').check();
            await dialog(page).getByRole('button', {name: '下载所选文件'}).click();
        } else await expect.poll(async () => (await state(page)).fileEndpoints.length).toBe(1);
        // External app navigation can select a project while the native modal owns pointer focus.
        await page.evaluate(() => (document.querySelectorAll('.rail-project')[1] as HTMLButtonElement).click());
        await expect.poll(async () => (await state(page)).projectListSeen).toBe(true);
        await expect(dialog(page)).toHaveCount(0, {timeout: 500});
        await expect(page.locator('.changes-panel')).toHaveCount(0, {timeout: 500});
        await expect.poll(async () => pending === 'download' ? (await state(page)).aborted : (await state(page)).listAborted).toBe(true);
        await page.waitForTimeout(1700); expect(downloads).toBe(0);
        if (projectList === '503') {
            await expect(page.locator('.changes-panel')).toHaveCount(0);
            await expect(page.getByRole('button', {name: '下载项目文件', exact: true})).toHaveCount(0);
        } else {
            await expect(page.locator('.changes-panel')).toContainText('/srv/agentsmaster/projects/payment-gateway-regression');
            await page.getByRole('button', {name: '下载项目文件', exact: true}).click();
            await expect.poll(async () => (await state(page)).fileEndpoints.length).toBe(2);
            expect((await state(page)).fileEndpoints[1]).toContain('c0000000-0000-4000-8000-000000000100');
        }
    });
}
