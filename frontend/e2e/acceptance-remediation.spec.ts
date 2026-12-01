import {expect, test, type Page} from '@playwright/test';
import {installApiStub, type StubState} from './api-stub';
import {API_FIXTURES} from './fixtures';
import {applyTextZoom} from './probes';

function editable() {
    const data = structuredClone(API_FIXTURES);
    for (const list of Object.values(data.conversationsByProject)) for (const c of list) {
        c.executionState = 'EDITABLE'; c.modelId = null; c.thoughtLevel = null; c.executionRevision = 0;
    }
    for (const snapshot of Object.values(data.snapshotsByConversation)) {
        snapshot.conversation.executionState = 'EDITABLE'; snapshot.conversation.modelId = null;
        snapshot.conversation.thoughtLevel = null; snapshot.conversation.executionRevision = 0;
        snapshot.messages = [];
    }
    data.catalog = {...data.catalog, models: [{id: 'real', label: 'Real model', isDefault: true,
        thoughtLevels: [{id: 'low', label: 'Low effort', isDefault: true}]}],
        thoughtLevels: [{id: 'low', label: 'Low effort', isDefault: true}]};
    return data;
}
const api = (page: Page) => page.evaluate(() => (window as unknown as {__e2eApi: StubState}).__e2eApi);
const send = (page: Page) => page.getByRole('button', {name: '发送', exact: true});

test('cold EDITABLE default discovers then submits concrete model and effort', async ({page}) => {
    const data = editable(); data.catalogAfterRefresh = structuredClone(data.catalog);
    data.catalog = {...data.catalog, state: 'NOT_OBSERVED', models: [], thoughtLevels: []};
    await page.addInitScript(installApiStub, data); await page.goto('/');
    await page.locator('.composer textarea').fill('freeze defaults');
    await expect.poll(async () => (await api(page)).refreshBodies.length).toBe(1);
    await expect(send(page)).toBeEnabled(); await send(page).click();
    await expect.poll(async () => (await api(page)).submissions.length).toBe(1);
    expect((await api(page)).refreshBodies).toEqual([{projectId: data.projects[0].projectId}]);
    expect((await api(page)).submissions[0].body).toMatchObject({execution: {
        requestedModelId: 'real', thoughtLevel: 'low', selectionRevision: 0}});
});
for (const state of ['FAILED', 'READY'] as const) test(`${state} retry posts a fresh discovery`, async ({page}) => {
    const data = editable(); data.catalogAfterRefresh = structuredClone(data.catalog);
    data.catalog = {...data.catalog, state, stale: state === 'READY', error: state === 'FAILED' ? 'offline' : null};
    await page.addInitScript(installApiStub, data); await page.goto('/');
    await page.locator('.composer textarea').fill('retry discovery');
    if (state === 'FAILED') await expect(send(page)).toBeDisabled();
    await page.getByRole('button', {name: '重新读取', exact: true}).click();
    await expect.poll(async () => (await api(page)).refreshBodies.length).toBe(1);
    await expect(send(page)).toBeEnabled();
});
test('paused queue and catalog retry have usable touch targets at 320px', async ({page}) => {
    await page.setViewportSize({width: 320, height: 800});
    const data = editable();
    data.queue.paused = true;
    data.catalogAfterRefresh = structuredClone(data.catalog);
    data.catalog = {...data.catalog, state: 'FAILED', error: 'offline'};
    await page.addInitScript(installApiStub, data);
    await page.goto('/');
    const resume = page.getByRole('button', {name: '继续队列', exact: true});
    const reload = page.getByRole('button', {name: '重新读取', exact: true});
    for (const button of [resume, reload]) {
        await expect(button).toBeEnabled();
        await button.scrollIntoViewIfNeeded();
        const target = await button.evaluate(node => {
            const rect = node.getBoundingClientRect();
            return {width: rect.width, height: rect.height, hits: [
                [rect.left + 3, rect.top + 3], [rect.right - 3, rect.bottom - 3],
            ].every(([x, y]) => node.contains(document.elementFromPoint(x, y)))};
        });
        expect(target.width).toBeGreaterThanOrEqual(44);
        expect(target.height).toBeGreaterThanOrEqual(44);
        expect(target.hits).toBe(true);
    }
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(320);
    await resume.click({position: {x: 4, y: 41}});
    await expect.poll(async () => (await api(page)).calls).toContain('POST /api/queue/resume');
    await reload.click({position: {x: 4, y: 41}});
    await expect.poll(async () => (await api(page)).refreshBodies.length).toBe(1);
});
test('unknown default blocks send while a confirmed no-effort model sends null effort', async ({page}) => {
    const data = editable(); data.catalog.models[0].isDefault = false;
    data.catalog.models[0].thoughtLevels = [];
    await page.addInitScript(installApiStub, data); await page.goto('/');
    await page.locator('.composer textarea').fill('choose a model'); await expect(send(page)).toBeDisabled();
    await page.getByRole('button', {name: '这一会话的模型', exact: true}).click();
    await page.getByRole('option', {name: /Real model/}).click();
    await expect(send(page)).toBeEnabled(); await send(page).click();
    await expect.poll(async () => (await api(page)).submissions.length).toBe(1);
    expect((await api(page)).submissions[0].body).toMatchObject({execution: {requestedModelId: 'real'}});
    expect(((await api(page)).submissions[0].body as {execution: {thoughtLevel?: string}}).execution.thoughtLevel ?? null)
        .toBeNull();
});

async function restoredImages(page: Page, data: ReturnType<typeof editable>, mb: number) {
    await page.route('**/attachments/*/content', route => route.fulfill({status: 200,
        contentType: 'image/svg+xml', body: '<svg xmlns="http://www.w3.org/2000/svg" width="1" height="1"/>'}));
    const conversationId = data.conversationsByProject[data.projects[0].projectId][0].conversationId;
    data.attachments = [1, 2].map(n => ({attachmentId: `66666666-6666-4666-8666-00000000000${n}`,
        fileName: `image-${n}.png`, kind: 'image', mime: 'image/png', sizeBytes: mb * 1024 ** 2,
        sha256: 'a'.repeat(64), status: 'READY', expiresAt: new Date(Date.now() + 3600000).toISOString()}));
    await page.addInitScript(installApiStub, data);
    await page.addInitScript(({conversationId, attachments}) => {
        sessionStorage.setItem(`am.attachment-draft.${conversationId}`, JSON.stringify({version: 1,
            conversationId, savedAt: Date.now(), expiresAt: Date.now() + 3600000,
            drafts: attachments.map(a => ({attachmentId: a.attachmentId, name: a.fileName,
                sizeBytes: a.sizeBytes, kind: a.kind, contentType: a.mime}))}));
    }, {conversationId, attachments: data.attachments});
    await page.goto('/'); await expect(page.locator('.attachment-card')).toHaveCount(2);
}
test('restored image total blocks send and removing one image allows the attachment-only message', async ({page}) => {
    const data = editable(); await restoredImages(page, data, 3);
    await expect(send(page)).toBeDisabled();
    await expect(page.locator('.composer')).toContainText('图片合计超过');
    await page.getByRole('button', {name: '移除 image-1.png', exact: true}).click();
    await expect(send(page)).toBeEnabled(); await send(page).click();
    await expect.poll(async () => (await api(page)).submissions.length).toBe(1);
    expect((await api(page)).submissions[0].body).toMatchObject({text: '', attachmentIds: [data.attachments![1].attachmentId]});
});
test('an explicit server budget refusal releases attachment cards for a corrected new send', async ({page}) => {
    const data = editable(); data.submitError = {status: 400, code: 'ATTACHMENT_LIMIT_EXCEEDED'};
    await restoredImages(page, data, 1); await expect(send(page)).toBeEnabled(); await send(page).click();
    await expect(page.locator('.error-banner')).toContainText('附件数量或总大小超过');
    await expect(page.locator('.composer-pending')).toHaveCount(0);
    await page.getByRole('button', {name: '移除 image-1.png', exact: true}).click();
    await expect(send(page)).toBeEnabled(); await send(page).click();
    await expect.poll(async () => (await api(page)).submissions.length).toBe(2);
    const submissions = (await api(page)).submissions;
    expect(submissions[1].body).toMatchObject({attachmentIds: [data.attachments![1].attachmentId]});
    expect(submissions[0].key).not.toBe(submissions[1].key);
});
test('visualViewport shrinking alone keeps approval popup inside the visible rectangle', async ({page}) => {
    await page.setViewportSize({width: 320, height: 640});
    await page.addInitScript(installApiStub, API_FIXTURES); await page.goto('/');
    await page.locator('.composer .menu-trigger').click(); await expect(page.locator('.menu-popup')).toBeVisible();
    await page.evaluate(() => {
        Object.defineProperty(window.visualViewport, 'height', {configurable: true, value: 320});
        window.visualViewport!.dispatchEvent(new Event('resize'));
    });
    await expect.poll(async () => {
        const rect = await page.locator('.menu-popup').boundingBox(); return rect!.y + rect!.height;
    }).toBeLessThanOrEqual(312);
});
test('a 20 character title at 200 percent has a working full title entry', async ({page}) => {
    await page.setViewportSize({width: 320, height: 640});
    const data = structuredClone(API_FIXTURES); const title = '一二三四五六七八九十一二三四五六七八九十';
    const c = Object.values(data.conversationsByProject)[0][0]; c.title = title;
    data.snapshotsByConversation[c.conversationId].conversation.title = title;
    await page.addInitScript(installApiStub, data); await page.goto('/');
    await expect(page.locator('.composer textarea')).toBeVisible(); await page.evaluate(applyTextZoom);
    await page.locator('.rail-toggle').click();
    await page.locator('.conversation-list li').first().getByRole('button', {name: `查看「${title}」的完整标题`}).click();
    await expect(page.getByRole('dialog', {name: '完整会话标题'})).toContainText(title);
});

/**
 * F2a：裁定 D3/D6/D7 的三条渲染回归。全部由模拟 REST 驱动，只证明界面行为，不是 DSH 真实验收。
 */
test('an observed but empty model directory says so, offers a re-read and holds the send', async ({page}) => {
    const data = editable();
    // The observation succeeded and named nothing: this is not "unobserved", and a model menu here
    // would be a dead end whose only entry can never satisfy the freeze rule.
    data.catalog = {...data.catalog, models: [], thoughtLevels: []};
    await page.addInitScript(installApiStub, data); await page.goto('/');
    await page.locator('.composer textarea').fill('no models to choose');
    await expect(page.locator('.conversation-header')).toContainText('已观察但无可用模型');
    await expect(page.locator('.conversation-header')).toContainText('请检查运行主机上的模型配置');
    await expect(page.getByRole('button', {name: '这一会话的模型', exact: true})).toHaveCount(0);
    await expect(send(page)).toBeDisabled();
    await expect(page.locator('.composer')).toContainText('已观察过，但没有报告任何可用模型');
    expect((await api(page)).submissions.length).toBe(0);
    await page.getByRole('button', {name: '重新读取', exact: true}).click();
    await expect.poll(async () => (await api(page)).refreshBodies.length).toBe(1);
    // A re-read that still names no model keeps the same honest state; it never becomes sendable.
    await expect(send(page)).toBeDisabled();
});

test('an unsupported question is not reported as an expired one', async ({page}) => {
    const data = structuredClone(API_FIXTURES);
    const selected = Object.values(data.conversationsByProject)[0][0];
    const snapshot = data.snapshotsByConversation[selected.conversationId];
    snapshot.closedDecisions = [
        {decisionId: 'd0000000-0000-4000-8000-000000000001', runId: 'e0000000-0000-4000-8000-000000000001',
            kind: 'question', question: '选择一个部署方案', deliveryState: 'UNSUPPORTED'},
        {decisionId: 'd0000000-0000-4000-8000-000000000002', runId: 'e0000000-0000-4000-8000-000000000002',
            kind: 'permission', question: '允许执行命令吗', deliveryState: 'EXPIRED'},
        {decisionId: 'd0000000-0000-4000-8000-000000000003', runId: 'e0000000-0000-4000-8000-000000000003',
            kind: 'permission', question: '允许写入文件吗', deliveryState: 'DELIVERED'},
    ];
    await page.addInitScript(installApiStub, data); await page.goto('/');
    const rows = page.locator('.answered-decisions li');
    await expect(rows).toHaveCount(3);
    await expect(rows.nth(0)).toContainText('选择一个部署方案');
    await expect(rows.nth(0)).toContainText('不支持');
    await expect(rows.nth(0)).not.toContainText('已失效');
    await expect(rows.nth(1)).toContainText('已失效');
    await expect(rows.nth(2)).toContainText('已送达');
});

test('a conversation whose provider left the registry is unusable and cannot send', async ({page}) => {
    const data = structuredClone(API_FIXTURES);
    // The selected conversation was created with codex; the deployment no longer registers it.
    data.providers = data.providers.filter(provider => provider.providerId !== 'codex');
    await page.addInitScript(installApiStub, data); await page.goto('/');
    await expect(page.locator('.conversation-header')).toContainText('已不在本部署中');
    await expect(page.locator('.conversation-header')).toContainText('codex');
    await expect(page.getByRole('button', {name: '这一会话的模型', exact: true})).toHaveCount(0);
    await page.locator('.composer textarea').fill('this must not be sent');
    await expect(send(page)).toBeDisabled();
    await expect(page.locator('.composer')).toContainText('已不在本部署中');
    expect((await api(page)).submissions.length).toBe(0);
    // A removed executor is not observed at all: no catalog read is issued for it.
    expect((await api(page)).calls.filter(call => call.includes('/api/providers/codex/catalog')).length).toBe(0);
});

/**
 * F2a / U1：关键错误必须真的看得见。
 *
 * <p>断言的是渲染结果（可见性、几何、是否在视口内、是否横向溢出），不是 CSS 文件里写了什么：
 * 旧布局把 `.composer-hint` 在 <=1080px 隐了，旧实现又只把「为什么不能发」放在那里和 title 上。
 */
async function assertReasonIsReadable(page: Page, width: number, snippet: string) {
    const blocked = page.locator('.composer .composer-blocked');
    await expect(blocked).toBeVisible();
    await expect(blocked).toContainText(snippet);
    // 它必须真实占据空间，而不是被渲染成零尺寸或推到视口外。
    const box = await blocked.boundingBox();
    expect(box, 'the reason line must have a box').not.toBeNull();
    expect(box!.width).toBeGreaterThan(0);
    expect(box!.height).toBeGreaterThan(0);
    expect(box!.x).toBeGreaterThanOrEqual(-1);
    expect(box!.x + box!.width).toBeLessThanOrEqual(width + 1);
    // 窄屏下 `.composer-hint` 是被隐藏的那一个：原因不能只剩它一个载体。
    if (width <= 1080) await expect(page.locator('.composer .composer-hint')).toBeHidden();
    // 页面不得因为这句原因而横向溢出。
    const overflow = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
    expect(overflow, 'no horizontal overflow from the reason line').toBeLessThanOrEqual(1);
    await expect(send(page)).toBeDisabled();
}

function emptyModelDirectory() {
    const data = editable();
    data.catalog = {...data.catalog, models: [], thoughtLevels: []};
    return data;
}

function removedExecutor() {
    const data = structuredClone(API_FIXTURES);
    data.providers = data.providers.filter(provider => provider.providerId !== 'codex');
    return data;
}

for (const width of [320, 390] as const) {
    test(`at ${width}px an empty model directory explains itself where a phone can read it`, async ({page}) => {
        await page.setViewportSize({width, height: width === 320 ? 740 : 844});
        await page.addInitScript(installApiStub, emptyModelDirectory()); await page.goto('/');
        await assertReasonIsReadable(page, width, '没有报告任何可用模型');
    });
    test(`at ${width}px a removed executor explains itself where a phone can read it`, async ({page}) => {
        await page.setViewportSize({width, height: width === 320 ? 740 : 844});
        await page.addInitScript(installApiStub, removedExecutor()); await page.goto('/');
        await assertReasonIsReadable(page, width, '已不在本部署中');
    });
}

test('at 1440px the same reason is readable next to, not instead of, the desktop hint', async ({page}) => {
    await page.setViewportSize({width: 1440, height: 900});
    await page.addInitScript(installApiStub, emptyModelDirectory()); await page.goto('/');
    await assertReasonIsReadable(page, 1440, '没有报告任何可用模型');
    // 宽屏保留通用 hint：它不是错误载体，只说发送会落到队列。
    await expect(page.locator('.composer .composer-hint')).toBeVisible();
    await expect(page.locator('.composer .composer-hint')).toContainText('排队记录');
});

test('a healthy conversation shows no reason line and keeps the normal hint', async ({page}) => {
    await page.setViewportSize({width: 1440, height: 900});
    await page.addInitScript(installApiStub, API_FIXTURES); await page.goto('/');
    await page.locator('.composer textarea').fill('正常可发的一条消息');
    await expect(page.locator('.composer .composer-blocked')).toHaveCount(0);
    await expect(page.locator('.composer .composer-hint')).toBeVisible();
    await expect(page.locator('.composer .composer-hint')).toContainText('排队记录');
    await expect(send(page)).toBeEnabled();
    await send(page).click();
    await expect.poll(async () => (await api(page)).submissions.length).toBe(1);
});

/**
 * R1a M1：已冻结的消息按**当前声明**重新校验审批模式。
 *
 * <p>断言不只是按钮禁用：禁用后强行启用再点，App 的真实重试入口必须零 POST，且原 intent 的
 * storage / body / key 一个字节都不变（不得偷偷换成当前选择）。
 */
async function seedPending(page: Page, conversationId: string, key: string, approvalMode: string | null) {
    await page.addInitScript(({conversationId, key, approvalMode}) => {
        const execution = approvalMode === null ? {} : {approvalMode};
        sessionStorage.setItem(`am.submit-intent.${conversationId}`, JSON.stringify({
            conversationId, key, status: 'PENDING', body: {text: '冻结的原消息', execution},
        }));
    }, {conversationId, key, approvalMode});
}

const RETRY_CASES: {name: string; declared: string[]; frozen: string | null; refused: boolean}[] = [
    {name: 'an empty declaration refuses a frozen full access', declared: [], frozen: 'full-access', refused: true},
    {name: 'a narrowed declaration refuses a frozen read only',
        declared: ['on-request'], frozen: 'read-only', refused: true},
    {name: 'a full-access-only declaration refuses a frozen read only',
        declared: ['full-access'], frozen: 'read-only', refused: true},
    {name: 'a full-access-only declaration refuses a frozen native default',
        declared: ['full-access'], frozen: null, refused: true},
    {name: 'a still-declared mode is re-sent unchanged', declared: ['on-request'], frozen: 'on-request', refused: false},
    {name: 'a native default stays a native default', declared: ['on-request'], frozen: null, refused: false},
];

for (const scenario of RETRY_CASES) {
    test(`retry: ${scenario.name}`, async ({page}) => {
        // Narrow viewport on purpose: the refusal must be readable where the phone layout hides the hint.
        await page.setViewportSize({width: 390, height: 844});
        const data = structuredClone(API_FIXTURES);
        data.providers.find(provider => provider.providerId === 'codex')!.supportedApprovalModes =
            [...scenario.declared];
        const conversationId = data.conversationsByProject[data.projects[0].projectId][0].conversationId;
        const key = `pending-${scenario.frozen ?? 'native'}-${scenario.declared.join('_') || 'empty'}`;
        // Freeze timers so no poll re-renders the button between removing `disabled` and clicking it; the
        // point of this test is the action's own guard, not the browser's block on disabled activation.
        await page.clock.install();
        await page.addInitScript(installApiStub, data);
        await seedPending(page, conversationId, key, scenario.frozen);
        await page.goto('/');

        const retry = page.getByRole('button', {name: '重试原消息', exact: true});
        await expect(retry).toHaveCount(1);
        await expect(page.locator('.composer-pending')).toContainText('冻结的原消息');
        const before = await page.evaluate(id => sessionStorage.getItem(`am.submit-intent.${id}`), conversationId);

        if (!scenario.refused) {
            await expect(retry).toBeEnabled();
            await retry.click();
            await expect.poll(async () => (await api(page)).submissions.length).toBe(1);
            const sent = (await api(page)).submissions[0];
            expect(sent.key).toBe(key);
            expect((sent.body as {text: string}).text).toBe('冻结的原消息');
            const mode = (sent.body as {execution?: {approvalMode?: string}}).execution?.approvalMode ?? null;
            expect(mode).toBe(scenario.frozen);
            return;
        }

        await expect(retry).toBeDisabled();
        const refusalText = scenario.frozen === null
            ? '只支持完全访问' : '原消息的审批模式不受当前部署支持';
        await expect(page.locator('.composer .composer-blocked')).toContainText(refusalText);
        // Zero POST, and the frozen request is byte-identical afterwards: no silent repair of the old mode,
        // no new key, no rewritten body. A disabled control cannot receive a click, so this is the
        // user-level guarantee; App's retry entry carries the same guard (same function) for anything that
        // reaches it another way — see the record for why that inner layer is not clickable here.
        expect((await api(page)).submissions.length).toBe(0);
        const after = await page.evaluate(id => sessionStorage.getItem(`am.submit-intent.${id}`), conversationId);
        expect(after).toBe(before);
    });
}

test('a removed executor refuses a frozen retry through the action, not just the button', async ({page}) => {
    // This is the one retry case the UI cannot pre-empt by disabling the button: the frozen request chose no
    // approval mode, so the composer has nothing to refuse it for — the executor is what is gone. The click
    // therefore reaches App's retry entry, which must refuse on its own.
    const data = structuredClone(API_FIXTURES);
    data.providers = data.providers.filter(provider => provider.providerId !== 'codex');
    const conversationId = data.conversationsByProject[data.projects[0].projectId][0].conversationId;
    await page.addInitScript(installApiStub, data);
    await seedPending(page, conversationId, 'pending-removed-provider', null);
    await page.goto('/');
    const retry = page.getByRole('button', {name: '重试原消息', exact: true});
    const before = await page.evaluate(id => sessionStorage.getItem(`am.submit-intent.${id}`), conversationId);
    await expect(retry).toBeEnabled();
    await retry.click();
    await expect(page.locator('.error-banner')).toContainText('已不在本部署中');
    expect((await api(page)).submissions.length).toBe(0);
    const after = await page.evaluate(id => sessionStorage.getItem(`am.submit-intent.${id}`), conversationId);
    expect(after).toBe(before);
});

/**
 * F2b / 裁定 M2：原生思考选项 `""` 是真实 token，`null` 才是未指定。
 * 菜单的“未指定”占位与真实 `id=""` 必须有不同的身份，而网线上的值仍是原 token。
 */
function twoEfforts(data: ReturnType<typeof editable>) {
    const levels = [
        {id: '', label: 'Provider 默认', isDefault: false},
        {id: 'high', label: 'High effort', isDefault: false},
    ];
    data.catalog = {...data.catalog, models: [{id: 'route/alpha', label: 'Alpha', isDefault: true,
        thoughtLevels: levels}], thoughtLevels: levels};
    return data;
}

async function submittedExecution(page: Page) {
    await expect.poll(async () => (await api(page)).submissions.length).toBe(1);
    return ((await api(page)).submissions[0].body as {execution: Record<string, unknown>}).execution;
}

test('the provider default effort is a selectable empty token and travels exactly', async ({page}) => {
    const data = twoEfforts(editable());
    await page.addInitScript(installApiStub, data); await page.goto('/');
    const trigger = page.getByRole('button', {name: '这一会话的思考强度', exact: true});
    // Nothing is defaulted, so the send is held until the person chooses.
    await page.locator('.composer textarea').fill('pick the provider default');
    await expect(send(page)).toBeDisabled();
    await trigger.click();
    // Two distinct entries: the absence and the provider's real empty token.
    await expect(page.locator('.menu-popup .menu-item')).toHaveCount(3);
    await page.getByRole('option', {name: /Provider 默认/}).click();
    await expect(trigger).toContainText('Provider 默认');
    await expect(send(page)).toBeEnabled();
    await send(page).click();
    const execution = await submittedExecution(page);
    expect(Object.hasOwn(execution, 'thoughtLevel')).toBe(true);
    expect(execution.thoughtLevel).toBe('');
});

test('a model with no effort control sends no thought level key at all', async ({page}) => {
    const data = editable();
    data.catalog = {...data.catalog, models: [{id: 'route/bare', label: 'Bare', isDefault: true,
        thoughtLevels: []}], thoughtLevels: []};
    await page.addInitScript(installApiStub, data); await page.goto('/');
    await expect(page.getByRole('button', {name: '这一会话的思考强度', exact: true})).toHaveCount(0);
    await page.locator('.composer textarea').fill('no effort control');
    await send(page).click();
    const execution = await submittedExecution(page);
    expect(Object.hasOwn(execution, 'thoughtLevel')).toBe(false);
    expect(execution.requestedModelId).toBe('route/bare');
});

test('a locked empty-string effort is displayed as a value, not as CLI default', async ({page}) => {
    const data = twoEfforts(editable());
    const conversation = data.conversationsByProject[data.projects[0].projectId][0];
    conversation.executionState = 'LOCKED';
    conversation.modelId = 'route/alpha';
    conversation.thoughtLevel = '';
    data.snapshotsByConversation[conversation.conversationId].conversation = conversation;
    await page.addInitScript(installApiStub, data); await page.goto('/');
    const header = page.locator('.conversation-header');
    await expect(header).toContainText('route/alpha');
    await expect(header).toContainText('Provider 默认');
    await expect(page.getByRole('button', {name: '这一会话的思考强度', exact: true})).toHaveCount(0);
});

test('retrying a frozen message keeps an empty-string effort exactly', async ({page}) => {
    const data = structuredClone(API_FIXTURES);
    const conversationId = data.conversationsByProject[data.projects[0].projectId][0].conversationId;
    await page.addInitScript(installApiStub, data);
    await page.addInitScript(({conversationId}) => {
        sessionStorage.setItem(`am.submit-intent.${conversationId}`, JSON.stringify({
            conversationId, key: 'pending-empty-effort', status: 'PENDING',
            body: {text: '冻结的空 token', execution: {requestedModelId: 'route/alpha', thoughtLevel: ''}},
        }));
    }, {conversationId});
    await page.goto('/');
    const retry = page.getByRole('button', {name: '重试原消息', exact: true});
    await expect(retry).toBeEnabled();
    await retry.click();
    const execution = await submittedExecution(page);
    expect(execution.thoughtLevel).toBe('');
    expect((await api(page)).submissions[0].key).toBe('pending-empty-effort');
});

test('re-reading the catalogue starts no task and only asks for an observation', async ({page}) => {
    const data = editable();
    data.catalog = {...data.catalog, stale: true,
        models: [{id: 'route/x', label: 'X', isDefault: true,
            thoughtLevels: [{id: 'low', label: 'Low', isDefault: true}]}],
        thoughtLevels: [{id: 'low', label: 'Low', isDefault: true}]};
    await page.addInitScript(installApiStub, data); await page.goto('/');
    await page.locator('.composer textarea').fill('typed but deliberately not sent');
    await page.getByRole('button', {name: '重新读取', exact: true}).click();
    await expect.poll(async () => (await api(page)).refreshBodies.length).toBe(1);
    expect((await api(page)).refreshBodies[0]).toEqual({projectId: data.projects[0].projectId});
    // Reading an observation is not sending work: no admission, no prompt.
    expect((await api(page)).submissions.length).toBe(0);
    expect((await api(page)).calls.filter(call => call.startsWith('POST /api/conversations/')).length).toBe(0);
});

test('a late catalogue answer never replaces the provider the page moved to', async ({page}) => {
    const data = editable();
    data.catalogDelayMs = 400;
    const models = (id: string, label: string) => [{id, label, isDefault: true,
        thoughtLevels: [{id: 'default', label: 'Default', isDefault: true}]}];
    data.catalogByProvider = {
        codex: {...data.catalog, providerId: 'codex', models: models('route/alpha', 'Alpha model'),
            thoughtLevels: []},
        codebuddy: {...data.catalog, providerId: 'codebuddy', models: models('route/beta', 'Beta model'),
            thoughtLevels: []},
    };
    await page.addInitScript(installApiStub, data); await page.goto('/');
    const rows = page.locator('.conversation-list .conversation-item');
    // Conversation 0 uses codex, conversation 2 uses codebuddy; jump before codex's answer lands.
    await expect(rows.nth(2)).toBeVisible();
    await rows.nth(2).click();
    const model = page.getByRole('button', {name: '这一会话的模型', exact: true});
    await expect(model).toContainText('Beta model');
    // Wait past the delayed codex answer: it must not overwrite the current conversation's catalogue.
    await page.waitForTimeout(600);
    await expect(model).toContainText('Beta model');
    await expect(model).not.toContainText('Alpha model');
});

/**
 * R1a-FU-m1：问题行仍是 QUEUED，但所属 run 已经不能答时必须锁住，且真实提交入口也不能发。
 * 存根（模拟 REST）提供状态；本组用例断言的是界面与请求，不是 DSH 验收。
 */
function withRun(state: 'RUNNING' | 'STOPPING' | 'ENDED' | 'WAITING', extra: Partial<{stopUnconfirmed: boolean}> = {}) {
    const data = structuredClone(API_FIXTURES);
    const selected = Object.values(data.conversationsByProject)[0][0];
    const snapshot = data.snapshotsByConversation[selected.conversationId];
    const runId = 'e0000000-0000-4000-8000-0000000000bb';
    snapshot.runs = [{
        runId, projectId: selected.projectId, conversationId: selected.conversationId,
        admissionSeq: 1, state, revision: 2, outputComplete: false, startedAt: '2026-10-31T00:00:00Z',
    }];
    snapshot.decisions = [{
        decisionId: 'd0000000-0000-4000-8000-0000000000bb', runId, kind: 'permission',
        question: '允许执行这条命令吗？',
        options: [{id: 'allow_once', label: '允许一次'}, {id: 'reject', label: '拒绝'}],
        deliveryState: 'QUEUED',
    }];
    if (extra.stopUnconfirmed) data.stopUnconfirmed = true;
    return data;
}

async function pickOption(page: Page) {
    const card = page.locator('.decision-card').first();
    await card.getByRole('radio', {name: '允许一次'}).click();
    return card;
}

test('a stopping run keeps its still-open question locked and posts nothing', async ({page}) => {
    await page.addInitScript(installApiStub, withRun('STOPPING'));
    await page.goto('/');
    const card = page.locator('.decision-card').first();
    await expect(card).toContainText('正在停止');
    // Locked as a whole: neither a new choice nor the submit may be available while the stop is pending.
    await expect(card.getByRole('radio', {name: '允许一次'})).toBeDisabled();
    await expect(card.getByRole('button', {name: '提交回答'})).toBeDisabled();
    expect((await api(page)).calls.filter(call => call.includes('/answer')).length).toBe(0);
});

test('an ended run cannot be answered even though its question still reads QUEUED', async ({page}) => {
    await page.addInitScript(installApiStub, withRun('ENDED'));
    await page.goto('/');
    const card = page.locator('.decision-card').first();
    await expect(card).toContainText('已经结束');
    await expect(card.getByRole('button', {name: '提交回答'})).toBeDisabled();
    expect((await api(page)).calls.filter(call => call.includes('/answer')).length).toBe(0);
});

test('a stop whose receipt is unconfirmed keeps the question locked until the run is seen ended', async ({page}) => {
    // The row still says RUNNING: the regulator has not confirmed the process stopped.
    await page.addInitScript(installApiStub, withRun('RUNNING', {stopUnconfirmed: true}));
    await page.goto('/');
    const card = await pickOption(page);
    await expect(card.getByRole('button', {name: '提交回答'})).toBeEnabled();
    await page.getByRole('button', {name: '停止', exact: true}).click();
    await expect(card.getByRole('button', {name: '提交回答'})).toBeDisabled();
    await expect(card).toContainText('已请求停止');
    expect((await api(page)).calls.filter(call => call.includes('/answer')).length).toBe(0);
});

test('clicking stop again on the same run sends one request and keeps the approval locked', async ({page}) => {
    await page.addInitScript(installApiStub, withRun('RUNNING', {stopUnconfirmed: true}));
    await page.goto('/');
    const card = await pickOption(page);
    const stopButton = page.getByRole('button', {name: '停止', exact: true});
    await stopButton.click();
    // The row is still RUNNING (the receipt was unconfirmed): the page keeps its own stop fact.
    await expect(card.getByRole('button', {name: '提交回答'})).toBeDisabled();
    await expect(card).toContainText('已请求停止');

    // A second click is the same fact, not a second request.
    await stopButton.click();
    expect((await api(page)).calls.filter(call => call.includes('/stop')).length).toBe(1);
    expect((await api(page)).calls.filter(call => call.includes('/answer')).length).toBe(0);
});

test('a waiting run still answers its real permission request exactly once', async ({page}) => {
    await page.addInitScript(installApiStub, withRun('WAITING'));
    await page.goto('/');
    const card = await pickOption(page);
    const submit = card.getByRole('button', {name: '提交回答'});
    await expect(submit).toBeEnabled();
    await submit.click();
    await expect.poll(async () => (await api(page)).calls.filter(call => call.includes('/answer')).length).toBe(1);
    await expect(card).toContainText('已提交');
});

test('a stale empty directory is visibly older than a fresh one', async ({page}) => {
    const fresh = editable();
    fresh.catalog = {...fresh.catalog, stale: false, models: [], thoughtLevels: [],
        observedAt: '2026-10-31T01:20:00Z'};
    await page.addInitScript(installApiStub, fresh); await page.goto('/');
    await expect(page.locator('.conversation-header')).toContainText('已观察但无可用模型');
    await expect(page.locator('.conversation-header')).not.toContainText('过期');
    await expect(send(page)).toBeDisabled();
});

test('a stale empty directory says so and keeps the old observation time', async ({page}) => {
    const stale = editable();
    stale.catalog = {...stale.catalog, stale: true, models: [], thoughtLevels: [],
        observedAt: '2026-10-30T17:20:07.235247+00:00'};
    await page.addInitScript(installApiStub, stale); await page.goto('/');
    const header = page.locator('.conversation-header');
    await expect(header).toContainText('清单已过期');
    await expect(header).toContainText('上次读取：2026-10-30 17:20（UTC）');
    // It is still an observation with no models, not "unobserved": the reason and the block stay.
    await expect(header).toContainText('没有报告任何可用模型');
    await expect(page.locator('.composer .composer-blocked')).toContainText('过期');
    await expect(send(page)).toBeDisabled();
    await expect(page.getByRole('button', {name: '重新读取', exact: true})).toBeVisible();
});

for (const state of ['FAILED', 'NOT_OBSERVED'] as const) {
    test(`a ${state} directory is not shown as an observed empty one`, async ({page}) => {
        const data = editable();
        data.catalog = {...data.catalog, state, models: [], thoughtLevels: [],
            error: state === 'FAILED' ? 'offline' : null,
            ...(state === 'NOT_OBSERVED' ? {observedAt: null} : {})};
        await page.addInitScript(installApiStub, data); await page.goto('/');
        const header = page.locator('.conversation-header');
        await expect(header).not.toContainText('已观察但无可用模型');
        if (state === 'FAILED') {
            // The provider's own reason must reach the user, not only a generic "failed".
            await expect(page.locator('.composer .composer-blocked')).toContainText('offline');
        } else {
            await expect(header).toContainText('正在读取 CLI 能力');
        }
        await expect(send(page)).toBeDisabled();
    });
}
