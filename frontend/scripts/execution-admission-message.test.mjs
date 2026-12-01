import test from 'node:test';
import assert from 'node:assert/strict';
import {executionAdmissionMessage} from '../src/app/execution-admission-message.mjs';
import {catalogAdmissionMessage} from '../src/app/execution-admission-message.mjs';

test('a closed execution gate names the next operator actions', () => {
    const message = executionAdmissionMessage('EXECUTION_ADMISSION_BLOCKED');
    assert.match(message, /登记/);
    assert.match(message, /维护/);
    assert.match(message, /刷新/);
});

test('unrelated codes keep the existing error handling', () => {
    assert.equal(executionAdmissionMessage('INVALID_REQUEST'), null);
    assert.equal(executionAdmissionMessage('RUNTIME_UNAVAILABLE'), null);
});

test('catalog gives gate guidance only for a known blocked probe', () => {
    assert.match(catalogAdmissionMessage({state: 'FAILED', error: 'execution_admission_blocked'}), /登记/);
    assert.equal(catalogAdmissionMessage({state: 'FAILED', error: 'execution_admission_unavailable'}), null);
    assert.equal(catalogAdmissionMessage({state: 'READY', error: 'execution_admission_blocked'}), null);
    assert.equal(catalogAdmissionMessage(null), null);
});
