/**
 * 手机上导航抽屉的层级（设计 §5.2）。
 *
 * <p>桌面三栏永远同时在场，手机却只有一屏：项目是一级，某个项目的会话是二级，同一时刻只显示
 * 其中一层。这里只描述“现在在哪一层”，不碰 DOM、不读视口 —— 组件负责焦点与滚动，
 * `App` 负责在断点变化时调用一次 `afterBreakpoint`，所以这套顺序可以直接被 `node:test` 验证。
 */

export const NAV_CLOSED = 'closed';
export const NAV_PROJECTS = 'projects';
export const NAV_CONVERSATIONS = 'conversations';

const LEVELS = new Set([NAV_CLOSED, NAV_PROJECTS, NAV_CONVERSATIONS]);

/** 非法值（旧状态、拼写错误）一律当作关闭：宁可少一层，也不要停在一个不存在的位置。 */
function normalize(state) {
    return LEVELS.has(state) ? state : NAV_CLOSED;
}

/**
 * 导航按钮：关着的时候按“有没有项目”决定打开哪一层 —— 没有项目时直接看项目列表，
 * 有项目时用户更可能是在找某个会话。开着的时候再按一次总是收起。
 */
export function toggleDrawer(state, hasProject) {
    return normalize(state) === NAV_CLOSED
        ? (hasProject ? NAV_CONVERSATIONS : NAV_PROJECTS)
        : NAV_CLOSED;
}

export function openProjects() {
    return NAV_PROJECTS;
}

/** 点了项目就进入它的会话；项目还不存在时留在项目列表，不摆一个空会话层。 */
export function openConversations(hasProject) {
    return hasProject ? NAV_CONVERSATIONS : NAV_PROJECTS;
}

/** 会话层的返回：项目列表仍是上一级，不是关闭。 */
export function backToProjects() {
    return NAV_PROJECTS;
}

export function closeDrawer() {
    return NAV_CLOSED;
}

/** 选中会话之后手机上要看正文，抽屉必须让位。 */
export function selectConversation() {
    return NAV_CLOSED;
}

export function isDrawerOpen(state) {
    return normalize(state) !== NAV_CLOSED;
}

export function drawerLevel(state) {
    return normalize(state);
}

/**
 * 断点变化：变窄时保留当前层级（横屏回来还在原处），回到桌面布局就关闭 ——
 * 桌面没有遮罩，一个“开着”的状态只会让下一次变窄时莫名弹出抽屉。
 */
export function afterBreakpoint(state, narrow) {
    return narrow ? normalize(state) : NAV_CLOSED;
}

/** 抽屉标题：只在两层里出现，关闭时没有可读的名字。 */
export function drawerTitle(state) {
    switch (normalize(state)) {
        case NAV_PROJECTS:
            return '项目';
        case NAV_CONVERSATIONS:
            return '会话';
        default:
            return '';
    }
}
