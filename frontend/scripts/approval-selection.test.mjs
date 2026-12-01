import test from 'node:test';
import assert from 'node:assert/strict';
import {approvalSelection, pendingApprovalRefusal} from '../src/app/approval-selection.mjs';

test('fresh container Codex choice explicitly selects the unique full access capability', () => {
    const choice = approvalSelection('', ['full-access']);
    assert.equal(choice.mode, 'full-access');
    assert.deepEqual(choice.modes, ['full-access']);
    assert.equal(choice.problem, null);
});
test('a previous restricted choice stays restricted and cannot be sent or silently upgraded', () => {
    for (const mode of ['read-only', 'on-request']) {
        const choice = approvalSelection(mode, ['full-access']);
        assert.equal(choice.mode, mode);
        assert.match(choice.problem, /不支持/);
    }
});
test('local and CodeBuddy retain the native default and existing choices', () => {
    assert.equal(approvalSelection('', ['on-request', 'read-only', 'full-access']).mode, null);
    assert.equal(approvalSelection('', ['on-request']).mode, null);
    assert.equal(approvalSelection('read-only', ['on-request', 'read-only', 'full-access']).problem, null);
});

/**
 * 裁定 D4：空/缺失列表表示「没有已声明的产品模式」，不是「三种都支持」。
 * 这些用例在修复前会失败，因为旧实现把空列表回退成三值全开。
 */
test('an undeclared capability list offers nothing and is not padded with three modes', () => {
    const empty = approvalSelection('', []);
    assert.deepEqual(empty.modes, [], 'an empty list declares no product mode; do not fabricate three');
    assert.equal(empty.mode, null);
    assert.equal(empty.problem, null, 'an untouched native default is not an error by itself');

    const missing = approvalSelection('', undefined);
    assert.deepEqual(missing.modes, [], 'a missing list is unknown, not "everything"');
    assert.equal(missing.mode, null);

    assert.deepEqual(approvalSelection('', null).modes, [], 'null is the same unknown as undefined');
});

test('a retained choice stays visible against an empty declaration and blocks the send', () => {
    for (const mode of ['on-request', 'read-only', 'full-access']) {
        const kept = approvalSelection(mode, []);
        assert.equal(kept.mode, mode, 'the previous selection is shown, never silently rewritten');
        assert.match(kept.problem, /不支持/, 'and it is refused instead of being sent as if declared');
        assert.deepEqual(kept.modes, [], 'nothing is re-declared as available');
    }
});

test('a missing declaration never turns the native default into full access', () => {
    assert.equal(approvalSelection(null, []).mode, null);
    assert.equal(approvalSelection(undefined, undefined).mode, null);
    assert.notEqual(approvalSelection('', []).mode, 'full-access');
});

test('only an explicitly declared single full access mode preselects itself', () => {
    assert.equal(approvalSelection('', ['full-access']).mode, 'full-access');
    assert.equal(approvalSelection('', ['full-access', 'on-request']).mode, null);
    assert.equal(approvalSelection('', ['on-request']).mode, null);
});

test('malformed declarations cannot become selectable modes', () => {
    const choice = approvalSelection('', ['on-request', 'on-request', '', null, 7]);
    assert.deepEqual(choice.modes, ['on-request'], 'duplicates and non-strings are not menu entries');
    assert.equal(choice.mode, null);
});

/**
 * R1a M1：已冻结的原消息必须按**当前**声明重新校验，不以 full-access-only 为前提。
 * 这些用例在修复前会失败：旧实现只看 `fullAccessOnly && …`，收窄/空声明直接放行。
 */
test('a frozen explicit mode must still be declared today', () => {
    for (const declared of [[], null, ['on-request']]) {
        const refusal = pendingApprovalRefusal('full-access', declared);
        assert.match(refusal, /原消息的审批模式不受当前部署支持/,
            `declared=${JSON.stringify(declared)} must refuse a frozen full-access`);
        assert.match(refusal, /full-access/, 'and it names the frozen value');
    }
    assert.match(pendingApprovalRefusal('read-only', ['on-request']), /原消息的审批模式不受当前部署支持/);
    assert.match(pendingApprovalRefusal('read-only', []), /原消息的审批模式不受当前部署支持/);
    assert.match(pendingApprovalRefusal('on-request', ['full-access']), /原消息的审批模式不受当前部署支持/,
        'the container case is one instance of the rule, not the whole rule');
});

test('a frozen mode that is still declared can be re-sent unchanged', () => {
    for (const [frozen, declared] of [
        ['on-request', ['on-request']],
        ['on-request', ['on-request', 'read-only', 'full-access']],
        ['read-only', ['read-only']],
        ['full-access', ['full-access']],
    ]) {
        assert.equal(pendingApprovalRefusal(frozen, declared), null, `${frozen} in ${JSON.stringify(declared)}`);
    }
});

test('a frozen native default is not an extra mode and is not upgraded', () => {
    // null/undefined is "the CLI's own default": allowed wherever a mode list was declared,
    // refused only where the deployment requires an explicit mode to be sent at all.
    assert.equal(pendingApprovalRefusal(null, ['on-request']), null);
    assert.equal(pendingApprovalRefusal(undefined, ['on-request', 'read-only']), null);
    assert.equal(pendingApprovalRefusal(null, []), null, 'an empty declaration cannot invalidate "no mode chosen"');
    assert.match(pendingApprovalRefusal(null, ['full-access']), /只支持完全访问/,
        'the container still requires an explicit mode; null is not silently turned into full-access');
    assert.equal(pendingApprovalRefusal('', ['full-access']), pendingApprovalRefusal(null, ['full-access']),
        'an empty string is the same absence as null');
});
