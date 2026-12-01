import {outcomeUnknown} from './conversation-lifecycle.mjs';

/**
 * One complete answer for one native request (design 搂5.1/搂5.4).
 *
 * <p>The console says <em>which</em> option the user picked; it never composes what the agent receives.
 * A decision is answered once as a whole 鈥?a form with three questions is one request with three
 * answers, never three requests 鈥?and the page only offers the shapes the server documents:
 *
 * <ul>
 *   <li>{@code {optionId}} for a permission request (and for a pre-V25 row that stored options);</li>
 *   <li>{@code {answers: {<questionId>: {optionId}|{text}}}} for a form, with the key set exactly equal
 *       to the question ids.</li>
 * </ul>
 *
 * <p>Neither shape is ever a bare string. {@link buildDecisionAnswer} returns {@code null} while the
 * draft is incomplete or invalid, and that null is what disables the single submit button: the page does
 * not post a partial form and then hope the server fills in the blanks.
 *
 * <p>A form that is present but unusable (no ids, duplicate ids, no question text) is refused as a whole
 * rather than truncated: showing fewer questions than the agent asked would be a different form.
 */

/** One stored option, reduced to what the card renders and what may be sent back. */
function optionsOf(stored) {
    if (!Array.isArray(stored)) return [];
    const options = [];
    const seen = new Set();
    for (const entry of stored) {
        const id = typeof entry === 'string' ? entry
            : entry && typeof entry === 'object' ? entry.id ?? entry.optionId ?? entry.value : null;
        if (typeof id !== 'string' || id.length === 0 || seen.has(id)) continue;
        seen.add(id);
        const label = typeof entry === 'string' ? entry
            : typeof entry.label === 'string' && entry.label ? entry.label
                : typeof entry.name === 'string' && entry.name ? entry.name : id;
        const description = entry && typeof entry === 'object' && typeof entry.description === 'string'
            ? entry.description : '';
        options.push({id, label, description});
    }
    return options;
}

/**
 * 服务端已受理的答案，按题归属：`qid → {optionId} | {text}`。
 *
 * <p>canonical 形状是 `{kind:'questions',answers:{qid:[label|text]}}`（权限题是 `{kind:'permission',optionId}`）。
 * 这里只把**服务端存的事实**还原成卡片可以只读显示的选中态：label 匹配到该题自己的选项 id 才算
 * `optionId`，否则是文本。不是本决定形状的、缺题的、对不上选项的一律不猜（返回空）。
 *
 * <p>它只用于**展示**，不参与提交：提交仍然只发用户的草稿（`buildDecisionAnswer`）。
 */
export function storedSelection(decision) {
    const answer = decision && typeof decision === 'object' ? decision.answer : null;
    if (!answer || typeof answer !== 'object') return {};
    const stored = answer.kind === 'questions' ? answer.answers : null;
    const questions = Array.isArray(decision.questions) ? decision.questions : [];
    const result = {};
    if (stored && typeof stored === 'object') {
        for (const question of questions) {
            const entry = stored[question.id];
            // canonical 的每题答案是**长度为 1 的字符串数组**；多值/非数组/非字符串都不猜。
            if (!Array.isArray(entry) || entry.length !== 1 || typeof entry[0] !== 'string'
                || entry[0].length === 0) continue;
            const value = entry[0];
            const option = (question.options ?? []).find(item => item.label === value);
            if (option) {
                result[question.id] = {optionId: option.id};
                continue;
            }
            // 只有该题允许文本时，才能把“对不上任何选项”的值当作它自己的输入。
            if (question.allowText === true) result[question.id] = {text: value};
        }
        return result;
    }
    // 权限题（或旧行）：一个 optionId，属于这个决定的唯一一组选项。
    const optionId = typeof answer.optionId === 'string' ? answer.optionId : null;
    if (optionId && questions.length === 0) result[''] = {optionId};
    return result;
}

/**
 * The form as the card renders it, in the order the native request asked.
 *
 * @returns {@code []} for a decision without a form, {@code null} for a form that cannot be answered,
 *          otherwise one entry per question with its own options and text rule.
 */
export function formQuestions(decision) {
    const stored = decision && typeof decision === 'object' ? decision.questions : null;
    if (!Array.isArray(stored) || stored.length === 0) return [];
    const questions = [];
    const seen = new Set();
    for (const entry of stored) {
        if (!entry || typeof entry !== 'object') return null;
        const id = typeof entry.id === 'string' ? entry.id : '';
        if (id.length === 0 || seen.has(id)) return null;
        if (typeof entry.question !== 'string' || entry.question.length === 0) return null;
        seen.add(id);
        const options = optionsOf(entry.options);
        questions.push({
            id,
            header: typeof entry.header === 'string' ? entry.header : '',
            question: entry.question,
            options,
            // The server treats a question with nothing to choose from as a text question whether or not
            // the native request repeated that; the card must offer exactly what will be accepted.
            allowText: entry.allowText === true || options.length === 0,
            isSecret: entry.isSecret === true,
            index: questions.length,
        });
    }
    return questions;
}

/** The options of a decision without a form 鈥?a permission request keeps its offered choices. */
export function singleOptions(decision) {
    return optionsOf(decision && typeof decision === 'object' ? decision.options : null);
}

/** A draft for one decision that has no answers yet. */
export function emptyDecisionFields() {
    return {answers: {}};
}

function answersOf(fields) {
    return fields && typeof fields === 'object' && fields.answers && typeof fields.answers === 'object'
        ? fields.answers : {};
}

/**
 * The draft with one question's answer replaced, keyed by that question's own id.
 *
 * <p>A question id is an opaque string the native request chose, so it may be `__proto__`. Assigning such
 * a key onto a plain object would set the prototype instead of creating a property and the answer would
 * be gone by the time the draft is serialised; collecting `[id, answer]` pairs and letting
 * `Object.fromEntries` define them keeps every id an ordinary own key, in question order.
 */
function withAnswer(fields, questionId, entry) {
    const next = new Map(Object.entries(answersOf(fields)));
    next.set(questionId, entry);
    return {answers: Object.fromEntries(next)};
}

/** Picks one option of one form question; the last action of a question wins, so any text is dropped. */
export function chooseOption(fields, questionId, optionId) {
    return withAnswer(fields, questionId, {optionId});
}

/** Replaces the free text of one form question; the text is kept exactly as typed until submit. */
export function enterText(fields, questionId, text) {
    return withAnswer(fields, questionId, {text});
}

/** Picks the single answer of a decision without a form (a permission request). */
export function chooseSingleOption(fields, optionId) {
    return {answers: answersOf(fields), optionId};
}

/** What the user already put in one question, so the card can render its selection and text. */
export function questionDraft(fields, questionId) {
    const answers = answersOf(fields);
    // An inherited key (`__proto__` on any plain object) is not a draft for a question of that name.
    if (!Object.hasOwn(answers, questionId)) return null;
    const entry = answers[questionId];
    return entry && typeof entry === 'object' ? entry : null;
}

/** Exactly one answer per question: an option the request offered, or text where text was allowed. */
function answerOf(question, entry) {
    if (!entry || typeof entry !== 'object') return null;
    const chosen = typeof entry.optionId === 'string' && entry.optionId.length > 0;
    const written = typeof entry.text === 'string';
    if (chosen === written) return null;
    if (chosen) {
        return question.options.some(option => option.id === entry.optionId)
            ? {optionId: entry.optionId} : null;
    }
    if (!question.allowText) return null;
    // Blank is not an answer; anything else travels untouched, valid line breaks and spaces included.
    if (entry.text.trim().length === 0) return null;
    return {text: entry.text};
}

/**
 * The one body this page may POST for a decision, or null while the draft is not answerable.
 *
 * <p>A decision that is no longer {@code QUEUED} cannot be answered at all 鈥?{@code SENDING} is the
 * page's own request still in flight, and {@code DELIVERED}/{@code EXPIRED}/{@code UNSUPPORTED} are the
 * server saying it is too late 鈥?so nothing is built for it.
 */
export function buildDecisionAnswer(decision, fields) {
    if (!decision || typeof decision !== 'object') return null;
    if (decision.deliveryState !== 'QUEUED') return null;
    const questions = formQuestions(decision);
    if (questions === null) return null;
    if (questions.length === 0) return singleAnswer(decision, fields);
    // Collected as pairs, then defined: `answers[questionId] = ...` on a plain object would lose a
    // question whose id is `__proto__`, and the form would arrive at the server one answer short.
    const entries = [];
    for (const question of questions) {
        const answer = answerOf(question, questionDraft(fields, question.id));
        if (!answer) return null;
        entries.push([question.id, answer]);
    }
    const answers = Object.fromEntries(entries);
    // Serialising a different key set than the agent asked would be a different form, so this is checked
    // here as well as built correctly above.
    const keys = Object.keys(answers);
    if (keys.length !== questions.length || !questions.every(question => Object.hasOwn(answers, question.id)))
        return null;
    return {answers};
}

/**
 * A decision without a stored form keeps the historical single-answer shape.
 *
 * <p>A permission request without options is not a free-text question, and a pre-V25 free-text row was
 * invalidated by the upgrade: neither is turned into a bare string here.
 */
function singleAnswer(decision, fields) {
    const options = singleOptions(decision);
    if (options.length === 0) return null;
    const chosen = fields && typeof fields === 'object' ? fields.optionId : null;
    if (typeof chosen !== 'string' || chosen.length === 0) return null;
    if (!options.some(option => option.id === chosen)) return null;
    return {optionId: chosen};
}

/**
 * Sends one decision's answer at most once.
 *
 * <p>One click is one POST for the whole form. A second click while the first is in flight, or after it
 * was accepted, is the same intent and must not write the native stream twice 鈥?the card is not the
 * authority on delivery, so it never re-sends on its own. A refused answer leaves the draft in place and
 * makes the decision sendable again.
 *
 * @param send the one network call, {@code (decisionId, answer) => Promise<void>}
 * @returns {@code (decision, fields) => Promise<{status, cause?, replayed?}>}
 */
export function createAnswerSender(send, options = {}) {
    const inFlight = new Set();
    const accepted = new Set();
    // `blocked` is the page's gate for an answer whose result is still unconfirmed: the sender refuses
    // (`BUSY`) without sending anything, so a re-render cannot turn into a second POST.
    const blocked = typeof options?.blocked === 'function' ? options.blocked : () => false;
    return async function submit(decision, fields) {
        const decisionId = decision && typeof decision === 'object' ? decision.decisionId : null;
        if (typeof decisionId !== 'string' || decisionId.length === 0) return {status: 'INVALID'};
        if (decision.deliveryState !== 'QUEUED') return {status: 'CLOSED'};
        if (blocked(decisionId)) return {status: 'BUSY'};
        if (accepted.has(decisionId)) return {status: 'ACCEPTED', replayed: true};
        if (inFlight.has(decisionId)) return {status: 'BUSY'};
        const answer = buildDecisionAnswer(decision, fields);
        if (!answer) return {status: 'INCOMPLETE'};
        inFlight.add(decisionId);
        try {
            await send(decisionId, answer);
            accepted.add(decisionId);
            return {status: 'ACCEPTED', replayed: false};
        } catch (cause) {
            // A lost response is not a refusal: the answer may already be accepted. It is reported as
            // UNKNOWN so the card asks the server instead of inviting a blind second submit.
            return {status: outcomeUnknown(cause) ? 'UNKNOWN' : 'FAILED', cause};
        } finally {
            inFlight.delete(decisionId);
        }
    };
}

/**
 * Whether the card's submit action must stay disabled.
 *
 * <p>Besides the visible states (one POST in flight, already sent, no longer answerable, a broken stored
 * form) an answer whose result is still unconfirmed keeps the card locked: the stored `QUEUED` row is not
 * evidence that the answer was refused, so only a successful, newer snapshot may make it answerable
 * again. Keeping this in one place means the button and the sender cannot disagree.
 */
export function answerLocked({busy = false, submitting = false, sent = false, deliveryState = 'QUEUED',
                                 broken = false, unconfirmed = false} = {}) {
    return Boolean(busy || submitting || sent || broken || unconfirmed || deliveryState !== 'QUEUED');
}

/**
 * The five delivery states in the words the console uses; never a derived "answered".
 *
 * <p>It lives here rather than in a component because two surfaces speak about the same row: the card
 * (which may be mid-submit) and the closed-questions list in the timeline. `UNSUPPORTED` in particular
 * is not an expiry and must not be read as one — a request this deployment cannot answer never "expired",
 * and the card already says so. One table means the two surfaces cannot disagree.
 *
 * @param state the server's stored `deliveryState`
 * @param submitting the card's own POST is in flight (QUEUED has not been confirmed yet)
 */
export function decisionStateLabel(state, submitting = false) {
    if (state === 'QUEUED') return submitting ? '正在提交…' : '等待回应';
    if (state === 'SENDING') return '已提交 · 等待送达';
    if (state === 'DELIVERED') return '已送达';
    if (state === 'UNSUPPORTED') return '不支持，无法在这里回答';
    return '已失效';
}

/** 审核答案的响应丢了：结果待确认，核对完成前不重发。 */
export const ANSWER_UNCONFIRMED_TEXT = '这次提交的结果未能确认，正在向服务端核对；核对完成前请不要重复提交。';

/** 核对本身也失败了：锁继续保留，卡片提供“重新核对”。 */
export const ANSWER_RECHECK_FAILED_TEXT = '未能读取服务端状态：提交结果仍待确认，请稍后点“重新核对”。';
