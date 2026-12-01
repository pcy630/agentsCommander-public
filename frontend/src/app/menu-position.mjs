/**
 * 弹层放在哪里：由触发器和视口算出 fixed 坐标与两个尺寸上限。
 *
 * <p>放在组件外面，是因为这里最容易出错的部分（往哪边翻、翻不过去怎么夹、软键盘把视口压矮之后
 * 还能剩多少高度）都可以当作纯算术来验证。组件只负责量一次尺寸、把结果写进 style。
 *
 * <p>坐标全部是视口坐标，与 `position:fixed` 一致；`viewport` 传 `visualViewport` 的矩形时，
 * 软键盘、双指缩放和横竖屏切换都会自动被夹在可见区域内。
 */

export const MENU_GAP = 6;
export const MENU_MARGIN = 8;

/** @typedef {'bottom-start'|'bottom-end'|'top-start'|'top-end'} MenuPlacement */
/** @typedef {{top:number,left:number,right:number,bottom:number}} MenuAnchor */
/** @typedef {{width:number,height:number}} MenuSize */
/** @typedef {{top:number,left:number,width:number,height:number}} MenuViewport */
/** @typedef {{placement: MenuPlacement, side: 'top'|'bottom', top: number, left: number, maxHeight: number, maxWidth: number}} MenuPosition */

/** 任何非数字都按 0 处理：缺参数时宁可贴在边距上，也不要算出 NaN 让弹层消失。 */
function num(value) {
    return typeof value === 'number' && Number.isFinite(value) ? value : 0;
}

/** @returns {MenuAnchor} */
function anchorOf(source) {
    const value = source ?? {};
    return {top: num(value.top), left: num(value.left), right: num(value.right), bottom: num(value.bottom)};
}

/** @returns {MenuSize} */
function sizeOf(source) {
    const value = source ?? {};
    return {width: Math.max(0, num(value.width)), height: Math.max(0, num(value.height))};
}

/** @returns {MenuViewport} */
function viewportOf(source) {
    const value = source ?? {};
    return {
        top: num(value.top),
        left: num(value.left),
        width: Math.max(0, num(value.width)),
        height: Math.max(0, num(value.height)),
    };
}

/** 只认四个合法值；别的（拼错、老调用点传了空）一律退回左下，保证永远有确定方向。 */
function placementOf(value) {
    return value === 'top-start' || value === 'top-end' || value === 'bottom-end' ? value : 'bottom-start';
}

/**
 * @param {{
 *   anchor: MenuAnchor,
 *   popup: MenuSize,
 *   viewport: MenuViewport,
 *   preferred?: MenuPlacement,
 *   gap?: number,
 *   margin?: number
 * }} [input]
 * @returns {MenuPosition}
 */
export function placeMenu(input) {
    const anchor = anchorOf(input?.anchor);
    const popup = sizeOf(input?.popup);
    const viewport = viewportOf(input?.viewport);
    const gap = Math.max(0, typeof input?.gap === 'number' && Number.isFinite(input.gap) ? input.gap : MENU_GAP);
    const margin = Math.max(0,
        typeof input?.margin === 'number' && Number.isFinite(input.margin) ? input.margin : MENU_MARGIN);
    const preferred = placementOf(input?.preferred);
    const align = preferred.endsWith('end') ? 'end' : 'start';
    const preferredSide = preferred.startsWith('top') ? 'top' : 'bottom';

    // 视口四边各让出一个 margin：弹层贴边但不压住边框，也不被浏览器圆角/滚动条吃掉。
    const leftEdge = viewport.left + margin;
    const rightEdge = viewport.left + viewport.width - margin;
    const topEdge = viewport.top + margin;
    const bottomEdge = viewport.top + viewport.height - margin;

    // 两侧各自还能画多高（已扣掉触发器之间的间隙与视口边距）。负数保留原值：它表示这一侧真的没地方了。
    const spaceBelow = bottomEdge - anchor.bottom - gap;
    const spaceAbove = anchor.top - topEdge - gap;

    const preferredSpace = preferredSide === 'bottom' ? spaceBelow : spaceAbove;
    const otherSpace = preferredSide === 'bottom' ? spaceAbove : spaceBelow;
    // 首选侧放得下就用；放不下时只在另一侧更宽裕时才翻，否则留在原侧靠内部滚动。
    const side = preferredSpace >= popup.height || otherSpace <= preferredSpace
        ? preferredSide
        : (preferredSide === 'bottom' ? 'top' : 'bottom');

    // 先按所选一侧的真实可用空间定高度，再由高度反推 top：两者必须来自同一个上限。
    // 若用自然高度算 top 再把它夹进视口，maxHeight 已被压小时 top 会往回压住触发器。
    let maxHeight = Math.min(popup.height, Math.max(0, side === 'bottom' ? spaceBelow : spaceAbove));
    let top = side === 'bottom' ? anchor.bottom + gap : anchor.top - gap - maxHeight;

    // 触发器自身有一部分在视口外时，top 可能越过上边界：先把弹层拉回上边距，
    // 再把高度收到剩余可见空间。夹取只会让弹层远离上方的触发器，不会盖住它。
    maxHeight = Math.min(maxHeight, Math.max(0, bottomEdge - topEdge));
    top = Math.max(topEdge, Math.min(top, bottomEdge - maxHeight));

    const wantedLeft = align === 'end' ? anchor.right - popup.width : anchor.left;
    // 弹层比视口还宽时右边界的约束比左边界更弱：左边界优先，至少保证开头可读。
    const leftLimit = Math.max(leftEdge, rightEdge - popup.width);
    const left = Math.min(Math.max(wantedLeft, leftEdge), leftLimit);

    const maxWidth = Math.max(0, viewport.width - 2 * margin);

    return {placement: `${side}-${align}`, side, top, left, maxHeight, maxWidth};
}
