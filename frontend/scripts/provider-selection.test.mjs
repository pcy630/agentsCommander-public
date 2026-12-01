import test from 'node:test';
import assert from 'node:assert/strict';
import {initialProviderId, providerUnavailableReason} from '../src/app/provider-selection.mjs';

const provider = providerId => ({providerId, displayName: providerId, protocol: 'test',
    executable: 'true', supportedApprovalModes: []});

test('a valid project default is preselected even when several providers are supported', () => {
    assert.equal(initialProviderId([provider('acp'), provider('codex')], 'codex'), 'codex');
});

test('a project with no default and one supported provider starts on that provider', () => {
    assert.equal(initialProviderId([provider('codex')], null), 'codex');
});

test('a default that is no longer registered falls back to the only supported provider', () => {
    assert.equal(initialProviderId([provider('codex')], 'removed'), 'codex');
});

test('several providers and no default is a choice the user must make', () => {
    assert.equal(initialProviderId([provider('acp'), provider('codex')], null), null);
});

test('several providers and an unregistered default is also an explicit choice', () => {
    assert.equal(initialProviderId([provider('acp'), provider('codex')], 'removed'), null);
});

test('no supported provider means nothing can be preselected', () => {
    assert.equal(initialProviderId([], null), null);
    assert.equal(initialProviderId(undefined, 'codex'), null);
});

/**
 * 裁定 D7：会话的执行器已从注册表移除时，页面必须说不可用并阻止新发送/配置提交，
 * 不能让「Provider 缺失」自动变成某种默认权限。
 */
test('a conversation whose provider left the registry is explicitly unusable', () => {
    const reason = providerUnavailableReason('dsh', [provider('codex'), provider('codebuddy')]);
    assert.match(reason, /dsh/, 'the answer names the missing provider id, not a generic failure');
    assert.match(reason, /不在|不可用/, 'and it says the executor is no longer available');
});

test('a registered provider is available whatever else is registered', () => {
    for (const id of ['codex', 'codebuddy', 'dsh']) {
        assert.equal(providerUnavailableReason(id, [provider(id), provider('other')]), null);
    }
});

test('an empty registry leaves every conversation unusable', () => {
    assert.match(providerUnavailableReason('codex', []), /不在|不可用/);
    assert.match(providerUnavailableReason('codex', undefined), /不在|不可用/);
});

test('a conversation without a provider is not judged by this rule', () => {
    assert.equal(providerUnavailableReason(null, [provider('codex')]), null);
    assert.equal(providerUnavailableReason('', [provider('codex')]), null);
    assert.equal(providerUnavailableReason(undefined, []), null);
});
