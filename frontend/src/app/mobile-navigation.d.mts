/** 手机导航抽屉的三个层级：关闭、项目列表、某个项目的会话列表。 */
export type NavState = 'closed' | 'projects' | 'conversations';

export const NAV_CLOSED: 'closed';
export const NAV_PROJECTS: 'projects';
export const NAV_CONVERSATIONS: 'conversations';

export declare function toggleDrawer(state: NavState, hasProject: boolean): NavState;
export declare function openProjects(): NavState;
export declare function openConversations(hasProject: boolean): NavState;
export declare function backToProjects(): NavState;
export declare function closeDrawer(): NavState;
export declare function selectConversation(): NavState;
export declare function isDrawerOpen(state: NavState): boolean;
export declare function drawerLevel(state: NavState): NavState;
export declare function afterBreakpoint(state: NavState, narrow: boolean): NavState;
export declare function drawerTitle(state: NavState): string;
