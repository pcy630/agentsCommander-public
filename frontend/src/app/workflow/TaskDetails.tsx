import type {ReactNode} from 'react';
import type {components} from '../../api/generated/contracts';
import {formatWhen, phaseLabel, roleLabels, taskFailed,
    type WorkflowDetailViewModel} from './workflow-view-model';

type S = components['schemas'];

const REVIEW_STATUS: Record<S['Review']['status'], string> = {
    PENDING: '待独立验收',
    ACCEPTED: '已接受',
    REJECTED: '未通过',
    STALE: '已失效',
};

const CHECK_STATUS: Record<S['Check']['status'], string> = {
    PASS: '通过',
    FAIL: '失败',
    SKIPPED: '跳过',
    UNKNOWN: '未知',
    NOT_APPLICABLE: '不适用',
};

const DISPOSITION: Record<NonNullable<S['Review']['acceptanceDisposition']>, string> = {
    PASSED: '通过',
    WITH_EXCEPTIONS: '带例外',
};

const CLOSEOUT: Record<S['Review']['executionCloseout'], string> = {
    CONFIRMED: '已确认',
    UNCONFIRMED: '未确认',
};

const INTEGRITY: Record<S['Review']['candidateIntegrity'], string> = {
    VERIFIED: '已验证',
    INVALID: '无效',
    UNKNOWN: '未知',
};

const IDENTITY: Record<S['Review']['reviewerIdentity'], string> = {
    VERIFIED: '已验证',
    INVALID: '无效',
    UNKNOWN: '未知',
};

const WORKSPACE_STATE: Record<S['Workspace']['state'], string> = {
    REQUESTED: '已请求',
    READY: '已就绪',
    OCCUPIED: '占用中',
    STOP_UNCONFIRMED: '停止未确认',
    RELEASED: '已释放',
};

const ATTEMPT_STATE: Record<S['Attempt']['lifecycle'], string> = {
    CREATED: '已创建',
    ADMITTED: '已接入',
    ACTIVE: '活跃',
    STOPPING: '停止中',
    ENDED: '已结束',
};

function valueOrMissing(value: string | number | null | undefined): string {
    return value === null || value === undefined || value === '' ? '未提供' : String(value);
}

function when(value: string | null | undefined): string {
    return formatWhen(value) ?? '未提供';
}

function Section({title, children}: {title: string; children: ReactNode}) {
    return <section className="wf-detail-section">
        <h4>{title}</h4>
        {children}
    </section>;
}

function CandidateView({candidate, historical = false}: {candidate: S['Candidate'] | null;
    historical?: boolean}) {
    if (!candidate) return <p className="wf-muted">未提供</p>;
    return <dl className="wf-detail-grid">
        <div><dt>候选 revision</dt><dd>{candidate.candidateRevision}</dd></div>
        <div><dt>resultId</dt><dd className="wf-code">{candidate.resultId}</dd></div>
        <div><dt>任务</dt><dd className="wf-code">{candidate.taskId}</dd></div>
        <div><dt>attempt</dt><dd className="wf-code">{candidate.attemptId}</dd></div>
        <div><dt>完整性</dt><dd>{candidate.complete ? '登记完整' : '登记不完整'}</dd></div>
        <div><dt>来源 revision</dt><dd className="wf-code">{candidate.sourceRevision}</dd></div>
        <div><dt>manifest</dt><dd className="wf-code wf-wrap">{candidate.manifestDigest}</dd></div>
        <div><dt>environment</dt><dd className="wf-code wf-wrap">{candidate.environmentDigest}</dd></div>
        <div className="wf-span-all"><dt>范围</dt><dd>{historical
            ? '历史候选记录；不适用于当前候选' : '当前候选记录'}</dd></div>
    </dl>;
}

function Checks({review}: {review: S['Review']}) {
    if (review.checks.length === 0) return <p className="wf-muted">未提供检查项；不能据此判定通过。</p>;
    return <ul className="wf-check-list">
        {review.checks.map(check => <li key={check.checkId} data-check-status={check.status}>
            <div className="wf-check-head">
                <span>{check.name}{check.required ? '（required）' : '（可选）'}</span>
                <span className={`wf-check-status wf-check-${check.status.toLowerCase()}`}>
                    {CHECK_STATUS[check.status]}
                </span>
            </div>
            <p className="wf-muted">证据：{check.evidenceRef ?? '未提供'}</p>
            {check.waiver && <div className="wf-waiver">
                <p>例外：{check.waiver.reason}</p>
                <p className="wf-muted">范围 {check.waiver.scope} · 批准 {check.waiver.approvedBy} · {when(check.waiver.approvedAt)}</p>
            </div>}
        </li>)}
    </ul>;
}

function ReviewView({review, historical = false}: {review: S['Review'] | null; historical?: boolean}) {
    if (!review) return <p className="wf-muted">未提供</p>;
    return <div className="wf-review">
        <p className="wf-review-title">
            {historical ? '历史验收' : '当前独立验收'} · r{review.candidateRevision}
        </p>
        <dl className="wf-detail-grid">
            <div><dt>状态</dt><dd>{REVIEW_STATUS[review.status]}</dd></div>
            <div><dt>结论</dt><dd>{review.acceptanceDisposition
                ? DISPOSITION[review.acceptanceDisposition] : '未提供'}</dd></div>
            <div><dt>执行收尾</dt><dd>{CLOSEOUT[review.executionCloseout]}</dd></div>
            <div><dt>候选完整性</dt><dd>{INTEGRITY[review.candidateIntegrity]}</dd></div>
            <div><dt>验收者身份</dt><dd>{IDENTITY[review.reviewerIdentity]}</dd></div>
            <div><dt>验收目标任务</dt><dd className="wf-code">{review.reviewTargetTaskId}</dd></div>
            <div className="wf-span-all"><dt>review 身份</dt><dd className="wf-code wf-wrap">
                task {review.reviewTaskId} · attempt {review.reviewAttemptId}
            </dd></div>
        </dl>
        <Checks review={review}/>
        {historical && <p className="wf-history-note">此结论仅绑定 r{review.candidateRevision}；不得清除当前候选缺口。</p>}
    </div>;
}

/**
 * Read-only task/handoff/evidence drill-down. It never turns a missing field into a pass or zero, and it
 * never exposes a business action: the allowed-action rows are Host facts, not controls.
 */
export function TaskDetails({detail}: {detail: WorkflowDetailViewModel}) {
    const {task, attempt, turn, startRejected, executionCompleted, stopConfirmedAt, binding, profileSnapshot, workspace, workflow, candidate, historicalCandidate, review,
        historicalReview, qaAssignment, budget, allowedActions, unknownEntities, reviewGaps, reviewBinding} = detail;
    return <div className="wf-details-body">
        <Section title="任务与执行">
            {!task && !attempt && !turn ? <p className="wf-muted">未提供 task / attempt / turn。</p>
                : <dl className="wf-detail-grid">
                    {task && <>
                        <div><dt>任务</dt><dd className="wf-code">{task.taskId}</dd></div>
                        <div><dt>任务状态</dt><dd>{task.lifecycle} · {task.displayStatus || '无显示状态'}</dd></div>
                        <div><dt>任务结果</dt><dd>{task.outcome ?? '未提供'}</dd></div>
                        <div><dt>契约 revision</dt><dd>{task.contractRevision}</dd></div>
                        <div><dt>当前 attempt</dt><dd className="wf-code">{valueOrMissing(task.currentAttemptId)}</dd></div>
                    </>}
                    {attempt && <>
                        <div><dt>attempt</dt><dd className="wf-code">{attempt.attemptId}</dd></div>
                        <div><dt>attempt 状态</dt><dd>{ATTEMPT_STATE[attempt.lifecycle]} · {attempt.outcome ?? '结果未提供'}</dd></div>
                        <div><dt>绑定 generation</dt><dd>{attempt.bindingGeneration}</dd></div>
                        <div><dt>执行 result</dt><dd className="wf-code">{valueOrMissing(attempt.resultId)}</dd></div>
                    </>}
                    {turn && <>
                        <div><dt>轮次用途</dt><dd>{turn.turnPurpose}</dd></div>
                        <div><dt>run</dt><dd className="wf-code">{valueOrMissing(turn.runId)}</dd></div>
                    </>}
                    {stopConfirmedAt && <div className="wf-span-all"><dt>当前运行停止已确认</dt><dd>
                        <time dateTime={stopConfirmedAt}>{when(stopConfirmedAt)}</time>
                    </dd></div>}
                    {taskFailed(detail) && <div className="wf-span-all"><dt>{executionCompleted ? '执行记录' : '执行启动与失败原因'}</dt><dd>{executionCompleted
                        ? <>执行已完成。Host 运行记录：<span className="wf-code wf-wrap">ENDED / COMPLETED</span></>
                        : startRejected
                        ? <>执行未启动：执行配置不受支持。<br/>Host 运行记录：
                            <span className="wf-code wf-wrap">ENDED / UNSUPPORTED / execution_configuration_not_supported</span></>
                        : '执行是否启动及失败原因待核对。'}</dd></div>}
                    {binding && <>
                        <div><dt>当前角色</dt><dd>{roleLabels[binding.role]}</dd></div>
                        <div><dt>binding</dt><dd className="wf-code">{binding.bindingId}</dd></div>
                        <div><dt>工作区</dt><dd className="wf-code">{valueOrMissing(binding.workspaceId)}</dd></div>
                    </>}
                    {(workspace || binding?.workspaceId) && <div><dt>工作区状态</dt>
                        <dd>{workspace ? WORKSPACE_STATE[workspace.state] : '当前工作区状态待核对'}</dd>
                    </div>}
                    {workspace && <>
                        <div><dt>实际 cwd</dt><dd className="wf-code wf-wrap">{workspace.actualCwd}</dd></div>
                        <div><dt>仓库</dt><dd className="wf-code wf-wrap">{workspace.repository}</dd></div>
                    </>}
                    {profileSnapshot && <div className="wf-span-all"><dt>执行资格记录</dt><dd>
                        模式 {profileSnapshot.acceptanceMode} · 证据引用 {profileSnapshot.capabilityEvidenceRefs.length} 条；
                        这里只是 ProfileSnapshot 记录，不等于已提供 Host 硬门资格。
                    </dd></div>}
                    {workflow && <div><dt>阶段</dt><dd>{phaseLabel(workflow.phase)} · 实体版本 {workflow.entityRevision}</dd></div>}
                </dl>}
        </Section>

        <Section title="当前候选">
            <CandidateView candidate={candidate}/>
            {historicalCandidate && <div className="wf-history-block">
                <p className="wf-history-heading">历史候选 r{historicalCandidate.candidateRevision}</p>
                <CandidateView candidate={historicalCandidate} historical/>
            </div>}
        </Section>

        <Section title="独立验收">
            {qaAssignment && <dl className="wf-detail-grid">
                <div><dt>QA 指派状态</dt><dd>{qaAssignment.status}</dd></div>
                <div><dt>指派到期</dt><dd>{formatWhen(qaAssignment.expiresAt)}</dd></div>
                <div><dt>独立 QA 环境摘要</dt><dd className="wf-code wf-wrap">{qaAssignment.environmentDigest}</dd></div>
                <div><dt>评审任务</dt><dd className="wf-code wf-wrap">{qaAssignment.reviewTaskId}</dd></div>
                {!review && qaAssignment.checks.length > 0 && <div className="wf-span-all">
                    <dt>指派检查项</dt>
                    <dd><ul>{qaAssignment.checks.map(check => <li key={check.checkId} className="wf-wrap">
                        {check.name} · {check.required ? '必检' : '选检'} · {check.status}
                    </li>)}</ul></dd>
                </div>}
            </dl>}
            {reviewBinding.status === 'MISMATCH' && <p className="wf-gap-note">
                {reviewBinding.note ?? '验收记录与当前候选不匹配；只作为历史/待核对。'}
            </p>}
            {reviewBinding.status === 'CURRENT_MATCH' && reviewBinding.gaps.length > 0 && <p className="wf-gap-note">
                验收绑定缺口：{reviewBinding.gaps.join('；')}；不自行签收当前验收。
            </p>}
            {reviewGaps.length > 0 && <p className="wf-gap-note">
                required 缺口：{reviewGaps.join('；')}。原值保留，不把例外改成 PASS。
            </p>}
            <ReviewView review={review}/>
            {historicalReview && <div className="wf-history-block">
                <ReviewView review={historicalReview} historical/>
            </div>}
        </Section>

        <Section title="Host 允许动作">
            {allowedActions.length === 0 ? <p className="wf-muted">未提供 allowedActions。</p>
                : <ul className="wf-action-list">
                    {allowedActions.map(({scope, action}) => <li key={`${scope}:${action.action}`}>
                        <span className="wf-code">{scope}</span>
                        <span>{action.action}</span>
                        <span className={action.enabled ? 'wf-enabled' : 'wf-disabled'}>
                            {action.enabled ? 'Host允许' : `未启用：${action.reasonCode ?? '原因未提供'}`}
                        </span>
                        <span className="wf-muted">revision {action.expectedEntityRevision}</span>
                    </li>)}
                </ul>}
        </Section>

        <Section title="预算与运行环境">
            {!budget ? <p className="wf-muted">未提供预算记录；费用与用量保持未知。</p>
                : <dl className="wf-detail-grid">
                    <div><dt>attempts</dt><dd>{budget.usedAttempts} 已用 / {budget.reservedAttempts ?? '未知'} 预留 / {budget.maxAttempts} 上限</dd></div>
                    <div><dt>calls</dt><dd>{budget.usedCalls} 已用 / {budget.reservedCalls} 预留 / {budget.maxCalls} 上限</dd></div>
                    <div><dt>费用</dt><dd>{budget.knownCost === null ? '暂不可知' : `${budget.knownCost} ${budget.currency ?? ''}`}</dd></div>
                    <div><dt>费用上限</dt><dd>{budget.maxCost === null ? '未提供' : `${budget.maxCost} ${budget.currency ?? ''}`}</dd></div>
                    <div><dt>返工</dt><dd>{budget.automaticReworkUsed} / {budget.automaticReworkLimit}</dd></div>
                    <div><dt>暂停新派发</dt><dd>{workflow?.dispatchPaused ? 'Host 已暂停新派发' : 'Host 未提供暂停事实'}</dd></div>
                </dl>}
        </Section>

        <Section title="未识别实体（原样保留）">
            {unknownEntities.length === 0 ? <p className="wf-muted">没有未识别实体。</p>
                : <div className="wf-unknown-list">
                    {unknownEntities.map((entity, index) => <details key={`${entity.kind}:${index}`} className="wf-raw"
                        onKeyDown={event => {
                            if (event.key !== 'Escape' || !event.currentTarget.open) return;
                            event.preventDefault();
                            event.stopPropagation();
                            event.currentTarget.open = false;
                        }}>
                        <summary>未识别 {entity.kind}{entity.schemaVersion !== undefined
                            ? ` · version ${String(entity.schemaVersion)}` : ''}</summary>
                        <p className="wf-muted">当前版本无法解释此实体；以下原值不参与事实判断。</p>
                        <pre>{JSON.stringify(entity.value, null, 2)}</pre>
                    </details>)}
                </div>}
        </Section>
    </div>;
}
