/**
 * T4 — independent browser acceptance for the 2026-11-02 "参照 Cindy 优化会话显示" work.
 *
 * <p>This spec owns its own fixture (`cindy-session-display.fixture.ts`) and never edits product code,
 * `api-stub.ts`, `fixtures.ts` or the existing baseline spec. It answers only the console's REST/SSE
 * surface, so a route the page grew fails loudly.
 *
 * <p>Shapes come from `docs/superpowers/plans/2026-11-02-cindy-session-display-contract.md` (updated
 * 2026-11-02: `mode=metadata` empty-text phase updates, `RunEventPage.run`, always-array `segments`)
 * and the user-visible standard from
 * `docs/superpowers/specs/2026-11-02-cindy-session-display-interaction.md` (§10). The suite is active:
 * every case below is asserted, none is parked behind `fixme`.
 *
 * <p>Covered:
 *
 * <ul>
 *   <li>text is never lost or duplicated; commentary/partial/unknown/final follow the three-value phase;
 *       a late `mode=metadata` event updates one segment without carrying text, metadata that arrives
 *       first is inherited by the following delta, a native partial→final correction updates the same
 *       segment, and an unrecognised event type cannot smuggle a phase update;</li>
 *   <li>a stored segment replaces exactly its own live prefix (outer row UUID and native message id are
 *       different things) and a continuation after the saved `lastRevision` stays visible;</li>
 *   <li>a tool's started/completed frames are one activity with an honest status; thought never becomes
 *       new public text; a reload keeps the answer; a dropped stream reconnects at its own cursor;</li>
 *   <li>history reads use the bounded JSON page (with its real `RunView`), on demand, including runs
 *       outside the snapshot window; a failed page keeps earlier pages and retries at the same cursor;</li>
 *   <li>two runs in one conversation keep stored order and a queued successor never replaces the first
 *       run's output; a run's stream never renders in another conversation;</li>
 *   <li>an open process and the reader's position survive new tokens; legacy rows stay complete; and long
 *       text/table/code/attachments do not overflow at 320/390/430/1440px.</li>
 * </ul>
 *
 * <p>Stub, not a deployment: no model, no credentials, no production host. Only the Java + PostgreSQL
 * integration tests can prove the repositories behave the same way; this suite proves what the page does
 * with the frames and rows the server hands it. The four-width screenshots under
 * `.local/cindy-session-display/tester/screenshots/` are real browser output, not the designer's SVG.
 */
import {expect, test, type Locator, type Page} from '@playwright/test';
import {mkdir, writeFile} from 'node:fs/promises';
import {conversationTurns} from '../src/app/session-turns.mjs';
import {messageSegments} from '../src/app/message-segments.mjs';
import {
    ABA_A, ABA_B, ABA_CONVERSATION, ABA_RUN_ID, ABC_A, ABC_B, ABC_C, ABC_CONVERSATION, ABC_RUN_ID,
    COMMENTARY_ONLY_CONVERSATION, COMMENTARY_ONLY_TEXT,
    CONTINUATION_TEXT, CORRECTION_CONVERSATION,
    CORRECTION_RUN_ID, CORRECTION_TEXT, DISPLAY_PROJECT_ID, DUPLICATE_TEXT, EARLY_META_CONVERSATION,
    EARLY_META_TEXT, EDGE_COMMENTARY, HISTORY_CONVERSATION, HISTORY_RUN_IDS, IDENTICAL_TEXT, installDisplayStub,
    LATE_PHASE_SECOND, LATE_PHASE_TEXT, LEGACY_CONVERSATION, LEGACY_NEW_TEXT, LEGACY_OVERLAP_CONVERSATION,
    LEGACY_SAVED_TEXT, LEGACY_SAME_TEXT_CONVERSATION, LIVE_FOLD_CONVERSATION, LIVE_FOLD_RUN_ID,
    LONG_AGENT_BODY, LONG_EN, MISMATCH_BODY, MISMATCH_OVERLAP_CONVERSATION, MIXED_ANON_TEXT,
    MIXED_REPLY, MIXED_TOOL_CONVERSATION, MIXED_TOOL_RUN_ID, MULTI_A, MULTI_B, MULTI_METADATA_CONVERSATION,
    MULTI_METADATA_RUN_ID, NO_PHASE_TEXT, NULL_COMMENTARY_B, NULL_COMMENTARY_CONVERSATION, NULL_COMMENTARY_FINAL,
    NULL_COMMENTARY_RUN_ID, NULL_COMMENTARY_TEXT, NULL_REVISION_CONVERSATION, NULL_REVISION_TEXT, PARTIAL_TEXT, PHASE_EDGE_CONVERSATION,
    PHASE_FINAL_TEXT, QUEUE_ABA_CONVERSATION, QUEUE_ABA_INPUT_A, QUEUE_ABA_INPUT_B, QUEUE_ABA_REPLY,
    QUEUE_ABA_RUN_ID, QUEUE_CONVERSATION, QUEUE_FIRST_REPLY, QUEUE_FIRST_RUN_ID, QUEUE_SECOND_INPUT,
    QUEUE_SECOND_RUN_ID, QUESTION_CONVERSATION, QUESTION_RUN_ID, QUESTION_TEXT,
    RACE_CONVERSATION, RACE_RUN_ID, READING_CONVERSATION, READING_FINAL_TEXT, READING_LINK_TEXT,
    READING_RUN_ID, READING_SELECTION_MARK, readingCommentary, SAME_TEXT_CONVERSATION, SAME_TEXT_RUN_ID,
    SAME_TEXT_SAVED_CONVERSATION, SAVED_LIVE_CONVERSATION, SAVED_LIVE_RUN_ID, SAVED_NATIVE_ONE,
    SEGMENTED_MESSAGE_CONVERSATION, SEGMENT_MISMATCH_CONVERSATION, SEGMENTS_CONVERSATION, SEGMENTS_RUN_ID,
    SEGMENT_COMMENTARY, SEGMENT_FINAL, SNAP_A, SNAP_B_ANON, SNAP_B_OTHER, SNAP_B_SAME, SNAP_FINAL,
    SNAPSHOT_ABA_CONVERSATION, SNAPSHOT_ABA_RUN_ID, SNAPSHOT_ANON_CONVERSATION, SNAPSHOT_ANON_RUN_ID,
    SNAPSHOT_OTHER_CONVERSATION, SNAPSHOT_OTHER_RUN_ID, SNAPSHOT_SAME_CONVERSATION, SNAPSHOT_SAME_RUN_ID,
    SSE_A_CONVERSATION, SSE_A_RUN_ID, SSE_B_CONVERSATION, SSE_B_RUN_ID,
    STOPPED_CONVERSATION, STOPPED_PARTIAL, STREAM_COMMENTARY, STREAM_CONVERSATION, STREAM_FINAL, STREAM_RUN_ID,
    STREAMING_NATIVE_TWO, THOUGHT_CONVERSATION, THOUGHT_MARKER, TOOL_CONVERSATION, TOOL_RUN_ID,
    TOOL_UNKNOWN_TEXT, WIDTH_CONVERSATION, ANON_REPLY, ANON_TOOL_CONVERSATION, ANON_TOOL_RUN_ID, ANON_TOOL_TEXT,
    QUEUE_ABA_SECOND_RUN_ID, displayFixtures, type DisplayFixtureData, type DisplayFrame, type DisplayStubState,
} from './cindy-session-display.fixture';

const EVIDENCE = '../.local/cindy-session-display/tester';
const SCREENSHOTS = `${EVIDENCE}/screenshots`;
const WIDTHS = [320, 390, 430, 1440] as const;
const SNAP_A_VISIBLE = '页面已显示的说明 A，带一个 阅读链接。';
const SNAP_HREF = 'https://example.com/snap-a';

// This runner's Playwright trace writer raced with its own artifact directory on Windows (ENOENT at
// context close turned a passing test red). The suite keeps explicit screenshots and measurement JSON
// instead, under the tester's own evidence directory. Playwright still runs this file's TypeScript; the
// product's `typecheck` script only includes `src/**`, so an actual execution is what proves the wiring.
test.use({trace: 'off'});

const heightFor = (width: number): number => (width >= 1080 ? 900 : 844);

const rowFor = (page: Page, title: string): Locator =>
    page.locator(`.conversation-item[title="${title.replaceAll('"', '\\"')}"]`);

const timeline = (page: Page): Locator => page.locator('.timeline');

const stateOf = (page: Page): Promise<DisplayStubState> =>
    page.evaluate(() => (window as unknown as {__display: DisplayStubState}).__display);

const titleOf = (data: DisplayFixtureData, conversationId: string): string => {
    const row = data.active.find(item => item.conversationId === conversationId);
    if (!row) throw new Error(`fixture has no ${conversationId}`);
    return row.title;
};

/** Installs the suite's own stub, then loads the console on a quiet conversation. */
async function open(page: Page, width = 1440,
                    prepare?: (data: DisplayFixtureData) => void): Promise<DisplayFixtureData> {
    const data = displayFixtures();
    prepare?.(data);
    await page.setViewportSize({width, height: heightFor(width)});
    await page.addInitScript(installDisplayStub, {data});
    await page.goto('/');
    await expect(page.locator('.conversation-item').first()).toBeAttached();
    return data;
}

/** Selects a conversation the way a person does; on a phone the list is a drawer. */
async function select(page: Page, title: string): Promise<void> {
    const row = rowFor(page, title);
    const drawerToggle = page.getByRole('button', {name: '项目与会话'});
    if (!(await row.isVisible()) && (await drawerToggle.isVisible())) await drawerToggle.click();
    await expect(row).toBeVisible();
    await row.click();
    await expect(page.locator('.conversation-header h1')).toContainText(title);
}

/** Opens a fixture conversation and waits for its rows. */
async function openConversation(page: Page, conversationId: string, data: DisplayFixtureData,
                                width = 1440): Promise<void> {
    if (width !== 1440) await page.setViewportSize({width, height: heightFor(width)});
    await select(page, titleOf(data, conversationId));
}

let frameSeq = 100;
/** A frame the test invents; the revision is what the cursor/ordering rules read. */
function pushed(runId: string, revision: number, text: string, extra: Record<string, unknown> = {}):
    Omit<DisplayFrame, 'runId'> {
    frameSeq += 1;
    return {
        eventId: `f1000000-0000-4000-8000-${String(frameSeq).padStart(12, '0')}`,
        revision,
        type: 'run.text.delta',
        occurredAt: new Date().toISOString(),
        payload: {text, stream: 'stdout', ...extra},
    };
}

async function push(page: Page, runId: string, frame: Omit<DisplayFrame, 'runId'>): Promise<number> {
    return page.evaluate(({runId, frame}) => (
        window as unknown as {__displayControl: {pushFrame: (id: string,
            value: Omit<DisplayFrame, 'runId'>) => number}}
    ).__displayControl.pushFrame(runId, frame), {runId, frame});
}

/** How many times `needle` occurs in the timeline's readable text. */
async function occurrences(page: Page, needle: string): Promise<number> {
    // textContent, not innerText: folded process content is still text that must not be lost. Visibility
    // assertions use their own locators.
    const text = await timeline(page).evaluate(node => node.textContent ?? '');
    return text.split(needle).length - 1;
}

async function agentBodies(page: Page): Promise<string[]> {
    return page.locator('.bubble.agent .bubble-body').allInnerTexts();
}

async function processOpen(page: Page): Promise<boolean> {
    const details = page.locator('details.process').first();
    if (!(await details.count())) return false;
    return details.evaluate(node => (node as HTMLDetailsElement).open);
}

async function openProcess(page: Page, details = page.locator('details.process').first()): Promise<Locator> {
    await expect(details).toBeVisible();
    if (!(await details.evaluate(node => (node as HTMLDetailsElement).open))) {
        // Keyboard is also the reliable way to toggle a controlled `<details>`: the page's fold choice is
        // state, and Enter is the same affordance a reader uses.
        await details.locator('summary').focus();
        await page.keyboard.press('Enter');
    }
    await expect(details).toHaveAttribute('open', '');
    return details;
}

function toolRows(page: Page): Locator {
    return page.locator('.process-activities li[data-type="run.tool"]');
}

interface OverflowLevels {
    page: {scroll: number; client: number};
    timeline: {scroll: number; client: number} | null;
    bubbles: {scroll: number; client: number; height: number}[];
}

async function overflowLevels(page: Page): Promise<OverflowLevels> {
    return page.evaluate(() => {
        const measure = (element: Element | null) => element
            ? {scroll: element.scrollWidth, client: element.clientWidth} : null;
        return {
            page: {scroll: document.documentElement.scrollWidth, client: document.documentElement.clientWidth},
            timeline: measure(document.querySelector('.timeline')),
            bubbles: Array.from(document.querySelectorAll('.timeline .bubble, .timeline .decision-card'))
                .map(element => ({
                    scroll: element.scrollWidth,
                    client: element.clientWidth,
                    height: element.getBoundingClientRect().height,
                })),
        };
    });
}

function expectNoOverflow(levels: OverflowLevels, where: string): void {
    expect(levels.page.scroll, `${where}: page scrollWidth`).toBeLessThanOrEqual(levels.page.client + 1);
    if (levels.timeline) {
        expect(levels.timeline.scroll, `${where}: timeline scrollWidth`)
            .toBeLessThanOrEqual(levels.timeline.client + 1);
    }
    for (const [index, bubble] of levels.bubbles.entries()) {
        expect(bubble.scroll, `${where}: bubble ${index} scrollWidth`).toBeLessThanOrEqual(bubble.client + 1);
    }
}

async function writeEvidence(name: string, body: unknown): Promise<void> {
    await mkdir(EVIDENCE, {recursive: true});
    await writeFile(`${EVIDENCE}/${name}.json`, `${JSON.stringify(body, null, 2)}\n`, 'utf8');
}

/** Ends a reading fixture run: an independent final answer arrives, then the run row closes. */
async function completeReadingRun(page: Page): Promise<void> {
    await push(page, READING_RUN_ID, pushed(READING_RUN_ID, 30, `\n${READING_FINAL_TEXT}`, {
        messageId: 'm-read-final', phase: 'final_answer',
    }));
    await page.evaluate((runId) => (
        window as unknown as {__displayControl: {setRun: (conversationId: string, runId: string,
            patch: Record<string, unknown>) => boolean}}
    ).__displayControl.setRun('c0000000-0000-4000-8000-000000000019', runId, {
        state: 'ENDED', endReason: 'COMPLETED', outputComplete: true, revision: 31,
        endedAt: new Date().toISOString(),
    }), READING_RUN_ID);
    await expect(page.locator('.phase')).toContainText('已完成', {timeout: 12_000});
}

/**
 * The real settle handoff: final text (r30), native terminal event (r31), then one atomic save of the
 * complete body + segments (runRevision 32) together with the ENDED row. This is the path a reader hit
 * when the live draft nodes are replaced by a stored message; `completeReadingRun` alone does not cover it.
 */
async function settleReadingRun(page: Page): Promise<void> {
    const commentaries = Array.from({length: 24}, (_, index) => readingCommentary(index));
    const finalText = `\n${READING_FINAL_TEXT}`;
    const body = commentaries.join('') + finalText;
    const segments = [
        ...commentaries.map((text, index) => ({
            segmentId: `rev:${index + 2}`, messageId: `m-read-${index + 1}`, phase: 'commentary', text,
            firstRevision: index + 2, lastRevision: index + 2,
        })),
        {segmentId: 'rev:30', messageId: 'm-read-final', phase: 'final_answer', text: finalText,
            firstRevision: 30, lastRevision: 30},
    ];
    await push(page, READING_RUN_ID, pushed(READING_RUN_ID, 30, finalText, {
        messageId: 'm-read-final', phase: 'final_answer',
    }));
    await push(page, READING_RUN_ID, {
        ...pushed(READING_RUN_ID, 31, ''), type: 'run.turn.completed', payload: {detail: 'done'},
    });
    const result = await page.evaluate(({conversationId, message, runId, patch}) => {
        const control = (window as unknown as {__displayControl: {
            appendMessage: (id: string, value: unknown) => boolean;
            setRun: (id: string, runId: string, patch: Record<string, unknown>) => boolean;
        }}).__displayControl;
        // One task, one snapshot generation: the saved row and the ENDED row land together.
        const appended = control.appendMessage(conversationId, message);
        const ended = control.setRun(conversationId, runId, patch);
        return {appended, ended};
    }, {
        conversationId: READING_CONVERSATION,
        runId: READING_RUN_ID,
        message: {
            messageId: 'b0000000-0000-4000-8000-000000000599', conversationId: READING_CONVERSATION,
            runId: READING_RUN_ID, role: 'agent', body, ordinal: 599, runRevision: 32,
            createdAt: new Date().toISOString(), attachments: [], segments,
        },
        patch: {state: 'ENDED', endReason: 'COMPLETED', outputComplete: true, revision: 32,
            endedAt: new Date().toISOString()},
    });
    expect(result).toEqual({appended: true, ended: true});
    // The stored (phased) message is visible only after the next snapshot poll.
    await expect(page.locator('.bubble.agent .bubble-segment.phase-final_answer'))
        .toHaveCount(1, {timeout: 12_000});
    await expect(page.locator('.phase')).toContainText('已完成');
}

/** Every commentary marker and the final text are present exactly once after the handoff. */
async function expectReadingBodyOnce(page: Page): Promise<void> {
    // The saved row can paint one frame before the covered live draft is dropped; the accepted end state
    // is one copy per commentary revision, so settle on that instead of sampling a transient frame.
    await expect.poll(() => occurrences(page, READING_SELECTION_MARK), {timeout: 5_000}).toBe(1);
    expect(await occurrences(page, '第 12 段公开说明')).toBe(1);
    expect(await occurrences(page, '第 24 段公开说明')).toBe(1);
    expect(await occurrences(page, READING_FINAL_TEXT)).toBe(1);
    await expect(page.locator('.bubble.streaming')).toHaveCount(0);
}

/**
 * Installs a saved message whose body/segments are ahead of the SSE the page has seen, atomically with
 * the ENDED row. This is the boundary where the snapshot contains commentary the live stream never showed.
 */
async function settleSnapshotAhead(page: Page, conversationId: string, runId: string,
                                   body: string, segments: unknown[], ordinal = 799): Promise<void> {
    const result = await page.evaluate(({conversationId: id, runId: run, message, patch}) => {
        const control = (window as unknown as {__displayControl: {
            appendMessage: (conversationId: string, value: unknown) => boolean;
            setRun: (conversationId: string, runId: string, patch: Record<string, unknown>) => boolean;
        }}).__displayControl;
        const appended = control.appendMessage(id, message);
        const ended = control.setRun(id, run, patch);
        return {appended, ended};
    }, {
        conversationId,
        runId,
        message: {messageId: `b0000000-0000-4000-8000-${String(ordinal).padStart(12, '0')}`,
            conversationId, runId, role: 'agent', body, ordinal, runRevision: 10,
            createdAt: new Date().toISOString(), attachments: [], segments},
        patch: {state: 'ENDED', endReason: 'COMPLETED', outputComplete: true, revision: 10,
            endedAt: new Date().toISOString()},
    });
    expect(result).toEqual({appended: true, ended: true});
}

/** Visible rectangles of the timeline's readable content and actions, for overlap checks. */
async function overlayOverlaps(page: Page): Promise<string[]> {
    return page.evaluate(() => {
        const button = document.querySelector('.timeline-latest')?.getBoundingClientRect();
        const viewport = document.querySelector('.timeline')?.getBoundingClientRect();
        if (!button || !viewport) return [];
        const candidates = document.querySelectorAll('.timeline .bubble-body, .timeline .work-note,'
            + '.timeline .message-attachment, .timeline .decision-option, .timeline .decision-actions button,'
            + '.timeline .answered-decisions summary');
        return Array.from(candidates).flatMap(element => {
            const rect = element.getBoundingClientRect();
            // Only the part of the element that is actually visible inside the scrolling timeline can be
            // covered; a clipped-off paragraph still has a rect that reaches under the action row.
            const top = Math.max(rect.top, viewport.top);
            const bottom = Math.min(rect.bottom, viewport.bottom);
            if (rect.width <= 0 || bottom - top <= 0) return [];
            const overlapX = Math.min(button.right, rect.right) - Math.max(button.left, rect.left);
            const overlapY = Math.min(button.bottom, bottom) - Math.max(button.top, top);
            return overlapX > 1 && overlapY > 1 ? [element.className || element.tagName] : [];
        });
    });
}

/* --------------------------- D1/D2/D3 体验回归（designer 2026-11-02） --------------------------- */

test('D1 390px：上翻并选中说明后完成，说明仍可读、选区与滚动位置保留', async ({page}) => {
    const data = await open(page, 390);
    await openConversation(page, READING_CONVERSATION, data, 390);
    await expect(timeline(page)).toContainText('第 24 段公开说明', {timeout: 20_000});

    await timeline(page).evaluate(node => { node.scrollTop = 0; });
    const selected = await page.evaluate(() => {
        const note = document.querySelector('.work-notes .work-note .bubble-body p')
            ?? document.querySelector('.work-notes .work-note .bubble-body');
        if (!note) return '';
        const range = document.createRange();
        range.selectNodeContents(note);
        const selection = window.getSelection();
        selection?.removeAllRanges();
        selection?.addRange(range);
        return selection?.toString() ?? '';
    });
    expect(selected).toContain(READING_SELECTION_MARK);
    const scrollBefore = await timeline(page).evaluate(node => node.scrollTop);
    await mkdir(SCREENSHOTS, {recursive: true});
    await page.screenshot({path: `${SCREENSHOTS}/d1-selection-before.png`, fullPage: false});

    await completeReadingRun(page);

    // The commentary the reader selected must not be moved into a closed disclosure: the same readable
    // text (and the same selection) stays on screen, and the scroll position does not jump.
    expect(await page.evaluate(() => window.getSelection()?.toString() ?? '')).toContain(READING_SELECTION_MARK);
    await page.screenshot({path: `${SCREENSHOTS}/d1-selection-after.png`, fullPage: false});
    await expect(page.locator('.work-notes')).toBeVisible();
    await expect(page.locator('.work-notes')).toContainText(READING_SELECTION_MARK);
    await expect(page.locator('.process-notes')).toHaveCount(0);
    const visibleHeight = await page.locator('.work-notes .work-note').first()
        .evaluate(node => node.getBoundingClientRect().height);
    expect(visibleHeight).toBeGreaterThan(20);
    expect(await timeline(page).evaluate(node => node.scrollTop)).toBeLessThanOrEqual(scrollBefore + 2);
});

test('D1 焦点：过程内说明链接在完成后仍持有实际焦点', async ({page}) => {
    const data = await open(page, 390);
    await openConversation(page, READING_CONVERSATION, data, 390);
    await expect(timeline(page)).toContainText('第 24 段公开说明', {timeout: 20_000});

    // The reader opened the process and focused a link in the public commentary before the run closed.
    const summary = page.locator('details.process summary').first();
    await summary.focus();
    await page.keyboard.press('Enter');
    await expect(page.locator('details.process')).toHaveAttribute('open', '');
    const link = page.locator('.work-notes a', {hasText: READING_LINK_TEXT}).first();
    await link.focus();
    await expect.poll(() => page.evaluate(() => document.activeElement?.textContent ?? ''))
        .toContain(READING_LINK_TEXT);

    await completeReadingRun(page);

    // details.open alone is not enough: the link the reader focused must still be the active element (or
    // its identity restored), and it must still be reachable/visible.
    await expect.poll(() => page.evaluate(() => document.activeElement?.textContent ?? ''))
        .toContain(READING_LINK_TEXT);
    await expect(page.locator('a', {hasText: READING_LINK_TEXT}).first()).toBeVisible();
    expect(await processOpen(page)).toBe(true);
});

test('P1 保存接管：真实保存行到达后，说明内的链接仍持有实际焦点', async ({page}) => {
    const data = await open(page, 390);
    await openConversation(page, READING_CONVERSATION, data, 390);
    await expect(timeline(page)).toContainText('第 24 段公开说明', {timeout: 20_000});

    const link = page.locator('.work-notes a', {hasText: READING_LINK_TEXT}).first();
    await link.focus();
    await expect.poll(() => page.evaluate(() => document.activeElement?.textContent ?? ''))
        .toContain(READING_LINK_TEXT);
    const scrollBefore = await timeline(page).evaluate(node => node.scrollTop);

    await settleReadingRun(page);

    // The saved message replaces the draft nodes. Focus must either stay on the same link node or be
    // restored precisely; simply leaving details.open (or the text existing somewhere) is not enough.
    await expect.poll(() => page.evaluate(() => document.activeElement?.tagName ?? '')).toBe('A');
    const focused = await page.evaluate(() => ({
        text: document.activeElement?.textContent ?? '',
        connected: document.activeElement?.isConnected ?? false,
        visibleHeight: document.activeElement?.getBoundingClientRect().height ?? 0,
    }));
    expect(focused.text).toContain(READING_LINK_TEXT);
    expect(focused.connected).toBe(true);
    expect(focused.visibleHeight).toBeGreaterThan(0);
    await expectReadingBodyOnce(page);
    expect(Math.abs((await timeline(page).evaluate(node => node.scrollTop)) - scrollBefore))
        .toBeLessThanOrEqual(2);
});

test('P1 保存接管：真实保存行到达后，非空选区与阅读锚点保留', async ({page}) => {
    const data = await open(page, 390);
    await openConversation(page, READING_CONVERSATION, data, 390);
    await expect(timeline(page)).toContainText('第 24 段公开说明', {timeout: 20_000});

    await timeline(page).evaluate(node => { node.scrollTop = 0; });
    const selected = await page.evaluate(() => {
        const note = document.querySelector('.work-notes .work-note .bubble-body p')
            ?? document.querySelector('.work-notes .work-note .bubble-body');
        if (!note) return '';
        const range = document.createRange();
        range.selectNodeContents(note);
        const selection = window.getSelection();
        selection?.removeAllRanges();
        selection?.addRange(range);
        return selection?.toString() ?? '';
    });
    expect(selected).toContain(READING_SELECTION_MARK);
    const scrollBefore = await timeline(page).evaluate(node => node.scrollTop);

    await settleReadingRun(page);

    // The selection must survive the draft→saved node replacement (same node or exact restoration).
    const after = await page.evaluate(() => {
        const selection = window.getSelection();
        const range = selection && selection.rangeCount > 0 ? selection.getRangeAt(0) : null;
        const node = range ? (range.startContainer.nodeType === Node.ELEMENT_NODE
            ? range.startContainer as Element : range.startContainer.parentElement) : null;
        return {
            text: selection?.toString() ?? '',
            connected: Boolean(node?.isConnected),
            height: node?.getBoundingClientRect().height ?? 0,
        };
    });
    expect(after.text).toContain(READING_SELECTION_MARK);
    expect(after.connected).toBe(true);
    expect(after.height).toBeGreaterThan(0);
    await expectReadingBodyOnce(page);
    expect(Math.abs((await timeline(page).evaluate(node => node.scrollTop)) - scrollBefore))
        .toBeLessThanOrEqual(2);
});

test('快照领先 SSE（同 native）：保存后 A+B+final 各一次，焦点与锚点保留', async ({page}) => {
    const data = await open(page, 390);
    await openConversation(page, SNAPSHOT_SAME_CONVERSATION, data, 390);
    await expect(timeline(page)).toContainText('页面已显示的说明 A', {timeout: 15_000});
    const link = page.locator('.work-notes a', {hasText: '阅读链接'}).first();
    await expect(link).toHaveAttribute('href', SNAP_HREF);
    expect(await occurrences(page, SNAP_A_VISIBLE)).toBe(1);
    await link.focus();
    const scrollBefore = await timeline(page).evaluate(node => node.scrollTop);

    const body = `${SNAP_A}${SNAP_B_SAME}\n${SNAP_FINAL}`;
    const segments = [
        {segmentId: 'native-snap', messageId: 'native-snap', phase: 'commentary',
            text: `${SNAP_A}${SNAP_B_SAME}`, firstRevision: 2, lastRevision: 6},
        {segmentId: 'm-snap-final', messageId: 'm-snap-final', phase: 'final_answer',
            text: `\n${SNAP_FINAL}`, firstRevision: 7, lastRevision: 7},
    ];
    await settleSnapshotAhead(page, SNAPSHOT_SAME_CONVERSATION, SNAPSHOT_SAME_RUN_ID, body, segments, 801);
    await expect(page.locator('.bubble.agent .bubble-segment.phase-final_answer'))
        .toHaveCount(1, {timeout: 12_000});

    // B was never sent over SSE; it exists only in the saved snapshot and must still be readable.
    expect(await occurrences(page, SNAP_A_VISIBLE)).toBe(1);
    expect(await occurrences(page, SNAP_B_SAME)).toBe(1);
    expect(await occurrences(page, SNAP_FINAL)).toBe(1);
    await expect.poll(() => page.evaluate(() => document.activeElement?.tagName ?? '')).toBe('A');
    expect(await page.evaluate(() => document.activeElement?.getAttribute('href'))).toBe(SNAP_HREF);
    await expect(link).toHaveAttribute('href', SNAP_HREF);
    expect(Math.abs((await timeline(page).evaluate(node => node.scrollTop)) - scrollBefore))
        .toBeLessThanOrEqual(2);
});

test('快照领先 SSE（另一 native）：新评论段 B 不丢，焦点与锚点保留', async ({page}) => {
    const data = await open(page, 390);
    await openConversation(page, SNAPSHOT_OTHER_CONVERSATION, data, 390);
    await expect(timeline(page)).toContainText('页面已显示的说明 A', {timeout: 15_000});
    const link = page.locator('.work-notes a', {hasText: '阅读链接'}).first();
    await expect(link).toHaveAttribute('href', SNAP_HREF);
    expect(await occurrences(page, SNAP_A_VISIBLE)).toBe(1);
    await link.focus();
    const scrollBefore = await timeline(page).evaluate(node => node.scrollTop);

    const body = `${SNAP_A}${SNAP_B_OTHER}\n${SNAP_FINAL}`;
    const segments = [
        {segmentId: 'native-snap-a', messageId: 'native-snap-a', phase: 'commentary',
            text: SNAP_A, firstRevision: 2, lastRevision: 2},
        {segmentId: 'native-snap-b', messageId: 'native-snap-b', phase: 'commentary',
            text: SNAP_B_OTHER, firstRevision: 3, lastRevision: 6},
        {segmentId: 'm-snap-final', messageId: 'm-snap-final', phase: 'final_answer',
            text: `\n${SNAP_FINAL}`, firstRevision: 7, lastRevision: 7},
    ];
    await settleSnapshotAhead(page, SNAPSHOT_OTHER_CONVERSATION, SNAPSHOT_OTHER_RUN_ID, body, segments, 802);
    await expect(page.locator('.bubble.agent .bubble-segment.phase-final_answer'))
        .toHaveCount(1, {timeout: 12_000});

    expect(await occurrences(page, SNAP_A_VISIBLE)).toBe(1);
    expect(await occurrences(page, SNAP_B_OTHER)).toBe(1);
    expect(await occurrences(page, SNAP_FINAL)).toBe(1);
    await expect.poll(() => page.evaluate(() => document.activeElement?.tagName ?? '')).toBe('A');
    expect(await page.evaluate(() => document.activeElement?.getAttribute('href'))).toBe(SNAP_HREF);
    await expect(link).toHaveAttribute('href', SNAP_HREF);
    expect(Math.abs((await timeline(page).evaluate(node => node.scrollTop)) - scrollBefore))
        .toBeLessThanOrEqual(2);
});

test('快照领先 SSE（A/B/A）：唯一 key、原序与 B 都在保存后保留', async ({page}) => {
    const data = await open(page, 390);
    await openConversation(page, SNAPSHOT_ABA_CONVERSATION, data, 390);
    await expect(timeline(page)).toContainText('页面已显示的说明 A', {timeout: 15_000});
    const link = page.locator('.work-notes a', {hasText: '阅读链接'}).first();
    await expect(link).toHaveAttribute('href', SNAP_HREF);
    expect(await occurrences(page, SNAP_A_VISIBLE)).toBe(1);
    await link.focus();
    const scrollBefore = await timeline(page).evaluate(node => node.scrollTop);

    const body = `${SNAP_A}${SNAP_B_OTHER}${SNAP_A}`;
    const segments = [
        {segmentId: 'native-snap-a', messageId: 'native-snap-a', phase: 'commentary',
            text: SNAP_A, firstRevision: 2, lastRevision: 2},
        {segmentId: 'native-snap-b', messageId: 'native-snap-b', phase: 'commentary',
            text: SNAP_B_OTHER, firstRevision: 3, lastRevision: 5},
        {segmentId: 'native-snap-a:2', messageId: 'native-snap-a', phase: 'commentary',
            text: SNAP_A, firstRevision: 6, lastRevision: 6},
    ];
    // Pure segment keys stay unique even though one native identity appears twice.
    const keys = messageSegments({body, segments}).map(segment => segment.key);
    expect(keys).toHaveLength(3);
    expect(new Set(keys).size).toBe(3);

    await settleSnapshotAhead(page, SNAPSHOT_ABA_CONVERSATION, SNAPSHOT_ABA_RUN_ID, body, segments, 803);
    await expect(timeline(page)).toContainText(SNAP_B_OTHER, {timeout: 12_000});

    const bodies = await page.locator('.work-notes .bubble-body').allInnerTexts();
    expect(bodies).toEqual([SNAP_A_VISIBLE, SNAP_B_OTHER, SNAP_A_VISIBLE]);
    expect(await occurrences(page, SNAP_A_VISIBLE)).toBe(2);
    expect(await occurrences(page, SNAP_B_OTHER)).toBe(1);
    expect(await page.evaluate(() => document.activeElement?.getAttribute('href'))).toBe(SNAP_HREF);
    expect(Math.abs((await timeline(page).evaluate(node => node.scrollTop)) - scrollBefore))
        .toBeLessThanOrEqual(2);
});

test('快照领先 SSE（匿名段）：无法证明节点身份时也不能丢新增 B', async ({page}) => {
    const data = await open(page, 390);
    await openConversation(page, SNAPSHOT_ANON_CONVERSATION, data, 390);
    await expect(timeline(page)).toContainText('页面已显示的说明 A', {timeout: 15_000});

    const body = `${SNAP_A}${SNAP_B_ANON}\n${SNAP_FINAL}`;
    const segments = [
        {segmentId: 'rev:2', phase: 'commentary', text: `${SNAP_A}${SNAP_B_ANON}`,
            firstRevision: 2, lastRevision: 6},
        {segmentId: 'rev:7', phase: 'final_answer', text: `\n${SNAP_FINAL}`,
            firstRevision: 7, lastRevision: 7},
    ];
    await settleSnapshotAhead(page, SNAPSHOT_ANON_CONVERSATION, SNAPSHOT_ANON_RUN_ID, body, segments, 804);
    await expect(page.locator('.bubble.agent .bubble-segment.phase-final_answer'))
        .toHaveCount(1, {timeout: 12_000});

    // Anonymous identity may prevent node-identity restoration; the new text still may not be lost.
    expect(await occurrences(page, SNAP_A_VISIBLE)).toBe(1);
    expect(await occurrences(page, SNAP_B_ANON)).toBe(1);
    expect(await occurrences(page, SNAP_FINAL)).toBe(1);
    await expect(page.locator('.bubble.streaming')).toHaveCount(0);
});

test('D1 默认：无人阅读时结束仍按批准规则收起 commentary，正文不重复', async ({page}) => {
    const data = await open(page, 390);
    await openConversation(page, READING_CONVERSATION, data, 390);
    await expect(timeline(page)).toContainText('第 24 段公开说明', {timeout: 20_000});
    // No scroll up, no selection, no focus in the process: the approved default folding still applies.
    await completeReadingRun(page);
    const process = page.locator('details.process').first();
    await expect(process.locator('.process-notes')).toContainText(READING_SELECTION_MARK);
    await expect(process).not.toHaveAttribute('open', '');
    await expect(page.locator('.bubble.agent')).toContainText(READING_FINAL_TEXT);
    expect(await occurrences(page, READING_FINAL_TEXT)).toBe(1);
    await expect(page.locator('.work-notes')).toHaveCount(0);
});

test('D2 过程顺序：工具与运行事件有分组解释，单次调用只一行且中性结束', async ({page}) => {
    const data = await open(page);
    await openConversation(page, SEGMENTS_CONVERSATION, data);
    const summary = page.locator('details.process summary').first();
    await summary.focus();
    await page.keyboard.press('Enter');
    const process = page.locator('details.process').first();
    await expect(process).toHaveAttribute('open', '');

    const structure = await process.evaluate(element => {
        const groups = Array.from(element.querySelectorAll('.process-activities, .process-events'));
        const labels = groups.map(group => {
            let previous = group.previousElementSibling;
            while (previous && !(previous.textContent ?? '').trim()) previous = previous.previousElementSibling;
            // The SUMMARY already names the tool count; it is not a group heading.
            return previous && previous.tagName !== 'SUMMARY' ? (previous.textContent ?? '').trim() : '';
        });
        const times = (root: Element) => Array.from(root.querySelectorAll('li .process-time'))
            .map(node => (node.textContent ?? '').trim());
        return {
            groupCount: groups.length,
            labels,
            groupTimes: groups.map(group => times(group)),
            allTimes: times(element),
            rows: Array.from(element.querySelectorAll('li')).map(node => (node.textContent ?? '').trim()),
        };
    });
    const ascending = (values: string[]) => values.every((value, index) =>
        index === 0 || value.localeCompare(values[index - 1]) >= 0);

    for (const group of structure.groupTimes) expect(ascending(group)).toBe(true);
    if (structure.groupCount >= 2) {
        // Two category lists must say what each category is, so the visual order is not read as a
        // reversed single timeline. The summary is excluded: its tool count is not a group heading.
        const contentText = await process.evaluate(element => {
            const clone = element.cloneNode(true) as HTMLElement;
            clone.querySelector('summary')?.remove();
            return clone.textContent ?? '';
        });
        expect(contentText).toMatch(/工具调用/);
        expect(contentText).toMatch(/运行事件|运行记录/);
    } else {
        // A single merged list must itself follow revision/time order.
        expect(ascending(structure.allTimes)).toBe(true);
    }
    await expect(process.locator('.process-activities li[data-item-id="seg-item-1"]')).toHaveCount(1);
    await expect(process.locator('.process-activities li[data-item-id="seg-item-1"]'))
        .toContainText('已结束');
    expect(await process.innerText()).not.toMatch(/成功/);
});

test('D3 320/390/430：回到最新不遮挡正文或待答操作，出现不抢锚点，键盘可回底', async ({page}) => {
    const data = await open(page, 390);
    await openConversation(page, READING_CONVERSATION, data, 390);
    await expect(timeline(page)).toContainText('第 24 段公开说明', {timeout: 20_000});

    for (const width of [320, 390, 430] as const) {
        await page.setViewportSize({width, height: 844});
        // Long reading body: scroll up (not following) so the explicit action appears.
        await timeline(page).evaluate(node => { node.scrollTop = 0; });
        const scrollBefore = await timeline(page).evaluate(node => node.scrollTop);
        const latest = page.getByRole('button', {name: /回到最新|跳到最新|最新内容/});
        await expect(latest).toBeVisible();
        // The action appearing must not move the reader's anchor.
        expect(Math.abs((await timeline(page).evaluate(node => node.scrollTop)) - scrollBefore))
            .toBeLessThanOrEqual(2);
        expect(await overlayOverlaps(page), `${width}px: latest button covers content`).toEqual([]);
        await mkdir(SCREENSHOTS, {recursive: true});
        await page.screenshot({path: `${SCREENSHOTS}/d3-latest-${width}.png`, fullPage: false});

        // Keyboard: focus the action and press Enter -> following resumes, button disappears.
        await latest.focus();
        await page.keyboard.press('Enter');
        await expect.poll(() => timeline(page).evaluate(node =>
            node.scrollHeight - node.clientHeight - node.scrollTop)).toBeLessThanOrEqual(8);
        await expect(latest).toHaveCount(0);
    }

    // Waiting-answer actions must also stay uncovered at a phone width.
    await page.setViewportSize({width: 390, height: 844});
    await openConversation(page, QUESTION_CONVERSATION, data, 390);
    for (let index = 0; index < 20; index += 1) {
        await push(page, QUESTION_RUN_ID, pushed(QUESTION_RUN_ID, 10 + index,
            `第 ${index + 1} 段补充说明：用来制造可滚动的阅读高度。\n`, {
                messageId: `m-q-${index}`, phase: 'commentary',
            }));
    }
    const card = page.locator('.decision-card');
    await expect(card).toBeVisible();
    // Put the card in view, then scroll up enough to leave follow mode while its actions stay visible.
    await card.scrollIntoViewIfNeeded();
    await timeline(page).evaluate(node => {
        node.scrollTop = Math.max(0, node.scrollTop - 120);
    });
    const latestQuestion = page.getByRole('button', {name: /前往回答/});
    await expect(latestQuestion).toBeVisible();
    const option = card.getByRole('radio', {name: '仅本次允许'});
    if (await option.isVisible()) {
        expect(await overlayOverlaps(page), 'latest button covers waiting-answer actions').toEqual([]);
    }
    await expect(option).toBeEnabled();
});

/* ------------------------------ 已实现：现在就必须成立 ------------------------------ */

test('同一轮的两段已保存回复按顺序完整显示，不合并、不丢字', async ({page}) => {
    const data = await open(page);
    await openConversation(page, SEGMENTS_CONVERSATION, data);
    await expect(timeline(page)).toContainText(SEGMENT_FINAL, {timeout: 15_000});

    const bodies = await agentBodies(page);
    expect(bodies.length).toBe(2);
    expect(bodies[0]).toContain(SEGMENT_COMMENTARY);
    expect(bodies[1]).toContain(SEGMENT_FINAL);
    // Neither segment may leak into the other: a single concatenated bubble would fail both checks.
    expect(bodies[0]).not.toContain(SEGMENT_FINAL);
    expect(bodies[1]).not.toContain(SEGMENT_COMMENTARY);
    expect(await occurrences(page, SEGMENT_COMMENTARY)).toBe(1);
    expect(await occurrences(page, SEGMENT_FINAL)).toBe(1);
    await expect(page.locator('.phase')).toContainText('已完成');
});

test('已结束运行的过程可展开，一次工具调用只计一条且结束是中性状态', async ({page}) => {
    const data = await open(page);
    await openConversation(page, SEGMENTS_CONVERSATION, data);
    const turn = page.locator(`.turn[data-run-id="${SEGMENTS_RUN_ID}"]`);
    await expect(turn).toContainText('1 次工具调用');

    const process = await openProcess(page);
    // started + completed of one itemId are one activity, not two rows.
    await expect(toolRows(page)).toHaveCount(1);
    const row = toolRows(page).first();
    await expect(row).toContainText('命令执行');
    await expect(row).toContainText('已结束');
    await expect(row).not.toContainText('成功');
    await expect(row).toHaveAttribute('data-phase', 'completed');
    // The legacy sentence is not printed as a status or a detail.
    await expect(process).not.toContainText('commandExecution: started');
    // Lifecycle frames stay in the process event list, outside the activity count.
    await expect(process.locator('.process-events li[data-type="run.turn.completed"]')).toHaveCount(1);
});

test('已保存消息的原生分段按阶段显示，未知阶段正文不丢、不贴错误标签', async ({page}) => {
    const data = await open(page);
    await openConversation(page, SEGMENTED_MESSAGE_CONVERSATION, data);

    const bubble = page.locator('.bubble.agent.phased');
    await expect(bubble).toHaveCount(1);
    // Saved commentary belongs to the work log once the turn has an explicit final answer.
    const process = await openProcess(page);
    await expect(process.locator('.process-notes')).toContainText('先看一下依赖。');
    const labels = await bubble.locator('.bubble-segment-label').allInnerTexts();
    expect(labels).toEqual(['回复']);
    await expect(bubble.locator('.bubble-segment.phase-final_answer')).toContainText('最终说明如下。');
    // The unknown-phase segment keeps its text and receives no invented label.
    await expect(bubble).toContainText('附注：未知阶段的一段。');
    expect(await occurrences(page, '附注：未知阶段的一段。')).toBe(1);
    expect(await occurrences(page, '先看一下依赖。')).toBe(1);
    await expect(page.locator('.bubble-segment.phase-partial_answer')).toHaveCount(0);
});

test('分段与正文不一致时回退整段正文，不展示半份分段', async ({page}) => {
    const data = await open(page);
    await openConversation(page, SEGMENT_MISMATCH_CONVERSATION, data);

    await expect(timeline(page)).toContainText(MISMATCH_BODY);
    expect(await occurrences(page, MISMATCH_BODY)).toBe(1);
    await expect(page.locator('.bubble-segment-label')).toHaveCount(0);
    expect(await timeline(page).innerText()).not.toContain('别的正文。');
});

test('流式：commentary 可读、工具单条、final 在外，结束时正文不重复', async ({page}) => {
    const data = await open(page);
    await openConversation(page, STREAM_CONVERSATION, data);
    await expect(timeline(page)).toContainText(STREAM_FINAL, {timeout: 20_000});
    // The run row is still RUNNING: missing future output must not be called incomplete.
    await expect(page.locator('.turn-status.warn')).toHaveCount(0);
    await expect(timeline(page)).not.toContainText('输出不完整');

    expect(await occurrences(page, STREAM_COMMENTARY)).toBe(1);
    expect(await occurrences(page, STREAM_FINAL)).toBe(1);
    // A terminal frame alone is not "the run ended": the snapshot still says RUNNING for one poll, and
    // folding is forbidden on "some ending". The commentary stays readable in the main timeline.
    await openProcess(page);
    await expect(page.locator('.work-notes')).toContainText(STREAM_COMMENTARY);
    await expect(page.locator('.process-notes')).toHaveCount(0);
    await expect(page.locator('.bubble.agent')).toContainText(STREAM_FINAL);
    await expect(page.locator('.bubble.agent')).not.toContainText(STREAM_COMMENTARY);
    // Once the run row itself closes, the explicit final lets the commentary move into the process.
    await page.evaluate((runId) => (
        window as unknown as {__displayControl: {setRun: (conversationId: string, runId: string,
            patch: Record<string, unknown>) => boolean}}
    ).__displayControl.setRun('c0000000-0000-4000-8000-000000000004', runId, {
        state: 'ENDED', endReason: 'COMPLETED', outputComplete: true, revision: 7,
        endedAt: new Date().toISOString(),
    }), STREAM_RUN_ID);
    await expect(page.locator('.process-notes, .work-notes')).toHaveCount(1);
    const commentaryHost = page.locator('.process-notes, .work-notes').first();
    await expect(commentaryHost).toBeVisible();
    await expect(commentaryHost).toContainText(STREAM_COMMENTARY);
    expect(await occurrences(page, STREAM_COMMENTARY)).toBe(1);
    // One call, neutral ending, no success badge.
    await expect(toolRows(page)).toHaveCount(1);
    await expect(toolRows(page).first()).toContainText('已结束');
    expect(await timeline(page).innerText()).not.toMatch(/成功/);
    await mkdir(SCREENSHOTS, {recursive: true});
    await page.screenshot({path: `${SCREENSHOTS}/stream-complete-1440.png`, fullPage: true});
});

test('部分答复与未知阶段：只有 commentary 归过程，partial/未知正文保持在外', async ({page}) => {
    const data = await open(page);
    await openConversation(page, PHASE_EDGE_CONVERSATION, data);
    await expect(timeline(page)).toContainText(PHASE_FINAL_TEXT, {timeout: 15_000});

    const answer = page.locator('.bubble.agent');
    await expect(answer).toContainText(PARTIAL_TEXT);
    await expect(answer).toContainText(NO_PHASE_TEXT);
    await expect(answer).toContainText(PHASE_FINAL_TEXT);
    // A live draft has no invented per-segment labels: only the explicit commentary changes place.
    // partial, unknown and final all stay in the answer area, outside the folded process.
    await expect(page.locator('.process .bubble-segment-label')).toHaveCount(0);
    expect(await occurrences(page, PARTIAL_TEXT)).toBe(1);
    expect(await occurrences(page, NO_PHASE_TEXT)).toBe(1);
    expect(await occurrences(page, PHASE_FINAL_TEXT)).toBe(1);
    // The explicit commentary is in the folded process, not lost with the answer.
    const process = await openProcess(page);
    await expect(process.locator('.process-notes')).toContainText(EDGE_COMMENTARY);
    await expect(process).not.toContainText(PARTIAL_TEXT);
    await expect(process).not.toContainText(NO_PHASE_TEXT);
    expect(await occurrences(page, EDGE_COMMENTARY)).toBe(1);
});

test('只有 commentary 的结束轮次：正文平铺可读，不因没有 final 而藏起', async ({page}) => {
    const data = await open(page);
    await openConversation(page, COMMENTARY_ONLY_CONVERSATION, data);
    await expect(timeline(page)).toContainText(COMMENTARY_ONLY_TEXT, {timeout: 15_000});

    await expect(page.locator('.work-notes')).toBeVisible();
    await expect(page.locator('.work-notes')).toContainText(COMMENTARY_ONLY_TEXT);
    // No final answer exists, so there is nothing that could justify folding the text away.
    await expect(page.locator('.process-notes')).toHaveCount(0);
    await expect(page.locator('.bubble.agent')).toHaveCount(0);
    expect(await occurrences(page, COMMENTARY_ONLY_TEXT)).toBe(1);
    await expect(page.locator('.phase')).toContainText('已完成');
});

test('工具生命周期：已结束/失败/被拒绝/未收到结束状态各自成立，不冒充成功', async ({page}) => {
    const data = await open(page);
    await openConversation(page, TOOL_CONVERSATION, data);
    const turn = page.locator(`.turn[data-run-id="${TOOL_RUN_ID}"]`);
    await expect(turn).toContainText('输出不完整');
    await expect(page.locator('.phase')).toContainText('被中断');

    await openProcess(page);
    await expect(toolRows(page)).toHaveCount(5);
    const ok = toolRows(page).filter({hasText: '命令执行'}).first();
    await expect(ok).toContainText('已结束');
    const failed = toolRows(page).filter({hasText: '失败'});
    await expect(failed).toHaveCount(1);
    await expect(failed).toHaveAttribute('data-outcome', 'failed');
    const declined = toolRows(page).filter({hasText: '被拒绝'});
    await expect(declined).toHaveCount(1);
    await expect(declined).toHaveAttribute('data-outcome', 'declined');
    // A completed frame without an outcome is neutral, never success.
    const neutral = toolRows(page).filter({hasText: TOOL_UNKNOWN_TEXT});
    await expect(neutral).toContainText('已结束');
    await expect(neutral).not.toContainText('成功');
    // Only a start arrived and the run ended: no infinite spinner, no invented ending.
    const startedOnly = toolRows(page).filter({hasText: '未收到结束状态'});
    await expect(startedOnly).toHaveCount(1);
    expect(await timeline(page).innerText()).not.toMatch(/成功/);
    // The disclosure summary is a real 44px touch/keyboard target, not a 12px label.
    const summaryBox = await page.locator('details.process summary').first().boundingBox();
    expect(summaryBox?.height ?? 0).toBeGreaterThanOrEqual(43.5);
    // Status is outside the fold: it remains readable with the process collapsed.
    const details = page.locator('details.process').first();
    await details.locator('summary').click();
    await expect(details).not.toHaveAttribute('open', '');
    await expect(turn).toContainText('输出不完整');
});

test('终态到达时，用户已经展开的过程不被强制收起', async ({page}) => {
    const data = await open(page);
    await openConversation(page, LIVE_FOLD_CONVERSATION, data);
    const process = await openProcess(page);

    // The explicit final arrives first, then the terminal frame. Only the terminal may trigger folding;
    // it must update the same open disclosure instead of closing what the reader opened.
    await push(page, LIVE_FOLD_RUN_ID, pushed(LIVE_FOLD_RUN_ID, 3, PHASE_FINAL_TEXT, {
        messageId: 'm-live-final', phase: 'final_answer',
    }));
    await expect(page.locator('.bubble.agent')).toContainText(PHASE_FINAL_TEXT);
    await push(page, LIVE_FOLD_RUN_ID, {
        ...pushed(LIVE_FOLD_RUN_ID, 4, ''), type: 'run.turn.completed', payload: {detail: 'done'},
    });
    await expect(page.locator('details.process')).toHaveAttribute('open', '');
    expect(await processOpen(page)).toBe(true);
    // A later closed choice is the reader's own and stays closed.
    await process.locator('summary').click();
    await expect(process).not.toHaveAttribute('open', '');
});

test('等待回答卡片在流式输出期间保持可见且可回答，提示在折叠之外', async ({page}) => {
    const data = await open(page);
    await openConversation(page, QUESTION_CONVERSATION, data);

    const card = page.locator('.decision-card');
    await expect(card).toBeVisible();
    await expect(card).toHaveAttribute('data-state', 'QUEUED');
    await expect(card).toContainText(QUESTION_TEXT);
    const allow = card.getByRole('radio', {name: '仅本次允许'});
    await expect(allow).toBeEnabled();
    await expect(card).not.toContainText('不能再回答');
    await expect(page.locator('.process .decision-card')).toHaveCount(0);

    await push(page, 'a0000000-0000-4000-8000-000000000008', pushed(
        'a0000000-0000-4000-8000-000000000008', 3, '补充一句：确认前不会继续。\n'));
    await expect(timeline(page)).toContainText('确认前不会继续');
    await expect(card).toBeVisible();
    await expect(card).toHaveAttribute('data-state', 'QUEUED');
    await expect(allow).toBeEnabled();
    await mkdir(SCREENSHOTS, {recursive: true});
    await page.screenshot({path: `${SCREENSHOTS}/waiting-question-1440.png`, fullPage: true});
});

test('停止后的运行显示已取消与输出不完整，并保留部分输出', async ({page}) => {
    const data = await open(page);
    await openConversation(page, STOPPED_CONVERSATION, data);

    await expect(page.locator('.phase')).toContainText('已取消');
    await expect(page.locator('.phase')).toContainText('输出不完整');
    await expect(page.locator('.turn-status.warn')).toContainText('输出不完整');
    expect(await occurrences(page, STOPPED_PARTIAL)).toBe(1);
    const process = await openProcess(page);
    await expect(process.locator('li[data-type="run.turn.interrupted"]')).toHaveCount(1);
    await expect(process).toContainText('被中断');
    // The incomplete banner is outside the fold and survives collapsing it.
    await process.locator('summary').click();
    await expect(page.locator('.turn-status.warn')).toBeVisible();
});

test('旧历史缺字段仍完整可读，旧正文里的 thought 文本不被裁剪', async ({page}) => {
    const data = await open(page);
    await openConversation(page, LEGACY_CONVERSATION, data);
    await expect(timeline(page)).toContainText('这条回复没有 phase', {timeout: 15_000});

    const bodies = await agentBodies(page);
    expect(bodies.length).toBe(2);
    expect(bodies[0].length).toBeGreaterThan(300);
    expect(bodies[0]).toContain('这条回复没有 phase');
    expect(bodies[1]).toContain('这是同一个旧 run 的第二段文字');
    // Old bodies are never rewritten: the text that was saved then is still readable now.
    expect(await occurrences(page, THOUGHT_MARKER)).toBe(1);
    // No phase was stored, so no segment label or final claim may be invented.
    await expect(page.locator('.bubble-segment-label')).toHaveCount(0);
    await expect(page.locator('.bubble-segment.phase-final_answer')).toHaveCount(0);
    await expect(page.locator('.bubble.agent[data-phase]')).toHaveCount(0);
});

test('重复、迟到与未知事件不产生重复文字；终态先到也不清空正文', async ({page}) => {
    const data = await open(page);
    await openConversation(page, RACE_CONVERSATION, data);

    await expect(timeline(page)).toContainText(DUPLICATE_TEXT, {timeout: 15_000});
    await expect(timeline(page)).toContainText('第二段输出。');
    expect(await occurrences(page, DUPLICATE_TEXT)).toBe(1);
    expect(await occurrences(page, '第二段输出。')).toBe(1);

    // The same frame again, a *new* frame with an older revision, an unknown type, then a new token.
    await push(page, RACE_RUN_ID, {
        eventId: 'f0000000-0000-4000-8000-000000000003', revision: 3, type: 'run.text.delta',
        occurredAt: new Date().toISOString(), payload: {text: `${DUPLICATE_TEXT}\n`, stream: 'stdout'},
    });
    await push(page, RACE_RUN_ID, pushed(RACE_RUN_ID, 2, '迟到的旧版本文字。\n'));
    await push(page, RACE_RUN_ID, {
        ...pushed(RACE_RUN_ID, 5, ''), type: 'run.unknown.event', payload: {detail: 'not understood'},
    });
    await push(page, RACE_RUN_ID, pushed(RACE_RUN_ID, 6, '未知事件之后的文字。\n'));
    await expect(timeline(page)).toContainText('未知事件之后的文字。');
    expect(await occurrences(page, DUPLICATE_TEXT)).toBe(1);
    expect(await occurrences(page, '第二段输出。')).toBe(1);
    expect(await occurrences(page, '迟到的旧版本文字')).toBe(0);
    expect(await timeline(page).innerText()).not.toMatch(/成功|已完成/);

    // The terminal frame is already applied. A stored row that lands later must replace the matching
    // text once, keep the text visible without a blank interval, and never duplicate it.
    const storedBody = `${DUPLICATE_TEXT}\n第二段输出。\n未知事件之后的文字。\n`;
    await page.evaluate((runId) => (
        window as unknown as {__displayControl: {setRun: (conversationId: string, runId: string,
            patch: Record<string, unknown>) => boolean}}
    ).__displayControl.setRun('c0000000-0000-4000-8000-00000000000c', runId, {
        state: 'ENDED', endReason: 'COMPLETED', outputComplete: true, revision: 7,
        endedAt: new Date().toISOString(),
    }), RACE_RUN_ID);
    await page.evaluate(({conversationId, body}) => (
        window as unknown as {__displayControl: {appendMessage: (id: string, value: unknown) => boolean}}
    ).__displayControl.appendMessage(conversationId, {
        messageId: 'b0000000-0000-4000-8000-000000000199', conversationId, runId: 'a0000000-0000-4000-8000-00000000000c',
        role: 'agent', body, ordinal: 199, runRevision: 7,
        createdAt: new Date().toISOString(), attachments: [],
    }), {conversationId: RACE_CONVERSATION, body: storedBody});
    // The page polls the snapshot every four seconds; no reload, so the in-page rows stay authoritative.
    await expect(page.locator('.phase')).toContainText('已完成', {timeout: 12_000});
    await expect(timeline(page)).toContainText('未知事件之后的文字。');
    expect(await occurrences(page, DUPLICATE_TEXT)).toBe(1);
    expect(await occurrences(page, '第二段输出。')).toBe(1);
    await expect(page.locator('.bubble.streaming')).toHaveCount(0);
});

test('已保存第一段与仍在输出的第二段连续可读：外层行 UUID 不当作原生消息身份', async ({page}) => {
    const data = await open(page);
    await openConversation(page, SAVED_LIVE_CONVERSATION, data);

    await expect(timeline(page)).toContainText(STREAMING_NATIVE_TWO, {timeout: 15_000});
    // The stored segment carries native-1 up to revision 2. native-1's revision-3 continuation and
    // native-2 are newer than the save and must stay visible; the saved sentence appears exactly once.
    expect(await occurrences(page, SAVED_NATIVE_ONE)).toBe(1);
    expect(await occurrences(page, CONTINUATION_TEXT)).toBe(1);
    expect(await occurrences(page, STREAMING_NATIVE_TWO)).toBe(1);
    // The saved commentary is presented as readable work notes (not a planted duplicate bubble); the
    // live continuation and native-2 stay visible, and the saved sentence appears exactly once overall.
    await expect(page.locator('.work-notes')).toContainText(SAVED_NATIVE_ONE);
    await expect(page.locator('.work-notes')).toContainText(CONTINUATION_TEXT);
    const draft = page.locator('.bubble.agent.streaming');
    await expect(draft).toContainText(STREAMING_NATIVE_TWO);
    await expect(draft).not.toContainText(SAVED_NATIVE_ONE);
    await expect(draft).not.toContainText(CONTINUATION_TEXT);

    // native-1's late metadata (empty text, same native identity) only changes that identity's phase.
    // It must not use a global segment maximum or text equality to hide native-2, whose text is unsaved.
    await push(page, SAVED_LIVE_RUN_ID, pushed(SAVED_LIVE_RUN_ID, 6, '', {
        messageId: 'native-1', phase: 'final_answer', mode: 'metadata',
    }));
    await expect(timeline(page)).toContainText(STREAMING_NATIVE_TWO);
    expect(await occurrences(page, STREAMING_NATIVE_TWO)).toBe(1);
    expect(await occurrences(page, SAVED_NATIVE_ONE)).toBe(1);
    expect(await occurrences(page, CONTINUATION_TEXT)).toBe(1);
});

test('同文不同原生身份：已保存段不吞掉未保存的相同文字', async ({page}) => {
    const data = await open(page);
    await openConversation(page, SAME_TEXT_SAVED_CONVERSATION, data);
    await expect(timeline(page)).toContainText(IDENTICAL_TEXT, {timeout: 15_000});
    // native-saved is covered by its own segment; native-live has the same text but a different identity
    // and no saved revision, so both copies must remain.
    expect(await occurrences(page, IDENTICAL_TEXT)).toBe(2);
    await expect(page.locator('.bubble.agent:not(.streaming)').filter({hasText: IDENTICAL_TEXT}))
        .toHaveCount(1);
    await expect(page.locator('.bubble.agent.streaming')).toContainText(IDENTICAL_TEXT);
});

test('旧整段 body + 空 segments：按 runRevision 覆盖，不重复已保存正文', async ({page}) => {
    const data = await open(page);
    await openConversation(page, LEGACY_OVERLAP_CONVERSATION, data);
    await expect(timeline(page)).toContainText(LEGACY_NEW_TEXT, {timeout: 15_000});

    // The stored row has no native segments; its runRevision covers the events up to revision 2. The
    // revision-3 text is unsaved and must remain; the saved body must not be duplicated in the draft.
    expect(await occurrences(page, LEGACY_SAVED_TEXT)).toBe(1);
    expect(await occurrences(page, LEGACY_NEW_TEXT)).toBe(1);
    const draft = page.locator('.bubble.agent.streaming');
    await expect(draft).toContainText(LEGACY_NEW_TEXT);
    await expect(draft).not.toContainText(LEGACY_SAVED_TEXT);
    const stored = page.locator('.bubble.agent').filter({hasText: LEGACY_SAVED_TEXT});
    await expect(stored).toHaveCount(1);
});

test('旧 body 缺 segments 字段：同一文字在不同原生 ID 下仍按 runRevision 保留新段', async ({page}) => {
    const data = await open(page);
    await openConversation(page, LEGACY_SAME_TEXT_CONVERSATION, data);
    await expect(timeline(page)).toContainText(IDENTICAL_TEXT, {timeout: 15_000});

    // The saved row has no segments at all and runRevision 2. Both live deltas carry native ids, but a
    // legacy row may not use identity or text equality: revision 2 is covered, revision 3 is not.
    expect(await occurrences(page, IDENTICAL_TEXT)).toBe(2);
    const draft = page.locator('.bubble.agent.streaming');
    await expect(draft).toContainText(IDENTICAL_TEXT);
    await expect(page.locator('.bubble.agent:not(.streaming)').filter({hasText: IDENTICAL_TEXT}))
        .toHaveCount(1);
});

test('streaming ABC（无ID/原生/无ID）→ 保存 → 刷新后仍按 ABC，不重排', async ({page}) => {
    const data = await open(page);
    await openConversation(page, ABC_CONVERSATION, data);
    await expect(timeline(page)).toContainText(ABC_C, {timeout: 15_000});
    const live = await page.locator('.bubble.agent').innerText();
    expect(live.indexOf(ABC_A)).toBeGreaterThanOrEqual(0);
    expect(live.indexOf(ABC_B)).toBeGreaterThan(live.indexOf(ABC_A));
    expect(live.indexOf(ABC_C)).toBeGreaterThan(live.indexOf(ABC_B));

    // The settle writes one row whose segments preserve the streamed order A, B, C. The page must render
    // that stored order, not sort by native identity or by phase (this is the observable half; the save
    // order itself is verified by the backend repository IT).
    const body = `${ABC_A}${ABC_B}${ABC_C}`;
    const segments = [
        {segmentId: 'rev:2', text: ABC_A, firstRevision: 2, lastRevision: 2},
        {segmentId: 'native-b', messageId: 'native-b', text: ABC_B, firstRevision: 3, lastRevision: 3},
        {segmentId: 'rev:4', text: ABC_C, firstRevision: 4, lastRevision: 4},
    ];
    await page.evaluate(({conversationId, body: value, segments: list}) => (
        window as unknown as {__displayControl: {replaceMessages: (id: string, value: unknown[]) => boolean}}
    ).__displayControl.replaceMessages(conversationId, [{
        messageId: 'b0000000-0000-4000-8000-000000000399', conversationId,
        runId: 'a0000000-0000-4000-8000-00000000001f', role: 'agent', body: value, ordinal: 399,
        runRevision: 4, createdAt: new Date().toISOString(), attachments: [], segments: list,
    }]), {conversationId: ABC_CONVERSATION, body, segments});
    await page.evaluate((runId) => (
        window as unknown as {__displayControl: {setRun: (conversationId: string, runId: string,
            patch: Record<string, unknown>) => boolean}}
    ).__displayControl.setRun('c0000000-0000-4000-8000-00000000001f', runId, {
        state: 'ENDED', endReason: 'COMPLETED', outputComplete: true, revision: 4,
        endedAt: new Date().toISOString(),
    }), ABC_RUN_ID);
    await expect(page.locator('.phase')).toContainText('已完成', {timeout: 12_000});
    await expect(page.locator('.bubble.streaming')).toHaveCount(0);
    const stored = await page.locator('.bubble.agent').innerText();
    expect(stored.indexOf(ABC_A)).toBeGreaterThanOrEqual(0);
    expect(stored.indexOf(ABC_B)).toBeGreaterThan(stored.indexOf(ABC_A));
    expect(stored.indexOf(ABC_C)).toBeGreaterThan(stored.indexOf(ABC_B));
    expect(await occurrences(page, ABC_A)).toBe(1);
    expect(await occurrences(page, ABC_B)).toBe(1);
    expect(await occurrences(page, ABC_C)).toBe(1);
});

test('同一原生 ID 的 A/B/A 分段：刷新后不合并、不重排、不丢段', async ({page}) => {
    const data = await open(page);
    await openConversation(page, ABA_CONVERSATION, data);
    await expect(timeline(page)).toContainText(ABA_B, {timeout: 15_000});
    const live = await page.locator('.bubble.agent').innerText();
    expect(live.indexOf(ABA_A)).toBeGreaterThanOrEqual(0);
    expect(live.indexOf(ABA_B)).toBeGreaterThan(live.indexOf(ABA_A));
    expect(live.lastIndexOf(ABA_A)).toBeGreaterThan(live.indexOf(ABA_B));

    // The settle keeps three contiguous segments in stream order. native-a appears twice; the distinct
    // segmentIds keep them apart, so rendering must not merge them by messageId or reorder them.
    const body = `${ABA_A}${ABA_B}${ABA_A}`;
    const segments = [
        {segmentId: 'native-a', messageId: 'native-a', text: ABA_A, firstRevision: 2, lastRevision: 2},
        {segmentId: 'native-b', messageId: 'native-b', text: ABA_B, firstRevision: 3, lastRevision: 3},
        {segmentId: 'native-a:2', messageId: 'native-a', text: ABA_A, firstRevision: 4, lastRevision: 4},
    ];
    await page.evaluate(({conversationId, body: value, segments: list}) => (
        window as unknown as {__displayControl: {replaceMessages: (id: string, value: unknown[]) => boolean}}
    ).__displayControl.replaceMessages(conversationId, [{
        messageId: 'b0000000-0000-4000-8000-000000000499', conversationId,
        runId: 'a0000000-0000-4000-8000-000000000021', role: 'agent', body: value, ordinal: 499,
        runRevision: 4, createdAt: new Date().toISOString(), attachments: [], segments: list,
    }]), {conversationId: ABA_CONVERSATION, body, segments});
    await page.evaluate((runId) => (
        window as unknown as {__displayControl: {setRun: (conversationId: string, runId: string,
            patch: Record<string, unknown>) => boolean}}
    ).__displayControl.setRun('c0000000-0000-4000-8000-000000000021', runId, {
        state: 'ENDED', endReason: 'COMPLETED', outputComplete: true, revision: 4,
        endedAt: new Date().toISOString(),
    }), ABA_RUN_ID);
    await expect(page.locator('.phase')).toContainText('已完成', {timeout: 12_000});
    await expect(page.locator('.bubble.streaming')).toHaveCount(0);

    const bodies = await page.locator('.bubble.agent .bubble-body').allInnerTexts();
    expect(bodies).toEqual([ABA_A, ABA_B, ABA_A]);
    expect(await occurrences(page, ABA_A)).toBe(2);
    expect(await occurrences(page, ABA_B)).toBe(1);
});

test('多 chunk 同 ID 的迟到 metadata：final 覆盖旧 commentary，正文不重复', async ({page}) => {
    const data = await open(page);
    await openConversation(page, MULTI_METADATA_CONVERSATION, data);
    await expect(timeline(page)).toContainText(MULTI_B, {timeout: 15_000});
    // Two normal commentary chunks of one native message: readable work notes, not the final answer.
    await expect(page.locator('.work-notes')).toContainText(MULTI_A);
    await expect(page.locator('.work-notes')).toContainText(MULTI_B);
    await expect(page.locator('.bubble.agent')).toHaveCount(0);

    // The metadata correction must win over the earlier chunks' phase.
    await push(page, MULTI_METADATA_RUN_ID, pushed(MULTI_METADATA_RUN_ID, 4, '', {
        messageId: 'm-multi', phase: 'final_answer', mode: 'metadata',
    }));
    await expect(page.locator('.bubble.agent .bubble-role')).toContainText('Agent 回复 · 正在输出');
    await expect(page.locator('.bubble.agent')).toContainText(MULTI_A);
    await expect(page.locator('.bubble.agent')).toContainText(MULTI_B);
    await expect(page.locator('.work-notes')).toHaveCount(0);
    expect(await occurrences(page, MULTI_A)).toBe(1);
    expect(await occurrences(page, MULTI_B)).toBe(1);

    // Save the same single native segment with the corrected final phase: no duplicate, no re-split.
    const multiBody = `${MULTI_A}${MULTI_B}`;
    const multiSegments = [{segmentId: 'm-multi', messageId: 'm-multi', phase: 'final_answer',
        text: multiBody, firstRevision: 2, lastRevision: 4}];
    await push(page, MULTI_METADATA_RUN_ID, {
        ...pushed(MULTI_METADATA_RUN_ID, 5, ''), type: 'run.turn.completed', payload: {detail: 'done'},
    });
    await page.evaluate(({conversationId, body: value, segments: list}) => (
        window as unknown as {__displayControl: {replaceMessages: (id: string, value: unknown[]) => boolean}}
    ).__displayControl.replaceMessages(conversationId, [{
        messageId: 'b0000000-0000-4000-8000-000000000699', conversationId,
        runId: 'a0000000-0000-4000-8000-000000000022', role: 'agent',
        body: value, ordinal: 699, runRevision: 5,
        createdAt: new Date().toISOString(), attachments: [],
        segments: list,
    }]), {conversationId: MULTI_METADATA_CONVERSATION, body: multiBody, segments: multiSegments});
    await page.evaluate((runId) => (
        window as unknown as {__displayControl: {setRun: (conversationId: string, runId: string,
            patch: Record<string, unknown>) => boolean}}
    ).__displayControl.setRun('c0000000-0000-4000-8000-000000000022', runId, {
        state: 'ENDED', endReason: 'COMPLETED', outputComplete: true, revision: 5,
        endedAt: new Date().toISOString(),
    }), MULTI_METADATA_RUN_ID);
    await expect(page.locator('.bubble-segment.phase-final_answer')).toHaveCount(1, {timeout: 12_000});
    await expect(page.locator('.bubble-segment-label')).toHaveText(['回复']);
    expect(await occurrences(page, MULTI_A)).toBe(1);
    expect(await occurrences(page, MULTI_B)).toBe(1);
});

test('排队 A/B/A：全局顺序不变、每块 key 唯一、过程只归属实际承载块', async ({page}) => {
    // Pure projection: the same-run non-contiguous blocks must have three distinct keys, in stored order.
    const turns = conversationTurns({
        messages: [
            {messageId: 'u-a', conversationId: QUEUE_ABA_CONVERSATION, runId: QUEUE_ABA_RUN_ID,
                role: 'user', body: QUEUE_ABA_INPUT_A, ordinal: 1, runRevision: null,
                createdAt: '2026-11-02T05:00:00Z', attachments: []},
            {messageId: 'u-b', conversationId: QUEUE_ABA_CONVERSATION, runId: QUEUE_ABA_SECOND_RUN_ID,
                role: 'user', body: QUEUE_ABA_INPUT_B, ordinal: 2, runRevision: null,
                createdAt: '2026-11-02T05:00:01Z', attachments: []},
            {messageId: 'a-a', conversationId: QUEUE_ABA_CONVERSATION, runId: QUEUE_ABA_RUN_ID,
                role: 'agent', body: QUEUE_ABA_REPLY, ordinal: 3, runRevision: 3,
                createdAt: '2026-11-02T05:00:02Z', attachments: []},
        ] as never,
        runs: [
            {runId: QUEUE_ABA_SECOND_RUN_ID, state: 'QUEUED'},
            {runId: QUEUE_ABA_RUN_ID, state: 'ENDED'},
        ] as never,
        tail: null, processes: {},
    });
    const keys = turns.map(turn => turn.key);
    expect(keys).toHaveLength(3);
    expect(new Set(keys).size).toBe(3);
    expect(turns.flatMap(turn => turn.messages.map(message => message.messageId)))
        .toEqual(['u-a', 'u-b', 'a-a']);

    const data = await open(page);
    await openConversation(page, QUEUE_ABA_CONVERSATION, data);
    await expect(timeline(page)).toContainText(QUEUE_ABA_REPLY, {timeout: 15_000});
    const sections = page.locator('.turn');
    await expect(sections).toHaveCount(3);
    const runOrder = await sections.evaluateAll(nodes =>
        nodes.map(node => node.getAttribute('data-run-id')));
    expect(runOrder).toEqual([QUEUE_ABA_RUN_ID, QUEUE_ABA_SECOND_RUN_ID, QUEUE_ABA_RUN_ID]);
    const textOrder = await page.locator('.timeline-entry').allInnerTexts();
    const joined = textOrder.join('\n');
    expect(joined.indexOf(QUEUE_ABA_INPUT_A)).toBeLessThan(joined.indexOf(QUEUE_ABA_INPUT_B));
    expect(joined.indexOf(QUEUE_ABA_INPUT_B)).toBeLessThan(joined.indexOf(QUEUE_ABA_REPLY));
    // The process (and its on-demand entry) belongs to the block that actually carries run A's reply.
    await expect(page.locator('details.process')).toHaveCount(1);
    const replyTurn = page.locator('.turn').filter({hasText: QUEUE_ABA_REPLY});
    await expect(replyTurn.locator('details.process')).toHaveCount(1);
    const inputTurn = page.locator('.turn').filter({hasText: QUEUE_ABA_INPUT_A});
    await expect(inputTurn.locator('details.process, .process-load')).toHaveCount(0);
    await expect(page.locator('.turn').filter({hasText: QUEUE_ABA_INPUT_B}))
        .toContainText('这一轮还在排队');
});

test('匿名工具活动可见但不计调用；混合时只计有 itemId 的活动', async ({page}) => {
    const data = await open(page);
    await openConversation(page, ANON_TOOL_CONVERSATION, data);
    const process = await openProcess(page, timeline(page).locator(
        '[data-run-id="' + ANON_TOOL_RUN_ID + '"] details.process'));
    // The legacy activity is shown as an activity record, not as a counted call.
    await expect(process.locator('.process-activities li[data-type="run.tool"]'))
        .toHaveCount(1);
    await expect(process.locator('.process-activities li[data-type="run.tool"][data-item-id]'))
        .toHaveCount(0);
    await expect(process.locator('summary')).not.toContainText(/次工具调用/);
    const anonBadge = await page.locator('.bubble.agent .bubble-evidence').innerText();
    expect(anonBadge).not.toMatch(/次工具调用/);

    await openConversation(page, MIXED_TOOL_CONVERSATION, data);
    const mixed = await openProcess(page, timeline(page).locator(
        '[data-run-id="' + MIXED_TOOL_RUN_ID + '"] details.process'));
    await expect(mixed.locator('summary')).toContainText('1 次工具调用');
    await expect(mixed.locator('summary')).not.toContainText('2 次工具调用');
    await expect(mixed.locator('.process-activities li[data-type="run.tool"]')).toHaveCount(2);
    await expect(mixed.locator('.process-activities li[data-type="run.tool"][data-item-id]'))
        .toHaveCount(1);
    await expect(page.locator('.bubble.agent .bubble-evidence')).toContainText('1 次工具调用');
    await writeEvidence('anonymous-tool-count', {anonBadge});
});

test('可信 segments 但保存行 runRevision=null：草稿不被清空', async ({page}) => {
    const data = await open(page);
    await openConversation(page, NULL_REVISION_CONVERSATION, data);
    await expect(timeline(page)).toContainText(NULL_REVISION_TEXT, {timeout: 15_000});

    // Segments are usable (join == body) and carry the native identity, but the saved row has no
    // runRevision. Without a saved coverage anchor the page must keep the live draft; clearing it would
    // drop text whose persistence is not proven. The stored row and the draft may show the same text.
    await expect(page.locator('.bubble.agent.streaming')).toContainText(NULL_REVISION_TEXT);
    expect(await occurrences(page, NULL_REVISION_TEXT)).toBe(2);
});

test('可信 commentary 段但 runRevision=null：渲染层不得按 key 吞掉较新的 live 草稿', async ({page}) => {
    const data = await open(page, 390);
    await openConversation(page, NULL_COMMENTARY_CONVERSATION, data, 390);
    await expect(timeline(page)).toContainText(NULL_COMMENTARY_B, {timeout: 15_000});
    const link = page.locator('.work-notes a', {hasText: '阅读链接'}).first();
    await expect(link).toHaveAttribute('href', 'https://example.com/null-rev');
    await link.focus();

    // The saved row is older than the live stream (A only) and has no runRevision, so it proves no
    // coverage. Projection keeps A+B; the renderer must not replace the newer draft with saved A by key.
    const body = `${NULL_COMMENTARY_TEXT}\n${NULL_COMMENTARY_FINAL}`;
    const segments = [
        {segmentId: 'native-null-rev', messageId: 'native-null-rev', phase: 'commentary',
            text: NULL_COMMENTARY_TEXT, firstRevision: 2, lastRevision: 2},
        {segmentId: 'm-null-final', messageId: 'm-null-final', phase: 'final_answer',
            text: `\n${NULL_COMMENTARY_FINAL}`, firstRevision: 3, lastRevision: 3},
    ];
    const result = await page.evaluate(({conversationId, message}) => {
        const control = (window as unknown as {__displayControl: {
            appendMessage: (id: string, value: unknown) => boolean;
        }}).__displayControl;
        return control.appendMessage(conversationId, message);
    }, {
        conversationId: NULL_COMMENTARY_CONVERSATION,
        message: {messageId: 'b0000000-0000-4000-8000-000000000805',
            conversationId: NULL_COMMENTARY_CONVERSATION, runId: NULL_COMMENTARY_RUN_ID,
            role: 'agent', body, ordinal: 805, runRevision: null,
            createdAt: new Date().toISOString(), attachments: [], segments},
    });
    expect(result).toBe(true);
    await expect(page.locator('.bubble.agent .bubble-segment.phase-final_answer'))
        .toHaveCount(1, {timeout: 12_000});

    // The later live chunk exists nowhere in the saved row; it must survive the renderer merge.
    expect(await occurrences(page, NULL_COMMENTARY_B)).toBe(1);
    expect(await occurrences(page, NULL_COMMENTARY_FINAL)).toBe(1);
    await expect.poll(() => page.evaluate(() => document.activeElement?.tagName ?? '')).toBe('A');
    expect(await page.evaluate(() => document.activeElement?.getAttribute('href')))
        .toBe('https://example.com/null-rev');
});

test('segments 拼接不等于 body：回退 body，流式仍按保存行 runRevision 覆盖', async ({page}) => {
    const data = await open(page);
    await openConversation(page, MISMATCH_OVERLAP_CONVERSATION, data);
    await expect(timeline(page)).toContainText(LEGACY_NEW_TEXT, {timeout: 15_000});

    // A non-empty but unreliable segment list must not be trusted: the saved body is shown once, and the
    // revision-3 delta stays; no text/prefix comparison is allowed to hide it.
    expect(await occurrences(page, LEGACY_SAVED_TEXT)).toBe(1);
    expect(await occurrences(page, LEGACY_NEW_TEXT)).toBe(1);
    await expect(page.locator('.bubble-segment-label')).toHaveCount(0);
    const draft = page.locator('.bubble.agent.streaming');
    await expect(draft).toContainText(LEGACY_NEW_TEXT);
    await expect(draft).not.toContainText(LEGACY_SAVED_TEXT);
});

test('同一会话两轮：存储顺序不变，排队轮不替换前一轮输出', async ({page}) => {
    const data = await open(page);
    await openConversation(page, QUEUE_CONVERSATION, data);
    await expect(timeline(page)).toContainText(QUEUE_FIRST_REPLY, {timeout: 15_000});

    // Stored message/run order, not arrival time: the ended first turn precedes the queued second one.
    const runOrder = await page.locator('.turn[data-run-id]').evaluateAll(nodes =>
        nodes.map(node => node.getAttribute('data-run-id')));
    expect(runOrder).toEqual([QUEUE_FIRST_RUN_ID, QUEUE_SECOND_RUN_ID]);
    expect(await occurrences(page, QUEUE_FIRST_REPLY)).toBe(1);
    expect(await occurrences(page, QUEUE_SECOND_INPUT)).toBe(1);
    // The queued successor has no process and is not allowed to take the first run's process log.
    await expect(page.locator(`.turn[data-run-id="${QUEUE_SECOND_RUN_ID}"]`))
        .toContainText('这一轮还在排队');
    await expect(page.locator('details.process')).toHaveCount(1);
    const firstProcess = page.locator(`.turn[data-run-id="${QUEUE_FIRST_RUN_ID}"] details.process`);
    await expect(firstProcess).toHaveCount(1);
    await expect(page.locator('.phase')).toContainText('已完成');
});

test('相同文字但不同原生消息身份：两段都保留', async ({page}) => {
    const data = await open(page);
    await openConversation(page, SAME_TEXT_CONVERSATION, data);
    await expect(timeline(page)).toContainText(IDENTICAL_TEXT, {timeout: 15_000});
    expect(await occurrences(page, IDENTICAL_TEXT)).toBe(2);
    // Two native identities with the same final text are two answer pieces, not a dedupe candidate.
    const draft = page.locator('.bubble.agent').filter({hasText: IDENTICAL_TEXT});
    await expect(draft).toHaveCount(1);
    await writeEvidence('same-text-live', {occurrences: await occurrences(page, IDENTICAL_TEXT),
        streams: (await stateOf(page)).streams.filter(record => record.runId === SAME_TEXT_RUN_ID)});
});

test('thought 流不进公开正文；公开正文顺序与全文保持', async ({page}) => {
    const data = await open(page);
    await openConversation(page, THOUGHT_CONVERSATION, data);
    await expect(timeline(page)).toContainText('公开正文第二段。', {timeout: 15_000});

    expect(await occurrences(page, THOUGHT_MARKER)).toBe(0);
    expect(await occurrences(page, '公开正文第一段。')).toBe(1);
    expect(await occurrences(page, '公开正文第二段。')).toBe(1);
    const answer = page.locator('.bubble.agent');
    await expect(answer).toContainText('公开正文第一段。公开正文第二段。');
});

test('断线重连从自己的游标继续，不重复、不丢字', async ({page}) => {
    const data = await open(page);
    await openConversation(page, STREAM_CONVERSATION, data);
    await expect(timeline(page)).toContainText(STREAM_FINAL, {timeout: 20_000});
    const before = await stateOf(page);
    const opened = before.streams.filter(record => record.runId === STREAM_RUN_ID).length;

    // The server closes the connection; the client retries after its own delay. A frame written while
    // nobody is connected only exists in the journal, so it can arrive only through the replay.
    await page.evaluate((runId) => (
        window as unknown as {__displayControl: {closeStreams: (id: string) => number}}
    ).__displayControl.closeStreams(runId), STREAM_RUN_ID);
    await push(page, STREAM_RUN_ID, pushed(STREAM_RUN_ID, 8, '重连之后才产生的文字。\n'));

    await expect(timeline(page)).toContainText('重连之后才产生的文字。', {timeout: 20_000});
    expect(await occurrences(page, STREAM_COMMENTARY)).toBe(1);
    expect(await occurrences(page, STREAM_FINAL)).toBe(1);
    const after = await stateOf(page);
    const reconnects = after.streams.filter(record => record.runId === STREAM_RUN_ID);
    expect(reconnects.length).toBeGreaterThan(opened);
    // The retry asks from what this page applied, never from zero again.
    expect(reconnects.at(-1)!.after).toBeGreaterThan(0);
    expect(after.unexpected).toEqual([]);
});

test('切换会话时流不串到另一个会话', async ({page}) => {
    const data = await open(page);
    await openConversation(page, SSE_A_CONVERSATION, data);
    await expect(timeline(page)).toContainText('A 会话的输出。', {timeout: 15_000});

    await openConversation(page, SSE_B_CONVERSATION, data);
    await expect(timeline(page)).toContainText('B 会话的输出。', {timeout: 15_000});
    expect(await timeline(page).innerText()).not.toContain('A 会话的输出。');

    await openConversation(page, SSE_A_CONVERSATION, data);
    await expect(timeline(page)).toContainText('A 会话的输出。', {timeout: 15_000});
    expect(await occurrences(page, 'A 会话的输出。')).toBe(1);

    // Every stream connection names the run that belongs to its own conversation path.
    const state = await stateOf(page);
    for (const record of state.streams) {
        const expected = record.conversationId === SSE_A_CONVERSATION ? SSE_A_RUN_ID
            : record.conversationId === SSE_B_CONVERSATION ? SSE_B_RUN_ID : null;
        if (expected) expect(record.runId, `stream for ${record.conversationId}`).toBe(expected);
    }
    expect(state.streams.some(record => record.conversationId === SSE_A_CONVERSATION)).toBe(true);
    expect(state.streams.some(record => record.conversationId === SSE_B_CONVERSATION)).toBe(true);
});

test('向上阅读：新输出不抢滚动位置，手动展开保持，回到最新可恢复跟随', async ({page}) => {
    const data = await open(page, 390);
    await openConversation(page, STREAM_CONVERSATION, data, 390);
    await expect(timeline(page)).toContainText(STREAM_FINAL, {timeout: 20_000});

    for (let index = 0; index < 24; index += 1) {
        await push(page, STREAM_RUN_ID, pushed(STREAM_RUN_ID, 20 + index,
            `第 ${index + 1} 段补充说明：这一段足够长，用来把时间线撑出可滚动的高度。\n`, {
                messageId: 'm-scroll', phase: 'commentary',
            }));
    }
    const process = page.locator('details.process').first();
    if (!(await processOpen(page))) await process.locator('summary').click();
    await expect(process).toHaveAttribute('open', '');
    await timeline(page).evaluate(node => { node.scrollTop = 0; });
    const scrollBefore = await timeline(page).evaluate(node => node.scrollTop);
    expect(scrollBefore).toBeLessThanOrEqual(2);

    await push(page, STREAM_RUN_ID, pushed(STREAM_RUN_ID, 60, '阅读历史时到达的新文字。\n'));
    await expect(timeline(page)).toContainText('阅读历史时到达的新文字。');
    const scrollAfter = await timeline(page).evaluate(node => node.scrollTop);
    expect(Math.abs(scrollAfter - scrollBefore), 'scrollTop must not jump to the bottom').toBeLessThanOrEqual(4);
    // A reader who opened the process keeps it open; a token never resets it.
    await expect(process).toHaveAttribute('open', '');
    const latest = page.getByRole('button', {name: /回到最新|跳到最新|最新内容/});
    await expect(latest).toBeVisible();
    await latest.click();
    await expect.poll(() => timeline(page).evaluate(node =>
        node.scrollHeight - node.clientHeight - node.scrollTop)).toBeLessThanOrEqual(8);
    await expect(latest).toHaveCount(0);
});

test('四宽度：长文本、表格、代码与附件不溢出，局部宽内容可读', async ({page}) => {
    const data = await open(page);
    await openConversation(page, WIDTH_CONVERSATION, data);
    await mkdir(SCREENSHOTS, {recursive: true});

    const measurements: {width: number; levels: OverflowLevels}[] = [];
    for (const width of WIDTHS) {
        await page.setViewportSize({width, height: heightFor(width)});
        await page.waitForTimeout(120);
        const levels = await overflowLevels(page);
        measurements.push({width, levels});
        expectNoOverflow(levels, `${width}px`);
        const body = await timeline(page).innerText();
        expect(body).toContain('alwaysAllowThisExactCommandForEveryFutureRunWithoutAskingAgain');
        // A table/code block may scroll inside its own box; the page and the bubble must not.
        expect(await page.locator('.markdown-table-scroll, .bubble-body pre').count()).toBeGreaterThan(0);
        await expect(page.locator('.message-attachment').first()).toBeVisible();
        await expect(page.locator('.process .message-attachment')).toHaveCount(0);
        await page.screenshot({path: `${SCREENSHOTS}/width-${width}.png`, fullPage: true});
    }
    await writeEvidence('width-measurements', measurements);
    expect((await stateOf(page)).pageProblems).toEqual([]);
    expect(DISPLAY_PROJECT_ID).toMatch(/^11111111-/);
});

test('二十四轮历史：正文全可读，未读过程不报零工具，也不预取每轮事件', async ({page}) => {
    const data = await open(page);
    await openConversation(page, HISTORY_CONVERSATION, data, 1440);

    await expect.poll(async () => (await agentBodies(page)).length).toBe(24);
    await expect(timeline(page)).toContainText('第 24 轮回复');
    await expect(timeline(page)).toContainText('第 1 轮回复');
    // Unloaded history must not claim "0 tool calls" or "no record".
    const text = await timeline(page).innerText();
    expect(text).not.toContain('无工具调用记录');
    expect(text).not.toContain('0 次工具调用');
    const state = await stateOf(page);
    // Only the tail run may be read up front; the other rounds wait for an explicit expand.
    expect(state.events.filter(event => event.runId !== null).length).toBeLessThanOrEqual(1);
    expect(state.eventPages).toEqual([]);
});

test('折叠状态不串到另一个会话', async ({page}) => {
    const data = await open(page);
    await openConversation(page, SEGMENTS_CONVERSATION, data);
    const first = page.locator('details.process').first();
    if (!(await processOpen(page))) await first.locator('summary').click();
    await expect(first).toHaveAttribute('open', '');

    await openConversation(page, HISTORY_CONVERSATION, data);
    const other = page.locator(`.turn[data-run-id="${HISTORY_RUN_IDS[23]}"] details.process`).first();
    await expect(other).toBeVisible();
    await expect(other).not.toHaveAttribute('open', '');
});

/* ------------------------ 契约更新（metadata 阶段 / 分页 run / 跨 run 顺序） ------------------------ */

test('phase 晚到：正文先到、最后 metadata 只带阶段，正文不重复且同段更新', async ({page}) => {
    const data = await open(page);
    await openConversation(page, 'c0000000-0000-4000-8000-000000000005', data);
    await expect(timeline(page)).toContainText(LATE_PHASE_SECOND, {timeout: 15_000});
    // All deltas arrived with no phase: the text is an answer piece, not yet the final reply.
    await expect(page.locator('.bubble.agent .bubble-role')).toContainText('Agent 内容');
    expect(await occurrences(page, LATE_PHASE_TEXT)).toBe(1);
    expect(await occurrences(page, LATE_PHASE_SECOND)).toBe(1);

    // The item boundary finally declares the phase: text is empty, mode=metadata. It updates the
    // segment's phase and must not append a second copy of any text.
    await push(page, 'a0000000-0000-4000-8000-000000000005', pushed(
        'a0000000-0000-4000-8000-000000000005', 4, '', {
            messageId: 'm-late', phase: 'final_answer', mode: 'metadata',
        }));
    await expect(page.locator('.bubble.agent .bubble-role')).toContainText('Agent 回复 · 正在输出');
    expect(await occurrences(page, LATE_PHASE_TEXT)).toBe(1);
    expect(await occurrences(page, LATE_PHASE_SECOND)).toBe(1);

    // The saved snapshot uses the same segmentation: one metadata revision updates the label, never text.
    await push(page, 'a0000000-0000-4000-8000-000000000005', {
        ...pushed('a0000000-0000-4000-8000-000000000005', 5, ''),
        type: 'run.turn.completed', payload: {detail: 'done'},
    });
    await expect(page.locator('.bubble.agent .bubble-role')).toContainText('Agent 回复');
    const storedSegments = [{
        segmentId: 'late-1', messageId: 'm-late', phase: 'final_answer',
        text: `${LATE_PHASE_TEXT}\n${LATE_PHASE_SECOND}\n`, firstRevision: 2, lastRevision: 4,
    }];
    await page.evaluate(({conversationId, body, segments}) => (
        window as unknown as {__displayControl: {replaceMessages: (id: string, value: unknown[]) => boolean}}
    ).__displayControl.replaceMessages(conversationId, [{
        messageId: 'b0000000-0000-4000-8000-000000000299', conversationId,
        runId: 'a0000000-0000-4000-8000-000000000005', role: 'agent',
        body, ordinal: 299, runRevision: 5,
        createdAt: new Date().toISOString(), attachments: [], segments,
    }]), {conversationId: 'c0000000-0000-4000-8000-000000000005',
        body: `${LATE_PHASE_TEXT}\n${LATE_PHASE_SECOND}\n`, segments: storedSegments});
    await page.evaluate((runId) => (
        window as unknown as {__displayControl: {setRun: (conversationId: string, runId: string,
            patch: Record<string, unknown>) => boolean}}
    ).__displayControl.setRun('c0000000-0000-4000-8000-000000000005', runId, {
        state: 'ENDED', endReason: 'COMPLETED', outputComplete: true, revision: 5,
        endedAt: new Date().toISOString(),
    }), 'a0000000-0000-4000-8000-000000000005');
    // One snapshot poll later the stored segments replace the live copies, once.
    await expect(page.locator('.bubble-segment.phase-final_answer')).toHaveCount(1, {timeout: 12_000});
    expect(await occurrences(page, LATE_PHASE_TEXT)).toBe(1);
    expect(await occurrences(page, LATE_PHASE_SECOND)).toBe(1);
    await expect(page.locator('.bubble-segment-label')).toHaveText(['回复']);
});

test('metadata 先到再出正文：后续 delta 继承同一消息的阶段', async ({page}) => {
    const data = await open(page);
    await openConversation(page, EARLY_META_CONVERSATION, data);
    await expect(timeline(page)).toContainText(EARLY_META_TEXT, {timeout: 15_000});
    // The run is ENDED, so the answer is not a live draft; the phase came from the earlier metadata.
    await expect(page.locator('.bubble.agent .bubble-role')).toContainText('Agent 回复');
    expect(await occurrences(page, EARLY_META_TEXT)).toBe(1);
    // The phase metadata carried no text, so nothing was folded or duplicated.
    await expect(page.locator('.process-notes')).toHaveCount(0);
});

test('原生修正 partial→final：同一段更新阶段，陌生事件不得冒充 metadata', async ({page}) => {
    const data = await open(page);
    await openConversation(page, CORRECTION_CONVERSATION, data);
    await expect(timeline(page)).toContainText(CORRECTION_TEXT, {timeout: 15_000});
    // The first metadata says partial_answer: that is an answer piece, not the final reply.
    await expect(page.locator('.bubble.agent .bubble-role')).toContainText('Agent 内容');

    // An unrecognised event type carrying phase+messageId but no text must not be treated as a
    // text-metadata event: only run.text.delta with mode=metadata may update a phase.
    await push(page, CORRECTION_RUN_ID, {
        ...pushed(CORRECTION_RUN_ID, 4, ''), type: 'run.mystery',
        payload: {messageId: 'm-correct', phase: 'final_answer'},
    });
    await page.waitForTimeout(250);
    await expect(page.locator('.bubble.agent .bubble-role')).toContainText('Agent 内容');

    // The native correction is a real metadata event: same identity, no text, new phase.
    await push(page, CORRECTION_RUN_ID, pushed(CORRECTION_RUN_ID, 5, '', {
        messageId: 'm-correct', phase: 'final_answer', mode: 'metadata',
    }));
    await expect(page.locator('.bubble.agent .bubble-role')).toContainText('Agent 回复 · 正在输出');
    expect(await occurrences(page, CORRECTION_TEXT)).toBe(1);
});

test('历史按需展开：每个有 runId 的轮次都可打开，JSON 分页不新建 SSE', async ({page}) => {
    const data = await open(page);
    await openConversation(page, HISTORY_CONVERSATION, data);
    // 24 rounds have a runId; the four oldest RunViews are outside the snapshot window but their
    // messages are not, so their entry must still exist (design §7).
    await expect(page.locator('.turn').filter({has: page.locator('.process-load')})).toHaveCount(23);

    const oldest = page.locator(`.turn[data-run-id="${HISTORY_RUN_IDS[0]}"]`);
    await oldest.locator('.process-load').click();
    await expect(oldest.locator('.process-loading, .process')).toBeVisible();
    await expect(oldest.locator('details.process')).toContainText('命令执行');
    // The oldest run only ever started its tool; the page must take `run.state === ENDED` from the
    // paged response (it is outside the snapshot's run window), not guess "运行中".
    await expect(oldest.locator('.process-activities li[data-item-id="history-item-1"]'))
        .toContainText('未收到结束状态');
    const state = await stateOf(page);
    const read = state.eventPages.find(entry => entry.runId === HISTORY_RUN_IDS[0]);
    expect(read).toBeTruthy();
    expect(read!.runState).toBe('ENDED');
    expect(read!.limit).toBeLessThanOrEqual(100);
    expect(state.streams.some(record => record.runId === HISTORY_RUN_IDS[0])).toBe(false);
});

test('历史分页失败保留已读内容，重试沿用失败页的游标', async ({page}) => {
    const data = await open(page, 1440, fixture => {
        // One more page than the first (limit 200) so the UI has a real "加载更多过程" boundary.
        const extra = Array.from({length: 201}, (_, index) => ({
            frame: {
                eventId: `f2000000-0000-4000-8000-${String(index).padStart(12, '0')}`,
                runId: HISTORY_RUN_IDS[0], revision: 5 + index, type: 'run.tool',
                occurredAt: new Date(Date.parse('2026-11-02T05:56:00Z') + (5 + index) * 1000).toISOString(),
                payload: {itemId: 'history-page-item', kind: 'commandExecution',
                    text: 'commandExecution: completed', lifecycle: 'completed'},
            },
        }));
        fixture.seeds[HISTORY_RUN_IDS[0]] = [...fixture.seeds[HISTORY_RUN_IDS[0]], ...extra];
    });
    await openConversation(page, HISTORY_CONVERSATION, data);
    const oldest = page.locator(`.turn[data-run-id="${HISTORY_RUN_IDS[0]}"]`);
    await oldest.locator('.process-load').click();
    await expect(oldest.locator('.process-activities li[data-item-id="history-page-item"]')).toHaveCount(1);
    await expect(oldest.getByRole('button', {name: '加载更多过程'})).toBeVisible();
    const firstPage = (await stateOf(page)).eventPages.at(-1)!;
    expect(firstPage.limit).toBeLessThanOrEqual(100);
    expect(firstPage.returned).toBe(firstPage.limit);

    await page.evaluate(() => (window as unknown as {
        __displayControl: {failNextEventPage: (status: number) => void}
    }).__displayControl.failNextEventPage(500));
    await oldest.getByRole('button', {name: '加载更多过程'}).click();
    await expect(oldest).toContainText(/工作过程暂时无法读取|后续记录暂时无法读取/);
    // The already-read page stays readable and is not silently counted as the whole run.
    await expect(oldest.locator('.process-activities li[data-item-id="history-page-item"]')).toHaveCount(1);

    await oldest.getByRole('button', {name: /重试读取|重试加载/}).click();
    await expect.poll(async () => (await stateOf(page)).eventPages.length).toBeGreaterThan(1);
    const retry = (await stateOf(page)).eventPages.at(-1)!;
    // The retry continues from the failed page's cursor, not from zero and not past the gap.
    expect(retry.runId).toBe(HISTORY_RUN_IDS[0]);
    expect(retry.after).toBe(firstPage.nextAfter);
});

test('同页切走再回来恢复已展开的过程选择', async ({page}) => {
    const data = await open(page);
    await openConversation(page, SEGMENTS_CONVERSATION, data);
    const process = page.locator('details.process').first();
    if (!(await processOpen(page))) await process.locator('summary').click();
    await expect(process).toHaveAttribute('open', '');

    await openConversation(page, HISTORY_CONVERSATION, data);
    await openConversation(page, SEGMENTS_CONVERSATION, data);
    await expect(page.locator('details.process').first()).toHaveAttribute('open', '');
});
