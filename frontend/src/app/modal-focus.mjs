/**
 * 模态弹层的键盘约定（交互设计 §1–§3）：Escape 关掉最上层，Tab 只在层内循环。
 *
 * <p>这里只放“按了哪个键该做什么”的判断，DOM 只用来找出可聚焦元素；焦点移动和关闭回调由组件负责。
 * 确认框和回收站共用同一套规则，所以规则本身可以直接被 `node:test` 验证，而不必启动浏览器。
 */

/**
 * 弹层里可以聚焦的元素，按文档顺序；禁用、不可见和负 tabindex 的不算。
 *
 * <p>原生 `<summary>` 是浏览器自己的 Tab 站点：它没有 `tabindex` 属性也会拿到焦点，所以必须和
 * 按钮一起算进来 —— 否则 Tab 从 summary 离开时会被当成“焦点不在层内”，错误地绕回第一项。
 * 只有 `<details>` 的第一个 summary 子节点才是那个原生站点；其余 summary 只是普通块。
 */
export function focusableIn(root) {
    if (!root || typeof root.querySelectorAll !== 'function') return [];
    return Array.from(root.querySelectorAll(
        'a[href], button:not([disabled]), input:not([disabled]), select:not([disabled]), '
        + 'textarea:not([disabled]), summary, [tabindex]:not([tabindex="-1"])'))
        .filter(node => node.tagName !== 'SUMMARY' || disclosureSummary(node))
        .filter(node => node.tabIndex >= 0 && node.getClientRects().length > 0);
}

/** `<summary>` 只有在自己的 `<details>` 里排第一时才是原生可聚焦的开关。 */
function disclosureSummary(node) {
    const parent = node.parentElement;
    if (!parent || parent.tagName !== 'DETAILS' || typeof parent.querySelector !== 'function') return false;
    return parent.querySelector(':scope > summary') === node;
}

/**
 * 一个节点是否仍然可以接收焦点：还在文档里，而且真的占位置。
 *
 * <p>关掉弹层后要把焦点还给它原来的入口，但那个入口可能随导航已卸载、或隐藏在抽屉关闭的侧栏里；
 * 聚焦隐藏元素会让键盘用户落到不可见的位置，所以这里只放行看得见的目标。
 */
export function visibleTarget(node) {
    if (!node || typeof node.focus !== 'function') return null;
    if (node.isConnected === false) return null;
    if (typeof node.getClientRects === 'function' && node.getClientRects().length === 0) return null;
    return node;
}

/**
 * 一次按键在模态里的动作。
 *
 * <p>`activeIndex` 是当前焦点在 `focusableIn` 结果里的位置（-1 表示焦点不在层内）。
 * 返回 `none` 时交给浏览器自己移动焦点：只有真正要环绕或要关闭时才拦。
 *
 * @returns {'close'|'focus-first'|'focus-last'|'focus-none'|'none'}
 */
export function modalKeyAction({key, shiftKey = false, activeIndex = -1, count = 0}) {
    if (key === 'Escape') return 'close';
    if (key !== 'Tab') return 'none';
    if (count <= 0) return 'focus-none';
    if (shiftKey) return activeIndex <= 0 ? 'focus-last' : 'none';
    return activeIndex < 0 || activeIndex >= count - 1 ? 'focus-first' : 'none';
}

/**
 * 把一次按键交给上面的规则，并在需要时真的移动焦点。
 *
 * <p>`close` 只调用 `onClose`；调用方负责 `preventDefault`/`stopPropagation`（Escape 不能落到
 * 下一层，比如手机抽屉），这里只做决定和焦点。
 *
 * @returns {boolean} true 表示这次按键已经被这个弹层处理。
 */
export function handleModalKey(event, {root, onClose}) {
    const items = focusableIn(root);
    const active = typeof document === 'undefined' ? null : document.activeElement;
    const activeIndex = active ? items.indexOf(active) : -1;
    const action = modalKeyAction({
        key: event.key,
        shiftKey: Boolean(event.shiftKey),
        activeIndex,
        count: items.length,
    });
    if (action === 'none') return false;
    event.preventDefault();
    if (action === 'close') {
        onClose();
        return true;
    }
    if (action === 'focus-none') return true;
    const target = action === 'focus-first' ? items[0] : items[items.length - 1];
    target?.focus();
    return true;
}
