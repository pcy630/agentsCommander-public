import test from 'node:test';
import assert from 'node:assert/strict';
import {
    afterBreakpoint,
    backToProjects,
    closeDrawer,
    drawerLevel,
    drawerTitle,
    isDrawerOpen,
    openConversations,
    openProjects,
    selectConversation,
    toggleDrawer,
    NAV_CLOSED,
    NAV_CONVERSATIONS,
    NAV_PROJECTS,
} from '../src/app/mobile-navigation.mjs';

/**
 * 手机导航只有三个状态，顺序全部由 `mobile-navigation.mjs` 决定。
 * 这些用例描述的是用户走的那几条路：打开、进项目、返回、选会话、转屏、关掉。
 */

test('openingWithAProjectShowsConversations', () => {
    assert.equal(toggleDrawer(NAV_CLOSED, true), NAV_CONVERSATIONS,
        '已经有项目时，导航按钮先给会话，而不是再让人挑一次项目');
    assert.equal(toggleDrawer(NAV_CONVERSATIONS, true), NAV_CLOSED, '再按一次收起');
    assert.equal(toggleDrawer(NAV_PROJECTS, true), NAV_CLOSED, '在项目层按导航按钮也是收起');
});

test('openingWithoutAProjectShowsProjects', () => {
    assert.equal(toggleDrawer(NAV_CLOSED, false), NAV_PROJECTS,
        '一个项目都没有时，会话层没有内容可看，直接给项目');
});

test('projectLeadsToItsConversations', () => {
    assert.equal(openConversations(true), NAV_CONVERSATIONS);
});

test('backReturnsToProjects', () => {
    assert.equal(backToProjects(), NAV_PROJECTS, '会话层的“项目”是返回上一级，不是关闭');
});

test('selectingAConversationCloses', () => {
    assert.equal(selectConversation(), NAV_CLOSED, '选中会话后正文要占满屏幕');
    assert.equal(closeDrawer(), NAV_CLOSED);
});

test('desktopBreakpointClearsTheDrawer', () => {
    assert.equal(afterBreakpoint(NAV_CONVERSATIONS, true), NAV_CONVERSATIONS,
        '变窄保留层级：转屏回来还在同一层');
    assert.equal(afterBreakpoint(NAV_CONVERSATIONS, false), NAV_CLOSED,
        '回到桌面布局必须收起：桌面三栏并排，没有遮罩可关');
    assert.equal(afterBreakpoint(NAV_PROJECTS, false), NAV_CLOSED);
});

test('closedLevelHasNoTitle', () => {
    assert.equal(drawerTitle(NAV_CLOSED), '');
    assert.equal(drawerTitle(NAV_PROJECTS), '项目');
    assert.equal(drawerTitle(NAV_CONVERSATIONS), '会话');
});

test('unknownStateFallsBackToClosed', () => {
    assert.equal(drawerLevel('somewhere-else'), NAV_CLOSED);
    assert.equal(isDrawerOpen('somewhere-else'), false);
    assert.equal(afterBreakpoint('somewhere-else', true), NAV_CLOSED, '窄屏也不认一个不存在的层级');
    assert.equal(drawerTitle('somewhere-else'), '');
});
