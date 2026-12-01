import {useEffect, useRef, useState, type KeyboardEvent} from 'react';
import type {Decision, DecisionAnswerInput} from '../api/core';
import {
    answerLocked,
    buildDecisionAnswer,
    chooseOption,
    chooseSingleOption,
    createAnswerSender,
    decisionStateLabel,
    enterText,
    formQuestions,
    questionDraft,
    singleOptions,
    storedSelection,
} from './decision-form.mjs';
import type {DecisionFields} from './decision-form.mjs';

/**
 * One native request, answered in the message flow with exactly one request.
 *
 * <p>A permission keeps its offered options; a form renders every question the agent asked, in its own
 * order, and one button submits all of them at once. The card holds no copy of the decision: the question
 * definition comes from the server's snapshot, so a refresh shows the same form, and the draft is keyed by
 * this decision id, so it can never become the answer to the next request.
 *
 * <p>The submit button is enabled only when {@link buildDecisionAnswer} produced a body — the same body
 * that is sent. There is no per-question request and no optimistic "answered" state: after the POST the
 * page re-reads the decision and shows `SENDING`/`DELIVERED`/`EXPIRED` as the server stored them.
 */
export function DecisionCard({decision, busy, fields, unconfirmed = false, runBlock = null, onField, onAnswer,
                                 onRecheck}: {
    decision: Decision;
    busy: boolean;
    fields?: DecisionFields;
    /** 这个提问的答案结果还没确认（响应丢了、核对也还没成功）：卡片必须保持锁定。 */
    unconfirmed?: boolean;
    /** 这个提问所属 run 已经不能答（停止中/已结束/未开始）：权威状态不允许提交。 */
    runBlock?: string | null;
    onField: (decisionId: string, fields: DecisionFields) => void;
    onAnswer: (decisionId: string, answer: DecisionAnswerInput) => Promise<void>;
    /** 结果待确认时主动再核对一次服务端状态（不重发答案）。 */
    onRecheck?: (decisionId: string) => void;
}) {
    const [submitting, setSubmitting] = useState(false);
    /** The answer left this card; until the server's snapshot says `SENDING`, that is what it shows. */
    const [sent, setSent] = useState(false);
    const [note, setNote] = useState('');
    /** 卡片头部的状态行：提交后按钮被禁用时，焦点交给它，而不是掉到 body。 */
    const stateRef = useRef<HTMLSpanElement | null>(null);
    /** 这张卡至少提交过一次：只有自己的提交才做焦点承接，不抢无关区域。 */
    const submittedRef = useRef(false);
    /** 每题题干元素的 id：单选组的可访问名就是**完整题干**，不是 header 缩写。 */
    /**
     * 题目在 DOM 里的锚点 id：question key 是协议原值（可以含空格/任意字符），但 `aria-labelledby` 是
     * 空白分隔的 IDREF 列表，所以这里用 `encodeURIComponent`（单射，不同 key 不会编码碰撞）而不是直接拼。
     * 协议 key 与提交 body 仍用原值，这里只影响 DOM 标识。
     */
    const questionLabelId = (questionId: string) =>
        `decision-question-${encodeURIComponent(decision.decisionId)}-${encodeURIComponent(questionId)}`;
    const latest = useRef(onAnswer);
    latest.current = onAnswer;
    const blockedRef = useRef(Boolean(unconfirmed) || Boolean(runBlock));
    blockedRef.current = Boolean(unconfirmed) || Boolean(runBlock);
    const senderRef = useRef<ReturnType<typeof createAnswerSender> | null>(null);
    if (!senderRef.current) {
        senderRef.current = createAnswerSender(
            (decisionId: string, answer: DecisionAnswerInput) => latest.current(decisionId, answer),
            // 结果待确认期间 sender 自己拒发：按钮被重渲染放开也不会变成第二次 POST。
            {blocked: () => blockedRef.current});
    }
    const sender = senderRef.current;

    const draft = fields ?? {answers: {}};
    const questions = formQuestions(decision);
    const broken = questions === null;
    const form = questions ?? [];
    const options = form.length === 0 ? singleOptions(decision) : [];
    const state = decision.deliveryState;
    const closed = state === 'EXPIRED' || state === 'UNSUPPORTED';
    const answer = buildDecisionAnswer(decision, draft);
    /**
     * 服务端已受理的答案（只读展示用）：`qid → {optionId|text}`。
     *
     * <p>SENDING/DELIVERED 时草稿已被清掉，卡片仍然要能说“提交的是哪一项”，所以选中态和摘要
     * 回退到服务端事实；它**不参与提交**，也不会把秘密答案的明文写进任何可见位置。
     */
    const accepted = storedSelection(decision);
    const acceptedFor = (questionId: string) => accepted[questionId] ?? null;
    /**
     * 受理之后（SENDING/DELIVERED）**只信服务端已存的答案**：另一个标签页留在本页的旧草稿不能
     * 赢过服务端事实；等待回答（QUEUED）时才是草稿优先。
     */
    const authoritative = state !== 'QUEUED';
    /** 展示用：草稿或服务端答案（受理后只有服务端）。 */
    const shownFor = (questionId: string) => authoritative
        ? acceptedFor(questionId)
        : (questionDraft(draft, questionId) ?? acceptedFor(questionId));
    /** 单组选项（权限/单组问题）：同上规则，草稿在 `draft.optionId` 而不是 `answers`。 */
    const singleShown = () => authoritative
        ? acceptedFor('')
        : (draft.optionId ? {optionId: draft.optionId} : acceptedFor(''));
    /** 已选中的完整标签：单选项或单题表单都写出摘要，方便核对；秘密输入只能说“已填写”。 */
    const pickedLabel = (() => {
        const only = form.length === 1 ? form[0] : null;
        const picked = only ? shownFor(only.id) : (form.length === 0 ? singleShown() : null);
        if (!picked) return '';
        const option = only
            ? only.options.find(item => item.id === picked.optionId)
            : options.find(item => item.id === picked.optionId);
        const label = option?.label ?? picked.text ?? '';
        if (!label) return '';
        // 秘密输入（如密码）：摘要只能说“已填写”，绝不能把内容渲染到任何可见/可读位置。
        return (only?.isSecret) ? '已填写' : label;
    })();
    /** 受理之后的摘要说的是“已提交”，仍在等待回答时才是“已选择”。 */
    const pickedVerb = state === 'QUEUED' ? '已选择' : '已提交';
    const locked = answerLocked({busy, submitting, sent, deliveryState: state, broken,
        unconfirmed: Boolean(unconfirmed) || Boolean(runBlock)});
    /** The run's own verdict about answering, for the line under the button (null when it may answer). */
    const runReason = runBlock && !closed ? runBlock : null;

    // 提交后按钮变禁用，浏览器会把焦点丢到 body：把它交给同一卡片的状态行（不抢无关区域）。
    useEffect(() => {
        if (!submittedRef.current || !locked) return;
        if (document.activeElement === document.body) stateRef.current?.focus();
    });

    async function submit() {
        submittedRef.current = true;
        setNote('');
        setSubmitting(true);
        try {
            const outcome = await sender(decision, draft);
            if (outcome.status === 'ACCEPTED') setSent(true);
            else if (outcome.status === 'UNKNOWN') {
                // 结果未知不等于失败：可能已经受理。锁定由页面维护，直到服务端确认仍可回答。
                setNote('提交结果待确认：正在核对服务端状态。');
            } else if (outcome.status === 'BUSY' && unconfirmed) {
                setNote('提交结果待确认：核对完成前不能再次提交。');
            } else if (outcome.status === 'FAILED') setNote('提交失败，你填写的内容还在，可以直接再试一次。');
            else if (outcome.status === 'INCOMPLETE' || outcome.status === 'INVALID') setNote('还有题目没有回答。');
        } finally {
            setSubmitting(false);
        }
    }

    return <section id={`decision-card-${decision.decisionId}`} tabIndex={-1}
                    className="decision-card" data-state={state} aria-label="Agent 提问">
        <header>
            <span className="decision-kind">{decision.kind || '提问'}</span>
            {/* 受理/待答状态是读屏要听到的结果：一个 live status，只播报一次。 */}
            <span className="decision-state" role="status" aria-live="polite" tabIndex={-1}
                  ref={stateRef}>{decisionStateLabel(state, submitting || sent)}</span>
        </header>
        {broken
            ? <p className="decision-closed" role="alert">这个问题缺少可以回答的题目结构，不能在这里作答。</p>
            : form.length === 0 && <p className="decision-question" id={questionLabelId('')}>{decision.question}</p>}
        {form.length > 0 && <ol className="decision-form">
            {form.map(question => {
                const picked = questionDraft(draft, question.id);
                return <li className="decision-field" key={question.id}>
                    <div className="decision-field-heading">
                        <span className="decision-index">{question.index + 1}</span>
                        {question.header && <span className="decision-header">{question.header}</span>}
                    </div>
                    <p className="decision-question" id={questionLabelId(question.id)}>{question.question}</p>
                    {question.options.length > 0 && <div className="decision-options" role="radiogroup"
                                                      aria-labelledby={questionLabelId(question.id)}
                                                      onKeyDown={event => {
                                                          if (locked) return;
                                                          moveChoice(event, question.options.map(option => option.id),
                                                              picked?.optionId,
                                                              optionId => onField(decision.decisionId,
                                                                  chooseOption(draft, question.id, optionId)));
                                                      }}>
                        {question.options.map(option => {
                            const chosen = shownFor(question.id)?.optionId === option.id;
                            return <button key={option.id} type="button" role="radio" aria-checked={chosen}
                                           tabIndex={tabStop(option.id, shownFor(question.id)?.optionId,
                                               question.options[0].id)}
                                           className={`decision-option${chosen ? ' selected' : ''}`}
                                           disabled={locked}
                                           onClick={() => onField(decision.decisionId,
                                               chooseOption(draft, question.id, option.id))}>
                                <span className="decision-option-label">{option.label}</span>
                                {option.description && <small className="decision-option-description">{option.description}</small>}
                            </button>;
                        })}
                    </div>}
                    {/*
                     * 受理之后（SENDING/DELIVERED）不再展示任何可编辑控件里的草稿：另一个标签页留下的旧文本
                     * 不能与已验证的服务端答案同时出现。QUEUED/UNKNOWN 仍保留原草稿与锁定。
                     */}
                    {!authoritative && question.allowText && (question.isSecret
                        // A secret answer is masked as it is typed and shows no hint of what it contains.
                        ? <input className="decision-text" type="password" autoComplete="off" spellCheck={false}
                                 aria-label={question.header || question.question}
                                 value={picked?.text ?? ''} disabled={locked}
                                 onChange={event => onField(decision.decisionId,
                                     enterText(draft, question.id, event.target.value))}/>
                        : <textarea className="decision-text" rows={2} maxLength={4096} disabled={locked}
                                    placeholder={question.options.length > 0
                                        ? '也可以直接写下回答' : '这个问题没有预设选项，直接写下回答'}
                                    value={picked?.text ?? ''}
                                    onChange={event => onField(decision.decisionId,
                                        enterText(draft, question.id, event.target.value))}/>)}
                    {/* 受理后的文本答案（非秘密）：只读展示服务端存下的原文，全文/空白/换行保留。 */}
                    {authoritative && !question.isSecret && acceptedFor(question.id)?.text
                        && <p className="decision-answer-text">{acceptedFor(question.id)!.text}</p>}
                </li>;
            })}
        </ol>}
        {form.length === 0 && !broken && options.length > 0 && <div className="decision-options" role="radiogroup"
                                                                    aria-labelledby={questionLabelId('')}
                                                                    onKeyDown={event => {
                                                                        if (locked) return;
                                                                        moveChoice(event, options.map(option => option.id),
                                                                            draft.optionId,
                                                                            optionId => onField(decision.decisionId,
                                                                                chooseSingleOption(draft, optionId)));
                                                                    }}>
            {options.map(option => {
                const chosen = singleShown()?.optionId === option.id;
                return <button key={option.id} type="button" role="radio" aria-checked={chosen}
                               tabIndex={tabStop(option.id, singleShown()?.optionId, options[0].id)}
                               className={`decision-option${chosen ? ' selected' : ''}`} disabled={locked}
                               onClick={() => onField(decision.decisionId, chooseSingleOption(draft, option.id))}>
                    <span className="decision-option-label">{option.label}</span>
                    {option.description && <small className="decision-option-description">{option.description}</small>}
                </button>;
            })}
        </div>}
        <div className="decision-actions">
            <button className="primary-button" disabled={locked || !answer} onClick={() => void submit()}>
                {form.length > 1 ? '提交全部回答' : '提交回答'}
            </button>
            {/* 选中了但还没提交：把完整标签写出来，方便核对再提交（点击选项本身不提交）。 */}
            {/* 选中/已提交的摘要：等待时是“已选择”，受理后按服务端已存的答案只读展示“已提交”。 */}
            {pickedLabel && !closed
                && <span className="decision-hint decision-picked">{pickedVerb}：{pickedLabel}</span>}
            {state === 'SENDING' || sent ? <span className="decision-hint">
                已提交，正在等这一轮把回答送出去，不用重复点击。
            </span> : null}
            {closed && <span className="decision-hint">这一轮已经结束，这个提问不能再回答。</span>}
            {!answer && !locked && !closed && !runReason && <span className="decision-hint">
                {form.length > 1 ? '答完每一道题才能提交。' : '请选择一项后提交。'}
            </span>}
            {/* 所属 run 已停止/结束：说的是这个提问还能不能被回答，而不是用户选了什么。 */}
            {runReason && <span className="decision-hint decision-blocked" role="status">{runReason}</span>}
            {/* 备注只在“还能回答”时显示：服务端已经受理（SENDING/DELIVERED）之后，卡片说的是服务端事实，
                不再拿一句“待确认”盖住它。 */}
            {note && state === 'QUEUED' && <span className="decision-note" role="status">{note}</span>}
            {/* 结果待确认且核对没成功：给一个“重新核对”（不重发答案），卡片保持锁定。 */}
            {unconfirmed && state === 'QUEUED' && onRecheck
                && <button className="text-button" disabled={busy}
                           onClick={() => onRecheck(decision.decisionId)}>重新核对</button>}
        </div>
    </section>;
}

/**
 * roving tabIndex：整组只占一个 Tab 停靠点——已选（或服务端已受理）的那一项，否则第一项。
 *
 * <p>方向键在组内移动选择与焦点；Tab 只进出一整组，不会逐项停。
 */
function tabStop(optionId: string, currentId: string | undefined, firstId: string | undefined): 0 | -1 {
    return (currentId ? optionId === currentId : optionId === firstId) ? 0 : -1;
}

/**
 * 方向键在**同一个** radio 组里移动选择：只改选择、不提交；Tab 仍然进出整组。
 *
 * <p>`optionIds` 是这一组自己的选项，所以多题表单里每题只动自己的 draft，不会串到别的题。
 */
function moveChoice(event: KeyboardEvent<HTMLDivElement>, optionIds: string[], current: string | undefined,
                    apply: (optionId: string) => void): void {
    const step = event.key === 'ArrowDown' || event.key === 'ArrowRight' ? 1
        : event.key === 'ArrowUp' || event.key === 'ArrowLeft' ? -1 : 0;
    if (!step || optionIds.length === 0) return;
    const at = current ? optionIds.indexOf(current) : -1;
    const nextIndex = at < 0 ? (step > 0 ? 0 : optionIds.length - 1)
        : (at + step + optionIds.length) % optionIds.length;
    event.preventDefault();
    apply(optionIds[nextIndex]);
    event.currentTarget.querySelectorAll<HTMLElement>('[role="radio"]')[nextIndex]?.focus();
}
