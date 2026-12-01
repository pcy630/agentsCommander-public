import type {Snapshot} from '../../api/core';
import {answerBlock} from '../projection.mjs';
import {formQuestions, singleOptions} from '../decision-form.mjs';
import type {WorkflowAnswerTarget} from './workflow-route';

type AnswerScope = Omit<WorkflowAnswerTarget, 'decisionId'>;

function sameConversation(snapshot: Snapshot, {projectId, conversationId}: AnswerScope) {
    return snapshot.project?.projectId === projectId && snapshot.conversation?.projectId === projectId
        && snapshot.conversation.conversationId === conversationId && !snapshot.conversation.deletedAt
        && !snapshot.conversation.archived;
}

function ownedRun(snapshot: Snapshot, {projectId, conversationId, runId}: AnswerScope) {
    const runs = Array.isArray(snapshot.runs) ? snapshot.runs.filter(run => run.runId === runId) : [];
    return runs.length === 1 && runs[0].projectId === projectId && runs[0].conversationId === conversationId ? runs[0] : null;
}

export function answerableWorkflowDecisions(snapshot: Snapshot, scope: AnswerScope): string[] {
    if (!sameConversation(snapshot, scope) || !Array.isArray(snapshot.decisions)) return [];
    const run = ownedRun(snapshot, scope);
    if (!run || run.stopRequestedAt || run.endedAt) return [];
    const closed = new Set(snapshot.closedDecisions?.map(value => value.decisionId));
    return snapshot.decisions.flatMap(decision => {
        if (decision.runId !== run.runId || decision.deliveryState !== 'QUEUED' || decision.answer !== null
            || decision.answeredAt || closed.has(decision.decisionId) || answerBlock(decision, [run])) return [];
        if (snapshot.decisions.filter(value => value.decisionId === decision.decisionId).length !== 1) return [];
        const questions = formQuestions(decision);
        return questions && (questions.length || singleOptions(decision).length) ? [decision.decisionId] : [];
    });
}

export function scopeWorkflowAnswerSnapshot(snapshot: Snapshot, target: WorkflowAnswerTarget): {
    view: Snapshot | null; issue: string; delivered: boolean;
} {
    if (!sameConversation(snapshot, target)) {
        return {view: null, issue: '返回的会话与待答链接不符，无法作答。', delivered: false};
    }
    const run = ownedRun(snapshot, target);
    const matchesDecision = (value: Snapshot['decisions'][number]) => value.decisionId === target.decisionId;
    const open = answerableWorkflowDecisions(snapshot, target).includes(target.decisionId);
    const closed = (snapshot.closedDecisions ?? []).filter(matchesDecision);
    const settled = run && closed.length === 1 && closed[0].runId === run.runId ? closed[0] : null;
    return {
        view: {...snapshot, runs: run ? [run] : [],
            messages: run ? snapshot.messages.filter(value =>
                value.runId === run.runId && value.conversationId === target.conversationId) : [],
            cursors: run ? snapshot.cursors.filter(value => value.runId === run.runId) : [],
            decisions: open ? snapshot.decisions.filter(matchesDecision) : [],
            closedDecisions: settled ? [settled] : []},
        issue: open ? '' : '此提问已无法作答，或当前会话未返回可核对的题目。',
        delivered: settled?.deliveryState === 'DELIVERED' && Boolean(settled.answer && settled.answeredAt)
            && Array.isArray(snapshot.decisions) && !snapshot.decisions.some(matchesDecision),
    };
}
