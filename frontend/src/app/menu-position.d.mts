/** 弹层相对触发器的首选方向：竖直方向 + 水平对齐。 */
export type MenuPlacement = 'bottom-start' | 'bottom-end' | 'top-start' | 'top-end';

/** 触发器在视口中的矩形（`getBoundingClientRect` 的形状）。 */
export type MenuAnchor = {top: number; left: number; right: number; bottom: number};

/** 弹层自身的尺寸。 */
export type MenuSize = {width: number; height: number};

/** 可见视口：有 `visualViewport` 时用它，软键盘弹出后窗口尺寸并不变。 */
export type MenuViewport = {top: number; left: number; width: number; height: number};

export type MenuPosition = {
    placement: MenuPlacement;
    side: 'top' | 'bottom';
    top: number;
    left: number;
    /** 所选一侧还能给弹层留的高度；内容更高时由弹层内部滚动。 */
    maxHeight: number;
    /** 视口宽度减去两侧边距；比这更宽的内容只能换行。 */
    maxWidth: number;
};

export type MenuPositionInput = {
    anchor?: Partial<MenuAnchor>;
    popup?: Partial<MenuSize>;
    viewport?: Partial<MenuViewport>;
    preferred?: MenuPlacement;
    gap?: number;
    margin?: number;
};

/** 触发器与弹层之间的间隙。 */
export declare const MENU_GAP: number;

/** 弹层与视口边缘之间至少保留的距离。 */
export declare const MENU_MARGIN: number;

/** 算出弹层应放在视口的哪个位置；缺参数时返回一个仍在视口内的结果，不抛异常。 */
export declare function placeMenu(input?: MenuPositionInput): MenuPosition;
