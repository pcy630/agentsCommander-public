/**
 * T4 — independent browser acceptance for the 2026-10-29 conversation/review UX work.
 *
 * <p>Four user-visible requirements and nothing else: ordering by the user's own action time, the trash
 * instead of a hard delete, the review red dot, and Markdown/long options in four widths. This spec owns
 * its own fixture (`conversation-review.fixture.ts`); it never edits the shared `api-stub.ts`/`fixtures.ts`
 * and never edits product code.
 *
 * <p>The stub computes the server's facts itself (see the fixture header): `awaitingReview` from a
 * QUEUED, unanswered decision inside a RUNNING/WAITING run of that decision, `409 STATE_CONFLICT` while a
 * run is not ENDED, list order from `lastUsedAt`, and `lastUsedAt` moving only for a touch, the first
 * accepted message and the first accepted review answer. A page that invented those states locally would
 * still fail. This remains a stub: only the Java + PostgreSQL integration tests can prove the repository
 * behaves the same way.
 *
 * <p>Hooks this suite reads: rows are `.conversation-item[title]`; the dot is `.conversation-review-dot`
 * inside the row plus its readable sentence; the row's menu is named `${title} 的操作` with the
 * “移入回收站” item; the trash is the dialog named “回收站” with `.trash-item` rows and “恢复「title」”;
 * Markdown renders inside `.timeline`, with `.markdown-table-scroll`/`pre` as the only horizontal
 * scrollers.
 */
import {expect, test, type Locator, type Page} from '@playwright/test';
import {mkdir, writeFile} from 'node:fs/promises';
import {
    FORM_DECISION_ID, installReviewStub, LATE_DECISION_ID, LATE_QUESTION_CONVERSATION, LONG_CONVERSATION_TITLE,
    LONG_OPTION_DECISION_ID, LONG_OPTION_DESCRIPTION, LONG_OPTION_EN, LONG_OPTION_URL, LONG_OPTION_ZH, LONG_QUESTION,
    LONG_TITLE_CONVERSATION, MARKDOWN_CONVERSATION, MIXED_FORM_CONVERSATION, MIXED_FORM_NOTE_ID,
    MIXED_FORM_PICK_ID, MIXED_FORM_PICK_QUESTION, NATIVE_QUESTION, NATIVE_QUESTION_CONVERSATION,
    NATIVE_QUESTION_DECISION_ID, NEWEST_CONVERSATION, OLDEST_CONVERSATION,
    ONLY_SECOND_PROJECT_CONVERSATION, reviewFixtures, REVIEW_PROJECT_ID, REVIEW_SECOND_PROJECT_ID,
    SECRET_QUESTION_CONVERSATION,
    SENDING_CONVERSATION, SINGLE_QUESTION_CONVERSATION, SINGLE_QUESTION_DECISION_ID,
    SSE_SOURCE_CONVERSATION, SSE_SOURCE_RUN_ID, SSE_TARGET_CONVERSATION, SSE_TARGET_RUN_ID,
    TWO_QUESTION_CONVERSATION, type ReviewFixtureData, type ReviewStubOptions, type ReviewStubState,
} from './conversation-review.fixture';

const EVIDENCE = 'test-results/conversation-review';
const WIDTHS = [320, 390, 430, 1440] as const;

// This runner's Playwright trace writer raced with its own artifact directory on Windows (ENOENT at
// context close, which turns a passing test into a failure). This spec keeps its own evidence instead:
// explicit screenshots and measurement JSON under test-results/conversation-review.
test.use({trace: 'off'});

const titleOf = (data: ReviewFixtureData, conversationId: string): string => {
    const row = data.active.find(item => item.conversationId === conversationId);
    if (!row) throw new Error(`fixture has no ${conversationId}`);
    return row.title;
};

const rowFor = (page: Page, title: string): Locator =>
    page.locator(`.conversation-item[title="${title.replaceAll('"', '\\"')}"]`);

const stateOf = (page: Page): Promise<ReviewStubState> =>
    page.evaluate(() => (window as unknown as {__review: ReviewStubState}).__review);

const orderOf = (page: Page): Promise<string[]> =>
    page.$$eval('.conversation-item', items => items.map(item => item.getAttribute('title') ?? ''));

const heightFor = (width: number): number => (width >= 1080 ? 900 : 844);

/** Installs the suite's own stub, then loads the console. */
async function open(page: Page, options: ReviewStubOptions = {}, width = 1440,
                    prepare?: (data: ReviewFixtureData) => void,
                    waitForRows = true): Promise<ReviewFixtureData> {
    const data = reviewFixtures();
    prepare?.(data);
    await page.setViewportSize({width, height: heightFor(width)});
    await page.addInitScript(installReviewStub, {data, options});
    await page.goto('/');
    if (waitForRows) await expect(page.locator('.conversation-item').first()).toBeAttached();
    return data;
}

/** Selects a conversation the way a person does; on a phone the drawer is opened first. */
async function select(page: Page, title: string): Promise<void> {
    const row = rowFor(page, title);
    const drawerToggle = page.getByRole('button', {name: '项目与会话'});
    // On a phone the list is in a drawer; on the desktop the same row is on screen once the project's
    // list has answered, so only press the toggle when it is actually the visible affordance.
    if (!(await row.isVisible()) && (await drawerToggle.isVisible())) await drawerToggle.click();
    await expect(row).toBeVisible();
    await row.click();
    await expect(page.locator('.conversation-header h1')).toContainText(title);
}

/** Closes the trash panel: restoring keeps it open (its own design), the next step is the list. */
async function closeTrash(page: Page): Promise<void> {
    await trashDialog(page).getByRole('button', {name: '关闭', exact: true}).click();
    await expect(trashDialog(page)).toHaveCount(0);
}

const listItemFor = (page: Page, title: string): Locator =>
    page.locator('.conversation-list li').filter({has: rowFor(page, title)});

/** Opens the phone drawer when the list lives in it; a no-op on the desktop. */
async function openList(page: Page): Promise<void> {
    const toggle = page.getByRole('button', {name: '项目与会话'});
    if (await toggle.isVisible() && await toggle.getAttribute('aria-expanded') === 'false') {
        await toggle.click();
        await expect(toggle).toHaveAttribute('aria-expanded', 'true');
    }
}

/** Switches project on either layout: the desktop rail is always there, the phone drawer has two levels. */
async function switchProject(page: Page, name: string): Promise<void> {
    await openList(page);
    const projectButton = page.locator('.rail-project').filter({hasText: name});
    if (!(await projectButton.isVisible())) {
        // The phone drawer opens on its conversations level; projects are one step back.
        await page.locator('.nav-drawer-back').first().click();
        await expect(projectButton).toBeVisible();
    }
    await projectButton.click();
}

/** Opens the row's own menu and picks “移入回收站”, then confirms the dialog. */
async function moveToTrash(page: Page, title: string): Promise<void> {
    await openList(page);
    await page.getByRole('button', {name: `${title} 的操作`}).click();
    await page.getByRole('option', {name: '移入回收站'}).click();
    const dialog = page.getByRole('dialog', {name: '移入回收站'});
    await expect(dialog).toContainText(/可以随时恢复|不会删除|历史/);
    await dialog.getByRole('button', {name: '移入回收站'}).click();
}

const trashDialog = (page: Page): Locator => page.getByRole('dialog', {name: '回收站'});

/** Types one message and sends it; returns once the page posted exactly that admission. */
async function send(page: Page, text: string): Promise<void> {
    await page.locator('.composer textarea').fill(text);
    await page.locator('.composer').getByRole('button', {name: '发送'}).click();
    await expect.poll(async () => (await stateOf(page)).submissions
        .filter(item => item.body.text === text).length, {timeout: 8_000}).toBe(1);
}

/** The row's own state: is it lit, is that state readable, and is the dot on the right edge? */
async function dotState(page: Page, title: string): Promise<{lit: boolean; readable: boolean; onRight: boolean}> {
    return rowFor(page, title).evaluate(element => {
        const dot = element.querySelector('.conversation-review-dot');
        const readableText = `${element.textContent ?? ''} ${element.getAttribute('aria-label') ?? ''}`;
        const item = element.getBoundingClientRect();
        const badge = dot?.getBoundingClientRect();
        return {
            lit: Boolean(dot),
            readable: /待审核|待回答|待回应/.test(readableText),
            // "右侧" is measured, not assumed: the badge's centre sits right of the row's centre.
            onRight: Boolean(badge) && badge!.left + badge!.width / 2 >= item.left + item.width / 2,
        };
    });
}

/** Every rendering of the same Markdown text, so the stream and the stored row can be compared. */
async function markdownStructure(scope: Locator): Promise<{
    headings: string[]; tables: string[][][]; code: string[]; items: string[]; quotes: string[];
}> {
    return scope.evaluate(root => {
        const text = (element: Element | null) => (element?.textContent ?? '').trim();
        return {
            headings: [...root.querySelectorAll('h1,h2,h3,h4,h5,h6')].map(text),
            tables: [...root.querySelectorAll('table')].map(table =>
                [...table.querySelectorAll('tr')].map(row => [...row.querySelectorAll('th,td')].map(text))),
            code: [...root.querySelectorAll('pre')].map(text),
            items: [...root.querySelectorAll('li')].map(text),
            quotes: [...root.querySelectorAll('blockquote')].map(text),
        };
    });
}

/**
 * The three levels the interaction design (§7) requires: the page, the conversation area and the timeline
 * itself. Checking only `documentElement` would miss a timeline that is thousands of pixels wide while the
 * page still fits.
 */
async function overflowLevels(page: Page): Promise<{
    page: {scroll: number; client: number};
    main: {scroll: number; client: number} | null;
    timeline: {scroll: number; client: number} | null;
}> {
    return page.evaluate(() => {
        const measure = (element: Element | null) => element
            ? {scroll: element.scrollWidth, client: element.clientWidth} : null;
        return {
            page: {scroll: document.documentElement.scrollWidth, client: document.documentElement.clientWidth},
            main: measure(document.querySelector('main.conversation')),
            timeline: measure(document.querySelector('.timeline')),
        };
    });
}

function expectNoOverflow(levels: Awaited<ReturnType<typeof overflowLevels>>, where: string): void {
    expect(levels.page.scroll, `${where}: page scrollWidth`).toBeLessThanOrEqual(levels.page.client + 1);
    for (const key of ['main', 'timeline'] as const) {
        const level = levels[key];
        if (!level) continue;
        expect(level.scroll, `${where}: ${key} scrollWidth`).toBeLessThanOrEqual(level.client + 1);
    }
}

/** The geometry of the rails/cards: nothing clipped inside itself, nothing outside the viewport. */
async function cardGeometry(page: Page, width: number) {
    return page.evaluate(() => {
        const box = (element: Element) => {
            const rect = element.getBoundingClientRect();
            return {left: rect.left, right: rect.right, width: rect.width, top: rect.top};
        };
        return [...document.querySelectorAll('.decision-card')].map(card => ({
            card: box(card),
            questions: [...card.querySelectorAll('.decision-question')].map(element => ({
                ...box(element),
                scrollWidth: element.scrollWidth,
                clientWidth: element.clientWidth,
                overflowX: getComputedStyle(element).overflowX,
            })),
            options: [...card.querySelectorAll('.decision-option')].map(element => ({
                ...box(element),
                scrollWidth: element.scrollWidth,
                clientWidth: element.clientWidth,
                overflowX: getComputedStyle(element).overflowX,
                lines: element.querySelectorAll('small').length,
            })),
        }));
    });
}

/* ------------------------------------------------------- 1. long options and questions in four widths */

for (const width of WIDTHS) {
    test(`长选项与问题卡片 ${width}px：原文完整、整项可选、单列全宽、三处不横溢、一次提交`, async ({page}) => {
        const data = await open(page, {}, width);
        await select(page, titleOf(data, MARKDOWN_CONVERSATION));

        // The fixture content is the fixed set the interaction design names.
        expect(LONG_OPTION_ZH.length).toBeGreaterThanOrEqual(300);
        expect(LONG_OPTION_EN.length).toBeGreaterThanOrEqual(500);
        expect(LONG_OPTION_DESCRIPTION.split('\n').length).toBeGreaterThanOrEqual(3);

        const permission = page.locator('.decision-card')
            .filter({has: page.locator('.decision-kind', {hasText: 'toolPermission'})});
        const form = page.locator('.decision-card')
            .filter({has: page.locator('.decision-kind', {hasText: 'form'})});
        await expect(permission).toHaveCount(1);
        await expect(form).toHaveCount(1);

        // DOM text against the fixture: the whole question (with its URL) and the whole label/description.
        const question = (await permission.locator('.decision-question').first().textContent()) ?? '';
        expect(question.replace(/\s+/g, ' ')).toContain(LONG_QUESTION.replace(/\s+/g, ' '));
        const options = permission.locator('.decision-option');
        await expect(options).toHaveCount(3);
        expect(await options.nth(0).locator('span').textContent()).toBe(LONG_OPTION_ZH);
        expect(await options.nth(0).locator('small').textContent()).toBe(LONG_OPTION_DESCRIPTION);
        expect(await options.nth(1).locator('span').textContent()).toBe(LONG_OPTION_EN);
        expect(await options.nth(1).locator('small').textContent()).toBe(LONG_OPTION_URL);
        expect(await options.nth(2).locator('span').textContent()).toBe(LONG_OPTION_URL);
        expect(await form.locator('.decision-option').nth(0).locator('span').textContent()).toBe(LONG_OPTION_ZH);

        // Measured layout: each question and option inside the viewport, its own text not clipped by an
        // internal scroll box, all options stacked in one full-width column.
        const geometry = await cardGeometry(page, width);
        expect(geometry).toHaveLength(2);
        for (const card of geometry) {
            expect(card.options.length).toBeGreaterThan(0);
            for (const block of [...card.questions, ...card.options]) {
                expect(block.left, `${width}px: starts inside the page`).toBeGreaterThanOrEqual(-1);
                expect(block.right, `${width}px: ends inside the page`).toBeLessThanOrEqual(width + 1);
                expect(block.scrollWidth, `${width}px: text not clipped`).toBeLessThanOrEqual(block.clientWidth + 1);
                // A container may not hide the overflow it cannot fit: clipping is not wrapping.
                if ('overflowX' in block) {
                    expect(['hidden', 'clip'], `${width}px: no clipping container`).not.toContain(block.overflowX);
                }
            }
            const first = card.options[0];
            for (const option of card.options) {
                expect(Math.abs(option.left - first.left), `${width}px: options share one column`)
                    .toBeLessThanOrEqual(1);
                expect(option.width, `${width}px: option is full width`)
                    .toBeGreaterThanOrEqual(card.card.width * 0.7);
            }
        }
        expectNoOverflow(await overflowLevels(page), `long options ${width}px`);

        // Vertical reachability: every option can be scrolled fully into the viewport at this width, so the
        // whole label/description is readable by touch (no hover, no inner scrollbar).
        for (const card of [permission, form]) {
            const blocks = card.locator('.decision-option');
            const count = await blocks.count();
            for (let index = 0; index < count; index += 1) {
                await blocks.nth(index).scrollIntoViewIfNeeded();
                const box = await blocks.nth(index).boundingBox();
                expect(box!.y, `${width}px: option top reachable`).toBeGreaterThanOrEqual(-1);
                expect(box!.y + box!.height, `${width}px: option bottom reachable`)
                    .toBeLessThanOrEqual(heightFor(width) + 1);
            }
        }

        await mkdir(EVIDENCE, {recursive: true});
        await page.screenshot({path: `${EVIDENCE}/long-options-${width}.png`, fullPage: true});
        // One screenshot per card: the page itself does not scroll (the timeline does), so a full-page shot
        // would only show the top of the card.
        await permission.locator('.decision-question').first().scrollIntoViewIfNeeded();
        await permission.screenshot({path: `${EVIDENCE}/long-options-${width}-permission.png`});
        await form.locator('.decision-question').first().scrollIntoViewIfNeeded();
        await form.screenshot({path: `${EVIDENCE}/long-options-${width}-form.png`});
        // The evidence is the fixture's own strings next to the measured DOM and geometry, written next to
        // the screenshot so it survives the run (passing tests discard their Playwright attachments).
        await writeFile(`${EVIDENCE}/long-options-${width}.json`, JSON.stringify({
            width,
            source: {
                question: LONG_QUESTION,
                options: [
                    {id: 'opt-zh', label: LONG_OPTION_ZH, description: LONG_OPTION_DESCRIPTION},
                    {id: 'opt-en', label: LONG_OPTION_EN, description: LONG_OPTION_URL},
                    {id: 'opt-url', label: LONG_OPTION_URL},
                ],
            },
            dom: {question, geometry, levels: await overflowLevels(page)},
        }, null, 2));

        // 设计 §2/§3：未选时不可提交并说“请选择一项后提交”；方向键在选项间移动选择（不提交）；
        // 选中后写出完整标签供核对。以下在提交前验证。
        const submit = permission.getByRole('button', {name: '提交回答'});
        await expect(submit).toBeDisabled();
        await expect(permission.locator('.decision-hint')).toContainText('请选择一项后提交');
        await expect(permission.locator('.decision-picked')).toHaveCount(0);
        const group = permission.locator('.decision-options[role="radiogroup"]');
        await expect(group).toHaveCount(1);
        // 组本身不可聚焦：焦点从第一个选项进入，方向键在组内移动选择。
        await options.nth(0).focus();
        await page.keyboard.press('ArrowDown');
        await expect(options.nth(0)).toHaveAttribute('aria-checked', 'true');
        await expect(permission.locator('.decision-picked')).toContainText(`已选择：${LONG_OPTION_ZH}`);
        await page.keyboard.press('ArrowDown');
        await expect(options.nth(1)).toHaveAttribute('aria-checked', 'true');
        await expect(permission.locator('.decision-picked')).toContainText(`已选择：${LONG_OPTION_EN}`);
        // 方向键只改选择，不提交。
        expect((await stateOf(page)).answers).toHaveLength(0);

        // The description is part of the click target: clicking it selects the same option.
        await options.nth(0).locator('small').click();
        await expect(options.nth(0)).toHaveAttribute('aria-checked', 'true');
        await expect(permission.locator('.decision-picked')).toContainText(`已选择：${LONG_OPTION_ZH}`);

        const submitNow = submit;
        await expect(submitNow).toBeEnabled();
        await submitNow.click();
        await expect(permission.locator('.decision-state')).toContainText('已提交');
        await expect(submitNow).toBeDisabled();
        await expect.poll(async () => (await stateOf(page)).answers.length).toBe(1);

        // The form card is answered by one submission for both questions.
        const formOptions = form.locator('.decision-option');
        await formOptions.nth(1).click();
        await formOptions.nth(3).click();
        await form.getByRole('button', {name: '提交全部回答'}).click();
        await expect.poll(async () => (await stateOf(page)).answers.length).toBe(2);
        const answers = (await stateOf(page)).answers;
        expect(answers[0].body).toEqual({answer: {optionId: 'opt-zh'}});
        expect(answers[1].body).toEqual({answer: {answers: {
            'q-scope': {optionId: 'f-en'}, 'q-note': {optionId: 'q2-none'},
        }}});
        expect(answers[0].decisionId).not.toBe(FORM_DECISION_ID);

        // 受理后草稿已清：每道题仍按**服务端已存答案**只读显示自己那一项，不串题。
        const groups = form.locator('.decision-options[role="radiogroup"]');
        await expect(groups).toHaveCount(2);
        await expect(groups.nth(0).locator('.decision-option').nth(1)).toHaveAttribute('aria-checked', 'true');
        await expect(groups.nth(0).locator('.decision-option').nth(0)).toHaveAttribute('aria-checked', 'false');
        await expect(groups.nth(1).locator('.decision-option').nth(1)).toHaveAttribute('aria-checked', 'true');
        await expect(groups.nth(1).locator('.decision-option').nth(0)).toHaveAttribute('aria-checked', 'false');
        await expect(form.getByRole('button', {name: '提交全部回答'})).toBeDisabled();

        // One press per decision: a second attempt on a closed card writes nothing.
        await submit.click({force: true}).catch(() => undefined);
        await page.waitForTimeout(200);
        expect((await stateOf(page)).answers).toHaveLength(2);
    });
}

/* --------------------------------------------------------------------- 2. ordering by user action time */

test('兼容：旧客户端的 /touch 只读——不改使用时间、不写消息时间、不重排', async ({page}) => {
    const data = await open(page);
    const oldest = titleOf(data, OLDEST_CONVERSATION);
    const before = await orderOf(page);
    const stampsBefore = (await stateOf(page)).stamps.length;
    const rowBefore = data.active.find(row => row.conversationId === OLDEST_CONVERSATION)!;

    const touched = await page.evaluate(async id => {
        const response = await fetch(`/api/conversations/${id}/touch`, {
            method: 'POST', headers: {'Content-Type': 'application/json'}, body: '{}'});
        return {status: response.status, body: await response.json()};
    }, OLDEST_CONVERSATION);

    // 旧客户端仍能成功读到合法的行（兼容），但它不写任何时间事实。
    expect(touched.status).toBe(200);
    expect(touched.body.conversationId).toBe(OLDEST_CONVERSATION);
    expect(touched.body.lastUsedAt).toBe(rowBefore.lastUsedAt);
    const state = await stateOf(page);
    expect(state.touches, '调用仍被记录').toHaveLength(1);
    expect(state.stamps.filter(item => item.source === 'touch'), '不写使用时间').toHaveLength(0);
    expect(state.stamps, '也不写消息时间').toHaveLength(stampsBefore);
    expect(await orderOf(page), '顺序不变').toEqual(before);
    expect(state.stamps.filter(item => item.source === 'message')).toHaveLength(0);
});

test('选择题卡：320/1440 提交触控 44px，长卡在 timeline 滚到底可完整读到/点到且不被输入区遮住', async ({page}) => {
    for (const width of [320, 1440] as const) {
        const data = await open(page, {}, width);
        await select(page, titleOf(data, MARKDOWN_CONVERSATION));
        const card = page.locator('.decision-card')
            .filter({has: page.locator('.decision-kind', {hasText: 'toolPermission'})});
        await expect(card).toHaveCount(1);

        const timeline = page.locator('.timeline');
        const scrolls = await timeline.evaluate(node => node.scrollHeight > node.clientHeight + 1);
        expect(scrolls, `${width}px: timeline 是可滚动的阅读区域`).toBe(true);

        // 滚动到底部：长标签/说明与确认按钮必须完整落在 timeline 可见区内，且不在输入区下方。
        const submit = card.getByRole('button', {name: '提交回答'});
        for (const target of [card.locator('.decision-option').last(), submit]) {
            await target.scrollIntoViewIfNeeded();
            const view = (await timeline.boundingBox())!;
            const box = (await target.boundingBox())!;
            expect(box.y, `${width}px: 元素顶部在阅读区内`).toBeGreaterThanOrEqual(view.y - 1);
            expect(box.y + box.height, `${width}px: 元素底部在阅读区内`)
                .toBeLessThanOrEqual(view.y + view.height + 1);
            const composer = (await page.locator('.composer').boundingBox())!;
            expect(box.y + box.height, `${width}px: 不被输入区遮住`).toBeLessThanOrEqual(composer.y + 1);
            // 中心命中：该点上的元素确实属于这个元素（不是被遮挡/裁剪）。
            const hit = await page.evaluate(({x, y, selector}) => {
                const element = document.elementFromPoint(x, y);
                return Boolean(element && element.closest(selector));
            }, {x: box.x + box.width / 2, y: box.y + box.height / 2,
                selector: target === submit ? '.decision-actions' : '.decision-option'});
            expect(hit, `${width}px: 中心可命中`).toBe(true);
        }

        // 触控高度：提交按钮在小屏/粗指针下至少 44px，且文案不被截断。
        const buttonBox = (await submit.boundingBox())!;
        if (width <= 640) {
            expect(buttonBox.height, `${width}px: 提交按钮至少 44px`).toBeGreaterThanOrEqual(44);
        }
        expect(await submit.evaluate(node => node.scrollWidth <= node.clientWidth + 1),
            `${width}px: 按钮文案不横向溢出`).toBe(true);

        await mkdir(EVIDENCE, {recursive: true});
        await page.screenshot({path: `${EVIDENCE}/question-card-${width}.png`, fullPage: false});
    }
});

test('排序：点击会话不置顶、不写使用时间；后台轮询/流式输出不重排也不抢焦点', async ({page}) => {
    const data = await open(page);
    const markdown = titleOf(data, MARKDOWN_CONVERSATION);
    const before = await orderOf(page);
    expect(before[0]).toBe(titleOf(data, NEWEST_CONVERSATION));

    // 用户纠正：点击/浏览不是使用。打开只读，列表顺序保持服务端事实。
    await select(page, markdown);
    await expect(page.locator('.timeline')).toContainText('流式回答');
    await page.waitForTimeout(0);
    expect(await orderOf(page), '打开会话不得置顶').toEqual(before);
    expect((await stateOf(page)).touches, '打开会话不得调用 /touch').toHaveLength(0);

    // The 4s list poll, the snapshot poll and the running stream all happen while MARKDOWN is selected;
    // none of them is a user action, so none may reorder the list, touch the conversation or steal focus.
    await page.getByRole('button', {name: `${markdown} 的操作`}).focus();
    const polls = (await stateOf(page)).lists.length;
    await expect.poll(async () => (await stateOf(page)).lists.length, {timeout: 12_000}).toBeGreaterThan(polls);
    await expect(page.locator('.bubble.agent.streaming')).toContainText('流式回答');
    await expect.poll(() => orderOf(page)).toEqual(before);
    expect((await stateOf(page)).touches).toHaveLength(0);
    await expect(page.getByRole('button', {name: `${markdown} 的操作`})).toBeFocused();
    await expect(page.locator('.conversation-empty')).toHaveCount(0);
});

test('排序：发送被拒绝或结果未知都不置顶，也不伪造使用时间', async ({page}) => {
    const data = await open(page, {submitStatus: 400});
    const oldest = titleOf(data, OLDEST_CONVERSATION);
    const before = await orderOf(page);

    await select(page, oldest);
    await expect(page.locator('.timeline')).toContainText('这条会话只用来检查排序。');
    expect(await orderOf(page), '打开会话不置顶').toEqual(before);
    expect((await stateOf(page)).touches).toHaveLength(0);

    // A refused submit is not a user action that happened.
    await page.locator('.composer textarea').fill('这条消息应该被拒绝');
    await page.locator('.composer').getByRole('button', {name: '发送'}).click();
    await expect.poll(async () => (await stateOf(page)).submissions.length).toBe(1);
    await expect(page.getByRole('alert')).toContainText(/不合法|失败|拒绝/);
    expect(await orderOf(page), '被拒绝的发送不置顶').toEqual(before);
    expect((await stateOf(page)).stamps.filter(item => item.source === 'message')).toHaveLength(0);
});

test('排序：每次成功发送都再次置顶，第二条新消息时间严格更晚；顺序只来自服务端受理', async ({page}) => {
    const data = await open(page);
    const first = titleOf(data, OLDEST_CONVERSATION);
    const second = titleOf(data, NEWEST_CONVERSATION);
    expect((await orderOf(page))[0]).toBe(second);

    await select(page, first);
    expect((await orderOf(page))[0]).toBe(second);
    await send(page, 'A 的第一条消息');
    await expect.poll(async () => (await orderOf(page))[0], {timeout: 8_000}).toBe(first);
    const firstStamp = (await stateOf(page)).stamps
        .filter(item => item.conversationId === OLDEST_CONVERSATION && item.source === 'message')
        .at(-1)!.lastUsedAt;

    // Another conversation takes the top with its own accepted message.
    await select(page, second);
    await send(page, 'B 的第一条消息');
    await expect.poll(async () => (await orderOf(page))[0], {timeout: 8_000}).toBe(second);

    // Back to A: opening does not move it, then a second, new message moves it to the top again.
    await select(page, first);
    expect((await orderOf(page))[0]).toBe(second);
    await send(page, 'A 的第二条消息');
    await expect.poll(async () => (await orderOf(page))[0], {timeout: 8_000}).toBe(first);

    const messageStamps = (await stateOf(page)).stamps
        .filter(item => item.conversationId === OLDEST_CONVERSATION && item.source === 'message');
    expect(messageStamps).toHaveLength(2);
    expect(messageStamps[0].lastUsedAt).toBe(firstStamp);
    expect(Date.parse(messageStamps[1].lastUsedAt)).toBeGreaterThan(Date.parse(messageStamps[0].lastUsedAt));
    // 点击/浏览从不写使用时间：上面的置顶完全来自消息受理。
    const state = await stateOf(page);
    expect(state.touches).toHaveLength(0);
    const keys = state.submissions.map(item => item.key);
    expect(keys.every(key => typeof key === 'string' && key.length > 0)).toBe(true);
    expect(new Set(keys).size).toBe(keys.length);
});

test('秘密输入：密码框仍遮蔽，已选择摘要只说“已填写”，页面不出现输入值', async ({page}) => {
    const data = await open(page);
    await select(page, titleOf(data, SECRET_QUESTION_CONVERSATION));
    const card = page.locator('.decision-card');
    const secret = 'synth-secret-9f3a-not-a-real-password';

    const input = card.locator('input.decision-text');
    await expect(input).toHaveAttribute('type', 'password');
    await input.fill(secret);
    await expect(input).toHaveAttribute('type', 'password');

    // 摘要只能说“已填写”，不得把内容渲染到任何可见/可读位置。
    const picked = card.locator('.decision-picked');
    await expect(picked).toContainText('已选择：已填写');
    await expect(picked).not.toContainText(secret);
    expect(await page.locator('body').innerText()).not.toContain(secret);
    expect(await card.getAttribute('aria-label')).not.toContain(secret);
    expect(await page.locator(`[title*="${secret}"], [aria-label*="${secret}"], [aria-description*="${secret}"]`)
        .count(), '秘密值不得出现在任何 title/aria 属性里').toBe(0);

    // 提交时值确实发给服务端（canonical text 形状），但 UI 不回显。
    await card.getByRole('button', {name: '提交回答'}).click();
    await expect.poll(async () => (await stateOf(page)).answers.length).toBe(1);
    const [sent] = (await stateOf(page)).answers;
    expect(sent.body).toEqual({answer: {answers: {deploy_password: {text: secret}}}});
    expect(await page.locator('body').innerText()).not.toContain(secret);

    // 受理后从**服务端已存答案**只读展示：摘要仍是“已提交：已填写”，且不再渲染任何 secret 输入框
    // （受理后不展示交互控件，也就不存在把服务端明文回填的路径）。
    await expect(card.locator('.decision-picked')).toContainText('已提交：已填写');
    await expect(card.locator('.decision-picked')).not.toContainText(secret);
    await expect(card.locator('input.decision-text')).toHaveCount(0);
    await expect(card.locator('textarea.decision-text')).toHaveCount(0);
    await expect(card.getByRole('button', {name: '提交回答'})).toBeDisabled();
    expect(await page.locator('body').innerText()).not.toContain(secret);
    expect(await card.locator('[title*="' + secret + '"], [aria-label*="' + secret + '"]').count(),
        '受理后 secret 也不得出现在任何 title/aria 属性里').toBe(0);
});

test('原生选择题：真实帧形状的题干/选项/说明完整可见，选后一次确认，回传 canonical answers', async ({page}) => {
    const data = await open(page);
    await select(page, titleOf(data, NATIVE_QUESTION_CONVERSATION));
    const card = page.locator('.decision-card');
    await expect(card).toHaveCount(1);

    // 题干、header、三个选项及其说明逐字一致（原生帧里就是这个文本）。
    await expect(card.locator('.decision-header')).toContainText('天文小测');
    await expect(card.locator('.decision-question')).toHaveText(NATIVE_QUESTION);
    const options = card.locator('.decision-option');
    await expect(options).toHaveCount(3);

    // UX-N1：单选组的可访问名是**完整题干**，不是 header 缩写。
    const group = card.locator('.decision-options[role="radiogroup"]');
    await expect(group).toHaveAccessibleName(NATIVE_QUESTION);
    // roving tabIndex：整组只有一个 Tab 停靠点（未选时首项）。
    const tabStops = await options.evaluateAll(nodes => nodes.map(node => (node as HTMLElement).tabIndex));
    expect(tabStops.filter(value => value === 0)).toHaveLength(1);
    expect(tabStops[0], '未选时首项在 Tab 序列').toBe(0);
    await expect(options.nth(0)).toContainText('A. 水星');
    await expect(options.nth(0)).toContainText('最靠近太阳的行星。');
    await expect(options.nth(1)).toContainText('B. 金星');
    await expect(options.nth(1)).toContainText('天空中常见的明亮行星。');
    await expect(options.nth(2)).toContainText('C. 火星');
    await expect(options.nth(2)).toContainText('表面呈红色的行星。');

    // 未选不可提交；选后显示完整标签摘要；点击选项本身不提交。
    const submit = card.getByRole('button', {name: '提交回答'});
    await expect(submit).toBeDisabled();
    await expect(card.locator('.decision-hint')).toContainText('请选择一项后提交');
    // Tab 只进出一整组：从停靠点 Tab 就离开本组，Shift+Tab 回到同一停靠点。
    await options.nth(0).focus();
    await page.keyboard.press('Tab');
    expect(await page.evaluate(() => Boolean(document.activeElement?.closest('[role="radiogroup"]'))),
        'Tab 后不再停在组内另一个选项').toBe(false);
    await page.keyboard.press('Shift+Tab');
    await expect(options.nth(0)).toBeFocused();
    await mkdir(EVIDENCE, {recursive: true});
    await card.screenshot({path: `${EVIDENCE}/native-question-waiting.png`});

    // 真实原生选择题走 form 分支：方向键按**该题自己的** radio 组移动选择，Enter 不提交。
    await options.nth(0).focus();
    await page.keyboard.press('ArrowDown');
    await expect(options.nth(0)).toHaveAttribute('aria-checked', 'true');
    await page.keyboard.press('ArrowDown');
    await expect(options.nth(1)).toHaveAttribute('aria-checked', 'true');
    await expect(card.locator('.decision-picked')).toContainText('已选择：B. 金星');
    await page.keyboard.press('Enter');
    await expect(options.nth(1)).toHaveAttribute('aria-checked', 'true');
    expect((await stateOf(page)).answers, '方向键/Enter 都不是提交').toHaveLength(0);

    await options.nth(1).click();
    await expect(options.nth(1)).toHaveAttribute('aria-checked', 'true');
    await expect(card.locator('.decision-picked')).toContainText('已选择：B. 金星');
    await expect(submit).toBeEnabled();
    expect((await stateOf(page)).answers, '选择不是提交').toHaveLength(0);

    // 一次确认：回传 canonical `{answers:{<qid>:{optionId}}}`，不是原生 labels 形状。
    await submit.click();
    await expect.poll(async () => (await stateOf(page)).answers.length).toBe(1);
    const [sent] = (await stateOf(page)).answers;
    expect(sent.body).toEqual({answer: {answers: {astronomy_quiz: {optionId: '1'}}}});
    await expect(card.locator('.decision-state')).toContainText('已提交');
    await expect(submit).toBeDisabled();
    // 状态行是 live status：受理后读屏能获知，且焦点留在本卡而不是 body。
    const status = card.locator('.decision-state');
    await expect(status).toHaveAttribute('role', 'status');
    await expect(status).toHaveAttribute('aria-live', 'polite');
    expect(await page.evaluate(() => document.activeElement === document.body), '焦点不得掉到 body').toBe(false);
    expect(await page.evaluate(() => Boolean(document.activeElement?.closest('.decision-card'))),
        '焦点仍在同一卡片内').toBe(true);

    // 受理后草稿已清：卡片仍按**服务端已存答案**只读展示所选项与摘要。
    await expect(card.locator('.decision-picked')).toContainText('已提交：B. 金星');
    await card.screenshot({path: `${EVIDENCE}/native-question-sent.png`});
    await expect(options.nth(1)).toHaveAttribute('aria-checked', 'true');
    await expect(options.nth(0)).toHaveAttribute('aria-checked', 'false');
    await expect(submit).toBeDisabled();

    // 切走再回来（重新读取快照）：同样的只读展示，仍然只有一个 POST。
    await select(page, titleOf(data, NEWEST_CONVERSATION));
    await select(page, titleOf(data, NATIVE_QUESTION_CONVERSATION));
    const again = page.locator('.decision-card');
    await expect(again.locator('.decision-picked')).toContainText('已提交：B. 金星');
    await expect(again.locator('.decision-option').nth(1)).toHaveAttribute('aria-checked', 'true');
    await expect(again.getByRole('button', {name: '提交回答'})).toBeDisabled();
    expect((await stateOf(page)).answers, '重新读取后仍只有一个 POST').toHaveLength(1);

    // 锁定态（已受理）：方向键不得再改选，也不得产生第二个 POST。
    const checkedBefore = await options.nth(1).getAttribute('aria-checked');
    await options.nth(1).focus();
    await page.keyboard.press('ArrowDown');
    expect(await options.nth(1).getAttribute('aria-checked'), '锁定后不再改选').toBe(checkedBefore);
    await expect(options.nth(2)).toHaveAttribute('aria-checked', 'false');
    expect((await stateOf(page)).answers, '锁定后仍只有一个 POST').toHaveLength(1);
});

test('混合表单：选项+文本一次提交，受理后只展示服务端文本、不再有草稿输入；带空格的题目 key 可访问名与提交 key 都不变', async ({page}) => {
    const data = await open(page);
    await select(page, titleOf(data, MIXED_FORM_CONVERSATION));
    const card = page.locator('.decision-card');
    await expect(card).toHaveCount(1);

    // C04：题目 key 带空格（`scope choice`）时，radiogroup 的可访问名仍解析成**完整题干**。
    // DOM 锚点 id 经过编码，aria-labelledby 的 IDREF 列表不会在空格处被切成两个不存在的 id。
    const group = card.locator('.decision-options[role="radiogroup"]');
    await expect(group).toHaveAccessibleName(MIXED_FORM_PICK_QUESTION);
    await expect(card.locator('.decision-question').first()).toHaveText(MIXED_FORM_PICK_QUESTION);
    const labelIds = await group.getAttribute('aria-labelledby');
    expect(labelIds ?? '').not.toMatch(/\s/);

    // 等待回答时，文本题仍是草稿输入（QUEUED 保留草稿）。
    const textarea = card.locator('textarea.decision-text');
    await expect(textarea).toHaveCount(1);

    await group.getByRole('radio').first().click();
    const note = '第一行说明\n\n第二行说明（保留空格）';
    await textarea.fill(note);
    expect((await stateOf(page)).answers, '选择/输入都不是提交').toHaveLength(0);

    await card.getByRole('button', {name: '提交全部回答'}).click();
    await expect.poll(async () => (await stateOf(page)).answers.length).toBe(1);
    const [sent] = (await stateOf(page)).answers;
    // 协议 key 仍是原值（含空格），DOM 编码只影响锚点 id。
    expect(sent.body).toEqual({answer: {answers: {
        [MIXED_FORM_PICK_ID]: {optionId: 'scope-once'},
        [MIXED_FORM_NOTE_ID]: {text: note},
    }}});

    // 受理后（SENDING）：只展示服务端存下的文本（空白/换行保留），草稿输入框不再存在。
    await expect(card.locator('.decision-state')).toContainText('已提交');
    await expect(card.locator('.decision-answer-text')).toHaveCount(1);
    expect(await card.locator('.decision-answer-text').evaluate(node => node.textContent)).toBe(note);
    await expect(card.locator('textarea.decision-text')).toHaveCount(0);
    await expect(card.locator('input.decision-text')).toHaveCount(0);
    await expect(card.locator('.decision-picked')).toHaveCount(0);
    await expect(card.locator('.decision-options[role="radiogroup"]').getByRole('radio').first())
        .toHaveAttribute('aria-checked', 'true');
    await expect(card.getByRole('button', {name: '提交全部回答'})).toBeDisabled();
    await card.screenshot({path: `${EVIDENCE}/mixed-form-accepted.png`});

    // 切走再回来（重新读取服务端快照）：同样的只读文本，仍然只有一个 POST。
    await select(page, titleOf(data, NEWEST_CONVERSATION));
    await select(page, titleOf(data, MIXED_FORM_CONVERSATION));
    const again = page.locator('.decision-card');
    await expect(again.locator('.decision-answer-text')).toHaveCount(1);
    expect(await again.locator('.decision-answer-text').evaluate(node => node.textContent)).toBe(note);
    await expect(again.locator('textarea.decision-text')).toHaveCount(0);
    expect((await stateOf(page)).answers, '重新读取后仍只有一个 POST').toHaveLength(1);
});

test('SSE 归属：A→B（B 快照被挂起）不得用 B 的会话发 A 的 run，旧 stream 被取消、新 stream 正常投递', async ({page}) => {
    const data = await open(page);
    const first = titleOf(data, SSE_SOURCE_CONVERSATION);
    const second = titleOf(data, SSE_TARGET_CONVERSATION);
    await select(page, first);
    // A 的流真的开了（否则这个回归什么都不证明）。
    await expect.poll(async () => streamsOf(await stateOf(page), SSE_SOURCE_CONVERSATION).length)
        .toBeGreaterThan(0);

    // B 的快照被挂起：这一帧里 conversationId 已经是 B，而 snapshot 还是 A 的——交错请求就发生在这里。
    await control(page, 'holdNextSnapshots', 3);
    await select(page, second);
    // 先确认“确实有快照被挂起”，否则下面“没订阅”可能只是因为快照已经回来了。
    await expect.poll(async () => (await stateOf(page)).snapshotHolds.length).toBeGreaterThan(0);
    const duringHold = await stateOf(page);
    expect(illegalStreams(duringHold, data), '挂起期间不得发出跨会话的流').toEqual([]);
    expect(streamsOf(duringHold, SSE_TARGET_CONVERSATION), 'B 的快照未到就不订阅').toHaveLength(0);
    // 旧流在这一刻必须已经被取消，而不是等新流建立后才收。
    const firstStreams = streamsOf(duringHold, SSE_SOURCE_CONVERSATION);
    expect(firstStreams.length).toBeGreaterThan(0);
    expect(firstStreams.every(stream => stream.cancelledAt !== null || stream.closedAt !== null),
        'A 的 stream 已取消').toBe(true);

    // 释放 B 的快照：现在才允许为 B 的 run 建立流，并且 tuple 合法。
    await control(page, 'releaseSnapshots');
    await expect.poll(async () => streamsOf(await stateOf(page), SSE_TARGET_CONVERSATION).length)
        .toBeGreaterThan(0);
    const afterRelease = await stateOf(page);
    expect(illegalStreams(afterRelease, data), '释放后仍不得有交错 tuple').toEqual([]);
    const secondStreams = streamsOf(afterRelease, SSE_TARGET_CONVERSATION);
    expect(secondStreams.every(stream => stream.runId === SSE_TARGET_RUN_ID), 'B 的流用的是 B 自己的 run')
        .toBe(true);
    expect(secondStreams.some(stream => stream.cancelledAt === null), 'B 的流保持打开').toBe(true);
    // A 的旧 tuple 没有再被重开：A 的流数量不再增长。
    expect(streamsOf(afterRelease, SSE_SOURCE_CONVERSATION).length).toBe(firstStreams.length);
});

test('SSE 归属：A→B→A 与旧 stream 的迟到重连都不会把旧 run 接到新会话上', async ({page}) => {
    const data = await open(page);
    const first = titleOf(data, SSE_SOURCE_CONVERSATION);
    const second = titleOf(data, SSE_TARGET_CONVERSATION);
    await select(page, first);
    await expect.poll(async () => streamsOf(await stateOf(page), SSE_SOURCE_CONVERSATION).length)
        .toBeGreaterThan(0);

    await select(page, second);
    await expect.poll(async () => streamsOf(await stateOf(page), SSE_TARGET_CONVERSATION).length)
        .toBeGreaterThan(0);
    // 回到 A：重新建立 A 的流（用 A 自己的 run），且 B 的流被取消。
    await select(page, first);
    await expect.poll(async () => streamsOf(await stateOf(page), SSE_SOURCE_CONVERSATION)
        .some(stream => stream.cancelledAt === null)).toBe(true);
    const state = await stateOf(page);
    expect(illegalStreams(state, data), 'A→B→A 全程不得有交错 tuple').toEqual([]);
    const secondStreams = streamsOf(state, SSE_TARGET_CONVERSATION);
    expect(secondStreams.length).toBeGreaterThan(0);
    expect(secondStreams.every(stream => stream.cancelledAt !== null || stream.closedAt !== null),
        'B 的流已取消').toBe(true);
    // 回到 A 之后新开的流必须还是 A 自己的 run。
    const reopened = streamsOf(state, SSE_SOURCE_CONVERSATION).filter(stream => stream.cancelledAt === null);
    expect(reopened.length).toBe(1);
    expect(reopened[0].runId).toBe(SSE_SOURCE_RUN_ID);
    // 旧流的迟到重连不会自己再开一条：先记录当前数量，再等它保持不变。
    const settled = streamsOf(state, SSE_SOURCE_CONVERSATION).length;
    await expect.poll(async () => streamsOf(await stateOf(page), SSE_SOURCE_CONVERSATION).length,
        {timeout: 500}).toBe(settled);
    expect(illegalStreams(await stateOf(page), data), '稳定后仍无交错 tuple').toEqual([]);
});

test('排序：同一请求丢回执后重放不重复更新时间', async ({page}) => {
    const data = await open(page, {submitApplyThenDrop: true});
    const target = titleOf(data, OLDEST_CONVERSATION);
    await select(page, target);
    await page.locator('.composer textarea').fill('丢回执的那条消息');
    await page.locator('.composer').getByRole('button', {name: '发送'}).click();
    // 服务端已受理、回执丢了：页面不宣布成功。
    await expect(page.locator('.composer-pending')).toContainText('还没确认送达');
    const messageStamps = async () => (await stateOf(page)).stamps
        .filter(item => item.conversationId === OLDEST_CONVERSATION && item.source === 'message');
    expect(await messageStamps(), '受理一次只写一次使用时间').toHaveLength(1);

    // 重试原消息：同一个 key 被服务端回放，不得再写使用时间。
    await page.getByRole('button', {name: '重试原消息'}).click();
    await expect(page.locator('.composer-pending')).toHaveCount(0);
    const state = await stateOf(page);
    const keys = state.submissions.map(item => item.key);
    expect(keys, '两次 POST 用同一个 key').toHaveLength(2);
    expect(keys[0]).toBe(keys[1]);
    expect(state.submissions[1].replay, '第二次是回放').toBe(true);
    expect(await messageStamps(), '回放不重复更新时间').toHaveLength(1);
});

test('排序：已受理消息之后的 CLI 失败不撤销排序', async ({page}) => {
    const data = await open(page);
    const target = titleOf(data, OLDEST_CONVERSATION);
    await select(page, target);
    await send(page, '受理后这一轮会失败');
    await expect.poll(async () => (await orderOf(page))[0], {timeout: 8_000}).toBe(target);
    const stamp = (await stateOf(page)).stamps
        .filter(item => item.conversationId === OLDEST_CONVERSATION && item.source === 'message')
        .at(-1)!.lastUsedAt;

    // 这一轮在服务端以失败结束：排序是用时事实，不因后续运行结果而撤销。
    await control(page, 'endRuns', OLDEST_CONVERSATION, 'FAILED');
    const readsBefore = (await stateOf(page)).lists.length;
    await expect.poll(async () => (await stateOf(page)).lists.length, {timeout: 12_000})
        .toBeGreaterThan(readsBefore);
    expect((await orderOf(page))[0], '失败不撤销已受理的排序').toBe(target);
    expect((await stateOf(page)).stamps
        .filter(item => item.conversationId === OLDEST_CONVERSATION && item.source === 'message')
        .at(-1)!.lastUsedAt).toBe(stamp);
});

test('排序：未知的提交结果不假装成功，也不改变顺序', async ({page}) => {
    const data = await open(page, {submitNetworkError: true});
    const oldest = titleOf(data, OLDEST_CONVERSATION);
    const before = await orderOf(page);
    await select(page, oldest);

    await page.locator('.composer textarea').fill('这条消息的结果未知');
    await page.locator('.composer').getByRole('button', {name: '发送'}).click();
    await expect(page.locator('.composer-pending')).toContainText('还没确认送达');
    await expect(page.locator('.timeline')).not.toContainText('这条消息的结果未知');
    expect((await orderOf(page))[0]).toBe(before[0]);
    await expect(page.getByRole('button', {name: '重试原消息'})).toBeVisible();
});

test('排序：删除期间迟到的列表回复不复活条目，也不改变选择', async ({page}) => {
    // Read #2 (the 4s poll) is slow and deliberately ignores its abort, so its pre-delete rows are
    // delivered after the delete: only the page's own guard can drop them.
    const data = await open(page, {activeListDelays: [0, 2500], ignoreListAbort: true});
    const oldest = titleOf(data, OLDEST_CONVERSATION);
    const newest = titleOf(data, NEWEST_CONVERSATION);
    const activeReads = (await stateOf(page)).lists.filter(item => !item.deleted).length;
    await expect.poll(async () => (await stateOf(page)).lists.filter(item => !item.deleted).length,
        {timeout: 12_000}).toBeGreaterThan(activeReads);
    await expect.poll(async () => (await stateOf(page)).listInFlight).toBeGreaterThan(0);
    const stale = (await stateOf(page)).lists.find(item => !item.deleted && item.resolvedAt === null);
    // The stale read really carries the row that is about to be moved away; otherwise "it did not come
    // back" would only mean the response was already fresh.
    expect(stale?.ids).toContain(OLDEST_CONVERSATION);

    await moveToTrash(page, oldest);
    await expect(rowFor(page, oldest)).toHaveCount(0);

    // Wait for that answer to be *delivered* with its pre-delete body, then assert the page still does not
    // show the row: the guard dropped it, it was not merely aborted.
    await expect.poll(async () => (await stateOf(page)).lists
        .find(item => item.startedAt === stale!.startedAt)?.resolvedAt ?? null, {timeout: 6_000}).not.toBeNull();
    await page.waitForTimeout(300);
    await expect(rowFor(page, oldest)).toHaveCount(0);
    await expect(page.locator('.conversation-header h1')).toContainText(newest);
    expect((await orderOf(page))[0]).toBe(newest);
});

/* ------------------------------------------------------------------------------ 3. trash, not a delete */

test('回收站：菜单操作不打开会话、不写使用时间；移入当前会话后选中剩余首条', async ({page}) => {
    const data = await open(page);
    const oldest = titleOf(data, OLDEST_CONVERSATION);
    const current = titleOf(data, NEWEST_CONVERSATION);

    // Opening the row menu is not opening the conversation and is not a user use-time action.
    await page.getByRole('button', {name: `${oldest} 的操作`}).click();
    await expect(page.getByRole('option', {name: '移入回收站'})).toBeVisible();
    await page.keyboard.press('Escape');
    await expect(page.locator('.conversation-header h1')).toContainText(current);
    expect((await stateOf(page)).touches).toHaveLength(0);

    await select(page, oldest);
    const remaining = (await orderOf(page)).filter(title => title !== oldest);
    await moveToTrash(page, oldest);
    await expect(rowFor(page, oldest)).toHaveCount(0);
    await expect(page.locator('.conversation-header h1')).toContainText(remaining[0]);
    expect((await stateOf(page)).deletes).toEqual([{conversationId: OLDEST_CONVERSATION, status: 204}]);
    // 删除后的自动选中、以及前面那次打开，都不是“使用”：没有任何使用时间写入。
    expect((await stateOf(page)).touches).toHaveLength(0);
    expect((await stateOf(page)).stamps.filter(item => item.source !== 'message')).toHaveLength(0);

    await page.locator('.conversation-list').getByRole('button', {name: /^回收站/}).click();
    const entry = trashDialog(page).locator('.trash-item').filter({hasText: oldest});
    await expect(entry).toContainText(/移入时间|移入于/);
    await expect(entry.getByRole('button', {name: /恢复/})).toBeVisible();
});

test('回收站：删除非当前会话不切换选择，删除唯一会话后回到空状态', async ({page}) => {
    const data = await open(page);
    const current = titleOf(data, NEWEST_CONVERSATION);
    const other = titleOf(data, OLDEST_CONVERSATION);
    await expect(page.locator('.conversation-header h1')).toContainText(current);

    await moveToTrash(page, other);
    await expect(rowFor(page, other)).toHaveCount(0);
    await expect(page.locator('.conversation-header h1')).toContainText(current);

    // The second project has exactly one conversation: moving it away empties the selection.
    await page.locator('.rail-project').filter({hasText: '支付网关'}).click();
    const only = titleOf(data, ONLY_SECOND_PROJECT_CONVERSATION);
    await select(page, only);
    await moveToTrash(page, only);
    await expect(rowFor(page, only)).toHaveCount(0);
    await expect(page.locator('.conversation-empty-state')).toContainText('选一个会话');
});

test('回收站：未结束的运行返回 409，条目保留并提示先停止', async ({page}) => {
    const data = await open(page);
    const busy = titleOf(data, TWO_QUESTION_CONVERSATION);
    await select(page, busy);

    await moveToTrash(page, busy);
    await expect(page.getByRole('alert')).toContainText(/停止|等待/);
    await expect(rowFor(page, busy)).toHaveCount(1);
    await expect(page.locator('.conversation-header h1')).toContainText(busy);
    expect((await stateOf(page)).deletes).toEqual([{conversationId: TWO_QUESTION_CONVERSATION, status: 409}]);
});

test('回收站：恢复保留历史与附件、不置顶、不自动打开、不 touch', async ({page}) => {
    const data = await open(page);
    const oldest = titleOf(data, OLDEST_CONVERSATION);
    const current = titleOf(data, NEWEST_CONVERSATION);
    const before = await orderOf(page);
    const originalIndex = before.indexOf(oldest);

    await moveToTrash(page, oldest);
    await expect(rowFor(page, oldest)).toHaveCount(0);
    await page.locator('.conversation-list').getByRole('button', {name: /^回收站/}).click();
    await trashDialog(page).locator('.trash-item').filter({hasText: oldest}).getByRole('button', {name: /恢复/}).click();

    await expect(rowFor(page, oldest)).toHaveCount(1);
    await closeTrash(page);
    // Restoring is not opening: same place in the order, same selection, no use-time write.
    await expect.poll(async () => (await orderOf(page)).indexOf(oldest)).toBe(originalIndex);
    await expect(page.locator('.conversation-header h1')).toContainText(current);
    expect((await stateOf(page)).restores).toEqual([OLDEST_CONVERSATION]);
    expect((await stateOf(page)).touches).toHaveLength(0);

    // History and the attachment row survived the round trip; opening is not a use-time write either.
    await select(page, oldest);
    await expect(page.locator('.timeline')).toContainText('这条会话只用来检查排序。');
    await expect(page.locator('.timeline .message-attachment')).toContainText('验收记录.txt');
    expect((await stateOf(page)).touches).toHaveLength(0);
});

/* ---------------------------------------------------------------------------- 4. the review red dot */

test('红点：只看服务端的可回答事实，选中不清除，多提问全部答完才清除', async ({page}) => {
    const data = await open(page);
    const two = titleOf(data, TWO_QUESTION_CONVERSATION);
    const single = titleOf(data, SINGLE_QUESTION_CONVERSATION);
    const sending = titleOf(data, SENDING_CONVERSATION);
    const markdown = titleOf(data, MARKDOWN_CONVERSATION);

    expect((await dotState(page, two)).lit).toBe(true);
    expect((await dotState(page, single)).lit).toBe(true);
    expect((await dotState(page, markdown)).lit).toBe(true);
    // SENDING means the answer was accepted: it waits for delivery, not for a person.
    expect((await dotState(page, sending)).lit).toBe(false);
    const badge = await dotState(page, two);
    expect(badge.readable).toBe(true);
    expect(badge.onRight).toBe(true);

    // Selecting (and choosing an option) is not answering.
    await select(page, two);
    expect((await dotState(page, two)).lit).toBe(true);

    const cards = page.locator('.decision-card');
    await expect(cards).toHaveCount(2);
    for (const index of [0, 1]) {
        const card = cards.nth(index);
        await card.locator('.decision-option').first().click();
        expect((await dotState(page, two)).lit).toBe(true);
        await card.getByRole('button', {name: '提交回答'}).click();
        await expect.poll(async () => (await stateOf(page)).answers.length).toBe(index + 1);
        if (index === 0) {
            await page.waitForTimeout(400);
            expect((await dotState(page, two)).lit).toBe(true);
        }
    }
    await expect.poll(async () => (await dotState(page, two)).lit, {timeout: 8_000}).toBe(false);

    // One accepted answer in SENDING clears that conversation's dot.
    await select(page, single);
    await page.locator('.decision-card .decision-option').first().click();
    await page.locator('.decision-card').getByRole('button', {name: '提交回答'}).click();
    await expect(page.locator('.decision-card .decision-state')).toContainText('已提交');
    await expect(page.locator('.decision-card').getByRole('button', {name: '提交回答'})).toBeDisabled();
    await expect.poll(async () => (await dotState(page, single)).lit, {timeout: 8_000}).toBe(false);
});

test('红点：提交失败或结果未知时保留红点、保留草稿，不假装成功', async ({page}) => {
    for (const mode of ['status', 'network'] as const) {
        const data = await open(page, mode === 'status' ? {answerStatus: 500} : {answerNetworkError: true});
        const single = titleOf(data, SINGLE_QUESTION_CONVERSATION);
        expect((await dotState(page, single)).lit, mode).toBe(true);

        await select(page, single);
        const chosen = page.locator('.decision-card .decision-option').first();
        await chosen.click();
        await page.locator('.decision-card').getByRole('button', {name: '提交回答'}).click();
        // A lost transport answer may be "failed" or "unknown, reconciled"; both must keep the draft and
        // must never pretend the answer was accepted.
        await expect(page.locator('.decision-card .decision-note')).toContainText(/提交失败|待确认/);
        await expect(chosen).toHaveAttribute('aria-checked', 'true');
        await expect(page.locator('.decision-card .decision-state')).not.toContainText('已提交');
        await expect.poll(async () => (await dotState(page, single)).lit).toBe(true);
    }
});

test('红点：4 秒独立列表刷新点亮后来出现的提问，页面重新可见时立即重读，读取失败保留上次状态', async ({page}) => {
    const data = await open(page, {}, 1440, fixtures => {
        // The question becomes answerable ~800ms after load, in a conversation nobody selected.
        fixtures.deferredAwaiting = {
            conversationId: LATE_QUESTION_CONVERSATION,
            decisionId: LATE_DECISION_ID,
            afterMs: 800,
        };
    });
    const late = titleOf(data, LATE_QUESTION_CONVERSATION);
    expect((await dotState(page, late)).lit).toBe(false);
    await expect.poll(async () => (await dotState(page, late)).lit, {timeout: 9_000}).toBe(true);

    const reads = (await stateOf(page)).lists.filter(item => !item.deleted).length;
    await page.evaluate(() => {
        Object.defineProperty(document, 'visibilityState', {value: 'visible', configurable: true});
        document.dispatchEvent(new Event('visibilitychange'));
    });
    await expect.poll(async () => (await stateOf(page)).lists.filter(item => !item.deleted).length,
        {timeout: 2_500}).toBeGreaterThan(reads);

    // A failed read is not "no questions": the last known dot stays until an answer proves otherwise.
    await page.evaluate(() => {
        (window as unknown as {__reviewFailList?: boolean}).__reviewFailList = true;
    });
    const failedFrom = (await stateOf(page)).lists.filter(item => !item.deleted).length;
    await expect.poll(async () => (await stateOf(page)).lists.filter(item => !item.deleted).length,
        {timeout: 12_000}).toBeGreaterThan(failedFrom);
    expect((await dotState(page, late)).lit).toBe(true);
});

test('红点：切换项目后旧项目的红点不写进新列表', async ({page}) => {
    const data = await open(page);
    const two = titleOf(data, TWO_QUESTION_CONVERSATION);
    expect((await dotState(page, two)).lit).toBe(true);

    await page.locator('.rail-project').filter({hasText: '支付网关'}).click();
    const second = titleOf(data, ONLY_SECOND_PROJECT_CONVERSATION);
    await expect.poll(() => orderOf(page)).toEqual([second]);
    await expect(page.locator('.conversation-item')).toHaveCount(1);
    expect((await dotState(page, second)).lit).toBe(false);

    await page.locator('.rail-project').filter({hasText: '生产环境工作台重构验收项目'}).click();
    await expect.poll(() => orderOf(page)).toContain(two);
    await expect.poll(async () => (await dotState(page, two)).lit).toBe(true);
});

test('列表状态：首次读取失败不显示成没有会话', async ({page}) => {
    await open(page, {listStatus: 503}, 1440, undefined, false);
    const list = page.locator('.conversation-list');
    await expect(list.locator('.conversation-list-error')).toContainText('会话列表加载失败');
    // A failed read is not an empty project: the empty-project copy must not appear.
    await expect(list).not.toContainText('还没有会话');
    await expect(list.getByRole('button', {name: '重试'})).toBeVisible();
});

/* ------------------------------------------------------------------------------------ 5. Markdown */

test('Markdown：GFM 表格/列表/代码/引用渲染，危险内容不执行，滚动区可聚焦', async ({page}) => {
    const data = await open(page);
    await select(page, titleOf(data, OLDEST_CONVERSATION));

    const agent = page.locator('.bubble.agent').filter({hasText: '需求'}).first();
    const structure = await markdownStructure(agent);
    expect(structure.headings).toContain('需求');
    expect(structure.tables[0]).toEqual([['项目', '值'], ['排序', 'lastUsedAt'], ['删除', '回收站']]);
    expect(structure.tables[1][1][1]).toBe(LONG_OPTION_EN);
    expect(structure.items.join(' ')).toContain('一级');
    expect(structure.items.join(' ')).toContain('嵌套');
    expect(structure.code.join(' ')).toContain('const stored = true;');
    expect(structure.quotes.join(' ')).toContain('引用一段说明');
    // Nothing was shortened on the way to the DOM: the long token and the long paragraph are all there.
    expect(structure.tables[1][1][1]).toBe(LONG_OPTION_EN);
    await expect(agent).toContainText(LONG_OPTION_EN);

    // The scroll regions are reachable by keyboard and have a readable name.
    const tableScroll = page.locator('.timeline .markdown-table-scroll').first();
    await expect(tableScroll).toHaveAttribute('tabindex', '0');
    await expect(tableScroll).toHaveAttribute('aria-label', /表格/);
    const code = page.locator('.timeline pre').first();
    await expect(code).toHaveAttribute('tabindex', '0');
    await expect(code).toHaveAttribute('aria-label', /代码/);

    // Dangerous content stays text: no injected element, no clickable javascript: link, nothing executed.
    const hostile = page.locator('.bubble.agent').filter({hasText: '原始 HTML'}).first();
    await expect(hostile).toContainText('原始 HTML 必须当文本显示');
    await expect(hostile).toContainText('点我');
    expect(await page.locator('.timeline img').count()).toBe(0);
    expect(await page.locator('.timeline a[href^="javascript" i]').count()).toBe(0);
    expect(await page.locator('.timeline script').count()).toBe(0);
    expect(await page.evaluate(() => (window as unknown as {__reviewPwned?: number}).__reviewPwned)).toBeUndefined();

    const safe = page.locator('.timeline a[href="https://example.com/ok"]').first();
    await expect(safe).toHaveAttribute('rel', /noopener|noreferrer/);
    await expect(safe).toHaveAttribute('target', '_blank');

    // The reading column stays near the design's 760px.
    const bubble = await agent.boundingBox();
    expect(bubble!.width).toBeLessThanOrEqual(762);
});

for (const width of [320, 1440] as const) {
    test(`Markdown ${width}px：宽表格/长单词只在自身内滚动，页面/对话区/时间线都不横溢`, async ({page}) => {
        const data = await open(page, {}, width);
        await select(page, titleOf(data, OLDEST_CONVERSATION));
        const agent = page.locator('.bubble.agent').filter({hasText: '需求'}).first();
        await expect(agent.locator('table')).toHaveCount(2);
        expectNoOverflow(await overflowLevels(page), `markdown ${width}px`);

        const scrollers = await page.evaluate(() => [...document.querySelectorAll('.markdown-table-scroll')]
            .map(element => {
                const box = element.getBoundingClientRect();
                return {left: box.left, right: box.right, scroll: element.scrollWidth, client: element.clientWidth};
            }));
        expect(scrollers.length).toBeGreaterThan(0);
        for (const scroller of scrollers) {
            expect(scroller.left).toBeGreaterThanOrEqual(-1);
            expect(scroller.right).toBeLessThanOrEqual(width + 1);
        }
        // A wide table scrolls inside its own region instead of widening the timeline.
        expect(scrollers.some(scroller => scroller.scroll > scroller.client)).toBe(true);

        await mkdir(EVIDENCE, {recursive: true});
        await page.screenshot({path: `${EVIDENCE}/markdown-${width}.png`, fullPage: true});
    });
}

test('Markdown 流式：未闭合围栏不报错不丢正文，完整文本与最终消息渲染一致', async ({page}) => {
    const data = await open(page);
    await select(page, titleOf(data, MARKDOWN_CONVERSATION));
    const draft = page.locator('.bubble.agent.streaming');
    await expect(draft).toBeVisible({timeout: 5_000});
    await expect(draft).toContainText('流式回答');
    // Mid-stream the fence is still open: the partial text must already be visible and nothing may throw.
    await expect(draft).toContainText('const streaming = true;');
    expect((await stateOf(page)).pageProblems).toEqual([]);
    expectNoOverflow(await overflowLevels(page), 'streaming markdown');

    // The closing fence arrives; the finished draft keeps the whole text.
    await page.waitForTimeout(1_400);
    const streamed = await markdownStructure(draft);
    expect(streamed.headings).toContain('流式回答');
    expect(streamed.tables[0]).toEqual([['列', '值'], ['a', '1']]);
    expect(streamed.code.join(' ')).toContain('const streaming = true;');

    // The same complete text as a stored message: same structure, so a settled reply does not change shape.
    await select(page, titleOf(data, OLDEST_CONVERSATION));
    const settled = await markdownStructure(
        page.locator('.bubble.agent').filter({hasText: '流式回答'}).last());
    expect(settled.headings).toEqual(streamed.headings);
    expect(settled.tables).toEqual(streamed.tables);
    expect(settled.code).toEqual(streamed.code);
});

/* --------------------------------------------------------------- 6. the existing approval menu at 320px */

test('审批菜单 320px：选项文字完整、弹层不超出视口', async ({page}) => {
    const data = await open(page, {}, 320);
    await select(page, titleOf(data, OLDEST_CONVERSATION));
    await page.getByRole('button', {name: '这一轮的审批模式'}).click();
    const items = page.getByRole('option');
    await expect(items.first()).toBeVisible();
    const geometry = await page.evaluate(() => ({
        pageScrollWidth: document.documentElement.scrollWidth,
        rows: [...document.querySelectorAll('[role="option"]')].map(element => {
            const box = element.getBoundingClientRect();
            return {
                left: box.left, right: box.right, scrollWidth: element.scrollWidth,
                clientWidth: element.clientWidth, text: (element.textContent ?? '').trim(),
            };
        }),
    }));
    expect(geometry.pageScrollWidth).toBeLessThanOrEqual(321);
    for (const row of geometry.rows) {
        expect(row.left).toBeGreaterThanOrEqual(-1);
        expect(row.right).toBeLessThanOrEqual(321);
        expect(row.scrollWidth).toBeLessThanOrEqual(row.clientWidth + 1);
    }
    expect(geometry.rows.map(row => row.text).join(' ')).toContain('完全访问');
});

/* ------------------------------------- 7. D1 experience: restore failures, modal keyboard, drafts */

/** Whether the focused element is inside the open modal with this accessible name. */
const focusInside = (page: Page, label: string): Promise<boolean> => page.evaluate(name => {
    const dialog = document.querySelector(`[role="dialog"][aria-label="${name}"]`);
    const active = document.activeElement;
    return Boolean(dialog && active && dialog.contains(active));
}, label);

/** Moves the conversation away, then opens the trash panel through its entry button. */
async function trashAndOpen(page: Page, title: string): Promise<Locator> {
    await moveToTrash(page, title);
    await expect(rowFor(page, title)).toHaveCount(0);
    await openList(page);
    await page.locator('.conversation-list').getByRole('button', {name: /^回收站/}).click();
    const panel = trashDialog(page);
    await expect(panel).toBeVisible();
    return panel;
}

/** A panel-level failure readout: its own alert/status, not the page banner behind the dialog. */
const panelFeedback = (panel: Locator): Locator =>
    panel.getByRole('alert').or(panel.getByRole('status'));

test('D1 恢复 500：回收站面板内给出失败反馈、条目保留、可重试', async ({page}) => {
    const data = await open(page, {restoreStatus: 500});
    const oldest = titleOf(data, OLDEST_CONVERSATION);
    const panel = await trashAndOpen(page, oldest);

    await panel.getByRole('button', {name: /恢复/}).click();
    // The user is still in the panel: the failure has to be readable there, not only behind it.
    await expect(panelFeedback(panel)).toBeVisible();
    await expect(panel).toContainText(/恢复失败|未能恢复|无法恢复|暂时无法|暂时不可用|稍后重试/);
    await expect(panel.locator('.trash-item').filter({hasText: oldest})).toBeVisible();
    await expect(panel.getByRole('button', {name: /恢复/})).toBeEnabled();
    expect((await stateOf(page)).restoreAttempts)
        .toEqual([{conversationId: OLDEST_CONVERSATION, status: 500, applied: false}]);
    await page.screenshot({path: `${EVIDENCE}/restore-failed-1440.png`, fullPage: true});
});

test('D1 恢复超时且服务端未提交：面板说明结果未确认，对账后条目仍在', async ({page}) => {
    const data = await open(page, {restoreNetworkError: true});
    const oldest = titleOf(data, OLDEST_CONVERSATION);
    const panel = await trashAndOpen(page, oldest);

    // 屏障：把未知之后的**对账读取**挂住，让“待确认”这个真实状态可观测。
    // 已确认的事实：不挂住时，断言看到的是**已对账的终态**（原 Linux CI 三项的 received 就是终态文本）；
    // 至于未知瞬态为何没被看到（React 合批/调度），本轮日志不能确认，不作为结论。
    await control(page, 'holdNextLists', 1, 'trash');
    await panel.getByRole('button', {name: /恢复/}).click();
    await expect(panelFeedback(panel)).toBeVisible();
    await expect(panel).toContainText(/未能确认|结果未确认|无法确认|未知/);
    // 待确认不等于成功也不等于失败：行还在，没有任何“已恢复/没有完成”的断言可做。
    await expect(panel.locator('.trash-item').filter({hasText: oldest})).toBeVisible();
    await expect(panel).not.toContainText(/会话已回到列表|这次恢复没有完成/);
    expect((await stateOf(page)).restoreAttempts).toHaveLength(1);

    // 释放对账读取：服务端未提交（行仍在回收站），终态必须是“没有完成”而不是成功。
    await control(page, 'releaseLists');
    await expect(panel).toContainText(/没有完成|仍在回收站/);
    await expect(panel.locator('.trash-item').filter({hasText: oldest})).toBeVisible();
    await expect(panel.getByRole('button', {name: /恢复/})).toBeEnabled();
    expect((await stateOf(page)).restoreAttempts)
        .toEqual([{conversationId: OLDEST_CONVERSATION, status: 0, applied: false}]);
});

test('D1 服务端已恢复但响应丢失：面板提示未确认，随后按服务端事实对账，不置顶不自动打开', async ({page}) => {
    const data = await open(page, {restoreApplyThenDrop: true});
    const oldest = titleOf(data, OLDEST_CONVERSATION);
    const newest = titleOf(data, NEWEST_CONVERSATION);
    const originalIndex = (await orderOf(page)).indexOf(oldest);
    const panel = await trashAndOpen(page, oldest);

    await control(page, 'holdNextLists', 1, 'trash');
    await panel.getByRole('button', {name: /恢复/}).click();
    await expect(panelFeedback(panel)).toBeVisible();
    await expect(panel).toContainText(/未能确认|结果未确认|无法确认|未知/);
    // 待确认时不宣布结果（不提前说“已恢复”，也不说“没有完成”）。
    await expect(panel).not.toContainText(/会话已回到列表|这次恢复没有完成/);
    expect((await stateOf(page)).restoreAttempts).toHaveLength(1);

    // 释放对账读取：服务端已恢复，面板必须按服务端事实对账，而不是保留旧行。
    await control(page, 'releaseLists');
    await expect.poll(async () => panel.locator('.trash-item').filter({hasText: oldest}).count(),
        {timeout: 8_000}).toBe(0);
    await expect(rowFor(page, oldest)).toHaveCount(1);
    await expect.poll(async () => (await orderOf(page)).indexOf(oldest)).toBe(originalIndex);
    await expect(page.locator('.conversation-header h1')).toContainText(newest);
    expect((await stateOf(page)).touches).toHaveLength(0);
    expect((await stateOf(page)).restoreAttempts)
        .toEqual([{conversationId: OLDEST_CONVERSATION, status: 0, applied: true}]);
});

test('D1 恢复中切项目：迟到的恢复结果不写进新项目', async ({page}) => {
    const data = await open(page, {restoreApplyThenDrop: true, restoreDelayMs: 1_200});
    const only = titleOf(data, ONLY_SECOND_PROJECT_CONVERSATION);
    const panel = await trashAndOpen(page, titleOf(data, OLDEST_CONVERSATION));
    await panel.getByRole('button', {name: /恢复/}).click();

    // Leave the panel first (it is a real modal, so the rail cannot be clicked behind it), then switch
    // projects while the restore is still in flight: the late outcome belongs to the old project.
    await page.keyboard.press('Escape');
    if (await trashDialog(page).isVisible()) {
        await closeTrash(page);
    }
    await openList(page);
    await page.locator('.rail-project').filter({hasText: '支付网关'}).click();
    await expect.poll(() => orderOf(page)).toEqual([only]);
    await page.waitForTimeout(1_800);
    await expect.poll(() => orderOf(page)).toEqual([only]);
    if (!(await trashDialog(page).isVisible())) {
        await page.locator('.conversation-list').getByRole('button', {name: /^回收站/}).click();
    }
    await expect(trashDialog(page)).toContainText(/空的/);
    await expect(trashDialog(page).locator('.trash-item')).toHaveCount(0);
    await expect(page.locator('.conversation-header h1')).toContainText(only);
});

test('D1 移入确认框：Escape 取消并回焦、Tab/Shift+Tab 不离开弹层', async ({page}) => {
    const data = await open(page);
    const oldest = titleOf(data, OLDEST_CONVERSATION);
    const trigger = page.getByRole('button', {name: `${oldest} 的操作`});
    await trigger.click();
    await page.getByRole('option', {name: '移入回收站'}).click();
    const dialog = page.getByRole('dialog', {name: '移入回收站'});
    await expect(dialog).toBeVisible();

    for (let step = 0; step < 6; step += 1) {
        await page.keyboard.press('Tab');
        expect(await focusInside(page, '移入回收站'), `Tab #${step + 1} stays in the dialog`).toBe(true);
    }
    for (let step = 0; step < 4; step += 1) {
        await page.keyboard.press('Shift+Tab');
        expect(await focusInside(page, '移入回收站'), `Shift+Tab #${step + 1} stays in the dialog`).toBe(true);
    }
    await page.keyboard.press('Escape');
    await expect(dialog).toHaveCount(0);
    await expect(trigger).toBeFocused();
    // Escape cancels: nothing was moved.
    expect((await stateOf(page)).deletes).toHaveLength(0);
});

test('D1 320 抽屉里：Escape 只关确认框，抽屉保持、焦点回菜单', async ({page}) => {
    const data = await open(page, {}, 320);
    const oldest = titleOf(data, OLDEST_CONVERSATION);
    const toggle = page.getByRole('button', {name: '项目与会话'});
    await toggle.click();
    await expect(toggle).toHaveAttribute('aria-expanded', 'true');
    const trigger = page.getByRole('button', {name: `${oldest} 的操作`});
    await trigger.click();
    await page.getByRole('option', {name: '移入回收站'}).click();
    const dialog = page.getByRole('dialog', {name: '移入回收站'});
    await expect(dialog).toBeVisible();

    await page.keyboard.press('Escape');
    await expect(dialog).toHaveCount(0);
    // The confirm consumed the key: the drawer is still open and focus is back on its menu button.
    await expect(toggle).toHaveAttribute('aria-expanded', 'true');
    await expect(page.locator('.nav-drawer-overlay')).toBeVisible();
    await expect(trigger).toBeFocused();
});

test('D1 回收站：Escape 回入口、Tab 循环、恢复最后一项后焦点仍在面板内', async ({page}) => {
    const data = await open(page);
    const oldest = titleOf(data, OLDEST_CONVERSATION);
    await moveToTrash(page, oldest);
    const entry = page.locator('.conversation-list').getByRole('button', {name: /^回收站/});
    await entry.click();
    const panel = trashDialog(page);
    await expect(panel).toBeVisible();

    for (let step = 0; step < 8; step += 1) {
        await page.keyboard.press('Tab');
        expect(await focusInside(page, '回收站'), `Tab #${step + 1} stays in the panel`).toBe(true);
    }
    await page.keyboard.press('Escape');
    await expect(panel).toHaveCount(0);
    await expect(entry).toBeFocused();

    await entry.click();
    await expect(panel).toBeVisible();
    await panel.getByRole('button', {name: /恢复/}).click();
    await expect(rowFor(page, oldest)).toHaveCount(1);
    // The last item was restored: focus has to stay in the panel (its close button or heading), never <body>.
    expect(await focusInside(page, '回收站')).toBe(true);
});

test('D1 移入确认：有未确认发送时说明草稿会被清除，移入后本地草稿确实被清理', async ({page}) => {
    const data = await open(page, {submitNetworkError: true});
    const oldest = titleOf(data, OLDEST_CONVERSATION);
    await select(page, oldest);
    await page.locator('.composer textarea').fill('这条消息还没确认送达');
    await page.locator('.composer').getByRole('button', {name: '发送'}).click();
    await expect(page.locator('.composer-pending')).toContainText('还没确认送达');

    await page.getByRole('button', {name: `${oldest} 的操作`}).click();
    await page.getByRole('option', {name: '移入回收站'}).click();
    const dialog = page.getByRole('dialog', {name: '移入回收站'});
    await expect(dialog).toContainText(/草稿|未发送|尚未发送/);
    await page.screenshot({path: `${EVIDENCE}/confirm-draft-1440.png`, fullPage: true});
    await dialog.getByRole('button', {name: '移入回收站'}).click();
    await expect(rowFor(page, oldest)).toHaveCount(0);

    // Restore + open: the unconfirmed message belonged to the local draft and is gone.
    await page.locator('.conversation-list').getByRole('button', {name: /^回收站/}).click();
    await trashDialog(page).locator('.trash-item').filter({hasText: oldest})
        .getByRole('button', {name: /恢复/}).click();
    await expect(rowFor(page, oldest)).toHaveCount(1);
    await closeTrash(page);
    await select(page, oldest);
    await expect(page.locator('.composer-pending')).toHaveCount(0);
    await expect(page.locator('.timeline')).not.toContainText('这条消息还没确认送达');
});

test('D1 移入确认：没有本地草稿时不出现草稿提示', async ({page}) => {
    const data = await open(page);
    const oldest = titleOf(data, OLDEST_CONVERSATION);
    await page.getByRole('button', {name: `${oldest} 的操作`}).click();
    await page.getByRole('option', {name: '移入回收站'}).click();
    const dialog = page.getByRole('dialog', {name: '移入回收站'});
    await expect(dialog).toBeVisible();
    await expect(dialog).not.toContainText(/草稿/);
});

test('D1 UX-04 说明文字：320px 下字号≥12px、行高充足、锁定后仍可读', async ({page}) => {
    const data = await open(page, {}, 320);
    await select(page, titleOf(data, MARKDOWN_CONVERSATION));
    const card = page.locator('.decision-card').first();
    const note = card.locator('.decision-option small').first();
    const style = await note.evaluate(element => {
        const computed = getComputedStyle(element);
        return {
            fontSize: parseFloat(computed.fontSize),
            lineHeight: computed.lineHeight,
            opacity: parseFloat(getComputedStyle(element.closest('.decision-option')!).opacity),
        };
    });
    expect(style.fontSize).toBeGreaterThanOrEqual(12);
    const lineHeight = style.lineHeight === 'normal' ? style.fontSize * 1.2 : parseFloat(style.lineHeight);
    expect(lineHeight).toBeGreaterThanOrEqual(style.fontSize * 1.4 - 0.5);
    expect(style.opacity).toBeGreaterThanOrEqual(0.5);

    // A submitted card (locked) keeps its explanation readable instead of fading the text out.
    await card.locator('.decision-option').first().click();
    await card.getByRole('button', {name: '提交回答'}).click();
    await expect(card.locator('.decision-state')).toContainText('已提交');
    const locked = await note.evaluate(element => ({
        opacity: parseFloat(getComputedStyle(element.closest('.decision-option')!).opacity),
        color: getComputedStyle(element).color,
    }));
    expect(locked.opacity).toBeGreaterThanOrEqual(0.5);
    expect(locked.color).not.toBe('rgba(0, 0, 0, 0)');
});

/* --------------------------- 8. D1 evidence: list/trash with a long title and the required states */

for (const width of [320, 1440] as const) {
    test(`D1 证据 ${width}px：列表与回收站长标题、加载/失败/空态、恢复故障截图`, async ({page}) => {
        await mkdir(EVIDENCE, {recursive: true});

        // Loaded list, including the very long title.
        let data = await open(page, {}, width);
        await expect(rowFor(page, titleOf(data, LONG_TITLE_CONVERSATION))).toHaveCount(1);
        await openList(page);
        await expect(rowFor(page, titleOf(data, LONG_TITLE_CONVERSATION))).toBeVisible();
        await page.screenshot({path: `${EVIDENCE}/list-${width}.png`});

        // First load in progress.
        await open(page, {listDelayMs: 1_500}, width, undefined, false);
        await openList(page);
        await expect(page.locator('.conversation-list')).toContainText('正在加载会话');
        await page.screenshot({path: `${EVIDENCE}/list-loading-${width}.png`});

        // First load failed: a retry, never the empty-project copy.
        await open(page, {listStatus: 503}, width, undefined, false);
        await openList(page);
        await expect(page.locator('.conversation-list-error')).toBeVisible();
        await page.screenshot({path: `${EVIDENCE}/list-failed-${width}.png`});

        // Empty project (its only conversation was moved away).
        data = await open(page, {}, width);
        await switchProject(page, '支付网关');
        const only = titleOf(data, ONLY_SECOND_PROJECT_CONVERSATION);
        await moveToTrash(page, only);
        await page.keyboard.press('Escape');
        await expect(page.locator('.conversation-empty-state')).toContainText('选一个会话');
        await page.screenshot({path: `${EVIDENCE}/list-empty-${width}.png`});

        // Trash with a long title, and the in-panel restore failure.
        data = await open(page, {restoreStatus: 500}, width);
        const longTitle = titleOf(data, LONG_TITLE_CONVERSATION);
        const panel = await trashAndOpen(page, longTitle);
        await expect(panel.locator('.trash-item')).toContainText(LONG_CONVERSATION_TITLE);
        await page.screenshot({path: `${EVIDENCE}/trash-long-${width}.png`});
        await panel.getByRole('button', {name: /恢复/}).click();
        await expect(panelFeedback(panel)).toBeVisible();
        await page.screenshot({path: `${EVIDENCE}/restore-failed-${width}.png`});
    });
}

/* ---------------- 9. Independent review: real async/concurrency combinations (R-01..R-05, UX-01) */

/** One call into the fixture's page-side controls. */
/**
 * 每条 SSE 订阅的 (conversationId, runId) 必须同属一个会话：跨会话交错正是服务端回 NOT_FOUND 的那种请求。
 * 归属只从 fixture 自己声明的 runs 读，不从页面推断。
 */
function illegalStreams(state: ReviewStubState, data: ReviewFixtureData):
    {conversationId: string; runId: string}[] {
    const owner = new Map<string, Set<string>>();
    for (const [conversationId, rows] of Object.entries(data.snapshots)) {
        owner.set(conversationId, new Set((rows.runs ?? []).map(run => run.runId)));
    }
    return state.streams.filter(stream => !owner.get(stream.conversationId)?.has(stream.runId));
}

const streamsOf = (state: ReviewStubState, conversationId: string) =>
    state.streams.filter(stream => stream.conversationId === conversationId);

const control = (page: Page, action: string, ...args: unknown[]): Promise<unknown> =>
    page.evaluate(({name, values}) => {
        const api = (window as unknown as {
            __reviewControl: Record<string, (...params: unknown[]) => unknown>;
        }).__reviewControl;
        return api[name](...values);
    }, {name: action, values: args});

const listAnswers = async (page: Page) => (await stateOf(page)).listResponses;

test('R-01/R-05 A 有回收站内容、切 B 首读失败：B 不显示 A 条目/恢复，旧 A 失败不把 B 标成 stale', async ({page}) => {
    const data = await open(page);
    const trashed = titleOf(data, OLDEST_CONVERSATION);
    await moveToTrash(page, trashed);
    await expect(page.locator('.conversation-list').getByRole('button', {name: /^回收站/})).toHaveCount(1);

    // A's own next read fails while it already has rows: that is the "stale" state.
    await control(page, 'failNextList', REVIEW_PROJECT_ID, 'active', 503);
    await expect(page.locator('.conversation-stale')).toBeVisible({timeout: 8_000});

    // B's first read fails for both lists. The old project's stale flag and its trash rows must not leak.
    await control(page, 'failNextList', REVIEW_SECOND_PROJECT_ID, 'active', 503);
    await control(page, 'failNextList', REVIEW_SECOND_PROJECT_ID, 'trash', 503);
    await switchProject(page, '支付网关');
    await expect(page.locator('.conversation-list-error')).toBeVisible();
    await expect(page.locator('.conversation-stale')).toHaveCount(0);
    await expect(page.locator('.conversation-item[title="' + trashed + '"]')).toHaveCount(0);

    await page.locator('.conversation-list').getByRole('button', {name: /^回收站/}).click();
    const panel = trashDialog(page);
    await expect(panel).toBeVisible();
    await expect(panel.locator('.trash-item')).toHaveCount(0);
    await expect(panel).not.toContainText(trashed);
    await expect(panel.getByRole('button', {name: /恢复/})).toHaveCount(0);

    // Recover B: a later successful read must still show only B's own (empty) trash, never A's row.
    await closeTrash(page);
    await page.locator('.conversation-list').getByRole('button', {name: '重试'}).click();
    await expect.poll(async () => (await stateOf(page)).listResponses
        .filter(item => item.projectId === REVIEW_SECOND_PROJECT_ID && item.kind === 'trash'
            && item.status === 200).length, {timeout: 8_000}).toBeGreaterThan(0);
    await page.locator('.conversation-list').getByRole('button', {name: /^回收站/}).click();
    await expect(trashDialog(page).locator('.trash-item')).toHaveCount(0);
    await expect(trashDialog(page)).not.toContainText(trashed);
    await expect(page.locator('.conversation-stale')).toHaveCount(0);
});

test('R-02 删除已提交但响应丢失、旧 [a,b] 列表在飞：必须补一次真读并选幸存首条，旧响应不回写', async ({page}) => {
    const data = await open(page, {deleteApplyThenDrop: true, submitNetworkError: true});
    const removed = titleOf(data, OLDEST_CONVERSATION);
    const survivor = titleOf(data, NEWEST_CONVERSATION);

    // Local work that a successful move must clean up: one unconfirmed message.
    await select(page, removed);
    await page.locator('.composer textarea').fill('还没确认送达的消息');
    await page.locator('.composer').getByRole('button', {name: '发送'}).click();
    await expect(page.locator('.composer-pending')).toContainText('还没确认送达');

    // Hold the next active read (its body still contains the row about to be removed).
    await control(page, 'holdNextLists', 1, 'active');
    await page.evaluate(() => {
        Object.defineProperty(document, 'visibilityState', {value: 'visible', configurable: true});
        document.dispatchEvent(new Event('visibilitychange'));
    });
    await expect.poll(async () => (await listAnswers(page)).filter(item => item.held && item.resolvedAt === null).length)
        .toBeGreaterThan(0);
    const held = (await listAnswers(page)).find(item => item.held && item.resolvedAt === null)!;
    expect(held.ids).toContain(OLDEST_CONVERSATION);

    // The server removes it but the response is lost: the page must reconcile with a real read.
    await moveToTrash(page, removed);
    await control(page, 'releaseLists');

    await expect.poll(async () => (await orderOf(page))[0], {timeout: 8_000}).toBe(survivor);
    await expect(rowFor(page, removed)).toHaveCount(0);
    // A fresh answer exists (not the held one) and it does not carry the removed row.
    const answers = await listAnswers(page);
    const fresh = answers.filter(item => item.kind === 'active' && item.status === 200
        && item.ids !== undefined && item.id > held.id);
    expect(fresh.length).toBeGreaterThan(0);
    expect(fresh.some(item => !item.ids.includes(OLDEST_CONVERSATION))).toBe(true);
    // The unconfirmed draft went with the conversation.
    const stored = await page.evaluate(() => JSON.stringify({...sessionStorage, ...localStorage}));
    expect(stored).not.toContain('还没确认送达的消息');
    await expect(page.locator('.composer-pending')).toHaveCount(0);
});

test('R-02b 移走后停止该会话的流：运行结束再移入，tail 必须被中止', async ({page}) => {
    const data = await open(page);
    const streamed = titleOf(data, MARKDOWN_CONVERSATION);
    await select(page, streamed);
    await expect(page.locator('.bubble.agent.streaming')).toBeVisible({timeout: 5_000});
    const opened = (await stateOf(page)).streams.filter(item => item.cancelledAt === null);
    expect(opened.length).toBeGreaterThan(0);

    // End the run first (a RUNNING run refuses the move with 409 by design), then move it away.
    await control(page, 'endRuns', MARKDOWN_CONVERSATION);
    await page.waitForTimeout(4_500); // the snapshot poll notices the ended run
    await moveToTrash(page, streamed);
    const deletedAtMs = Date.now();
    await expect(rowFor(page, streamed)).toHaveCount(0);
    await expect(page.locator('.bubble.agent.streaming')).toHaveCount(0);
    // A removed conversation must not have its tail re-opened afterwards.
    await page.waitForTimeout(1_500);
    expect((await stateOf(page)).streams
        .filter(item => item.conversationId === MARKDOWN_CONVERSATION && item.openedAt >= deletedAtMs))
        .toHaveLength(0);
});

test('R-03 旧的 active 读取不得把服务端已更新的顺序改回去；A→B→A 按 generation 隔离', async ({page}) => {
    const data = await open(page);
    const first = titleOf(data, OLDEST_CONVERSATION);
    const second = titleOf(data, NEWEST_CONVERSATION);

    // 屏障：挂住一次 active 读取（旧顺序：second 在前）。
    await control(page, 'holdNextLists', 1, 'active');
    await page.evaluate(() => {
        Object.defineProperty(document, 'visibilityState', {value: 'visible', configurable: true});
        document.dispatchEvent(new Event('visibilitychange'));
    });
    await expect.poll(async () => (await listAnswers(page))
        .filter(item => item.kind === 'active' && item.held && item.resolvedAt === null).length).toBe(1);
    const stale = (await listAnswers(page)).filter(item => item.kind === 'active' && item.held)
        .sort((x, y) => y.id - x.id)[0];

    // 服务端把 first 排到最前（发送受理 → fresh 读取上屏）。
    await select(page, first);
    await send(page, '把这条会话排到最前');
    await expect.poll(async () => (await orderOf(page))[0], {timeout: 8_000}).toBe(first);

    // 放回旧正文：旧顺序不得把 first 改回去。
    expect(await control(page, 'releaseList', stale.id)).toBe(true);
    await expect.poll(async () => (await listAnswers(page))
        .find(item => item.id === stale.id)?.bodyReadAt ?? null).not.toBeNull();
    expect((await orderOf(page))[0], 'the stale read must not reorder').toBe(first);

    // Project generation: hold both projects' reads, switch A→B→A quickly, release out of order.
    await control(page, 'holdNextLists', 2, 'active');
    await switchProject(page, '支付网关');
    await switchProject(page, '生产环境工作台重构验收项目');
    await expect.poll(async () => (await listAnswers(page)).filter(item => item.held && item.resolvedAt === null).length)
        .toBeGreaterThanOrEqual(2);
    await control(page, 'releaseLists');
    await expect.poll(() => orderOf(page)).toContain(second);
    await expect.poll(() => orderOf(page)).toContain(first);
    await expect(page.locator('.conversation-item[title="' + titleOf(data, ONLY_SECOND_PROJECT_CONVERSATION) + '"]'))
        .toHaveCount(0);
});

test('R-04 审核答案服务端已 SENDING/DELIVERED 但响应丢失：主动重读显示已接受、不重复提交、不提示直接重试', async ({page}) => {
    for (const delivery of ['SENDING', 'DELIVERED'] as const) {
        const data = await open(page, {answerApplyThenDrop: true, answerDelivery: delivery});
        await select(page, titleOf(data, MARKDOWN_CONVERSATION));
        const card = page.locator('.decision-card')
            .filter({has: page.locator('.decision-kind', {hasText: 'toolPermission'})});
        await card.locator('.decision-option').first().click();
        await card.getByRole('button', {name: '提交回答'}).click();
        await expect.poll(async () => (await stateOf(page)).answers.length).toBe(1);

        // The server accepted it before the transport failed: the page has to re-read and show that fact.
        await expect.poll(async () => page.locator('.decision-note').count(), {timeout: 8_000}).toBe(0);
        if (delivery === 'SENDING') {
            await expect(page.locator('.decision-card').filter({hasText: '已提交'}))
                .toHaveCount(1, {timeout: 8_000});
            await expect(page.locator('.decision-card').getByRole('button', {name: '提交回答'}).first())
                .toBeDisabled();
        } else {
            // DELIVERED is closed history: that permission card is gone. The form card stays (its own
            // question text also contains the permission wording, so it is selected by its kind instead).
            const permissionCard = page.locator('.decision-card')
                .filter({has: page.locator('.decision-kind', {hasText: 'toolPermission'})});
            await expect(permissionCard).toHaveCount(0, {timeout: 8_000});
            await expect(page.locator('.answered-decisions')).toContainText(LONG_QUESTION.slice(0, 12));
        }
        await page.waitForTimeout(400);
        expect((await stateOf(page)).answers).toHaveLength(1);
        await expect(page.locator('.decision-actions').filter({hasText: /直接重试|重新提交/})).toHaveCount(0);
    }
});

test('R-04b QUEUED 时被拒（409）：说明不能回答、不重复提交、红点保留', async ({page}) => {
    const data = await open(page, {answerStatus: 409});
    const single = titleOf(data, SINGLE_QUESTION_CONVERSATION);
    await select(page, single);
    await page.locator('.decision-card .decision-option').first().click();
    await page.locator('.decision-card').getByRole('button', {name: '提交回答'}).click();
    await expect(page.getByRole('alert')).toContainText(/不能回答|已经|失效/);
    await expect(page.locator('.decision-card .decision-state')).not.toContainText('已提交');
    await page.waitForTimeout(300);
    expect((await stateOf(page)).answers).toHaveLength(1);
    await expect.poll(async () => (await dotState(page, single)).lit).toBe(true);
});

test('UX-01 恢复已提交丢响应且旧 trash 读取在飞：必须有新读取并对账移除，旧 body 不回写', async ({page}) => {
    const data = await open(page, {restoreApplyThenDrop: true});
    const restored = titleOf(data, OLDEST_CONVERSATION);
    await moveToTrash(page, restored);

    // 屏障：先挂住面板已发出的旧 trash 读取，再挂住未知之后新发的对账读取（两个请求分开记 id）。
    await control(page, 'holdNextLists', 1, 'trash');
    await page.locator('.conversation-list').getByRole('button', {name: /^回收站/}).click();
    const panel = trashDialog(page);
    await expect(panel).toBeVisible();
    await expect.poll(async () => (await listAnswers(page))
        .filter(item => item.kind === 'trash' && item.held && item.resolvedAt === null).length)
        .toBeGreaterThan(0);
    const stale = (await listAnswers(page)).find(item => item.kind === 'trash' && item.held)!;
    expect(stale.ids).toContain(OLDEST_CONVERSATION);

    // 第二次 armed：未知之后的 fresh 对账读必须单独挂住，不能被旧读的 hold 额度误消费。
    await control(page, 'holdNextLists', 1, 'trash');
    await panel.getByRole('button', {name: /恢复/}).click();
    await expect(panelFeedback(panel)).toBeVisible();
    await expect(panel).toContainText(/未能确认|结果未确认|无法确认|未知/);
    await expect(panel).not.toContainText(/会话已回到列表|这次恢复没有完成/);
    expect((await stateOf(page)).restoreAttempts).toHaveLength(1);

    // 新对账读（id 大于旧读）已挂起：只释放它，旧 body 继续挂着。
    await expect.poll(async () => (await listAnswers(page))
        .filter(item => item.kind === 'trash' && item.id > stale.id && item.held
            && item.resolvedAt === null).length, {timeout: 8_000}).toBe(1);
    const derived = (await listAnswers(page))
        .find(item => item.kind === 'trash' && item.id > stale.id && item.held)!;
    expect(await control(page, 'releaseList', derived.id), 'release the reconcile read only').toBe(true);

    // A genuinely new trash read (issued after the restore) must exist and must not carry the row.
    await expect.poll(async () => (await listAnswers(page)).filter(item => item.kind === 'trash'
        && item.id > stale.id && item.status === 200 && !item.ids.includes(OLDEST_CONVERSATION)).length,
        {timeout: 8_000}).toBeGreaterThan(0);
    await expect.poll(async () => panel.locator('.trash-item').filter({hasText: restored}).count(),
        {timeout: 8_000}).toBe(0);
    await expect(rowFor(page, restored)).toHaveCount(1);

    // 再放回旧 body（它仍列出该会话）：先等页面**真的读走这个旧响应正文**，再检查页面处理结果。
    // `bodyReadAt` 由 fixture 在页面真正读完该响应正文（`http-client` 的 `parseBody` → `response.text()`）之后标记：
    // 它证明的是“页面已消费 stale.id 的正文”，而不是“测试已放行”，也不是一个固定时长；
    // 它也不代表 React 已提交。之后的 DOM 断言才是“页面处理完这个旧 ticket 之后”的结果。
    expect(await control(page, 'releaseList', stale.id), 'release the stale read afterwards').toBe(true);
    await expect.poll(async () => (await listAnswers(page)).find(item => item.id === stale.id)?.bodyReadAt ?? null,
        {timeout: 8_000}).not.toBeNull();
    // 页面已消费旧 ticket：旧行不得复活（真实函数的旧 seq 守卫拒绝它）。
    await expect(panel.locator('.trash-item').filter({hasText: restored})).toHaveCount(0);
    await expect(panel).toContainText(/会话已回到列表/);
    // 受控读取全部清空：没有残留的 held id，也没有在飞读取。
    await expect.poll(async () => (await listAnswers(page))
        .filter(item => item.held && item.resolvedAt === null).length).toBe(0);
    await expect.poll(async () => (await stateOf(page)).listInFlight).toBe(0);
    expect((await stateOf(page)).restoreAttempts).toHaveLength(1);
});

test('UX-01b 恢复派生子读取挂起后关闭面板并切项目：放回时不回写旧 trash/phase/stale', async ({page}) => {
    const data = await open(page, {restoreApplyThenDrop: true});
    const restored = titleOf(data, OLDEST_CONVERSATION);
    await moveToTrash(page, restored);
    await page.locator('.conversation-list').getByRole('button', {name: /^回收站/}).click();
    const panel = trashDialog(page);
    await expect(panel).toBeVisible();

    // Hold the reconcile reads the unknown branch starts.
    await control(page, 'holdNextLists', 2);
    await panel.getByRole('button', {name: /恢复/}).click();
    await expect(panelFeedback(panel)).toBeVisible();
    await expect.poll(async () => (await listAnswers(page)).filter(item => item.held && item.resolvedAt === null).length)
        .toBeGreaterThan(0);

    // Close the panel and leave the project before the held reads are released.
    await closeTrash(page);
    await switchProject(page, '支付网关');
    await control(page, 'releaseLists');

    const only = titleOf(data, ONLY_SECOND_PROJECT_CONVERSATION);
    await expect.poll(() => orderOf(page)).toEqual([only]);
    await expect(page.locator('.conversation-list-error')).toHaveCount(0);
    await expect(page.locator('.conversation-stale')).toHaveCount(0);
    await page.locator('.conversation-list').getByRole('button', {name: /^回收站/}).click();
    await expect(trashDialog(page).locator('.trash-item')).toHaveCount(0);
    await expect(trashDialog(page)).not.toContainText(restored);
});

/* ------------- 10. D6: the review's remaining counterexamples, as real browser combinations ------------- */

test('D6-1 R-04a 已接受但丢响应、snapshot 与列表再读都失败：不得二次提交，只保留“重新核对”', async ({page}) => {
    const data = await open(page, {});
    await select(page, titleOf(data, MARKDOWN_CONVERSATION));
    const card = page.locator('.decision-card')
        .filter({has: page.locator('.decision-kind', {hasText: 'toolPermission'})});
    await control(page, 'holdAnswerResponses');
    await card.locator('.decision-option').first().click();
    await card.getByRole('button', {name: '提交回答'}).click();
    await expect.poll(async () => (await stateOf(page)).answers.length).toBe(1);

    // The follow-up reads fail too: the page cannot prove the decision is still answerable.
    await control(page, 'failNextSnapshots', 4);
    await control(page, 'failNextList', REVIEW_PROJECT_ID, 'active', 503);
    await control(page, 'failNextList', REVIEW_PROJECT_ID, 'trash', 503);
    await control(page, 'releaseAnswer', LONG_OPTION_DECISION_ID, 'unknown');

    await expect(page.locator('.decision-card .decision-note')).toContainText(/待确认|未能确认|核对/);
    // A second press must not create a second POST while the outcome is unknown.
    await card.getByRole('button', {name: '提交回答'}).click({force: true}).catch(() => undefined);
    await page.waitForTimeout(400);
    expect((await stateOf(page)).answers, 'no second answer POST').toHaveLength(1);
});

test('D6-2 R-03a 旧的 active 列表读取不得覆盖更新的列表事实；审核回答不置顶', async ({page}) => {
    const data = await open(page);
    const target = titleOf(data, SINGLE_QUESTION_CONVERSATION);
    const newerTitle = '服务器上更新的标题：另一个标签页刚刚改过';
    await select(page, target);
    const indexBefore = (await orderOf(page)).indexOf(target);
    expect(indexBefore, '目标行在列表里').toBeGreaterThanOrEqual(0);

    // 屏障：挂住下一次 active 列表读取，它的正文在改名前就固定了。
    await control(page, 'holdNextLists', 1, 'active');
    await page.evaluate(() => {
        Object.defineProperty(document, 'visibilityState', {value: 'visible', configurable: true});
        document.dispatchEvent(new Event('visibilitychange'));
    });
    await expect.poll(async () => (await listAnswers(page))
        .filter(item => item.kind === 'active' && item.held && item.resolvedAt === null).length).toBe(1);
    const stale = (await listAnswers(page)).filter(item => item.kind === 'active' && item.held)
        .sort((a, b) => b.id - a.id)[0];

    await control(page, 'renameRow', SINGLE_QUESTION_CONVERSATION, newerTitle);

    // 审核回答被受理后的 fresh 列表读取把新标题带上屏（不受忙槽限制）。
    await page.locator('.decision-card .decision-option').first().click();
    await page.locator('.decision-card').getByRole('button', {name: '提交回答'}).click();
    await expect(rowFor(page, newerTitle)).toHaveCount(1);
    // 用户口径：审核回答不是使用，不得置顶。
    expect((await orderOf(page)).indexOf(newerTitle), '回答审核不得改变排序').toBe(indexBefore);

    // 放回旧正文：它比新读取旧，不得把标题改回去。
    expect(await control(page, 'releaseList', stale.id), 'release the stale active read').toBe(true);
    await expect.poll(async () => (await listAnswers(page))
        .find(item => item.id === stale.id)?.bodyReadAt ?? null).not.toBeNull();
    await expect(rowFor(page, newerTitle), 'the old read must not restore the old title').toHaveCount(1);
    expect((await orderOf(page)).indexOf(newerTitle), 'the stale read must not reorder').toBe(indexBefore);
    await expect.poll(async () => (await listAnswers(page))
        .filter(item => item.held && item.resolvedAt === null).length).toBe(0);
});

test('D6-3 UX-01a 恢复未知且对账 trash 读失败：保持未知，不得宣称“仍在回收站”', async ({page}) => {
    const data = await open(page, {restoreApplyThenDrop: true});
    const restored = titleOf(data, OLDEST_CONVERSATION);
    await moveToTrash(page, restored);
    await page.locator('.conversation-list').getByRole('button', {name: /^回收站/}).click();
    const panel = trashDialog(page);
    await expect(panel).toBeVisible();

    // The reconcile trash read fails: null is not "the conversation is still in the trash".
    await control(page, 'failNextList', REVIEW_PROJECT_ID, 'trash', 503);
    await panel.getByRole('button', {name: /恢复/}).click();
    await expect(panelFeedback(panel)).toBeVisible();
    await expect(panel).toContainText(/未能确认|结果未确认|核对/);
    await expect(panel).not.toContainText(/没有完成|仍在回收站/);
    await expect.poll(async () => (await listAnswers(page))
        .filter(item => item.kind === 'trash' && item.status === 503).length).toBeGreaterThan(0);
});

test('D6-4 UX-01b 较新的 trash 读取含有效行后，旧读取的外层续体不得移除该行', async ({page}) => {
    const data = await open(page, {restoreApplyThenDrop: true});
    const restored = titleOf(data, OLDEST_CONVERSATION);
    await moveToTrash(page, restored);
    await page.locator('.conversation-list').getByRole('button', {name: /^回收站/}).click();
    const panel = trashDialog(page);
    await expect(panel).toBeVisible();

    const before = (await listAnswers(page)).filter(item => item.kind === 'trash').length;
    // Hold the unknown-branch reconcile read; it captured an empty trash. Its id is the baseline.
    await control(page, 'holdNextLists', 1, 'trash');
    await panel.getByRole('button', {name: /恢复/}).click();
    await expect(panelFeedback(panel)).toBeVisible();
    await expect.poll(async () => (await listAnswers(page))
        .filter(item => item.kind === 'trash' && item.held && item.resolvedAt === null).length).toBeGreaterThan(0);
    const held = (await listAnswers(page)).filter(item => item.kind === 'trash' && item.held)
        .sort((a, b) => b.id - a.id)[0];

    // Another tab moved it back into the trash; a newer read (id > held) must really complete with it.
    await control(page, 'retrash', OLDEST_CONVERSATION);
    await page.evaluate(() => {
        Object.defineProperty(document, 'visibilityState', {value: 'visible', configurable: true});
        document.dispatchEvent(new Event('visibilitychange'));
    });
    await expect.poll(async () => (await listAnswers(page))
        .some(item => item.kind === 'trash' && item.id > held.id && item.status === 200
            && item.resolvedAt !== null && item.ids.includes(OLDEST_CONVERSATION)),
        {timeout: 8_000}).toBe(true);
    expect((await listAnswers(page)).filter(item => item.kind === 'trash').length).toBeGreaterThan(before);
    // Release the older empty answer: the newer server fact must survive it.
    await control(page, 'releaseLists');
    await page.waitForTimeout(800);
    await expect(panel.locator('.trash-item').filter({hasText: restored})).toHaveCount(1);
});

test('D6-5 UX-01c 同项目关闭后面板重开：旧派生子读取占槽也必须发起新的 trash 读取', async ({page}) => {
    const data = await open(page, {restoreApplyThenDrop: true});
    const restored = titleOf(data, OLDEST_CONVERSATION);
    await moveToTrash(page, restored);
    await page.locator('.conversation-list').getByRole('button', {name: /^回收站/}).click();
    let panel = trashDialog(page);
    await expect(panel).toBeVisible();

    await control(page, 'holdNextLists', 1, 'trash');
    await panel.getByRole('button', {name: /恢复/}).click();
    await expect(panelFeedback(panel)).toBeVisible();
    await expect.poll(async () => (await listAnswers(page))
        .filter(item => item.kind === 'trash' && item.held && item.resolvedAt === null).length).toBeGreaterThan(0);
    const before = (await listAnswers(page)).filter(item => item.kind === 'trash').length;
    const heldTrashId = (await listAnswers(page)).filter(item => item.kind === 'trash' && item.held)[0]?.id ?? 0;

    await closeTrash(page);
    await page.locator('.conversation-list').getByRole('button', {name: /^回收站/}).click();
    panel = trashDialog(page);
    await expect(panel).toBeVisible();
    // A panel reopened in the same project must still get its own new read.
    await expect.poll(async () => (await listAnswers(page)).filter(item => item.kind === 'trash'
        && item.id > heldTrashId).length, {timeout: 8_000}).toBeGreaterThan(0);
    await expect.poll(async () => (await listAnswers(page)).filter(item => item.kind === 'trash').length,
        {timeout: 8_000}).toBeGreaterThan(before);
    await control(page, 'releaseLists');
    await expect.poll(async () => panel.locator('.trash-item').filter({hasText: restored}).count(),
        {timeout: 8_000}).toBe(0);
});

test('D6-6 R-04b A 的未知答案回执不得污染 B 的错误/busy，也不得把 B 的读取当作 A 的核对', async ({page}) => {
    const data = await open(page);
    const aConversation = titleOf(data, SINGLE_QUESTION_CONVERSATION);
    const only = titleOf(data, ONLY_SECOND_PROJECT_CONVERSATION);
    await select(page, aConversation);
    await control(page, 'holdAnswerResponses');
    await page.locator('.decision-card .decision-option').first().click();
    await page.locator('.decision-card').getByRole('button', {name: '提交回答'}).click();
    await expect.poll(async () => (await stateOf(page)).answers.length).toBe(1);

    await switchProject(page, '支付网关');
    await expect.poll(() => orderOf(page)).toEqual([only]);
    const readsBefore = (await stateOf(page)).listResponses.filter(item => item.projectId === REVIEW_SECOND_PROJECT_ID
        && item.kind === 'active').length;
    const snapshotsBefore = (await stateOf(page)).calls.filter(call => call.includes('events?limit')).length;

    await control(page, 'releaseAnswer', SINGLE_QUESTION_DECISION_ID, 'unknown');
    await page.waitForTimeout(800);

    // B keeps its own state: no error banner at all (an absent banner cannot "not contain" text).
    expect(await page.locator('.error-banner').count(), 'no error banner on B').toBe(0);
    await expect(page.locator('.composer-pending')).toHaveCount(0);
    expect((await stateOf(page)).listResponses.filter(item => item.projectId === REVIEW_SECOND_PROJECT_ID
        && item.kind === 'active').length, 'no extra B list read for A').toBe(readsBefore);
    expect((await stateOf(page)).calls.filter(call => call.includes('events?limit')).length)
        .toBeLessThanOrEqual(snapshotsBefore + 1);
});

/* --------------------------- 11. D6: corrected browser triggers for the earlier R/UX counterexamples --------------------------- */

test('D6-7 R-01 校正：A 回收站已加载过，B 首读与面板打开读都失败，仍不得展示 A 的行/恢复', async ({page}) => {
    const data = await open(page);
    const trashed = titleOf(data, OLDEST_CONVERSATION);
    await moveToTrash(page, trashed);
    // Load A's trash first: this is what a cross-project leak would leave behind.
    await page.locator('.conversation-list').getByRole('button', {name: /^回收站/}).click();
    await expect(trashDialog(page).locator('.trash-item').filter({hasText: trashed})).toHaveCount(1);
    await closeTrash(page);

    await control(page, 'failNextList', REVIEW_SECOND_PROJECT_ID, 'active', 503);
    await control(page, 'failNextList', REVIEW_SECOND_PROJECT_ID, 'trash', 503);
    await switchProject(page, '支付网关');
    await expect(page.locator('.conversation-list-error')).toBeVisible();
    // The panel's own on-open read fails as well: it must not fall back to the A cache.
    await control(page, 'failNextList', REVIEW_SECOND_PROJECT_ID, 'trash', 503);
    await page.locator('.conversation-list').getByRole('button', {name: /^回收站/}).click();
    const panel = trashDialog(page);
    await expect(panel).toBeVisible();
    await expect(panel.locator('.trash-item')).toHaveCount(0);
    await expect(panel).not.toContainText(trashed);
    await expect(panel.getByRole('button', {name: /恢复/})).toHaveCount(0);
});

test('D6-8 R-05 校正：A 的无声重试在飞时切 B，之后 A 失败不得把 B 标 stale', async ({page}) => {
    const data = await open(page);
    await control(page, 'failNextList', REVIEW_PROJECT_ID, 'active', 503);
    await expect(page.locator('.conversation-stale')).toBeVisible({timeout: 8_000});

    // A retry read without a signal is held, then the project switches before it fails.
    await control(page, 'holdNextLists', 1, 'active');
    await page.locator('.conversation-stale').getByRole('button', {name: '重试'}).click();
    await expect.poll(async () => (await listAnswers(page))
        .filter(item => item.kind === 'active' && item.held && item.resolvedAt === null).length).toBeGreaterThan(0);
    await switchProject(page, '支付网关');
    await expect(page.locator('.conversation-list')).toContainText(titleOf(data, ONLY_SECOND_PROJECT_CONVERSATION));
    await control(page, 'failNextList', REVIEW_PROJECT_ID, 'active', 503);
    await control(page, 'releaseLists');
    await page.waitForTimeout(800);
    await expect(page.locator('.conversation-stale')).toHaveCount(0);
    await expect(page.locator('.conversation-list-error')).toHaveCount(0);
});

test('D6-9 R-03 校正：旧的 active 读取在 A 移入回收站与 A→B→A 之后才放回，不得写回旧行', async ({page}) => {
    const data = await open(page);
    const a = titleOf(data, OLDEST_CONVERSATION);
    await select(page, a);
    // 屏障：A 的一次 active 读取被挂住，正文停在移入回收站之前（还含这一行）。
    await control(page, 'holdNextLists', 1, 'active');
    await page.evaluate(() => {
        Object.defineProperty(document, 'visibilityState', {value: 'visible', configurable: true});
        document.dispatchEvent(new Event('visibilitychange'));
    });
    await expect.poll(async () => (await listAnswers(page))
        .filter(item => item.kind === 'active' && item.held && item.resolvedAt === null).length).toBe(1);
    const stale = (await listAnswers(page)).filter(item => item.kind === 'active' && item.held)
        .sort((x, y) => y.id - x.id)[0];
    expect(stale.ids).toContain(OLDEST_CONVERSATION);

    // 这一行被移走（服务端事实），再 A→B→A 回来。
    await moveToTrash(page, a);
    await expect(rowFor(page, a)).toHaveCount(0);
    await switchProject(page, '支付网关');
    await expect.poll(() => orderOf(page)).toEqual([titleOf(data, ONLY_SECOND_PROJECT_CONVERSATION)]);
    await switchProject(page, '生产环境工作台重构验收项目');
    await expect.poll(() => orderOf(page)).not.toContain(a);

    // 放回移走前的旧正文：旧代次/旧序号的答案不得把这一行写回列表。
    expect(await control(page, 'releaseList', stale.id), 'release the stale read after the return').toBe(true);
    await expect.poll(async () => (await listAnswers(page))
        .find(item => item.id === stale.id)?.bodyReadAt ?? null).not.toBeNull();
    await expect(rowFor(page, a), 'the stale read must not write the trashed row back').toHaveCount(0);
    await expect.poll(async () => (await listAnswers(page))
        .filter(item => item.held && item.resolvedAt === null).length).toBe(0);
});

test('D6-10 UX-01 校正：只关闭面板（项目不变），放回旧派生读也不得回写 trash/phase/stale', async ({page}) => {
    const data = await open(page, {restoreApplyThenDrop: true});
    const restored = titleOf(data, OLDEST_CONVERSATION);
    await moveToTrash(page, restored);
    await page.locator('.conversation-list').getByRole('button', {name: /^回收站/}).click();
    const panel = trashDialog(page);
    await expect(panel).toBeVisible();

    await control(page, 'holdNextLists', 1);
    await panel.getByRole('button', {name: /恢复/}).click();
    await expect(panelFeedback(panel)).toBeVisible();
    await expect.poll(async () => (await listAnswers(page)).filter(item => item.held && item.resolvedAt === null).length)
        .toBe(1);
    const heldId = (await listAnswers(page)).filter(item => item.held).sort((a, b) => b.id - a.id)[0].id;
    await closeTrash(page);
    await control(page, 'releaseLists');
    // Nothing may stay held: a permanent hold is not evidence of the old write, it is a stuck fixture.
    expect((await listAnswers(page)).filter(item => item.held && item.resolvedAt === null)).toHaveLength(0);
    await page.waitForTimeout(800);

    // Same project, panel closed: nothing may be written back from the cancelled restore reads.
    await page.locator('.conversation-list').getByRole('button', {name: /^回收站/}).click();
    await expect(trashDialog(page).locator('.trash-item').filter({hasText: restored})).toHaveCount(0);
    await expect(page.locator('.conversation-list-error')).toHaveCount(0);
    await expect(page.locator('.conversation-stale')).toHaveCount(0);
});

/* ------------------------- 12. D7: the unconfirmed-answer lock, its re-check, and its ownership ------------------------- */

const answerPosts = async (page: Page) => (await stateOf(page)).answers.filter(item => item.status !== 0).length;
const snapshotReads = async (page: Page) => (await stateOf(page)).calls
    .filter(call => call.includes('events?limit') && call.startsWith('GET')).length;

test('D7-1 未知后“重新核对”只发 GET；有效 snapshot 确认 QUEUED 空答案才解锁可重答', async ({page}) => {
    const data = await open(page, {answerNetworkError: true});
    await select(page, titleOf(data, SINGLE_QUESTION_CONVERSATION));
    const card = page.locator('.decision-card');
    await card.locator('.decision-option').first().click();
    await card.getByRole('button', {name: '提交回答'}).click();
    await expect(card.locator('.decision-note')).toContainText(/待确认|未能确认|核对/);
    const postsAfterUnknown = (await stateOf(page)).answers.length;
    const readsAfterUnknown = await snapshotReads(page);

    // The server never stored it, so an authoritative read proves it is still answerable.
    const recheck = card.getByRole('button', {name: /重新核对|核对/});
    await expect(recheck).toBeVisible();
    await recheck.click();
    await expect.poll(async () => snapshotReads(page), {timeout: 8_000}).toBeGreaterThan(readsAfterUnknown);
    expect((await stateOf(page)).answers.length, 'the re-check must not POST an answer').toBe(postsAfterUnknown);
    // Confirmed QUEUED with no answer: the card is answerable again and one new POST is accepted.
    await expect(card.getByRole('button', {name: '提交回答'})).toBeEnabled({timeout: 8_000});
    await card.getByRole('button', {name: '提交回答'}).click();
    await expect.poll(async () => (await stateOf(page)).answers.length).toBe(postsAfterUnknown + 1);
});

test('D7-2 未知后重读确认 SENDING：保持禁答，强制点击也不产生第二次 POST', async ({page}) => {
    const data = await open(page, {});
    await select(page, titleOf(data, MARKDOWN_CONVERSATION));
    const card = page.locator('.decision-card')
        .filter({has: page.locator('.decision-kind', {hasText: 'toolPermission'})});
    await control(page, 'holdAnswerResponses');
    await card.locator('.decision-option').first().click();
    await card.getByRole('button', {name: '提交回答'}).click();
    await expect.poll(async () => (await stateOf(page)).answers.length).toBe(1);
    await control(page, 'releaseAnswer', LONG_OPTION_DECISION_ID, 'unknown');

    await expect(page.locator('.decision-card').filter({hasText: '已提交'}).first().locator('.decision-state'))
        .toContainText('已提交', {timeout: 8_000});
    const permissionCard = page.locator('.decision-card')
        .filter({has: page.locator('.decision-kind', {hasText: 'toolPermission'})});
    const submit = permissionCard.getByRole('button', {name: '提交回答'});
    await expect(submit).toBeDisabled();
    await submit.click({force: true}).catch(() => undefined);
    await page.waitForTimeout(300);
    expect((await stateOf(page)).answers.length, 'total POSTs (accepted or failed)').toBe(1);
});

test('D7-3 未知后切出再回来：未确认锁与归属仍属该会话，列表读取不得代替核对', async ({page}) => {
    const data = await open(page, {});
    const a = titleOf(data, SINGLE_QUESTION_CONVERSATION);
    const b = titleOf(data, NEWEST_CONVERSATION);
    await select(page, a);
    const card = page.locator('.decision-card');
    await control(page, 'holdAnswerResponses');
    await card.locator('.decision-option').first().click();
    await card.getByRole('button', {name: '提交回答'}).click();
    await expect.poll(async () => (await stateOf(page)).answers.length).toBe(1);
    // Keep the outcome unconfirmed across the first reconcile attempt, then let the return re-read succeed.
    await control(page, 'failNextSnapshots', 2);
    await control(page, 'releaseAnswer', SINGLE_QUESTION_DECISION_ID, 'unknown');
    await expect(card.locator('.decision-note')).toContainText(/待确认|未能确认|核对/);

    await select(page, b);
    await select(page, a);
    await expect(page.locator('.decision-card')).toBeVisible();
    // Still locked: either the unconfirmed note or the accepted state, never an answerable card.
    await expect(page.locator('.decision-card .decision-note, .decision-card .decision-state').first())
        .toContainText(/待确认|未能确认|核对|已提交|等待送达/);
    await expect(page.locator('.decision-card').getByRole('button', {name: '提交回答'}).first())
        .toBeDisabled();
    expect((await stateOf(page)).answers.length, 'no automatic re-POST after returning').toBe(1);
});

/* ------------------------------- 13. D8 review M1/M2: the answer lock across a navigation ABA ------------------------------- */

const totalPosts = async (page: Page) => (await stateOf(page)).answers.length;

test('M1 A 未知后手动核对挂起→切 B→释放：B 无 A 提示、无额外核对读', async ({page}) => {
    const data = await open(page);
    const a = titleOf(data, SINGLE_QUESTION_CONVERSATION);
    const only = titleOf(data, ONLY_SECOND_PROJECT_CONVERSATION);
    await select(page, a);
    const card = page.locator('.decision-card');
    await control(page, 'holdAnswerResponses');
    await card.locator('.decision-option').first().click();
    await card.getByRole('button', {name: '提交回答'}).click();
    await expect.poll(async () => totalPosts(page)).toBe(1);
    await control(page, 'failNextSnapshots', 2);
    await control(page, 'releaseAnswer', SINGLE_QUESTION_DECISION_ID, 'unknown');
    // 自动核对按既有通用读失败行为失败，手动“重新核对”成为可达路径。
    const recheck = card.getByRole('button', {name: /重新核对|核对/});
    await expect(recheck).toBeVisible({timeout: 8_000});
    await expect(recheck).toBeEnabled();
    await expect(card.locator('.decision-state')).toContainText(/等待回应|未确认/);

    // 这里先隔离**已知的旧错误**：它来自“自动核对那次 503”（refresh 的通用读失败路径，D8 刻意不清
    // 其它操作的错误），与 M1 无关。显式关掉并确认 0，之后才看旧手动续体会不会重新污染。
    const banner = page.locator('.error-banner');
    await expect(banner).toHaveCount(1);
    await expect(banner).toContainText('UNAVAILABLE');
    await banner.getByRole('button', {name: '知道了'}).click();
    await expect(banner).toHaveCount(0);

    // 清掉可能残留的失败额度（否则下一次 snapshot 会被打成 503 而不是被挂起），然后只挂起核对读。
    await control(page, 'failNextSnapshots', 0);
    await control(page, 'holdNextSnapshots', 2);
    const aSnapshotsBefore = (await stateOf(page)).calls
        .filter(call => call.startsWith('GET /api/conversations/') && call.includes(`${SINGLE_QUESTION_CONVERSATION}/events`))
        .length;
    await recheck.click();
    await expect.poll(async () => (await stateOf(page)).snapshotHolds.length).toBeGreaterThan(0);
    // 切 B 之前：手动核对确实挂在 A 上，A 仍锁定，页面没有新错误、没有新提示。
    expect(await banner.count(), 'still no page error before leaving').toBe(0);
    expect(await page.locator('.answer-banner').count(), 'the notice is still on A before leaving').toBe(1);
    await expect(card.getByRole('button', {name: '提交回答'})).toBeDisabled();
    await page.screenshot({path: test.info().outputPath('m1-a-recheck-held.png'), fullPage: true});

    await switchProject(page, '支付网关');
    await expect.poll(() => orderOf(page)).toEqual([only]);
    const stateOnB = await stateOf(page);
    const bReadsBefore = stateOnB.listResponses
        .filter(item => item.projectId === REVIEW_SECOND_PROJECT_ID && item.kind === 'active').length;
    const bSnapshotsBefore = stateOnB.calls
        .filter(call => call.startsWith('GET /api/conversations/') && !call.includes(`${SINGLE_QUESTION_CONVERSATION}/events`))
        .length;

    await control(page, 'releaseSnapshots');
    await page.waitForTimeout(800);
    // 释放后：旧续体既没给 B 写错误/提示，也没替 B 读列表或快照，更没发第二次 POST。
    expect(await banner.count(), 'B must not show A error').toBe(0);
    expect(await page.locator('.answer-banner').count(), 'B must not show A answer notice').toBe(0);
    const afterRelease = await stateOf(page);
    expect(afterRelease.snapshotHolds, 'the held reconcile read was released').toEqual([]);
    expect(afterRelease.listResponses.filter(item => item.projectId === REVIEW_SECOND_PROJECT_ID
        && item.kind === 'active').length, 'no extra B list read for A').toBe(bReadsBefore);
    expect(afterRelease.calls.filter(call => call.startsWith('GET /api/conversations/')
        && !call.includes(`${SINGLE_QUESTION_CONVERSATION}/events`)).length, 'no extra B snapshot for A')
        .toBe(bSnapshotsBefore);
    expect(afterRelease.calls.filter(call => call.includes(`${SINGLE_QUESTION_CONVERSATION}/events`)).length,
        'the only A reconcile read is the held one').toBe(aSnapshotsBefore + 1);
    // 页面级忙态没有漏到 B：输入框仍可用（busy 会禁用它）。
    await expect(page.getByRole('textbox', {name: /写下这一轮/})).toBeEnabled();
    await expect(rowFor(page, only)).toHaveCount(1);
    expect(await totalPosts(page), 'no second answer POST').toBe(1);
    await page.screenshot({path: test.info().outputPath('m1-b-after-release.png'), fullPage: true});
});

test('M2 答案在受理前挂起、ABA 返回见到旧 QUEUED、再受理成功后再次提交不得第二 POST', async ({page}) => {
    const data = await open(page, {});
    const a = titleOf(data, SINGLE_QUESTION_CONVERSATION);
    const b = titleOf(data, NEWEST_CONVERSATION);
    await select(page, a);
    await control(page, 'holdAnswerBeforeAccept');
    const card = page.locator('.decision-card');
    await card.locator('.decision-option').first().click();
    await card.getByRole('button', {name: '提交回答'}).click();
    // Request reached the server, nothing accepted yet: the ABA snapshot must still show QUEUED.
    await expect.poll(async () => (await stateOf(page)).answerRequests.length).toBe(1);
    expect((await stateOf(page)).answers.filter(item => item.status === 202)).toHaveLength(0);

    // ABA while the answer is still only in flight: the server has not accepted it.
    await select(page, b);
    await select(page, a);
    await expect(page.locator('.decision-card .decision-state')).toContainText('等待回应');
    expect((await stateOf(page)).snapshotHolds).toEqual([]);

    // Now it is accepted and the receipt arrives on the old POST (a page that has since been rebuilt).
    await control(page, 'releaseAnswerBeforeAccept', SINGLE_QUESTION_DECISION_ID, 'accept');
    await expect.poll(async () => (await stateOf(page)).answers.filter(item => item.status === 202).length,
        {timeout: 8_000}).toBe(1);
    // 受理事实已经到达：重建的旧卡片（快照还停在 QUEUED）必须锁住，而不是可再点。
    const submit = page.locator('.decision-card').getByRole('button', {name: '提交回答'}).first();
    await expect(submit).toBeDisabled();
    await page.screenshot({path: test.info().outputPath('m2-aba-locked.png'), fullPage: true});
    // A second press must not create a second POST (the server would answer 409).
    await submit.click({force: true}).catch(() => undefined);
    await page.waitForTimeout(500);
    const afterPress = await stateOf(page);
    expect(afterPress.answerRequests.length, 'request count after the ABA return').toBe(1);
    expect(afterPress.answers.filter(item => item.status === 409), 'no server-side duplicate refusal')
        .toHaveLength(0);
    expect(await totalPosts(page), 'no second POST after ABA').toBe(1);
    // 锁不是永久的：服务端事实（SENDING）一旦读到，卡片按它展示。
    await expect(page.locator('.decision-card .decision-state'), 'the accepted state replaces the lock')
        .toContainText('已提交', {timeout: 12_000});
    await expect(page.locator('.answer-banner')).toHaveCount(0);
});

test('D9-R1 同项目切到另一个会话：旧页挂起的手动核对不得把新页输入锁住', async ({page}) => {
    const data = await open(page, {});
    const a = titleOf(data, SINGLE_QUESTION_CONVERSATION);
    const b = titleOf(data, NEWEST_CONVERSATION);
    await select(page, a);
    const card = page.locator('.decision-card');
    await control(page, 'holdAnswerResponses');
    await card.locator('.decision-option').first().click();
    await card.getByRole('button', {name: '提交回答'}).click();
    await expect.poll(async () => totalPosts(page)).toBe(1);
    await control(page, 'failNextSnapshots', 2);
    await control(page, 'releaseAnswer', SINGLE_QUESTION_DECISION_ID, 'unknown');
    const recheck = card.getByRole('button', {name: /重新核对|核对/});
    await expect(recheck).toBeEnabled({timeout: 8_000});
    // 手动核对挂起时切到同项目的另一个会话。
    await control(page, 'failNextSnapshots', 0);
    await control(page, 'holdNextSnapshots', 2);
    await recheck.click();
    await expect.poll(async () => (await stateOf(page)).snapshotHolds.length).toBeGreaterThan(0);
    await select(page, b);
    // 新页没有任何在进行的写操作：输入必须可用（忙态不能跟着旧页过来）。
    const composer = page.getByRole('textbox', {name: /写下这一轮/});
    await expect(composer).toBeEnabled();
    await control(page, 'releaseSnapshots');
    await page.waitForTimeout(500);
    await expect(composer).toBeEnabled();
    expect(await page.locator('.answer-banner').count(), 'B 不显示 A 的提示').toBe(0);
    expect(await totalPosts(page), 'no second answer POST').toBe(1);
    await page.screenshot({path: test.info().outputPath('d9-r1-b-composer-enabled.png'), fullPage: true});
});
