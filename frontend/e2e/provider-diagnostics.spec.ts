import {expect, test, type Page} from '@playwright/test';
import {installApiStub, type StubState} from './api-stub';
import {API_FIXTURES} from './fixtures';

/**
 * F2c：把已冻结的 `capabilities` / `capabilityBaselineVersion` / `catalog.diagnostics` 接到真实类型上。
 *
 * <p>三条边界必须由界面自己守住：
 * <ul>
 *   <li>没有在映射里出现的键是**未验证**，既不是"支持"也不是"不支持"；</li>
 *   <li>只有契约里那六个错误码能换成具体句子，未识别的码只能说"最近一次检查失败"，不猜阶段；</li>
 *   <li>能力未验证**不阻止**服务端真实发来的权限请求——能力说明讲的是证据范围，不是本次账号或本次运行。</li>
 * </ul>
 *
 * <p>这些用例由模拟 REST 驱动，只证明界面行为，不是 DSH 验收。
 */

const api = (page: Page) => page.evaluate(() => (window as unknown as {__e2eApi: StubState}).__e2eApi);

function withContractFacts() {
    const data = structuredClone(API_FIXTURES);
    data.providers[0] = {
        ...data.providers[0],
        capabilityBaselineVersion: 'baseline-1',
        capabilities: {
            MESSAGE_STREAM: {support: 'SUPPORTED', detail: '合成测试覆盖'},
            APPROVAL: {support: 'UNVERIFIED', detail: '尚无真实权限请求证据'},
            USER_INPUT: {support: 'UNSUPPORTED', detail: '本期接入不提供'},
        },
    };
    data.catalog = {
        ...data.catalog,
        diagnostics: {
            errorCode: null,
            checkedAt: '2026-10-30T17:20:07Z',
            executablePath: 'C:/tools/dsh.cmd',
            cliVersionSource: 'cli-version-command',
            runtimeUser: 'runner',
            configHome: '/home/runner/.dsh',
            profile: 'acp',
            persistenceRoot: '/home/runner/.dsh/sessions',
        },
    };
    return data;
}

async function openPanel(page: Page) {
    await page.locator('.rail-advanced').click();
    return page.getByRole('dialog', {name: '高级与诊断'});
}

test('declared capabilities show three distinct states and leave unnamed keys unverified', async ({page}) => {
    await page.addInitScript(installApiStub, withContractFacts());
    await page.goto('/');
    const panel = await openPanel(page);
    await expect(panel).toContainText('基线 baseline-1');
    await expect(panel).toContainText('能力：1 支持 · 1 不支持 · 8 未验证');
    await panel.getByText('能力明细').click();
    const details = panel.locator('.advanced-capabilities');
    const approval = details.locator('li', {hasText: 'APPROVAL'});
    await expect(approval).toContainText('未验证');
    await expect(approval).toContainText('尚无真实权限请求证据');
    // A person reads the Chinese name; the protocol key stays as secondary information.
    await expect(approval).toContainText('权限审批');
    await expect(details.locator('li', {hasText: 'USER_INPUT'})).toContainText('不支持');
    await expect(details.locator('li', {hasText: 'USER_INPUT'})).toContainText('原生选择题');
    // A key nobody named is unverified, never "unsupported" and never "supported".
    await expect(details.locator('li', {hasText: 'RESUME'})).toContainText('未验证');
    await expect(details.locator('li', {hasText: 'RESUME'})).toContainText('会话恢复');
});

test('the structured probe facts are shown as facts, with the check time in UTC', async ({page}) => {
    await page.addInitScript(installApiStub, withContractFacts());
    await page.goto('/');
    const panel = await openPanel(page);
    const section = panel.locator('.advanced-panel > section', {hasText: '最近一次检查'});
    await expect(section).toContainText('C:/tools/dsh.cmd');
    await expect(section).toContainText('acp');
    await expect(section).toContainText('2026-10-30 17:20（UTC）');
    await expect(section).toContainText('runner');
});

test('an unrecognised probe error code is a generic failure, not a guessed stage', async ({page}) => {
    const data = withContractFacts();
    data.catalog = {
        ...data.catalog,
        state: 'FAILED',
        error: 'provider refused',
        diagnostics: {...data.catalog.diagnostics!, errorCode: 'some_plugin_code'},
    };
    await page.addInitScript(installApiStub, data);
    await page.goto('/');
    const panel = await openPanel(page);
    const section = panel.locator('.advanced-panel > section', {hasText: '最近一次检查'});
    await expect(section).toContainText('未识别');
    await expect(section).not.toContainText('没有找到');
    await expect(section).not.toContainText('未能启动');
    // The code itself stays visible so it can be reported; it is not translated into a stage claim.
    await expect(section).toContainText('some_plugin_code');
});

test('a probe that reported nothing says so instead of looking connected', async ({page}) => {
    const data = withContractFacts();
    // No diagnostics *and* no top-level version: there is genuinely nothing to show.
    data.catalog = {...data.catalog, diagnostics: null, cliVersion: null};
    await page.addInitScript(installApiStub, data);
    await page.goto('/');
    const panel = await openPanel(page);
    const section = panel.locator('.advanced-panel > section', {hasText: '最近一次检查'});
    await expect(section).toContainText('没有返回结构化诊断');
    await expect(section).not.toContainText('C:/tools/dsh.cmd');

    // A project that was never observed says that, not "no models".
    const never = withContractFacts();
    never.catalog = {...never.catalog, state: 'NOT_OBSERVED', observedAt: null, diagnostics: null};
    const second = await page.context().newPage();
    await second.addInitScript(installApiStub, never);
    await second.goto('/');
    const otherPanel = await openPanel(second);
    await expect(otherPanel.locator('.advanced-panel > section', {hasText: '最近一次检查'}))
        .toContainText('还没有观察过这个执行器');
});

test('a READY catalogue without diagnostics still shows its top-level version', async ({page}) => {
    // The real model-scoped shape: state READY and cliVersion present, but no diagnostics object at all.
    const data = withContractFacts();
    data.catalog = {...data.catalog, state: 'READY', stale: false, diagnostics: null,
        cliVersion: '0.2.1-rc.5'};
    await page.addInitScript(installApiStub, data);
    await page.goto('/');
    const section = (await openPanel(page)).locator('.advanced-panel > section', {hasText: '最近一次检查'});
    await expect(section).toContainText('程序版本');
    await expect(section).toContainText('0.2.1-rc.5');
    // The other facts were not returned with this read: say so instead of inventing them.
    await expect(section).toContainText('只返回了程序版本');
    const labels = await section.locator('.advanced-diagnostics li span').evaluateAll(
        nodes => nodes.filter(node => node.classList.contains('advanced-meta')).map(node => node.textContent?.trim()));
    expect(labels).toEqual(['程序版本']);
});

test('an unknown probe code shows the server’s own sentence as well as the generic failure', async ({page}) => {
    const data = withContractFacts();
    data.catalog = {...data.catalog, state: 'FAILED', error: 'the provider refused the handshake token',
        diagnostics: {...data.catalog.diagnostics!, errorCode: 'some_plugin_code'}};
    await page.addInitScript(installApiStub, data);
    await page.goto('/');
    const section = (await openPanel(page)).locator('.advanced-panel > section', {hasText: '最近一次检查'});
    await expect(section).toContainText('未识别');
    await expect(section).toContainText('执行器报告的说明：the provider refused the handshake token');

    // A code the contract names does not need the raw sentence repeated.
    const known = withContractFacts();
    known.catalog = {...known.catalog, state: 'FAILED', error: 'dsh not found',
        diagnostics: {...known.catalog.diagnostics!, errorCode: 'provider_not_installed'}};
    const page2 = await page.context().newPage();
    await page2.addInitScript(installApiStub, known);
    await page2.goto('/');
    const knownSection = (await openPanel(page2)).locator('.advanced-panel > section', {hasText: '最近一次检查'});
    await expect(knownSection).toContainText('没有找到这个执行器的程序');
    await expect(knownSection).not.toContainText('执行器报告的说明');
});

test('the reported version is shown with the source that produced it', async ({page}) => {
    const data = withContractFacts();
    data.catalog = {...data.catalog, cliVersion: '1.4.0', diagnostics: {
        ...data.catalog.diagnostics!, cliVersionSource: 'protocol'}};
    await page.addInitScript(installApiStub, data);
    await page.goto('/');
    const section = (await openPanel(page)).locator('.advanced-panel > section', {hasText: '最近一次检查'});
    await expect(section).toContainText('程序版本');
    await expect(section).toContainText('1.4.0');
    await expect(section).toContainText('协议握手报告');
    // The bridge version is never presented as the CLI binary's own version.
    await expect(section).not.toContainText('执行器自身报告的版本');
});

for (const width of [320, 390, 430, 1440] as const) {
    test(`at ${width}px the diagnostics stay readable and the capability list is keyboard-operable`, async ({page}) => {
        const data = withContractFacts();
        data.catalog = {...data.catalog, diagnostics: {...data.catalog.diagnostics!,
            executablePath: `C:/${'very-long-directory-name/'.repeat(6)}dsh.cmd`,
            persistenceRoot: `/${'sessions-segment/'.repeat(8)}native-root`,
            errorCode: 'catalog_stop_unconfirmed'}};
        await page.addInitScript(installApiStub, data);
        await page.goto('/');
        // The drawer is reached through the mobile navigation on phones (covered elsewhere); this case is
        // about the panel's own layout and keyboard use, so it is opened where the rail is visible.
        const panel = await openPanel(page);
        await page.setViewportSize({width, height: width === 1440 ? 900 : 844});
        await expect(panel).toBeVisible();
        // Keyboard: focus the summary and open the details with Enter; no pointer needed.
        const summary = panel.locator('.advanced-capabilities summary');
        await summary.focus();
        await page.keyboard.press('Enter');
        await expect(panel.locator('.advanced-capabilities details')).toHaveAttribute('open', '');
        await expect(panel.locator('.advanced-capabilities li').first()).toBeVisible();
        // Nothing the drawer renders may push the page sideways.
        const overflow = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
        expect(overflow, 'no horizontal overflow').toBeLessThanOrEqual(1);
        const row = await panel.locator('.advanced-diagnostics li').first().boundingBox();
        expect(row).not.toBeNull();
        expect(row!.x).toBeGreaterThanOrEqual(-1);
        expect(row!.x + row!.width).toBeLessThanOrEqual(width + 1);
    });
}

test('a stale catalogue shows both the probe time and the older observation time', async ({page}) => {
    const data = withContractFacts();
    data.catalog = {...data.catalog, stale: true, observedAt: '2026-10-28T09:05:00Z',
        diagnostics: {...data.catalog.diagnostics!, checkedAt: '2026-10-30T17:20:07Z',
            errorCode: 'catalog_discovery_timed_out'}};
    await page.addInitScript(installApiStub, data);
    await page.goto('/');
    const section = (await openPanel(page)).locator('.advanced-panel > section', {hasText: '最近一次检查'});
    // Both facts are shown: when the probe ran, and when the list that is still on screen was observed.
    await expect(section).toContainText('2026-10-30 17:20（UTC）');
    await expect(section).toContainText('2026-10-28 09:05（UTC）');
    await expect(section).toContainText('过期');
});

test('an unverified approval capability never blocks a permission request the server sent', async ({page}) => {
    const data = withContractFacts();
    const selected = Object.values(data.conversationsByProject)[0][0];
    const snapshot = data.snapshotsByConversation[selected.conversationId];
    // The decision is only answerable while its run is live; the page reads that from the snapshot.
    snapshot.runs = [{
        runId: 'e0000000-0000-4000-8000-0000000000aa',
        projectId: selected.projectId,
        conversationId: selected.conversationId,
        admissionSeq: 1,
        state: 'RUNNING',
        revision: 1,
        outputComplete: false,
        startedAt: '2026-10-31T00:00:00Z',
    }];
    snapshot.decisions = [{
        decisionId: 'd0000000-0000-4000-8000-0000000000aa',
        runId: 'e0000000-0000-4000-8000-0000000000aa',
        kind: 'permission',
        question: '允许执行这条命令吗？',
        options: [{id: 'allow_once', label: '允许一次'}, {id: 'reject', label: '拒绝'}],
        deliveryState: 'QUEUED',
    }];
    await page.addInitScript(installApiStub, data);
    await page.goto('/');

    const card = page.locator('.decision-card').first();
    await expect(card).toContainText('允许执行这条命令吗？');
    await card.getByRole('radio', {name: '允许一次'}).click();
    const submit = card.getByRole('button', {name: '提交回答'});
    await expect(submit).toBeEnabled();
    await submit.click();
    await expect.poll(async () => (await api(page)).calls
        .filter(call => call.includes('/answer')).length).toBe(1);
    await expect(card).toContainText('已提交');
});
