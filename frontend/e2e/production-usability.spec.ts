import {expect, test, type Locator, type Page, type TestInfo} from '@playwright/test';
import {installApiStub} from './api-stub';
import {
    API_FIXTURES,
    FIRST_PROJECT_CONVERSATION_COUNT,
    LONG_MODEL_LABEL,
    LONG_TITLE,
    SELECTED_CONVERSATION,
    SELECTED_CONVERSATION_INDEX,
} from './fixtures';
import * as probes from './probes';

/**
 * Production usability acceptance in a real browser (task T8).
 *
 * <p>Nine widths — 320, 360, 375, 390, 430, 768, 1080, 1081, 1440 — are each driven through the same
 * flow: no horizontal overflow; the approval menu opens upward inside the visual viewport with the
 * design's 6px gap and 8px margin; the model and effort menus stay inside that margin with the long model
 * name fully readable; the phone drawer fits, its scrim covers the viewport and its two levels work; the
 * conversation list survives fifty rows, its 61-character title stays complete (two clamped lines on
 * phones) and the full-title dialog is reachable and scrollable; the desktop keeps its three columns; and
 * focus/keyboard behaviour (Tab ring, Escape returning focus, arrow keys inside the listbox) holds.
 *
 * <p>Two more cases repeat the geometry under other conditions: 200% text at 320/390/1440 (h) and a
 * 390×844 ↔ 844×390 rotation (i).
 *
 * <p>Every assertion reads real DOM geometry from the page (`getBoundingClientRect`, `scrollWidth` vs
 * `clientWidth`, `visualViewport`), never stylesheet text, and every one carries its measured values in
 * the failure message and in the run's JSON report (`test-results/e2e-results.json`).
 *
 * <p>The API is answered by `installApiStub` before the app loads; a request the fixture does not know
 * fails the run instead of reaching a network.
 */

const EXPECTED = {conversations: FIRST_PROJECT_CONVERSATION_COUNT, messages: 2};
const APPROVAL_TRIGGER = '.composer .menu-trigger';
const CHIP_TRIGGERS = '.conversation-header .menu-chip .menu-trigger';
/** The design's parameters (§5.1), restated here so the assertion names the number it checks. */
const MENU_GAP = 6;
const MENU_MARGIN = 8;

interface ViewportCase {
    name: string;
    width: number;
    height: number;
    deviceScaleFactor: number;
    mobile: boolean;
    /** ≤1080: the rail and the conversation list live in one drawer. */
    drawer: boolean;
    /** ≤640: the header stacks and the conversation-list title is clamped to two lines. */
    phone: boolean;
    /** >1080: the rail, the conversation list and the conversation are three columns. */
    columns: boolean;
}

const VIEWPORTS: ViewportCase[] = [
    {name: '320x640', width: 320, height: 640, deviceScaleFactor: 2, mobile: true, drawer: true, phone: true, columns: false},
    {name: '360x780', width: 360, height: 780, deviceScaleFactor: 2, mobile: true, drawer: true, phone: true, columns: false},
    {name: '375x667', width: 375, height: 667, deviceScaleFactor: 2, mobile: true, drawer: true, phone: true, columns: false},
    {name: '390x844', width: 390, height: 844, deviceScaleFactor: 2, mobile: true, drawer: true, phone: true, columns: false},
    {name: '430x932', width: 430, height: 932, deviceScaleFactor: 2, mobile: true, drawer: true, phone: true, columns: false},
    {name: '768x1024', width: 768, height: 1024, deviceScaleFactor: 1, mobile: false, drawer: true, phone: false, columns: false},
    {name: '1080x800', width: 1080, height: 800, deviceScaleFactor: 1, mobile: false, drawer: true, phone: false, columns: false},
    {name: '1081x800', width: 1081, height: 800, deviceScaleFactor: 1, mobile: false, drawer: false, phone: false, columns: true},
    {name: '1440x900', width: 1440, height: 900, deviceScaleFactor: 1, mobile: false, drawer: false, phone: false, columns: true},
];

/** Records one measurement in the JSON report and asserts it, with the measured values in the message. */
function check(info: TestInfo, label: string, ok: boolean, measured: unknown): void {
    const detail = JSON.stringify(measured);
    info.annotations.push({type: `${ok ? 'PASS' : 'FAIL'} ${label}`, description: detail});
    expect.soft(ok, `${label} — 实测 ${detail}`).toBe(true);
}

async function settle(page: Page, frames = 3): Promise<void> {
    await page.evaluate((count) => new Promise<void>((resolve) => {
        let left = count;
        const step = () => {
            left -= 1;
            if (left <= 0) resolve();
            else requestAnimationFrame(step);
        };
        requestAnimationFrame(step);
    }), frames);
}

/** Navigates, installs the REST stub first, and waits until the console has fully rendered. */
async function openApp(page: Page): Promise<string[]> {
    const errors: string[] = [];
    page.on('pageerror', error => errors.push(`pageerror: ${error.message}`));
    page.on('console', message => {
        if (message.type() === 'error') errors.push(`console.error: ${message.text()}`);
    });
    await page.addInitScript(installApiStub, API_FIXTURES);
    await page.goto('/');
    await page.waitForFunction(probes.appReady, EXPECTED, {timeout: 30_000});
    await settle(page);
    return errors;
}

/** The browser and viewport the numbers below were measured in: evidence for the report. */
async function recordEnvironment(info: TestInfo, page: Page, where: string): Promise<void> {
    const environment = await page.evaluate(() => ({
        userAgent: navigator.userAgent,
        devicePixelRatio: window.devicePixelRatio,
        innerWidth: window.innerWidth,
        innerHeight: window.innerHeight,
        visualViewport: window.visualViewport
            ? {width: window.visualViewport.width, height: window.visualViewport.height,
                scale: window.visualViewport.scale}
            : null,
        coarsePointer: window.matchMedia('(pointer: coarse)').matches,
    }));
    info.annotations.push({type: 'OBSERVE 运行环境', description: JSON.stringify({where, ...environment})});
}

async function waitForMenu(page: Page, minimumItems: number): Promise<void> {
    await page.waitForFunction((minimum) => {
        const popup = document.querySelector('.menu-popup');
        if (!popup) return false;
        // The list is `visibility:hidden` for the frame before `placeMenu` answered, and its own focus
        // (which the keyboard assertions depend on) arrives with that same answer.
        return popup.querySelectorAll('.menu-item').length >= minimum
            && getComputedStyle(popup).visibility !== 'hidden'
            && document.activeElement === popup;
    }, minimumItems, {timeout: 5000});
}

async function openMenu(page: Page, trigger: Locator, minimumItems: number): Promise<void> {
    await trigger.click();
    try {
        await waitForMenu(page, minimumItems);
    } catch {
        // A catalog answer can still be in flight when the page first settles: close and try once more.
        await page.keyboard.press('Escape').catch(() => undefined);
        await trigger.click();
        await waitForMenu(page, minimumItems);
    }
    await settle(page);
}

async function closeMenu(page: Page): Promise<void> {
    await page.keyboard.press('Escape');
    await page.waitForFunction(() => !document.querySelector('.menu-popup'), undefined, {timeout: 5000});
}

async function tabTo(page: Page, selector: string, presses = 8): Promise<boolean> {
    for (let index = 0; index < presses; index += 1) {
        await page.keyboard.press('Tab');
        const reached = await page.evaluate((wanted) => {
            const node = document.querySelector(wanted);
            return Boolean(node && document.activeElement === node);
        }, selector);
        if (reached) return true;
    }
    return false;
}

async function waitDrawerOpen(page: Page): Promise<void> {
    await page.waitForFunction(() => {
        const overlay = document.querySelector('.nav-drawer-overlay');
        return Boolean(overlay && !overlay.classList.contains('is-closed'));
    }, undefined, {timeout: 5000});
    await settle(page);
}

async function waitDrawerClosed(page: Page): Promise<void> {
    await page.waitForFunction(() => {
        const overlay = document.querySelector('.nav-drawer-overlay');
        return Boolean(overlay && overlay.classList.contains('is-closed'));
    }, undefined, {timeout: 5000});
    await settle(page);
}

async function waitLevel(page: Page, level: string): Promise<void> {
    await page.waitForFunction((wanted) => Boolean(
        document.querySelector('.nav-drawer-overlay')?.classList.contains(`level-${wanted}`),
    ), level, {timeout: 5000});
    await settle(page);
}

async function waitPeek(page: Page, present: boolean): Promise<void> {
    await page.waitForFunction((wanted) => Boolean(document.querySelector('[aria-label="完整会话标题"]')) === wanted,
        present, {timeout: 5000});
    await settle(page);
}

async function waitActiveItem(page: Page, index: number): Promise<void> {
    try {
        await page.waitForFunction((wanted) => {
            const items = Array.from(document.querySelectorAll('.menu-popup .menu-item'));
            return items.findIndex(item => item.classList.contains('active')) === wanted;
        }, index, {timeout: 3000});
    } catch {
        const state = await page.evaluate(probes.measureMenuState);
        throw new Error(`活动项没有移到索引 ${index}：${JSON.stringify(state)}`);
    }
}

function insetsOk(insets: {top: number; left: number; right: number; bottom: number} | null): boolean {
    return Boolean(insets && insets.top >= -1 && insets.left >= -1 && insets.right >= -1 && insets.bottom >= -1);
}

/**
 * a — the page has no horizontal overflow.
 *
 * <p>`documentElement.scrollWidth` is the whole document; `body.scrollWidth` catches a shell that is
 * wider than the viewport but clipped by the root element. Both must fit `innerWidth`.
 */
async function assertNoHorizontalOverflow(info: TestInfo, page: Page, where: string): Promise<void> {
    const layout = await page.evaluate(probes.measureLayout);
    check(info, `${where} a 无横向溢出`, layout.docScrollWidth <= layout.innerWidth
        && layout.bodyScrollWidth <= layout.innerWidth, layout);
}

/** b — the approval menu opens upward, inside the visual viewport, with the design's gap and margin. */
async function assertApprovalMenu(info: TestInfo, page: Page, where: string, allowInternalScroll = false): Promise<void> {
    await openMenu(page, page.locator(APPROVAL_TRIGGER), 4);
    const popup = await page.evaluate(probes.measurePopup, '.menu-popup');
    const trigger = await page.evaluate(probes.measureRect, APPROVAL_TRIGGER);
    const gap = trigger && popup.rect ? trigger.top - popup.rect.bottom : Number.NaN;
    check(info, `${where} b 审批菜单向上展开（间隔 ${MENU_GAP}px±1）`,
        Number.isFinite(gap) && gap >= MENU_GAP - 1 && gap <= MENU_GAP + 1,
        {gap, triggerTop: trigger?.top ?? null, popupBottom: popup.rect?.bottom ?? null});
    check(info, `${where} b 弹层四边在 visualViewport 内且 ≥${MENU_MARGIN}px`, insetsOk(popup.insets), popup.insets);
    check(info, `${where} b position:fixed`, popup.position === 'fixed', popup.position);
    // The approval list has four entries, so it fits without scrolling at 100%; the 200% run accepts an
    // internally scrollable popup because the design allows limiting the height there.
    const fits = popup.scrollHeight <= popup.clientHeight + 1;
    const scrollable = popup.overflowY === 'auto' && !fits;
    check(info, `${where} b 弹层内容不溢出${allowInternalScroll ? '（或内部可滚）' : ''}`,
        fits || (allowInternalScroll && scrollable),
        {scrollHeight: popup.scrollHeight, clientHeight: popup.clientHeight, fits, scrollable,
            overflowY: popup.overflowY, items: popup.itemCount});
    check(info, `${where} b 审批菜单有 4 个选项`, popup.itemCount === 4, popup.itemCount);
    await closeMenu(page);
}

/**
 * c — the model menu stays inside the viewport and the long model name is fully readable.
 *
 * <p>Readability is measured, not assumed: the label's own box must not be wider than its content
 * (`scrollWidth <= clientWidth`), must not ellipsize, must be laid out with `white-space: normal`, and
 * must sit entirely inside the popup's visible rectangle after scrolling the entry into view.
 */
async function assertModelMenu(info: TestInfo, page: Page, where: string): Promise<void> {
    await openMenu(page, page.locator(CHIP_TRIGGERS).first(), 13);
    const popup = await page.evaluate(probes.measurePopup, '.menu-popup');
    check(info, `${where} c 模型弹层四边在 visualViewport 内且 ≥${MENU_MARGIN}px`, insetsOk(popup.insets), popup.insets);
    check(info, `${where} c 模型弹层 position:fixed`, popup.position === 'fixed', popup.position);
    const scrolled = await page.evaluate(probes.scrollMenuLabelIntoView, LONG_MODEL_LABEL);
    await settle(page);
    const label = await page.evaluate(probes.measureMenuLabel, LONG_MODEL_LABEL);
    check(info, `${where} c 长模型名完整可读（无省略号/横向截断）`,
        scrolled && label.found && label.text === LONG_MODEL_LABEL
        && label.scrollWidth <= label.clientWidth + 1
        && label.textOverflow !== 'ellipsis'
        && label.whiteSpace === 'normal',
        {scrolled, label, expected: LONG_MODEL_LABEL});
    check(info, `${where} c 长模型名在弹层可视区内`, label.insidePopup && label.insideViewport,
        {insidePopup: label.insidePopup, insideViewport: label.insideViewport, rect: label.rect, popup: popup.rect});
    // Whether the entry wraps is a function of the font metrics of the machine running the browser, so it
    // is evidence for the report (320px is the width where the brief permits wrapping) rather than a
    // pass/fail rule: "complete and not ellipsized" above is the requirement.
    info.annotations.push({
        type: label.wrapped ? 'OBSERVE 长模型名换行显示' : 'OBSERVE 长模型名单行显示',
        description: JSON.stringify({where, wrapped: label.wrapped, height: label.rect?.height ?? null,
            reference: label.referenceText, referenceHeight: label.referenceHeight,
            popupWidth: popup.rect?.width ?? null, labelWidth: label.rect?.width ?? null}),
    });
    await closeMenu(page);

    // The effort menu shares the same placement code and the same 8px contract.
    await openMenu(page, page.locator(CHIP_TRIGGERS).nth(1), 1);
    const effort = await page.evaluate(probes.measurePopup, '.menu-popup');
    check(info, `${where} c 强度弹层四边在 visualViewport 内且 ≥${MENU_MARGIN}px`, insetsOk(effort.insets), effort.insets);
    await closeMenu(page);
}

/** d — the phone drawer: width, scrim, focus-free geometry and the two levels. */
async function assertDrawer(info: TestInfo, page: Page, where: string): Promise<void> {
    await page.locator('.rail-toggle').click();
    await waitDrawerOpen(page);
    const opened = await page.evaluate(probes.measureDrawer);
    check(info, `${where} d 抽屉宽度不超过视口`, opened.drawerWithinWidth && opened.drawerInsideViewport,
        {width: opened.drawerRect?.width ?? null, viewWidth: opened.view.width, inside: opened.drawerInsideViewport});
    check(info, `${where} d 遮罩覆盖整个视口`, opened.scrimCoversViewport, {scrim: opened.scrimRect, view: opened.view});
    check(info, `${where} d 默认进入会话层（设计 §5.2：已有项目时优先显示会话）`,
        opened.level === 'conversations' && opened.listShown && !opened.railShown,
        {level: opened.level, listShown: opened.listShown, railShown: opened.railShown});
    check(info, `${where} d 抽屉打开时锁住正文滚动`, opened.bodyOverflow === 'hidden', opened.bodyOverflow);

    await page.locator('.nav-drawer-back').click();
    await waitLevel(page, 'projects');
    const projectsLevel = await page.evaluate(probes.measureDrawer);
    check(info, `${where} d 点「项目」返回项目层（项目可见、会话隐藏）`,
        projectsLevel.level === 'projects' && projectsLevel.railShown && !projectsLevel.listShown,
        {level: projectsLevel.level, railShown: projectsLevel.railShown, listShown: projectsLevel.listShown});
    check(info, `${where} d 项目层抽屉与遮罩仍在视口内`,
        projectsLevel.drawerWithinWidth && projectsLevel.drawerInsideViewport && projectsLevel.scrimCoversViewport,
        {drawer: projectsLevel.drawerRect, scrim: projectsLevel.scrimRect});

    await page.locator('.rail-project').first().click();
    await waitLevel(page, 'conversations');
    const conversationsLevel = await page.evaluate(probes.measureDrawer);
    check(info, `${where} d 点项目进入该项目会话层`,
        conversationsLevel.level === 'conversations' && conversationsLevel.listShown
        && !conversationsLevel.railShown && conversationsLevel.drawerWithinWidth,
        {level: conversationsLevel.level, listShown: conversationsLevel.listShown,
            railShown: conversationsLevel.railShown, width: conversationsLevel.drawerRect?.width ?? null});
}

/** d′ — above the breakpoint the same tree is transparent: no scrim, no drawer, three columns. */
async function assertNoDrawerAboveBreakpoint(info: TestInfo, page: Page, where: string): Promise<void> {
    const state = await page.evaluate(probes.measureDrawer);
    check(info, `${where} d 桌面断点没有抽屉/遮罩（同一棵 DOM 是 display:contents）`,
        state.overlayDisplay === 'contents' && state.railShown && state.listShown && !state.scrimCoversViewport,
        {overlayDisplay: state.overlayDisplay, railShown: state.railShown, listShown: state.listShown,
            scrimCovers: state.scrimCoversViewport, scrimRect: state.scrimRect});
}

/** e — the list title is complete; the full-title dialog exists and really scrolls. */
async function assertTitles(info: TestInfo, page: Page, where: string, viewport: ViewportCase): Promise<void> {
    const title = await page.evaluate(probes.measureConversationTitle);
    check(info, `${where} e 列表标题文本完整（61 字）`,
        title.found && title.text === LONG_TITLE && title.textLength === 61,
        {textLength: title.textLength, text: title.text});
    if (viewport.phone) {
        check(info, `${where} e 手机列表标题两行换行且无横向裁切`,
            title.lines !== null && title.lines >= 2 && title.whiteSpace === 'normal'
            && title.lineClamp === '2' && title.scrollWidth <= title.clientWidth + 1,
            title);
    } else {
        // 641–1080 and >1080 keep the single-line ellipsis (desktop baseline), so the ellipsis is recorded
        // rather than asserted away; what must work there is the complete-title entry (the list's "完整
        // 标题" button in the drawer, the conversation header's title button above the breakpoint).
        info.annotations.push({
            type: title.ellipsized ? 'OBSERVE 列表标题单行省略' : 'OBSERVE 列表标题单行完整',
            description: JSON.stringify({where, scrollWidth: title.scrollWidth, clientWidth: title.clientWidth,
                textOverflow: title.textOverflow, peekShown: title.peekShown}),
        });
    }
    if (viewport.drawer) {
        check(info, `${where} e 抽屉列表提供「完整标题」入口`, title.peekShown, {peekShown: title.peekShown});
        await page.locator('.conversation-list .conversation-peek').first().click();
    } else {
        await page.locator('.conversation-header .conversation-title-button').first().click();
    }
    await waitPeek(page, true);
    const peek = await page.evaluate(probes.measurePeek);
    check(info, `${where} e 完整标题弹层四边在视口内、显示全文且可滚动`,
        peek.found && peek.insideViewport && peek.closeButton
        && peek.overflowY === 'auto' && peek.scrollable && peek.bodyText === LONG_TITLE,
        {found: peek.found, insideViewport: peek.insideViewport, closeButton: peek.closeButton,
            overflowY: peek.overflowY, scrollable: peek.scrollable, scrollTopAfterProbe: peek.scrollTopAfterProbe,
            bodyTextLength: peek.bodyTextLength, dialog: peek.dialogRect});
    await page.locator('[aria-label="完整会话标题"] .dialog-actions .secondary-button').click();
    await waitPeek(page, false);
}

/** f — fifty conversations: the list scrolls, selection leaves no overflow and closes the drawer. */
async function assertLongList(info: TestInfo, page: Page, where: string, viewport: ViewportCase): Promise<void> {
    const list = await page.evaluate(probes.measureConversationList);
    check(info, `${where} f 会话清单为 ${FIRST_PROJECT_CONVERSATION_COUNT} 项`,
        list.count === FIRST_PROJECT_CONVERSATION_COUNT, list);
    check(info, `${where} f 清单可滚动（scrollHeight > clientHeight，overflow:auto，scrollTop 可写）`,
        list.canScroll && list.overflowY === 'auto' && list.scrollProbe.ok, list);
    const row = await page.evaluate(probes.measureConversationRow, SELECTED_CONVERSATION_INDEX);
    check(info, `${where} f 要打开的会话在首屏之外，需要滚动才能点到`, row.found && row.belowFold, row);

    // Playwright scrolls the row into view inside the list before clicking it, which is the user's own
    // gesture on a phone; the drawer then closes and the console shows that conversation.
    await page.locator('.conversation-list .conversation-item').nth(SELECTED_CONVERSATION_INDEX).click();
    await settle(page);
    const after = await page.evaluate(probes.measureConversationList);
    check(info, `${where} f 选中后清单仍为 ${FIRST_PROJECT_CONVERSATION_COUNT} 项`, after.count === FIRST_PROJECT_CONVERSATION_COUNT,
        {count: after.count});
    const drawer = await page.evaluate(probes.measureDrawer);
    if (viewport.drawer) {
        check(info, `${where} f 选中会话后抽屉关闭`, !drawer.open, {level: drawer.level, open: drawer.open,
            overlayDisplay: drawer.overlayDisplay});
    }
    const conversationVisible = await page.evaluate(probes.isFocused, '.conversation textarea');
    const headerTitle = await page.evaluate(probes.measureText, '.conversation-header .conversation-title-button');
    const columns = await page.evaluate(probes.measureColumns);
    check(info, `${where} f 选中会话后正文与输入框可见`, columns.conversationVisible || conversationVisible,
        {conversationVisible: columns.conversationVisible});
    check(info, `${where} f 会话标题跟随选择`, headerTitle === SELECTED_CONVERSATION.title,
        {headerTitle, expected: SELECTED_CONVERSATION.title});
    await assertNoHorizontalOverflow(info, page, `${where} 选择后`);
}

/** g — the desktop keeps its three columns at their design widths. */
async function assertColumns(info: TestInfo, page: Page, where: string): Promise<void> {
    const columns = await page.evaluate(probes.measureColumns);
    check(info, `${where} g 三栏 232 / 264 / 正文起点 496（±8px）且相邻`,
        columns.railVisible && columns.listVisible && columns.conversationVisible
        && Boolean(columns.rail && columns.list && columns.conversation)
        && Math.abs((columns.rail?.width ?? 0) - 232) <= 8
        && Math.abs((columns.list?.width ?? 0) - 264) <= 8
        && Math.abs((columns.conversation?.left ?? 0) - 496) <= 8
        && columns.sideBySide,
        columns);
}

/** j + k — focus returns where it came from, the ring is visible and the listbox owns the keyboard. */
async function assertFocusAndKeyboard(info: TestInfo, page: Page, where: string, viewport: ViewportCase): Promise<void> {
    // A pointer parked over the popup highlights the entry under it (normal hover behaviour), which would
    // make "the cursor starts on the selected entry" unpredictable. Move it away before the keyboard run.
    await page.mouse.move(2, 2);

    // Tab reaches the approval trigger from the composer, so the ring is the keyboard one (:focus-visible).
    const focusedTextarea = await page.evaluate(probes.focusSelector, '.composer textarea');
    const reached = focusedTextarea && await tabTo(page, APPROVAL_TRIGGER, 4);
    check(info, `${where} j Tab 到达审批菜单触发器`, reached, await page.evaluate(probes.measureFocus));
    const ring = await page.evaluate(probes.measureFocus);
    check(info, `${where} j Tab 焦点环可见（outline 非 none）`,
        ring.matchesFocusVisible && ring.outlineStyle !== 'none' && ring.outlineWidth !== '0px', ring);

    await page.keyboard.press('Enter');
    await waitForMenu(page, 4);
    const opened = await page.evaluate(probes.measureMenuState);
    check(info, `${where} k 弹层自身获得焦点（tabindex=-1）`, opened.focusedIsPopup && opened.popupTabIndex === -1, opened);
    check(info, `${where} k 选项不进入独立 Tab 序列（tabindex=-1）`,
        opened.itemTabIndexes.length === 4 && opened.itemTabIndexes.every(value => value === -1), opened.itemTabIndexes);
    check(info, `${where} k 打开时活动项为当前选中项（CLI 默认）`, opened.activeIndex === 0,
        {activeIndex: opened.activeIndex, label: opened.activeLabel});

    await page.keyboard.press('ArrowDown');
    await waitActiveItem(page, 1);
    const afterDown = await page.evaluate(probes.measureMenuState);
    check(info, `${where} k ArrowDown 移到下一项`, afterDown.activeIndex === 1,
        {activeIndex: afterDown.activeIndex, label: afterDown.activeLabel});

    await page.keyboard.press('ArrowUp');
    await waitActiveItem(page, 0);
    check(info, `${where} k ArrowUp 回到上一项`, (await page.evaluate(probes.measureMenuState)).activeIndex === 0, null);

    await page.keyboard.press('ArrowUp');
    await waitActiveItem(page, 3);
    const wrapped = await page.evaluate(probes.measureMenuState);
    check(info, `${where} k ArrowUp 在首项回绕到末项`, wrapped.activeIndex === 3,
        {activeIndex: wrapped.activeIndex, label: wrapped.activeLabel});

    await page.keyboard.press('Home');
    await waitActiveItem(page, 0);
    check(info, `${where} k Home 回到第一项`, (await page.evaluate(probes.measureMenuState)).activeIndex === 0, null);

    await page.keyboard.press('End');
    await waitActiveItem(page, 3);
    check(info, `${where} k End 跳到末项`, (await page.evaluate(probes.measureMenuState)).activeIndex === 3, null);

    await closeMenu(page);
    const afterEscape = await page.evaluate(probes.measureFocus);
    const backOnTrigger = await page.evaluate(probes.isFocused, APPROVAL_TRIGGER);
    check(info, `${where} j Escape 关闭菜单后焦点回到触发器`, backOnTrigger, afterEscape);

    // Tab inside the open listbox closes it instead of leaving the keyboard user on a detached node.
    await page.keyboard.press('Enter');
    await waitForMenu(page, 4);
    await page.keyboard.press('Tab');
    await page.waitForFunction(() => !document.querySelector('.menu-popup'), undefined, {timeout: 5000});
    const afterTab = await page.evaluate(probes.isFocused, APPROVAL_TRIGGER);
    check(info, `${where} k 打开状态按 Tab 关闭菜单并留在触发器`, afterTab, afterTab);

    // Enter commits the active entry; the approval mode is local state, so no request is involved.
    await page.keyboard.press('Enter');
    await waitForMenu(page, 4);
    await page.keyboard.press('ArrowDown');
    await waitActiveItem(page, 1);
    await page.keyboard.press('Enter');
    await page.waitForFunction(() => !document.querySelector('.menu-popup'), undefined, {timeout: 5000});
    const chosen = await page.evaluate(probes.measureText, `${APPROVAL_TRIGGER} .menu-value`);
    check(info, `${where} k Enter 选中当前项并写回触发器`, chosen === '需要时询问', {chosen});

    if (!viewport.drawer) return;

    // Drawer focus: open from the keyboard, Escape and the scrim both return focus to the toggle.
    await page.evaluate(probes.blurActive);
    const toggleReached = await tabTo(page, '.rail-toggle', 6);
    const toggleRing = await page.evaluate(probes.measureFocus);
    check(info, `${where} j Tab 到达抽屉开关且焦点环可见`,
        toggleReached && toggleRing.matchesFocusVisible && toggleRing.outlineStyle !== 'none', toggleRing);

    await page.keyboard.press('Enter');
    await waitDrawerOpen(page);
    const closeButton = await page.evaluate(probes.isFocused, '.nav-drawer-header [aria-label="关闭导航"]');
    check(info, `${where} j 抽屉打开后焦点进入关闭按钮`, closeButton, await page.evaluate(probes.measureFocus));

    await page.keyboard.press('Escape');
    await waitDrawerClosed(page);
    check(info, `${where} j Escape 关闭抽屉后焦点回到抽屉开关`,
        await page.evaluate(probes.isFocused, '.rail-toggle'), await page.evaluate(probes.measureFocus));

    await page.keyboard.press('Enter');
    await waitDrawerOpen(page);
    await page.mouse.click(viewport.width - 6, Math.round(viewport.height / 2));
    await waitDrawerClosed(page);
    check(info, `${where} j 点遮罩关闭抽屉后焦点回到抽屉开关`,
        await page.evaluate(probes.isFocused, '.rail-toggle'), await page.evaluate(probes.measureFocus));
}

for (const viewport of VIEWPORTS) {
    test.describe(viewport.name, () => {
        test.use({
            viewport: {width: viewport.width, height: viewport.height},
            deviceScaleFactor: viewport.deviceScaleFactor,
            isMobile: viewport.mobile,
            hasTouch: viewport.mobile,
        });

        test(`${viewport.name} 布局、菜单、抽屉、标题、焦点与键盘`, async ({page}) => {
            const info = test.info();
            const errors = await openApp(page);
            const where = viewport.name;
            await recordEnvironment(info, page, where);

            await assertNoHorizontalOverflow(info, page, where);
            await assertApprovalMenu(info, page, where);
            await assertModelMenu(info, page, where);

            if (viewport.drawer) await assertDrawer(info, page, where);
            else await assertNoDrawerAboveBreakpoint(info, page, where);

            await assertTitles(info, page, where, viewport);
            await assertLongList(info, page, where, viewport);
            if (viewport.columns) await assertColumns(info, page, where);
            await assertFocusAndKeyboard(info, page, where, viewport);

            const stub = await page.evaluate(probes.readStubState);
            check(info, `${where} 夹具覆盖全部 API（无未预期请求）`,
                Boolean(stub) && stub !== null && stub.unexpected.length === 0,
                {stubInstalled: Boolean(stub), unexpected: stub?.unexpected ?? null});
            check(info, `${where} 页面无异常与 console.error`, errors.length === 0, errors);
        });
    });
}

/** h — 200% text, at the narrowest phone, a normal phone and the desktop. */
for (const viewport of [VIEWPORTS[0], VIEWPORTS[3], VIEWPORTS[8]]) {
    test.describe(`${viewport.name} 文本 200%`, () => {
        test.use({
            viewport: {width: viewport.width, height: viewport.height},
            deviceScaleFactor: viewport.deviceScaleFactor,
            isMobile: viewport.mobile,
            hasTouch: viewport.mobile,
        });

        test(`${viewport.name} h 200% 文本缩放后仍无横向溢出、弹层四边合法`, async ({page}) => {
            const info = test.info();
            const errors = await openApp(page);
            const where = `${viewport.name} 200%`;
            await recordEnvironment(info, page, where);
            const sample = ['.conversation-title', '.conversation-header .menu-value', '.composer textarea'];

            // The brief's literal method is measured first, so the report can state what it did here.
            const before = await page.evaluate(probes.measureFontSizes, sample);
            await page.evaluate(probes.setRootFontSize, 32);
            await settle(page, 1);
            const afterRootOnly = await page.evaluate(probes.measureFontSizes, sample);
            const changedByRootOnly = sample.filter(selector => before[selector] !== afterRootOnly[selector]);
            info.annotations.push({
                type: 'OBSERVE 200% 模拟方式',
                description: JSON.stringify({
                    method: '把产品样式表里每个 px 字号声明 ×2（保留 @media 上下文，追加为 !important 覆盖）',
                    literalRootOnlyChangedElements: changedByRootOnly,
                    rootFontSizeAfterLiteral: afterRootOnly[':root'],
                    before,
                }),
            });

            // One open at 100% gives the popup's own 100% font size to compare against after the zoom.
            await openMenu(page, page.locator(APPROVAL_TRIGGER), 4);
            const labelAt100 = await page.evaluate(probes.measureFontSizes, ['.menu-popup .menu-item-label']);
            await closeMenu(page);

            const zoom = await page.evaluate(probes.applyTextZoom);
            await settle(page);
            const after = await page.evaluate(probes.measureFontSizes, sample);
            const beforeTitle = before['.conversation-title'];
            check(info, `${where} h 文本放大生效（字号 ×2）`,
                zoom.rulesApplied > 0 && zoom.error === null
                && beforeTitle !== null && after['.conversation-title'] === beforeTitle * 2,
                {zoom, before, after});

            await assertNoHorizontalOverflow(info, page, where);
            await assertApprovalMenu(info, page, where, true);

            // A menu created after the zoom must be drawn with the zoomed sizes too.
            await openMenu(page, page.locator(APPROVAL_TRIGGER), 4);
            const labelAt200 = await page.evaluate(probes.measureFontSizes, ['.menu-popup .menu-item-label']);
            await closeMenu(page);
            const one = labelAt100['.menu-popup .menu-item-label'];
            check(info, `${where} h 200% 下新开的弹层同样放大`,
                one !== null && labelAt200['.menu-popup .menu-item-label'] === one! * 2,
                {at100: one, at200: labelAt200['.menu-popup .menu-item-label']});

            const stub = await page.evaluate(probes.readStubState);
            check(info, `${where} 夹具覆盖全部 API（无未预期请求）`,
                Boolean(stub) && stub !== null && stub.unexpected.length === 0,
                {unexpected: stub?.unexpected ?? null});
            check(info, `${where} 页面无异常与 console.error`, errors.length === 0, errors);
        });
    });
}

/** i — rotating a phone keeps the geometry and the focus contract. */
test.describe('390x844 旋转', () => {
    test.use({viewport: {width: 390, height: 844}, deviceScaleFactor: 2, isMobile: true, hasTouch: true});

    test('i 390x844 ↔ 844x390 旋转后无溢出、菜单与焦点不崩', async ({page}) => {
        const info = test.info();
        const errors = await openApp(page);
        const where = '390x844↔844x390';
        await recordEnvironment(info, page, `${where} 竖屏`);

        await assertNoHorizontalOverflow(info, page, `${where} 竖屏`);
        await openMenu(page, page.locator(APPROVAL_TRIGGER), 4);
        const portrait = await page.evaluate(probes.measurePopup, '.menu-popup');

        await page.setViewportSize({width: 844, height: 390});
        await settle(page, 4);
        await page.waitForTimeout(120);
        await assertNoHorizontalOverflow(info, page, `${where} 横屏`);
        const landscape = await page.evaluate(probes.measurePopup, '.menu-popup');
        const trigger = await page.evaluate(probes.measureRect, APPROVAL_TRIGGER);
        const gap = trigger && landscape.rect ? trigger.top - landscape.rect.bottom : Number.NaN;
        check(info, `${where} i 旋转后审批菜单仍然打开、仍在视口内且保持间隔`,
            landscape.found && insetsOk(landscape.insets) && landscape.position === 'fixed'
            && Number.isFinite(gap) && gap >= MENU_GAP - 1 && gap <= MENU_GAP + 1,
            {portrait: portrait.rect, landscape: landscape.rect, gap, insets: landscape.insets,
                view: landscape.view, triggerTop: trigger?.top ?? null});

        await page.keyboard.press('Escape');
        await page.waitForFunction(() => !document.querySelector('.menu-popup'), undefined, {timeout: 5000});
        check(info, `${where} i 旋转后 Escape 仍把焦点还给触发器`,
            await page.evaluate(probes.isFocused, APPROVAL_TRIGGER), await page.evaluate(probes.measureFocus));

        // The drawer survives the rotation in the open state (design §5.2: port → still the same level).
        await page.locator('.rail-toggle').click();
        await waitDrawerOpen(page);
        const landscapeDrawer = await page.evaluate(probes.measureDrawer);
        check(info, `${where} i 横屏抽屉宽度与遮罩仍合法`,
            landscapeDrawer.drawerWithinWidth && landscapeDrawer.scrimCoversViewport
            && landscapeDrawer.level === 'conversations',
            {width: landscapeDrawer.drawerRect?.width ?? null, view: landscapeDrawer.view,
                level: landscapeDrawer.level, scrimCovers: landscapeDrawer.scrimCoversViewport});

        await page.setViewportSize({width: 390, height: 844});
        await settle(page, 4);
        await page.waitForTimeout(120);
        const backToPortrait = await page.evaluate(probes.measureDrawer);
        check(info, `${where} i 转回竖屏后抽屉仍在同一层且未残影`,
            backToPortrait.open && backToPortrait.level === 'conversations'
            && backToPortrait.drawerWithinWidth && backToPortrait.scrimCoversViewport,
            {open: backToPortrait.open, level: backToPortrait.level, width: backToPortrait.drawerRect?.width ?? null});
        await assertNoHorizontalOverflow(info, page, `${where} 转回竖屏`);

        await page.keyboard.press('Escape');
        await waitDrawerClosed(page);
        check(info, `${where} i 转回竖屏后 Escape 关闭抽屉并把焦点还给开关`,
            await page.evaluate(probes.isFocused, '.rail-toggle'), await page.evaluate(probes.measureFocus));

        const stub = await page.evaluate(probes.readStubState);
        check(info, `${where} 夹具覆盖全部 API（无未预期请求）`,
            Boolean(stub) && stub !== null && stub.unexpected.length === 0,
            {unexpected: stub?.unexpected ?? null});
        check(info, `${where} 页面无异常与 console.error`, errors.length === 0, errors);
    });
});
