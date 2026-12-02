import {expect, test, type Page} from '@playwright/test';
import type {components, operations} from '../src/api/generated/contracts';
import {isTrustedWorkflowError, workflowCommandDigestSync} from '../src/api/workflow';
import {capabilities, conflictError, deliveries, eventPage, receipt, WORKFLOW_IDS, workflowEvent} from './workflow.fixture';
import {attemptBase, executeTurn, snapshotForScenario} from './workflow-view.fixture';

type S = components['schemas'];
const {hostId, projectId, workflowId} = WORKFLOW_IDS;
const path = `/projects/${projectId}/workflows/${workflowId}`;
const otherId = '00000000-0000-4000-8000-000000000091';
const archivedSlot = {
    ...deliveries.claimed,
    dispatchId: null, queueState: 'QUEUED', actualPath: null, targetTurnId: null,
    fallbackReason: null, evidenceRef: null, observedAt: null, dispatchPhase: 'NOT_CLAIMED',
} satisfies S['Delivery'];
const budgetSlot = {...archivedSlot, queueRevision: '2', fallbackReason: 'BUDGET_EXHAUSTED'};
const expiredSlot = {...archivedSlot, queueRevision: '3', queueState: 'EXPIRED',
    fallbackReason: 'WORKFLOW_CANCELLED', businessAcceptance: 'REJECTED'} satisfies S['Delivery'];
const queue = (page: Page) => page.getByRole('region', {name: '工作流消息队列'});
const row = (page: Page, id = archivedSlot.messageId) => queue(page).locator(`[data-message-id="${id}"]`);

const commandFailures = {
    capacity: {status: 429, code: 'RATE_LIMITED', reasonCode: 'QUEUE_FULL', retryable: true},
    conflict: {status: 409, code: 'STATE_CONFLICT', reasonCode: 'STATE_CONFLICT', retryable: false},
    storage: {status: 503, code: 'RUNTIME_UNAVAILABLE', reasonCode: 'STORAGE_UNAVAILABLE', retryable: true},
} as const;
type CommandFailure = keyof typeof commandFailures;
const capacityRetryAfter = 5 satisfies NonNullable<operations['submitWorkflowCommand']['responses'][429]['headers']['Retry-After']>;

test.use({viewport: {width: 320, height: 800}});

function noMessageHistory(extra?: S['SnapshotEntity']) {
    const {items} = snapshotForScenario('execution');
    const workflow = items.find(item => item.kind === 'WORKFLOW')!.value;
    const task = items.find(item => item.kind === 'TASK')!.value;
    const binding = items.find(item => item.kind === 'BINDING')!.value;
    const entities: S['SnapshotEntity'][] = [
        {kind: 'WORKFLOW', value: {...workflow, lifecycle: 'DRAFT', phase: 'PREPARATION', entityRevision: '0', activeCount: 0}},
        {kind: 'BINDING', value: binding},
        {kind: 'TASK', value: {...task, lifecycle: 'READY', entityRevision: '0'}},
        {kind: 'ATTEMPT', value: {...attemptBase, lifecycle: 'CREATED', entityRevision: '0', currentTurnId: null}},
        ...(extra ? [extra] : []),
        {kind: 'WORKFLOW', value: {...workflow, lifecycle: 'CANCELLING', entityRevision: '2', activeCount: 0}},
        {kind: 'TASK', value: {...task, lifecycle: 'ENDED', outcome: 'CANCELLED'}},
        {kind: 'ATTEMPT', value: {...attemptBase, lifecycle: 'ENDED', outcome: 'CANCELLED', currentTurnId: null}},
        {kind: 'WORKFLOW', value: {...workflow, lifecycle: 'ENDED', outcome: 'CANCELLED', entityRevision: '3', activeCount: 0}},
    ];
    return entities.map((entity, index): S['WorkflowEvent'] => ({...workflowEvent, entity,
        workflowSeq: String(index + 1), eventId: `00000000-0000-4000-8000-${String(index + 200).padStart(12, '0')}`}));
}

async function host(page: Page, initial: S['SnapshotEntity'][], {withoutWorkflow = false, lost = false,
    cancelled = false, ran = false, failure = null as CommandFailure | null, receiptReadFailure = false,
    history = 'absent' as 'absent' | 'complete' | 'gap' | 'older' | 'newer' | 'wrong' | 'admitted' | 'message'} = {}) {
    const base = snapshotForScenario('execution');
    const original = noMessageHistory(history === 'admitted' ? {kind: 'TURN', value: executeTurn}
        : history === 'message' ? {kind: 'DELIVERY', value: archivedSlot} : undefined);
    const watermark = history === 'absent' ? 1 : original.length;
    const eventsFromOrigin = original.flatMap((entry, index) => {
        if (history === 'gap' && index === 1 || history === 'older' && index === original.length - 1) return [];
        if (history === 'wrong' && index === 1) return [{...entry, workflowId: otherId}];
        return [entry];
    });
    if (history === 'newer') eventsFromOrigin.push({...original[0], workflowSeq: String(watermark + 1),
        eventId: '00000000-0000-4000-8000-000000000299'});
    let state = [...initial];
    let changes: S['WorkflowEvent'][] = [];
    let stored: S['WorkflowCommandReceipt'] | undefined;
    let reject = failure;
    const posts: S['Command'][] = [];
    const lookups: string[] = [];
    const fail = (reason: CommandFailure) => {
        const {status, ...fields} = commandFailures[reason];
        const json = {...conflictError, ...fields, message: fields.reasonCode, currentEntityRevision: null,
            currentFacts: null, allowedActions: [], requestId: null} satisfies S['WorkflowError'];
        expect(isTrustedWorkflowError(json), `fixture must match the WorkflowError schema for HTTP ${status}`).toBe(true);
        const retryAfter = reason === 'capacity' ? capacityRetryAfter : reason === 'storage' ? 5 : null;
        return {status, json, ...(retryAfter ? {headers: {'Retry-After': String(retryAfter)}} : {})};
    };
    await page.route('**/api/**', async route => {
        const request = route.request();
        const url = new URL(request.url());
        const id = url.pathname.includes(otherId) ? otherId : workflowId;
        const endpoint = `/api/projects/${projectId}/workflows/${id}`;
        if (url.pathname === '/api/auth/session') return route.fulfill({json: {authenticated: true,
            actorId: 'test', csrfToken: 'test', expiresAt: '2099-01-01T00:00:00Z'}});
        if (url.pathname === '/api/setup/result') return route.fulfill({status:401, json:{code:'UNAUTHENTICATED'}});
        if (url.pathname === '/api/workflow-capabilities') return route.fulfill({json: {schemaVersion: 1,
            hostId, supportedProtocolVersions: [1], capabilities: [{...capabilities.qualified, name: 'WORKFLOW_COMMAND_WRITE'}]}});
        if (ran && url.pathname === `/api/runs/${executeTurn.runId}`) {
            return route.fulfill({json: {runId: executeTurn.runId, projectId, conversationId: otherId, state: 'ENDED',
                endReason: 'CANCELLED', nativeOutcome: 'stop_confirmed', stoppedAt: '2026-11-29T00:00:00Z'}});
        }
        if (url.pathname === `/api/projects/${projectId}/workflows`) return route.fulfill({
            json: {items: [workflowId, otherId].map(workflowId => ({workflowId,
                title: workflowId === otherId ? '另一个工作流' : '工作流', lifecycle: 'ACTIVE',
                pinned: false, createdAt: '2026-11-30T00:00:00Z'}))},
        });
        if (url.pathname === endpoint + '/snapshot') {
            const items = id === otherId ? [] : [
                ...base.items.flatMap((entity): S['SnapshotEntity'][] => {
                    if ((entity.kind === 'TURN' && !ran) || entity.kind === 'DELIVERY'
                        || (cancelled && entity.kind === 'WORKSPACE')) return [];
                    if (entity.kind === 'ATTEMPT') return [{kind: 'ATTEMPT', value: cancelled
                        ? {...attemptBase, lifecycle: 'ENDED', outcome: 'CANCELLED',
                            currentTurnId: ran ? attemptBase.currentTurnId : null}
                        : {...attemptBase, currentTurnId: null}}];
                    if (cancelled && entity.kind === 'TASK') return [{...entity,
                        value: {...entity.value, lifecycle: 'ENDED', outcome: 'CANCELLED'}}];
                    if (ran && entity.kind === 'BINDING') return [{...entity, value: {...entity.value, conversationId: otherId}}];
                    if (entity.kind === 'WORKFLOW') return withoutWorkflow ? [] : [{kind: 'WORKFLOW',
                        value: {...entity.value, activeCount: 0, ...(cancelled ? {lifecycle: 'ENDED', outcome: 'CANCELLED', entityRevision: '3'} : {}),
                            allowedActions: cancelled ? [] : (['POST_MESSAGE', 'CANCEL_WORKFLOW'] as const)
                            .map(action => ({action, enabled: true, reasonCode: null,
                                expectedEntityRevision: entity.value.entityRevision}))}}];
                    return [entity];
                }),
                ...state,
            ];
            return route.fulfill({json: {...base, workflowId: id, appliedWorkflowSeq: id === otherId ? '0' : String(watermark + changes.length), items}});
        }
        if (url.pathname === endpoint + '/events') {
            const after = url.searchParams.get('afterSeq') ?? '0';
            if (id === workflowId && history !== 'absent' && (after === '0' || url.searchParams.has('cursor'))) {
                const next = url.searchParams.has('cursor');
                // The positive path verifies a cursor continuation as well as the initial page.
                const paged = history === 'complete';
                return route.fulfill({json: {...eventPage, afterSeq: next ? '4' : '0',
                    events: paged ? next ? eventsFromOrigin.slice(4) : eventsFromOrigin.slice(0, 4) : eventsFromOrigin,
                    complete: !paged || next, nextCursor: paged && !next ? 'history-continuation' : null}});
            }
            return route.fulfill({json: {...eventPage, workflowId: id, afterSeq: after,
                events: id === otherId ? [] : changes.filter(event => Number(event.workflowSeq) > Number(after))}});
        }
        if (url.pathname === endpoint + '/commands' && request.method() === 'POST') {
            const command: S['Command'] = request.postDataJSON();
            posts.push(command);
            const isMessage = command.type === 'POST_MESSAGE';
            const payloadDigest = workflowCommandDigestSync(command);
            if (stored?.commandId === command.commandId && stored.payloadDigest === payloadDigest) {
                return route.fulfill({status: 202, json: stored});
            }
            if (isMessage && reject) return route.fulfill(fail(reject));
            stored = {...receipt, commandId: command.commandId, commandType: command.type,
                payloadDigest, workflowSeq: String(1 + changes.length),
                messageId: isMessage ? archivedSlot.messageId : null, queueItemId: isMessage ? archivedSlot.queueItemId : null,
                receiptUrl: endpoint + '/commands/' + command.commandId};
            return lost && isMessage ? route.abort() : route.fulfill({status: 202, json: stored});
        }
        if (request.method() === 'GET' && url.pathname.startsWith(endpoint + '/commands/')) {
            lookups.push(url.pathname.slice((endpoint + '/commands/').length));
            if (receiptReadFailure) return route.fulfill(fail('storage'));
            if (stored && url.pathname === stored.receiptUrl) return route.fulfill({json: stored});
            return route.fulfill({status: 404, json: {...conflictError, code: 'NOT_FOUND', reasonCode: 'NOT_FOUND',
                currentEntityRevision: null, currentFacts: null, allowedActions: []}});
        }
        return route.fulfill({status: 404, json: {code: 'NOT_FOUND'}});
    });
    return {posts, lookups, setFailure(value: CommandFailure | null) { reject = value; }, publish(delivery: S['Delivery']) {
        const entity = {kind: 'DELIVERY', value: delivery} as const;
        changes.push({...workflowEvent, eventId: `00000000-0000-4000-8000-${String(100 + changes.length).padStart(12, '0')}`,
            workflowSeq: String(2 + changes.length), entity});
        state = [...state.filter(value => value.kind !== 'DELIVERY' || value.value.queueItemId !== delivery.queueItemId), entity];
    }};
}

test('unclaimed terminal cancellation with complete evidence needs no run stop', async ({page}) => {
    await host(page, [{kind: 'DELIVERY', value: expiredSlot}], {cancelled: true});
    await page.goto(path);
    await expect(page.locator('.wf-hero')).toContainText('工作流已取消；执行未启动');
    await expect(page.locator('[data-fact="execution"]')).toContainText('无需停止运行');
    await expect(page.getByRole('region', {name: '工作流', exact: true})).not.toContainText('停止尚未确认');
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(320);
});

test('zero active count alone leaves cancellation stop unconfirmed', async ({page}) => {
    await host(page, [], {cancelled: true});
    await page.goto(path);
    await expect(page.locator('.wf-hero')).toContainText('停止尚未确认');
    await expect(page.locator('.wf-hero')).not.toContainText('无需停止运行');
});

test('complete no-message cancellation history verifies no start at the displayed watermark', async ({page}) => {
    await host(page, [], {cancelled: true, history: 'complete'});
    await page.goto(path);
    await expect(page.locator('.wf-hero')).toContainText('工作流已取消；执行未启动');
    await expect(page.locator('[data-fact="execution"]')).toContainText('无需停止运行');
});

for (const history of ['gap', 'older', 'newer', 'wrong', 'admitted', 'message'] as const) {
    test(`cancellation with ${history} history keeps stop unconfirmed`, async ({page}) => {
        await host(page, [], {cancelled: true, history});
        const fromOrigin = page.waitForResponse(response => response.url().endsWith('/events?afterSeq=0'));
        await page.goto(path);
        await (await fromOrigin).finished();
        await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))));
        await expect(page.locator('.wf-hero')).toContainText('停止尚未确认');
        await expect(page.locator('.wf-hero')).not.toContainText('无需停止运行');
    });
}

test('an actually stopped run keeps its own stop evidence despite an expired queue slot', async ({page}) => {
    await host(page, [{kind: 'DELIVERY', value: expiredSlot}], {cancelled: true, ran: true});
    await page.goto(path);
    await expect(page.locator('[data-fact="execution"]')).toContainText('当前运行停止已确认');
    await expect(page.locator('.wf-hero')).not.toContainText('执行未启动');
});

test('pending message keeps queue and Host reason at cancel 202, then uses same slot settlement', async ({page}) => {
    const backend = await host(page, [{kind: 'DELIVERY', value: archivedSlot}]);
    await page.goto(path);
    await expect(row(page)).toContainText('消息排队中');
    await expect(row(page)).toContainText('Host 未提供可识别的等待原因');
    backend.publish(budgetSlot);
    await expect(row(page)).toContainText('Host 当前额度不足');

    await page.getByRole('combobox', {name: '操作', exact: true}).selectOption('CANCEL_WORKFLOW');
    await page.getByLabel('请求取消工作流的原因').fill('Cancel once');
    await page.getByRole('button', {name: '请求取消工作流', exact: true}).click();
    await expect(page.locator('.wf-command-announcement')).toContainText('Host 已受理');
    await expect(row(page)).toContainText('消息排队中');
    await expect(row(page)).toContainText('Host 当前额度不足');
    await expect(row(page)).not.toContainText('已失效');

    backend.publish(expiredSlot);
    await expect(row(page)).toContainText('未领取的消息已失效');
    await expect(row(page)).toContainText('Host 已因工作流取消结算此消息');
    await expect(row(page)).not.toContainText(/额度不足|停止已确认/);
    expect(backend.posts.map(post => post.type)).toEqual(['CANCEL_WORKFLOW']);
    await page.reload();
    await expect(row(page)).toContainText(archivedSlot.messageId);
    await expect(row(page)).toContainText('未领取的消息已失效');
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(320);
});

test('fresh deep link scopes each message independently, including missing workflow summary', async ({page}) => {
    const unrelated = {...archivedSlot, messageId: '00000000-0000-4000-8000-000000000092',
        queueItemId: '00000000-0000-4000-8000-000000000093', logicalMessageId: '00000000-0000-4000-8000-000000000094'};
    const alien = {...unrelated, messageId: '00000000-0000-4000-8000-000000000095',
        queueItemId: '00000000-0000-4000-8000-000000000096', workflowId: otherId, fallbackReason: 'BUDGET_EXHAUSTED'};
    await host(page, [{kind: 'DELIVERY', value: budgetSlot}, {kind: 'DELIVERY', value: unrelated},
        {kind: 'DELIVERY', value: alien}], {withoutWorkflow: true});
    await page.goto(path);
    await expect(page.locator('.wf-hero')).toContainText('状态尚未加载完整');
    await expect(row(page)).toContainText('Host 当前额度不足');
    await expect(row(page, unrelated.messageId)).not.toContainText('额度不足');
    await expect(row(page, alien.messageId)).toHaveCount(0);
    await page.getByRole('link', {name: '返回列表'}).click();
    await page.getByRole('link', {name: '另一个工作流'}).click();
    await expect(page).toHaveURL(new RegExp(otherId + '$'));
    await expect(queue(page)).toHaveCount(0);
});

test('lost POST uses its original receipt on reload and cannot invent a queue state', async ({page}) => {
    const backend = await host(page, [], {lost: true});
    await page.goto(path);
    await page.getByLabel('消息正文').fill('Send exactly once');
    await page.getByRole('button', {name: '发送消息', exact: true}).click();
    await expect(page.locator('.wf-command-announcement')).toContainText('提交结果待核对');
    await expect(queue(page)).toHaveCount(0);
    await page.reload();
    await expect(row(page)).toContainText('消息投递状态待核对');
    await expect(row(page)).not.toContainText('消息排队中');
    expect(backend.lookups).toEqual([backend.posts[0].commandId]);
    backend.publish(budgetSlot);
    await expect(row(page)).toContainText('Host 当前额度不足');
    expect(backend.posts).toHaveLength(1);
});

test('capacity 429 preserves the original draft and replays the same command after the queue drains', async ({page}) => {
    const hostStub = await host(page, [], {failure: 'capacity'});
    await page.goto(path);
    const commands = page.getByRole('region', {name: '工作流操作'});
    const editor = commands.getByLabel('消息正文');
    const text = '保留原文🙂\n等容量恢复';
    await editor.fill(text);
    const capacityResponse = page.waitForResponse(response => response.request().method() === 'POST'
        && response.url().endsWith('/commands') && response.status() === 429);
    await commands.getByRole('button', {name: '发送消息', exact: true}).click();
    const rejected = await capacityResponse;
    expect(rejected.headers()['retry-after']).toBe(String(capacityRetryAfter));
    const rejectedBody: unknown = await rejected.json();
    expect(isTrustedWorkflowError(rejectedBody)).toBe(true);
    expect(rejectedBody).toMatchObject({code: 'RATE_LIMITED', reasonCode: 'QUEUE_FULL', retryable: true, receiptUrl: null});
    await expect(commands).toContainText('当前队列容量不足');
    await expect(commands).not.toContainText(/持久化或读取暂时不可用|当前实体状态与操作条件不符|Host 已受理/);
    await expect(editor).toHaveValue(text);
    await expect(queue(page)).toHaveCount(0);
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(320);

    await page.reload();
    await expect(editor).toHaveValue(text);
    const retry = commands.getByRole('button', {name: '用原标识重试'});
    await expect(retry).toBeEnabled();
    expect(hostStub.posts).toHaveLength(1);
    expect(hostStub.lookups).toEqual([hostStub.posts[0].commandId]);
    hostStub.setFailure(null);
    await retry.click();
    await expect(commands).toContainText('Host 已受理');
    expect(hostStub.posts).toEqual([hostStub.posts[0], hostStub.posts[0]]);
    await expect(editor).toHaveValue('');
    await expect(row(page)).toContainText('消息投递状态待核对');
});

for (const [failure, label] of [
    ['conflict', '当前实体状态与操作条件不符'],
    ['storage', '持久化或读取暂时不可用'],
] as const) {
    test(`${failure} response is distinct from capacity and keeps the original input`, async ({page}) => {
        const hostStub = await host(page, [], {failure});
        await page.goto(path);
        await page.getByLabel('消息正文').fill('Still here');
        await page.getByRole('button', {name: '发送消息', exact: true}).click();
        const commands = page.getByRole('region', {name: '工作流操作'});
        await expect(commands).toContainText(label);
        await expect(commands).not.toContainText('当前队列容量不足');
        await expect(commands.getByLabel('消息正文')).toHaveValue('Still here');
        await expect(queue(page)).toHaveCount(0);
        expect(hostStub.posts).toHaveLength(1);
    });
}

test('an already persisted command replays its original receipt while capacity refuses new writes', async ({page}) => {
    const hostStub = await host(page, [], {lost: true, receiptReadFailure: true});
    await page.goto(path);
    const commands = page.getByRole('region', {name: '工作流操作'});
    await commands.getByLabel('消息正文').fill('Replay my existing command');
    await commands.getByRole('button', {name: '发送消息', exact: true}).click();
    await expect(commands).toContainText('提交结果待核对');
    hostStub.setFailure('capacity');
    await commands.getByRole('button', {name: '核对原回执'}).click();
    await expect(commands).toContainText('持久化或读取暂时不可用');
    await commands.getByRole('button', {name: '用原标识重试'}).click();
    await expect(commands).toContainText(`回执 ${hostStub.posts[0].commandId}`);
    expect(hostStub.posts).toEqual([hostStub.posts[0], hostStub.posts[0]]);
    await expect(commands).not.toContainText('当前队列容量不足');
    await expect(row(page)).toContainText('消息投递状态待核对');
});
