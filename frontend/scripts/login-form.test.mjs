import test from 'node:test';
import assert from 'node:assert/strict';
import {verificationField, toggleRecovery, submitLabel} from '../src/app/login-form.mjs';

test('TOTP mode caps the field at six digits and asks for a numeric keyboard', () => {
    const field = verificationField(false);
    assert.equal(field.maxLength, 6);
    assert.equal(field.inputMode, 'numeric');
    assert.equal(field.label, 'TOTP 验证码');
    assert.equal(field.ariaLabel, 'TOTP 验证码');
    assert.equal(field.autoComplete, 'one-time-code');
});

test('recovery mode widens the field and accepts text', () => {
    const field = verificationField(true);
    assert.equal(field.maxLength, 128);
    assert.equal(field.inputMode, 'text');
    assert.equal(field.label, '恢复码');
    assert.equal(field.ariaLabel, '恢复码');
});

test('switching into recovery drops the typed TOTP', () => {
    assert.deepEqual(toggleRecovery({recovery: false, code: '123456'}, true), {recovery: true, code: ''});
});

test('switching back out of recovery drops the typed recovery code', () => {
    assert.deepEqual(toggleRecovery({recovery: true, code: 'abc-def-ghi'}, false), {recovery: false, code: ''});
});

test('re-checking the current mode is still a cleared code', () => {
    assert.deepEqual(toggleRecovery({recovery: true, code: 'leftover'}, true), {recovery: true, code: ''});
});

test('the submit label reports progress while a login is in flight', () => {
    assert.equal(submitLabel(true), '正在登录…');
    assert.equal(submitLabel(false), '登录');
});
