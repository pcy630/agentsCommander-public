/**
 * The measurements the specs assert on.
 *
 * <p>Each function is evaluated inside the page (`page.evaluate` / `page.waitForFunction`), so they read
 * the real layout: `getBoundingClientRect`, `scrollWidth`/`clientWidth`, `visualViewport`, computed style.
 * Nothing here asserts on CSS text; the specs only compare these numbers with the brief's thresholds.
 *
 * <p><strong>Every function is self-contained.</strong> Playwright serialises the function source into
 * the page, so a call to a module-level helper (or a closure over one) would arrive as an undefined
 * identifier. That is why `viewBox`/`boxOf`/`shown` are repeated inside the probes that need them: the
 * duplication is the price of measuring from inside the page.
 */

export interface Rect {
    top: number;
    left: number;
    right: number;
    bottom: number;
    width: number;
    height: number;
}

export interface ViewBox {
    top: number;
    left: number;
    width: number;
    height: number;
}

export interface LayoutMeasurement {
    innerWidth: number;
    innerHeight: number;
    docScrollWidth: number;
    docClientWidth: number;
    bodyScrollWidth: number;
    bodyClientWidth: number;
    visualViewport: (ViewBox & {scale: number}) | null;
    devicePixelRatio: number;
}

export interface PopupMeasurement {
    found: boolean;
    rect: Rect | null;
    view: ViewBox;
    position: string | null;
    visibility: string | null;
    overflowY: string | null;
    scrollHeight: number;
    clientHeight: number;
    scrollWidth: number;
    clientWidth: number;
    itemCount: number;
    /** Distance from the 8px-margin box of each viewport edge; negative means it crossed the margin. */
    insets: {top: number; left: number; right: number; bottom: number} | null;
    label: string | null;
}

export interface DrawerMeasurement {
    level: string | null;
    open: boolean;
    overlayDisplay: string | null;
    drawerShown: boolean;
    railShown: boolean;
    listShown: boolean;
    drawerRect: Rect | null;
    scrimRect: Rect | null;
    scrimCoversViewport: boolean;
    drawerInsideViewport: boolean;
    drawerWithinWidth: boolean;
    bodyOverflow: string;
    view: ViewBox;
}

export interface TitleMeasurement {
    found: boolean;
    text: string | null;
    textLength: number;
    rect: Rect | null;
    clientWidth: number;
    scrollWidth: number;
    clientHeight: number;
    scrollHeight: number;
    fontSize: number | null;
    lineHeight: number | null;
    lines: number | null;
    whiteSpace: string | null;
    textOverflow: string | null;
    overflowWrap: string | null;
    lineClamp: string | null;
    ellipsized: boolean;
    peekShown: boolean;
}

export interface ListMeasurement {
    count: number;
    visible: boolean;
    rect: Rect | null;
    scrollHeight: number;
    clientHeight: number;
    scrollWidth: number;
    clientWidth: number;
    scrollTop: number;
    overflowY: string | null;
    canScroll: boolean;
    /** Writes `scrollTop` and reads it back, so "scrollable" is proven rather than inferred. */
    scrollProbe: {requested: number; actual: number | null; ok: boolean};
}

export interface RowMeasurement {
    found: boolean;
    index: number;
    rect: Rect | null;
    listRect: Rect | null;
    /** True when the row starts below the scroll viewport: reaching it takes a scroll. */
    belowFold: boolean;
    scrollTop: number;
}

export interface PeekMeasurement {
    found: boolean;
    dialogRect: Rect | null;
    insideViewport: boolean;
    bodyText: string | null;
    bodyTextLength: number;
    clientHeight: number;
    scrollHeight: number;
    overflowY: string | null;
    scrollTopAfterProbe: number | null;
    scrollable: boolean;
    closeButton: boolean;
    view: ViewBox;
}

export interface ColumnsMeasurement {
    rail: Rect | null;
    list: Rect | null;
    conversation: Rect | null;
    railVisible: boolean;
    listVisible: boolean;
    conversationVisible: boolean;
    sideBySide: boolean;
}

export interface FocusMeasurement {
    tag: string | null;
    className: string | null;
    ariaLabel: string | null;
    text: string | null;
    matchesFocusVisible: boolean;
    outlineStyle: string | null;
    outlineWidth: string | null;
    outlineColor: string | null;
}

export interface MenuStateMeasurement {
    open: boolean;
    popupTabIndex: number | null;
    activeIndex: number | null;
    activeLabel: string | null;
    activeDescendant: string | null;
    itemCount: number;
    itemTabIndexes: number[];
    focusedIsPopup: boolean;
    focusedClassName: string | null;
}

export interface LabelMeasurement {
    found: boolean;
    text: string | null;
    textLength: number;
    rect: Rect | null;
    clientWidth: number;
    scrollWidth: number;
    clientHeight: number;
    scrollHeight: number;
    fontSize: number | null;
    lineHeight: number | null;
    whiteSpace: string | null;
    textOverflow: string | null;
    insidePopup: boolean;
    insideViewport: boolean;
    popupScrollTop: number | null;
    /** Height of a known single-line entry in the same popup: the only honest baseline for "wrapped". */
    referenceText: string | null;
    referenceHeight: number | null;
    wrapped: boolean;
    availableLabels: string[];
}

export interface TextZoomMeasurement {
    sourceRules: number;
    rulesApplied: number;
    sheets: number;
    styleBytes: number;
    error: string | null;
}

/** The page is only usable once the first conversation, its timeline, its chips and the composer exist. */
export function appReady(expected: {conversations: number; messages: number}): boolean {
    const count = (selector: string) => document.querySelectorAll(selector).length;
    return count('.conversation-list .conversation-item') === expected.conversations
        && count('.timeline-entry') === expected.messages
        && count('.conversation-header .menu-chip') === 2
        && Boolean(document.querySelector('.conversation-title-button'))
        && Boolean(document.querySelector('.composer textarea:not([disabled])'))
        && Boolean(document.querySelector('.composer-attach:not([disabled])'));
}

/** Comparing nodes beats comparing rendered text. */
export function isFocused(selector: string): boolean {
    const node = document.querySelector(selector);
    return Boolean(node && document.activeElement === node);
}

export function focusSelector(selector: string): boolean {
    const node = document.querySelector(selector);
    if (!(node instanceof HTMLElement)) return false;
    node.focus();
    return document.activeElement === node;
}

export function blurActive(): void {
    if (document.activeElement instanceof HTMLElement) document.activeElement.blur();
}

/** The visible text of one node, trimmed — used to prove a chosen value reached its trigger. */
export function measureText(selector: string): string | null {
    const node = document.querySelector(selector);
    return node ? (node.textContent ?? '').trim() : null;
}

export function measureLayout(): LayoutMeasurement {
    const view = window.visualViewport;
    return {
        innerWidth: window.innerWidth,
        innerHeight: window.innerHeight,
        docScrollWidth: document.documentElement.scrollWidth,
        docClientWidth: document.documentElement.clientWidth,
        bodyScrollWidth: document.body.scrollWidth,
        bodyClientWidth: document.body.clientWidth,
        visualViewport: view
            ? {top: view.offsetTop, left: view.offsetLeft, width: view.width, height: view.height, scale: view.scale}
            : null,
        devicePixelRatio: window.devicePixelRatio,
    };
}

export function measureRect(selector: string): Rect | null {
    const node = document.querySelector(selector);
    if (!node) return null;
    const rect = node.getBoundingClientRect();
    return {
        top: rect.top, left: rect.left, right: rect.right, bottom: rect.bottom,
        width: rect.width, height: rect.height,
    };
}

/** The geometry every menu has to satisfy: fixed, inside the visual viewport, 8px of margin. */
export function measurePopup(selector: string): PopupMeasurement {
    const view = window.visualViewport;
    const box = view
        ? {top: view.offsetTop, left: view.offsetLeft, width: view.width, height: view.height}
        : {top: 0, left: 0, width: window.innerWidth, height: window.innerHeight};
    const popup = document.querySelector(selector);
    if (!popup) {
        return {
            found: false, rect: null, view: box, position: null, visibility: null, overflowY: null,
            scrollHeight: 0, clientHeight: 0, scrollWidth: 0, clientWidth: 0, itemCount: 0, insets: null,
            label: null,
        };
    }
    const raw = popup.getBoundingClientRect();
    const rect = {
        top: raw.top, left: raw.left, right: raw.right, bottom: raw.bottom,
        width: raw.width, height: raw.height,
    };
    const style = getComputedStyle(popup);
    return {
        found: true,
        rect,
        view: box,
        position: style.position,
        visibility: style.visibility,
        overflowY: style.overflowY,
        scrollHeight: popup.scrollHeight,
        clientHeight: popup.clientHeight,
        scrollWidth: popup.scrollWidth,
        clientWidth: popup.clientWidth,
        itemCount: popup.querySelectorAll('.menu-item').length,
        insets: {
            top: rect.top - (box.top + 8),
            left: rect.left - (box.left + 8),
            right: (box.left + box.width - 8) - rect.right,
            bottom: (box.top + box.height - 8) - rect.bottom,
        },
        label: popup.getAttribute('aria-label'),
    };
}

export function measureDrawer(): DrawerMeasurement {
    const view = window.visualViewport;
    const box = view
        ? {top: view.offsetTop, left: view.offsetLeft, width: view.width, height: view.height}
        : {top: 0, left: 0, width: window.innerWidth, height: window.innerHeight};
    const rectOf = (node: Element | null) => {
        if (!node) return null;
        const raw = node.getBoundingClientRect();
        return {
            top: raw.top, left: raw.left, right: raw.right, bottom: raw.bottom,
            width: raw.width, height: raw.height,
        };
    };
    const shown = (node: Element | null) => {
        if (!node) return false;
        const style = getComputedStyle(node);
        if (style.display === 'none' || style.visibility === 'hidden') return false;
        return node.getClientRects().length > 0 && (node as HTMLElement).offsetWidth > 0
            && (node as HTMLElement).offsetHeight > 0;
    };
    const overlay = document.querySelector('.nav-drawer-overlay');
    const drawerRect = rectOf(document.querySelector('.nav-drawer'));
    const scrimRect = rectOf(document.querySelector('.nav-drawer-scrim'));
    const className = overlay?.className ?? '';
    return {
        level: (className.match(/level-(closed|projects|conversations)/) ?? [])[1] ?? null,
        open: Boolean(overlay) && !className.includes('is-closed'),
        overlayDisplay: overlay ? getComputedStyle(overlay).display : null,
        drawerShown: shown(document.querySelector('.nav-drawer')),
        railShown: shown(document.querySelector('.rail')),
        listShown: shown(document.querySelector('.conversation-list')),
        drawerRect,
        scrimRect,
        scrimCoversViewport: Boolean(scrimRect
            && scrimRect.top <= box.top + 1 && scrimRect.left <= box.left + 1
            && scrimRect.right >= box.left + box.width - 1
            && scrimRect.bottom >= box.top + box.height - 1),
        drawerInsideViewport: Boolean(drawerRect
            && drawerRect.top >= box.top - 1 && drawerRect.left >= box.left - 1
            && drawerRect.right <= box.left + box.width + 1
            && drawerRect.bottom <= box.top + box.height + 1),
        drawerWithinWidth: Boolean(drawerRect && drawerRect.width <= box.width + 1),
        bodyOverflow: document.body.style.overflow,
        view: box,
    };
}

export function measureConversationList(): ListMeasurement {
    const rectOf = (node: Element | null) => {
        if (!node) return null;
        const raw = node.getBoundingClientRect();
        return {
            top: raw.top, left: raw.left, right: raw.right, bottom: raw.bottom,
            width: raw.width, height: raw.height,
        };
    };
    const shown = (node: Element | null) => {
        if (!node) return false;
        const style = getComputedStyle(node);
        if (style.display === 'none' || style.visibility === 'hidden') return false;
        return node.getClientRects().length > 0 && (node as HTMLElement).offsetWidth > 0;
    };
    const ul = document.querySelector('.conversation-list ul') as HTMLElement | null;
    const probe = {requested: 40, actual: null as number | null, ok: false};
    if (ul) {
        const before = ul.scrollTop;
        ul.scrollTop = probe.requested;
        probe.actual = ul.scrollTop;
        probe.ok = ul.scrollTop > 0;
        ul.scrollTop = before;
    }
    return {
        count: document.querySelectorAll('.conversation-list .conversation-item').length,
        visible: shown(document.querySelector('.conversation-list')),
        rect: rectOf(ul),
        scrollHeight: ul ? ul.scrollHeight : 0,
        clientHeight: ul ? ul.clientHeight : 0,
        scrollWidth: ul ? ul.scrollWidth : 0,
        clientWidth: ul ? ul.clientWidth : 0,
        scrollTop: ul ? ul.scrollTop : 0,
        overflowY: ul ? getComputedStyle(ul).overflowY : null,
        canScroll: Boolean(ul && ul.scrollHeight > ul.clientHeight + 1),
        scrollProbe: probe,
    };
}

/** One conversation row's position relative to the scrolling list, to prove it starts out of view. */
export function measureConversationRow(index: number): RowMeasurement {
    const rectOf = (node: Element | null) => {
        if (!node) return null;
        const raw = node.getBoundingClientRect();
        return {
            top: raw.top, left: raw.left, right: raw.right, bottom: raw.bottom,
            width: raw.width, height: raw.height,
        };
    };
    const ul = document.querySelector('.conversation-list ul') as HTMLElement | null;
    const row = document.querySelectorAll('.conversation-list .conversation-item')[index] ?? null;
    const rect = rectOf(row);
    const listRect = rectOf(ul);
    return {
        found: Boolean(row),
        index,
        rect,
        listRect,
        belowFold: Boolean(rect && listRect && rect.top >= listRect.bottom - 1),
        scrollTop: ul ? ul.scrollTop : 0,
    };
}

export function measureConversationTitle(): TitleMeasurement {
    const rectOf = (node: Element | null) => {
        if (!node) return null;
        const raw = node.getBoundingClientRect();
        return {
            top: raw.top, left: raw.left, right: raw.right, bottom: raw.bottom,
            width: raw.width, height: raw.height,
        };
    };
    const shown = (node: Element | null) => {
        if (!node) return false;
        const style = getComputedStyle(node);
        if (style.display === 'none' || style.visibility === 'hidden') return false;
        return node.getClientRects().length > 0 && (node as HTMLElement).offsetWidth > 0;
    };
    const node = document.querySelector('.conversation-list .conversation-title');
    const peek = document.querySelector('.conversation-list .conversation-peek');
    if (!node) {
        return {
            found: false, text: null, textLength: 0, rect: null, clientWidth: 0, scrollWidth: 0,
            clientHeight: 0, scrollHeight: 0, fontSize: null, lineHeight: null, lines: null,
            whiteSpace: null, textOverflow: null, overflowWrap: null, lineClamp: null, ellipsized: false,
            peekShown: shown(peek),
        };
    }
    const style = getComputedStyle(node);
    const rect = rectOf(node);
    const fontSize = parseFloat(style.fontSize);
    const declared = parseFloat(style.lineHeight);
    const lineHeight = Number.isFinite(declared) ? declared : fontSize * 1.2;
    return {
        found: true,
        text: node.textContent,
        textLength: (node.textContent ?? '').length,
        rect,
        clientWidth: node.clientWidth,
        scrollWidth: node.scrollWidth,
        clientHeight: node.clientHeight,
        scrollHeight: node.scrollHeight,
        fontSize: Number.isFinite(fontSize) ? fontSize : null,
        lineHeight: Number.isFinite(lineHeight) ? lineHeight : null,
        lines: rect && lineHeight > 0 ? Math.max(1, Math.round(rect.height / lineHeight)) : null,
        whiteSpace: style.whiteSpace,
        textOverflow: style.textOverflow,
        overflowWrap: style.overflowWrap,
        lineClamp: style.getPropertyValue('-webkit-line-clamp') || style.getPropertyValue('line-clamp') || null,
        ellipsized: node.scrollWidth > node.clientWidth + 1,
        peekShown: shown(peek),
    };
}

/**
 * The full-title dialog. The scroll probe temporarily replaces the body text with something longer than
 * 40vh, writes `scrollTop` and restores the original: that proves the container really scrolls without
 * shipping a forty-line title.
 */
export function measurePeek(): PeekMeasurement {
    const view = window.visualViewport;
    const box = view
        ? {top: view.offsetTop, left: view.offsetLeft, width: view.width, height: view.height}
        : {top: 0, left: 0, width: window.innerWidth, height: window.innerHeight};
    const rectOf = (node: Element | null) => {
        if (!node) return null;
        const raw = node.getBoundingClientRect();
        return {
            top: raw.top, left: raw.left, right: raw.right, bottom: raw.bottom,
            width: raw.width, height: raw.height,
        };
    };
    const overlay = document.querySelector('[aria-label="完整会话标题"]');
    const dialog = overlay?.querySelector('.dialog') ?? null;
    const body = overlay?.querySelector('.title-peek-body') as HTMLElement | null;
    const rect = rectOf(dialog);
    const originalClientHeight = body ? body.clientHeight : 0;
    const originalScrollHeight = body ? body.scrollHeight : 0;
    let scrolledTo: number | null = null;
    let longScrollHeight = 0;
    let longClientHeight = 0;
    if (body) {
        const original = body.textContent;
        body.textContent = '这是一段用于证明弹层可以滚动的临时长标题。'.repeat(40);
        longScrollHeight = body.scrollHeight;
        longClientHeight = body.clientHeight;
        body.scrollTop = 40;
        scrolledTo = body.scrollTop;
        body.textContent = original;
        body.scrollTop = 0;
    }
    return {
        found: Boolean(overlay && dialog && body),
        dialogRect: rect,
        insideViewport: Boolean(rect
            && rect.top >= box.top - 1 && rect.left >= box.left - 1
            && rect.right <= box.left + box.width + 1 && rect.bottom <= box.top + box.height + 1),
        bodyText: body ? body.textContent : null,
        bodyTextLength: body ? (body.textContent ?? '').length : 0,
        clientHeight: originalClientHeight,
        scrollHeight: originalScrollHeight,
        overflowY: body ? getComputedStyle(body).overflowY : null,
        scrollTopAfterProbe: scrolledTo,
        scrollable: longScrollHeight > longClientHeight && (scrolledTo ?? 0) > 0,
        closeButton: Boolean(overlay?.querySelector('.dialog-actions .secondary-button')),
        view: box,
    };
}

export function measureColumns(): ColumnsMeasurement {
    const rectOf = (node: Element | null) => {
        if (!node) return null;
        const raw = node.getBoundingClientRect();
        return {
            top: raw.top, left: raw.left, right: raw.right, bottom: raw.bottom,
            width: raw.width, height: raw.height,
        };
    };
    const shown = (node: Element | null) => {
        if (!node) return false;
        const style = getComputedStyle(node);
        if (style.display === 'none' || style.visibility === 'hidden') return false;
        return node.getClientRects().length > 0 && (node as HTMLElement).offsetWidth > 0;
    };
    const rail = rectOf(document.querySelector('.rail'));
    const list = rectOf(document.querySelector('.conversation-list'));
    const conversation = rectOf(document.querySelector('.conversation'));
    return {
        rail,
        list,
        conversation,
        railVisible: shown(document.querySelector('.rail')),
        listVisible: shown(document.querySelector('.conversation-list')),
        conversationVisible: shown(document.querySelector('.conversation')),
        sideBySide: Boolean(rail && list && conversation
            && Math.abs(rail.right - list.left) <= 1 && Math.abs(list.right - conversation.left) <= 1),
    };
}

export function measureFocus(): FocusMeasurement {
    const active = document.activeElement;
    const style = active ? getComputedStyle(active) : null;
    return {
        tag: active ? active.tagName.toLowerCase() : null,
        className: active ? String(active.className || '') : null,
        ariaLabel: active ? active.getAttribute('aria-label') : null,
        text: active ? (active.textContent ?? '').replace(/\s+/g, ' ').trim().slice(0, 60) : null,
        matchesFocusVisible: Boolean(active && active.matches(':focus-visible')),
        outlineStyle: style ? style.outlineStyle : null,
        outlineWidth: style ? style.outlineWidth : null,
        outlineColor: style ? style.outlineColor : null,
    };
}

export function measureMenuState(): MenuStateMeasurement {
    const popup = document.querySelector('.menu-popup');
    const items = Array.from(document.querySelectorAll<HTMLElement>('.menu-popup .menu-item'));
    const activeIndex = items.findIndex(item => item.classList.contains('active'));
    const active = activeIndex >= 0 ? items[activeIndex] : null;
    return {
        open: Boolean(popup),
        popupTabIndex: popup ? (popup as HTMLElement).tabIndex : null,
        activeIndex: activeIndex >= 0 ? activeIndex : null,
        activeLabel: active ? (active.querySelector('.menu-item-label')?.textContent ?? null) : null,
        activeDescendant: popup ? popup.getAttribute('aria-activedescendant') : null,
        itemCount: items.length,
        itemTabIndexes: items.map(item => item.tabIndex),
        focusedIsPopup: Boolean(popup && document.activeElement === popup),
        focusedClassName: document.activeElement ? String(document.activeElement.className || '') : null,
    };
}

/** One menu entry's text box: is the whole label readable inside the popup, or was it clipped? */
export function measureMenuLabel(needle: string): LabelMeasurement {
    const view = window.visualViewport;
    const box = view
        ? {top: view.offsetTop, left: view.offsetLeft, width: view.width, height: view.height}
        : {top: 0, left: 0, width: window.innerWidth, height: window.innerHeight};
    const rectOf = (node: Element | null) => {
        if (!node) return null;
        const raw = node.getBoundingClientRect();
        return {
            top: raw.top, left: raw.left, right: raw.right, bottom: raw.bottom,
            width: raw.width, height: raw.height,
        };
    };
    const popup = document.querySelector('.menu-popup');
    const labels = Array.from(document.querySelectorAll<HTMLElement>('.menu-popup .menu-item-label'));
    const node = labels.find(candidate => (candidate.textContent ?? '').includes(needle)) ?? null;
    const reference = labels.find(candidate => (candidate.textContent ?? '').trim() === 'CLI 默认')
        ?? labels.find(candidate => candidate !== node) ?? null;
    const popupRect = rectOf(popup);
    if (!node) {
        return {
            found: false, text: null, textLength: 0, rect: null, clientWidth: 0, scrollWidth: 0,
            clientHeight: 0, scrollHeight: 0, fontSize: null, lineHeight: null, whiteSpace: null,
            textOverflow: null, insidePopup: false, insideViewport: false, popupScrollTop: null,
            referenceText: null, referenceHeight: null, wrapped: false,
            availableLabels: labels.map(candidate => candidate.textContent ?? ''),
        };
    }
    const style = getComputedStyle(node);
    const rect = rectOf(node);
    const referenceRect = rectOf(reference);
    const fontSize = parseFloat(style.fontSize);
    const declared = parseFloat(style.lineHeight);
    return {
        found: true,
        text: node.textContent,
        textLength: (node.textContent ?? '').length,
        rect,
        clientWidth: node.clientWidth,
        scrollWidth: node.scrollWidth,
        clientHeight: node.clientHeight,
        scrollHeight: node.scrollHeight,
        fontSize: Number.isFinite(fontSize) ? fontSize : null,
        lineHeight: Number.isFinite(declared) ? declared : (Number.isFinite(fontSize) ? fontSize * 1.2 : null),
        whiteSpace: style.whiteSpace,
        textOverflow: style.textOverflow,
        insidePopup: Boolean(rect && popupRect
            && rect.top >= popupRect.top - 1 && rect.bottom <= popupRect.bottom + 1
            && rect.left >= popupRect.left - 1 && rect.right <= popupRect.right + 1),
        insideViewport: Boolean(rect
            && rect.top >= box.top - 1 && rect.left >= box.left - 1
            && rect.right <= box.left + box.width + 1 && rect.bottom <= box.top + box.height + 1),
        popupScrollTop: popup ? popup.scrollTop : null,
        referenceText: reference ? (reference.textContent ?? '').trim() : null,
        referenceHeight: referenceRect ? referenceRect.height : null,
        wrapped: Boolean(rect && referenceRect && rect.height > referenceRect.height + 1),
        availableLabels: [],
    };
}

/** Scrolls one menu entry into the popup's visible box so its rectangle can be measured. */
export function scrollMenuLabelIntoView(needle: string): boolean {
    const popup = document.querySelector('.menu-popup');
    const labels = Array.from(document.querySelectorAll<HTMLElement>('.menu-popup .menu-item-label'));
    const node = labels.find(candidate => (candidate.textContent ?? '').includes(needle));
    if (!popup || !node) return false;
    const item = node.closest('.menu-item');
    if (!item) return false;
    // Scroll the popup itself instead of calling scrollIntoView: the latter also moves the page.
    const popupBox = popup.getBoundingClientRect();
    const itemBox = item.getBoundingClientRect();
    if (itemBox.top < popupBox.top) popup.scrollTop -= popupBox.top - itemBox.top + 4;
    else if (itemBox.bottom > popupBox.bottom) popup.scrollTop += itemBox.bottom - popupBox.bottom + 4;
    return true;
}

export function measureFontSizes(selectors: string[]): Record<string, number | null> {
    const result: Record<string, number | null> = {};
    for (const selector of selectors) {
        const node = document.querySelector(selector);
        const size = node ? parseFloat(getComputedStyle(node).fontSize) : NaN;
        result[selector] = Number.isFinite(size) ? size : null;
    }
    const root = parseFloat(getComputedStyle(document.documentElement).fontSize);
    result[':root'] = Number.isFinite(root) ? root : null;
    return result;
}

/** The brief's literal method, kept so the report can say what it actually changed. */
export function setRootFontSize(px: number): void {
    document.documentElement.style.fontSize = `${px}px`;
}

/**
 * 200% text-only zoom, emulated the way an accessibility font-size setting behaves: every `font-size`
 * the product's own stylesheet declares in px is doubled, and the doubled rules are re-emitted inside
 * the same `@media` context they came from.
 *
 * <p>Only rewriting `:root`'s font size would change nothing here: `layout.css` states every size in px
 * and the page inherits almost nothing from the root. Re-emitting the rules also means elements created
 * *after* the zoom (an opened menu, a dialog) are scaled too, which an inline-style pass over the current
 * DOM would miss.
 */
export function applyTextZoom(): TextZoomMeasurement {
    const existing = document.getElementById('e2e-text-zoom-200');
    if (existing) existing.remove();
    const overrides: string[] = [];
    let sourceRules = 0;
    let rulesApplied = 0;
    let error: string | null = null;

    const collect = (rules: CSSRuleList, media: string) => {
        for (const rule of Array.from(rules)) {
            if (rule instanceof CSSMediaRule) {
                collect(rule.cssRules, rule.conditionText);
                continue;
            }
            if (!(rule instanceof CSSStyleRule)) continue;
            const declared = rule.style.getPropertyValue('font-size');
            if (!declared) continue;
            sourceRules += 1;
            const match = /^(-?[\d.]+)px$/.exec(declared.trim());
            const value = match ? Number(match[1]) : NaN;
            if (!Number.isFinite(value) || value <= 0) continue;
            rulesApplied += 1;
            const declaration = `${rule.selectorText}{font-size:${value * 2}px !important}`;
            overrides.push(media ? `@media ${media}{${declaration}}` : declaration);
        }
    };

    try {
        for (const sheet of Array.from(document.styleSheets)) {
            let rules: CSSRuleList | null = null;
            try {
                rules = sheet.cssRules;
            } catch {
                error = `stylesheet not readable: ${sheet.href ?? '(inline)'}`;
                continue;
            }
            if (rules) collect(rules, '');
        }
    } catch (cause) {
        error = String(cause);
    }

    const style = document.createElement('style');
    style.id = 'e2e-text-zoom-200';
    style.textContent = overrides.join('\n');
    document.head.appendChild(style);
    return {
        sourceRules,
        rulesApplied,
        sheets: document.styleSheets.length,
        styleBytes: style.textContent.length,
        error,
    };
}

/** Read back the stub's bookkeeping; `null` means the init script never ran. */
export function readStubState(): {calls: string[]; unexpected: string[]} | null {
    const state = (window as unknown as {__e2eApi?: {calls: string[]; unexpected: string[]}}).__e2eApi;
    return state ? {calls: state.calls.slice(), unexpected: state.unexpected.slice()} : null;
}
