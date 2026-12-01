/** 弹层里一个可聚焦元素；只声明 `focusableIn` 用到的部分。 */
export interface FocusableLike {
    tabIndex: number;
    disabled?: boolean;
    getClientRects(): {length: number};
    focus(options?: {preventScroll?: boolean}): void;
}

/** 一次按键在模态里的动作。 */
export type ModalKeyAction = 'close' | 'focus-first' | 'focus-last' | 'focus-none' | 'none';

/** 弹层里可以聚焦的元素，按文档顺序；禁用、不可见和负 tabindex 的不算。 */
export declare function focusableIn(root: unknown): HTMLElement[];
/** 仍然可以接收焦点的节点：还在文档里而且占位置；否则 null。 */
export declare function visibleTarget<T>(node: T): T | null;

/** 只做判断：按了 Escape 就关，按了 Tab 就环绕。`activeIndex` 为 -1 表示焦点不在层内。 */
export declare function modalKeyAction(args: {
    key: string;
    shiftKey?: boolean;
    activeIndex?: number;
    count?: number;
}): ModalKeyAction;

/** 判断并移动焦点；true 表示这次按键已被这个弹层处理。 */
export declare function handleModalKey(event: {
    key: string;
    shiftKey?: boolean;
    preventDefault(): void;
}, args: {root: HTMLElement | null | undefined; onClose: () => void}): boolean;
