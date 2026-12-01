import type {Decision, DecisionAnswerInput} from '../api/core';

/** One option the native request offered, reduced to what the card shows and may send back. */
export type DecisionOptionView = {id: string; label: string; description: string};

/** One question of a form, in the order the native request asked it. */
export type DecisionQuestionView = {
    id: string;
    header: string;
    question: string;
    options: DecisionOptionView[];
    allowText: boolean;
    isSecret: boolean;
    index: number;
};

/** What the user put in one question: exactly one of the two shapes. */
export type DecisionDraft = {optionId?: string; text?: string};

/**
 * The draft of one decision, keyed by that decision: a form's answers live under their question ids, and
 * the single choice of a permission request is `optionId`. Nothing here carries over to another request.
 */
export type DecisionFields = {optionId?: string; answers: Record<string, DecisionDraft>};

export type AnswerStatus = 'INVALID' | 'CLOSED' | 'BUSY' | 'INCOMPLETE' | 'FAILED' | 'UNKNOWN' | 'ACCEPTED';

export type AnswerOutcome = {status: AnswerStatus; cause?: unknown; replayed?: boolean};

export type AnswerSender = (
    decision: Decision | null | undefined,
    fields: DecisionFields | null | undefined,
) => Promise<AnswerOutcome>;

/** `[]` without a form, `null` for a stored form that cannot be answered, else one entry per question. */
export declare function formQuestions(decision: Decision | null | undefined): DecisionQuestionView[] | null;

/** The offered options of a decision without a form. */
export declare function singleOptions(decision: Decision | null | undefined): DecisionOptionView[];

/**
 * 服务端已受理的答案，按题归属（只读展示用）：`qid → {optionId} | {text}`。
 *
 * <p>权限题/旧行用空字符串作为唯一一组的 key。形状不符或对不上选项的不返回，不猜。
 */
export declare function storedSelection(decision: Decision | null | undefined):
    Record<string, {optionId?: string; text?: string}>;

export declare function emptyDecisionFields(): DecisionFields;

export declare function chooseOption(
    fields: DecisionFields | null | undefined,
    questionId: string,
    optionId: string,
): DecisionFields;

export declare function enterText(
    fields: DecisionFields | null | undefined,
    questionId: string,
    text: string,
): DecisionFields;

export declare function chooseSingleOption(
    fields: DecisionFields | null | undefined,
    optionId: string,
): DecisionFields;

export declare function questionDraft(
    fields: DecisionFields | null | undefined,
    questionId: string,
): DecisionDraft | null;

/** The one body this page may POST, or null while the draft is incomplete, invalid or no longer answerable. */
export declare function buildDecisionAnswer(
    decision: Decision | null | undefined,
    fields: DecisionFields | null | undefined,
): DecisionAnswerInput | null;

/** At most one POST per decision: `BUSY` while one is in flight or while its result is unconfirmed,
 * `ACCEPTED` for a repeat click. `UNKNOWN` means the response was lost: the answer may already be
 * accepted, so the page must ask the server instead of inviting a blind retry. */
export declare function createAnswerSender(
    send: (decisionId: string, answer: DecisionAnswerInput) => Promise<void>,
    options?: {blocked?: (decisionId: string) => boolean},
): AnswerSender;

export declare const ANSWER_UNCONFIRMED_TEXT: string;
export declare const ANSWER_RECHECK_FAILED_TEXT: string;

/** The one wording table for a delivery state: the card and the timeline's closed list both read it. */
export declare function decisionStateLabel(state: string, submitting?: boolean): string;

/** The card's submit action stays disabled until the server's own state says the answer is answerable. */
export declare function answerLocked(args?: {
    busy?: boolean;
    submitting?: boolean;
    sent?: boolean;
    deliveryState?: string;
    broken?: boolean;
    unconfirmed?: boolean;
}): boolean;
