import {expect, test} from '@playwright/test';
import {installApiStub, type StubState} from './api-stub';
import {API_FIXTURES} from './fixtures';

function containerCodex() {
    const data = structuredClone(API_FIXTURES);
    data.providers.find(p => p.providerId === 'codex')!.supportedApprovalModes = ['full-access'];
    return data;
}

test('fresh container Codex visibly selects only full access and sends that explicit choice', async ({page}) => {
    const data = containerCodex();
    await page.addInitScript(installApiStub, data); await page.goto('/');
    const approval = page.getByRole('button', {name: '这一轮的审批模式', exact: true});
    await expect(approval).toContainText('完全访问');
    await expect(approval).toBeDisabled();
    await expect(page.locator('.composer')).toContainText('Docker：仅完全访问');
    await page.locator('.composer textarea').fill('explicit container capability');
    await page.getByRole('button', {name: '发送', exact: true}).click();
    await expect.poll(() => page.evaluate(() => (window as unknown as {__e2eApi: StubState}).__e2eApi.submissions.length)).toBe(1);
    const requests = await page.evaluate(() => (window as unknown as {__e2eApi: StubState}).__e2eApi.submissions);
    expect(requests[0].body).toMatchObject({execution: {approvalMode: 'full-access'}});
});

test('container approval gating leaves the conversation list lifecycle usable', async ({page}) => {
    // 同一页上两个事实必须共存：审批模式被容器收窄（仅完全访问），列表/回收站生命周期照常可用。
    const data = containerCodex();
    await page.addInitScript(installApiStub, data);
    await page.goto('/');
    await expect(page.getByRole('button', {name: '这一轮的审批模式', exact: true})).toBeDisabled();
    const projectId = data.projects[0].projectId;
    const first = data.conversationsByProject[projectId][0];
    const row = page.locator(`.conversation-item[title="${first.title.replaceAll('"', '\\"')}"]`);
    await expect(row).toHaveCount(1);
    await page.getByRole('button', {name: `${first.title} 的操作`}).click();
    await page.getByRole('option', {name: '移入回收站'}).click();
    const dialog = page.getByRole('dialog', {name: '移入回收站'});
    await dialog.getByRole('button', {name: '移入回收站'}).click();
    await expect(dialog).toHaveCount(0);
    await expect(row).toHaveCount(0);
    const entry = page.locator('.conversation-trash-entry');
    await expect(entry).toHaveAttribute('aria-label', /回收站，1 条/);
    await entry.click();
    const panel = page.getByRole('dialog', {name: '回收站'});
    await expect(panel.locator('.trash-item')).toHaveCount(1);
    await expect(panel.locator('.trash-restore')).toBeEnabled();
    await panel.getByRole('button', {name: '关闭', exact: true}).click();
    await expect(panel).toHaveCount(0);
    // 审批模式仍然是容器事实：回收站开关不影响它。
    await expect(page.getByRole('button', {name: '这一轮的审批模式', exact: true})).toBeDisabled();
});

test('restored restricted request cannot be retried as full access', async ({page}) => {
    const data = containerCodex();
    const conversationId = data.conversationsByProject[data.projects[0].projectId][0].conversationId;
    await page.addInitScript(installApiStub, data);
    await page.addInitScript(({conversationId}) => {
        sessionStorage.setItem(`am.submit-intent.${conversationId}`, JSON.stringify({conversationId,
            key: 'pending-restricted', status: 'PENDING', body: {text: 'old read only request', execution: {approvalMode: 'read-only'}}}));
    }, {conversationId});
    await page.goto('/');
    await expect(page.getByRole('button', {name: '重试原消息', exact: true})).toBeDisabled();
    await expect(page.locator('.composer')).toContainText('原消息的审批模式不受当前部署支持');
    expect(await page.evaluate(() => (window as unknown as {__e2eApi: StubState}).__e2eApi.submissions.length)).toBe(0);
    const stored = await page.evaluate(id => JSON.parse(sessionStorage.getItem(`am.submit-intent.${id}`)!), conversationId);
    expect(stored.body.execution.approvalMode).toBe('read-only');
});
