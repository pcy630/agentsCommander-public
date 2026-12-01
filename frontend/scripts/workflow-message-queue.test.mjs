import test from 'node:test';
import assert from 'node:assert/strict';
import {workflowMessageQueue} from '../src/app/workflow/workflow-message-queue.ts';
import {deliveries, receipt, WORKFLOW_IDS} from '../e2e/workflow.fixture.ts';

const {hostId, projectId, workflowId} = WORKFLOW_IDS;
const scope = {hostId, projectId, workflowId};
const queued = {...deliveries.claimed, queueState: 'QUEUED', dispatchPhase: 'NOT_CLAIMED',
    dispatchId: null, targetTurnId: null, actualPath: null, fallbackReason: null};
const budget = {...queued, fallbackReason: 'BUDGET_EXHAUSTED'};
const messageReceipt = {state: 'PERSISTED', receipt: {...receipt, commandType: 'POST_MESSAGE',
    queueItemId: queued.queueItemId, messageId: queued.messageId}};
const statuses = (deliveries, submission) => workflowMessageQueue(scope, deliveries, submission)
    .map(row => [row.status, row.detail]);

test('a known POST receipt identifies the message, never the queue state', () => {
    assert.deepEqual(statuses([], messageReceipt), [['消息投递状态待核对', null]]);
    assert.deepEqual(statuses([], {...messageReceipt, receipt: {...messageReceipt.receipt, workflowId: projectId}}), []);
    assert.deepEqual(statuses([], {state: 'UNKNOWN', commandId: messageReceipt.receipt.commandId}), []);
});

test('a cancellation receipt leaves queue state to the slot projection', () => {
    const cancelled = {state: 'PERSISTED', receipt: {...receipt, commandType: 'CANCEL_WORKFLOW'}};
    assert.deepEqual(statuses([queued], cancelled), [['消息排队中', 'Host 未提供可识别的等待原因。']]);
    assert.deepEqual(statuses([budget], cancelled), [['消息排队中', 'Host 当前额度不足，等待派发。']]);
    assert.deepEqual(statuses([{...queued, queueState: 'EXPIRED', fallbackReason: 'WORKFLOW_CANCELLED',
        businessAcceptance: 'REJECTED'}], cancelled),
        [['未领取的消息已失效', 'Host 已因工作流取消结算此消息。']]);
    assert.deepEqual(statuses([{...queued, queueState: 'WITHDRAWN'}], cancelled), [['未领取的消息已撤回', null]]);
});

test('contradictory dispatch and reason facts do not appear as waiting or terminal', () => {
    for (const contradiction of [
        {...budget, targetTurnId: deliveries.claimed.targetTurnId},
        {...budget, nativeEvidence: 'NATIVE_ACK'},
        {...budget, dispatchPhase: 'CLAIMED'},
        {...budget, queueState: 'EXPIRED'},
        {...budget, businessAcceptance: 'REJECTED'},
        {...queued, queueState: 'EXPIRED', businessAcceptance: 'ACCEPTED'},
        {...queued, fallbackReason: 'WORKFLOW_CANCELLED'},
    ]) assert.deepEqual(statuses([contradiction]), [['消息投递状态待核对', null]]);
});

test('different messages, foreign scope and conflicting receipt identity stay isolated', () => {
    const other = {...queued, queueItemId: 'other-slot', messageId: 'other-message', logicalMessageId: 'other-logical'};
    assert.deepEqual(statuses([budget, other, {...budget, queueItemId: 'foreign-slot', workflowId: projectId}],
        messageReceipt), [['消息排队中', 'Host 当前额度不足，等待派发。'], ['消息排队中', 'Host 未提供可识别的等待原因。']]);
    assert.deepEqual(statuses([{...budget, messageId: other.messageId}], messageReceipt), [['消息投递状态待核对', null]]);
    assert.deepEqual(statuses([budget, {...other, messageId: budget.messageId}], messageReceipt),
        [['消息投递状态待核对', null]]);
});

test('a claimed delivery continues on the task handoff path even with a known receipt', () => {
    assert.deepEqual(statuses([deliveries.claimed], messageReceipt), []);
});
