import {useEffect, useRef, useState, type KeyboardEvent as ReactKeyboardEvent, type ReactNode} from 'react';
import '../../styles/workflow.css';
import {Icon} from '../Icon';
import {HandoffRow} from './HandoffRow';
import {RunSummary} from './RunSummary';
import {TaskDetails} from './TaskDetails';
import {buildWorkflowViewModel, formatWhen, shortId, type WorkflowViewInput} from './workflow-view-model';
import type {WorkflowMessageQueueRow} from './workflow-message-queue';
import type {Navigate} from './workflow-route';

/**
 * FE-11 first-slice workflow overview, read-only by construction.
 *
 * The production route supplies its own Host command controls.
 */
export function WorkflowView({input, mode = 'preview', messages = [], pendingAnswers, navigate, children}: {
    input: WorkflowViewInput; mode?: 'preview' | 'host'; messages?: WorkflowMessageQueueRow[]; children?: ReactNode;
    pendingAnswers?: {href: string; decisionId: string}[] | null;
    navigate?: Navigate;
}) {
    const view = buildWorkflowViewModel(input);
    const progressRef = useRef<HTMLElement | null>(null);
    const progressTitle = useRef<HTMLHeadingElement | null>(null);
    const detailsTrigger = useRef<HTMLButtonElement | null>(null);
    const detailsTitle = useRef<HTMLHeadingElement | null>(null);
    const [detailsOpen, setDetailsOpen] = useState(false);

    useEffect(() => {
        if (detailsOpen) detailsTitle.current?.focus();
    }, [detailsOpen]);

    function showProgress() {
        const reduced = window.matchMedia?.('(prefers-reduced-motion: reduce)').matches ?? false;
        progressRef.current?.scrollIntoView({block: 'start', behavior: reduced ? 'auto' : 'smooth'});
        requestAnimationFrame(() => progressTitle.current?.focus({preventScroll: true}));
    }

    function closeDetails() {
        setDetailsOpen(false);
        requestAnimationFrame(() => detailsTrigger.current?.focus());
    }

    function detailsKeyDown(event: ReactKeyboardEvent<HTMLElement>) {
        if (event.key !== 'Escape') return;
        event.preventDefault();
        closeDetails();
    }

    const Overview = mode === 'host' ? 'section' : 'main';
    return <Overview className="workflow-view" aria-labelledby={mode === 'host' ? 'wf-workspace-title' : 'workflow-view-title'}>
        <header className="wf-header">
            <div className="wf-title-block">
                <p className="wf-eyebrow">{mode === 'host' ? '工作流概览' : '工作流概览 · 只读'}</p>
                {mode === 'preview' && <h1 id="workflow-view-title">工作流 {shortId(view.header.workflowId)}</h1>}
                <p className="wf-subtitle">
                    {view.header.lifecycle}{mode === 'host' && input.workflow?.lifecycle === 'DRAFT' && '（DRAFT）'}
                    {' · '}{view.header.phase}
                    {view.header.revision ? ` · 实体版本 ${view.header.revision}` : ''}
                </p>
            </div>
            <div className="wf-toolbar" role="group" aria-label="工作流概览视图操作">
                <button type="button" className="wf-button" onClick={showProgress}>
                    <Icon name="chevron" size={15}/> 查看进展
                </button>
                <button ref={detailsTrigger} type="button" className="wf-button"
                        data-testid="details-trigger"
                        aria-expanded={detailsOpen} aria-controls="workflow-details-panel"
                        onClick={() => detailsOpen ? closeDetails() : setDetailsOpen(true)}>
                    <Icon name={detailsOpen ? 'close' : 'panel'} size={15}/>
                    {detailsOpen ? '收起详情' : '任务与证据'}
                </button>
            </div>
        </header>

        <RunSummary view={view} live={mode === 'preview'} pendingAnswers={pendingAnswers} navigate={navigate}/>
        {messages.length > 0 && <section className="wf-progress" aria-labelledby="wf-message-queue-title">
            <div className="wf-section-heading">
                <h2 id="wf-message-queue-title">工作流消息队列</h2>
            </div>
            <div className="wf-fact-grid">
                {messages.map(message => <article key={message.queueItemId} className="wf-fact"
                                                  data-message-id={message.messageId}>
                    <h3 className="wf-fact-value">{message.status}</h3>
                    {message.detail && <p className="wf-fact-detail">{message.detail}</p>}
                    <p className="wf-fact-detail wf-wrap">消息 ID {message.messageId}</p>
                </article>)}
            </div>
        </section>}
        {children}

        <dl className="wf-meta wf-meta-compact" aria-label="工作流身份">
            <div><dt>Host</dt><dd><Icon name="server" size={14}/> {shortId(view.header.hostId)}</dd></div>
            <div><dt>项目</dt><dd>{shortId(view.header.projectId)}</dd></div>
        </dl>

        <section ref={progressRef} className="wf-progress" tabIndex={-1} aria-labelledby="wf-progress-title">
            <div className="wf-section-heading">
                <h2 id="wf-progress-title" ref={progressTitle} tabIndex={-1} data-testid="facts-heading">七类事实</h2>
                <p className="wf-muted">可同时存在，不是七段进度条</p>
            </div>
            <div className="wf-fact-grid">
                {view.facts.map(item => <article key={item.key} className={`wf-fact wf-fact-${item.tone}`}
                                                 data-fact={item.key}>
                    <div className="wf-fact-heading">
                        <h3>{item.label}</h3>
                        <span className="wf-fact-dot" aria-hidden="true"/>
                    </div>
                    <p className="wf-fact-value">{item.value}</p>
                    {item.detail && <p className="wf-fact-detail">{item.detail}</p>}
                    {item.at && formatWhen(item.at) && <p className="wf-fact-time">
                        <Icon name="clock" size={13}/> {formatWhen(item.at)}
                    </p>}
                </article>)}
            </div>
        </section>

        {detailsOpen && <section id="workflow-details-panel" className="wf-details"
                                aria-labelledby="wf-details-title" onKeyDown={detailsKeyDown}>
            <div className="wf-section-heading">
                <h2 id="wf-details-title" ref={detailsTitle} tabIndex={-1} data-testid="details-heading">任务、交接与验收详情</h2>
                <button type="button" className="wf-button wf-close" onClick={closeDetails}>关闭</button>
            </div>
            <p className="wf-muted">按 Escape 关闭详情并回到“任务与证据”。这里没有业务提交、发送或停止按钮。</p>
            <TaskDetails detail={view.detail}/>
            <HandoffRow handoff={view.handoff}/>
        </section>}

        {mode === 'preview' && <footer className="wf-footer">
            <Icon name="shield" size={14}/>
            <span>只读 fixture 视图；未连接真实 Host，所有业务动作均保持关闭。</span>
        </footer>}
    </Overview>;
}
