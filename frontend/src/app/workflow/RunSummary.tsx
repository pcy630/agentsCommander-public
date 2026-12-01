import {Icon} from '../Icon';
import {formatWhen, type WorkflowViewModel} from './workflow-view-model';
import type {Navigate} from './workflow-route';

/**
 * First-layer summary: attention/unknown, the current observed state, next responsibility, and the
 * connection/sync fact. It is not a progress bar: the seven facts below can all be true at once.
 */
export function RunSummary({view, live = true, pendingAnswers, navigate}: {
    view: WorkflowViewModel; live?: boolean;
    pendingAnswers?: {href: string; decisionId: string}[] | null; navigate?: Navigate;
}) {
    const lastKnown = formatWhen(view.connection.lastKnownAt);
    return <section className="wf-summary" aria-labelledby="wf-summary-title" aria-live={live ? 'polite' : undefined}>
        {view.attention.length > 0 || pendingAnswers === null || Boolean(pendingAnswers?.length)
            ? <div className="wf-attention">
                <div className="wf-section-heading">
                    <h2 id="wf-summary-title">需要关注</h2>
                    <span className={`wf-tone wf-tone-${view.hero.tone}`} aria-hidden="true"/>
                </div>
                <ul className="wf-attention-list">
                    {pendingAnswers === null && <li className="wf-attention-item">
                        <span className="wf-attention-marker" aria-hidden="true">·</span>
                        <p className="wf-attention-detail">当前会话的待答状态未能核对。</p>
                    </li>}
                    {pendingAnswers && pendingAnswers.length > 0 && <li className="wf-attention-item wf-tone-warn">
                        <span className="wf-attention-marker" aria-hidden="true">!</span>
                        <div>
                            <p className="wf-attention-label">当前任务有待回答的提问</p>
                            <div className="wf-route-actions">
                                {pendingAnswers.map(({href, decisionId}, index) =>
                                    <a key={decisionId} className="wf-button" href={href} onClick={navigate}>
                                        {pendingAnswers.length === 1 ? '前往回答' : `前往回答第 ${index + 1} 项`}
                                    </a>)}
                            </div>
                        </div>
                    </li>}
                    {view.attention.map(item => <li key={item.key} className={`wf-attention-item wf-tone-${item.tone}`}>
                        <span className="wf-attention-marker" aria-hidden="true">{item.forUser ? '!' : '·'}</span>
                        <div>
                            <p className="wf-attention-label">{item.label}</p>
                            {item.detail && <p className="wf-attention-detail">{item.detail}</p>}
                        </div>
                    </li>)}
                </ul>
            </div>
            : <p className="wf-attention-empty" id="wf-summary-title">无需你处理；未知项仍会显示在七类事实中。</p>}

        <div className={`wf-hero wf-hero-${view.hero.tone}`}>
            <p className="wf-mode">{view.modes}</p>
            <h3>{view.hero.title}</h3>
            <p className="wf-hero-detail">{view.hero.detail}</p>
        </div>

        <dl className="wf-quick-facts">
            <div>
                <dt>下一责任人</dt>
                <dd>{pendingAnswers?.length ? '当前用户 · 回答提问' : view.nextOwner}</dd>
            </div>
            <div>
                <dt>执行计数</dt>
                <dd>{view.queue.label}</dd>
                <dd className="wf-quick-detail">{view.queue.detail}</dd>
            </div>
            <div>
                <dt>连接</dt>
                <dd><Icon name="server" size={14}/> {view.connection.label}</dd>
                <dd className="wf-quick-detail">
                    最后已知：{lastKnown ? <time dateTime={view.connection.lastKnownAt ?? undefined}>{lastKnown}</time>
                        : '时间未提供'}
                </dd>
            </div>
        </dl>
    </section>;
}
