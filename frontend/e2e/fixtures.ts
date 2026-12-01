/**
 * The server rows the browser acceptance suite runs against.
 *
 * <p>Every object here is typed with the generated contract, so a field that the API no longer has (or
 * renamed) fails the e2e type check instead of silently becoming `undefined` in the page. The shapes are
 * the ones the previous headless-Edge acceptance used; the additions (`executionState`, per-model
 * `thoughtLevels`, the attachment policy) are what the console started reading after that round.
 *
 * <p>Nothing in this file is derived from production data: the values are the ones the task brief names
 * (two long-named projects, fifty conversations whose first title is 61 characters, twelve models with
 * one deliberately long name, two providers with three and one approval mode).
 */
import type {components} from '../src/api/generated/contracts';
import type {RunFrame} from '../src/api/core';

type Schemas = components['schemas'];

const NOW = '2026-10-24T06:00:00Z';

/** 61 characters: the brief's long title. Kept verbatim so the assertions name a known length. */
export const LONG_TITLE = '生产环境工作台重构验收：手机会话列表与标题在窄屏下的换行与裁切问题、完整标题弹层、导航抽屉与模型菜单的可用性回归检查记录。';
/** A model label wider than the popup at 320px, so wrapping/ellipsis has something real to do. */
export const LONG_MODEL_LABEL = 'GPT-5 Codex 超高推理长名称模型（生产账号专用）';
export const LONG_PROJECT_NAME = '生产环境工作台重构验收项目';
export const SECOND_PROJECT_NAME = '支付网关回归与发布检查';
/** How many conversations the first project carries: enough to overflow any phone drawer. */
export const FIRST_PROJECT_CONVERSATION_COUNT = 50;
/** The row the suite selects to prove "clicking a conversation closes the drawer". Deep enough that it
 *  starts outside the scroll viewport at every accepted height, so reaching it takes a real scroll. */
export const SELECTED_CONVERSATION_INDEX = 30;

const uuid = (head: string, tail: number) => `${head}-${String(tail).padStart(12, '0')}`;
const conversationKey = (n: number) => uuid('c0000000-0000-4000-8000', n);

export const PROJECT_IDS = ['11111111-1111-4111-8111-111111111111', '22222222-2222-4222-8222-222222222222'] as const;

const project = (projectId: string, name: string, canonicalDirectory: string,
                 pinned: boolean): Schemas['ProjectView'] => ({
    projectId,
    name,
    canonicalDirectory,
    origin: null,
    defaultProviderId: 'codex',
    defaultModelId: 'gpt-5-codex',
    pinned,
});

const PROJECTS: Schemas['ProjectView'][] = [
    project(PROJECT_IDS[0], LONG_PROJECT_NAME,
        '/srv/agentsmaster/projects/production-workbench-acceptance', true),
    project(PROJECT_IDS[1], SECOND_PROJECT_NAME,
        '/srv/agentsmaster/projects/payment-gateway-regression', false),
];

/** Titles the generated rows borrow from, so the list looks like a real project and not `会话 N`. */
const TITLE_SEEDS = [
    '修复审批菜单越界',
    '队列暂停后的恢复演练',
    '手机单抽屉与两级导航的回归检查记录',
    '模型清单在首轮之前的读取顺序',
    '附件草稿恢复与重试边界',
    '项目文件夹名三态检查',
    '横竖屏切换后的焦点位置',
    '运行时心跳缺失时的诊断卡片',
];

const MODEL_IDS = ['gpt-5-codex', 'gpt-5-codex-mini', 'gpt-5', 'o4', null];

function conversation(n: number, projectId: string,
                      title: string, titleSource: Schemas['ConversationView']['titleSource'],
                      modelId: string | null, thoughtLevel: string | null): Schemas['ConversationView'] {
    return {
        conversationId: conversationKey(n),
        projectId,
        providerId: n % 3 === 2 ? 'codebuddy' : 'codex',
        title,
        titleSource,
        modelId,
        thoughtLevel,
        executionState: 'LEGACY',
        executionRevision: 2,
        executionLockedAt: null,
        executionLockedByRunId: null,
        archived: false,
        createdAt: '2026-10-18T08:00:00Z',
        updatedAt: new Date(Date.parse(NOW) - n * 3_600_000).toISOString(),
        lastUsedAt: new Date(Date.parse(NOW) - n * 3_600_000).toISOString(),
        deletedAt: null,
        awaitingReview: false,
    };
}

function firstProjectConversations(): Schemas['ConversationView'][] {
    const rows: Schemas['ConversationView'][] = [
        conversation(0, PROJECT_IDS[0], LONG_TITLE, 'MANUAL', 'gpt-5-codex', 'high'),
    ];
    for (let n = 1; n < FIRST_PROJECT_CONVERSATION_COUNT; n += 1) {
        const seed = TITLE_SEEDS[(n - 1) % TITLE_SEEDS.length];
        rows.push(conversation(n, PROJECT_IDS[0], `${seed} · 第 ${n + 1} 次`, 'AUTO',
            MODEL_IDS[n % MODEL_IDS.length], n % 4 === 0 ? null : 'medium'));
    }
    return rows;
}

const CONVERSATIONS_BY_PROJECT: Record<string, Schemas['ConversationView'][]> = {
    [PROJECT_IDS[0]]: firstProjectConversations(),
    [PROJECT_IDS[1]]: [
        conversation(100, PROJECT_IDS[1], '支付回调超时排查', 'AUTO', 'gpt-5-codex', 'high'),
        conversation(101, PROJECT_IDS[1], '发布前检查清单', 'AUTO', null, null),
        conversation(102, PROJECT_IDS[1], '退款接口回归', 'AUTO', null, null),
    ],
};

function message(conversationId: string, ordinal: number, role: 'user' | 'agent',
                 body: string): Schemas['MessageView'] {
    return {
        messageId: uuid('a0000000-0000-4000-8000', ordinal),
        conversationId,
        runId: null,
        role,
        body,
        ordinal,
        runRevision: null,
        createdAt: ordinal === 1 ? '2026-10-24T05:50:00Z' : '2026-10-24T05:51:00Z',
        attachments: [],
    };
}

function snapshotFor(view: Schemas['ConversationView']): Schemas['ConversationSnapshot'] {
    const owner = PROJECTS.find(item => item.projectId === view.projectId);
    if (!owner) throw new Error(`fixture conversation ${view.conversationId} has no project`);
    const conversationId = view.conversationId;
    return {
        conversation: view,
        project: owner,
        runs: [],
        messages: [
            message(conversationId, 1, 'user', '把审批菜单放到视口里，手机上不要左右并排。'),
            message(conversationId, 2, 'agent', '已经记录这条要求；运行记录为空，这一页只呈现服务器已有的行。'),
        ],
        decisions: [],
        closedDecisions: [],
        cursors: [],
    };
}

const SNAPSHOTS: Record<string, Schemas['ConversationSnapshot']> = Object.fromEntries(
    Object.values(CONVERSATIONS_BY_PROJECT).flat().map(view => [view.conversationId, snapshotFor(view)]));

const LEVEL = (id: string, label: string, description: string | null, isDefault: boolean): Schemas['CatalogEntry'] =>
    ({id, label, description, isDefault});

const THOUGHT_LEVELS: Schemas['CatalogEntry'][] = [
    LEVEL('low', '低', '快速回答，适合小改动', false),
    LEVEL('medium', '中', '平衡速度与推理深度', true),
    LEVEL('high', '高', '更长的推理，适合复杂重构', false),
];

function model(id: string, label: string, description: string | null, isDefault: boolean,
               levels: Schemas['CatalogEntry'][]): Schemas['CatalogEntry'] {
    return {id, label, description, isDefault, thoughtLevels: levels};
}

const MODELS: Schemas['CatalogEntry'][] = [
    model('gpt-5-codex', 'GPT-5 Codex', '面向复杂重构的长上下文模型', true, THOUGHT_LEVELS),
    model('gpt-5-codex-mini', 'GPT-5 Codex Mini', '更快、更便宜的代码模型', false, THOUGHT_LEVELS),
    model('gpt-5', 'GPT-5', '通用推理模型', false, THOUGHT_LEVELS),
    model('gpt-5-mini', 'GPT-5 Mini', null, false, THOUGHT_LEVELS),
    model('gpt-5-nano', 'GPT-5 Nano', null, false, []),
    model('o4', 'o4', '深度推理', false, THOUGHT_LEVELS),
    model('o4-mini', 'o4-mini', null, false, THOUGHT_LEVELS),
    model('codex-1', 'Codex 1', null, false, THOUGHT_LEVELS),
    model('codex-mini-latest', 'Codex Mini Latest', null, false, THOUGHT_LEVELS),
    model('gpt-4.1', 'GPT-4.1', null, false, THOUGHT_LEVELS),
    model('gpt-4.1-mini', 'GPT-4.1 Mini', null, false, THOUGHT_LEVELS),
    model('gpt-5-codex-ultra-long', LONG_MODEL_LABEL, '生产账号专用；名称比手机弹层宽', false, THOUGHT_LEVELS),
];

const PROVIDERS: Schemas['ProviderView'][] = [
    {
        providerId: 'codex',
        displayName: 'Codex CLI',
        protocol: 'codex-app-server',
        executable: 'codex',
        supportedApprovalModes: ['on-request', 'read-only', 'full-access'],
    },
    {
        providerId: 'codebuddy',
        displayName: 'CodeBuddy ACP',
        protocol: 'acp',
        executable: 'codebuddy',
        supportedApprovalModes: ['on-request'],
    },
];

/** Everything `window.fetch` answers for this suite; list filtering also reads the deleted query. */
export interface ApiFixtures {
    session: Schemas['AuthSession'];
    projects: Schemas['ProjectView'][];
    providers: Schemas['ProviderView'][];
    attachmentPolicy: Schemas['AttachmentPolicyView'];
    queue: Schemas['QueueState'];
    catalog: Schemas['ProviderCatalogView'];
    catalogAfterRefresh?: Schemas['ProviderCatalogView'];
    /** Per-provider catalogues, so a late answer can be told apart from the current one. */
    catalogByProvider?: Record<string, Schemas['ProviderCatalogView']>;
    /** Per-model catalogues: the same provider serves different facts for each requested model token. */
    catalogByModel?: Record<string, Schemas['ProviderCatalogView']>;
    /**
     * Hold every catalogue GET this long before answering, so a regression can move the page on while one
     * answer is still in flight. Undefined everywhere else keeps the rest of the suite at full speed.
     */
    catalogDelayMs?: number;
    /** The same hold, for one requested model only: a model's answer may be slower than another's. */
    catalogDelayByModel?: Record<string, number>;
    submitError?: {status: number; code: string};
    answerError?: {status: number; code: string};
    /** One stop request answers `unconfirmed` and leaves the run active: the process is not proven gone. */
    stopUnconfirmed?: boolean;
    attachments?: Schemas['AttachmentView'][];
    /**
     * Stored frames per run, for the bounded history JSON route. A run without an entry has no frames;
     * the route still answers with the real page shape instead of an invented empty success.
     */
    runEventsByRun?: Record<string, RunFrame[]>;
    conversationsByProject: Record<string, Schemas['ConversationView'][]>;
    snapshotsByConversation: Record<string, Schemas['ConversationSnapshot']>;
}

export const API_FIXTURES: ApiFixtures = {
    session: {
        actorId: '99999999-9999-4999-8999-999999999999',
        csrfToken: 'e2e-csrf-token',
        expiresAt: '2026-10-25T06:00:00Z',
        authenticated: true,
    },
    projects: PROJECTS,
    providers: PROVIDERS,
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
        dispatched: 0,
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
        models: MODELS,
        thoughtLevels: THOUGHT_LEVELS,
    },
    conversationsByProject: CONVERSATIONS_BY_PROJECT,
    snapshotsByConversation: SNAPSHOTS,
};

/** The row the f assertion selects, by value so the seconds-old `when()` label never matters. */
export const SELECTED_CONVERSATION = CONVERSATIONS_BY_PROJECT[PROJECT_IDS[0]][SELECTED_CONVERSATION_INDEX];
