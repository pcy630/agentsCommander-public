import test from 'node:test';
import assert from 'node:assert/strict';
import {MENU_GAP, MENU_MARGIN, placeMenu} from '../src/app/menu-position.mjs';

const viewport = (width, height) => ({top: 0, left: 0, width, height});
const anchor = (top, left, right, bottom) => ({top, left, right, bottom});

test('bottomTriggerPrefersUp', () => {
    // 输入区在屏幕底部：触发器离视口下沿只剩 40px，弹层必须向上，且整块留在视口内。
    const screen = viewport(375, 640);
    const trigger = anchor(568, 16, 96, 600);
    const result = placeMenu({anchor: trigger, popup: {width: 230, height: 180}, viewport: screen, preferred: 'top-start'});

    assert.equal(result.side, 'top');
    assert.equal(result.placement, 'top-start');
    assert.ok(result.top + result.maxHeight <= screen.height - MENU_MARGIN, '弹层底边不越过视口下沿');
    assert.ok(result.top >= screen.top + MENU_MARGIN, '弹层顶边保留视口边距');
});

test('flipsWhenPreferredSideHasNoRoom', () => {
    // 首选下方，但下方只剩 20px；上方有 600 多 px，应该翻上去而不是硬塞。
    const screen = viewport(375, 700);
    const trigger = anchor(632, 16, 96, 666);
    const result = placeMenu({anchor: trigger, popup: {width: 230, height: 240}, viewport: screen});

    assert.equal(result.side, 'top');
    assert.equal(result.placement, 'top-start');
    assert.equal(result.maxHeight, 240, '翻过去之后放得下，不裁高度');
});

test('endAlignedPopupStaysInside320', () => {
    // 320px 屏幕，右对齐的弹层左边会算到 -190：必须夹回边距内，不能把开头推出屏幕。
    const screen = viewport(320, 640);
    const trigger = anchor(0, 8, 40, 32);
    const result = placeMenu({anchor: trigger, popup: {width: 230, height: 200}, viewport: screen, preferred: 'bottom-end'});

    assert.ok(result.left >= 8, '弹层左边不越过视口左边距');
    assert.ok(result.left + 230 <= 312, '弹层右边不越过视口右边距');
    assert.equal(result.left, 8, '夹到边距而不是继续往左');
});

test('longListIsCappedAndScrolls', () => {
    // 900px 的长清单，两侧都不够高：选下方，靠 maxHeight 截断，剩下的交给弹层内部滚动。
    const screen = viewport(375, 600);
    const trigger = anchor(100, 16, 96, 200);
    const result = placeMenu({anchor: trigger, popup: {width: 230, height: 900}, viewport: screen});

    assert.equal(result.side, 'bottom', '下方 400px 比上方 100px 宽裕，留在下方');
    assert.ok(result.maxHeight <= 400 - MENU_GAP - MENU_MARGIN, 'maxHeight 不超过下方实际可用高度');
    assert.ok(result.top + result.maxHeight <= 592, '截断后的弹层整体仍在视口内');
});

test('neverCoversItsTriggerWhenNeitherSideFits', () => {
    // 上下都放不下，翻到下方后必须贴着触发器、靠 maxHeight 截断；不能为了塞进视口把弹层顶回触发器上。
    const screen = viewport(320, 300);
    const trigger = anchor(90, 20, 100, 190);
    const result = placeMenu({anchor: trigger, popup: {width: 230, height: 120}, viewport: screen, preferred: 'top-start'});

    assert.equal(result.side, 'bottom');
    assert.equal(result.top, 196, '弹层顶边贴着触发器底边 6px');
    assert.equal(result.maxHeight, 96);
    assert.equal(result.top + result.maxHeight, 292, '截断后底边正好落在视口下边距');
});

test('topSideKeepsTheTriggerGap', () => {
    // 上方放得下：top 由限高反推，弹层底边与触发器顶边恰好差 6px。
    const screen = viewport(375, 600);
    const trigger = anchor(400, 10, 100, 460);
    const result = placeMenu({anchor: trigger, popup: {width: 230, height: 120}, viewport: screen, preferred: 'top-start'});

    assert.equal(result.side, 'top');
    assert.equal(result.top, 274);
    assert.equal(result.top + result.maxHeight, 394, '底边停在触发器上方 6px，不贴触发器');
});

test('oversizedPopupStartsAtTheTopMargin', () => {
    // 弹层比整个视口还高：从视口上边距开始，高度收到触发器上方的剩余空间。
    const screen = viewport(375, 600);
    const trigger = anchor(300, 10, 100, 340);
    const result = placeMenu({anchor: trigger, popup: {width: 230, height: 900}, viewport: screen, preferred: 'top-start'});

    assert.equal(result.side, 'top');
    assert.equal(result.top, 8);
    assert.equal(result.top + result.maxHeight, 294, '底边仍与触发器保持 6px');
});

test('softKeyboardViewport', () => {
    // 软键盘把 visualViewport 压到 320 高：触发器在 200~244，上下都不够，仍要四边可见。
    const screen = viewport(375, 320);
    const trigger = anchor(200, 24, 96, 244);
    const result = placeMenu({anchor: trigger, popup: {width: 230, height: 300}, viewport: screen, preferred: 'top-start'});

    assert.ok(result.top >= 8, '上边界在视口内');
    assert.ok(result.left >= 8, '左边界在视口内');
    assert.ok(result.top + result.maxHeight <= 312, '下边界在视口内');
    assert.ok(result.left + 230 <= 312, '右边界在视口内');
    assert.ok(result.maxHeight > 0, '还有可见内容，不是被压成 0');
});

test('widePopupIsClampedToViewport', () => {
    // 比视口还宽的弹层：宽度收到视口减两侧边距，左边贴左边界。
    const screen = viewport(320, 640);
    const trigger = anchor(0, 12, 92, 32);
    const result = placeMenu({anchor: trigger, popup: {width: 500, height: 200}, viewport: screen});

    assert.equal(result.maxWidth, 304);
    assert.equal(result.left, 8);
});

test('missingInputStillReturnsAViewportSafeResult', () => {
    // 量尺寸之前组件可能已经渲染过一次：没有参数也不能抛异常，更不能给出 NaN 坐标。
    const empty = placeMenu();
    assert.deepEqual(empty, {placement: 'bottom-start', side: 'bottom', top: 8, left: 8, maxHeight: 0, maxWidth: 0});

    const partial = placeMenu({viewport: viewport(320, 640)});
    assert.ok(Number.isFinite(partial.top) && Number.isFinite(partial.left));
    assert.ok(partial.left >= MENU_MARGIN && partial.left <= 320 - MENU_MARGIN);
});
