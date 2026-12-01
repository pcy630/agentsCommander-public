import {createContext, useContext, useEffect, useId, useLayoutEffect, useRef, useState,
        type CSSProperties, type KeyboardEvent} from 'react';
import {createPortal} from 'react-dom';
import {Icon} from './Icon';
import {edgeIndex, initialIndex, stepIndex, typeaheadIndex} from './menu-state.mjs';
import type {MenuItem} from './menu-state.mjs';
import {MENU_GAP, MENU_MARGIN, placeMenu} from './menu-position.mjs';
import type {MenuPlacement, MenuPosition} from './menu-position.mjs';

/**
 * 弹层挂到哪个节点下。默认是 `document.body`：侧栏、历史列表和输入区都可能带自己的
 * `overflow` 与层叠上下文，留在原地会被裁掉；portal 出去之后，fixed 坐标只需要对视口负责。
 *
 * <p>调用方只有在必须把弹层留在某个容器里（例如截图或受限的嵌入式页面）时才需要提供它。
 */
export const MenuPortalContext = createContext<HTMLElement | null>(null);

/**
 * The console's one popup menu: a trigger plus a list, never a native `select`.
 *
 * <p>A native select cannot show a description, cannot mark the current value with a check, and lays itself
 * out in the operating system's font rather than the page's. This component replaces it for every choice the
 * console offers (provider, approval mode, model, thinking effort, a project's row menu), so all of them
 * share one look and one keyboard contract.
 *
 * <p>The list lives in a portal and is positioned by `placeMenu` against the visual viewport, so it opens on
 * whichever side has room and never leaves the screen — the approval menu at the bottom of the page flips up,
 * and a right-aligned menu on a 320px phone stays readable instead of hanging off the left edge.
 *
 * <p>Focus moves to the list itself and the entries follow it through `aria-activedescendant`. That is the
 * shape a screen reader expects from a listbox that owns its own focus, and it means Escape/arrow handling has
 * exactly one owner: the popup. Which index a key lands on is decided in `menu-state.mjs`, not here.
 */
export function Menu({label, value, items, onChange, disabled = false, ariaLabel, placeholder, footer,
                        variant = 'field', icon, align = 'start', placement}: {
    /** The visible name of the choice, e.g. "审批". */
    label: string;
    /** The selected item id, or '' for "nothing chosen yet". */
    value: string;
    items: MenuItem[];
    onChange: (id: string) => void;
    disabled?: boolean;
    ariaLabel?: string;
    /** What the trigger says when no item is selected. */
    placeholder?: string;
    /** One line under the list: how to get the missing choices, or what a choice affects. */
    footer?: string | null;
    /** field = label + value + chevron, chip = value only, row = one icon (a row's "…" menu). */
    variant?: 'field' | 'chip' | 'row';
    /** The glyph of a row trigger; ignored by the other variants. */
    icon?: string;
    /** Where the list would like to open. Supersedes `align`; kept so older call sites keep working. */
    placement?: MenuPlacement;
    align?: 'start' | 'end';
}) {
    const [open, setOpen] = useState(false);
    const [active, setActive] = useState(-1);
    const [position, setPosition] = useState<MenuPosition | null>(null);
    const root = useRef<HTMLDivElement | null>(null);
    const trigger = useRef<HTMLButtonElement | null>(null);
    const popup = useRef<HTMLDivElement | null>(null);
    const typed = useRef({text: '', at: 0});
    const listId = useId();
    const portal = useContext(MenuPortalContext);
    const preferred = placement ?? (align === 'end' ? 'bottom-end' : 'bottom-start');

    const selected = items.find(item => item.id === value) ?? null;
    const groups: {name: string; entries: {item: MenuItem; index: number}[]}[] = [];
    items.forEach((item, index) => {
        const name = item.group ?? '';
        const group = groups.find(candidate => candidate.name === name);
        if (group) group.entries.push({item, index});
        else groups.push({name, entries: [{item, index}]});
    });

    useEffect(() => {
        if (!open) return;
        /** 指针按下即关闭，触摸和鼠标走同一条路径；portal 之后弹层不再是 root 的子节点，要单独判断。 */
        const outside = (event: PointerEvent) => {
            const target = event.target as Node | null;
            if (!target || root.current?.contains(target) || popup.current?.contains(target)) return;
            // 点在页面空白处时焦点会掉回 body：先还给触发器，键盘用户不会丢失位置。
            const hadFocus = Boolean(popup.current?.contains(document.activeElement));
            setOpen(false);
            if (hadFocus) trigger.current?.focus();
        };
        document.addEventListener('pointerdown', outside);
        return () => document.removeEventListener('pointerdown', outside);
    }, [open]);

    // 焦点落在弹层本身：方向键、Home/End、字符检索都只有这一个监听者，选项按钮不进 Tab 序列。
    // 必须等 `position` 落下来：首帧弹层是 visibility:hidden，此时 focus() 会被浏览器静默忽略。
    const positioned = position !== null;
    useEffect(() => {
        if (!open || !positioned) return;
        popup.current?.focus({preventScroll: true});
    }, [open, positioned]);

    // 方向键/Home/End/字符检索只改 `active`：弹层被限高后，活动项必须跟着滚进可视区，
    // 否则键盘用户看不见光标。不用 scrollIntoView——它会连带滚动页面；id 含 useId 的冒号，
    // 只能按 id 取节点，不能拼进 querySelector。
    useEffect(() => {
        if (!open || active < 0) return;
        const popupNode = popup.current;
        const item = document.getElementById(`${listId}-${active}`);
        if (!popupNode || !item) return;
        const box = popupNode.getBoundingClientRect();
        const rect = item.getBoundingClientRect();
        if (rect.top < box.top + 4) popupNode.scrollTop -= box.top + 4 - rect.top;
        else if (rect.bottom > box.bottom - 4) popupNode.scrollTop += rect.bottom - (box.bottom - 4);
    }, [active, listId, open, positioned]);

    // 位置只在打开期间需要：滚动、缩放、软键盘、catalog 到达都可能改变可用空间。
    useLayoutEffect(() => {
        if (!open) {
            setPosition(null);
            return;
        }
        const popupNode = popup.current;
        const triggerNode = trigger.current;
        if (!popupNode || !triggerNode) return;

        let frame = 0;
        const measure = () => {
            // 跨过 1080 断点时抽屉整层 display:none：弹层和触发器都量到 0×0。这时直接关掉，
            // 否则重新打开抽屉会留下 0 高却 aria-expanded=true 的弹层。
            if (popupNode.getClientRects().length === 0 || triggerNode.getClientRects().length === 0) {
                setOpen(false);
                return;
            }
            const anchor = triggerNode.getBoundingClientRect();
            const next = placeMenu({
                anchor: {top: anchor.top, left: anchor.left, right: anchor.right, bottom: anchor.bottom},
                popup: naturalSize(popupNode),
                viewport: viewportRect(),
                preferred,
                gap: MENU_GAP,
                margin: MENU_MARGIN,
            });
            // 尺寸没变就不写 state：ResizeObserver 回调里再 setState 很容易自激。
            setPosition(current => samePosition(current, next) ? current : next);
        };
        const schedule = () => {
            if (frame) return;
            frame = window.requestAnimationFrame(() => {
                frame = 0;
                measure();
            });
        };

        measure();
        window.addEventListener('resize', schedule);
        // 捕获阶段的 scroll 能收到所有可滚动祖先的滚动：侧栏、历史列表、页面本身。
        window.addEventListener('scroll', schedule, true);
        const view = window.visualViewport;
        view?.addEventListener('resize', schedule);
        view?.addEventListener('scroll', schedule);
        const observer = new ResizeObserver(schedule);
        observer.observe(popupNode);
        observer.observe(triggerNode);
        return () => {
            if (frame) window.cancelAnimationFrame(frame);
            window.removeEventListener('resize', schedule);
            window.removeEventListener('scroll', schedule, true);
            view?.removeEventListener('resize', schedule);
            view?.removeEventListener('scroll', schedule);
            observer.disconnect();
        };
    }, [open, preferred]);

    // A menu whose items changed underneath it (a catalog arriving, a run ending) must not keep a cursor on
    // an entry that no longer exists.
    useEffect(() => {
        if (open) setActive(current => current >= 0 && current < items.length ? current : initialIndex(items, value));
    }, [open, items, value]);

    function show() {
        if (disabled) return;
        setActive(initialIndex(items, value));
        setOpen(true);
    }

    /** 关闭并把焦点交回触发器：弹层一消失，焦点不能留在已经卸载的节点上。 */
    function dismiss() {
        setOpen(false);
        trigger.current?.focus();
    }

    function choose(index: number) {
        const item = items[index];
        if (!item || item.disabled) return;
        dismiss();
        if (item.id !== value) onChange(item.id);
    }

    /** 触发器只处理"打开"这一组键；打开之后所有按键都归弹层。 */
    function openKey(event: KeyboardEvent<HTMLButtonElement>) {
        if (disabled || open) return;
        if (event.key === 'ArrowDown' || event.key === 'ArrowUp' || event.key === 'Enter' || event.key === ' ') {
            event.preventDefault();
            show();
        }
    }

    function key(event: KeyboardEvent<HTMLDivElement>) {
        switch (event.key) {
            case 'ArrowDown':
                event.preventDefault();
                setActive(current => stepIndex(items, current, 1));
                return;
            case 'ArrowUp':
                event.preventDefault();
                setActive(current => stepIndex(items, current, -1));
                return;
            case 'Home':
                event.preventDefault();
                setActive(edgeIndex(items, 'first'));
                return;
            case 'End':
                event.preventDefault();
                setActive(edgeIndex(items, 'last'));
                return;
            case 'Enter':
            case ' ':
                event.preventDefault();
                choose(active);
                return;
            case 'Escape':
                event.preventDefault();
                dismiss();
                return;
            case 'Tab':
                // 焦点在弹层上，Tab 不会自己走到下一个控件：关掉菜单并交回触发器，顺序从那里继续。
                event.preventDefault();
                dismiss();
                return;
            default:
                if (event.key.length === 1) {
                    const now = Date.now();
                    const buffer = now - typed.current.at > 600 ? event.key : typed.current.text + event.key;
                    typed.current = {text: buffer, at: now};
                    const match = typeaheadIndex(items, items, buffer, active);
                    if (match >= 0) setActive(match);
                }
        }
    }

    const triggerText = selected?.label ?? placeholder ?? label;
    const shape = variant === 'row' ? ' menu-row' : variant === 'chip' ? ' menu-chip' : '';
    return <div className={`menu${shape}`} ref={root}>
        <button type="button" ref={trigger} className={`menu-trigger${open ? ' open' : ''}${selected ? '' : ' empty'}`}
                aria-haspopup="listbox" aria-expanded={open} aria-controls={open ? listId : undefined}
                aria-label={ariaLabel ?? label} disabled={disabled} onClick={() => open ? dismiss() : show()}
                onKeyDown={openKey}>
            {variant === 'row'
                ? <Icon name={icon ?? 'more'} size={15}/>
                : <>
                    {variant === 'chip' ? null : <span className="menu-label">{label}</span>}
                    <span className="menu-value">{triggerText}</span>
                    <Icon name="chevron" size={12}/>
                </>}
        </button>
        {open && createPortal(
            <div className="menu-popup" id={listId} role="listbox" aria-label={ariaLabel ?? label}
                 ref={popup} tabIndex={-1} style={positionStyle(position)} onKeyDown={key}
                 aria-activedescendant={active >= 0 ? `${listId}-${active}` : undefined}>
                {groups.map(group => <div key={group.name || 'default'} className="menu-group">
                    {group.name && <p className="menu-group-name">{group.name}</p>}
                    {group.entries.map(({item, index}) => <button type="button" key={item.id} id={`${listId}-${index}`}
                            role="option" aria-selected={item.id === value} tabIndex={-1}
                            className={`menu-item${index === active ? ' active' : ''}${item.id === value ? ' selected' : ''}`}
                            disabled={item.disabled}
                            onMouseEnter={() => setActive(index)}
                            onClick={() => choose(index)}>
                        <span className="menu-item-body">
                            <span className="menu-item-label">{item.label}</span>
                            {item.description && <small>{item.description}</small>}
                        </span>
                        {item.hint && <span className="menu-item-hint">{item.hint}</span>}
                        {item.id === value && <Icon name="check" size={13}/>}
                    </button>)}
                </div>)}
                {items.length === 0 && <p className="menu-empty">没有可选项</p>}
                {footer && <p className="menu-footer">{footer}</p>}
            </div>,
            portal ?? document.body)}
    </div>;
}

/** 量到位之前先藏起来，避免弹层在页面左上角闪一帧。 */
function positionStyle(position: MenuPosition | null): CSSProperties {
    if (!position) return {top: 0, left: 0, visibility: 'hidden'};
    return {top: position.top, left: position.left, maxHeight: position.maxHeight, maxWidth: position.maxWidth};
}

/** 视口以 `visualViewport` 为准：软键盘弹出时窗口高度不变，只有它会缩小。 */
function viewportRect() {
    const view = window.visualViewport;
    if (view) return {top: view.offsetTop, left: view.offsetLeft, width: view.width, height: view.height};
    return {top: 0, left: 0, width: window.innerWidth, height: window.innerHeight};
}

/**
 * 弹层自身的尺寸。高度取 `scrollHeight`：`maxHeight` 已经生效时 `offsetHeight` 只剩可视高度，
 * 拿它再算一次会让弹层每帧缩一点，最后缩成一条缝。
 */
function naturalSize(node: HTMLElement) {
    const borders = Math.max(0, node.offsetHeight - node.clientHeight);
    return {
        width: node.offsetWidth,
        height: Math.max(node.offsetHeight, node.scrollHeight + borders),
    };
}

/** 位置没变就不重新渲染：ResizeObserver 会在写 style 之后再回调一次。 */
function samePosition(current: MenuPosition | null, next: MenuPosition) {
    return current !== null && current.placement === next.placement
        && Math.abs(current.top - next.top) < 0.5
        && Math.abs(current.left - next.left) < 0.5
        && Math.abs(current.maxHeight - next.maxHeight) < 0.5
        && Math.abs(current.maxWidth - next.maxWidth) < 0.5;
}
