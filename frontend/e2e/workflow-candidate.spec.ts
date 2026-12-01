import {expect, test, type Page} from '@playwright/test';
import type {components} from '../src/api/generated/contracts';
import {canonicalWorkflowJson, sha256Hex, workflowCommandDigestSync} from '../src/api/workflow';
import {candidates, capabilities, deliveries, eventPage, receipt, reviews, workflowEvent, WORKFLOW_IDS} from './workflow.fixture';
import {executeTurn, snapshotForScenario} from './workflow-view.fixture';

type S = components['schemas'];
const {hostId, projectId, workflowId, resultId} = WORKFLOW_IDS;
const path = `/projects/${projectId}/workflows/${workflowId}`;
const endpoint = '/api' + path;
const successorWorkflowId = '00000000-0000-4000-8000-000000000066';
const successorPath = `/projects/${projectId}/workflows/${successorWorkflowId}`;
const successorReceipt = {successorWorkflowId, messageId: deliveries.claimed.messageId, queueItemId: deliveries.claimed.queueItemId};
const conversationId = '00000000-0000-4000-8000-000000000065';
const source = candidates.current;
const artifact = {
    path: 'reports/result.csv', kind: 'FILE', sizeBytes: '5', digest: 'sha256:' + '4'.repeat(64),
} satisfies S['ArtifactEntry'];
const manifestContent = {
    schemaVersion: 1, resultId, candidateRevision: source.candidateRevision, executionContextId: source.executionContextId,
    sourceRevision: source.sourceRevision, baseRevision: 'b'.repeat(40), inputDigest: 'sha256:' + '5'.repeat(64),
    environmentDigest: source.environmentDigest, entries: [artifact], complete: true, createdAt: '2026-11-28T00:00:00Z',
} satisfies Omit<S['ArtifactManifest'], 'manifestDigest'>;
const manifestDigest = `sha256:${sha256Hex(canonicalWorkflowJson(manifestContent))}`;
const candidate = {...source, manifestDigest};
const manifest = {...manifestContent, manifestDigest};

test.use({viewport: {width: 320, height: 800}, timezoneId: 'UTC'});

async function host(page: Page, {fixed = true, allowRead = true, manifestOverride = {} as Partial<S['ArtifactManifest']>,
                                 development = false, actions = [] as S['AllowedAction']['action'][],
                                 rejection = null as null | {businessRejectionReason?: S['Delivery']['businessRejectionReason']},
                                 displayStatus = 'FROZEN', receiptOverride = {} as Partial<S['WorkflowCommandReceipt']>} = {}) {
    const fixture = snapshotForScenario('execution');
    const reads: string[] = [];
    const posts: S['Command'][] = [];
    const events: S['WorkflowEvent'][] = [];
    let qa: S['WorkflowQaAssignment'] | null = null;
    const items = fixture.items.flatMap((entity): S['SnapshotEntity'][] => {
        if (entity.kind === 'WORKFLOW') {
            return [{...entity, value: {...entity.value, displayStatus: fixed ? displayStatus : entity.value.displayStatus,
                allowedActions: [
                {action: 'READ_CANDIDATE', enabled: true, reasonCode: null,
                    expectedEntityRevision: allowRead ? entity.value.entityRevision : '0'},
                ...actions.map(action => ({
                    action, enabled: true, reasonCode: null, expectedEntityRevision: entity.value.entityRevision,
                })),
            ]}}];
        }
        if (rejection && entity.kind === 'TASK') return [{...entity,
            value: {...entity.value, lifecycle: 'ENDED', outcome: 'FAILED'}}];
        if (entity.kind === 'ATTEMPT') {
            if (rejection) return [{...entity, value: {...entity.value, resultId: null, lifecycle: 'ENDED', outcome: 'FAILED'}}];
            return [{...entity, value: development ? {...entity.value, resultId, lifecycle: 'ENDED', outcome: 'COMPLETED'}
                : {...entity.value, resultId}}];
        }
        if (development && entity.kind === 'WORKSPACE') return [{...entity, value: {...entity.value, state: 'RELEASED'}}];
        if (development && entity.kind === 'BINDING') return [{...entity, value: {...entity.value, conversationId}}];
        if (development && entity.kind === 'DELIVERY') return [{...entity, value: rejection
            ? {...deliveries.boundary, businessAcceptance: 'REJECTED', acceptanceReceipt: null,
                fallbackReason: 'ARTIFACT_FILE_MISSING', ...rejection}
            : {...deliveries.boundary, evidenceRef: `workflow-result:${resultId}`}}];
        return [entity];
    });
    if (fixed) items.push({kind: 'CANDIDATE', value: candidate});
    const workflow = items.find(entity => entity.kind === 'WORKFLOW')!.value;
    await page.route('**/api/**', async route => {
        const request = route.request();
        const url = new URL(request.url());
        if (url.pathname === '/api/auth/session') return route.fulfill({json: {authenticated: true,
            actorId: 'test', csrfToken: 'test', expiresAt: '2099-01-01T00:00:00Z'}});
        if (url.pathname === '/api/setup/result') return route.fulfill({status: 401, json: {code: 'UNAUTHENTICATED'}});
        if (url.pathname === '/api/workflow-capabilities') return route.fulfill({json: {schemaVersion: 1,
            hostId, supportedProtocolVersions: [1], capabilities: [{...capabilities.qualified, name: 'WORKFLOW_COMMAND_WRITE'}]}});
        if (development && url.pathname === `/api/runs/${executeTurn.runId}`) {
            return route.fulfill({json: {runId: executeTurn.runId, projectId, conversationId,
                state: 'ENDED', endReason: 'COMPLETED'}});
        }
        if (development && url.pathname === `/api/conversations/${conversationId}/history`) {
            return route.fulfill({json: {nextBefore: null, messages: [{
                ordinal: 2, role: 'agent', runId: executeTurn.runId, conversationId,
                body: JSON.stringify({schemaVersion: 1, complete: true, acceptedAssignmentDigest: 'sha256:' + '1'.repeat(64),
                    result: {artifacts: [{path: artifact.path, size: 5, sha256: sha256Hex('row\r\n')}],
                        validation: {tests: 'PASSED'}}}),
            }]}});
        }
        if (development && url.pathname === `/api/conversations/${conversationId}/files/download`) {
            expect(request.method()).toBe('POST');
            expect(request.postDataJSON()).toEqual({paths: [artifact.path]});
            return route.fulfill({contentType: 'application/octet-stream', body: 'row\r\n'});
        }
        if (url.pathname === endpoint + '/snapshot') return route.fulfill({json: {...fixture, items}});
        if (url.pathname === '/api' + successorPath + '/snapshot') {
            return route.fulfill({json: {...fixture, workflowId: successorWorkflowId, items: [{
                kind: 'WORKFLOW', value: {...workflow, workflowId: successorWorkflowId, allowedActions: []},
            }]}});
        }
        if (url.pathname === '/api' + successorPath + '/events') {
            return route.fulfill({json: {...eventPage, workflowId: successorWorkflowId,
                afterSeq: url.searchParams.get('afterSeq') ?? '0', events: []}});
        }
        if (url.pathname === endpoint + '/events') {
            const afterSeq = url.searchParams.get('afterSeq') ?? '0';
            return route.fulfill({json: {...eventPage, afterSeq,
                events: events.filter(event => BigInt(event.workflowSeq) > BigInt(afterSeq))}});
        }
        if (url.pathname === endpoint + '/commands' && request.method() === 'POST') {
            const command: S['Command'] = request.postDataJSON();
            posts.push(command);
            return route.fulfill({status: 202, json: {...receipt, commandId: command.commandId,
                commandType: command.type, payloadDigest: workflowCommandDigestSync(command),
                receiptUrl: `${endpoint}/commands/${command.commandId}`, ...receiptOverride}});
        }
        if (qa && url.pathname === `${endpoint}/candidates/${resultId}/revisions/${qa.candidateRevision}/qa`) {
            return route.fulfill({json: qa});
        }
        const prefix = `${endpoint}/candidates/${resultId}/revisions/${candidate.candidateRevision}/`;
        if (url.pathname.startsWith(prefix)) {
            const resource = url.pathname.slice(prefix.length);
            expect(request.method()).toBe('GET');
            reads.push(resource);
            if (resource === 'manifest') {
                return route.fulfill({json: {...manifest, ...manifestOverride}});
            }
            if (resource === 'diff') {
                return route.fulfill({json: {
                    resultId, candidateRevision: candidate.candidateRevision, manifestDigest: candidate.manifestDigest,
                    content: '+fixed candidate output', truncated: true, binaryPaths: ['reports/data.bin'], expiresAt: null,
                } satisfies S['CandidateDiff']});
            }
            if (resource === 'download') {
                return route.fulfill({status: 200, contentType: 'application/octet-stream', body: 'fixture archive'});
            }
        }
        return route.fulfill({status: 404, json: {code: 'NOT_FOUND'}});
    });
    return {
        reads, posts, snapshot: workflow,
        installAssignment(value: S['WorkflowQaAssignment']) { qa = value; },
        publish(entity: S['SnapshotEntity']) {
            const workflowSeq = String(BigInt(fixture.appliedWorkflowSeq) + BigInt(events.length + 1));
            events.push({...workflowEvent, entity, workflowSeq,
                eventId: `00000000-0000-4000-8000-${String(events.length + 101).padStart(12, '0')}`});
        },
    };
}

test('authorized immutable manifest, diff, and file download use the selected revision', async ({page}) => {
    const backend = await host(page);
    await page.goto(path);
    const panel = page.getByRole('region', {name: '固定候选'});
    await expect(panel.getByRole('heading', {name: '固定候选 r5'})).toBeVisible();
    expect(backend.reads).toEqual([]);
    await panel.getByRole('button', {name: '查看候选清单'}).click();
    await expect(panel.getByRole('region', {name: '候选清单'})).toContainText(artifact.path);
    await panel.getByRole('button', {name: '查看候选差异'}).click();
    await expect(panel.getByRole('region', {name: '候选差异'})).toContainText('+fixed candidate output');
    await expect(panel.getByRole('region', {name: '候选差异'})).toContainText('Host 返回的差异已截断');
    const save = page.waitForEvent('download');
    await panel.getByRole('button', {name: '下载候选归档'}).click();
    expect((await save).suggestedFilename()).toBe(`candidate-${resultId}-r5.zip`);
    expect(backend.reads).toEqual(['manifest', 'diff', 'download']);
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(320);
});

test('stale Host permission hides all candidate resource operations', async ({page}) => {
    const backend = await host(page, {allowRead: false});
    await page.goto(path);
    const panel = page.getByRole('region', {name: '固定候选'});
    await expect(panel).toContainText('当前无法读取此候选');
    await expect(panel.getByRole('button')).toHaveCount(0);
    expect(backend.reads).toEqual([]);
});

const invalidManifests: [string, Partial<S['ArtifactManifest']>][] = [
    ['a manifest for a different revision', {candidateRevision: '4'}],
    ['manifest bytes with a different digest', {entries: [{...artifact, path: 'different.csv'}]}],
];
for (const [name, manifestOverride] of invalidManifests) {
    test(`${name} stays out of the view`, async ({page}) => {
        await host(page, {manifestOverride});
        await page.goto(path);
        const panel = page.getByRole('region', {name: '固定候选'});
        await panel.getByRole('button', {name: '查看候选清单'}).click();
        await expect(panel.getByRole('status')).toContainText('无法读取与当前候选一致的内容');
        await expect(panel.getByRole('region', {name: '候选清单'})).toHaveCount(0);
    });
}

test('publish takes only the registered result identity and waits for Host projection', async ({page}) => {
    const backend = await host(page, {fixed: false, actions: ['REPORT_RESULT']});
    await page.goto(path);
    const publish = page.getByRole('button', {name: '发布固定候选'});
    await publish.click();
    await expect(page.locator('.wf-command-announcement')).toContainText('Host 已受理');
    await expect(page.getByRole('region', {name: '固定候选'})).toHaveCount(0);
    await expect(publish).toBeDisabled();
    expect(backend.posts).toHaveLength(1);
    expect(backend.posts[0]).toMatchObject({
        type: 'REPORT_RESULT', expectedEntityRevision: backend.snapshot.entityRevision, payload: {resultId},
    });
    expect(Object.keys(backend.posts[0].payload)).toEqual(['resultId']);
});

test('developer self-check and verified result download leave independent QA and delivery separate', async ({page}) => {
    const backend = await host(page, {development: true, fixed: false, actions: ['REPORT_RESULT']});
    await page.goto(path);
    const development = page.getByRole('region', {name: '开发结果文件'});
    await expect(development).toBeVisible();
    await development.getByText('开发自测记录', {exact: true}).click();
    await expect(development).toContainText('"tests": "PASSED"');
    const save = page.waitForEvent('download', {timeout: 10_000});
    await development.getByRole('button', {name: `下载 ${artifact.path}`}).click();
    expect((await save).suggestedFilename()).toBe('result.csv');
    await expect(page.locator('[data-fact="qa"]')).toContainText('待独立验收');
    await expect(page.locator('[data-fact="business"]')).toContainText('任务接收已确认');
    await expect(page.locator('[data-fact="business"]')).not.toContainText('拒收');
    await expect(page.locator('[data-fact="delivery"]')).toContainText('交付门未提供');
    expect(backend.reads).toEqual([]);
});

for (const [reason, text] of [
    ['ARTIFACT_FILE_MISSING', '成果文件缺失'],
    ['MANIFEST_INCOMPLETE', '成果清单不完整'],
    ['ARTIFACT_BUDGET_EXCEEDED', '成果超出大小额度'],
    [undefined, '业务拒收原因未提供'],
] as const) {
    test(`F10 shows only the Host business rejection reason: ${reason ?? 'omitted'}`, async ({page}) => {
        await host(page, {development: true, fixed: false,
            rejection: reason ? {businessRejectionReason: reason} : {}});
        await page.goto(path);
        await expect(page.locator('.wf-hero')).toContainText('执行已完成；本次任务失败');
        await expect(page.locator('[data-fact="business"]')).toContainText(text);
        if (!reason) await expect(page.locator('[data-fact="business"]')).not.toContainText('成果文件缺失');
        await page.getByRole('button', {name: '任务与证据', exact: true}).click();
        await expect(page.locator('.wf-handoff')).toContainText(text);
        await expect(page.getByRole('region', {name: '固定候选'})).toHaveCount(0);
        await expect(page.getByRole('region', {name: '开发结果文件'})).toHaveCount(0);
    });
}

test('independent QA assignment needs only the commitments and exact candidate identity', async ({page}) => {
    const backend = await host(page, {actions: ['ASSIGN_QA']});
    await page.goto(path);
    const commitment = 'sha256:' + '1'.repeat(64);
    const environment = 'sha256:' + '2'.repeat(64);
    await page.getByLabel('QA 凭据承诺').fill(commitment);
    await page.getByLabel('QA 环境摘要').fill(environment);
    const expiresAt = new Date(Date.now() + 60 * 60 * 1000).toISOString().slice(0, 16);
    await page.getByLabel('指派到期时间', {exact: false}).fill(expiresAt);
    await page.getByRole('button', {name: '指派独立 QA'}).click();
    await expect(page.locator('.wf-command-announcement')).toContainText('Host 已受理');
    expect(backend.posts).toHaveLength(1);
    expect(backend.posts[0]).toMatchObject({
        type: 'ASSIGN_QA', expectedEntityRevision: backend.snapshot.entityRevision,
        payload: {resultId, candidateRevision: '5', credentialDigest: commitment, environmentDigest: environment,
            expiresAt: expiresAt + ':00.000Z'},
    });
});

for (const [action, label] of [
    ['REQUEST_REWORK', '请求返工'],
    ['TAKE_OVER', '人工接管'],
    ['RETURN_CONTROL', '归还控制并重新冻结'],
] as const) {
    test(`${action} submits the displayed revision under the exact Workflow gate`, async ({page}) => {
        const backend = await host(page, {actions: [action]});
        await page.goto(path);
        const button = page.getByRole('button', {name: label, exact: true});
        await button.click();
        await expect(page.locator('.wf-command-announcement')).toContainText('Host 已受理');
        await expect(button).toBeDisabled();
        await expect(page.getByRole('link', {name: '查看返工任务'})).toHaveCount(0);
        expect(backend.posts).toHaveLength(1);
        expect(backend.posts[0]).toMatchObject({type: action, expectedEntityRevision: backend.snapshot.entityRevision,
            payload: {resultId, candidateRevision: '5'}});
    });
}

test('verified automatic rework receipt opens the same-project successor after reload', async ({page}) => {
    const backend = await host(page, {actions: ['REQUEST_REWORK'],
        receiptOverride: {...successorReceipt, receiptUrl: '/api/not-a-navigation-target'}});
    await page.goto(path);
    await page.getByRole('button', {name: '请求返工', exact: true}).click();
    const link = page.getByRole('link', {name: '查看返工任务', exact: true});
    await expect(link).toHaveAttribute('href', successorPath);
    await expect(page).toHaveURL(path);
    await expect(page.locator('[data-fact="delivery"]')).toContainText('待交付');
    await page.reload();
    await expect(link).toHaveAttribute('href', successorPath);
    expect(backend.posts).toHaveLength(1);
    await link.click();
    await expect(page).toHaveURL(successorPath);
    await expect(page.getByRole('navigation', {name: '工作流导航'})).toBeVisible();
    await expect(page.getByRole('link', {name: '查看返工任务'})).toHaveCount(0);
});

test('automatic rework with a mismatched digest stays unknown and offers no link', async ({page}) => {
    await host(page, {actions: ['REQUEST_REWORK'],
        receiptOverride: {...successorReceipt, payloadDigest: 'sha256:' + 'f'.repeat(64)}});
    await page.goto(path);
    await page.getByRole('button', {name: '请求返工', exact: true}).click();
    await expect(page.locator('.wf-command-announcement')).toContainText('提交结果待核对');
    await expect(page.getByRole('link', {name: '查看返工任务'})).toHaveCount(0);
});

test('another command carrying a successor does not expose a rework link', async ({page}) => {
    await host(page, {actions: ['TAKE_OVER'], receiptOverride: successorReceipt});
    await page.goto(path);
    await page.getByRole('button', {name: '人工接管', exact: true}).click();
    await expect(page.locator('.wf-command-announcement')).toContainText('提交结果待核对');
    await expect(page.getByRole('link', {name: '查看返工任务'})).toHaveCount(0);
});

test('QA and delivery are Host facts, and returning control switches to the new fixed revision', async ({page}) => {
    const backend = await host(page, {actions: ['REQUEST_REWORK']});
    await page.goto(path);
    const qa = page.locator('[data-fact="qa"]');
    const delivery = page.locator('[data-fact="delivery"]');
    const panel = page.getByRole('region', {name: '固定候选'});
    await expect(qa).toContainText('待指派独立 QA');
    await expect(delivery).toContainText('待交付');
    const publishState = (displayStatus: string, entityRevision: string, state: Partial<S['Workflow']> = {}) => {
        backend.publish({kind: 'WORKFLOW', value: {...backend.snapshot, ...state, displayStatus, entityRevision,
            allowedActions: [{action: 'READ_CANDIDATE', enabled: true, expectedEntityRevision: entityRevision, reasonCode: null}]}});
    };
    publishState('ASSIGNED', '10');
    await expect(qa).toContainText('已指派，等待领取');
    publishState('CLAIMED', '11');
    await expect(qa).toContainText('已领取，等待独立评审');
    const requirement = {...reviews.historical.checks[0], status: 'SKIPPED' as const};
    const rejected = {...reviews.current, status: 'REJECTED' as const, checks: [requirement]};
    backend.publish({kind: 'REVIEW', value: rejected});
    publishState('REJECTED', '12');
    await expect(qa).toContainText('独立验收未通过');
    await expect(qa).toContainText('SKIPPED');
    await expect(delivery).toContainText('交付已阻断');

    publishState('REWORK', '13');
    await expect(page.locator('.wf-hero')).toContainText('人工返工中');
    publishState('MANUAL', '14');
    await expect(page.locator('.wf-hero')).toContainText('人工已接管');
    await panel.getByRole('button', {name: '查看候选清单'}).click();
    await expect(panel.getByRole('region', {name: '候选清单'})).toBeVisible();

    const refrozen = {...candidate, candidateRevision: '6', manifestDigest: 'sha256:' + '9'.repeat(64)};
    backend.publish({kind: 'CANDIDATE', value: refrozen});
    publishState('FROZEN', '15');
    await expect(panel.getByRole('heading', {name: '固定候选 r6'})).toBeVisible();
    await expect(panel.getByRole('region', {name: '候选清单'})).toHaveCount(0);
    await expect(qa).toContainText('待指派独立 QA');
    await expect(delivery).toContainText('待交付');

    const accepted = {...reviews.historical, candidateRevision: '6'};
    backend.installAssignment({
        schemaVersion: 1, projectId, workflowId, resultId, candidateRevision: '6', manifestDigest: refrozen.manifestDigest,
        acceptanceDigest: accepted.acceptanceDigest, environmentDigest: accepted.environmentDigest,
        reviewTaskId: accepted.reviewTaskId, reviewAttemptId: accepted.reviewAttemptId,
        reviewTargetTaskId: accepted.reviewTargetTaskId, reviewerBindingId: accepted.reviewerBindingId,
        reviewTaskRevision: '1', reviewAttemptRevision: '1', targetTaskRevision: '1', bindingGeneration: '1',
        workflowRevision: '16', status: 'DELIVERED', expiresAt: '2099-01-01T00:00:00Z', checks: [requirement],
        acceptedAssignment: {
            messageId: accepted.reviewTaskId, messageRevision: '0', taskId: accepted.reviewTaskId,
            attemptId: accepted.reviewAttemptId, contractRevision: '0', inputDigest: refrozen.manifestDigest,
            bindingGeneration: '1',
        }, review: accepted,
    });
    backend.publish({kind: 'REVIEW', value: accepted});
    await expect(delivery).toContainText('待交付');
    publishState('DELIVERED', '16', {lifecycle: 'ENDED', outcome: 'COMPLETED', phase: 'DELIVERY'});
    await expect(delivery).toContainText('已交付');
    await expect(qa).toContainText('独立验收通过');
});
