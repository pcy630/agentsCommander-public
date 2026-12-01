import test from 'node:test';
import assert from 'node:assert/strict';
import {focusableIn, handleModalKey, modalKeyAction} from '../src/app/modal-focus.mjs';

/**
 * 模态弹层的键盘约定（交互设计 §1–§3）。
 *
 * <p>规则是：Escape 只关最上层，Tab/Shift+Tab 在层内环绕，禁用和不可见的元素不参与。
 * 这里只验证规则本身；真实按键由 tester 在浏览器里复核。
 */

const element = (options = {}) => ({
    tabIndex: 0,
    disabled: false,
    getClientRects: () => ({length: 1}),
    focus() {
        this.focused = true;
    },
    ...options,
});

test('escapeAsksTheTopLayerToClose', () => {
    assert.equal(modalKeyAction({key: 'Escape'}), 'close');
    assert.equal(modalKeyAction({key: 'Escape', activeIndex: 3, count: 5}), 'close');
    assert.equal(modalKeyAction({key: 'Enter'}), 'none', '其它键不归弹层处理');
});

test('tabWrapsAtBothEndsAndEntersFromOutside', () => {
    assert.equal(modalKeyAction({key: 'Tab', activeIndex: 2, count: 3}), 'focus-first', '最后一项 Tab 回到第一项');
    assert.equal(modalKeyAction({key: 'Tab', activeIndex: 0, count: 3}), 'none', '中间移动交给浏览器');
    assert.equal(modalKeyAction({key: 'Tab', activeIndex: -1, count: 3}), 'focus-first', '焦点不在层内时进入第一项');
    assert.equal(modalKeyAction({key: 'Tab', shiftKey: true, activeIndex: 0, count: 3}), 'focus-last',
        '第一项 Shift+Tab 回到最后一项');
    assert.equal(modalKeyAction({key: 'Tab', shiftKey: true, activeIndex: 2, count: 3}), 'none');
    assert.equal(modalKeyAction({key: 'Tab', shiftKey: true, activeIndex: -1, count: 3}), 'focus-last');
});

test('aModalWithoutFocusableContentSwallowsTab', () => {
    assert.equal(modalKeyAction({key: 'Tab', count: 0}), 'focus-none', '不能把 Tab 漏到背景里');
});

test('focusablesSkipDisabledHiddenAndNegativeTabIndex', () => {
    const visible = element();
    const disabled = element({disabled: true, tabIndex: -1});
    const hidden = element({getClientRects: () => ({length: 0})});
    const negative = element({tabIndex: -1});
    const root = {
        querySelectorAll: () => [visible, disabled, hidden, negative],
    };
    assert.deepEqual(focusableIn(root), [visible]);
    assert.deepEqual(focusableIn(null), []);
    assert.deepEqual(focusableIn({}), [], '没有 querySelectorAll 的根不是弹层');
});

/** 一个 `<details>` 的假节点：它只回答“我的第一个 summary 子节点是谁”。 */
const details = first => ({
    tagName: 'DETAILS',
    querySelector: selector => selector === ':scope > summary' ? first : null,
});

test('nativeDisclosureSummariesAreTabStops', () => {
    // 浏览器给原生 summary 一个 Tab 位（即使没有 tabindex 属性）；漏掉它，Tab 离开时就会绕回第一项。
    const summary = {tagName: 'SUMMARY', tabIndex: 0, disabled: false,
        getClientRects: () => ({length: 1}), focus() {}};
    summary.parentElement = details(summary);
    const close = element();
    const root = {querySelectorAll: () => [close, summary]};
    assert.deepEqual(focusableIn(root), [close, summary], 'summary 与按钮同属一个 Tab 环');

    // 不是第一个 summary 子节点的 summary 没有原生开关语义，不能凭空加一个 Tab 站。
    const later = {tagName: 'SUMMARY', tabIndex: 0, disabled: false,
        getClientRects: () => ({length: 1}), focus() {}};
    later.parentElement = details(summary);
    assert.deepEqual(focusableIn({querySelectorAll: () => [close, later]}), [close]);

    // 收起后的 details 内容不占位置：既有的可见性过滤继续有效。
    const folded = {tagName: 'SUMMARY', tabIndex: 0, disabled: false,
        getClientRects: () => ({length: 0}), focus() {}};
    folded.parentElement = details(folded);
    assert.deepEqual(focusableIn({querySelectorAll: () => [folded]}), []);
});

test('handleModalKeyMovesFocusAndReportsHandledKeys', () => {
    const first = element();
    const last = element();
    const root = {querySelectorAll: () => [first, last]};
    const closed = [];
    const previousDocument = globalThis.document;
    globalThis.document = {activeElement: last};
    try {
        const handled = handleModalKey({key: 'Tab', preventDefault() { this.prevented = true; }},
            {root, onClose: () => closed.push('close')});
        assert.equal(handled, true);
        assert.equal(first.focused, true, 'Tab 从最后一项回到第一项');
        assert.equal(closed.length, 0);

        let prevented = false;
        assert.equal(handleModalKey({key: 'Escape', preventDefault: () => { prevented = true; }},
            {root, onClose: () => closed.push('close')}), true);
        assert.equal(prevented, true, 'Escape 必须 preventDefault，否则下一层也会关');
        assert.deepEqual(closed, ['close']);

        globalThis.document = {activeElement: first};
        assert.equal(handleModalKey({key: 'Tab', preventDefault() {}}, {root, onClose() {}}), false,
            '中间位置交给浏览器，弹层不抢');
    } finally {
        globalThis.document = previousDocument;
    }
});
