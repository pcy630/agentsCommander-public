import {test, expect} from '@playwright/test';

/**
 * Actual-browser evidence for the FE-11 read-only fixture.
 *
 * <p>This is not the real Host suite: the page is a static Vite build served on loopback and contains no
 * API stub or business callback. It records geometry, keyboard focus, text selection and screenshots for
 * the component only. IME, screen reader, real Host and business gates remain NOT_RUN.
 */
test.describe('FE-11 workflow overview fixture', () => {
    test('320px: single column, 44px targets, focus and text selection', async ({page}) => {
        await page.setViewportSize({width: 320, height: 800});
        await page.goto('/');
        await expect(page.getByTestId('fixture-schema')).toContainText('PASS');
        await expect(page.getByRole('heading', {name: '七类事实'})).toBeVisible();
        const summaryBox = await page.locator('.wf-summary').boundingBox();
        const factsBox = await page.locator('.wf-progress').boundingBox();
        expect(summaryBox?.y ?? 0).toBeLessThan(factsBox?.y ?? 0);
        expect(await columnCount(page, '.wf-fact-grid')).toBe(1);
        for (const label of ['Host 受理', '原生投递', '业务接收', '实施', '结果提交', '独立 QA', '交付']) {
            await expect(page.getByRole('heading', {name: label, exact: true})).toBeVisible();
        }
        expect(await horizontalOverflow(page)).toBeLessThanOrEqual(1);
        expect(await columnCount(page, '.wf-fact-grid')).toBe(1);
        await page.screenshot({path: 'test-results/workflow/screenshots/workflow-320-top.png'});
        const componentBox = await page.locator('.workflow-view').boundingBox();
        if (componentBox) {
            await page.screenshot({path: 'test-results/workflow/screenshots/workflow-320-component-top.png',
                clip: {x: componentBox.x, y: componentBox.y, width: componentBox.width,
                    height: Math.min(componentBox.height, 1000)}});
        }

        await page.evaluate(() => (document.activeElement as HTMLElement | null)?.blur());
        await page.keyboard.press('Tab');
        await expect(page.locator('#scenario-select')).toBeFocused();
        await page.keyboard.press('Tab');
        await expect(page.getByRole('button', {name: '查看进展'})).toBeFocused();
        await page.keyboard.press('Tab');
        await expect(page.getByTestId('details-trigger')).toBeFocused();

        await page.getByRole('button', {name: '查看进展'}).click();
        await expect(page.getByTestId('facts-heading')).toBeFocused();

        const factDetail = page.locator('[data-fact="business"] .wf-fact-detail');
        await factDetail.selectText();
        const selected = await page.evaluate(() => window.getSelection()?.toString() ?? '');
        expect(selected.length).toBeGreaterThan(3);

        const trigger = page.getByTestId('details-trigger');
        await trigger.click();
        await expect(page.getByTestId('details-heading')).toBeFocused();
        await page.keyboard.press('Escape');
        await expect(trigger).toBeFocused();
        await expect(page.locator('#workflow-details-panel')).toHaveCount(0);

        await page.selectOption('#scenario-select', 'qa');
        await expect(page.getByTestId('fixture-schema')).toContainText('PASS');
        await page.screenshot({path: 'test-results/workflow/screenshots/workflow-320-qa-top.png'});
        await page.getByTestId('details-trigger').click();
        await expect(page.getByRole('heading', {name: '任务、交接与验收详情'})).toBeVisible();
        await expect(page.locator('.wf-history-note')).toContainText('不得清除当前候选缺口');
        await expect(page.locator('.wf-raw summary')).toBeVisible();
        expect(await horizontalOverflow(page)).toBeLessThanOrEqual(1);
        const readability = await readableTextCheck(page);
        expect(readability.filter(item => item.size < 12)).toEqual([]);
        expect(readability.filter(item => item.ratio < 4.5)).toEqual([]);

        const smallTargets = await page.evaluate(() => [...document.querySelectorAll<HTMLElement>(
            'button, select, summary')].filter(element => {
                const style = getComputedStyle(element);
                const rect = element.getBoundingClientRect();
                return style.visibility !== 'hidden' && style.display !== 'none' && rect.width > 0 && rect.height > 0
                    && (rect.width < 44 || rect.height < 44);
            }).map(element => ({tag: element.tagName, text: element.textContent?.trim().slice(0, 40),
                width: element.getBoundingClientRect().width, height: element.getBoundingClientRect().height})));
        expect(smallTargets).toEqual([]);

        await page.screenshot({path: 'test-results/workflow/screenshots/workflow-320-qa.png',
            fullPage: true});
        console.log(`320 QA overflow=${await horizontalOverflow(page)} selected=${selected.length} targets=ok`);
    });

    test('320px: conservative counterexamples and compact summary', async ({page}) => {
        await page.setViewportSize({width: 320, height: 800});
        await page.goto('/');
        await page.selectOption('#scenario-select', 'execution');
        await expect(page.getByText('无需你处理')).toHaveCount(0);
        const summary = page.locator('.wf-summary');
        await expect(summary.locator('.wf-hero h3')).toHaveText('执行轮已关联，实际开始待确认');
        await expect(page.locator('.wf-attention-empty')).toHaveCount(0);

        await page.selectOption('#scenario-select', 'waiting');
        await expect(page.locator('.wf-attention-empty')).toHaveText(/无需你处理/);
        await expect(page.locator('.wf-summary')).toBeVisible();

        const expectations = [
            ['ended', '实施已结束'],
            ['stale-turn', '当前轮身份待核对'],
            ['restricted', '接收核对中，实施情况待确认'],
            ['restricted-no-gate', '接收核对中，实施情况待确认'],
        ];
        for (const [scenarioId, value] of expectations) {
            await page.selectOption('#scenario-select', scenarioId);
            await expect(page.locator('[data-fact="execution"] .wf-fact-value')).toHaveText(value);
            await expect(page.getByTestId('fixture-schema')).toContainText('PASS');
            expect(await horizontalOverflow(page)).toBeLessThanOrEqual(1);
        }
        for (const scenarioId of ['qa-late-r4', 'qa-environment', 'qa-accepted']) {
            await page.selectOption('#scenario-select', scenarioId);
            await expect(page.getByTestId('fixture-schema')).toContainText('PASS');
            await expect(page.locator('[data-fact="qa"] .wf-fact-value')).not.toHaveText('此任务已验收');
            expect(await horizontalOverflow(page)).toBeLessThanOrEqual(1);
        }
        await page.screenshot({path: 'test-results/workflow/screenshots/workflow-320-fact-guards.png',
            fullPage: true});
    });

    test('320px: terminal result and unconfirmed stop are both visible', async ({page}) => {
        await page.setViewportSize({width: 320, height: 800});
        await page.goto('/');
        await page.selectOption('#scenario-select', 'ended');
        await expect(page.getByTestId('fixture-schema')).toContainText('PASS');
        await expect(page.locator('.wf-hero h3')).toHaveText('实施已结束；停止尚未确认');
        await expect(page.locator('[data-fact="execution"] .wf-fact-value')).toHaveText('实施已结束');
        await expect(page.getByText('停止/释放证据核对')).toBeVisible();
        await expect(page.locator('.wf-attention')).toContainText('停止尚未确认');
        await expect(page.locator('[data-fact="execution"] .wf-fact-detail')).toContainText('停止尚未确认');
        expect(await horizontalOverflow(page)).toBeLessThanOrEqual(1);
        await page.screenshot({path: 'test-results/workflow/screenshots/workflow-320-terminal-stop.png'});

        await page.selectOption('#scenario-select', 'ended-released');
        await expect(page.getByTestId('fixture-schema')).toContainText('PASS');
        await expect(page.locator('.wf-hero h3')).toHaveText('实施已结束');
        await expect(page.getByText('停止/释放证据核对')).toHaveCount(0);
        await expect(page.locator('.wf-attention')).toHaveCount(0);

        await page.selectOption('#scenario-select', 'ended-foreign-released');
        await expect(page.getByTestId('fixture-schema')).toContainText('PASS');
        await expect(page.locator('.wf-hero h3')).toHaveText('实施已结束；停止尚未确认');
        await expect(page.locator('.wf-attention')).toContainText('停止尚未确认');
        await expect(page.getByText('停止/释放证据核对')).toBeVisible();
    });

    test('320px: stop-unconfirmed keeps occupation visible', async ({page}) => {
        await page.setViewportSize({width: 320, height: 800});
        await page.goto('/');
        await page.selectOption('#scenario-select', 'stop');
        await expect(page.getByTestId('fixture-schema')).toContainText('PASS');
        await expect(page.locator('[data-fact="execution"] .wf-fact-value')).toHaveText('停止尚未确认');
        await expect(page.getByText('取消已受理，停止尚未确认')).toBeVisible();
        await expect(page.getByText('1 项执行').first()).toBeVisible();
        expect(await horizontalOverflow(page)).toBeLessThanOrEqual(1);
        await page.screenshot({path: 'test-results/workflow/screenshots/workflow-320-stop.png'});
    });

    test('390 and 430 CSS px do not overflow the overview', async ({page}) => {
        for (const width of [390, 430]) {
            await page.setViewportSize({width, height: 844});
            await page.goto('/');
            await expect(page.getByTestId('fixture-schema')).toContainText('PASS');
            expect(await horizontalOverflow(page)).toBeLessThanOrEqual(1);
            console.log(`${width} overflow=${await horizontalOverflow(page)}`);
        }
    });

    test('desktop: multi-column facts and a reproducible QA screenshot', async ({page}) => {
        await page.setViewportSize({width: 1440, height: 900});
        await page.goto('/');
        await page.selectOption('#scenario-select', 'qa');
        await expect(page.getByTestId('fixture-schema')).toContainText('PASS');
        expect(await columnCount(page, '.wf-fact-grid')).toBeGreaterThan(1);
        await expect(page.locator('[data-fact="qa"] .wf-fact-value')).toHaveText('待独立验收');
        await page.screenshot({path: 'test-results/workflow/screenshots/workflow-1440-top.png'});
        await page.getByTestId('details-trigger').click();
        await expect(page.getByText('历史候选 r4').first()).toBeVisible();
        expect(await horizontalOverflow(page)).toBeLessThanOrEqual(1);
        await page.screenshot({path: 'test-results/workflow/screenshots/workflow-1440-qa.png',
            fullPage: true});
        console.log(`1440 QA overflow=${await horizontalOverflow(page)} columns=${await columnCount(page, '.wf-fact-grid')}`);
    });

    test('1440: fact guards and multi-column layout remain stable', async ({page}) => {
        await page.setViewportSize({width: 1440, height: 900});
        await page.goto('/');
        await page.selectOption('#scenario-select', 'qa-accepted');
        await expect(page.getByTestId('fixture-schema')).toContainText('PASS');
        await expect(page.locator('[data-fact="qa"] .wf-fact-value'))
            .toHaveText('当前验收记录已关联，依据待核对');
        expect(await columnCount(page, '.wf-fact-grid')).toBeGreaterThan(1);
        expect(await horizontalOverflow(page)).toBeLessThanOrEqual(1);
        await page.screenshot({path: 'test-results/workflow/screenshots/workflow-1440-fact-guards.png',
            fullPage: true});

        await page.selectOption('#scenario-select', 'ended');
        await expect(page.locator('.wf-hero h3')).toHaveText('实施已结束；停止尚未确认');
        await expect(page.locator('.wf-attention')).toContainText('停止尚未确认');
        await page.screenshot({path: 'test-results/workflow/screenshots/workflow-1440-terminal-stop.png'});
    });
});

async function horizontalOverflow(page: import('@playwright/test').Page): Promise<number> {
    return page.evaluate(() => Math.max(document.documentElement.scrollWidth,
        document.body.scrollWidth) - document.documentElement.clientWidth);
}

async function columnCount(page: import('@playwright/test').Page, selector: string): Promise<number> {
    return page.locator(selector).first().evaluate(element =>
        getComputedStyle(element).gridTemplateColumns.split(' ').filter(Boolean).length);
}

async function readableTextCheck(page: import('@playwright/test').Page): Promise<Array<{selector: string; size: number;
    ratio: number; color: string; background: string}>> {
    return page.evaluate(() => {
        const parse = (value: string): number[] => {
            const match = value.match(/[\d.]+/g)?.map(Number) ?? [0, 0, 0, 1];
            return [match[0], match[1], match[2], match.length > 3 ? match[3] : 1];
        };
        const composite = (foreground: number[], background: number[]): number[] => {
            const alpha = foreground[3] ?? 1;
            return [0, 1, 2].map(index => foreground[index] * alpha
                + background[index] * (1 - alpha)).concat(1);
        };
        const backgroundOf = (element: Element): number[] => {
            let current: Element | null = element;
            while (current) {
                const color = parse(getComputedStyle(current).backgroundColor);
                if (color[3] > 0) return color;
                current = current.parentElement;
            }
            return [255, 255, 255, 1];
        };
        const luminance = (color: number[]): number => {
            const channel = (value: number): number => {
                const normalized = value / 255;
                return normalized <= 0.03928 ? normalized / 12.92
                    : ((normalized + 0.055) / 1.055) ** 2.4;
            };
            return 0.2126 * channel(color[0]) + 0.7152 * channel(color[1]) + 0.0722 * channel(color[2]);
        };
        return ['.wf-eyebrow', '.wf-mode', '.wf-meta dt', '.wf-fact-time', '.wf-quick-detail']
            .flatMap(selector => [...document.querySelectorAll<HTMLElement>(selector)].slice(0, 3))
            .filter(element => {
                const style = getComputedStyle(element);
                return style.display !== 'none' && element.getBoundingClientRect().height > 0;
            })
            .map(element => {
                const computed = getComputedStyle(element);
                const foreground = composite(parse(computed.color), backgroundOf(element));
                const background = backgroundOf(element);
                const light = Math.max(luminance(foreground), luminance(background));
                const dark = Math.min(luminance(foreground), luminance(background));
                return {selector: element.className || element.tagName, size: parseFloat(computed.fontSize),
                    ratio: (light + 0.05) / (dark + 0.05), color: computed.color,
                    background: computed.backgroundColor};
            });
    });
}
