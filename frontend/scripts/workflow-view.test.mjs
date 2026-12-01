import test from 'node:test';
import assert from 'node:assert/strict';
import {buildWorkflowViewModel} from '../src/app/workflow/workflow-view-model.ts';
import {validateWorkflowSchema} from '../src/api/workflow-runtime-validator.mjs';
import {snapshotForScenario, VIEW_SCENARIOS} from '../e2e/workflow-view.fixture.ts';

const scenario = id => {
    const found = VIEW_SCENARIOS.find(item => item.id === id);
    assert.ok(found, `missing scenario ${id}`);
    return found;
};
const view = id => buildWorkflowViewModel(scenario(id).input);
const factsOf = model => Object.fromEntries(model.facts.map(item => [item.key, item]));
const schemaValid = input => {
    const page = snapshotForScenario('execution');
    const map = {
        workflow: 'WORKFLOW', task: 'TASK', attempt: 'ATTEMPT', turn: 'TURN', binding: 'BINDING',
        profileSnapshot: 'PROFILE', workspace: 'WORKSPACE', delivery: 'DELIVERY', candidate: 'CANDIDATE',
        review: 'REVIEW', budget: 'BUDGET',
    };
    page.items = Object.entries(map).filter(([key]) => input[key])
        .map(([key, kind]) => ({kind, value: input[key]}));
    page.coverage = [...new Set(page.items.map(item => item.kind))];
    return validateWorkflowSchema('SnapshotPage', page).ok;
};

test('all known FE-11 scenario pages pass the frozen SnapshotPage runtime schema', () => {
    for (const item of VIEW_SCENARIOS) {
        const page = snapshotForScenario(item.id);
        const result = validateWorkflowSchema('SnapshotPage', page);
        assert.equal(result.ok, true, `${item.id}: ${JSON.stringify(result.errors.slice(0, 3))}`);
    }
});

test('D03 boundary execution keeps facts separate and does not infer actual start from EXECUTE/runId', () => {
    const model = view('execution');
    const facts = factsOf(model);
    assert.equal(facts.host.value, 'Host 已受理');
    assert.equal(facts.native.value, '暂无原生观察');
    assert.equal(facts.business.value, '等待任务接收回执');
    assert.equal(facts.execution.value, '执行轮已关联，实际开始待确认');
    assert.equal(model.hero.title, '执行轮已关联，实际开始待确认');
    assert.doesNotMatch(`${model.hero.title}${model.hero.detail}`, /正在实施|实际.*已开始|仍.*继续执行/);
    assert.match(facts.execution.detail, /Host 开始门尚缺/);
    assert.equal(model.modes, '轮末登记回执');
    assert.equal(model.queue.activeCount, 1);
});

test('native ACK and business receipt stay separate; runId does not prove implementation', () => {
    const model = view('tool-ack');
    const facts = factsOf(model);
    assert.equal(facts.native.value, '原生协议确认接收');
    assert.equal(facts.business.value, '任务接收已确认');
    assert.equal(facts.execution.value, '执行轮已关联，实际开始待确认');
    assert.equal(model.hero.title, '执行轮已关联，实际开始待确认');
    assert.match(model.hero.detail, /业务接收已确认/);
    assert.doesNotMatch(model.hero.detail, /本轮继续执行|实际.*已开始/);
});

test('business acceptance without a native observation does not invent an ACK', () => {
    const model = view('accepted-no-native');
    const facts = factsOf(model);
    assert.equal(facts.native.value, '暂无原生观察');
    assert.equal(facts.business.value, '任务接收已确认');
    assert.equal(facts.execution.value, '执行轮已关联，实际开始待确认');
    assert.doesNotMatch(facts.native.detail, /原生协议确认/);
});

test('all three acceptance modes stay confirmed with complete current identity joins', () => {
    const accepted = scenario('accepted-no-native').input;
    const deliveries = {
        TOOL_ACK: scenario('tool-ack').input.delivery,
        BOUNDARY_MANIFEST: accepted.delivery,
        RESTRICTED_TWO_TURN: scenario('restricted').input.delivery,
    };
    for (const [mode, delivery] of Object.entries(deliveries)) {
        const input = structuredClone(accepted);
        input.delivery = structuredClone(delivery);
        assert.equal(schemaValid(input), true, `${mode}: schema-valid`);
        const facts = factsOf(buildWorkflowViewModel(input));
        assert.equal(facts.business.value, '任务接收已确认', mode);
        assert.equal(facts.execution.value, '执行轮已关联，实际开始待确认', mode);
    }
});

test('incomplete current identity joins keep receipt applicability unconfirmed, not rejected', () => {
    const base = scenario('accepted-no-native').input;
    const cases = [
        ['missing workspace', input => { input.workspace = null; }],
        ['stale task.currentAttemptId', input => {
            input.task.currentAttemptId = '00000000-0000-4000-8000-000000000098';
        }],
        ['attempt binding id mismatch', input => {
            input.binding.bindingId = '00000000-0000-4000-8000-000000000097';
        }],
    ];
    for (const [label, mutate] of cases) {
        const input = structuredClone(base);
        mutate(input);
        assert.equal(schemaValid(input), true, `${label}: schema-valid`);
        const model = buildWorkflowViewModel(input);
        const business = factsOf(model).business;
        assert.equal(business.value, '回执适用性待核对', label);
        assert.notEqual(business.value, '任务接收已确认', label);
        assert.match(business.detail, /不认定为已确认/, label);
        assert.match(business.detail, /也不判定为拒绝/, label);
    }
});

test('conflicting attempt and delivery receipts keep acceptance unknown', () => {
    const input = structuredClone(scenario('accepted-no-native').input);
    input.attempt.acceptanceReceipt = {...input.delivery.acceptanceReceipt};
    assert.equal(schemaValid(input), true);
    assert.equal(factsOf(buildWorkflowViewModel(input)).business.value, '任务接收已确认');
    input.attempt.acceptanceReceipt.bindingGeneration = String(BigInt(input.binding.generation) + 1n);
    assert.equal(schemaValid(input), true);
    assert.equal(factsOf(buildWorkflowViewModel(input)).business.value, '回执适用性待核对');
});

test('RECEIVE without a verifiable hard gate never promises "not implemented"', () => {
    for (const id of ['receiving', 'restricted', 'restricted-no-gate']) {
        const model = view(id);
        const facts = factsOf(model);
        assert.equal(facts.execution.value, '接收核对中，实施情况待确认', id);
        assert.doesNotMatch(model.hero.title, /尚未实施/, id);
        assert.match(facts.execution.detail, /硬门|资格|实际开始/, id);
    }
});

test('three acceptance modes produce schema-valid scenarios without inventing qualification', () => {
    const modes = new Set(VIEW_SCENARIOS.map(item => item.input.delivery?.acceptanceMode).filter(Boolean));
    assert.deepEqual([...modes].sort(), ['BOUNDARY_MANIFEST', 'RESTRICTED_TWO_TURN', 'TOOL_ACK']);
    const restricted = view('restricted');
    assert.match(factsOf(restricted).execution.detail, /受限模式记录与证据引用已提供/);
    const missing = view('restricted-no-gate');
    assert.match(factsOf(missing).execution.detail, /缺少可核验资格/);
    assert.equal(missing.detail.profileSnapshot, null);
});

test('Host receipt alone waits for a Worker; no RUNNING/ACTIVE inference', () => {
    const model = view('waiting');
    const facts = factsOf(model);
    assert.equal(facts.host.value, 'Host 已受理');
    assert.equal(facts.execution.value, '实施事实未提供');
    assert.equal(model.hero.title, '等待Worker接任务');
    assert.equal(model.queue.activeCount, 0);
});

test('pending local submission keeps host acceptance unknown, not accepted or rejected', () => {
    const model = view('pending');
    const facts = factsOf(model);
    assert.equal(facts.host.value, '提交结果待确认');
    assert.match(facts.host.detail, /不自动重发/);
    assert.equal(model.hero.title, '等待Worker接任务');
});

test('ENDED takes precedence over a retained last EXECUTE turn but does not hide stop occupancy', () => {
    const model = view('ended');
    const facts = factsOf(model);
    assert.equal(facts.execution.value, '实施已结束');
    assert.equal(model.hero.title, '实施已结束；停止尚未确认');
    assert.match(model.hero.detail, /停止尚未确认/);
    assert.ok(model.attention.some(item => item.key === 'stop'));
    assert.match(model.nextOwner, /停止\/释放/);
    assert.doesNotMatch(model.hero.title, /正在实施|实际开始|继续执行/);
    assert.equal(model.detail.turn?.turnPurpose, 'EXECUTE');
});

test('a trusted workspace RELEASED fact clears the terminal stop warning', () => {
    const model = view('ended-released');
    assert.equal(model.hero.title, '实施已结束');
    assert.match(model.hero.detail, /工作区已释放/);
    assert.ok(!model.attention.some(item => item.key === 'stop'));
    assert.equal(model.nextOwner, 'Host 结果 / 交付门核对');
});

function cancelledExecution() {
    const input = structuredClone(scenario('ended-released').input);
    input.workflow.outcome = input.task.outcome = input.attempt.outcome = 'CANCELLED';
    input.task.lifecycle = 'ENDED';
    input.binding.conversationId = '00000000-0000-4000-8000-000000000103';
    input.attempt.resultId = null;
    input.candidate = null;
    input.executionRun = {runId: input.turn.runId, projectId: input.workflow.projectId,
        conversationId: input.binding.conversationId, state: 'ENDED', endReason: 'CANCELLED',
        nativeOutcome: 'stop_confirmed', stoppedAt: '2026-11-28T17:34:58.856881Z'};
    return input;
}

test('a matched Host stop confirms the current run independently of workspace release', () => {
    const input = cancelledExecution();
    input.workspace.state = 'OCCUPIED';
    const model = buildWorkflowViewModel(input);
    assert.equal(model.hero.title, '当前运行停止已确认');
    assert.match(model.hero.detail, /工作区释放仍待确认/);
    assert.equal(factsOf(model).execution.at, input.executionRun.stoppedAt);
    assert.equal(model.detail.stopConfirmedAt, input.executionRun.stoppedAt);
    assert.equal(model.nextOwner, 'Host 工作区释放核对');
    assert.doesNotMatch(model.hero.title, /所有|全部/);
});

test('natural completion and a later public cancellation observation remain separate facts', () => {
    const input = cancelledExecution();
    Object.assign(input.executionRun, {endReason: 'COMPLETED', nativeOutcome: null,
        endedAt: '2026-11-28T17:34:57.000Z', stoppedAt: '2026-11-28T17:34:58.000Z'});
    input.cancellationObservedAt = '2026-11-28T17:35:00.000Z';
    const model = buildWorkflowViewModel(input);
    assert.equal(model.hero.title, '运行自然完成；工作流已取消');
    assert.match(model.hero.detail, /确认退出，随后 Host 公开了取消生效状态/);
    assert.equal(model.detail.stopConfirmedAt, null);
    assert.equal(factsOf(model).result.value, '本次没有已登记成果');
    delete input.cancellationObservedAt;
    assert.match(buildWorkflowViewModel(input).hero.detail, /先后待核对/);
});

test('the ACK card only takes the attributed event time, independently of business acceptance', () => {
    const input = structuredClone(scenario('execution').input);
    input.delivery.nativeEvidence = 'NATIVE_ACK';
    input.delivery.observedAt = '2026-11-28T17:35:00.000Z';
    let model = buildWorkflowViewModel(input);
    assert.equal(factsOf(model).native.at, null);
    assert.match(factsOf(model).native.detail, /ACK 的时刻未提供/);
    input.nativeAckAt = '2026-11-28T17:34:30.000Z';
    model = buildWorkflowViewModel(input);
    assert.equal(factsOf(model).native.at, input.nativeAckAt);
    assert.match(factsOf(model).native.detail, /提供方回包时刻未知/);
});

test('workspace details share overview ownership without withholding the current run stop', () => {
    const input = cancelledExecution();
    input.workspace.bindingGeneration = '1';
    input.binding.generation = input.attempt.bindingGeneration = '2';
    const stale = buildWorkflowViewModel(input);
    assert.equal(stale.detail.workspace, null);
    assert.match(stale.hero.detail, /工作区释放仍待确认/);
    assert.equal(stale.detail.stopConfirmedAt, input.executionRun.stoppedAt);

    input.workspace.bindingGeneration = '2';
    const released = buildWorkflowViewModel(input);
    assert.equal(released.detail.workspace.state, 'RELEASED');
    assert.match(released.hero.detail, /工作区已释放/);
    assert.equal(released.detail.stopConfirmedAt, stale.detail.stopConfirmedAt);
});

test('an old workspace stop warning does not become current execution state', () => {
    const input = structuredClone(scenario('execution').input);
    input.workspace.state = 'STOP_UNCONFIRMED';
    input.workspace.bindingGeneration = '0';
    const model = buildWorkflowViewModel(input);
    assert.equal(model.detail.workspace, null);
    assert.equal(model.hero.title, '执行轮已关联，实际开始待确认');
});

test('a cancelled task with release and zero activity still requires valid, related stop evidence', () => {
    const invalid = [
        input => { input.executionRun = null; },
        input => { input.executionRun.state = 'RUNNING'; },
        input => { input.executionRun.endReason = 'COMPLETED'; },
        input => { input.executionRun.nativeOutcome = null; },
        input => { input.executionRun.stoppedAt = null; },
        input => { input.executionRun.stoppedAt = 'unreadable'; },
        input => { input.executionRun.runId = 'another-run'; },
        input => { input.executionRun.projectId = 'another-project'; },
        input => { input.executionRun.conversationId = 'another-conversation'; },
        input => { input.turn.attemptId = 'another-attempt'; },
    ];
    for (const mutate of invalid) {
        const input = cancelledExecution();
        mutate(input);
        const model = buildWorkflowViewModel(input);
        assert.match(model.hero.title, /停止尚未确认/);
        assert.match(model.hero.detail, /工作区已释放/);
        assert.equal(model.detail.stopConfirmedAt, null);
    }
});

test('terminal failed task keeps Workflow phase, business rejection, QA, and delivery distinct', () => {
    const input = structuredClone(scenario('ended-released').input);
    input.workflow = {...input.workflow, lifecycle: 'ACTIVE', phase: 'VALIDATION', outcome: null,
        blockers: [{kind: 'INDEPENDENT_QA_REQUIRED', owner: 'QA', scope: 'WORKFLOW', reference: input.workflow.workflowId}]};
    input.task = {...input.task, lifecycle: 'ENDED', outcome: 'FAILED'};
    input.attempt = {...input.attempt, outcome: 'FAILED', resultId: null, acceptanceReceipt: null};
    input.candidate = null;
    input.binding.conversationId = '00000000-0000-4000-8000-000000000101';
    input.delivery = {...input.delivery, businessAcceptance: 'REJECTED', acceptanceReceipt: null};
    assert.equal(schemaValid(input), true);

    const unknown = buildWorkflowViewModel(input);
    const facts = factsOf(unknown);
    assert.equal(unknown.hero.title, '本次任务失败');
    assert.match(unknown.hero.detail, /执行是否启动及失败原因待核对.*本次没有可交付成果/);
    assert.equal(unknown.header.phase, '验收');
    assert.equal(unknown.nextOwner, '本次任务责任人未提供');
    assert.equal(facts.business.value, '业务接收已拒绝');
    assert.equal(facts.qa.value, '独立验收未提供');
    assert.equal(facts.delivery.value, '交付门未提供');

    input.executionRun = {runId: input.turn.runId, projectId: input.workflow.projectId,
        conversationId: input.binding.conversationId, state: 'ENDED', endReason: 'COMPLETED'};
    const completed = buildWorkflowViewModel(input);
    assert.equal(completed.hero.title, '执行已完成；本次任务失败');
    assert.match(completed.hero.detail, /业务接收已拒绝。.*没有可交付成果/);
    assert.equal(factsOf(completed).execution.value, '执行已完成');
    assert.match(factsOf(completed).business.detail, /业务拒收原因未提供/);
    assert.equal(completed.detail.executionCompleted, true);
    input.executionRun.conversationId = '00000000-0000-4000-8000-000000000102';
    assert.equal(buildWorkflowViewModel(input).detail.executionCompleted, false);

    input.executionRun = {runId: input.turn.runId, projectId: input.workflow.projectId,
        conversationId: input.binding.conversationId, state: 'ENDED', endReason: 'UNSUPPORTED',
        nativeOutcome: 'execution_configuration_not_supported', startedAt: '2026-11-28T16:11:32Z'};
    const confirmed = buildWorkflowViewModel(input);
    assert.match(confirmed.hero.detail, /执行未启动：执行配置不受支持/);
    assert.equal(confirmed.detail.startRejected, true);
    assert.equal(factsOf(confirmed).business.value, facts.business.value);

    input.executionRun.conversationId = '00000000-0000-4000-8000-000000000102';
    assert.equal(buildWorkflowViewModel(input).detail.startRejected, false);
});

test('RELEASED from another attempt cannot clear the current stop warning', () => {
    const model = view('ended-foreign-released');
    assert.equal(model.hero.title, '实施已结束；停止尚未确认');
    assert.match(model.hero.detail, /没有可信的工作区释放事实/);
    assert.ok(model.attention.some(item => item.key === 'stop'));
    assert.match(model.nextOwner, /停止\/释放/);
});

test('missing workspace is not treated as released', () => {
    const model = view('ended-unknown-workspace');
    assert.equal(model.hero.title, '实施已结束；停止尚未确认');
    assert.match(model.hero.detail, /没有可信的工作区释放事实/);
    assert.ok(model.attention.some(item => item.key === 'stop'));
    assert.match(model.nextOwner, /停止\/释放/);
});

test('a stale turn is not treated as the current implementation round', () => {
    const model = view('stale-turn');
    const facts = factsOf(model);
    assert.equal(facts.execution.value, '当前轮身份待核对');
    assert.equal(model.hero.title, '当前轮身份待核对');
    assert.doesNotMatch(`${model.hero.title}${model.hero.detail}`, /正在实施|实际开始/);
});

test('current r5 QA stays pending while r4 PASS is only history', () => {
    const model = view('qa');
    const facts = factsOf(model);
    assert.equal(facts.result.value, '结果已提交');
    assert.equal(facts.qa.value, '待独立验收');
    assert.match(facts.qa.detail, /历史记录：r4 ACCEPTED/);
    assert.notEqual(model.hero.title, '此任务已验收');
    assert.equal(model.hero.title, '实施已结束；停止尚未确认');
    assert.equal(model.detail.review?.candidateRevision, '5');
    assert.equal(model.detail.historicalReview?.candidateRevision, '4');
    assert.equal(model.detail.reviewBinding.status, 'CURRENT_MATCH');
    assert.ok(model.detail.reviewBinding.gaps.includes('冻结 Review 未提供 sourceRevision/inputDigest 的独立绑定'));
    assert.ok(model.attention.some(item => item.key === 'qa'));
});

test('a late r4 Review in the current slot cannot sign off r5', () => {
    const model = view('qa-late-r4');
    const facts = factsOf(model);
    assert.notEqual(facts.qa.value, '此任务已验收');
    assert.equal(facts.qa.value, '验收记录待核对');
    assert.equal(model.detail.reviewBinding.status, 'MISMATCH');
    assert.match(model.detail.reviewBinding.note, /candidateRevision 不一致/);
});

test('a current-slot review with an environment mismatch cannot sign off r5', () => {
    const model = view('qa-environment');
    const facts = factsOf(model);
    assert.equal(facts.qa.value, '验收记录待核对');
    assert.equal(model.detail.reviewBinding.status, 'MISMATCH');
    assert.match(model.detail.reviewBinding.note, /environmentDigest 不一致/);
});

test('a fully associated review still does not self-sign the missing source/input binding', () => {
    const model = view('qa-accepted');
    const facts = factsOf(model);
    assert.equal(model.detail.reviewBinding.status, 'CURRENT_MATCH');
    assert.equal(facts.qa.value, '当前验收记录已关联，依据待核对');
    assert.notEqual(facts.qa.value, '此任务已验收');
    assert.match(facts.qa.detail, /sourceRevision\/inputDigest/);
});

test('paused dispatch still reports active execution and never says all stopped', () => {
    const model = view('paused');
    assert.equal(model.hero.title, '已暂停新派发，仍有 2 项执行');
    assert.match(model.hero.detail, /暂停新派发不影响这些执行/);
    assert.equal(model.queue.activeCount, 2);
    assert.ok(model.attention.some(item => item.key === 'paused'));
});

test('CANCELLING is a cancellation fact; plain STOPPING remains generic', () => {
    const cancelled = view('stop');
    const cancelledFacts = factsOf(cancelled);
    assert.equal(cancelledFacts.execution.value, '停止尚未确认');
    assert.equal(cancelled.hero.title, '取消已受理，停止尚未确认');
    assert.match(cancelled.hero.detail, /CANCELLING/);
    assert.equal(cancelled.queue.activeCount, 1);
    assert.ok(cancelled.attention.some(item => item.key === 'stop'));

    const plain = buildWorkflowViewModel({...scenario('stop').input,
        workflow: {...scenario('stop').input.workflow, lifecycle: 'ACTIVE'}});
    assert.equal(plain.hero.title, '停止尚未确认，仍可能占用');
    assert.doesNotMatch(`${plain.hero.title}${plain.hero.detail}`, /取消已受理/);
    assert.equal(factsOf(plain).execution.value, '停止尚未确认');
});

test('unknown native delivery is shown beside the associated execution fact, not as implementation', () => {
    const model = view('unknown-delivery');
    const facts = factsOf(model);
    assert.equal(facts.execution.value, '执行轮已关联，实际开始待确认');
    assert.equal(facts.native.value, '投递待核对');
    assert.match(model.hero.detail, /交接投递待核对/);
    assert.ok(model.attention.some(item => item.key === 'native'));
});

test('missing Workflow entity keeps activeCount unknown, not zero', () => {
    const model = view('incomplete');
    assert.equal(model.queue.activeCount, null);
    assert.equal(model.queue.label, '活动数未知');
    assert.equal(model.hero.title, '状态尚未加载完整');
    assert.match(model.queue.detail, /不是 0/);
});

test('unknown entity is preserved only in detail and called out, not turned into a fact', () => {
    const model = view('qa');
    assert.equal(model.detail.unknownEntities.length, 1);
    assert.equal(model.detail.unknownEntities[0].kind, 'FUTURE_ENTITY');
    assert.ok(model.attention.some(item => item.key === 'unknown'));
    assert.ok(model.facts.every(item => !item.value.includes('FUTURE_ENTITY')));
});

test('disabled Host actions stay read-only facts with their reason', () => {
    const model = view('execution');
    const actions = model.detail.allowedActions;
    assert.ok(actions.length > 0);
    assert.ok(actions.some(({action}) => action.enabled === false
        && action.reasonCode === 'CAPABILITY_UNVERIFIED'));
});

test('missing candidate/QA/budget fields are not converted to green or zero', () => {
    const model = view('execution');
    assert.equal(model.detail.budget?.knownCost, null);
    assert.equal(model.facts.find(item => item.key === 'result').value, '结果提交未提供');
    assert.equal(model.facts.find(item => item.key === 'delivery').value, '交付门未提供');
    assert.ok(!model.hero.title.includes('已验收'));
});
