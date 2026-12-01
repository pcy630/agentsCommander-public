import test from 'node:test';
import assert from 'node:assert/strict';
import {executionRequestFields} from '../src/api/execution-request.mjs';

/**
 * 裁定 M2：能上路的字段只有四个，且 `""` 是真实 token 而不是"没选"。
 *
 * <p>这些用例在修复前会失败：旧 `submitMessage` 用 `if (execution.thoughtLevel)` 过滤，`""` 会被静默丢掉，
 * 于是"选择 Provider 默认"在网线上变成了"未指定"，而这两者在 DSH 里是不同的事实。
 */

test('an empty-string thought level travels as itself', () => {
    const fields = executionRequestFields({
        requestedModelId: 'route/alpha', thoughtLevel: '', approvalMode: null, selectionRevision: 4,
    });
    assert.ok(Object.hasOwn(fields, 'thoughtLevel'), 'the key must exist, not be dropped');
    assert.equal(fields.thoughtLevel, '');
    assert.equal(JSON.parse(JSON.stringify(fields)).thoughtLevel, '', 'and survive serialization exactly');
    assert.equal(fields.requestedModelId, 'route/alpha');
    assert.equal(fields.selectionRevision, 4);
});

test('a null or absent thought level is an absent key, not an empty string', () => {
    for (const value of [null, undefined]) {
        const fields = executionRequestFields({requestedModelId: 'route/alpha', thoughtLevel: value});
        assert.equal(Object.hasOwn(fields, 'thoughtLevel'), false, String(value));
        assert.equal(JSON.stringify(fields).includes('thoughtLevel'), false, String(value));
    }
});

test('other fields keep their own emptiness rules', () => {
    // A model id is never empty, so an empty one is "no model", not a token.
    assert.equal(Object.hasOwn(executionRequestFields({requestedModelId: ''}), 'requestedModelId'), false);
    // An empty approval mode is not a mode; the native default is the absence of the key.
    assert.equal(Object.hasOwn(executionRequestFields({approvalMode: ''}), 'approvalMode'), false);
    // 0 is a value, not a missing number.
    assert.equal(executionRequestFields({selectionRevision: 0}).selectionRevision, 0);
    assert.equal(Object.hasOwn(executionRequestFields({selectionRevision: null}), 'selectionRevision'), false);
});

test('the whole frozen body is reproduced exactly', () => {
    const frozen = {requestedModelId: 'route/alpha', thoughtLevel: '', approvalMode: 'on-request',
        selectionRevision: 7};
    assert.deepEqual(executionRequestFields(frozen), frozen);
    assert.deepEqual(executionRequestFields({}), {});
});
