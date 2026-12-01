/**
 * The rows and the browser-side REST/SSE stub that belong to `cindy-session-display.spec.ts` only.
 *
 * <p>T4 owns this file. `api-stub.ts` and `fixtures.ts` belong to the front-end developer, so two workers
 * never edit the same fixture; this stub answers exactly the surface this acceptance needs and records
 * every unhandled `/api/**` path under `unexpected`, so a route the page grew fails loudly instead of
 * silently passing.
 *
 * <p>The shapes are the locked contract in
 * `docs/superpowers/plans/2026-11-02-cindy-session-display-contract.md`, not an interpretation of it:
 *
 * <ul>
 *   <li>`run.text.delta` carries `text`, `stream`, optional `messageId`, optional native `phase`
 *       (`commentary | partial_answer | final_answer`) and optional `mode` (`append` default,
 *       `replace` = the item's full text calibrating already-streamed deltas);</li>
 *   <li>`run.tool` carries `itemId`, `kind`, legacy `text`, `lifecycle` (`started | completed`) and
 *       optional `outcome` (`failed | declined`); `lifecycle=completed` alone is neutral, never success;</li>
 *   <li>an ended run's frames are also readable as bounded JSON pages
 *       (`GET /api/conversations/{id}/runs/{runId}/events?after&amp;limit`), never as extra SSE streams;</li>
 *   <li>`MessageView.segments` is optional; a message only uses it when `segments.join('')` equals `body`;</li>
 *   <li>`stream=thought` never enters a new body or segment, while an already-saved legacy body is shown
 *       unchanged.</li>
 * </ul>
 *
 * <p>The stub keeps the server's semantics instead of asserting them into the page: every SSE connection
 * replays the run journal above its `after` cursor; a frame pushed while the stream is closed only arrives
 * through the reconnect replay; a stored row appended by the test becomes visible only on the next snapshot
 * read; and a history page is computed from the journal with the contract's `nextAfter`/`hasMore` rule.
 *
 * <p>Nothing here is derived from production data. Long, unspaced and table-heavy content is deliberate:
 * the four-width acceptance measures overflow instead of eyeballing it.
 */
import type {components} from '../src/api/generated/contracts';

type Schemas = components['schemas'];

/** One stored run event as the tail carries it; `revision` is also the SSE id. */
export interface DisplayFrame {
    eventId: string;
    runId: string;
    revision: number;
    type: string;
    occurredAt: string;
    payload: Record<string, unknown>;
}

/** A frame plus how long a fresh (cursor 0) connection waits before writing it. */
export interface DisplayFrameSeed {
    frame: DisplayFrame;
    delayMs?: number;
    /** Write the exact same frame twice on a fresh connection (the server may replay a duplicate). */
    duplicate?: boolean;
}

/** `MessageView.segments` as the contract defines it; the generated type may lag behind the contract. */
export interface DisplaySegmentRow {
    segmentId: string;
    messageId?: string;
    phase?: 'commentary' | 'partial_answer' | 'final_answer';
    text: string;
    firstRevision: number;
    lastRevision: number;
}

export type DisplayMessage = Schemas['MessageView'] & {segments?: DisplaySegmentRow[]};

export interface DisplayRows {
    messages: DisplayMessage[];
    decisions: Schemas['DecisionView'][];
    closedDecisions: Schemas['DecisionView'][];
    runs: Schemas['RunView'][];
    /** Only this many newest runs appear in the snapshot window; the rest stay readable by run id. */
    snapshotRuns?: number;
}

export interface DisplayFixtureData {
    session: Schemas['AuthSession'];
    projects: Schemas['ProjectView'][];
    providers: Schemas['ProviderView'][];
    attachmentPolicy: Schemas['AttachmentPolicyView'];
    queue: Schemas['QueueState'];
    catalog: Schemas['ProviderCatalogView'];
    /** Rows in the server's order; the page sorts by `lastUsedAt` itself. */
    active: Schemas['ConversationView'][];
    snapshots: Record<string, DisplayRows>;
    /** The journal each run replays; a run with no entry has an empty one. */
    seeds: Record<string, DisplayFrameSeed[]>;
    /** Runs whose first stream closes after its seeds (the page then has to retry to continue). */
    closeAfterSeeds?: Record<string, boolean>;
}

export interface DisplayStubPayload {
    data: DisplayFixtureData;
}

export interface DisplayStreamRecord {
    conversationId: string;
    runId: string;
    after: number;
    openedAt: number;
    cancelledAt: number | null;
    closedAt: number | null;
    framesWritten: number;
}

/** What the spec reads back from the page after a scenario settled. */
export interface DisplayStubState {
    calls: string[];
    unexpected: string[];
    streams: DisplayStreamRecord[];
    /** Every snapshot/stream request with its query, so pairing and lazy reads are measurable. */
    events: {conversationId: string; runId: string | null; after: number | null}[];
    /** Bounded JSON history reads: the contract's on-demand path. */
    eventPages: {conversationId: string; runId: string; after: number; limit: number; returned: number;
        nextAfter: number; runState: Schemas['RunView']['state'] | null}[];
    snapshotReads: number;
    snapshotFailures: number;
    stops: {runId: string; status: string}[];
    pageProblems: string[];
}

export interface DisplayControl {
    /** Appends a frame to the run journal; returns how many open connections received it. */
    pushFrame(runId: string, frame: Omit<DisplayFrame, 'runId'>): number;
    /** Closes every open connection of this run (the page sees a broken stream). */
    closeStreams(runId: string): number;
    /** Updates the run row the next snapshot will carry. */
    setRun(conversationId: string, runId: string, patch: Partial<Schemas['RunView']>): boolean;
    /** Appends a stored message row (visible after the next snapshot read). */
    appendMessage(conversationId: string, message: DisplayMessage): boolean;
    /** Replaces the message rows of a conversation (a save that changes the whole list). */
    replaceMessages(conversationId: string, messages: DisplayMessage[]): boolean;
    /** Makes the next snapshot read of every conversation fail once. */
    failNextSnapshot(status: number): void;
    /** Makes the next bounded history-page read fail once. */
    failNextEventPage(status: number): void;
    openStreams(runId: string): number;
}

/* ------------------------------- fixture identity ------------------------------- */

export const DISPLAY_PROJECT_ID = '11111111-1111-4111-8111-111111111111';
export const DISPLAY_SECOND_PROJECT_ID = '22222222-2222-4222-8222-222222222222';

/** No run at all: the page opens here, so no stream is opened before a test selects a scenario. */
export const QUIET_CONVERSATION = 'c0000000-0000-4000-8000-000000000000';
/** One ended run whose answer was saved as two agent rows (the pre-segment shape). */
export const SEGMENTS_CONVERSATION = 'c0000000-0000-4000-8000-000000000001';
/** One ended run saved as one row whose `segments` reproduce the body exactly. */
export const SEGMENTED_MESSAGE_CONVERSATION = 'c0000000-0000-4000-8000-000000000002';
/** `segments` that do not join to the body: the body is the only safe fallback. */
export const SEGMENT_MISMATCH_CONVERSATION = 'c0000000-0000-4000-8000-000000000003';
/** A live run: commentary, one tool lifecycle, a final answer and its calibration. */
export const STREAM_CONVERSATION = 'c0000000-0000-4000-8000-000000000004';
/** Every delta first; the item boundary declares `final_answer` last, with no further delta. */
export const LATE_PHASE_CONVERSATION = 'c0000000-0000-4000-8000-000000000005';
/** `partial_answer`, a missing phase and commentary in one run. */
export const PHASE_EDGE_CONVERSATION = 'c0000000-0000-4000-8000-000000000006';
/** Tool lifecycle: completed (neutral), failed, declined, no outcome, and started-only at interruption. */
export const TOOL_CONVERSATION = 'c0000000-0000-4000-8000-000000000007';
/** A run waiting for an answer while its commentary keeps arriving. */
export const QUESTION_CONVERSATION = 'c0000000-0000-4000-8000-000000000008';
/** A stopped run with incomplete output. */
export const STOPPED_CONVERSATION = 'c0000000-0000-4000-8000-000000000009';
/** Legacy rows: no run, no runRevision, no attachment list; the old body may contain thought text. */
export const LEGACY_CONVERSATION = 'c0000000-0000-4000-8000-00000000000a';
/** Long Chinese/English text, a wide table, a code block, attachments. */
export const WIDTH_CONVERSATION = 'c0000000-0000-4000-8000-00000000000b';
/** Duplicate, out-of-order and unknown frames around a terminal frame. */
export const RACE_CONVERSATION = 'c0000000-0000-4000-8000-00000000000c';
/** native-1 is already saved while native-2 is still streaming. */
export const SAVED_LIVE_CONVERSATION = 'c0000000-0000-4000-8000-00000000000d';
/** Two live messages with identical text but different native identities. */
export const SAME_TEXT_CONVERSATION = 'c0000000-0000-4000-8000-00000000000e';
/** DSH/ACP shape: `stream=thought` beside public text. */
export const THOUGHT_CONVERSATION = 'c0000000-0000-4000-8000-00000000000f';
/** metadata 先到（text=""，mode=metadata），随后正文 delta 继承阶段。 */
export const EARLY_META_CONVERSATION = 'c0000000-0000-4000-8000-000000000016';
/** partial_answer 之后原生修正为 final_answer（另一条 metadata，不改正文）。 */
export const CORRECTION_CONVERSATION = 'c0000000-0000-4000-8000-000000000017';
/** 同一会话两轮：第一轮已结束，第二轮排队；顺序不能被排队轮替换。 */
export const QUEUE_CONVERSATION = 'c0000000-0000-4000-8000-000000000018';
/** 390px 长 commentary：上翻、选区、焦点在完成时必须保留（D1）。 */
export const READING_CONVERSATION = 'c0000000-0000-4000-8000-000000000019';
/** 已保存原生段与实时段文字相同但身份不同：不能互相覆盖。 */
export const SAME_TEXT_SAVED_CONVERSATION = 'c0000000-0000-4000-8000-00000000001b';
/** 旧整段 body（segments 为空）+ 带原生 ID 的事件：按 runRevision 覆盖，不重复已存正文。 */
export const LEGACY_OVERLAP_CONVERSATION = 'c0000000-0000-4000-8000-00000000001c';
/** 旧 body 缺 segments 字段，流式事件用两个原生 ID 复用同一文字：仍按 runRevision 覆盖。 */
export const LEGACY_SAME_TEXT_CONVERSATION = 'c0000000-0000-4000-8000-00000000001d';
/** segments 非空但拼接不等于 body：回退 body，流式事件按保存行 runRevision 覆盖。 */
export const MISMATCH_OVERLAP_CONVERSATION = 'c0000000-0000-4000-8000-00000000001e';
/** 无ID A → native-b B → 无ID C：保存与刷新后仍按 ABC 顺序，不重排。 */
export const ABC_CONVERSATION = 'c0000000-0000-4000-8000-00000000001f';
/** 可信 segments 但保存行 runRevision=null：不能清空草稿（无法证明覆盖）。 */
export const NULL_REVISION_CONVERSATION = 'c0000000-0000-4000-8000-000000000020';
/** 同一原生 ID 被其他正文打断：A/B/A 三段不得在刷新后合并或重排。 */
export const ABA_CONVERSATION = 'c0000000-0000-4000-8000-000000000021';
/** 多 chunk 同 ID commentary 之后 metadata 声明 final。 */
export const MULTI_METADATA_CONVERSATION = 'c0000000-0000-4000-8000-000000000022';
/** 排队 A/B/A：同一 run 的 user/agent 被另一 run 的 user 隔开。 */
export const QUEUE_ABA_CONVERSATION = 'c0000000-0000-4000-8000-000000000023';
/** 仅无 itemId 的旧工具活动：过程可见但不计入调用次数。 */
export const ANON_TOOL_CONVERSATION = 'c0000000-0000-4000-8000-000000000024';
/** 匿名 + 有身份混合：仅按有身份活动计数。 */
export const MIXED_TOOL_CONVERSATION = 'c0000000-0000-4000-8000-000000000025';
/** 快照领先 SSE：SSE 只给 A，原子保存快照含 A+B（同 native 后缀）。 */
export const SNAPSHOT_SAME_CONVERSATION = 'c0000000-0000-4000-8000-000000000026';
/** 快照领先 SSE：B 是另一个 native 的新段。 */
export const SNAPSHOT_OTHER_CONVERSATION = 'c0000000-0000-4000-8000-000000000027';
/** 快照领先 SSE：保存段为 A/B/A（同 native 两段）。 */
export const SNAPSHOT_ABA_CONVERSATION = 'c0000000-0000-4000-8000-000000000028';
/** 快照领先 SSE：live A 无原生身份，保存后 B 不能丢。 */
export const SNAPSHOT_ANON_CONVERSATION = 'c0000000-0000-4000-8000-000000000029';
/** commentary + 可信 segments，但保存行 runRevision=null：渲染层也必须保留 live 草稿。 */
export const NULL_COMMENTARY_CONVERSATION = 'c0000000-0000-4000-8000-00000000002b';
/** Two conversations with their own live runs: stream ownership across a switch. */
export const SSE_A_CONVERSATION = 'c0000000-0000-4000-8000-000000000010';
export const SSE_B_CONVERSATION = 'c0000000-0000-4000-8000-000000000011';
/** 24 ended runs: more than the server's recent-run window, so history reads are on demand. */
export const HISTORY_CONVERSATION = 'c0000000-0000-4000-8000-000000000012';
/** A live run with no terminal yet: the test opens its process and then ends it. */
export const LIVE_FOLD_CONVERSATION = 'c0000000-0000-4000-8000-000000000013';
/** An ended run with commentary only (no final answer): the text must stay outside a fold. */
export const COMMENTARY_ONLY_CONVERSATION = 'c0000000-0000-4000-8000-000000000014';

export const SEGMENTS_RUN_ID = 'a0000000-0000-4000-8000-000000000001';
export const SEGMENTED_MESSAGE_RUN_ID = 'a0000000-0000-4000-8000-000000000002';
export const SEGMENT_MISMATCH_RUN_ID = 'a0000000-0000-4000-8000-000000000003';
export const STREAM_RUN_ID = 'a0000000-0000-4000-8000-000000000004';
export const LATE_PHASE_RUN_ID = 'a0000000-0000-4000-8000-000000000005';
export const PHASE_EDGE_RUN_ID = 'a0000000-0000-4000-8000-000000000006';
export const TOOL_RUN_ID = 'a0000000-0000-4000-8000-000000000007';
export const QUESTION_RUN_ID = 'a0000000-0000-4000-8000-000000000008';
export const STOPPED_RUN_ID = 'a0000000-0000-4000-8000-000000000009';
export const RACE_RUN_ID = 'a0000000-0000-4000-8000-00000000000c';
export const SAVED_LIVE_RUN_ID = 'a0000000-0000-4000-8000-00000000000d';
export const SAME_TEXT_RUN_ID = 'a0000000-0000-4000-8000-00000000000e';
export const THOUGHT_RUN_ID = 'a0000000-0000-4000-8000-00000000000f';
export const EARLY_META_RUN_ID = 'a0000000-0000-4000-8000-000000000016';
export const CORRECTION_RUN_ID = 'a0000000-0000-4000-8000-000000000017';
export const QUEUE_FIRST_RUN_ID = 'a0000000-0000-4000-8000-000000000018';
export const QUEUE_SECOND_RUN_ID = 'a0000000-0000-4000-8000-000000000019';
export const READING_RUN_ID = 'a0000000-0000-4000-8000-00000000001a';
export const SAME_TEXT_SAVED_RUN_ID = 'a0000000-0000-4000-8000-00000000001b';
export const LEGACY_OVERLAP_RUN_ID = 'a0000000-0000-4000-8000-00000000001c';
export const LEGACY_SAME_TEXT_RUN_ID = 'a0000000-0000-4000-8000-00000000001d';
export const MISMATCH_OVERLAP_RUN_ID = 'a0000000-0000-4000-8000-00000000001e';
export const ABC_RUN_ID = 'a0000000-0000-4000-8000-00000000001f';
export const NULL_REVISION_RUN_ID = 'a0000000-0000-4000-8000-000000000020';
export const ABA_RUN_ID = 'a0000000-0000-4000-8000-000000000021';
export const MULTI_METADATA_RUN_ID = 'a0000000-0000-4000-8000-000000000022';
export const QUEUE_ABA_RUN_ID = 'a0000000-0000-4000-8000-000000000023';
export const QUEUE_ABA_SECOND_RUN_ID = 'a0000000-0000-4000-8000-000000000024';
export const ANON_TOOL_RUN_ID = 'a0000000-0000-4000-8000-000000000025';
export const MIXED_TOOL_RUN_ID = 'a0000000-0000-4000-8000-000000000026';
export const SNAPSHOT_SAME_RUN_ID = 'a0000000-0000-4000-8000-000000000027';
export const SNAPSHOT_OTHER_RUN_ID = 'a0000000-0000-4000-8000-000000000028';
export const SNAPSHOT_ABA_RUN_ID = 'a0000000-0000-4000-8000-000000000029';
export const SNAPSHOT_ANON_RUN_ID = 'a0000000-0000-4000-8000-00000000002a';
export const NULL_COMMENTARY_RUN_ID = 'a0000000-0000-4000-8000-00000000002b';
export const SSE_A_RUN_ID = 'a0000000-0000-4000-8000-000000000010';
export const SSE_B_RUN_ID = 'a0000000-0000-4000-8000-000000000011';
export const LIVE_FOLD_RUN_ID = 'a0000000-0000-4000-8000-000000000013';
export const COMMENTARY_ONLY_RUN_ID = 'a0000000-0000-4000-8000-000000000014';
/** 24 run ids; index 0 is the oldest. */
export const HISTORY_RUN_IDS = Array.from({length: 24}, (_, index) =>
    `a0000000-0000-4000-8000-0000000001${String(index).padStart(2, '0')}`);

export const QUESTION_DECISION_ID = 'd0000000-0000-4000-8000-000000000008';
export const QUESTION_TEXT = '允许我运行 `pnpm build` 检查构建吗？';

export const SEGMENT_COMMENTARY = '我先检查现有投影，再改显示层。';
export const SEGMENT_FINAL = '结论：分段后每段都有自己的位置，最终回复保持醒目。';
export const STREAM_COMMENTARY = '先读一遍现有投影，确认哪些字段已经存在。';
export const STREAM_FINAL = '投影已经拿到 messageId；界面还没有使用它。';
export const LATE_PHASE_TEXT = '全部正文先到，阶段最后才声明。';
export const LATE_PHASE_SECOND = '第二段同样没有阶段。';
export const PARTIAL_TEXT = '这是一段可能继续的答复。';
export const NO_PHASE_TEXT = '这一条没有阶段。';
export const EDGE_COMMENTARY = '这是一段旁白。';
export const PHASE_FINAL_TEXT = '这是明确的最终答复。';
export const COMMENTARY_ONLY_TEXT = '只有旁白，没有最终答复的一段说明。';
export const EARLY_META_TEXT = '阶段先到，正文随后继承它。';
export const CORRECTION_TEXT = '这一段先被标为部分答复，随后被原生修正。';
export const CONTINUATION_TEXT = '同一原生消息在保存之后继续到达的增量。';
export const QUEUE_FIRST_REPLY = '第一轮已经回答完。';
export const QUEUE_SECOND_INPUT = '第二轮还在排队。';
export const READING_SELECTION_MARK = '第 1 段公开说明';
export const READING_LINK_TEXT = '阅读中的说明链接';
export const READING_FINAL_TEXT = '独立的最终答复到了。';
export const LEGACY_SAVED_TEXT = '旧整段已经保存的正文。';
export const LEGACY_NEW_TEXT = '旧正文之后新增的未保存文本。';
export const ABC_A = '无身份的第一段 A。';
export const ABC_B = '原生身份的第二段 B。';
export const ABC_C = '无身份的第三段 C。';
export const NULL_REVISION_TEXT = '保存行缺少 runRevision 的正文。';
export const ABA_A = '同一原生身份的第一段 A。';
export const ABA_B = '中间另一身份的一段 B。';
export const MULTI_A = '同一条消息的第一块正文 A。';
export const MULTI_B = '同一条消息的第二块正文 B。';
export const QUEUE_ABA_INPUT_A = '排队 A 的输入。';
export const QUEUE_ABA_INPUT_B = '排队 B 的输入。';
export const QUEUE_ABA_REPLY = 'A 完成后的保存回复。';
export const ANON_TOOL_TEXT = '旧匿名工具活动，没有 itemId。';
export const ANON_REPLY = '匿名工具轮的保存回复。';
export const MIXED_ANON_TEXT = '混合轮里的匿名旧活动。';
export const MIXED_REPLY = '混合工具轮的保存回复。';
export const SNAP_A = '页面已显示的说明 A，带一个 [阅读链接](https://example.com/snap-a)。';
export const SNAP_B_SAME = 'SSE 尚未送达但快照已保存的同一消息后缀 B。';
export const SNAP_B_OTHER = 'SSE 尚未送达但快照已保存的另一消息 B。';
export const SNAP_B_ANON = '匿名段在快照中新增的后缀 B。';
export const SNAP_FINAL = '快照里已经保存的最终答复。';
export const NULL_COMMENTARY_TEXT = '保存行缺 runRevision 的公开说明 A，带一个 [阅读链接](https://example.com/null-rev)。';
export const NULL_COMMENTARY_B = '只有 live 草稿才有的后续 B。';
export const NULL_COMMENTARY_FINAL = '缺少 runRevision 的保存行里的最终答复。';
/** 24 段长 commentary；第 3 段带链接，用于焦点回归。 */
export function readingCommentary(index: number): string {
    const suffix = index === 3 ? `这里有一个 [${READING_LINK_TEXT}](https://example.com/reading)。` : '';
    return `第 ${index + 1} 段公开说明：`
        + `这一轮要把说明、过程和最终回复分开显示，同时保证刷新、重连和阅读历史时顺序不变。${suffix}\n`;
}
export const DUPLICATE_TEXT = '第一段输出。';
export const LATE_TEXT = '第二段输出。';
export const TOOL_SUCCESS_TEXT = 'commandExecution: started';
export const TOOL_FAILURE_TEXT = 'write failed: permission denied';
export const TOOL_DECLINED_TEXT = 'fileChange: declined';
export const TOOL_UNKNOWN_TEXT = 'mcp__filesystem__list';
export const THOUGHT_MARKER = 'THOUGHT-MARKER 私有推理不应出现在正文。';
export const STOPPED_PARTIAL = '我已经读到第 3 个文件，';
export const SAVED_NATIVE_ONE = '已保存的第一段。';
export const STREAMING_NATIVE_TWO = '仍在流式输出的第二段。';
export const IDENTICAL_TEXT = '完全相同的文字。';
export const SEGMENTED_BODY = '先看一下依赖。\n\n最终说明如下。\n\n附注：未知阶段的一段。';
export const MISMATCH_BODY = '完整正文保留。';

/** ≥300 Chinese characters without spaces: natural wrapping must contain it. */
export const LONG_ZH = '这一轮要把说明、过程与最终回复分开显示，同时保证刷新、重连和阅读历史时顺序不变、文字不重复也不丢失。'
    .repeat(6);
/** ≥400 unspaced ASCII characters: only breaking a word can contain it. */
export const LONG_EN = 'alwaysAllowThisExactCommandForEveryFutureRunWithoutAskingAgain'.repeat(8);
export const LONG_FILE_NAME = 'production-workbench-acceptance-transcript-with-a-very-long-attachment-name.md';

export const LONG_AGENT_BODY = `## 需求回顾\n\n${LONG_ZH}\n\n`
    + `| 项目 | 说明 |\n| --- | --- |\n| 长单词 | ${LONG_EN} |\n| 表格 | ${LONG_ZH.slice(0, 80)} |\n\n`
    + `\`\`\`ts\nconst veryLongLine = '${'x'.repeat(160)}';\nconst second = true;\n\`\`\`\n\n`
    + `- 第一项\n  - 嵌套项\n- [x] 已完成\n\n> 引用一段很长的说明：${LONG_ZH.slice(0, 60)}\n`;

const NOW = '2026-11-02T06:00:00Z';

const uuid = (head: string, tail: string): string => `${head}-0000-4000-8000-${tail.padStart(12, '0')}`;
const messageId = (n: number): string => uuid('b0000000', String(n));

/* --------------------------------- row builders --------------------------------- */

function row(conversationId: string, title: string, lastUsedAt: string,
             extra: Partial<Schemas['ConversationView']> = {}): Schemas['ConversationView'] {
    return {
        conversationId,
        projectId: DISPLAY_PROJECT_ID,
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
        createdAt: '2026-11-01T08:00:00Z',
        updatedAt: lastUsedAt,
        lastUsedAt,
        deletedAt: null,
        awaitingReview: false,
        ...extra,
    };
}

interface MessageExtra {
    runId?: string | null;
    runRevision?: number | null;
    attachments?: Schemas['MessageView']['attachments'];
    segments?: DisplaySegmentRow[];
}

function message(conversationId: string, ordinal: number, role: 'user' | 'agent' | 'system', body: string,
                 extra: MessageExtra = {}): DisplayMessage {
    return {
        messageId: messageId(ordinal),
        conversationId,
        runId: extra.runId ?? null,
        role,
        body,
        ordinal,
        runRevision: extra.runRevision ?? null,
        createdAt: ordinal === 1 ? '2026-11-02T05:50:00Z' : '2026-11-02T05:51:00Z',
        attachments: extra.attachments ?? [],
        ...(extra.segments ? {segments: extra.segments} : {}),
    };
}

function segment(segmentId: string, text: string, phase: DisplaySegmentRow['phase'],
                 messageIdentity: string | undefined, firstRevision: number, lastRevision: number): DisplaySegmentRow {
    return {
        segmentId,
        ...(messageIdentity ? {messageId: messageIdentity} : {}),
        ...(phase ? {phase} : {}),
        text,
        firstRevision,
        lastRevision,
    };
}

function run(runId: string, conversationId: string, admissionSeq: number,
             state: Schemas['RunView']['state'], extra: Partial<Schemas['RunView']> = {}): Schemas['RunView'] {
    return {
        runId,
        projectId: DISPLAY_PROJECT_ID,
        conversationId,
        admissionSeq,
        state,
        endReason: null,
        revision: 0,
        outputComplete: false,
        startedAt: '2026-11-02T05:55:00Z',
        stopRequestedAt: null,
        stoppedAt: null,
        endedAt: null,
        ...extra,
    };
}

const attachment = (n: number, fileName: string, kind: 'file' | 'image',
                    sizeBytes: number): Schemas['AttachmentView'] => ({
    attachmentId: uuid('e0000000', String(n)),
    fileName,
    kind,
    mime: kind === 'image' ? 'image/png' : 'text/markdown',
    sizeBytes,
    sha256: `c0ffee${n}`,
    status: 'READY',
    expiresAt: '2026-11-03T06:00:00Z',
});

/* ---------------------------------- frame seeds --------------------------------- */

function frame(runId: string, revision: number, type: string, payload: Record<string, unknown> = {},
               seconds = revision): DisplayFrame {
    return {
        eventId: `f0000000-0000-4000-8000-${String(revision).padStart(12, '0')}`,
        runId,
        revision,
        type,
        occurredAt: new Date(Date.parse('2026-11-02T05:56:00Z') + seconds * 1000).toISOString(),
        payload,
    };
}

function seeds(runId: string, parts: (DisplayFrame | [DisplayFrame, number])[]): DisplayFrameSeed[] {
    return parts.map(part => Array.isArray(part)
        ? {frame: part[0], delayMs: part[1]}
        : {frame: part});
}

/* ---------------------------------- the fixture --------------------------------- */

/**
 * A fresh copy of every row the suite reads. Called once per test because the stub mutates its own clone
 * (the test appends stored messages, ends runs and pushes frames).
 */
export function displayFixtures(): DisplayFixtureData {
    const quiet = row(QUIET_CONVERSATION, '安静首页：没有运行记录', '2026-11-02T12:00:00Z');
    const segments = row(SEGMENTS_CONVERSATION, '同一轮的多段说明与最终回复', '2026-11-02T11:40:00Z');
    const segmentedMessage = row(SEGMENTED_MESSAGE_CONVERSATION, '已保存消息的原生分段',
        '2026-11-02T11:20:00Z');
    const mismatch = row(SEGMENT_MISMATCH_CONVERSATION, '分段与正文不一致时回退正文',
        '2026-11-02T11:10:00Z');
    const stream = row(STREAM_CONVERSATION, '流式说明与工具执行', '2026-11-02T11:00:00Z');
    const latePhase = row(LATE_PHASE_CONVERSATION, '阶段最后到达且不再有正文', '2026-11-02T10:50:00Z');
    const phaseEdge = row(PHASE_EDGE_CONVERSATION, '部分答复与未知阶段', '2026-11-02T10:40:00Z');
    const tool = row(TOOL_CONVERSATION, '工具生命周期与结局状态', '2026-11-02T10:30:00Z');
    const question = row(QUESTION_CONVERSATION, '等待回答时继续输出', '2026-11-02T10:20:00Z');
    const stopped = row(STOPPED_CONVERSATION, '停止后保留部分输出', '2026-11-02T10:10:00Z');
    const legacy = row(LEGACY_CONVERSATION, '旧历史缺字段仍完整可读', '2026-11-02T10:00:00Z');
    const width = row(WIDTH_CONVERSATION, '窄屏长文本表格代码附件', '2026-11-02T09:50:00Z');
    const race = row(RACE_CONVERSATION, '重复与迟到事件', '2026-11-02T09:40:00Z');
    const savedLive = row(SAVED_LIVE_CONVERSATION, '已保存第一段仍显示第二段', '2026-11-02T09:30:00Z');
    const sameText = row(SAME_TEXT_CONVERSATION, '相同文字不同消息身份', '2026-11-02T09:20:00Z');
    const thought = row(THOUGHT_CONVERSATION, 'ACP 推理流不进正文', '2026-11-02T09:10:00Z');
    const earlyMeta = row(EARLY_META_CONVERSATION, '阶段先到再出正文', '2026-11-02T09:05:00Z');
    const correction = row(CORRECTION_CONVERSATION, '部分答复被原生修正为最终', '2026-11-02T09:02:00Z');
    const queue = row(QUEUE_CONVERSATION, '两轮排队顺序与前一轮输出', '2026-11-02T09:01:00Z');
    const reading = row(READING_CONVERSATION, '长说明阅读与焦点保持', '2026-11-02T08:55:00Z');
    const sameTextSaved = row(SAME_TEXT_SAVED_CONVERSATION, '同文不同身份：已存段不吞新段',
        '2026-11-02T08:53:00Z');
    const legacyOverlap = row(LEGACY_OVERLAP_CONVERSATION, '旧整段与原生事件不重复',
        '2026-11-02T08:51:00Z');
    const legacySame = row(LEGACY_SAME_TEXT_CONVERSATION, '旧 body 缺分段且同文复用',
        '2026-11-02T08:49:00Z');
    const mismatchOverlap = row(MISMATCH_OVERLAP_CONVERSATION, '分段不匹配时回退并按 revision 覆盖',
        '2026-11-02T08:47:00Z');
    const abc = row(ABC_CONVERSATION, '无ID与原生ID混合的 ABC 顺序', '2026-11-02T08:45:00Z');
    const nullRevision = row(NULL_REVISION_CONVERSATION, '保存行缺 runRevision 时保留草稿',
        '2026-11-02T08:43:00Z');
    const aba = row(ABA_CONVERSATION, '同一原生 ID 的 A/B/A 分段', '2026-11-02T08:41:00Z');
    const multiMetadata = row(MULTI_METADATA_CONVERSATION, '多 chunk 后 metadata 纠正阶段',
        '2026-11-02T08:39:00Z');
    const queueAba = row(QUEUE_ABA_CONVERSATION, '排队 A/B/A 的三块顺序', '2026-11-02T08:37:00Z');
    const anonTool = row(ANON_TOOL_CONVERSATION, '匿名工具活动不计数', '2026-11-02T08:35:00Z');
    const mixedTool = row(MIXED_TOOL_CONVERSATION, '匿名与有身份工具混合计数', '2026-11-02T08:33:00Z');
    const snapshotSame = row(SNAPSHOT_SAME_CONVERSATION, '快照领先 SSE：同消息后缀',
        '2026-11-02T08:31:00Z');
    const snapshotOther = row(SNAPSHOT_OTHER_CONVERSATION, '快照领先 SSE：另一消息新段',
        '2026-11-02T08:29:00Z');
    const snapshotAba = row(SNAPSHOT_ABA_CONVERSATION, '快照领先 SSE：A/B/A 保存段',
        '2026-11-02T08:27:00Z');
    const snapshotAnon = row(SNAPSHOT_ANON_CONVERSATION, '快照领先 SSE：匿名后缀不丢',
        '2026-11-02T08:25:00Z');
    const nullCommentary = row(NULL_COMMENTARY_CONVERSATION, '可信段缺 runRevision 保留草稿',
        '2026-11-02T08:23:00Z');
    const sseA = row(SSE_A_CONVERSATION, 'SSE 归属 A 会话', '2026-11-02T09:00:00Z');
    const sseB = row(SSE_B_CONVERSATION, 'SSE 归属 B 会话', '2026-11-02T08:50:00Z');
    const history = row(HISTORY_CONVERSATION, '二十四轮历史与按需展开', '2026-11-02T08:40:00Z');
    const liveFold = row(LIVE_FOLD_CONVERSATION, '运行中展开过程后结束', '2026-11-02T08:30:00Z');
    const commentaryOnly = row(COMMENTARY_ONLY_CONVERSATION, '只有旁白的结束轮次',
        '2026-11-02T08:20:00Z');
    const secondProject = row('c0000000-0000-4000-8000-0000000000ff', '第二项目的安静会话',
        '2026-11-02T03:00:00Z', {projectId: DISPLAY_SECOND_PROJECT_ID});

    const historyMessages: DisplayMessage[] = [message(HISTORY_CONVERSATION, 1000, 'user', '二十四轮历史。')];
    HISTORY_RUN_IDS.forEach((runId, index) => {
        historyMessages.push(message(HISTORY_CONVERSATION, 1001 + index, 'agent',
            `第 ${index + 1} 轮回复`, {runId}));
        if (index < HISTORY_RUN_IDS.length - 1) {
            historyMessages.push(message(HISTORY_CONVERSATION, 1001 + index, 'user', `继续第 ${index + 2} 轮。`));
        }
    });
    // The history page is read as one bounded window; this fixture keeps it below the 50-message request.
    const historySlice = historyMessages.slice(-50);

    const snapshots: Record<string, DisplayRows> = {
        [QUIET_CONVERSATION]: {
            messages: [message(QUIET_CONVERSATION, 1, 'user', '先打开这一页。'),
                message(QUIET_CONVERSATION, 2, 'agent', '这一页没有运行记录，也没有需要回答的提问。')],
            decisions: [], closedDecisions: [], runs: [],
        },
        [SEGMENTS_CONVERSATION]: {
            messages: [
                message(SEGMENTS_CONVERSATION, 10, 'user', '把这一轮拆成工作说明和最终回复。'),
                message(SEGMENTS_CONVERSATION, 11, 'agent', SEGMENT_COMMENTARY,
                    {runId: SEGMENTS_RUN_ID, runRevision: 1}),
                message(SEGMENTS_CONVERSATION, 12, 'agent', SEGMENT_FINAL,
                    {runId: SEGMENTS_RUN_ID, runRevision: 2}),
            ],
            decisions: [], closedDecisions: [],
            runs: [run(SEGMENTS_RUN_ID, SEGMENTS_CONVERSATION, 1, 'ENDED',
                {endReason: 'COMPLETED', outputComplete: true, revision: 4, endedAt: '2026-11-02T05:58:00Z'})],
        },
        [SEGMENTED_MESSAGE_CONVERSATION]: {
            messages: [
                message(SEGMENTED_MESSAGE_CONVERSATION, 20, 'user', '把说明和最终回复分开保存。'),
                message(SEGMENTED_MESSAGE_CONVERSATION, 21, 'agent', SEGMENTED_BODY, {
                    runId: SEGMENTED_MESSAGE_RUN_ID, runRevision: 9,
                    segments: [
                        segment('seg-1', '先看一下依赖。\n\n', 'commentary', 'msg_01', 1, 4),
                        segment('seg-2', '最终说明如下。\n\n', 'final_answer', 'msg_02', 5, 8),
                        segment('seg-3', '附注：未知阶段的一段。', undefined, 'msg_03', 9, 9),
                    ],
                }),
            ],
            decisions: [], closedDecisions: [],
            runs: [run(SEGMENTED_MESSAGE_RUN_ID, SEGMENTED_MESSAGE_CONVERSATION, 1, 'ENDED',
                {endReason: 'COMPLETED', outputComplete: true, revision: 9})],
        },
        [SEGMENT_MISMATCH_CONVERSATION]: {
            messages: [
                message(SEGMENT_MISMATCH_CONVERSATION, 30, 'user', '分段不完整时不能吞掉正文。'),
                message(SEGMENT_MISMATCH_CONVERSATION, 31, 'agent', MISMATCH_BODY, {
                    runId: SEGMENT_MISMATCH_RUN_ID, runRevision: 1,
                    // The contract now returns `segments: []` (always an array) when the recomputation
                    // does not reproduce the stored body; the body is the only safe rendering.
                    segments: [],
                }),
            ],
            decisions: [], closedDecisions: [],
            runs: [run(SEGMENT_MISMATCH_RUN_ID, SEGMENT_MISMATCH_CONVERSATION, 1, 'ENDED',
                {endReason: 'COMPLETED', outputComplete: true, revision: 1})],
        },
        [STREAM_CONVERSATION]: {
            messages: [message(STREAM_CONVERSATION, 40, 'user', '按 Cindy 的方式显示这一轮。')],
            decisions: [], closedDecisions: [],
            runs: [run(STREAM_RUN_ID, STREAM_CONVERSATION, 1, 'RUNNING')],
        },
        [LATE_PHASE_CONVERSATION]: {
            messages: [message(LATE_PHASE_CONVERSATION, 50, 'user', '正文先到，阶段最后到。')],
            decisions: [], closedDecisions: [],
            runs: [run(LATE_PHASE_RUN_ID, LATE_PHASE_CONVERSATION, 1, 'RUNNING')],
        },
        [PHASE_EDGE_CONVERSATION]: {
            messages: [message(PHASE_EDGE_CONVERSATION, 60, 'user', '部分答复不要当成最终答复。')],
            decisions: [], closedDecisions: [],
            runs: [run(PHASE_EDGE_RUN_ID, PHASE_EDGE_CONVERSATION, 1, 'ENDED', {
                endReason: 'COMPLETED', outputComplete: true, revision: 6,
                endedAt: '2026-11-02T05:58:00Z',
            })],
        },
        [TOOL_CONVERSATION]: {
            messages: [message(TOOL_CONVERSATION, 70, 'user', '工具结局不要互相冒充。')],
            decisions: [], closedDecisions: [],
            runs: [run(TOOL_RUN_ID, TOOL_CONVERSATION, 1, 'ENDED', {
                endReason: 'INTERRUPTED', outputComplete: false, revision: 10,
                endedAt: '2026-11-02T05:58:00Z',
            })],
        },
        [QUESTION_CONVERSATION]: {
            messages: [message(QUESTION_CONVERSATION, 80, 'user', '构建前先问我。')],
            decisions: [{
                decisionId: QUESTION_DECISION_ID,
                runId: QUESTION_RUN_ID,
                kind: 'toolPermission',
                question: QUESTION_TEXT,
                options: [{id: 'allow-once', label: '仅本次允许'}, {id: 'deny', label: '拒绝'}],
                deliveryState: 'QUEUED',
                requestedAt: '2026-11-02T05:56:00Z',
                answeredAt: null,
            }],
            closedDecisions: [],
            runs: [run(QUESTION_RUN_ID, QUESTION_CONVERSATION, 1, 'WAITING')],
        },
        [STOPPED_CONVERSATION]: {
            messages: [
                message(STOPPED_CONVERSATION, 90, 'user', '停一下，我看看已经读到了哪里。'),
                message(STOPPED_CONVERSATION, 91, 'agent', STOPPED_PARTIAL,
                    {runId: STOPPED_RUN_ID, runRevision: 4}),
            ],
            decisions: [], closedDecisions: [],
            runs: [run(STOPPED_RUN_ID, STOPPED_CONVERSATION, 1, 'ENDED', {
                endReason: 'CANCELLED', outputComplete: false, revision: 4,
                stopRequestedAt: '2026-11-02T05:57:00Z', stoppedAt: '2026-11-02T05:57:10Z',
                endedAt: '2026-11-02T05:57:10Z',
            })],
        },
        [LEGACY_CONVERSATION]: {
            // A legacy row has no run id, no run revision and no attachment list at all. The cast is the
            // point: this is the shape the contract says older records may have, including a body that was
            // written when thought text was still concatenated into the answer.
            messages: [
                {messageId: messageId(100), conversationId: LEGACY_CONVERSATION, role: 'user',
                    body: '这条记录来自旧版本，没有运行信息。', ordinal: 1,
                    createdAt: '2026-10-01T08:00:00Z'} as unknown as DisplayMessage,
                {messageId: messageId(101), conversationId: LEGACY_CONVERSATION, role: 'agent',
                    body: `${LONG_ZH}\n\n第二段：这条回复没有 phase、没有 runId，仍然必须完整可读。\n\n`
                        + `旧记录里可能有当时保存的 stream=thought 文本：${THOUGHT_MARKER}\n\n`
                        + '| 旧字段 | 缺失 |\n| --- | --- |\n| runId | 是 |\n',
                    ordinal: 2, createdAt: '2026-10-01T08:01:00Z'} as unknown as DisplayMessage,
                {messageId: messageId(102), conversationId: LEGACY_CONVERSATION, role: 'agent',
                    body: '这是同一个旧 run 的第二段文字，没有阶段字段。', ordinal: 3,
                    createdAt: '2026-10-01T08:02:00Z'} as unknown as DisplayMessage,
            ],
            decisions: [], closedDecisions: [], runs: [],
        },
        [WIDTH_CONVERSATION]: {
            messages: [
                message(WIDTH_CONVERSATION, 110, 'user', `${LONG_ZH}\n\n请按这个宽度读完。`, {
                    attachments: [
                        attachment(1, LONG_FILE_NAME, 'file', 10_485_760),
                        attachment(2, 'acceptance-log.txt', 'file', 2_048),
                    ],
                }),
                message(WIDTH_CONVERSATION, 111, 'agent', LONG_AGENT_BODY),
            ],
            decisions: [], closedDecisions: [], runs: [],
        },
        [RACE_CONVERSATION]: {
            messages: [message(RACE_CONVERSATION, 120, 'user', '重复和迟到的事件都不能变成两段文字。')],
            decisions: [], closedDecisions: [],
            runs: [run(RACE_RUN_ID, RACE_CONVERSATION, 1, 'RUNNING')],
        },
        [SAVED_LIVE_CONVERSATION]: {
            messages: [
                message(SAVED_LIVE_CONVERSATION, 130, 'user', '第一段已经保存，第二段还在输出。'),
                // The outer row id is a database UUID; the segment's identity is the native message id.
                // Confusing the two would either hide native-2 or duplicate native-1.
                message(SAVED_LIVE_CONVERSATION, 131, 'agent', SAVED_NATIVE_ONE, {
                    runId: SAVED_LIVE_RUN_ID, runRevision: 2,
                    segments: [segment('saved-1', SAVED_NATIVE_ONE, 'commentary', 'native-1', 1, 2)],
                }),
            ],
            decisions: [], closedDecisions: [],
            runs: [run(SAVED_LIVE_RUN_ID, SAVED_LIVE_CONVERSATION, 1, 'RUNNING')],
        },
        [SAME_TEXT_CONVERSATION]: {
            messages: [message(SAME_TEXT_CONVERSATION, 140, 'user', '两段一样的话都要保留。')],
            decisions: [], closedDecisions: [],
            runs: [run(SAME_TEXT_RUN_ID, SAME_TEXT_CONVERSATION, 1, 'RUNNING')],
        },
        [THOUGHT_CONVERSATION]: {
            messages: [message(THOUGHT_CONVERSATION, 150, 'user', 'ACP 推理不要进正文。')],
            decisions: [], closedDecisions: [],
            runs: [run(THOUGHT_RUN_ID, THOUGHT_CONVERSATION, 1, 'RUNNING')],
        },
        [EARLY_META_CONVERSATION]: {
            messages: [message(EARLY_META_CONVERSATION, 210, 'user', '阶段先到也不能丢正文。')],
            decisions: [], closedDecisions: [],
            runs: [run(EARLY_META_RUN_ID, EARLY_META_CONVERSATION, 1, 'ENDED', {
                endReason: 'COMPLETED', outputComplete: true, revision: 4,
                endedAt: '2026-11-02T05:58:00Z',
            })],
        },
        [CORRECTION_CONVERSATION]: {
            messages: [message(CORRECTION_CONVERSATION, 220, 'user', '先标部分，再原生改成最终。')],
            decisions: [], closedDecisions: [],
            runs: [run(CORRECTION_RUN_ID, CORRECTION_CONVERSATION, 1, 'RUNNING')],
        },
        [QUEUE_CONVERSATION]: {
            messages: [
                message(QUEUE_CONVERSATION, 230, 'user', '第一轮先跑。'),
                message(QUEUE_CONVERSATION, 231, 'agent', QUEUE_FIRST_REPLY,
                    {runId: QUEUE_FIRST_RUN_ID, runRevision: 2}),
                message(QUEUE_CONVERSATION, 232, 'user', QUEUE_SECOND_INPUT,
                    {runId: QUEUE_SECOND_RUN_ID}),
            ],
            decisions: [], closedDecisions: [],
            // Second run is queued, not running: it has no output and must not take the process away
            // from the first run's reply.
            runs: [
                run(QUEUE_SECOND_RUN_ID, QUEUE_CONVERSATION, 2, 'QUEUED'),
                run(QUEUE_FIRST_RUN_ID, QUEUE_CONVERSATION, 1, 'ENDED', {
                    endReason: 'COMPLETED', outputComplete: true, revision: 2,
                    endedAt: '2026-11-02T05:58:00Z',
                }),
            ],
        },
        [READING_CONVERSATION]: {
            messages: [message(READING_CONVERSATION, 240, 'user', '读一段很长的公开说明。')],
            decisions: [], closedDecisions: [],
            runs: [run(READING_RUN_ID, READING_CONVERSATION, 1, 'RUNNING')],
        },
        [SAME_TEXT_SAVED_CONVERSATION]: {
            messages: [
                message(SAME_TEXT_SAVED_CONVERSATION, 250, 'user', '两段一样的话不要互相覆盖。'),
                message(SAME_TEXT_SAVED_CONVERSATION, 251, 'agent', IDENTICAL_TEXT, {
                    runId: SAME_TEXT_SAVED_RUN_ID, runRevision: 1,
                    segments: [segment('same-saved', IDENTICAL_TEXT, undefined, 'native-saved', 1, 1)],
                }),
            ],
            decisions: [], closedDecisions: [],
            runs: [run(SAME_TEXT_SAVED_RUN_ID, SAME_TEXT_SAVED_CONVERSATION, 1, 'RUNNING')],
        },
        [LEGACY_OVERLAP_CONVERSATION]: {
            messages: [
                message(LEGACY_OVERLAP_CONVERSATION, 260, 'user', '旧整段保存后还有新增。'),
                // The row has no native segments (empty array); its runRevision is the only coverage
                // anchor. The events still carry a native message id.
                message(LEGACY_OVERLAP_CONVERSATION, 261, 'agent', LEGACY_SAVED_TEXT, {
                    runId: LEGACY_OVERLAP_RUN_ID, runRevision: 2, segments: [],
                }),
            ],
            decisions: [], closedDecisions: [],
            runs: [run(LEGACY_OVERLAP_RUN_ID, LEGACY_OVERLAP_CONVERSATION, 1, 'RUNNING')],
        },
        [LEGACY_SAME_TEXT_CONVERSATION]: {
            messages: [
                message(LEGACY_SAME_TEXT_CONVERSATION, 270, 'user', '同一句文字重复出现，身份不同。'),
                // Missing `segments` entirely: the same fallback as an empty array.
                {messageId: messageId(271), conversationId: LEGACY_SAME_TEXT_CONVERSATION,
                    runId: LEGACY_SAME_TEXT_RUN_ID, role: 'agent', body: IDENTICAL_TEXT, ordinal: 271,
                    runRevision: 2, createdAt: '2026-11-02T05:51:00Z',
                    attachments: []} as unknown as DisplayMessage,
            ],
            decisions: [], closedDecisions: [],
            runs: [run(LEGACY_SAME_TEXT_RUN_ID, LEGACY_SAME_TEXT_CONVERSATION, 1, 'RUNNING')],
        },
        [MISMATCH_OVERLAP_CONVERSATION]: {
            messages: [
                message(MISMATCH_OVERLAP_CONVERSATION, 280, 'user', '分段不可靠时只按保存 revision。'),
                message(MISMATCH_OVERLAP_CONVERSATION, 281, 'agent', LEGACY_SAVED_TEXT, {
                    runId: MISMATCH_OVERLAP_RUN_ID, runRevision: 2,
                    segments: [segment('bad-seg', '与正文无关的分段。', 'final_answer', 'native-x', 1, 1)],
                }),
            ],
            decisions: [], closedDecisions: [],
            runs: [run(MISMATCH_OVERLAP_RUN_ID, MISMATCH_OVERLAP_CONVERSATION, 1, 'RUNNING')],
        },
        [ABC_CONVERSATION]: {
            messages: [message(ABC_CONVERSATION, 290, 'user', '按 ABC 顺序输出，不要重排。')],
            decisions: [], closedDecisions: [],
            runs: [run(ABC_RUN_ID, ABC_CONVERSATION, 1, 'RUNNING')],
        },
        [NULL_REVISION_CONVERSATION]: {
            messages: [
                message(NULL_REVISION_CONVERSATION, 300, 'user', '保存行没有 runRevision。'),
                message(NULL_REVISION_CONVERSATION, 301, 'agent', NULL_REVISION_TEXT, {
                    runId: NULL_REVISION_RUN_ID, runRevision: null,
                    segments: [segment('nrr-1', NULL_REVISION_TEXT, undefined, 'native-nrr', 2, 2)],
                }),
            ],
            decisions: [], closedDecisions: [],
            runs: [run(NULL_REVISION_RUN_ID, NULL_REVISION_CONVERSATION, 1, 'RUNNING')],
        },
        [ABA_CONVERSATION]: {
            messages: [message(ABA_CONVERSATION, 310, 'user', '同一消息身份分两段，中间夹别的段。')],
            decisions: [], closedDecisions: [],
            runs: [run(ABA_RUN_ID, ABA_CONVERSATION, 1, 'RUNNING')],
        },
        [MULTI_METADATA_CONVERSATION]: {
            messages: [message(MULTI_METADATA_CONVERSATION, 330, 'user', '两段正文后再说它是最终答复。')],
            decisions: [], closedDecisions: [],
            runs: [run(MULTI_METADATA_RUN_ID, MULTI_METADATA_CONVERSATION, 1, 'RUNNING')],
        },
        [QUEUE_ABA_CONVERSATION]: {
            messages: [
                message(QUEUE_ABA_CONVERSATION, 340, 'user', QUEUE_ABA_INPUT_A, {runId: QUEUE_ABA_RUN_ID}),
                message(QUEUE_ABA_CONVERSATION, 341, 'user', QUEUE_ABA_INPUT_B,
                    {runId: QUEUE_ABA_SECOND_RUN_ID}),
                message(QUEUE_ABA_CONVERSATION, 342, 'agent', QUEUE_ABA_REPLY,
                    {runId: QUEUE_ABA_RUN_ID, runRevision: 3}),
            ],
            decisions: [], closedDecisions: [],
            runs: [
                run(QUEUE_ABA_SECOND_RUN_ID, QUEUE_ABA_CONVERSATION, 2, 'QUEUED'),
                run(QUEUE_ABA_RUN_ID, QUEUE_ABA_CONVERSATION, 1, 'ENDED', {
                    endReason: 'COMPLETED', outputComplete: true, revision: 3,
                    endedAt: '2026-11-02T05:58:00Z',
                }),
            ],
        },
        [ANON_TOOL_CONVERSATION]: {
            messages: [
                message(ANON_TOOL_CONVERSATION, 350, 'user', '旧记录里只有匿名工具活动。'),
                message(ANON_TOOL_CONVERSATION, 351, 'agent', ANON_REPLY,
                    {runId: ANON_TOOL_RUN_ID, runRevision: 4}),
            ],
            decisions: [], closedDecisions: [],
            runs: [run(ANON_TOOL_RUN_ID, ANON_TOOL_CONVERSATION, 1, 'ENDED', {
                endReason: 'COMPLETED', outputComplete: true, revision: 4,
                endedAt: '2026-11-02T05:58:00Z',
            })],
        },
        [MIXED_TOOL_CONVERSATION]: {
            messages: [
                message(MIXED_TOOL_CONVERSATION, 360, 'user', '匿名活动和有身份活动混合。'),
                message(MIXED_TOOL_CONVERSATION, 361, 'agent', MIXED_REPLY,
                    {runId: MIXED_TOOL_RUN_ID, runRevision: 5}),
            ],
            decisions: [], closedDecisions: [],
            runs: [run(MIXED_TOOL_RUN_ID, MIXED_TOOL_CONVERSATION, 1, 'ENDED', {
                endReason: 'COMPLETED', outputComplete: true, revision: 5,
                endedAt: '2026-11-02T05:58:00Z',
            })],
        },
        [SNAPSHOT_SAME_CONVERSATION]: {
            messages: [message(SNAPSHOT_SAME_CONVERSATION, 370, 'user', '先显示 A，快照稍后给 A+B。')],
            decisions: [], closedDecisions: [],
            runs: [run(SNAPSHOT_SAME_RUN_ID, SNAPSHOT_SAME_CONVERSATION, 1, 'RUNNING')],
        },
        [SNAPSHOT_OTHER_CONVERSATION]: {
            messages: [message(SNAPSHOT_OTHER_CONVERSATION, 380, 'user', '另一个 native 的新段只在快照里。')],
            decisions: [], closedDecisions: [],
            runs: [run(SNAPSHOT_OTHER_RUN_ID, SNAPSHOT_OTHER_CONVERSATION, 1, 'RUNNING')],
        },
        [SNAPSHOT_ABA_CONVERSATION]: {
            messages: [message(SNAPSHOT_ABA_CONVERSATION, 390, 'user', '快照里是 A/B/A 三段。')],
            decisions: [], closedDecisions: [],
            runs: [run(SNAPSHOT_ABA_RUN_ID, SNAPSHOT_ABA_CONVERSATION, 1, 'RUNNING')],
        },
        [SNAPSHOT_ANON_CONVERSATION]: {
            messages: [message(SNAPSHOT_ANON_CONVERSATION, 400, 'user', '匿名段的后续只存在于快照。')],
            decisions: [], closedDecisions: [],
            runs: [run(SNAPSHOT_ANON_RUN_ID, SNAPSHOT_ANON_CONVERSATION, 1, 'RUNNING')],
        },
        [NULL_COMMENTARY_CONVERSATION]: {
            messages: [message(NULL_COMMENTARY_CONVERSATION, 410, 'user', '先显示说明，稍后到达缺版本的保存行。')],
            decisions: [], closedDecisions: [],
            runs: [run(NULL_COMMENTARY_RUN_ID, NULL_COMMENTARY_CONVERSATION, 1, 'RUNNING')],
        },
        [SSE_A_CONVERSATION]: {
            messages: [message(SSE_A_CONVERSATION, 160, 'user', 'A 会话先跑。')],
            decisions: [], closedDecisions: [],
            runs: [run(SSE_A_RUN_ID, SSE_A_CONVERSATION, 1, 'RUNNING')],
        },
        [SSE_B_CONVERSATION]: {
            messages: [message(SSE_B_CONVERSATION, 170, 'user', 'B 会话也跑。')],
            decisions: [], closedDecisions: [],
            runs: [run(SSE_B_RUN_ID, SSE_B_CONVERSATION, 1, 'RUNNING')],
        },
        [HISTORY_CONVERSATION]: {
            messages: historySlice,
            decisions: [], closedDecisions: [],
            // The server's snapshot carries only the recent run window. The four oldest rounds keep their
            // messages (and their runId) but their RunView is outside the window on purpose.
            runs: HISTORY_RUN_IDS.map((runId, index) => run(runId, HISTORY_CONVERSATION,
                index + 1, 'ENDED', {
                    endReason: 'COMPLETED', outputComplete: true, revision: 4,
                    endedAt: '2026-11-02T05:58:00Z',
                })).reverse(),
            snapshotRuns: 20,
        },
        [LIVE_FOLD_CONVERSATION]: {
            messages: [message(LIVE_FOLD_CONVERSATION, 180, 'user', '过程已经展开。')],
            decisions: [], closedDecisions: [],
            runs: [run(LIVE_FOLD_RUN_ID, LIVE_FOLD_CONVERSATION, 1, 'ENDED', {
                endReason: 'COMPLETED', outputComplete: true, revision: 4,
                endedAt: '2026-11-02T05:58:00Z',
            })],
        },
        [COMMENTARY_ONLY_CONVERSATION]: {
            messages: [message(COMMENTARY_ONLY_CONVERSATION, 190, 'user', '只有旁白就结束。')],
            decisions: [], closedDecisions: [],
            runs: [run(COMMENTARY_ONLY_RUN_ID, COMMENTARY_ONLY_CONVERSATION, 1, 'ENDED', {
                endReason: 'COMPLETED', outputComplete: true, revision: 3,
                endedAt: '2026-11-02T05:58:00Z',
            })],
        },
        [secondProject.conversationId]: {
            messages: [message(secondProject.conversationId, 200, 'user', '另一个项目。')],
            decisions: [], closedDecisions: [], runs: [],
        },
    };

    const seedsByRun: Record<string, DisplayFrameSeed[]> = {
        [SEGMENTS_RUN_ID]: seeds(SEGMENTS_RUN_ID, [
            frame(SEGMENTS_RUN_ID, 1, 'run.turn.started'),
            frame(SEGMENTS_RUN_ID, 2, 'run.tool', {
                itemId: 'seg-item-1', kind: 'commandExecution', text: 'commandExecution: started',
                lifecycle: 'started',
            }),
            frame(SEGMENTS_RUN_ID, 3, 'run.tool', {
                itemId: 'seg-item-1', kind: 'commandExecution', text: 'commandExecution: completed',
                lifecycle: 'completed',
            }),
            frame(SEGMENTS_RUN_ID, 4, 'run.turn.completed', {detail: 'done'}),
        ]),
        [SEGMENTED_MESSAGE_RUN_ID]: seeds(SEGMENTED_MESSAGE_RUN_ID, [
            frame(SEGMENTED_MESSAGE_RUN_ID, 1, 'run.turn.started'),
            frame(SEGMENTED_MESSAGE_RUN_ID, 9, 'run.turn.completed'),
        ]),
        [SEGMENT_MISMATCH_RUN_ID]: seeds(SEGMENT_MISMATCH_RUN_ID, [
            frame(SEGMENT_MISMATCH_RUN_ID, 1, 'run.turn.completed'),
        ]),
        [STREAM_RUN_ID]: seeds(STREAM_RUN_ID, [
            frame(STREAM_RUN_ID, 1, 'run.turn.started', {nativeTurnId: 'turn-stream'}),
            [frame(STREAM_RUN_ID, 2, 'run.text.delta', {
                text: `${STREAM_COMMENTARY}\n`, messageId: 'm-commentary', stream: 'stdout',
                phase: 'commentary',
            }), 40],
            [frame(STREAM_RUN_ID, 3, 'run.tool', {
                itemId: 'stream-item-1', kind: 'commandExecution', text: 'commandExecution: started',
                lifecycle: 'started',
            }), 120],
            [frame(STREAM_RUN_ID, 4, 'run.tool', {
                itemId: 'stream-item-1', kind: 'commandExecution', text: 'commandExecution: completed',
                lifecycle: 'completed',
            }), 120],
            [frame(STREAM_RUN_ID, 5, 'run.text.delta', {
                text: `## 结论\n\n${STREAM_FINAL}\n`, messageId: 'm-final', stream: 'stdout',
                phase: 'final_answer',
            }), 500],
            [frame(STREAM_RUN_ID, 6, 'run.turn.completed', {detail: 'done'}), 120],
        ]),
        [LATE_PHASE_RUN_ID]: seeds(LATE_PHASE_RUN_ID, [
            frame(LATE_PHASE_RUN_ID, 1, 'run.turn.started'),
            frame(LATE_PHASE_RUN_ID, 2, 'run.text.delta', {
                text: `${LATE_PHASE_TEXT}\n`, messageId: 'm-late', stream: 'stdout',
            }),
            frame(LATE_PHASE_RUN_ID, 3, 'run.text.delta', {
                text: `${LATE_PHASE_SECOND}\n`, messageId: 'm-late', stream: 'stdout',
            }),
            // The item boundary calibration is pushed by the test, after it has observed the unknown-phase
            // state; it is a replacement for this message, never another delta.
        ]),
        [PHASE_EDGE_RUN_ID]: seeds(PHASE_EDGE_RUN_ID, [
            frame(PHASE_EDGE_RUN_ID, 1, 'run.turn.started'),
            frame(PHASE_EDGE_RUN_ID, 2, 'run.text.delta', {
                text: PARTIAL_TEXT, messageId: 'm-partial', stream: 'stdout', phase: 'partial_answer',
            }),
            frame(PHASE_EDGE_RUN_ID, 3, 'run.text.delta', {
                text: NO_PHASE_TEXT, messageId: 'm-nophase', stream: 'stdout',
            }),
            frame(PHASE_EDGE_RUN_ID, 4, 'run.text.delta', {
                text: EDGE_COMMENTARY, messageId: 'm-commentary', stream: 'stdout', phase: 'commentary',
            }),
            frame(PHASE_EDGE_RUN_ID, 5, 'run.text.delta', {
                text: PHASE_FINAL_TEXT, messageId: 'm-final', stream: 'stdout', phase: 'final_answer',
            }),
            frame(PHASE_EDGE_RUN_ID, 6, 'run.turn.completed', {detail: 'done'}),
        ]),
        [TOOL_RUN_ID]: seeds(TOOL_RUN_ID, [
            frame(TOOL_RUN_ID, 1, 'run.turn.started'),
            frame(TOOL_RUN_ID, 2, 'run.tool', {
                itemId: 'tool-ok', kind: 'commandExecution', text: 'commandExecution: started',
                lifecycle: 'started',
            }),
            frame(TOOL_RUN_ID, 3, 'run.tool', {
                itemId: 'tool-ok', kind: 'commandExecution', text: 'commandExecution: completed',
                lifecycle: 'completed', nativeStatus: 'completed',
            }),
            frame(TOOL_RUN_ID, 4, 'run.tool', {
                itemId: 'tool-failed', kind: 'fileChange', text: TOOL_FAILURE_TEXT,
                lifecycle: 'started',
            }),
            frame(TOOL_RUN_ID, 5, 'run.tool', {
                itemId: 'tool-failed', kind: 'fileChange', text: TOOL_FAILURE_TEXT,
                lifecycle: 'completed', outcome: 'failed', nativeStatus: 'failed',
            }),
            frame(TOOL_RUN_ID, 6, 'run.tool', {
                itemId: 'tool-declined', kind: 'fileChange', text: TOOL_DECLINED_TEXT,
                lifecycle: 'completed', outcome: 'declined', nativeStatus: 'declined',
            }),
            frame(TOOL_RUN_ID, 7, 'run.tool', {
                itemId: 'tool-nostatus', kind: 'mcpToolCall', text: TOOL_UNKNOWN_TEXT,
                lifecycle: 'completed',
            }),
            frame(TOOL_RUN_ID, 8, 'run.tool', {
                itemId: 'tool-started-only', kind: 'commandExecution', text: 'commandExecution: started',
                lifecycle: 'started',
            }),
            frame(TOOL_RUN_ID, 9, 'run.text.delta', {
                text: '工具只报告了开始，随后这一轮被中断。', messageId: 'm-tool', stream: 'stdout',
            }),
            frame(TOOL_RUN_ID, 10, 'run.turn.interrupted', {detail: 'stopped'}),
        ]),
        [QUESTION_RUN_ID]: seeds(QUESTION_RUN_ID, [
            frame(QUESTION_RUN_ID, 1, 'run.turn.started'),
            frame(QUESTION_RUN_ID, 2, 'run.text.delta', {
                text: '这一步需要你确认，确认前我不会继续构建。\n', messageId: 'm-question',
                stream: 'stdout', phase: 'commentary',
            }),
        ]),
        [STOPPED_RUN_ID]: seeds(STOPPED_RUN_ID, [
            frame(STOPPED_RUN_ID, 1, 'run.turn.started'),
            frame(STOPPED_RUN_ID, 2, 'run.tool', {
                itemId: 'stop-item-1', kind: 'commandExecution', text: 'commandExecution: started',
                lifecycle: 'started',
            }),
            frame(STOPPED_RUN_ID, 3, 'run.text.delta', {
                text: STOPPED_PARTIAL, messageId: 'm-stopped', stream: 'stdout',
            }),
            frame(STOPPED_RUN_ID, 4, 'run.turn.interrupted', {detail: 'stopped by user'}),
        ]),
        [RACE_RUN_ID]: [
            {frame: frame(RACE_RUN_ID, 1, 'run.turn.started')},
            {frame: frame(RACE_RUN_ID, 2, 'run.text.delta', {text: `${DUPLICATE_TEXT}\n`}), duplicate: true},
            {frame: frame(RACE_RUN_ID, 3, 'run.text.delta', {text: `${LATE_TEXT}\n`}), delayMs: 120},
            {frame: frame(RACE_RUN_ID, 4, 'run.turn.completed', {detail: 'done'}), delayMs: 120},
        ],
        [SAVED_LIVE_RUN_ID]: seeds(SAVED_LIVE_RUN_ID, [
            frame(SAVED_LIVE_RUN_ID, 1, 'run.turn.started'),
            frame(SAVED_LIVE_RUN_ID, 2, 'run.text.delta', {
                text: SAVED_NATIVE_ONE, messageId: 'native-1', stream: 'stdout', phase: 'commentary',
            }),
            // The save covers native-1 only up to revision 2; this continuation is newer and must stay.
            frame(SAVED_LIVE_RUN_ID, 3, 'run.text.delta', {
                text: CONTINUATION_TEXT, messageId: 'native-1', stream: 'stdout',
            }),
            frame(SAVED_LIVE_RUN_ID, 4, 'run.text.delta', {
                text: STREAMING_NATIVE_TWO, messageId: 'native-2', stream: 'stdout',
            }),
        ]),
        [SAME_TEXT_RUN_ID]: seeds(SAME_TEXT_RUN_ID, [
            frame(SAME_TEXT_RUN_ID, 1, 'run.turn.started'),
            frame(SAME_TEXT_RUN_ID, 2, 'run.text.delta', {
                text: IDENTICAL_TEXT, messageId: 'same-a', stream: 'stdout', phase: 'final_answer',
            }),
            frame(SAME_TEXT_RUN_ID, 3, 'run.text.delta', {
                text: IDENTICAL_TEXT, messageId: 'same-b', stream: 'stdout', phase: 'final_answer',
            }),
        ]),
        [THOUGHT_RUN_ID]: seeds(THOUGHT_RUN_ID, [
            frame(THOUGHT_RUN_ID, 1, 'run.turn.started'),
            frame(THOUGHT_RUN_ID, 2, 'run.text.delta', {
                text: '公开正文第一段。', messageId: 'm-acp', stream: 'stdout',
            }),
            frame(THOUGHT_RUN_ID, 3, 'run.text.delta', {
                text: THOUGHT_MARKER, messageId: 'm-acp', stream: 'thought',
            }),
            frame(THOUGHT_RUN_ID, 4, 'run.text.delta', {
                text: '公开正文第二段。', messageId: 'm-acp', stream: 'stdout',
            }),
        ]),
        [EARLY_META_RUN_ID]: seeds(EARLY_META_RUN_ID, [
            frame(EARLY_META_RUN_ID, 1, 'run.turn.started'),
            // metadata first: no text, only the native phase of the message that will arrive next.
            frame(EARLY_META_RUN_ID, 2, 'run.text.delta', {
                text: '', messageId: 'm-early', stream: 'stdout', phase: 'final_answer',
                mode: 'metadata',
            }),
            frame(EARLY_META_RUN_ID, 3, 'run.text.delta', {
                text: EARLY_META_TEXT, messageId: 'm-early', stream: 'stdout',
            }),
            frame(EARLY_META_RUN_ID, 4, 'run.turn.completed', {detail: 'done'}),
        ]),
        [CORRECTION_RUN_ID]: seeds(CORRECTION_RUN_ID, [
            frame(CORRECTION_RUN_ID, 1, 'run.turn.started'),
            frame(CORRECTION_RUN_ID, 2, 'run.text.delta', {
                text: CORRECTION_TEXT, messageId: 'm-correct', stream: 'stdout',
            }),
            frame(CORRECTION_RUN_ID, 3, 'run.text.delta', {
                text: '', messageId: 'm-correct', stream: 'stdout', phase: 'partial_answer',
                mode: 'metadata',
            }),
        ]),
        [QUEUE_FIRST_RUN_ID]: seeds(QUEUE_FIRST_RUN_ID, [
            frame(QUEUE_FIRST_RUN_ID, 1, 'run.turn.started'),
            frame(QUEUE_FIRST_RUN_ID, 2, 'run.turn.completed', {detail: 'done'}),
        ]),
        [READING_RUN_ID]: seeds(READING_RUN_ID, [
            frame(READING_RUN_ID, 1, 'run.turn.started'),
            ...Array.from({length: 24}, (_, index) => frame(READING_RUN_ID, index + 2,
                'run.text.delta', {
                    text: readingCommentary(index), messageId: `m-read-${index + 1}`, stream: 'stdout',
                    phase: 'commentary',
                })),
        ]),
        [SAME_TEXT_SAVED_RUN_ID]: seeds(SAME_TEXT_SAVED_RUN_ID, [
            frame(SAME_TEXT_SAVED_RUN_ID, 1, 'run.turn.started'),
            frame(SAME_TEXT_SAVED_RUN_ID, 2, 'run.text.delta', {
                text: IDENTICAL_TEXT, messageId: 'native-live', stream: 'stdout',
            }),
        ]),
        [LEGACY_OVERLAP_RUN_ID]: seeds(LEGACY_OVERLAP_RUN_ID, [
            frame(LEGACY_OVERLAP_RUN_ID, 1, 'run.turn.started'),
            frame(LEGACY_OVERLAP_RUN_ID, 2, 'run.text.delta', {
                text: LEGACY_SAVED_TEXT, messageId: 'm-legacy', stream: 'stdout',
            }),
            frame(LEGACY_OVERLAP_RUN_ID, 3, 'run.text.delta', {
                text: LEGACY_NEW_TEXT, messageId: 'm-legacy', stream: 'stdout',
            }),
        ]),
        [LEGACY_SAME_TEXT_RUN_ID]: seeds(LEGACY_SAME_TEXT_RUN_ID, [
            frame(LEGACY_SAME_TEXT_RUN_ID, 1, 'run.turn.started'),
            frame(LEGACY_SAME_TEXT_RUN_ID, 2, 'run.text.delta', {
                text: IDENTICAL_TEXT, messageId: 'legacy-native-a', stream: 'stdout',
            }),
            // Revision 3 is newer than runRevision 2 and must stay, even though its text is identical.
            frame(LEGACY_SAME_TEXT_RUN_ID, 3, 'run.text.delta', {
                text: IDENTICAL_TEXT, messageId: 'legacy-native-b', stream: 'stdout',
            }),
        ]),
        [MISMATCH_OVERLAP_RUN_ID]: seeds(MISMATCH_OVERLAP_RUN_ID, [
            frame(MISMATCH_OVERLAP_RUN_ID, 1, 'run.turn.started'),
            frame(MISMATCH_OVERLAP_RUN_ID, 2, 'run.text.delta', {
                text: LEGACY_SAVED_TEXT, messageId: 'mismatch-native', stream: 'stdout',
            }),
            frame(MISMATCH_OVERLAP_RUN_ID, 3, 'run.text.delta', {
                text: LEGACY_NEW_TEXT, messageId: 'mismatch-native', stream: 'stdout',
            }),
        ]),
        [ABC_RUN_ID]: seeds(ABC_RUN_ID, [
            frame(ABC_RUN_ID, 1, 'run.turn.started'),
            frame(ABC_RUN_ID, 2, 'run.text.delta', {text: ABC_A, stream: 'stdout'}),
            frame(ABC_RUN_ID, 3, 'run.text.delta', {text: ABC_B, messageId: 'native-b', stream: 'stdout'}),
            frame(ABC_RUN_ID, 4, 'run.text.delta', {text: ABC_C, stream: 'stdout'}),
        ]),
        [NULL_REVISION_RUN_ID]: seeds(NULL_REVISION_RUN_ID, [
            frame(NULL_REVISION_RUN_ID, 1, 'run.turn.started'),
            frame(NULL_REVISION_RUN_ID, 2, 'run.text.delta', {
                text: NULL_REVISION_TEXT, messageId: 'native-nrr', stream: 'stdout',
            }),
        ]),
        [ABA_RUN_ID]: seeds(ABA_RUN_ID, [
            frame(ABA_RUN_ID, 1, 'run.turn.started'),
            frame(ABA_RUN_ID, 2, 'run.text.delta', {
                text: ABA_A, messageId: 'native-a', stream: 'stdout',
            }),
            frame(ABA_RUN_ID, 3, 'run.text.delta', {
                text: ABA_B, messageId: 'native-b', stream: 'stdout',
            }),
            frame(ABA_RUN_ID, 4, 'run.text.delta', {
                text: ABA_A, messageId: 'native-a', stream: 'stdout',
            }),
        ]),
        [MULTI_METADATA_RUN_ID]: seeds(MULTI_METADATA_RUN_ID, [
            frame(MULTI_METADATA_RUN_ID, 1, 'run.turn.started'),
            frame(MULTI_METADATA_RUN_ID, 2, 'run.text.delta', {
                text: MULTI_A, messageId: 'm-multi', stream: 'stdout', phase: 'commentary',
            }),
            frame(MULTI_METADATA_RUN_ID, 3, 'run.text.delta', {
                text: MULTI_B, messageId: 'm-multi', stream: 'stdout', phase: 'commentary',
            }),
        ]),
        [QUEUE_ABA_RUN_ID]: seeds(QUEUE_ABA_RUN_ID, [
            frame(QUEUE_ABA_RUN_ID, 1, 'run.turn.started'),
            frame(QUEUE_ABA_RUN_ID, 2, 'run.tool', {
                itemId: 'queue-aba-item', kind: 'commandExecution',
                text: 'commandExecution: started', lifecycle: 'started',
            }),
            frame(QUEUE_ABA_RUN_ID, 3, 'run.tool', {
                itemId: 'queue-aba-item', kind: 'commandExecution',
                text: 'commandExecution: completed', lifecycle: 'completed',
            }),
        ]),
        [ANON_TOOL_RUN_ID]: seeds(ANON_TOOL_RUN_ID, [
            frame(ANON_TOOL_RUN_ID, 1, 'run.turn.started'),
            frame(ANON_TOOL_RUN_ID, 2, 'run.tool', {
                kind: 'commandExecution', text: ANON_TOOL_TEXT, lifecycle: 'completed',
            }),
            frame(ANON_TOOL_RUN_ID, 3, 'run.turn.completed', {detail: 'done'}),
        ]),
        [MIXED_TOOL_RUN_ID]: seeds(MIXED_TOOL_RUN_ID, [
            frame(MIXED_TOOL_RUN_ID, 1, 'run.turn.started'),
            frame(MIXED_TOOL_RUN_ID, 2, 'run.tool', {
                kind: 'commandExecution', text: MIXED_ANON_TEXT, lifecycle: 'completed',
            }),
            frame(MIXED_TOOL_RUN_ID, 3, 'run.tool', {
                itemId: 'mixed-item', kind: 'commandExecution',
                text: 'commandExecution: started', lifecycle: 'started',
            }),
            frame(MIXED_TOOL_RUN_ID, 4, 'run.tool', {
                itemId: 'mixed-item', kind: 'commandExecution',
                text: 'commandExecution: completed', lifecycle: 'completed',
            }),
            frame(MIXED_TOOL_RUN_ID, 5, 'run.turn.completed', {detail: 'done'}),
        ]),
        [SNAPSHOT_SAME_RUN_ID]: seeds(SNAPSHOT_SAME_RUN_ID, [
            frame(SNAPSHOT_SAME_RUN_ID, 1, 'run.turn.started'),
            // SSE has delivered only A. B exists only in the saved snapshot the test will install.
            frame(SNAPSHOT_SAME_RUN_ID, 2, 'run.text.delta', {
                text: SNAP_A, messageId: 'native-snap', stream: 'stdout', phase: 'commentary',
            }),
        ]),
        [SNAPSHOT_OTHER_RUN_ID]: seeds(SNAPSHOT_OTHER_RUN_ID, [
            frame(SNAPSHOT_OTHER_RUN_ID, 1, 'run.turn.started'),
            frame(SNAPSHOT_OTHER_RUN_ID, 2, 'run.text.delta', {
                text: SNAP_A, messageId: 'native-snap-a', stream: 'stdout', phase: 'commentary',
            }),
        ]),
        [SNAPSHOT_ABA_RUN_ID]: seeds(SNAPSHOT_ABA_RUN_ID, [
            frame(SNAPSHOT_ABA_RUN_ID, 1, 'run.turn.started'),
            frame(SNAPSHOT_ABA_RUN_ID, 2, 'run.text.delta', {
                text: SNAP_A, messageId: 'native-snap-a', stream: 'stdout', phase: 'commentary',
            }),
        ]),
        [SNAPSHOT_ANON_RUN_ID]: seeds(SNAPSHOT_ANON_RUN_ID, [
            frame(SNAPSHOT_ANON_RUN_ID, 1, 'run.turn.started'),
            // No native identity: the page cannot prove node identity, but text must not be lost.
            frame(SNAPSHOT_ANON_RUN_ID, 2, 'run.text.delta', {
                text: SNAP_A, stream: 'stdout', phase: 'commentary',
            }),
        ]),
        [NULL_COMMENTARY_RUN_ID]: seeds(NULL_COMMENTARY_RUN_ID, [
            frame(NULL_COMMENTARY_RUN_ID, 1, 'run.turn.started'),
            frame(NULL_COMMENTARY_RUN_ID, 2, 'run.text.delta', {
                text: NULL_COMMENTARY_TEXT, messageId: 'native-null-rev', stream: 'stdout', phase: 'commentary',
            }),
            // The live draft has a later chunk the older saved row does not carry yet.
            frame(NULL_COMMENTARY_RUN_ID, 3, 'run.text.delta', {
                text: NULL_COMMENTARY_B, messageId: 'native-null-rev', stream: 'stdout', phase: 'commentary',
            }),
        ]),
        [SSE_A_RUN_ID]: seeds(SSE_A_RUN_ID, [
            frame(SSE_A_RUN_ID, 1, 'run.turn.started'),
            frame(SSE_A_RUN_ID, 2, 'run.text.delta', {text: 'A 会话的输出。', messageId: 'm-a',
                stream: 'stdout'}),
        ]),
        [SSE_B_RUN_ID]: seeds(SSE_B_RUN_ID, [
            frame(SSE_B_RUN_ID, 1, 'run.turn.started'),
            frame(SSE_B_RUN_ID, 2, 'run.text.delta', {text: 'B 会话的输出。', messageId: 'm-b',
                stream: 'stdout'}),
        ]),
        [LIVE_FOLD_RUN_ID]: seeds(LIVE_FOLD_RUN_ID, [
            frame(LIVE_FOLD_RUN_ID, 1, 'run.turn.started'),
            frame(LIVE_FOLD_RUN_ID, 2, 'run.tool', {
                itemId: 'fold-item-1', kind: 'commandExecution', text: 'commandExecution: started',
                lifecycle: 'started',
            }),
        ]),
        [COMMENTARY_ONLY_RUN_ID]: seeds(COMMENTARY_ONLY_RUN_ID, [
            frame(COMMENTARY_ONLY_RUN_ID, 1, 'run.turn.started'),
            frame(COMMENTARY_ONLY_RUN_ID, 2, 'run.text.delta', {
                text: COMMENTARY_ONLY_TEXT, messageId: 'm-only', stream: 'stdout', phase: 'commentary',
            }),
            frame(COMMENTARY_ONLY_RUN_ID, 3, 'run.turn.completed', {detail: 'done'}),
        ]),
    };
    HISTORY_RUN_IDS.forEach((runId, index) => {
        // The oldest run only ever started its tool; whether it is shown as "未收到结束状态" depends on
        // the page reading this run's real RunView from the paged JSON response.
        seedsByRun[runId] = index === 0
            ? seeds(runId, [
                frame(runId, 1, 'run.turn.started'),
                frame(runId, 2, 'run.tool', {
                    itemId: `history-item-${index + 1}`, kind: 'commandExecution',
                    text: 'commandExecution: started', lifecycle: 'started',
                }),
                frame(runId, 3, 'run.turn.completed', {detail: 'done'}),
            ])
            : seeds(runId, [
                frame(runId, 1, 'run.turn.started'),
                frame(runId, 2, 'run.tool', {
                    itemId: `history-item-${index + 1}`, kind: 'commandExecution',
                    text: 'commandExecution: started', lifecycle: 'started',
                }),
                frame(runId, 3, 'run.tool', {
                    itemId: `history-item-${index + 1}`, kind: 'commandExecution',
                    text: 'commandExecution: completed', lifecycle: 'completed',
                }),
                frame(runId, 4, 'run.turn.completed', {detail: 'done'}),
            ]);
    });

    return {
        session: {
            actorId: '99999999-9999-4999-8999-999999999999',
            csrfToken: 'cindy-session-display-csrf',
            expiresAt: '2026-11-03T06:00:00Z',
            authenticated: true,
        },
        projects: [
            {
                projectId: DISPLAY_PROJECT_ID,
                name: '会话显示验收项目',
                canonicalDirectory: '/srv/agentsmaster/projects/session-display',
                origin: null,
                defaultProviderId: 'codex',
                defaultModelId: 'gpt-5-codex',
                pinned: true,
            },
            {
                projectId: DISPLAY_SECOND_PROJECT_ID,
                name: '另一个项目',
                canonicalDirectory: '/srv/agentsmaster/projects/another',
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
            occupyingRuns: 1,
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
            models: [{
                id: 'gpt-5-codex', label: 'GPT-5 Codex', description: null, isDefault: true,
                thoughtLevels: [{id: 'high', label: '高', description: null, isDefault: true}],
            }],
            thoughtLevels: [{id: 'high', label: '高', description: null, isDefault: true}],
        },
        active: [quiet, segments, segmentedMessage, mismatch, stream, latePhase, phaseEdge, tool, question,
            stopped, legacy, width, race, savedLive, sameText, sameTextSaved, legacyOverlap, legacySame,
            mismatchOverlap, abc, aba, nullRevision, multiMetadata, queueAba, anonTool, mixedTool, snapshotSame,
            snapshotOther, snapshotAba, snapshotAnon, nullCommentary, thought, earlyMeta, correction, queue,
            reading, sseA, sseB, history, liveFold, commentaryOnly, secondProject],
        snapshots,
        seeds: seedsByRun,
    };
}

/* ---------------------------------- the stub ---------------------------------- */

/**
 * Installs the stub. Playwright serialises this function into the page, so it uses only its parameter and
 * browser globals — no imports and no closure over this module.
 */
export function installDisplayStub({data}: DisplayStubPayload): void {
    const state: DisplayStubState = {
        calls: [], unexpected: [], streams: [], events: [], eventPages: [], snapshotReads: 0,
        snapshotFailures: 0, stops: [], pageProblems: [],
    };
    (window as unknown as {__display: DisplayStubState}).__display = state;
    window.addEventListener('error', event => state.pageProblems.push(String(event.message)));
    window.addEventListener('unhandledrejection', event => state.pageProblems.push(String(event.reason)));

    const encoder = new TextEncoder();
    /** The journal each connection replays from (initial seeds plus everything pushed later). */
    const journal = new Map<string, DisplayFrame[]>();
    for (const [runId, list] of Object.entries(data.seeds)) {
        journal.set(runId, list.map(entry => entry.frame));
    }
    const connections = new Map<string, Set<{write: (frame: DisplayFrame) => void; close: () => void}>>();
    /** Runs whose first connection already closed itself after the seeds (a later retry stays open). */
    const seedStreamsClosed = new Set<string>();
    let failingSnapshots = 0;
    let failingEventPages = 0;

    const control: DisplayControl = {
        pushFrame(runId, frame) {
            const complete: DisplayFrame = {...frame, runId};
            journal.set(runId, [...(journal.get(runId) ?? []), complete]);
            let written = 0;
            for (const connection of connections.get(runId) ?? []) {
                connection.write(complete);
                written += 1;
            }
            return written;
        },
        closeStreams(runId) {
            const open = connections.get(runId);
            if (!open) return 0;
            const count = open.size;
            for (const connection of [...open]) connection.close();
            connections.delete(runId);
            return count;
        },
        setRun(conversationId, runId, patch) {
            const rows = data.snapshots[conversationId];
            const target = rows?.runs.find(item => item.runId === runId);
            if (!target) return false;
            Object.assign(target, patch);
            return true;
        },
        appendMessage(conversationId, appended) {
            const rows = data.snapshots[conversationId];
            if (!rows) return false;
            rows.messages = [...rows.messages, appended];
            return true;
        },
        replaceMessages(conversationId, messages) {
            const rows = data.snapshots[conversationId];
            if (!rows) return false;
            rows.messages = messages;
            return true;
        },
        failNextSnapshot(status) {
            failingSnapshots = status;
        },
        failNextEventPage(status) {
            failingEventPages = status;
        },
        openStreams(runId) {
            return connections.get(runId)?.size ?? 0;
        },
    };
    (window as unknown as {__displayControl: DisplayControl}).__displayControl = control;

    const json = (status: number, body: unknown) => new Response(JSON.stringify(body), {
        status, headers: {'Content-Type': 'application/json'},
    });
    const errorBody = (code: string, message: string) => ({code, message, retryable: false});
    const notFound = (what: string) => json(404, errorBody('NOT_FOUND', `display fixture: ${what}`));
    const invalid = () => json(400, errorBody('INVALID_REQUEST', 'fixture: invalid paging request'));
    const findRow = (id: string) => data.active.find(item => item.conversationId === id);
    const snapshotOf = (conversationId: string, limit = 50) => {
        const item = findRow(conversationId);
        const rows = data.snapshots[conversationId];
        if (!item || !rows) return null;
        const answerable = rows.decisions.some(decision => decision.deliveryState === 'QUEUED'
            && !decision.answer
            && rows.runs.some(run => run.runId === decision.runId
                && (run.state === 'RUNNING' || run.state === 'WAITING')));
        return {
            conversation: {...item, awaitingReview: answerable},
            project: data.projects.find(project => project.projectId === item.projectId)!,
            runs: rows.runs.slice(0, rows.snapshotRuns ?? rows.runs.length),
            messages: rows.messages.slice(-Math.max(1, limit)),
            decisions: rows.decisions,
            closedDecisions: rows.closedDecisions,
            cursors: [],
        };
    };

    /**
     * One SSE answer. A fresh connection writes the seed list with its delays; every connection (fresh or
     * reconnect) replays the journal above its `after`. The body stays open unless the fixture says this
     * run's stream closes after its seeds, which is how a dropped connection is simulated.
     */
    const stream = (conversationId: string, runId: string, after: number, signal: AbortSignal | null) => {
        const record: DisplayStreamRecord = {
            conversationId, runId, after, openedAt: Date.now(), cancelledAt: null, closedAt: null,
            framesWritten: 0,
        };
        state.streams.push(record);
        const open = connections.get(runId) ?? new Set();
        connections.set(runId, open);
        let cancelled = false;
        let closed = false;
        let timer: ReturnType<typeof setTimeout> | null = null;
        let connection: {write: (frame: DisplayFrame) => void; close: () => void} | null = null;
        const markCancelled = () => {
            cancelled = true;
            record.cancelledAt = Date.now();
            if (timer !== null) clearTimeout(timer);
            if (connection) open.delete(connection);
        };
        if (signal?.aborted) markCancelled();
        else signal?.addEventListener('abort', markCancelled, {once: true});

        const body = new ReadableStream<Uint8Array>({
            start(controller) {
                // No per-connection event-id filter: a duplicate frame the server replayed must reach the
                // page, because deduplicating it is the page's job. Only the cursor filters frames.
                const writeNow = (entry: DisplayFrame) => {
                    if (cancelled || closed) return;
                    if (entry.revision <= after) return;
                    record.framesWritten += 1;
                    controller.enqueue(encoder.encode(`data: ${JSON.stringify(entry)}\n\n`));
                };
                connection = {
                    write: (entry: DisplayFrame) => writeNow(entry),
                    close: () => {
                        if (closed) return;
                        closed = true;
                        record.closedAt = Date.now();
                        controller.close();
                        open.delete(connection!);
                    },
                };
                open.add(connection);

                const initial: DisplayFrameSeed[] = after === 0
                    ? (data.seeds[runId] ?? [])
                    // A reconnect learns everything this page never applied, in revision order, with no
                    // artificial delays: the frames are already stored.
                    : (journal.get(runId) ?? [])
                        .slice()
                        .sort((left, right) => left.revision - right.revision)
                        .map(entry => ({frame: entry}));
                let index = 0;
                const pump = () => {
                    if (cancelled || closed) return;
                    while (index < initial.length) {
                        const entry = initial[index++];
                        writeNow(entry.frame);
                        if (entry.duplicate) writeNow(entry.frame);
                        if (entry.delayMs) {
                            timer = setTimeout(pump, entry.delayMs);
                            return;
                        }
                    }
                    if (data.closeAfterSeeds?.[runId] && connection && !seedStreamsClosed.has(runId)) {
                        seedStreamsClosed.add(runId);
                        connection.close();
                    }
                };
                pump();
            },
            cancel() {
                markCancelled();
                record.closedAt = Date.now();
            },
        });
        return new Response(body, {headers: {'Content-Type': 'text/event-stream'}});
    };

    const native = window.fetch.bind(window);
    window.fetch = (async (input: RequestInfo | URL, init?: RequestInit): Promise<Response> => {
        const raw = typeof input === 'string' ? input : input instanceof URL ? input.href : input.url;
        let url: URL;
        try {
            url = new URL(raw, location.origin);
        } catch {
            return native(input, init);
        }
        if (url.origin !== location.origin) {
            throw new Error(`display fixture refuses to leave this origin: ${url.href}`);
        }
        const path = url.pathname;
        if (!path.startsWith('/api/')) return native(input, init);
        const method = (init?.method ?? (input instanceof Request ? input.method : 'GET')).toUpperCase();
        state.calls.push(`${method} ${path}${url.search}`);

        if (path === '/api/auth/session') return json(200, data.session);
        if (path === '/api/setup/result') return json(401, errorBody('UNAUTHENTICATED', 'not set up'));
        if (path === '/api/setup/status') return json(200, {initialized: true});
        if (path === '/api/projects' && method === 'GET') return json(200, data.projects);
        if (path === '/api/providers' && method === 'GET') return json(200, {providers: data.providers});
        if (path === '/api/attachment-policy' && method === 'GET') return json(200, data.attachmentPolicy);
        if (path === '/api/queue' && method === 'GET') return json(200, data.queue);
        if (path === '/api/queue/resume' && method === 'POST') return json(200, data.queue);
        if (/^\/api\/providers\/[^/]+\/catalog$/.test(path) && method === 'GET') return json(200, data.catalog);
        if (/^\/api\/providers\/[^/]+\/catalog\/refresh$/.test(path) && method === 'POST') {
            return json(202, {providerId: 'codex', state: 'READY',
                discoveryId: '77777777-7777-4777-8777-777777777777'});
        }

        // The contract's bounded JSON history read: no long-lived connection, explicit paging.
        const page = path.match(/^\/api\/conversations\/([^/]+)\/runs\/([^/]+)\/events$/);
        if (page && method === 'GET') {
            const conversationId = decodeURIComponent(page[1]);
            const runId = decodeURIComponent(page[2]);
            const rows = data.snapshots[conversationId];
            const target = rows?.runs.find(item => item.runId === runId);
            if (!rows || !target) return notFound('no run for this conversation');
            const after = Number(url.searchParams.get('after') ?? 0);
            const limit = Number(url.searchParams.get('limit') ?? 200);
            if (!Number.isFinite(after) || after < 0 || !Number.isFinite(limit) || limit < 1 || limit > 100) {
                return invalid();
            }
            if (failingEventPages > 0) {
                const status = failingEventPages;
                failingEventPages = 0;
                return json(status, errorBody('INTERNAL_ERROR', 'fixture: history page failed once'));
            }
            const events = (journal.get(runId) ?? [])
                .filter(entry => entry.revision > after)
                .sort((left, right) => left.revision - right.revision)
                .slice(0, limit);
            const nextAfter = events.length > 0 ? events[events.length - 1].revision : after;
            const hasMore = (journal.get(runId) ?? []).some(entry => entry.revision > nextAfter);
            state.eventPages.push({conversationId, runId, after, limit, returned: events.length,
                nextAfter, runState: target.state});
            return json(200, {
                conversationId, runId, after, nextAfter, hasMore,
                complete: !hasMore && target.state === 'ENDED',
                // The contract's page carries the real RunView, so a run outside the snapshot's recent
                // window still has a status instead of being guessed from its messages.
                run: target,
                events,
            });
        }

        const list = path.match(/^\/api\/projects\/([^/]+)\/conversations$/);
        if (list && method === 'GET') {
            const projectId = decodeURIComponent(list[1]);
            const deleted = url.searchParams.get('deleted') === 'true';
            const rows = data.active
                .filter(item => item.projectId === projectId && Boolean(item.deletedAt) === deleted)
                .slice()
                .sort((left, right) => right.lastUsedAt.localeCompare(left.lastUsedAt));
            return json(200, rows.map(item => snapshotOf(item.conversationId)?.conversation ?? item));
        }

        const conversation = path.match(/^\/api\/conversations\/([^/]+)(?:\/(.*))?$/);
        if (conversation) {
            const conversationId = decodeURIComponent(conversation[1]);
            const action = conversation[2] ?? '';
            const item = findRow(conversationId);
            if (!item) return notFound(`no conversation ${conversationId}`);
            if (!action && method === 'GET') return json(200, snapshotOf(conversationId)?.conversation);
            if (action === 'history' && method === 'GET') {
                const messages = data.snapshots[conversationId]?.messages ?? [];
                const before = url.searchParams.get('before');
                const pageMessages = messages
                    .filter(entry => before === null || entry.ordinal < Number(before))
                    .slice(-Number(url.searchParams.get('limit') ?? 50));
                return json(200, {messages: pageMessages, nextBefore: null});
            }
        }

        const attachment = path.match(/^\/api\/conversations\/[^/]+\/attachments\/([^/]+)$/);
        if (attachment && method === 'GET') {
            const id = decodeURIComponent(attachment[1]);
            const found = Object.values(data.snapshots).flatMap(rows => rows.messages)
                .flatMap(entry => entry.attachments)
                .find(candidate => candidate.attachmentId === id);
            return found ? json(200, found) : notFound('no attachment');
        }

        const events = path.match(/^\/api\/conversations\/([^/]+)\/events$/);
        if (events) {
            const conversationId = decodeURIComponent(events[1]);
            const runId = url.searchParams.get('runId');
            const after = url.searchParams.get('after');
            state.events.push({conversationId, runId, after: after === null ? null : Number(after)});
            if (runId) {
                const snapshot = snapshotOf(conversationId);
                if (!snapshot?.runs.some(run => run.runId === runId)) return notFound('no run in this fixture');
                return stream(conversationId, runId, Number(after ?? 0),
                    init?.signal instanceof AbortSignal ? init.signal : null);
            }
            state.snapshotReads += 1;
            if (failingSnapshots > 0) {
                const status = failingSnapshots;
                failingSnapshots = 0;
                state.snapshotFailures += 1;
                return json(status, errorBody('INTERNAL_ERROR', 'fixture: snapshot read failed once'));
            }
            const limit = Number(url.searchParams.get('limit') ?? 50);
            const snapshot = snapshotOf(conversationId, limit);
            return snapshot ? json(200, snapshot) : notFound(`no snapshot for ${conversationId}`);
        }

        const runPath = path.match(/^\/api\/runs\/([^/]+)(?:\/(stop))?$/);
        if (runPath) {
            const runId = decodeURIComponent(runPath[1]);
            const owner = Object.entries(data.snapshots).find(([, rows]) =>
                rows.runs.some(entry => entry.runId === runId));
            if (!owner) return notFound('no run');
            const [conversationId, rows] = owner;
            const target = rows.runs.find(entry => entry.runId === runId)!;
            if (!runPath[2] && method === 'GET') return json(200, target);
            if (runPath[2] === 'stop' && method === 'POST') {
                if (target.state === 'ENDED') {
                    state.stops.push({runId, status: 'already-ended'});
                    return json(202, {runId, status: 'already-ended'});
                }
                target.state = 'ENDED';
                target.endReason = 'CANCELLED';
                target.outputComplete = false;
                target.revision += 1;
                target.stoppedAt = new Date().toISOString();
                target.endedAt = target.stoppedAt;
                for (const decision of rows.decisions) if (decision.runId === runId) {
                    decision.deliveryState = 'EXPIRED';
                }
                state.stops.push({runId, status: 'stopped'});
                return json(202, {runId, status: 'stopped'});
            }
        }

        const answer = path.match(/^\/api\/decisions\/([^/]+)\/answer$/);
        if (answer && method === 'POST') {
            const decisionId = decodeURIComponent(answer[1]);
            const owner = Object.values(data.snapshots).find(rows =>
                [...rows.decisions, ...rows.closedDecisions]
                    .some(decision => decision.decisionId === decisionId));
            const decision = owner && [...owner.decisions, ...owner.closedDecisions]
                .find(item => item.decisionId === decisionId);
            if (!decision) return notFound('no decision');
            decision.deliveryState = 'SENDING';
            decision.answeredAt = new Date().toISOString();
            return json(202, {decisionId, state: 'SENDING', deliveredNow: false, answer: {}});
        }

        state.unexpected.push(`${method} ${path}`);
        return notFound(`no answer for ${method} ${path}`);
    }) as typeof fetch;
}
