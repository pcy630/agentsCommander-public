import {expect, test, type Locator, type Page} from '@playwright/test';
import {installApiStub, type StubState} from './api-stub';
import {API_FIXTURES, type ApiFixtures} from './fixtures';

/**
 * F2 复审（F2-M1 / F2-M2 / F2-m2）与 U2-01 的受控浏览器回归。
 *
 * <ul>
 *   <li>M1：诊断属于 provider/project/model 三元组——同一 provider 的两个模型各有自己的检查记录，LOCKED 用冻结值；</li>
 *   <li>M2：本次检查的结构化事实、服务端去敏说明、目录状态各自独立显示，任一为空不掩盖其它；</li>
 *   <li>m2：注册表里没有的执行器不发目录 GET，切换后回注册表能恢复；</li>
 *   <li>U2-01：四个宽度从真实入口打开面板，初始焦点、Tab 围限、Escape/关闭回焦都在顶层。</li>
 * </ul>
 *
 * <p>全部由模拟 REST 驱动，只证明界面行为，不是 DSH 验收。
 */

const api = (page: Page) => page.evaluate(() => (window as unknown as {__e2eApi: StubState}).__e2eApi);
const catalogGets = async (page: Page) => (await api(page)).calls
    .filter(call => call.includes('/catalog') && !call.includes('/refresh'));

const probeSection = (panel: Locator): Locator =>
    panel.locator('.advanced-panel > section', {hasText: '最近一次检查'});

/** The first fixture conversation — the one the page selects on load. */
function firstRow(data: ApiFixtures) {
    return Object.values(data.conversationsByProject)[0][0];
}

function editable(): ApiFixtures {
    const data = structuredClone(API_FIXTURES);
    firstRow(data).executionState = 'EDITABLE';
    firstRow(data).modelId = null;
    firstRow(data).thoughtLevel = null;
    return data;
}

function facts(checkedAt: string, errorCode: string | null, state: 'READY' | 'FAILED' | 'NOT_OBSERVED') {
    return {
        state,
        errorCode,
        checkedAt,
        executablePath: 'C:/tools/dsh.cmd',
        cliVersionSource: 'cli-version-command',
        runtimeUser: 'runner',
        configHome: '/home/runner/.dsh',
        profile: 'acp',
        persistenceRoot: '/home/runner/.dsh/sessions',
    };
}

/** 同一 provider 下模型 A 失败、模型 B 正常：诊断必须跟着请求的模型走。 */
function withModelFacts(): ApiFixtures {
    const data = editable();
    data.catalogByModel = {
        'gpt-5-codex': {...data.catalog, state: 'FAILED', error: null,
            diagnostics: facts('2026-10-31T08:00:00Z', 'provider_not_installed', 'FAILED')},
        'gpt-5-codex-mini': {...data.catalog, state: 'READY', error: null,
            diagnostics: facts('2026-10-31T09:30:00Z', null, 'READY')},
    };
    return data;
}

async function chooseModel(page: Page, label: string): Promise<void> {
    await page.getByRole('button', {name: '这一会话的模型', exact: true}).click();
    await page.locator('.menu-item')
        .filter({has: page.locator('.menu-item-label', {hasText: new RegExp(`^${label}$`)})})
        .click();
}

async function openPanel(page: Page): Promise<Locator> {
    await page.locator('.rail-advanced').click();
    const panel = page.getByRole('dialog', {name: '高级与诊断'});
    await expect(panel).toBeVisible();
    return panel;
}

async function closePanel(page: Page): Promise<void> {
    await page.getByRole('dialog', {name: '高级与诊断'}).getByRole('button', {name: '关闭', exact: true}).click();
    await expect(page.getByRole('dialog', {name: '高级与诊断'})).toHaveCount(0);
}

/* ------------------------------ F2-M1：诊断的模型上下文 ------------------------------ */

test('两个模型各有自己的检查记录，读取时带上原始模型 token', async ({page}) => {
    await page.addInitScript(installApiStub, withModelFacts());
    await page.goto('/');

    await chooseModel(page, 'GPT-5 Codex');
    const first = await openPanel(page);
    await expect(probeSection(first)).toContainText('2026-10-31 08:00（UTC）');
    await expect(probeSection(first)).toContainText('没有找到');
    expect((await catalogGets(page)).some(call => call.includes('modelId=gpt-5-codex'))).toBe(true);
    await closePanel(page);

    await chooseModel(page, 'GPT-5 Codex Mini');
    const second = await openPanel(page);
    await expect(probeSection(second)).toContainText('2026-10-31 09:30（UTC）');
    await expect(probeSection(second)).not.toContainText('没有找到');
    expect((await catalogGets(page)).some(call => call.includes('modelId=gpt-5-codex-mini'))).toBe(true);
});

test('LOCKED 会话按冻结的模型 token 读取检查记录', async ({page}) => {
    const data = withModelFacts();
    firstRow(data).executionState = 'LOCKED';
    firstRow(data).modelId = 'gpt-5-codex-mini';
    firstRow(data).thoughtLevel = '';
    await page.addInitScript(installApiStub, data);
    await page.goto('/');

    const panel = await openPanel(page);
    await expect(probeSection(panel)).toContainText('2026-10-31 09:30（UTC）');
    await expect(probeSection(panel)).not.toContainText('没有找到');
    expect((await catalogGets(page)).some(call => call.includes('modelId=gpt-5-codex-mini'))).toBe(true);
});

test('另一个页面冻结会话后，面板改读冻结模型的记录；模型回来后又读回来', async ({page}) => {
    await page.clock.install();
    await page.addInitScript(installApiStub, withModelFacts());
    await page.goto('/');
    await chooseModel(page, 'GPT-5 Codex');
    const panel = await openPanel(page);
    await expect(probeSection(panel)).toContainText('2026-10-31 08:00（UTC）');

    // Another tab's first accepted message froze this conversation at a different model.
    await page.evaluate(() => {
        const data = (window as unknown as {__e2eData: ApiFixtures}).__e2eData;
        const row = Object.values(data.conversationsByProject)[0][0];
        row.executionState = 'LOCKED';
        row.modelId = 'gpt-5-codex-mini';
    });
    await page.clock.fastForward(4100);
    await expect(probeSection(panel)).toContainText('2026-10-31 09:30（UTC）');
    expect((await catalogGets(page)).some(call => call.includes('modelId=gpt-5-codex-mini'))).toBe(true);
});

test('上一个模型的迟到回答不会变成当前模型的检查记录', async ({page}) => {
    const data = withModelFacts();
    data.catalogDelayByModel = {'gpt-5-codex': 1200};
    await page.addInitScript(installApiStub, data);
    await page.goto('/');

    await chooseModel(page, 'GPT-5 Codex');
    const slow = await openPanel(page);
    await expect(probeSection(slow)).toContainText('正在读取最近一次检查记录');
    await closePanel(page);

    await chooseModel(page, 'GPT-5 Codex Mini');
    const panel = await openPanel(page);
    await expect(probeSection(panel)).toContainText('2026-10-31 09:30（UTC）');
    await page.waitForTimeout(1500);
    // The slow answer for model A finally arrived, but this panel is not model A's.
    await expect(probeSection(panel)).not.toContainText('没有找到');
    await expect(probeSection(panel)).toContainText('2026-10-31 09:30（UTC）');
});

/* ------------------------------ F2-M2：事实、说明与目录状态各自成立 ------------------------------ */

function withCatalog(overrides: Partial<ApiFixtures['catalog']>): ApiFixtures {
    const data = editable();
    data.catalog = {...data.catalog, ...overrides};
    return data;
}

test('目录从未观察过，但这次检查失败过：检查时间与错误仍然显示', async ({page}) => {
    const data = withCatalog({state: 'NOT_OBSERVED', observedAt: null,
        diagnostics: facts('2026-10-31T07:45:00Z', 'provider_not_installed', 'NOT_OBSERVED')});
    await page.addInitScript(installApiStub, data);
    await page.goto('/');
    const section = probeSection(await openPanel(page));
    await expect(section).toContainText('2026-10-31 07:45（UTC）');
    await expect(section).toContainText('没有找到');
    // It says the catalogue is empty — not that there is no evidence of anything.
    await expect(section).toContainText('还没有观察过这个执行器');
    await expect(section).not.toContainText('没有任何检查');
});

test('读取失败但没有结构化诊断：服务端去敏说明仍然显示', async ({page}) => {
    const data = withCatalog({state: 'FAILED', error: 'the provider refused to start (exit 2)', diagnostics: null});
    await page.addInitScript(installApiStub, data);
    await page.goto('/');
    const section = probeSection(await openPanel(page));
    await expect(section).toContainText('执行器报告的说明：the provider refused to start (exit 2)');
    await expect(section).toContainText('没有返回结构化诊断');
    await expect(section).toContainText('这次读取模型与能力失败');
});

test('空的诊断对象不会让面板空白，也不假装有事实', async ({page}) => {
    const data = withCatalog({state: 'FAILED', error: 'no structured result',
        diagnostics: {} as ApiFixtures['catalog']['diagnostics']});
    await page.addInitScript(installApiStub, data);
    await page.goto('/');
    const section = probeSection(await openPanel(page));
    await expect(section).toContainText('执行器报告的说明：no structured result');
    await expect(section).toContainText('这次读取模型与能力失败');
    // 空对象里没有任何检查字段：不能编造“检查于”，只能显示真正有的东西（程序版本）。
    await expect(section).not.toContainText('检查于');
    await expect(section).toContainText('程序版本');
});

test('读取失败但仍有旧清单：新检查时间与旧观测时间同时显示', async ({page}) => {
    const data = withCatalog({state: 'FAILED', stale: false, error: 'discovery timed out',
        observedAt: '2026-10-28T09:05:00Z',
        diagnostics: facts('2026-10-31T10:15:00Z', 'catalog_discovery_timed_out', 'FAILED')});
    await page.addInitScript(installApiStub, data);
    await page.goto('/');
    const section = probeSection(await openPanel(page));
    await expect(section).toContainText('2026-10-31 10:15（UTC）');
    await expect(section).toContainText('2026-10-28 09:05（UTC）');
    await expect(section).toContainText('不是同一个时刻');
});

test('成功目录没有诊断时只说明这一点，不编造检查事实', async ({page}) => {
    const data = withCatalog({state: 'READY', stale: false, error: null, diagnostics: null});
    await page.addInitScript(installApiStub, data);
    await page.goto('/');
    const section = probeSection(await openPanel(page));
    await expect(section).toContainText('没有返回结构化诊断');
    await expect(section).not.toContainText('读取模型与能力失败');
    await expect(section).not.toContainText('过期');
});

/* ------------------------------ F2-m2：注册表成员关系 ------------------------------ */

test('注册表里没有的执行器不发目录 GET，并保留原 id 说明不可用', async ({page}) => {
    const data = editable();
    firstRow(data).providerId = 'removed';
    data.snapshotsByConversation[firstRow(data).conversationId].conversation.providerId = 'removed';
    await page.addInitScript(installApiStub, data);
    await page.goto('/');
    const panel = await openPanel(page);
    await expect(probeSection(panel)).toContainText('已经不在注册表里');
    await expect(probeSection(panel)).toContainText('removed');
    expect((await catalogGets(page)).filter(call => call.includes('/removed/'))).toEqual([]);
});

test('面板打开时执行器被移除：停止读取并说明；回到注册表后恢复读取', async ({page}) => {
    await page.clock.install();
    await page.addInitScript(installApiStub, withModelFacts());
    await page.goto('/');
    const panel = await openPanel(page);
    await expect(probeSection(panel)).toContainText('程序版本');

    await page.evaluate(() => {
        const data = (window as unknown as {__e2eData: ApiFixtures}).__e2eData;
        const row = Object.values(data.conversationsByProject)[0][0];
        row.providerId = 'removed';
    });
    await page.clock.fastForward(4100);
    await expect(probeSection(panel)).toContainText('已经不在注册表里');
    const afterRemoval = (await catalogGets(page)).filter(call => call.includes('/removed/'));
    expect(afterRemoval).toEqual([]);

    // Re-registering the same executor id brings the facts back rather than leaving a dead panel.
    await page.evaluate(() => {
        const data = (window as unknown as {__e2eData: ApiFixtures}).__e2eData;
        const row = Object.values(data.conversationsByProject)[0][0];
        row.providerId = 'codex';
    });
    await page.clock.fastForward(4100);
    await expect(probeSection(panel)).not.toContainText('已经不在注册表里');
    await expect(probeSection(panel)).toContainText('程序版本');
    expect((await catalogGets(page)).filter(call => call.includes('/codex/catalog')).length).toBeGreaterThan(0);
});

/* ------------------------------ U2-01：顶层焦点 ------------------------------ */

/** 从真实导航入口打开高级面板：手机上先开抽屉，桌面直接点侧栏。 */
async function openAdvancedFromNavigation(page: Page): Promise<Locator> {
    const toggle = page.getByRole('button', {name: '项目与会话'});
    if (await toggle.isVisible()) {
        await toggle.click();
        if (!(await page.locator('.rail-advanced').isVisible())) {
            await page.locator('.nav-drawer-back').first().click();
        }
    }
    return openPanel(page);
}

/** 面板里有一个原生 `<details>`：它的 summary 是浏览器原生可聚焦项，Tab 顺序必须包含它。 */
function withDisclosure(): ApiFixtures {
    const data = editable();
    data.providers[0] = {...data.providers[0], capabilityBaselineVersion: 'baseline-1',
        capabilities: {MESSAGE_STREAM: {support: 'SUPPORTED', detail: '合成测试覆盖'}}};
    return data;
}

/** 焦点落在哪个可操作项上，用它的可访问名表示（顺序断言要能读出来）。 */
function focused(page: Page): Promise<string> {
    return page.evaluate(() => {
        const node = document.activeElement as HTMLElement | null;
        if (!node || node === document.body) return 'body';
        const label = node.getAttribute('aria-label');
        if (label) return label;
        return node.tagName === 'SUMMARY' ? '能力明细' : (node.textContent ?? '').trim();
    });
}

function disclosureOpen(page: Page): Promise<boolean | null> {
    return page.evaluate(() => document.querySelector<HTMLDetailsElement>('.advanced-capabilities details')?.open ?? null);
}

const insidePanel = (page: Page) => page.evaluate(() =>
    Boolean(document.querySelector('.advanced-panel')?.contains(document.activeElement)));

for (const width of [320, 390, 430, 1440]) {
    test(`打开高层就接管键盘：${width}px 完整 Tab/Shift+Tab 顺序`, async ({page}) => {
        await page.setViewportSize({width, height: 900});
        await page.addInitScript(installApiStub, withDisclosure());
        await page.goto('/');
        const panel = await openAdvancedFromNavigation(page);

        // 焦点进入面板本身，不需要先手动 focus 任何 summary。
        await expect(panel.getByRole('button', {name: '关闭', exact: true})).toBeFocused();

        // 正向全序：关闭 → 能力明细 SUMMARY → 打开历史档案 → 关闭。
        await page.keyboard.press('Tab');
        expect(await focused(page), '第二个 Tab 位必须是原生 summary').toBe('能力明细');
        // 原生语义：Enter 展开；展开后 Tab 顺序不变（内容是列表，不是额外控件）。
        await page.keyboard.press('Enter');
        expect(await disclosureOpen(page)).toBe(true);
        await page.keyboard.press('Tab');
        expect(await focused(page)).toBe('打开历史档案');
        await page.keyboard.press('Tab');
        expect(await focused(page), '最后一项 Tab 回到关闭').toBe('关闭');
        expect(await insidePanel(page)).toBe(true);

        // 反向全序：关闭 → 打开历史档案 → 能力明细 → 关闭。
        await page.keyboard.press('Shift+Tab');
        expect(await focused(page)).toBe('打开历史档案');
        await page.keyboard.press('Shift+Tab');
        expect(await focused(page)).toBe('能力明细');
        await page.keyboard.press('Shift+Tab');
        expect(await focused(page), '第一项 Shift+Tab 回到最后一项').toBe('关闭');
        expect(await insidePanel(page)).toBe(true);

        // 再收起：仍是同一个原生顺序，没有因为展开/收起而丢一环。
        await page.keyboard.press('Tab');
        expect(await focused(page)).toBe('能力明细');
        await page.keyboard.press('Enter');
        expect(await disclosureOpen(page)).toBe(false);
        await page.keyboard.press('Tab');
        expect(await focused(page)).toBe('打开历史档案');

        // Escape 只关顶层：手机上底层抽屉不能被一起关掉；关闭后焦点回到可见入口。
        await page.keyboard.press('Escape');
        await expect(page.getByRole('dialog', {name: '高级与诊断'})).toHaveCount(0);
        if (width < 1080) await expect(page.locator('.nav-drawer-overlay')).toBeVisible();
        await expect(page.locator('.rail-advanced')).toBeFocused();

        // 指针关闭同样回焦。
        const again = await openPanel(page);
        await again.getByRole('button', {name: '关闭', exact: true}).click();
        await expect(page.getByRole('dialog', {name: '高级与诊断'})).toHaveCount(0);
        await expect(page.locator('.rail-advanced')).toBeFocused();
    });
}

test('历史档案是真正的顶层：只有它收到 Escape，关闭后焦点回到打开它的按钮', async ({page}) => {
    await page.setViewportSize({width: 1440, height: 900});
    await page.addInitScript(installApiStub, withModelFacts());
    await page.goto('/');
    const panel = await openAdvancedFromNavigation(page);

    const trigger = panel.getByRole('button', {name: '打开历史档案'});
    await trigger.click();
    const archive = page.getByRole('dialog', {name: '历史档案'});
    await expect(archive).toBeVisible();
    await expect(archive.getByRole('button', {name: '关闭历史档案'})).toBeFocused();

    await page.keyboard.press('Tab');
    expect(await page.evaluate(() =>
        Boolean(document.querySelector('.history-panel')?.contains(document.activeElement)))).toBe(true);

    // Escape 关掉的只是档案：面板还在，焦点回到打开档案的那个按钮。
    await page.keyboard.press('Escape');
    await expect(page.getByRole('dialog', {name: '历史档案'})).toHaveCount(0);
    await expect(page.getByRole('dialog', {name: '高级与诊断'})).toBeVisible();
    await expect(trigger).toBeFocused();

    await page.keyboard.press('Escape');
    await expect(page.getByRole('dialog', {name: '高级与诊断'})).toHaveCount(0);
    await expect(page.locator('.rail-advanced')).toBeFocused();
});
