import {expect, test, type Page} from '@playwright/test';
import {installApiStub} from './api-stub';
import {API_FIXTURES, type ApiFixtures} from './fixtures';

/**
 * U2-02：已固定的模型在协议里可能是一长串 route。
 *
 * <p>浏览器实测：1440 首次加载这样的会话时，芯片宽约 1236px，页面 scrollWidth 比视口多 525px，
 * 标题被挤成 0 宽、档位/状态/变更入口跑到视口外。这里用同一份夹具重新量：整页不横向溢出，
 * 这四个控件都在视口内且宽度非 0，完整 token 仍然可读（换行，而不是截断或只有 hover 提示）。
 *
 * <p>模拟 REST + 真实 dist；不是 DSH 验收。
 */

const LONG_ROUTE = `dsh-route:${'extremely-long-provider-route-segment/'.repeat(5)}deepseek-chat`;

/** 一份把首个会话冻结在超长 route 上的夹具；`thoughtLevel` 是空字符串这个真实 token。 */
function lockedLongRoute(): ApiFixtures {
    const data = structuredClone(API_FIXTURES);
    const row = Object.values(data.conversationsByProject)[0][0];
    row.executionState = 'LOCKED';
    row.modelId = LONG_ROUTE;
    row.thoughtLevel = '';
    return data;
}

async function layout(page: Page) {
    return page.evaluate(() => {
        const rect = (node: Element | null) => {
            if (!node) return null;
            const box = node.getBoundingClientRect();
            return {x: box.x, width: box.width, right: box.right};
        };
        const values = Array.from(document.querySelectorAll<HTMLElement>('.conversation-header .menu-value'));
        return {
            scrollWidth: document.documentElement.scrollWidth,
            innerWidth: window.innerWidth,
            title: rect(document.querySelector('.conversation-title-button')),
            model: rect(values[0] ?? null),
            effort: rect(values[1] ?? null),
            phase: rect(document.querySelector('.conversation-header .phase')),
            changes: rect(document.querySelector('.conversation-header button[aria-label="变更"]')),
            modelText: values[0]?.textContent ?? '',
        };
    });
}

for (const width of [1440, 430, 390, 320]) {
    test(`超长固定 route 在 ${width}px 不撑破页面，控件与完整 token 都还在`, async ({page}) => {
        await page.setViewportSize({width, height: 900});
        await page.addInitScript(installApiStub, lockedLongRoute());
        await page.goto('/');
        await expect(page.locator('.conversation-header')).toContainText('deepseek-chat');

        const metrics = await layout(page);
        expect(metrics.scrollWidth).toBeLessThanOrEqual(metrics.innerWidth);

        for (const control of [metrics.title, metrics.model, metrics.phase, metrics.changes]) {
            expect(control).not.toBeNull();
            expect(control!.width).toBeGreaterThan(0);
            expect(control!.right).toBeLessThanOrEqual(width + 0.5);
        }
        // The route itself is not rewritten, truncated or hidden behind a hover-only title.
        expect(metrics.modelText).toBe(LONG_ROUTE);
        expect(metrics.effort?.width).toBeGreaterThan(0);
        await expect(page.locator('.conversation-header')).toContainText('Provider 默认');
    });
}
