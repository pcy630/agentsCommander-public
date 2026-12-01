import test from 'node:test';
import assert from 'node:assert/strict';
import {lockedRuns, recordStop, refuseStop, releaseEnded, unacceptedStop} from '../src/app/stop-attempts.mjs';

/**
 * 本地停止事实：按 run 记录、每次尝试有身份。
 *
 * <p>这里只验证纯函数；真实 `stop`/`answer` 消费者在 `conversation-concurrency.test.mjs` 的 Q-6…Q-11。
 */

test('recordStop keeps one fact per run', () => {
    const first = recordStop({}, 'rA', 1);
    const second = recordStop(first, 'rB', 2);
    assert.deepEqual(second, {rA: {attempt: 1}, rB: {attempt: 2}});
    assert.deepEqual(first, {rA: {attempt: 1}}, '不就地改旧表');
    assert.deepEqual(lockedRuns(second).sort(), ['rA', 'rB']);
});

test('a refusal removes only the attempt it belongs to', () => {
    const records = {rA: {attempt: 2}, rB: {attempt: 1}};
    assert.deepEqual(refuseStop(records, 'rA', 2), {rB: {attempt: 1}}, '自己的尝试可以撤回');
    assert.equal(refuseStop(records, 'rA', 1), records, '旧回执不能删同一 run 更新的尝试');
    assert.equal(refuseStop(records, 'rZ', 1), records, '不存在的 run 不变');
});

test('only ENDED rows are reclaimed; STOPPING/WAITING stay locked', () => {
    const records = {rA: {attempt: 1}, rB: {attempt: 1}};
    assert.equal(releaseEnded(records, [{runId: 'rA', state: 'STOPPING'}, {runId: 'rB', state: 'WAITING'}]), records,
        '停止中/等待中不是结束');
    assert.deepEqual(releaseEnded(records, [{runId: 'rA', state: 'ENDED'}, {runId: 'rB', state: 'WAITING'}]),
        {rB: {attempt: 1}}, '只回收 ENDED 的那个 run');
    assert.equal(releaseEnded({}, [{runId: 'rA', state: 'ENDED'}]) instanceof Object, true);
    assert.deepEqual(releaseEnded({}, [{runId: 'rA', state: 'ENDED'}]), {}, '没有记录时保持空表');
});

test('a stop is only proven unaccepted by 401/403', () => {
    assert.equal(unacceptedStop({status: 401}), true);
    assert.equal(unacceptedStop({status: 403}), true);
    // Everything else says nothing about whether this run is stopping.
    for (const cause of [{status: 409}, {status: 404}, {status: 408}, {status: 500}, {status: 502},
        new TypeError('Failed to fetch'), null, undefined, {status: '403'}]) {
        assert.equal(unacceptedStop(cause), false, String(cause));
    }
});
