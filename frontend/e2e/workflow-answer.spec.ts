import {expect, test, type Page, type Route} from '@playwright/test';
import type {components} from '../src/api/generated/contracts';
import {API_FIXTURES, PROJECT_IDS} from './fixtures';
import {eventPage, WORKFLOW_IDS} from './workflow.fixture';
import {bindingBase, executeTurn, snapshotForScenario} from './workflow-view.fixture';
import {workflowAnswerPath} from '../src/app/workflow/workflow-route';

type S = components['schemas'];
const id = (n: number) => '00000000-0000-4000-8000-' + String(n).padStart(12, '0');
const {projectId, hostId, workflowId} = WORKFLOW_IDS;
const conversationId = id(131);
const ordinaryId = id(132);
const decisionId = id(133);
const otherWorkflow = id(134);
const runId = executeTurn.runId!;
const path = `/projects/${projectId}/workflows/${workflowId}`;
const target = {projectId, conversationId, runId, decisionId};
const baseConversation = API_FIXTURES.conversationsByProject[PROJECT_IDS[0]][0];
const project = {...API_FIXTURES.projects[0], projectId};
const ordinary = {...baseConversation, projectId, title: 'Same title', conversationId: ordinaryId};
const managed = {...ordinary, conversationId, awaitingReview: true};
const decision: S['DecisionView'] = {
    decisionId, runId, kind: 'question', question: 'Current managed question?',
    options: [{id: 'yes', label: 'Confirm this task'}], questions: [],
    deliveryState: 'QUEUED', answer: null, requestedAt: '2026-11-28T19:26:56Z', answeredAt: null,
};
const managedSnapshot: S['ConversationSnapshot'] = {
    conversation: managed, project, messages: [], cursors: [], closedDecisions: [],
    runs: [{runId, projectId, conversationId, admissionSeq: 1, state: 'WAITING', revision: 2, outputComplete: true,
        endReason: null, nativeOutcome: null, startedAt: '2026-11-28T19:26:54Z', endedAt: null,
        stopRequestedAt: null, stoppedAt: null}],
    decisions: [decision, {...decision, decisionId: id(135), runId: id(136), question: 'Different run question?'}],
};

async function server(page: Page, delivery: {receiptDecisionId?: string; settledRunId?: string} = {}) {
    const base = snapshotForScenario('execution');
    let data = structuredClone(managedSnapshot);
    let status = 200;
    let includeManaged = true;
    let held: Route | null = null;
    let heldSnapshot: S['ConversationSnapshot'] | null = null;
    let hold = false;
    const posts: {path: string; body: unknown}[] = [];
    await page.route('**/api/**', async route => {
        const request = route.request();
        const url = new URL(request.url());
        const p = url.pathname;
        const json = (payload: unknown) => route.fulfill({json: payload});
        if (p === '/api/auth/session') return json(API_FIXTURES.session);
        if (p === '/api/setup/result') return route.fulfill({status: 401, json: {code: 'UNAUTHENTICATED'}});
        if (p === '/api/workflow-capabilities') return json({schemaVersion: 1, hostId, supportedProtocolVersions: [1], capabilities: []});
        if (p === `/api/projects/${projectId}/workflows`) return json({items: [workflowId, otherWorkflow]
            .map(workflowId => ({workflowId, title: workflowId === otherWorkflow ? '另一个工作流' : '工作流',
                lifecycle: 'ACTIVE', pinned: false, createdAt: '2026-11-30T00:00:00Z'}))});
        if (p.endsWith('/snapshot') && p.includes('/workflows/')) {
            if (p.includes(otherWorkflow)) return json({...base, workflowId: otherWorkflow, items: []});
            return json({...base, items: base.items.map(item => item.kind === 'BINDING'
                ? {kind: 'BINDING', value: {...bindingBase, conversationId}} : item)});
        }
        if (p.endsWith('/events') && p.includes('/workflows/'))
            return json({...eventPage, workflowId: p.includes(otherWorkflow) ? otherWorkflow : workflowId,
                afterSeq: url.searchParams.get('afterSeq'), events: []});
        if (p === '/api/projects') return json([project]);
        if (p === '/api/providers') return json({providers: API_FIXTURES.providers});
        if (p === '/api/queue') return json(API_FIXTURES.queue);
        if (p.includes('/catalog')) return json(API_FIXTURES.catalog);
        if (p.includes('/attachment-policy')) return json(API_FIXTURES.attachmentPolicy);
        if (p.endsWith('/conversations')) return json(url.search ? [] : includeManaged ? [ordinary, managed] : [ordinary]);
        if (p === `/api/conversations/${conversationId}/events`) {
            if (url.searchParams.has('runId')) return route.fulfill({contentType: 'text/event-stream', body: ': keepalive\n\n'});
            if (hold) {
                hold = false;
                held = route;
                heldSnapshot = structuredClone(data);
                return;
            }
            return status === 200 ? json(data) : route.fulfill({status, json: {code: 'FORBIDDEN'}});
        }
        if (p === `/api/conversations/${ordinaryId}/events`)
            return json({...data, conversation: ordinary, runs: [], decisions: [], closedDecisions: []});
        if (p === `/api/decisions/${decisionId}/answer` && request.method() === 'POST') {
            posts.push({path: p, body: request.postDataJSON()});
            const answer = {optionId: 'yes'};
            data = {...data, decisions: [], closedDecisions: [{...decision, answer, runId: delivery.settledRunId ?? runId,
                deliveryState: 'DELIVERED', answeredAt: '2026-11-28T19:27:00Z'}]};
            return route.fulfill({status: 202, json: {
                decisionId: delivery.receiptDecisionId ?? decisionId, state: 'DELIVERED', deliveredNow: true, answer,
            }});
        }
        return route.fulfill({status: 404, json: {code: 'NOT_FOUND'}});
    });
    return {posts, fail: () => { status = 403; }, expire: (mixed = false) => {
        status = 200;
        data = {...data, decisions: mixed ? [] : data.decisions.slice(1), closedDecisions: [{...decision, deliveryState: 'EXPIRED'},
            ...(mixed ? [{...decision, decisionId: id(135), deliveryState: 'DELIVERED' as const,
                question: 'Previously answered question', answer: {optionId: 'yes'}, answeredAt: '2026-11-28T19:27:00Z'}] : [])]};
    }, omit: () => { includeManaged = false; }, hold: () => { hold = true; }, isHeld: () => Boolean(held),
    tallQuestion: () => {
        data.decisions[0] = {...decision, options: [], questions: [
            {id: 'first', header: 'CSV', question: decision.question, options: [
                {id: 'yes', label: 'Confirm this task', description: 'Write the confirmed synthetic label in the local CSV output for this task.'},
                {id: 'no', label: 'Choose another label', description: 'Use a different synthetic label for the same CSV before continuing.'},
            ], allowText: false, isSecret: false},
            {id: 'second', header: 'Notes', question: 'Record additional context for the sample.', options: [],
                allowText: true, isSecret: false},
        ]};
    },
    foreign: () => {
        const foreign = id(140);
        data = {...data, project: {...project, projectId: foreign},
            conversation: {...managed, projectId: foreign}, runs: [{...data.runs[0], projectId: foreign}],
            decisions: [{...decision, question: 'FOREIGN-QUESTION-DO-NOT-DISPLAY'}]};
    }, closeWithNewRun: () => {
        const newRun = id(141);
        data = {...data,
            runs: [{...data.runs[0], runId: newRun}, {...data.runs[0], state: 'ENDED', endReason: 'COMPLETED'}],
            decisions: [{...decision, runId: newRun, decisionId: id(142), question: 'NEW-RUN-DO-NOT-DISPLAY'}],
            closedDecisions: [{...decision, deliveryState: 'DELIVERED', answer: {optionId: 'yes'}}]};
    }, async release() { await held?.fulfill({json: heldSnapshot}).catch(() => {}); }};
}

test.use({viewport: {width: 320, height: 800}});

test('keyboard opens and focuses the exact answer in the second of two same-title conversations', async ({page}) => {
    const host = await server(page);
    await page.goto(path);
    await expect(page.locator('.wf-attention')).toContainText('当前任务有待回答的提问');
    const link = page.getByRole('link', {name: '前往回答', exact: true});
    await expect(link).toHaveAttribute('href', workflowAnswerPath(target));
    await link.focus();
    await page.keyboard.press('Enter');
    const card = page.locator('#decision-card-' + decisionId);
    await expect(card).toBeFocused();
    await expect(card).toContainText(decision.question);
    await expect(page.locator('.decision-card')).toHaveCount(1);
    await page.keyboard.press('Tab');
    await expect(card.getByRole('radio', {name: 'Confirm this task'})).toBeFocused();
    await page.keyboard.press('Space');
    await card.getByRole('button', {name: '提交回答', exact: true}).click();
    await expect.poll(() => host.posts).toEqual([
        {path: `/api/decisions/${decisionId}/answer`, body: {answer: {optionId: 'yes'}}},
    ]);
    await expect(page.locator('.answered-decisions')).toContainText('已回应的提问 · 1');
    await expect(page.getByRole('status').filter({hasText: '你的回答已送达。'})).toBeVisible();
    await expect(page.getByRole('status').filter({hasText: '此提问已无法作答'})).toHaveCount(0);
    await page.goBack();
    await expect(page.locator('.wf-summary')).toBeVisible();
    await expect(page.getByRole('link', {name: '前往回答', exact: true})).toHaveCount(0);
});

test('a tall card lands with its first question fully inside the 320px timeline', async ({page}) => {
    const host = await server(page);
    host.tallQuestion();
    await page.goto(path);
    const link = page.getByRole('link', {name: '前往回答', exact: true});
    await expect(link).toBeVisible();
    await link.press('Enter');
    const card = page.locator('#decision-card-' + decisionId);
    await expect(card).toBeFocused();
    const first = card.getByText(decision.question, {exact: true});
    await expect(first).toBeInViewport({ratio: 1});
    expect(await first.evaluate(node => {
        const card = node.closest('.decision-card')!.getBoundingClientRect();
        const clip = node.closest('.timeline')!.getBoundingClientRect();
        const first = node.getBoundingClientRect();
        return {tall: card.height > clip.height, fits: first.top >= clip.top && first.bottom <= clip.bottom};
    })).toEqual({tall: true, fits: true});
    await page.keyboard.press('Tab');
    await expect(card.getByRole('radio', {name: /Confirm this task/})).toBeFocused();
});

for (const [label, delivery] of [
    ['another decision in the receipt', {receiptDecisionId: id(143)}],
    ['another run in the settled snapshot', {settledRunId: id(144)}],
] as const) {
    test(`a delivery cannot confirm this answer with ${label}`, async ({page}) => {
        const host = await server(page, delivery);
        await page.goto(workflowAnswerPath(target));
        const card = page.locator('#decision-card-' + decisionId);
        await expect(card).toBeFocused();
        await card.getByRole('radio', {name: 'Confirm this task'}).click();
        await card.getByRole('button', {name: '提交回答', exact: true}).click();
        await expect(page.getByRole('status').filter({hasText: '此提问已无法作答'})).toBeVisible();
        await expect(page.getByRole('status').filter({hasText: '你的回答已送达。'})).toHaveCount(0);
        await expect(page.locator('.decision-card')).toHaveCount(0);
        expect(host.posts).toHaveLength(1);
    });
}

test('read failure clears the prompt and an expired bookmark never focuses another decision', async ({page}) => {
    const host = await server(page);
    await page.goto(path);
    await expect(page.getByRole('link', {name: '前往回答', exact: true})).toBeVisible();
    host.fail();
    await expect(page.locator('.wf-attention')).toContainText('待答状态未能核对');
    await expect(page.getByRole('link', {name: '前往回答', exact: true})).toHaveCount(0);
    host.expire();
    await page.goto(workflowAnswerPath(target));
    await expect(page.getByRole('status').filter({hasText: '此提问已无法作答'})).toBeVisible();
    await expect(page.locator('.decision-card:focus')).toHaveCount(0);
    const closed = page.locator('.answered-decisions');
    const summary = closed.locator('summary');
    await expect(summary).toHaveText('已失效的提问 · 1');
    await expect(closed.getByText(decision.question)).not.toBeVisible();
    await summary.click();
    await expect(closed.getByText('已失效', {exact: true})).toBeVisible();
    await expect(closed.locator('button, input, textarea')).toHaveCount(0);
    expect(host.posts).toHaveLength(0);
});

test('mixed answered and expired questions share an accurate read-only heading at 320px', async ({page}) => {
    const host = await server(page);
    host.expire(true);
    await page.goto('/');
    await page.getByRole('button', {name: '项目与会话', exact: true}).click();
    await page.getByRole('dialog').locator('.conversation-item').filter({has: page.locator('.conversation-review-dot')}).click();
    const closed = page.locator('.answered-decisions');
    const summary = closed.locator('summary');
    await expect(summary).toHaveText('已结束的提问 · 2');
    await summary.click();
    await expect(closed.getByText('已失效', {exact: true})).toBeVisible();
    await expect(closed.getByText('Previously answered question', {exact: true})).toBeVisible();
    await expect(closed.locator('button, input, textarea')).toHaveCount(0);
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(320);
    expect(host.posts).toHaveLength(0);
});

test('the late read from the previous workflow cannot add a question to the next object', async ({page}) => {
    const host = await server(page);
    host.hold();
    await page.goto(path);
    await expect.poll(host.isHeld).toBe(true);
    await page.getByRole('link', {name: '返回列表'}).click();
    await page.getByRole('link', {name: '另一个工作流'}).click();
    await expect(page).toHaveURL(new RegExp(otherWorkflow + '$'));
    await host.release();
    await expect(page.locator('.wf-summary')).toBeVisible();
    await expect(page.getByRole('link', {name: '前往回答', exact: true})).toHaveCount(0);
});

test('a missing target conversation cannot fall back to the same-title ordinary one', async ({page}) => {
    const host = await server(page);
    host.omit();
    await page.goto(workflowAnswerPath(target));
    await expect(page.getByRole('status').filter({hasText: '无法打开待答提问所属会话'})).toBeVisible();
    await expect(page.locator('main.conversation h1').filter({hasText: 'Same title'})).toHaveCount(0);
});

test('foreign destination payload cannot render or offer an answer', async ({page}) => {
    const host = await server(page);
    await page.goto(path);
    const link = page.getByRole('link', {name: '前往回答', exact: true});
    await expect(link).toBeVisible();
    host.foreign();
    await link.press('Enter');
    await expect(page.getByRole('status').filter({hasText: '返回的会话与待答链接不符'})).toBeVisible();
    await expect(page.getByText('FOREIGN-QUESTION-DO-NOT-DISPLAY')).toHaveCount(0);
    await expect(page.locator('.decision-card')).toHaveCount(0);
    await expect(page.getByRole('button', {name: /提交.*回答|前往回答/})).toHaveCount(0);
    expect(host.posts).toHaveLength(0);
});

test('a closed target hides the new run even when an older open snapshot arrives late', async ({page}) => {
    const host = await server(page);
    await page.goto(workflowAnswerPath(target));
    await expect(page.locator('#decision-card-' + decisionId)).toBeFocused();
    host.hold();
    await expect.poll(host.isHeld, {timeout: 6000}).toBe(true);
    host.closeWithNewRun();
    await expect(page.getByRole('status').filter({hasText: '此提问已无法作答'})).toBeVisible({timeout: 6500});
    await expect(page.locator('.answered-decisions')).toContainText('已回应的提问 · 1');
    await page.evaluate(() => {
        const root = document.querySelector('main.conversation')!;
        new MutationObserver(records => {
            if (records.some(record => Array.from(record.addedNodes).some(node =>
                node instanceof Element && (node.matches('.decision-card') || node.querySelector('.decision-card'))))) {
                root.setAttribute('data-question-reopened', 'true');
            }
        }).observe(root, {childList: true, subtree: true});
    });
    const late = page.waitForResponse(response => response.url().includes(conversationId + '/events?limit='));
    await host.release();
    expect(await (await late).json()).toEqual(managedSnapshot);
    await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))));
    await expect(page.getByText('NEW-RUN-DO-NOT-DISPLAY')).toHaveCount(0);
    await expect(page.locator('.decision-card')).toHaveCount(0);
    await expect(page.locator('main.conversation[data-question-reopened]')).toHaveCount(0);
    await expect(page.getByRole('button', {name: /提交.*回答|前往回答/})).toHaveCount(0);
    await expect(page.getByRole('status').filter({hasText: '此提问已无法作答'})).toBeVisible();
    expect(host.posts).toHaveLength(0);
});

test('explicit drawer navigation leaves the directed route and opens the ordinary conversation', async ({page}) => {
    await server(page);
    await page.goto(workflowAnswerPath(target));
    await expect(page.locator('#decision-card-' + decisionId)).toBeFocused();
    await page.getByRole('button', {name: '项目与会话', exact: true}).click();
    const ordinaryRow = page.getByRole('dialog').locator('.conversation-item').filter({
        hasNot: page.locator('.conversation-review-dot'),
    });
    await expect(ordinaryRow).toHaveCount(1);
    const readingOrdinary = page.waitForResponse(response => response.url().includes(ordinaryId + '/events?limit='));
    await ordinaryRow.click();
    expect((await readingOrdinary).status()).toBe(200);
    await expect(page).toHaveURL('/');
    await expect(page.locator('.conversation-header .phase')).toHaveText('空闲');
    await expect(page.locator('.decision-card')).toHaveCount(0);
});
