import {useCallback, useEffect, useRef, useState, type KeyboardEvent, type ReactNode} from 'react';
import {Icon} from './Icon';
import {MenuPortalContext} from './Menu';
import {drawerTitle, isDrawerOpen, type NavState} from './mobile-navigation.mjs';

/** 抽屉里可以拿到焦点的元素；被 `display:none` 隐藏的那一层在下面用布局盒过滤。 */
const FOCUSABLE = 'a[href], button:not([disabled]), input:not([disabled]), select:not([disabled]), '
    + 'textarea:not([disabled]), [tabindex]:not([tabindex="-1"])';

/** 当前真正能聚焦的节点：`display:none` 的祖先不会产生 client rect。 */
function focusableIn(root: HTMLElement): HTMLElement[] {
    return Array.from(root.querySelectorAll<HTMLElement>(FOCUSABLE))
        .filter(node => node.tabIndex >= 0 && node.getClientRects().length > 0);
}

/**
 * 手机上的导航抽屉：一层项目、一层会话，同一时刻只显示一层。
 *
 * <p>桌面不需要它：CSS 让 overlay、drawer、body 都是 `display:contents`，里面的
 * `<aside class="rail">` 和 `<ConversationList/>` 直接成为 `.shell` 的网格列，DOM 多包一层
 * 不改变三栏布局。窄屏时同一棵树变成一个覆盖正文的抽屉。
 *
 * <p>状态在 `mobile-navigation.mjs` 里算，这里只做三件 DOM 上的事：锁滚动、管焦点、
 * 把菜单弹层留在抽屉内部（`MenuPortalContext` 指到 `.nav-drawer`），否则 portal 到 body 的
 * 菜单会落在遮罩下面。
 */
export function MobileNavigation({state, onClose, onBack, children}: {
    state: NavState;
    onClose: () => void;
    onBack: () => void;
    /** 依次是 `<aside class="rail">` 与 `<ConversationList/>`。 */
    children: ReactNode;
}) {
    const open = isDrawerOpen(state);
    /** `MenuPortalContext` 需要元素本身，首帧为 null 时菜单退回 body，等 ref 回调补上。 */
    const [root, setRoot] = useState<HTMLElement | null>(null);
    const drawerRef = useRef<HTMLDivElement | null>(null);
    /** 同一个节点既要做 portal 根，也要给焦点查找用：回调 ref 的身份必须稳定，否则每次渲染都重挂。 */
    const attachDrawer = useCallback((node: HTMLDivElement | null) => {
        drawerRef.current = node;
        setRoot(node);
    }, []);
    const closeRef = useRef<HTMLButtonElement | null>(null);
    /** 打开抽屉前焦点在哪：关闭时还回去，键盘用户不会掉到页面顶部。 */
    const previousFocus = useRef<HTMLElement | null>(null);

    // 锁住正文滚动：抽屉下面的时间线不该跟着手指一起滚。记录原值而不是关掉时写空串，
    // 因为打开之前可能已经有别的层设置过 overflow。
    useEffect(() => {
        if (!open) return;
        const previous = document.body.style.overflow;
        document.body.style.overflow = 'hidden';
        return () => {
            document.body.style.overflow = previous;
        };
    }, [open]);

    // 焦点只在“打开 / 关闭”时搬运；切换层级（项目→会话）不重新抓一次，否则返回键会抢走焦点。
    useEffect(() => {
        if (!open) return;
        const previous = document.activeElement;
        previousFocus.current = previous instanceof HTMLElement && previous !== document.body ? previous : null;
        // 抽屉一出现就把焦点放进关闭按钮：读屏从抽屉标题开始，Tab 不会先走到被遮住的正文。
        closeRef.current?.focus({preventScroll: true});
        return () => {
            const target = previousFocus.current;
            previousFocus.current = null;
            // 打开它的按钮可能已经随层级消失（例如刚选中会话），也可能在变宽到桌面后被
            // `display:none` 隐藏（例如 `.rail-toggle`）；只有仍连接且仍有布局盒时才还焦点，
            // 否则 focus() 无效，焦点会掉到 body。
            if (target?.isConnected && target.getClientRects().length > 0) {
                target.focus({preventScroll: true});
            }
        };
    }, [open]);

    // 换层时被点的按钮会随 `display:none` 卸载（项目行→会话层、返回键→项目层），浏览器把焦点
    // 丢回 body；overlay 上的 React 按键从此收不到。焦点不在抽屉里就交给关闭按钮，Escape 和 Tab
    // 都能继续工作。只在换层这一刻纠正，用户点抽屉里的输入框不会被打断。
    useEffect(() => {
        if (!open) return;
        const drawer = drawerRef.current;
        const active = document.activeElement;
        if (drawer && active instanceof Node && drawer.contains(active)) return;
        closeRef.current?.focus({preventScroll: true});
    }, [open, state]);

    // 焦点可能停在 body（换层、点在空白处），React 的 overlay 事件传不到；document 兜底保证
    // 抽屉打开期间 Escape 一定关闭它。菜单弹层仍优先处理自己的 Escape。
    useEffect(() => {
        if (!open) return;
        const escape = (event: globalThis.KeyboardEvent) => {
            if (event.key !== 'Escape' || event.defaultPrevented) return;
            if (event.target instanceof Element && event.target.closest('.menu-popup')) return;
            onClose();
        };
        document.addEventListener('keydown', escape);
        return () => document.removeEventListener('keydown', escape);
    }, [open, onClose]);

    function keydown(event: KeyboardEvent<HTMLDivElement>) {
        if (event.key === 'Escape') {
            // 菜单自己也听 Escape；先让它关掉自己的弹层，不要把整个抽屉一起收起。
            if (event.target instanceof Element && event.target.closest('.menu-popup')) return;
            event.stopPropagation();
            onClose();
            return;
        }
        if (event.key !== 'Tab') return;
        // 最小焦点环：只循环抽屉里的可聚焦元素，不尝试 inert 整棵树。焦点已经在首/尾时接手，
        // 其余情况放给浏览器，输入框里的 Tab 行为不变。
        const drawer = drawerRef.current;
        if (!drawer) return;
        const items = focusableIn(drawer);
        if (items.length === 0) {
            event.preventDefault();
            return;
        }
        const active = document.activeElement;
        const inside = active instanceof Node && drawer.contains(active);
        const first = items[0];
        const last = items[items.length - 1];
        if (event.shiftKey) {
            if (inside && active !== first) return;
            event.preventDefault();
            last.focus();
            return;
        }
        if (inside && active !== last) return;
        event.preventDefault();
        first.focus();
    }

    return <div className={`nav-drawer-overlay level-${state}${open ? '' : ' is-closed'}`} onKeyDown={keydown}>
        <button className="nav-drawer-scrim" aria-label="关闭导航" onClick={onClose}/>
        {/* 桌面是 display:contents 的三栏包装，不是对话框；只在抽屉真的打开时声明 modal，
            否则读屏会把被包裹的项目栏/会话栏以外的正文当成模态之外的内容。 */}
        <div className="nav-drawer" role={open ? 'dialog' : undefined}
             aria-modal={open ? true : undefined} aria-label={open ? drawerTitle(state) : undefined}
             ref={attachDrawer}>
            {open && <header className="nav-drawer-header">
                {state === 'conversations' && <button className="nav-drawer-back" onClick={onBack}>项目</button>}
                <span className="nav-drawer-title">{drawerTitle(state)}</span>
                <button ref={closeRef} className="icon-button" aria-label="关闭导航" onClick={onClose}>
                    <Icon name="close" size={16}/>
                </button>
            </header>}
            <div className="nav-drawer-body">
                <MenuPortalContext.Provider value={root}>{children}</MenuPortalContext.Provider>
            </div>
        </div>
    </div>;
}
