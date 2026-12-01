/**
 * The rows and the browser-side REST stub that belong to `conversation-review.spec.ts` only.
 *
 * <p>T4 owns this file. `api-stub.ts` and `fixtures.ts` belong to the front-end developer, so two workers
 * never edit the same fixture; this stub answers exactly the surface this acceptance needs, answers 404
 * for every other `/api/**` path and records it under `unexpected`, so a route the page grew fails loudly.
 *
 * <p>The stub computes the server's facts rather than asserting them into the page:
 *
 * <ul>
 *   <li>`awaitingReview` = a decision that is still QUEUED with no answer, inside a run of *that same
 *       decision* that is RUNNING or WAITING (STOPPING is not answerable); a delivery state of SENDING
 *       means the answer was accepted and no longer lights the dot;</li>
 *   <li>a second DELETE of an already trashed conversation is 204 and keeps the original `deletedAt`;</li>
 *   <li>a delayed list answers the rows it read when the request started, and honours the abort signal
 *       unless a test deliberately asks it to ignore one;</li>
 *   <li>`lastUsedAt` moves only for a user action: `touch`, every accepted (non-replay) message and every
 *       accepted (non-replay) review answer. A replayed `Idempotency-Key` and a replayed answer return the
 *       stored receipt and change nothing; a message without `Idempotency-Key` is refused.</li>
 * </ul>
 *
 * <p>The fixture data also carries the fixed long content the interaction design (§7) requires: a ≥300
 * character Chinese label, a ≥500 character unspaced English label, a long URL, a four-line description,
 * a question containing the URL, and a form-style card next to the permission card.
 */
import type {components} from '../src/api/generated/contracts';
import type {RunFrame} from '../src/api/core';

type Schemas = components['schemas'];

/** A `ConversationView`; the three lifecycle fields are part of the frozen contract now. */
export type ReviewConversationRow = Schemas['ConversationView'];

export interface ReviewSnapshotRows {
    messages: Schemas['MessageView'][];
    decisions: Schemas['DecisionView'][];
    closedDecisions: Schemas['DecisionView'][];
    runs: Schemas['RunView'][];
}

/** One frame of the fake run stream; `delayMs` is how long to wait before writing it. */
export interface ReviewStreamFrame {
    revision: number;
    type: string;
    text?: string;
    delayMs?: number;
}

export interface ReviewFixtureData {
    session: Schemas['AuthSession'];
    projects: Schemas['ProjectView'][];
    providers: Schemas['ProviderView'][];
    attachmentPolicy: Schemas['AttachmentPolicyView'];
    queue: Schemas['QueueState'];
    catalog: Schemas['ProviderCatalogView'];
    /** The normal list, already in the server's order. */
    active: ReviewConversationRow[];
    trash: ReviewConversationRow[];
    snapshots: Record<string, ReviewSnapshotRows>;
    stream?: {conversationId: string; frames: ReviewStreamFrame[]};
    /** Stored frames per run for the bounded history JSON route; undefined means the run has none. */
    runEvents?: Record<string, RunFrame[]>;
    /** A decision that only becomes answerable after the page has been open for a while. */
    deferredAwaiting?: {conversationId: string; decisionId: string; afterMs: number};
}

export interface ReviewStubOptions {
    /** Force the touch answer's status (500 proves a failed touch neither reorders nor blocks reading). */
    touchStatus?: number;
    /** Force the delete answer's status; the default is the server rule (409 while a run is not ENDED). */
    deleteStatus?: number;
    /** Force the answer endpoint's status (a 500 keeps a still-answerable question lit). */
    answerStatus?: number;
    /** Fail the answer request at the transport layer: the page cannot know whether it was accepted. */
    answerNetworkError?: boolean;
    /** What an accepted answer leaves behind: SENDING (default) or DELIVERED. */
    answerDelivery?: 'SENDING' | 'DELIVERED';
    /** Force the message endpoint's status (a refused submit must not reorder anything). */
    submitStatus?: number;
    /** Fail the message request at the transport layer: an unconfirmed intent, not a success. */
    submitNetworkError?: boolean;
    /** Store the removal, then lose the response: the page must reconcile instead of guessing. */
    deleteApplyThenDrop?: boolean;
    /** Store the message admission (and its usage time), then lose the response. */
    submitApplyThenDrop?: boolean;
    /** Store the accepted answer, then lose the response: the page must re-read the decision. */
    answerApplyThenDrop?: boolean;
    /** Delay every project-list answer, so a stale read can land after a delete. */
    listDelayMs?: number;
    /** Delay every restore answer (the page must isolate a late result across a project switch). */
    restoreDelayMs?: number;
    /** Force the restore answer's status; the server does not restore anything in that case. */
    restoreStatus?: number;
    /** Fail the restore request at the transport layer before anything is stored. */
    restoreNetworkError?: boolean;
    /** Store the restore, then lose the response: the page cannot know the outcome and must reconcile. */
    restoreApplyThenDrop?: boolean;
    /** Per-request delays for the normal (non-trash) list, by request index; a later read stays fast. */
    activeListDelays?: number[];
    /** Fail every project-list answer with this status. */
    listStatus?: number;
    /** Resolve a delayed list even after its signal aborted: the page's own guard must drop it. */
    ignoreListAbort?: boolean;
}

/** One argument object, because `page.addInitScript` serialises exactly one value into the page. */
export interface ReviewStubPayload {
    data: ReviewFixtureData;
    options: ReviewStubOptions;
}

export const REVIEW_PROJECT_ID = '11111111-1111-4111-8111-111111111111';
export const REVIEW_SECOND_PROJECT_ID = '22222222-2222-4222-8222-222222222222';

/** The conversation that is selected when the page opens (newest `lastUsedAt`). */
export const NEWEST_CONVERSATION = 'c0000000-0000-4000-8000-000000000001';
/** Plain, oldest `lastUsedAt`, no running run: the sort baseline and the stored-markdown fixture. */
export const OLDEST_CONVERSATION = 'c0000000-0000-4000-8000-000000000002';
/** Long decision options (permission + form) and a stream that ends with an unclosed fence. */
export const MARKDOWN_CONVERSATION = 'c0000000-0000-4000-8000-000000000003';
/** Two answerable questions inside one running run. */
export const TWO_QUESTION_CONVERSATION = 'c0000000-0000-4000-8000-000000000004';
/** One answerable question inside one running run. */
export const SINGLE_QUESTION_CONVERSATION = 'c0000000-0000-4000-8000-000000000005';
/** An answer that is already accepted: SENDING, and therefore no red dot. */
export const SENDING_CONVERSATION = 'c0000000-0000-4000-8000-000000000006';
/** A question that only becomes answerable ~800ms after the page opened (list cadence probe). */
export const LATE_QUESTION_CONVERSATION = 'c0000000-0000-4000-8000-000000000007';
/** The only conversation of the second project: moving it away empties the selection. */
export const ONLY_SECOND_PROJECT_CONVERSATION = 'c0000000-0000-4000-8000-000000000008';
/** A very long title (with a URL): the list, the trash and the confirm dialog must keep it readable. */
export const LONG_TITLE_CONVERSATION = 'c0000000-0000-4000-8000-000000000009';
export const LONG_CONVERSATION_TITLE = '生产环境工作台重构验收：手机会话列表与标题在窄屏下的换行与裁切问题、完整标题弹层、导航抽屉与模型菜单的可用性回归检查记录，参考 '
    + 'https://example.com/production/workbench/approvals/very/long/path/segment?query=approval%3Dpending&token=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa';

export const LONG_OPTION_DECISION_ID = 'd0000000-0000-4000-8000-000000000001';
export const TWO_QUESTION_DECISION_IDS = ['d0000000-0000-4000-8000-000000000002',
    'd0000000-0000-4000-8000-000000000003'] as const;
export const SINGLE_QUESTION_DECISION_ID = 'd0000000-0000-4000-8000-000000000004';
export const SENDING_DECISION_ID = 'd0000000-0000-4000-8000-000000000005';
export const LATE_DECISION_ID = 'd0000000-0000-4000-8000-000000000006';
export const FORM_DECISION_ID = 'd0000000-0000-4000-8000-000000000007';
/** 真实原生选择题样本（2026-10-30 T1 实测帧）：一条 kind=question、3 选项带说明、allowText。 */
export const NATIVE_QUESTION_CONVERSATION = 'c0000000-0000-4000-8000-00000000000a';export const NATIVE_QUESTION_DECISION_ID = 'd0000000-0000-4000-8000-000000000008';
export const NATIVE_QUESTION = '太阳系中，哪颗行星的一天（自转一周）比它的一年（绕太阳公转一周）还长？';
/** 秘密输入题（isSecret=true）：密码框 + 摘要只能说“已填写”，不得回显内容。 */
export const SECRET_QUESTION_CONVERSATION = 'c0000000-0000-4000-8000-00000000000b';
export const SECRET_QUESTION_DECISION_ID = 'd0000000-0000-4000-8000-000000000009';

/**
 * 混合表单：一题选项 + 一题只写文本。题目 key 带空格（`scope choice` / `note text`），
 * 因为原生 schema 的 `question.id` 只是 string、不排除空白——DOM 锚点 id 必须自己编码，
 * 而协议 key 与提交 body 仍用原值。
 */
export const MIXED_FORM_CONVERSATION = 'c0000000-0000-4000-8000-00000000000c';
export const MIXED_FORM_DECISION_ID = 'd0000000-0000-4000-8000-00000000000a';
export const MIXED_FORM_PICK_ID = 'scope choice';
export const MIXED_FORM_NOTE_ID = 'note text';
export const MIXED_FORM_PICK_QUESTION = '先选一个执行范围，再补一句说明。';
export const MIXED_FORM_NOTE_QUESTION = '结果里要不要附一条说明？';

/**
 * SSE 归属回归专用的一对会话：**两个会话各有自己的 run**（不像其它 fixture 共用 RUNNING_RUN_ID），
 * 否则“会话 B 的 path + 会话 A 的 run”在 fixture 里看起来也是合法 tuple，就测不出交错。
 * 两个会话都没有决策，不影响其它用例。
 */
export const SSE_SOURCE_CONVERSATION = 'c0000000-0000-4000-8000-00000000000d';
export const SSE_SOURCE_RUN_ID = 'a0000000-0000-4000-8000-00000000000d';
export const SSE_TARGET_CONVERSATION = 'c0000000-0000-4000-8000-00000000000e';
export const SSE_TARGET_RUN_ID = 'a0000000-0000-4000-8000-00000000000e';

export const LONG_OPTION_URL = 'https://example.com/production/workbench/approvals/very/long/path/segment/that/has/no/break/opportunity?query=approval%3Dpending&token=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa';
/** ≥300 个中文字符，无空格：中文自然换行即可容纳。 */
export const LONG_OPTION_ZH = `仅本次允许：${'在生产环境工作台重构验收项目里执行这条命令并等待完整输出'.repeat(12)}`;
/** ≥500 个无空格 ASCII 字符：只能靠断词容纳，省略号或内滚动都不算通过。 */
export const LONG_OPTION_EN = 'alwaysAllowThisExactCommandForEveryFutureRunWithoutAskingAgain'.repeat(9);
/** 四行说明：显式换行必须保留，最后一行是长 URL。 */
export const LONG_OPTION_DESCRIPTION = '影响范围：只影响这一次执行。\n副作用：会在项目目录写入 node_modules 与构建产物。\n'
    + `回滚：可以用 git status 检查，必要时手动清理。\n参考：${LONG_OPTION_URL}`;
/** 问题正文含长 URL 且至少三行。 */
export const LONG_QUESTION = '权限：这条命令会在生产环境工作台仓库里执行，请先确认影响范围再决定是否允许。\n'
    + '如果只是读取文件，可以选“仅本次允许”。\n'
    + `参考链接：${LONG_OPTION_URL}`;

/** The complete text both the stream and the stored message carry; the stream writes it in pieces. */
export const STREAMED_MARKDOWN = '## 流式回答\n\n| 列 | 值 |\n| --- | --- |\n| a | 1 |\n\n```ts\nconst streaming = true;\n```\n';

/** Raw HTML and a dangerous protocol: neither may become markup or a clickable link. */
export const HOSTILE_MARKDOWN = '原始 HTML 必须当文本显示：<img src=x onerror="window.__reviewPwned = 1">\n\n'
    + '危险链接：[点我](javascript:window.__reviewPwned = 2)\n\n'
    + '安全链接：[示例](https://example.com/ok)\n';

export const STORED_MARKDOWN = '## 需求\n\n| 项目 | 值 |\n| --- | --- |\n| 排序 | lastUsedAt |\n| 删除 | 回收站 |\n\n'
    + `| 环境 | 令牌 |\n| --- | --- |\n| 生产 | ${LONG_OPTION_EN} |\n\n`
    + '- 一级\n  - 嵌套\n- [x] 已完成\n\n```ts\nconst stored = true;\n```\n\n> 引用一段说明\n\n'
    + '~~删除线~~ **粗体** *斜体* 和 [链接](https://example.com/ok)\n\n'
    + `普通长单词：${LONG_OPTION_EN}\n`;

const NOW = '2026-10-29T06:00:00Z';
const RUNNING_RUN_ID = 'a0000000-0000-4000-8000-000000000001';

function row(conversationId: string, projectId: string, title: string, lastUsedAt: string,
             extra: Partial<ReviewConversationRow> = {}): ReviewConversationRow {
    return {
        conversationId,
        projectId,
        providerId: 'codex',
        title,
        titleSource: 'MANUAL',
        modelId: 'gpt-5-codex',
        thoughtLevel: 'high',
        executionState: 'LEGACY',
        executionRevision: 2,
        executionLockedAt: null,
        executionLockedByRunId: null,
        archived: false,
        createdAt: '2026-10-20T08:00:00Z',
        updatedAt: lastUsedAt,
        lastUsedAt,
        deletedAt: null,
        awaitingReview: false,
        ...extra,
    };
}

function message(conversationId: string, ordinal: number, role: 'user' | 'agent', body: string,
                 runId: string | null = null): Schemas['MessageView'] {
    return {
        messageId: `b0000000-0000-4000-8000-${String(ordinal).padStart(12, '0')}`,
        conversationId,
        runId,
        role,
        body,
        ordinal,
        runRevision: runId ? 1 : null,
        createdAt: ordinal === 1 ? '2026-10-29T05:50:00Z' : '2026-10-29T05:51:00Z',
        attachments: [],
    };
}

function runningRun(conversationId: string, state: Schemas['RunView']['state'] = 'RUNNING',
                    runId: string = RUNNING_RUN_ID):
    Schemas['RunView'] {
    return {
        runId,
        projectId: REVIEW_PROJECT_ID,
        conversationId,
        admissionSeq: 1,
        state,
        endReason: null,
        revision: 1,
        outputComplete: false,
        startedAt: '2026-10-29T05:55:00Z',
        stopRequestedAt: null,
        stoppedAt: null,
        endedAt: null,
    };
}

function decision(decisionId: string, runId: string, question: string,
                  options: {id: string; label: string; description?: string}[],
                  deliveryState: Schemas['DecisionView']['deliveryState'] = 'QUEUED'):
    Schemas['DecisionView'] {
    return {
        decisionId,
        runId,
        kind: 'toolPermission',
        question,
        options,
        deliveryState,
        requestedAt: '2026-10-29T05:52:00Z',
        answeredAt: deliveryState === 'QUEUED' ? null : '2026-10-29T05:53:00Z',
    };
}

/**
 * 一条**真实形状**的选择题（2026-10-30 T1 实测的 `item/tool/requestUserInput` 规范化后的形状）。
 *
 * <p>原生帧：`questions:[{id,header,question,isOther,isSecret,options:[{label,description}]}]`，
 * `isBlocking:false`。canonical Decision 为 `kind:'question'`，`questions[].options[]` 带稳定 id，
 * `isOther` 规范化为 `allowText`。这里只把原生字符串原样搬过来，不添加题目/选项。
 */
function nativeQuestionDecision(decisionId: string, runId: string): Schemas['DecisionView'] {
    return {
        decisionId,
        runId,
        kind: 'question',
        question: NATIVE_QUESTION,
        questions: [{
            id: 'astronomy_quiz',
            header: '天文小测',
            question: NATIVE_QUESTION,
            allowText: true,
            isSecret: false,
            options: [
                {id: '0', label: 'A. 水星', description: '最靠近太阳的行星。'},
                {id: '1', label: 'B. 金星', description: '天空中常见的明亮行星。'},
                {id: '2', label: 'C. 火星', description: '表面呈红色的行星。'},
            ],
        }],
        deliveryState: 'QUEUED',
        requestedAt: '2026-10-30T05:52:00Z',
        answeredAt: null,
    };
}

/** 秘密输入题：`isSecret` 的原生问题（密码输入）。 */
function secretQuestionDecision(decisionId: string, runId: string): Schemas['DecisionView'] {
    return {
        decisionId,
        runId,
        kind: 'question',
        question: '请输入部署密码（仅用于本次任务，不会显示在对话里）。',
        questions: [{
            id: 'deploy_password',
            header: '部署凭据',
            question: '请输入部署密码（仅用于本次任务，不会显示在对话里）。',
            allowText: true,
            isSecret: true,
            options: [],
        }],
        deliveryState: 'QUEUED',
        requestedAt: '2026-10-30T06:10:00Z',
        answeredAt: null,
    };
}

/** A form: several questions answered by one submission (design §5.1). */
/** 混合表单的决策：一题选项 + 一题自由文本，两个 key 都带空格。 */
function mixedFormDecision(decisionId: string, runId: string): Schemas['DecisionView'] {
    return {
        decisionId,
        runId,
        kind: 'form',
        question: MIXED_FORM_PICK_QUESTION,
        questions: [
            {
                id: MIXED_FORM_PICK_ID,
                header: '范围',
                question: MIXED_FORM_PICK_QUESTION,
                allowText: false,
                options: [{id: 'scope-once', label: '仅本次允许'}, {id: 'scope-deny', label: '拒绝'}],
            },
            {
                id: MIXED_FORM_NOTE_ID,
                header: '说明',
                question: MIXED_FORM_NOTE_QUESTION,
                allowText: true,
                options: [],
            },
        ],
        deliveryState: 'QUEUED',
        requestedAt: '2026-10-29T05:52:45Z',
        answeredAt: null,
    };
}

function formDecision(decisionId: string, runId: string): Schemas['DecisionView'] {    return {
        decisionId,
        runId,
        kind: 'form',
        question: LONG_QUESTION,
        questions: [
            {
                id: 'q-scope',
                header: '表单：执行范围',
                question: LONG_QUESTION,
                allowText: false,
                options: [
                    {id: 'f-zh', label: LONG_OPTION_ZH, description: LONG_OPTION_DESCRIPTION},
                    {id: 'f-en', label: LONG_OPTION_EN, description: LONG_OPTION_URL},
                ],
            },
            {
                id: 'q-note',
                header: '表单：补充说明',
                question: '要不要在结果里附一条说明？',
                allowText: false,
                options: [
                    {id: 'q2-long', label: LONG_OPTION_EN, description: LONG_OPTION_DESCRIPTION},
                    {id: 'q2-none', label: '不需要'},
                ],
            },
        ],
        deliveryState: 'QUEUED',
        requestedAt: '2026-10-29T05:52:30Z',
        answeredAt: null,
    };
}

const PLAIN_OPTIONS = [
    {id: 'opt-allow', label: '仅本次允许'},
    {id: 'opt-deny', label: '拒绝'},
];

/**
 * A fresh copy of every row the suite reads. Called once per test, because the stub mutates its own
 * clone: `lastUsedAt` moves, rows enter and leave the trash, decisions get answered.
 */
export function reviewFixtures(): ReviewFixtureData {
    const active: ReviewConversationRow[] = [
        row(NEWEST_CONVERSATION, REVIEW_PROJECT_ID, '最活跃的会话：没有提问', '2026-10-29T09:00:00Z'),
        row(SENDING_CONVERSATION, REVIEW_PROJECT_ID, '回答已提交：等待送达', '2026-10-29T08:00:00Z'),
        row(TWO_QUESTION_CONVERSATION, REVIEW_PROJECT_ID, '两处待回答的提问', '2026-10-29T07:30:00Z'),
        row(SINGLE_QUESTION_CONVERSATION, REVIEW_PROJECT_ID, '单个待回答的提问', '2026-10-29T07:00:00Z'),
        row(LATE_QUESTION_CONVERSATION, REVIEW_PROJECT_ID, '后来才出现的提问', '2026-10-29T06:30:00Z'),
        row(MARKDOWN_CONVERSATION, REVIEW_PROJECT_ID, 'Markdown 与长选项验收', '2026-10-29T06:00:00Z'),
        row(NATIVE_QUESTION_CONVERSATION, REVIEW_PROJECT_ID, '原生选择题：天文小测', '2026-10-29T06:15:00Z'),
        row(SECRET_QUESTION_CONVERSATION, REVIEW_PROJECT_ID, '秘密输入：部署密码', '2026-10-29T06:20:00Z'),
        row(MIXED_FORM_CONVERSATION, REVIEW_PROJECT_ID, '混合表单：选项加一句说明', '2026-10-29T06:10:00Z'),
        row(SSE_SOURCE_CONVERSATION, REVIEW_PROJECT_ID, 'SSE 归属：来源会话', '2026-10-29T06:05:00Z'),
        row(SSE_TARGET_CONVERSATION, REVIEW_PROJECT_ID, 'SSE 归属：目标会话', '2026-10-29T06:04:00Z'),
        row(OLDEST_CONVERSATION, REVIEW_PROJECT_ID, '排序基线：最早使用的会话', '2026-10-29T05:00:00Z'),
        row(ONLY_SECOND_PROJECT_CONVERSATION, REVIEW_SECOND_PROJECT_ID, '第二项目里唯一的会话',
            '2026-10-29T04:00:00Z'),
        row(LONG_TITLE_CONVERSATION, REVIEW_PROJECT_ID, LONG_CONVERSATION_TITLE, '2026-10-29T03:30:00Z'),
    ];

    const snapshots: Record<string, ReviewSnapshotRows> = {
        [NEWEST_CONVERSATION]: {
            messages: [message(NEWEST_CONVERSATION, 1, 'user', '先把这一轮的约束记下来。'),
                message(NEWEST_CONVERSATION, 2, 'agent', '已记录：没有提问，也不需要回答。')],
            decisions: [], closedDecisions: [], runs: [],
        },
        [OLDEST_CONVERSATION]: {
            messages: [{...message(OLDEST_CONVERSATION, 1, 'user', '这条会话只用来检查排序。'),
                attachments: [{
                    attachmentId: 'e0000000-0000-4000-8000-000000000001',
                    fileName: '验收记录.txt',
                    kind: 'file',
                    mime: 'text/plain',
                    sizeBytes: 128,
                    sha256: 'c0ffee',
                    status: 'READY',
                    expiresAt: '2026-10-30T06:00:00Z',
                }]},
                message(OLDEST_CONVERSATION, 2, 'agent', STORED_MARKDOWN),
                message(OLDEST_CONVERSATION, 3, 'agent', HOSTILE_MARKDOWN),
                // The same text the stream writes: the parity check compares the two renders.
                message(OLDEST_CONVERSATION, 4, 'agent', STREAMED_MARKDOWN)],
            decisions: [], closedDecisions: [], runs: [],
        },
        [MARKDOWN_CONVERSATION]: {
            messages: [message(MARKDOWN_CONVERSATION, 1, 'user', '把这条命令执行一下，选项都写得很长。'),
                message(MARKDOWN_CONVERSATION, 2, 'agent', '命令需要确认后才会执行。')],
            decisions: [
                decision(LONG_OPTION_DECISION_ID, RUNNING_RUN_ID, LONG_QUESTION, [
                    {id: 'opt-zh', label: LONG_OPTION_ZH, description: LONG_OPTION_DESCRIPTION},
                    {id: 'opt-en', label: LONG_OPTION_EN, description: LONG_OPTION_URL},
                    {id: 'opt-url', label: LONG_OPTION_URL, description: '链接选项'},
                ]),
                formDecision(FORM_DECISION_ID, RUNNING_RUN_ID),
            ],
            closedDecisions: [],
            runs: [runningRun(MARKDOWN_CONVERSATION)],
        },
        [TWO_QUESTION_CONVERSATION]: {
            messages: [message(TWO_QUESTION_CONVERSATION, 1, 'user', '两个问题要一起回答完。')],
            decisions: [
                decision(TWO_QUESTION_DECISION_IDS[0], RUNNING_RUN_ID, '第一条命令可以执行吗？', PLAIN_OPTIONS),
                decision(TWO_QUESTION_DECISION_IDS[1], RUNNING_RUN_ID, '第二条命令可以执行吗？', PLAIN_OPTIONS),
            ],
            closedDecisions: [], runs: [runningRun(TWO_QUESTION_CONVERSATION)],
        },
        [SINGLE_QUESTION_CONVERSATION]: {
            messages: [message(SINGLE_QUESTION_CONVERSATION, 1, 'user', '只有一个问题。')],
            decisions: [decision(SINGLE_QUESTION_DECISION_ID, RUNNING_RUN_ID, '这个文件可以改吗？',
                PLAIN_OPTIONS)],
            closedDecisions: [], runs: [runningRun(SINGLE_QUESTION_CONVERSATION)],
        },
        [NATIVE_QUESTION_CONVERSATION]: {
            messages: [message(NATIVE_QUESTION_CONVERSATION, 1, 'user', '随机出个天文相关的选择题。')],
            decisions: [nativeQuestionDecision(NATIVE_QUESTION_DECISION_ID, RUNNING_RUN_ID)],
            closedDecisions: [], runs: [runningRun(NATIVE_QUESTION_CONVERSATION)],
        },
        [SECRET_QUESTION_CONVERSATION]: {
            messages: [message(SECRET_QUESTION_CONVERSATION, 1, 'user', '需要你输入一个部署密码。')],
            decisions: [secretQuestionDecision(SECRET_QUESTION_DECISION_ID, RUNNING_RUN_ID)],
            closedDecisions: [], runs: [runningRun(SECRET_QUESTION_CONVERSATION)],
        },
        [MIXED_FORM_CONVERSATION]: {
            messages: [message(MIXED_FORM_CONVERSATION, 1, 'user', '先选范围，再写一句说明。')],
            decisions: [mixedFormDecision(MIXED_FORM_DECISION_ID, RUNNING_RUN_ID)],
            closedDecisions: [], runs: [runningRun(MIXED_FORM_CONVERSATION)],
        },
        [SSE_SOURCE_CONVERSATION]: {
            messages: [message(SSE_SOURCE_CONVERSATION, 1, 'user', '来源会话先跑一轮。')],
            decisions: [], closedDecisions: [],
            runs: [runningRun(SSE_SOURCE_CONVERSATION, 'RUNNING', SSE_SOURCE_RUN_ID)],
        },
        [SSE_TARGET_CONVERSATION]: {
            messages: [message(SSE_TARGET_CONVERSATION, 1, 'user', '目标会话也跑一轮。')],
            decisions: [], closedDecisions: [],
            runs: [runningRun(SSE_TARGET_CONVERSATION, 'RUNNING', SSE_TARGET_RUN_ID)],
        },
        [SENDING_CONVERSATION]: {
            messages: [message(SENDING_CONVERSATION, 1, 'user', '这条回答已经提交了。'),
                message(SENDING_CONVERSATION, 2, 'agent', '正在把回答送出去。')],
            decisions: [decision(SENDING_DECISION_ID, RUNNING_RUN_ID, '已经回答过的问题？', PLAIN_OPTIONS,
                'SENDING')],
            closedDecisions: [], runs: [runningRun(SENDING_CONVERSATION)],
        },
        [LATE_QUESTION_CONVERSATION]: {
            messages: [message(LATE_QUESTION_CONVERSATION, 1, 'user', '这条会话先没有提问。')],
            // DELIVERED is not answerable: the dot appears only when the deferred flip makes it QUEUED.
            decisions: [decision(LATE_DECISION_ID, RUNNING_RUN_ID, '稍后才需要回答的问题？', PLAIN_OPTIONS,
                'DELIVERED')],
            closedDecisions: [], runs: [runningRun(LATE_QUESTION_CONVERSATION)],
        },
        [ONLY_SECOND_PROJECT_CONVERSATION]: {
            messages: [message(ONLY_SECOND_PROJECT_CONVERSATION, 1, 'user', '第二项目的会话。')],
            decisions: [], closedDecisions: [], runs: [],
        },
        [LONG_TITLE_CONVERSATION]: {
            messages: [message(LONG_TITLE_CONVERSATION, 1, 'user', '这条会话的标题很长，用来检查列表与回收站的换行。')],
            decisions: [], closedDecisions: [], runs: [],
        },
    };

    return {
        session: {
            actorId: '99999999-9999-4999-8999-999999999999',
            csrfToken: 'conversation-review-csrf',
            expiresAt: '2026-10-30T06:00:00Z',
            authenticated: true,
        },
        projects: [
            {
                projectId: REVIEW_PROJECT_ID,
                name: '生产环境工作台重构验收项目',
                canonicalDirectory: '/srv/agentsmaster/projects/conversation-review',
                origin: null,
                defaultProviderId: 'codex',
                defaultModelId: 'gpt-5-codex',
                pinned: true,
            },
            {
                projectId: REVIEW_SECOND_PROJECT_ID,
                name: '支付网关回归与发布检查',
                canonicalDirectory: '/srv/agentsmaster/projects/payment-gateway',
                origin: null,
                defaultProviderId: 'codex',
                defaultModelId: 'gpt-5-codex',
                pinned: false,
            },
        ],
        providers: [{
            providerId: 'codex',
            displayName: 'Codex CLI',
            protocol: 'codex-app-server',
            executable: 'codex',
            supportedApprovalModes: ['on-request', 'read-only', 'full-access'],
        }],
        attachmentPolicy: {
            maxFilesPerMessage: 8,
            maxFileBytes: 10_485_760,
            maxMessageBytes: 33_554_432,
            maxImageBytes: 4_194_304,
            draftTtlSeconds: 86_400,
            imageMimeTypes: ['image/png', 'image/jpeg', 'image/webp'],
            fileExtensions: ['.zip', '.tar', '.gz', '.tgz', '.txt', '.md', '.json', '.yaml', '.csv', '.log',
                '.ts', '.tsx', '.js', '.py', '.java', '.sql', '.svg'],
        },
        queue: {
            paused: false,
            ready: true,
            queuedRuns: 0,
            occupyingRuns: 0,
            pendingCleanupRuns: 0,
            dispatched: 1,
        },
        catalog: {
            providerId: 'codex',
            state: 'READY',
            stale: false,
            error: null,
            modelId: null,
            cliVersion: '0.162.1',
            source: 'model-list',
            observedAt: NOW,
            models: [{id: 'gpt-5-codex', label: 'GPT-5 Codex', description: null, isDefault: true,
                thoughtLevels: [{id: 'high', label: '高', description: null, isDefault: true}]}],
            thoughtLevels: [{id: 'high', label: '高', description: null, isDefault: true}],
        },
        active,
        trash: [],
        snapshots,
        stream: {
            conversationId: MARKDOWN_CONVERSATION,
            frames: [
                {revision: 1, type: 'run.text.delta', text: '## 流式回答\n\n| 列 | 值 |\n| --- | --- |\n| a | 1 |\n\n'},
                // The fence is opened and never closed inside this frame: an unfinished stream must still
                // show every character and must not throw.
                {revision: 2, type: 'run.text.delta', text: '```ts\nconst streaming = true;', delayMs: 250},
                {revision: 3, type: 'run.text.delta', text: '\n```\n', delayMs: 900},
            ],
        },
    };
}

/** What the spec reads back from the page: requests, their answers and the server-side mutations. */
export interface ReviewStubState {
    calls: string[];
    unexpected: string[];
    touches: {conversationId: string; status: number}[];
    deletes: {conversationId: string; status: number}[];
    restores: string[];
    restoreAttempts: {conversationId: string; status: number; applied: boolean}[];
    answers: {decisionId: string; body: unknown; status: number}[];
    submissions: {conversationId: string; body: {text?: string}; key: string | null; replay: boolean}[];
    lists: {deleted: boolean; startedAt: number; resolvedAt: number | null; ids: string[]}[];
    /** Every answer of a project-list request, including held and released ones. */
    listResponses: {id: number; kind: 'active' | 'trash'; projectId: string; status: number;
        ids: string[]; held: boolean; startedAt: number; resolvedAt: number | null;
        /** 被挂起的读取：页面真正消费完正文的时刻（区分“已放行”与“已消费”）。 */
        bodyReadAt: number | null}[];
    snapshotHolds: number[];
    /** Every answer request that reached the stub, before any hold or acceptance. */
    answerRequests: {decisionId: string; at: number}[];
    /** Every run stream the page opened, and whether it was cancelled or closed. */
    streams: {conversationId: string; runId: string; openedAt: number; cancelledAt: number | null;
        closedAt: number | null}[];
    listInFlight: number;
    pageProblems: string[];
    /** Every write to `lastUsedAt`, with what caused it: a user action, never a background event. */
    stamps: {conversationId: string; source: 'touch' | 'message' | 'answer'; lastUsedAt: string}[];
}

/**
 * Installs the stub. Playwright serialises this function into the page, so it only uses its parameters
 * and browser globals — no imports, no closure over this module.
 */
export function installReviewStub({data, options}: ReviewStubPayload): void {
    const state: ReviewStubState = {
        calls: [], unexpected: [], touches: [], deletes: [], restores: [], restoreAttempts: [], answers: [],
        answerRequests: [],
        submissions: [], lists: [], listResponses: [], streams: [], snapshotHolds: [], listInFlight: 0,
        pageProblems: [], stamps: [],
    };
    (window as unknown as {__review: ReviewStubState}).__review = state;

    /**
     * The test-side controls: the spec needs to hold a response that is already decided (a stale list, a
     * touch answered out of order) and release it later, and to arm a one-shot failure for one project and
     * one list kind. Everything here is driven from the page, so the timing is the test's, not a timer's.
     */
    const heldLists = new Map<number, () => void>();
    const heldTouches = new Map<string, () => void>();
    const pendingListFailures: {projectId: string; kind: 'active' | 'trash'; status: number}[] = [];
    let holdListRemaining = 0;
    let holdListKind: 'active' | 'trash' | null = null;
    let holdTouches = false;
    let holdAnswers = false;
    let pendingSnapshotFailures = 0;
    let holdSnapshotRemaining = 0;
    const heldSnapshots = new Map<number, () => void>();
    let holdBeforeAccept = false;
    const heldBeforeAccept = new Map<string, (mode: 'accept' | 'unknown') => void>();
    const heldAnswers = new Map<string, (mode: 'ok' | 'unknown') => void>();
    const control = {
        holdNextLists(count: number, kind?: 'active' | 'trash') {
            holdListRemaining = count;
            holdListKind = kind ?? null;
        },
        releaseLists() {
            for (const release of [...heldLists.values()]) release();
            heldLists.clear();
        },
        /**
         * 按请求 id 只释放一个被挂起的列表读取。
         *
         * <p>未知恢复的对账要能被观测：旧的在飞读取与新发的对账读必须分别持有、分别释放，
         * 不能一把 `releaseLists` 把两者同时放回，否则测试无法区分“新读到了什么”和“旧 body 是否回写”。
         */
        releaseList(id: number) {
            const release = heldLists.get(id);
            if (!release) return false;
            heldLists.delete(id);
            release();
            return true;
        },
        failNextList(projectId: string, kind: 'active' | 'trash', status: number) {
            pendingListFailures.push({projectId, kind, status});
        },
        holdTouchResponses() {
            holdTouches = true;
        },
        holdAnswerResponses() {
            holdAnswers = true;
        },
        /** Resolve a held answer as accepted ('ok') or as a lost response ('unknown'). */
        releaseAnswer(decisionId: string, mode: 'ok' | 'unknown') {
            const release = heldAnswers.get(decisionId);
            if (!release) return false;
            heldAnswers.delete(decisionId);
            release(mode);
            return true;
        },
        /** Fail the next N snapshot reads (the re-read after an unknown outcome). */
        failNextSnapshots(count: number) {
            pendingSnapshotFailures = count;
        },
        /** Hold the next N snapshot reads; `releaseSnapshots` answers them with what they read. */
        holdNextSnapshots(count: number) {
            holdSnapshotRemaining = count;
        },
        releaseSnapshots() {
            for (const release of [...heldSnapshots.values()]) release();
            heldSnapshots.clear();
        },
        /** Hold an answer *before* it is accepted, so the server still reports QUEUED meanwhile. */
        holdAnswerBeforeAccept() {
            holdBeforeAccept = true;
        },
        releaseAnswerBeforeAccept(decisionId: string, mode: 'accept' | 'unknown') {
            const release = heldBeforeAccept.get(decisionId);
            if (!release) return false;
            heldBeforeAccept.delete(decisionId);
            release(mode);
            return true;
        },
        releaseTouch(conversationId: string) {
            const release = heldTouches.get(conversationId);
            if (!release) return false;
            heldTouches.delete(conversationId);
            release();
            return true;
        },
        releaseAllTouches() {
            for (const release of [...heldTouches.values()]) release();
            heldTouches.clear();
        },
        heldListIds(): number[] {
            return [...heldLists.keys()];
        },
        /** A newer server fact for this row: new title / newer lastUsedAt / an answerable question. */
        renameRow(conversationId: string, title: string) {
            const item = data.active.find(entry => entry.conversationId === conversationId);
            if (!item) return false;
            item.title = title;
            item.titleSource = 'MANUAL';
            return true;
        },
        bumpRowTime(conversationId: string) {
            const item = data.active.find(entry => entry.conversationId === conversationId);
            if (!item) return false;
            touchRow(item, 'touch');
            return true;
        },
        makeReviewable(conversationId: string) {
            const rows = data.snapshots[conversationId];
            if (!rows) return false;
            const runId = 'a0000000-0000-4000-8000-0000000000aa';
            rows.runs = [{runId, projectId: data.projects[0].projectId, conversationId, admissionSeq: 9,
                state: 'RUNNING', endReason: null, revision: 0, outputComplete: false,
                startedAt: new Date().toISOString(), stopRequestedAt: null, stoppedAt: null,
                endedAt: null}, ...rows.runs];
            rows.decisions = [{decisionId: 'd0000000-0000-4000-8000-0000000000aa', runId,
                kind: 'toolPermission', question: '另一个标签页新提出的问题？',
                options: [{id: 'x-allow', label: '允许'}, {id: 'x-deny', label: '拒绝'}],
                deliveryState: 'QUEUED', requestedAt: new Date().toISOString(), answeredAt: null},
                ...rows.decisions];
            return true;
        },
        /** Another tab moved the (restored) conversation back into the trash. */
        retrash(conversationId: string) {
            const item = data.active.find(entry => entry.conversationId === conversationId)
                ?? data.trash.find(entry => entry.conversationId === conversationId);
            if (!item) return false;
            item.deletedAt = stamp();
            data.active = data.active.filter(entry => entry.conversationId !== conversationId);
            data.trash = [item, ...data.trash.filter(entry => entry.conversationId !== conversationId)];
            return true;
        },
        /** Close the conversation's runs so a delete is allowed (a RUNNING run is 409 by design). */
        endRuns(conversationId: string, reason: 'COMPLETED' | 'FAILED' = 'COMPLETED') {
            for (const rows of Object.values(data.snapshots)) {
                for (const run of rows.runs) {
                    if (run.conversationId !== conversationId) continue;
                    run.state = 'ENDED';
                    run.endReason = reason;
                    run.outputComplete = reason === 'COMPLETED';
                    run.endedAt = new Date().toISOString();
                }
            }
        },
    };
    (window as unknown as {__reviewControl: typeof control}).__reviewControl = control;
    window.addEventListener('error', event => state.pageProblems.push(String(event.message)));
    window.addEventListener('unhandledrejection', event => state.pageProblems.push(String(event.reason)));

    const json = (status: number, body: unknown) => new Response(JSON.stringify(body), {
        status, headers: {'Content-Type': 'application/json'},
    });
    const errorBody = (code: string, message: string) => ({code, message, retryable: false});
    const notFound = (what: string) => json(404, errorBody('NOT_FOUND', `review fixture: ${what}`));
    const noContent = () => new Response(null, {status: 204});
    /**
     * 被挂起的列表读取：包住这个 Response 的 **text()**，页面（`http-client.mjs` 的 `parseBody`）真正读完正文后
     * 才记标记。
     *
     * <p>不能靠 ReadableStream 的 `pull`：默认排队策略会在没有消费者时预拉取入队，标记就不再代表消费。
     * 这里只在 held 的响应上包一层，且只在**读取成功之后**标记，所以 `bodyReadAt` = 正文消费完成。
     */
    const observedJson = (status: number, body: unknown, mark: () => void): Response => {
        const response = json(status, body);
        const readText = response.text.bind(response);
        response.text = async () => {
            const text = await readText();
            mark();
            return text;
        };
        return response;
    };

    let clock = Date.parse('2026-10-29T10:00:00Z');
    /** The server's clock, monotonic: an accepted action always sorts above everything already written. */
    const stamp = () => new Date(clock += 60_000).toISOString();

    /** What "this conversation is still waiting for a person" means, per decision and per run. */
    const answerable = (conversationId: string): boolean => {
        const rows = data.snapshots[conversationId];
        if (!rows) return false;
        const askable = new Set(rows.runs
            .filter(run => run.state === 'RUNNING' || run.state === 'WAITING')
            .map(run => run.runId));
        if (askable.size === 0) return false;
        return rows.decisions.some(item => askable.has(item.runId)
            && item.deliveryState === 'QUEUED' && !item.answer);
    };

    /** `lastUsedAt DESC, createdAt DESC, conversationId` — the order the page must show as returned. */
    const order = (list: ReviewConversationRow[]) => list
        .slice()
        .sort((left, right) => (right.lastUsedAt ?? '').localeCompare(left.lastUsedAt ?? '')
            || (right.createdAt ?? '').localeCompare(left.createdAt ?? '')
            || left.conversationId.localeCompare(right.conversationId));

    const view = (item: ReviewConversationRow): ReviewConversationRow => ({
        ...item, awaitingReview: answerable(item.conversationId),
    });

    /** A user action moved this conversation to the top; the server owns the timestamp. */
    const touchRow = (item: ReviewConversationRow, source: 'touch' | 'message' | 'answer' = 'touch') => {
        item.lastUsedAt = stamp();
        item.updatedAt = item.lastUsedAt;
        state.stamps.push({conversationId: item.conversationId, source, lastUsedAt: item.lastUsedAt});
    };

    if (data.deferredAwaiting) {
        const deferred = data.deferredAwaiting;
        window.setTimeout(() => {
            const target = data.snapshots[deferred.conversationId]?.decisions
                .find(item => item.decisionId === deferred.decisionId);
            if (!target) return;
            target.deliveryState = 'QUEUED';
            target.answer = null;
            target.answeredAt = null;
        }, deferred.afterMs);
    }

    /** Replays keyed by `Idempotency-Key`: the second POST is the same admission, not a second one. */
    const messageReplays = new Map<string, {body: unknown; receipt: Record<string, unknown>}>();
    let queuedRunSeq = 0;

    /**
     * The dedicated fixture's copy of `DecisionAnswerNormalizer`: validate exactly one valid choice per
     * stored question, and answer with the canonical stored shape (`{kind:'questions', answers:{q:[label
     * or text]}}`, or the legacy `{optionId}` / `{kind:'permission', optionId}`).
     */
    type StoredAnswer =
        | {optionId: string}
        | {kind: 'permission'; optionId: string}
        | {kind: 'questions'; answers: Record<string, string[]>};
    type NormalizeResult = {ok: true; stored: StoredAnswer} | {ok: false};
    const normalizeAnswer = (target: Schemas['DecisionView'], answer: unknown): NormalizeResult => {
        const submitted = answer as {answers?: Record<string, unknown>; optionId?: unknown} | null;
        const questions = (target.questions ?? []).map(question => ({
            id: question.id,
            allowText: question.allowText === true,
            options: question.options ?? [],
        }));
        if (questions.length > 0) {
            const answersInput = submitted?.answers;
            if (!answersInput || typeof answersInput !== 'object' || Array.isArray(answersInput)) return {ok: false};
            const expected = questions.map(question => question.id);
            const actual = Object.keys(answersInput);
            if (actual.length !== expected.length || !expected.every(id => Object.hasOwn(answersInput, id))) {
                return {ok: false};
            }
            const answers: Record<string, string[]> = {};
            for (const question of questions) {
                // A question id is an opaque string, so read it as an own property only.
                const value = Object.hasOwn(answersInput, question.id)
                    ? answersInput[question.id] as {optionId?: unknown; text?: unknown} | null : null;
                if (!value || typeof value !== 'object') return {ok: false};
                const hasOption = Object.hasOwn(value, 'optionId');
                const hasText = Object.hasOwn(value, 'text');
                if (hasOption === hasText) return {ok: false};
                if (hasOption) {
                    const offered = question.options.find(option => option.id === value.optionId);
                    if (!offered) return {ok: false};
                    answers[question.id] = [offered.label];
                } else {
                    const text = value.text;
                    if (!question.allowText || typeof text !== 'string' || text.trim().length === 0) return {ok: false};
                    answers[question.id] = [text];
                }
            }
            return {ok: true, stored: {kind: 'questions', answers}};
        }
        // A row without a stored form keeps its historical single-answer encoding.
        const requested = typeof submitted?.optionId === 'string' ? submitted.optionId : null;
        if (!requested) return {ok: false};
        const options = target.options ?? [];
        if (options.length > 0 && !options.some(option => option.id === requested)) return {ok: false};
        return {ok: true, stored: target.kind === 'permission'
            ? {kind: 'permission', optionId: requested} : {optionId: requested}};
    };

    const snapshotOf = (conversationId: string) => {
        const item = data.active.find(entry => entry.conversationId === conversationId);
        const rows = data.snapshots[conversationId];
        if (!item || !rows) return null;
        return {
            conversation: view(item),
            project: data.projects.find(project => project.projectId === item.projectId)!,
            runs: rows.runs,
            messages: rows.messages,
            decisions: rows.decisions,
            closedDecisions: rows.closedDecisions,
            cursors: [],
        };
    };

    const native = window.fetch.bind(window);
    window.fetch = (async (input: RequestInfo | URL, init?: RequestInit): Promise<Response> => {
        const raw = typeof input === 'string' ? input : input instanceof URL ? input.href : input.url;
        const url = new URL(raw, location.origin);
        if (url.origin !== location.origin) throw new Error(`review fixture refuses ${url.href}`);
        const path = url.pathname;
        if (!path.startsWith('/api/')) return native(input, init);
        const method = (init?.method ?? (input instanceof Request ? input.method : 'GET')).toUpperCase();
        state.calls.push(`${method} ${path}${url.search}`);

        if (path === '/api/auth/session') return json(200, data.session);
        if (path === '/api/projects' && method === 'GET') return json(200, data.projects);
        if (path === '/api/providers' && method === 'GET') return json(200, {providers: data.providers});
        if (path === '/api/attachment-policy' && method === 'GET') return json(200, data.attachmentPolicy);
        if (path === '/api/queue' && method === 'GET') return json(200, data.queue);
        if (/^\/api\/providers\/[^/]+\/catalog$/.test(path) && method === 'GET') return json(200, data.catalog);

        const list = path.match(/^\/api\/projects\/([^/]+)\/conversations$/);
        if (list && method === 'GET') {
            const projectId = decodeURIComponent(list[1]);
            const deleted = url.searchParams.get('deleted') === 'true';
            const rows = deleted
                ? data.trash
                    .filter(item => item.projectId === projectId)
                    .slice()
                    .sort((left, right) => (right.deletedAt ?? '').localeCompare(left.deletedAt ?? '')
                        || left.conversationId.localeCompare(right.conversationId))
                : order(data.active.filter(item => item.projectId === projectId));
            // The whole answer is captured now. A delayed list is the list as it was when the request was
            // issued; rebuilding it afterwards would silently hide the stale rows the guard has to drop.
            const payload = rows.map(view);
            const entry = {deleted, startedAt: Date.now(), resolvedAt: null as number | null,
                ids: rows.map(item => item.conversationId)};
            state.lists.push(entry);
            const answer = {
                id: state.listResponses.length + 1,
                kind: (deleted ? 'trash' : 'active') as 'active' | 'trash',
                projectId,
                status: 200,
                ids: entry.ids.slice(),
                held: false,
                startedAt: entry.startedAt,
                resolvedAt: null as number | null,
                bodyReadAt: null as number | null,
            };
            state.listResponses.push(answer);
            state.listInFlight += 1;
            const activeIndex = state.lists.filter(item => !item.deleted).length - 1;
            const delay = deleted ? (options.listDelayMs ?? 0)
                : (options.activeListDelays?.[activeIndex] ?? options.listDelayMs ?? 0);
            const settle = (): Response => {
                state.listInFlight -= 1;
                entry.resolvedAt = Date.now();
                answer.resolvedAt = entry.resolvedAt;
                // 被挂起的读取：包住 text() 以便记录正文消费完成；其余读取行为不变。
                const reply = (status: number, body: unknown): Response => (answer.held
                    ? observedJson(status, body, () => { answer.bodyReadAt = Date.now(); })
                    : json(status, body));
                // A one-shot failure armed by the test for exactly this project and list kind.
                const armed = pendingListFailures.findIndex(item => item.projectId === projectId
                    && item.kind === answer.kind);
                if (armed >= 0) {
                    const [{status}] = pendingListFailures.splice(armed, 1);
                    answer.status = status;
                    return reply(status, errorBody('UNAVAILABLE', '项目会话暂时不可用'));
                }
                // The spec can fail the list from the page after the first answer, which is how "a failed
                // read keeps the last known dots" is checked without also breaking the first paint.
                const failing = Boolean((window as unknown as {__reviewFailList?: boolean}).__reviewFailList);
                if (options.listStatus || failing) {
                    answer.status = options.listStatus ?? 503;
                    return reply(options.listStatus ?? 503, errorBody('UNAVAILABLE', '项目会话暂时不可用'));
                }
                return reply(200, payload);
            };
            // A hold releases the answer that was already decided for this request: the page cannot tell it
            // apart from a slow network, which is the point of the stale-response checks.
            if (holdListRemaining > 0 && (holdListKind === null || holdListKind === answer.kind)) {
                holdListRemaining -= 1;
                answer.held = true;
                return new Promise<Response>(resolve => {
                    heldLists.set(answer.id, () => resolve(settle()));
                });
            }
            if (!delay) return settle();
            const signal = init?.signal;
            if (signal && !options.ignoreListAbort) {
                return new Promise<Response>((resolve, reject) => {
                    const timer = window.setTimeout(() => resolve(settle()), delay);
                    signal.addEventListener('abort', () => {
                        window.clearTimeout(timer);
                        state.listInFlight -= 1;
                        entry.resolvedAt = Date.now();
                        answer.resolvedAt = entry.resolvedAt;
                        answer.status = 0;
                        reject(new DOMException('The operation was aborted.', 'AbortError'));
                    }, {once: true});
                });
            }
            await new Promise(resolve => window.setTimeout(resolve, delay));
            return settle();
        }

        const touch = path.match(/^\/api\/conversations\/([^/]+)\/touch$/);
        if (touch && method === 'POST') {
            const conversationId = decodeURIComponent(touch[1]);
            const item = data.active.find(entry => entry.conversationId === conversationId);
            const status = options.touchStatus ?? (item ? 200 : 404);
            state.touches.push({conversationId, status});
            if (status !== 200 || !item) {
                return json(status, errorBody(status === 404 ? 'NOT_FOUND' : 'UNAVAILABLE', '无法记录这次打开'));
            }
            // 兼容路由：旧客户端仍可能调用，但按新口径它**只读**——使用时间只由新消息首次受理写入。
            // 调用记录、返回值与失败控制保持原样，方便旧客户端继续读到一个合法的行。
            const payload = view(item);
            if (holdTouches) {
                // 旧客户端可能把一个迟到的读回执留在路上：它里面是**没变**的行，不得重排列表。
                return new Promise<Response>(resolve => {
                    heldTouches.set(conversationId, () => resolve(json(200, payload)));
                });
            }
            return json(200, payload);
        }

        const restore = path.match(/^\/api\/conversations\/([^/]+)\/restore$/);
        if (restore && method === 'POST') {
            const conversationId = decodeURIComponent(restore[1]);
            state.restores.push(conversationId);
            const attempt = (status: number, applied: boolean) => {
                state.restoreAttempts.push({conversationId, status, applied});
            };
            /** The one write a restore performs; a repeated restore answers the row that is already there. */
            const apply = (): Response => {
                const trashed = data.trash.find(item => item.conversationId === conversationId);
                if (trashed) {
                    trashed.deletedAt = null;
                    data.trash = data.trash.filter(item => item.conversationId !== conversationId);
                    data.active = [...data.active, trashed];
                }
                const item = data.active.find(entry => entry.conversationId === conversationId);
                // A restore never refreshes lastUsedAt: the row comes back where the user-left order puts it.
                return item ? json(200, view(item)) : notFound(`no conversation ${conversationId}`);
            };
            if (options.restoreStatus) {
                attempt(options.restoreStatus, false);
                return json(options.restoreStatus,
                    errorBody('RUNTIME_UNAVAILABLE', '服务暂时不可用，请稍后重试'));
            }
            if (options.restoreNetworkError) {
                attempt(0, false);
                throw new TypeError('Failed to fetch');
            }
            if (options.restoreApplyThenDrop) {
                if (options.restoreDelayMs) {
                    await new Promise(resolve => window.setTimeout(resolve, options.restoreDelayMs));
                }
                apply();
                attempt(0, true);
                throw new TypeError('Failed to fetch');
            }
            if (options.restoreDelayMs) {
                await new Promise(resolve => window.setTimeout(resolve, options.restoreDelayMs));
            }
            attempt(200, true);
            return apply();
        }

        const conversation = path.match(/^\/api\/conversations\/([^/]+)$/);
        if (conversation && method === 'DELETE') {
            const conversationId = decodeURIComponent(conversation[1]);
            const trashed = data.trash.find(entry => entry.conversationId === conversationId);
            // Already in the trash: the same request again is 204 and keeps the original deletion time.
            if (trashed && !options.deleteStatus) {
                state.deletes.push({conversationId, status: 204});
                return noContent();
            }
            const item = data.active.find(entry => entry.conversationId === conversationId);
            const live = data.snapshots[conversationId]?.runs.some(run => run.state !== 'ENDED') ?? false;
            const status = options.deleteStatus ?? (item ? (live ? 409 : 204) : 404);
            state.deletes.push({conversationId, status});
            if (status === 409) {
                return json(409, errorBody('STATE_CONFLICT',
                    '这个会话还有未结束的运行，先停止并确认结束后再移入回收站。'));
            }
            if (status === 404 || !item) return notFound(`no conversation ${conversationId}`);
            if (status !== 204) return json(status, errorBody('UNAVAILABLE', '暂时不能移入回收站'));
            item.deletedAt = stamp();
            data.active = data.active.filter(entry => entry.conversationId !== conversationId);
            data.trash = [item, ...data.trash];
            if (options.deleteApplyThenDrop) throw new TypeError('Failed to fetch');
            return noContent();
        }

        const submission = path.match(/^\/api\/conversations\/([^/]+)\/messages$/);
        if (submission && method === 'POST') {
            const conversationId = decodeURIComponent(submission[1]);
            const body = JSON.parse(String(init?.body ?? '{}')) as {text?: string; attachmentIds?: string[]};
            const key = new Headers(init?.headers).get('Idempotency-Key');
            state.submissions.push({conversationId, body, key, replay: false});
            if (options.submitStatus) {
                return json(options.submitStatus, errorBody('INVALID_REQUEST', '这条消息没有被受理'));
            }
            if (options.submitNetworkError) throw new TypeError('Failed to fetch');
            const item = data.active.find(entry => entry.conversationId === conversationId);
            if (!item) return notFound(`no conversation ${conversationId}`);
            if ((body.text ?? '').trim().length === 0 && (body.attachmentIds ?? []).length === 0) {
                return json(400, errorBody('INVALID_REQUEST', '空消息不会被受理'));
            }
            // The admission is replayable by contract: an accepted message always carries its own key.
            if (!key) return json(400, errorBody('INVALID_REQUEST', '缺少 Idempotency-Key'));
            const seen = messageReplays.get(key);
            if (seen) {
                if (JSON.stringify(seen.body) !== JSON.stringify(body)) {
                    return json(409, errorBody('IDEMPOTENCY_CONFLICT', '同一个请求用了不同的内容'));
                }
                state.submissions[state.submissions.length - 1].replay = true;
                return json(202, {...seen.receipt, replay: true});
            }
            queuedRunSeq += 1;
            const runId = `a0000000-0000-4000-8000-${String(100 + queuedRunSeq).padStart(12, '0')}`;
            const receipt = {conversationId, runId, admissionSeq: queuedRunSeq + 1, replay: false};
            messageReplays.set(key, {body, receipt});
            // Every accepted (non-replay) message is a user action: it names the conversation, locks it,
            // moves it to the top with the server's own timestamp and queues one run. A second or third
            // message with a new key moves it again; only a replay of the same key changes nothing.
            touchRow(item, 'message');
            if (item.titleSource === 'PLACEHOLDER') {
                item.titleSource = 'AUTO';
                item.title = (body.text ?? '').trim().slice(0, 40) || item.title;
            }
            item.executionState = 'LOCKED';
            const rows = data.snapshots[conversationId];
            if (rows) {
                rows.runs = [{
                    runId,
                    projectId: item.projectId,
                    conversationId,
                    admissionSeq: receipt.admissionSeq,
                    state: 'QUEUED',
                    endReason: null,
                    revision: 0,
                    outputComplete: false,
                    startedAt: null,
                    stopRequestedAt: null,
                    stoppedAt: null,
                    endedAt: null,
                }, ...rows.runs];
            }
            // Store the admission (with its usage time), then lose the response: the page must not
            // guess, and a retry of the same key must be a replay that changes nothing.
            if (options.submitApplyThenDrop) throw new TypeError('Failed to fetch');
            return json(202, receipt);
        }

        const answer = path.match(/^\/api\/decisions\/([^/]+)\/answer$/);
        if (answer && method === 'POST') {
            const decisionId = decodeURIComponent(answer[1]);
            const body = JSON.parse(String(init?.body ?? '{}'));
            const record = (status: number) => state.answers.push({decisionId, body, status});
            state.answerRequests.push({decisionId, at: Date.now()});
            if (options.answerNetworkError) {
                record(0);
                throw new TypeError('Failed to fetch');
            }
            if (options.answerStatus) {
                record(options.answerStatus);
                return json(options.answerStatus, errorBody(options.answerStatus === 409
                    ? 'STATE_CONFLICT' : 'UNAVAILABLE', '这个提问暂时不能回答'));
            }
            const owner = Object.entries(data.snapshots)
                .find(([, rows]) => rows.decisions.some(item => item.decisionId === decisionId)
                    || rows.closedDecisions.some(item => item.decisionId === decisionId));
            if (!owner) {
                record(404);
                return notFound(`no decision ${decisionId}`);
            }
            const [conversationId, rows] = owner;
            const target = rows.decisions.find(item => item.decisionId === decisionId)
                ?? rows.closedDecisions.find(item => item.decisionId === decisionId)!;
            // The server stores the *canonical* answer, never the request shape (DecisionAnswerNormalizer):
            // a form becomes {"kind":"questions","answers":{qid:[label|text]}} and a legacy permission keeps
            // its option id. An answer that is not exactly one valid choice per question is a 400 and moves
            // nothing.
            const normalized = normalizeAnswer(target, body.answer);
            if (!normalized.ok) {
                record(400);
                return json(400, errorBody('INVALID_REQUEST', '这个答案不符合提问定义'));
            }
            const sameAnswer = JSON.stringify(target.answer ?? null) === JSON.stringify(normalized.stored);
            // SENDING already holds an accepted answer: the request is a conflict, not a second write.
            if (target.deliveryState === 'SENDING') {
                record(409);
                return json(409, errorBody('STATE_CONFLICT', '这个提问的答案已经提交，正在等待送达'));
            }
            // DELIVERED replays the same *normalized* answer; a different one cannot be recorded then.
            if (target.answer) {
                if (!sameAnswer) {
                    record(409);
                    return json(409, errorBody('STATE_CONFLICT', '这个提问已经用另一个答案回应过'));
                }
                record(202);
                return json(202, {decisionId, state: target.deliveryState, deliveredNow: false,
                    answer: target.answer});
            }
            // The first acceptance writes the canonical answer and is a user action on the conversation
            // that asked the question.
            if (holdBeforeAccept) {
                const mode = await new Promise<'accept' | 'unknown'>(resolve => {
                    heldBeforeAccept.set(decisionId, resolve);
                });
                if (mode === 'unknown') throw new TypeError('Failed to fetch');
            }
            target.answer = normalized.stored;
            target.deliveryState = options.answerDelivery ?? 'SENDING';
            target.answeredAt = stamp();
            // 用户口径（2026-10-30）：只有新消息首次受理算使用；审核回答不是使用，不改 lastUsedAt。
            // 与 T1 后端同期改动对应：服务端不再在答案受理事务里写使用时间。
            record(202);
            // A delivered answer is no longer an open decision: the server's open-decisions read drops it
            // and its closed-history window carries it from then on (an accepted answer is SENDING or later).
            if (target.deliveryState !== 'SENDING') {
                rows.decisions = rows.decisions.filter(entry => entry.decisionId !== decisionId);
                rows.closedDecisions = [target, ...rows.closedDecisions];
            }
            if (options.answerApplyThenDrop) throw new TypeError('Failed to fetch');
            const accepted = {decisionId, state: target.deliveryState, deliveredNow: false,
                answer: target.answer};
            if (holdAnswers) {
                // The server already stored the answer; only the response is late and the test chooses
                // whether it arrives as accepted or is lost.
                return new Promise<Response>((resolve, reject) => {
                    heldAnswers.set(decisionId, mode => mode === 'unknown'
                        ? reject(new TypeError('Failed to fetch'))
                        : resolve(json(202, accepted)));
                });
            }
            return json(202, accepted);
        }

        const runPage = path.match(/^\/api\/conversations\/([^/]+)\/runs\/([^/]+)\/events$/);
        if (runPage && method === 'GET') {
            const conversationId = decodeURIComponent(runPage[1]);
            const runId = decodeURIComponent(runPage[2]);
            const snapshot = snapshotOf(conversationId);
            const run = snapshot?.runs.find(item => item.runId === runId);
            if (!snapshot || !run) return notFound('no run in this conversation');
            const after = Number(url.searchParams.get('after') ?? 0);
            const limit = Number(url.searchParams.get('limit') ?? 200);
            if (!Number.isInteger(after) || after < 0 || !Number.isInteger(limit) || limit < 1 || limit > 500) {
                return json(400, errorBody('INVALID_REQUEST', '分页参数不合法'));
            }
            const remaining = (data.runEvents?.[runId] ?? [])
                .filter(frame => frame.revision > after)
                .sort((left, right) => left.revision - right.revision);
            const page = remaining.slice(0, limit);
            const nextAfter = page.length > 0 ? page[page.length - 1].revision : after;
            const hasMore = remaining.length > page.length;
            return json(200, {conversationId, runId, after, nextAfter, hasMore,
                complete: !hasMore && run.state === 'ENDED', run, events: page});
        }

        const events = path.match(/^\/api\/conversations\/([^/]+)\/events$/);
        if (events) {
            const conversationId = decodeURIComponent(events[1]);
            const runId = url.searchParams.get('runId');
            if (runId) {
                const after = Number(url.searchParams.get('after') ?? 0);
                const frames = data.stream?.conversationId === conversationId && after === 0
                    ? data.stream.frames : [];
                const encoder = new TextEncoder();
                const record = {conversationId, runId, openedAt: Date.now(), cancelledAt: null as number | null,
                    closedAt: null as number | null};
                state.streams.push(record);
                // 页面用 AbortSignal 取消旧流；stub 返回的是合成 Response，fetch 的 abort 不会走到下面
                // 的 `cancel()`，所以取消意图直接从 signal 记录（真实服务端看到的就是连接被关掉）。
                if (init?.signal) {
                    if (init.signal.aborted) record.cancelledAt = Date.now();
                    else init.signal.addEventListener('abort', () => {
                        if (record.cancelledAt === null) record.cancelledAt = Date.now();
                    }, {once: true});
                }
                return new Response(new ReadableStream<Uint8Array>({
                    start(controller) {
                        if (frames.length === 0) return; // An idle stream stays open; nothing to write.
                        let cancelled = false;
                        const write = async () => {
                            for (const frame of frames) {
                                if (frame.delayMs) {
                                    await new Promise(resolve => window.setTimeout(resolve, frame.delayMs));
                                }
                                if (cancelled) return;
                                const payload = frame.text === undefined ? {} : {text: frame.text};
                                controller.enqueue(encoder.encode(`data: ${JSON.stringify({
                                    eventId: `${runId}:${frame.revision}`,
                                    runId,
                                    revision: frame.revision,
                                    type: frame.type,
                                    occurredAt: '2026-10-29T05:56:00Z',
                                    payload,
                                })}\n\n`));
                            }
                            if (!cancelled) {
                                record.closedAt = Date.now();
                                controller.close();
                            }
                        };
                        void write();
                    },
                    cancel() {
                        // The page aborted the tail (a conversation left the list): that is what "the local
                        // stream stopped" means, and the spec can prove it from here.
                        record.cancelledAt = Date.now();
                    },
                }), {status: 200, headers: {'Content-Type': 'text/event-stream'}});
            }
            const snapshot = snapshotOf(conversationId);
            if (pendingSnapshotFailures > 0) {
                pendingSnapshotFailures -= 1;
                return json(503, errorBody('UNAVAILABLE', '会话读取暂时不可用'));
            }
            if (holdSnapshotRemaining > 0) {
                holdSnapshotRemaining -= 1;
                const holderId = state.snapshotHolds.length + 1;
                state.snapshotHolds.push(holderId);
                return new Promise<Response>(resolve => {
                    heldSnapshots.set(holderId, () => {
                        state.snapshotHolds = state.snapshotHolds.filter(id => id !== holderId);
                        resolve(snapshot ? json(200, snapshot) : notFound(`no snapshot for ${conversationId}`));
                    });
                });
            }
            return snapshot ? json(200, snapshot) : notFound(`no snapshot for ${conversationId}`);
        }

        const execution = path.match(/^\/api\/conversations\/([^/]+)\/execution$/);
        if (execution && method === 'PUT') {
            const item = data.active.find(entry => entry.conversationId === decodeURIComponent(execution[1]));
            if (!item) return notFound('no conversation');
            if (item.executionState === 'LOCKED') {
                return json(409, errorBody('CONVERSATION_EXECUTION_LOCKED', '这个会话的执行配置已经锁定'));
            }
            const body = JSON.parse(String(init?.body ?? '{}')) as {modelId?: string | null;
                thoughtLevel?: string | null};
            item.modelId = body.modelId ?? null;
            item.thoughtLevel = body.thoughtLevel ?? null;
            item.executionRevision += 1;
            return json(200, view(item));
        }

        state.unexpected.push(`${method} ${path}`);
        return notFound(`${method} ${path}`);
    }) as typeof fetch;
}
