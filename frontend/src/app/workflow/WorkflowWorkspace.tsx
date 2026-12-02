import {Fragment, useEffect, useLayoutEffect, useRef, useState, type ReactNode} from 'react';
import {HttpError} from '../../api/client';
import {restoreWorkflow, setWorkflowPinned, trashWorkflow, type WorkflowListItem} from '../../api/workflow-list';
import {ConfirmDialog} from '../ConfirmDialog';
import {Icon} from '../Icon';
import {WorkflowCreate} from './WorkflowCreate';
import {WorkflowList, WorkflowTrash, workflowTitle} from './WorkflowList';
import {useWorkflowIndex} from './useWorkflowIndex';
import {parseWorkflowRoute, validWorkflowId, workflowPath, type Navigate, type WorkflowRoute} from './workflow-route';

type Write = 'pin' | 'trash' | 'restore';
type Feedback = {error: string; notice: string};
const emptyFeedback: Feedback = {error: '', notice: ''};

function activeOrder(a: WorkflowListItem, b: WorkflowListItem) {
    // Host timestamps can differ at a precision finer than Date retains.
    const fraction = (time: string) => Number(time.match(/\.\d+/)?.[0] ?? 0);
    return Number(b.pinned) - Number(a.pinned)
        || Date.parse(b.createdAt) - Date.parse(a.createdAt)
        || fraction(b.createdAt) - fraction(a.createdAt)
        || a.workflowId.localeCompare(b.workflowId);
}

export function WorkflowWorkspace({route, actorId, navigate, open, renderDetail}: {
    route: WorkflowRoute;
    actorId: string;
    navigate: Navigate;
    open: (path: string, replace?: boolean) => void;
    renderDetail: (workflowId: string) => ReactNode;
}) {
    const {projectId, workflowId, creating} = route;
    const basePath = workflowPath(projectId);
    const active = useWorkflowIndex(projectId, 'active');
    const trash = useWorkflowIndex(projectId, 'trash');
    const [trashOpen, setTrashOpen] = useState(false);
    const [confirm, setConfirm] = useState<WorkflowListItem | null>(null);
    const [detailRevision, setDetailRevision] = useState(0);
    const [removed, setRemoved] = useState<Set<string>>(() => new Set());
    const [running, setRunning] = useState<{action: Write; id: string} | null>(null);
    const [feedback, setFeedback] = useState(emptyFeedback);
    const [trashFeedback, setTrashFeedback] = useState(emptyFeedback);
    const write = useRef<AbortController | null>(null);
    const heading = useRef<HTMLHeadingElement>(null);
    const list = useRef<HTMLElement>(null);
    const content = useRef<HTMLElement>(null);
    const lastListTarget = useRef<HTMLElement | null>(null);
    const listScrollTop = useRef(0);
    const pinTrigger = useRef<HTMLElement | null>(null);
    const adjacentIndex = useRef<number | null>(null);
    const confirmTrigger = useRef<HTMLElement | null>(null);
    const restoreFocus = useRef(false);
    const routeValid = !workflowId || validWorkflowId(workflowId);
    const removedDetail = workflowId && removed.has(workflowId)
        && !active.items?.some(item => item.workflowId === workflowId);
    const showContent = Boolean(workflowId || creating);
    const selectedItem = active.items?.find(item => item.workflowId === workflowId);
    const detailTitle = selectedItem ? workflowTitle(selectedItem) : '工作流详情';

    useEffect(() => {
        function refreshActive() {
            if (!write.current && !document.hidden) active.refresh(false);
        }
        refreshActive();
        window.addEventListener('focus', refreshActive);
        window.addEventListener('online', refreshActive);
        const interval = window.setInterval(refreshActive, 4_000);
        return () => {
            window.removeEventListener('focus', refreshActive);
            window.removeEventListener('online', refreshActive);
            window.clearInterval(interval);
        };
    }, [active.refresh]);

    useLayoutEffect(() => () => write.current?.abort(), []);

    useLayoutEffect(() => {
        if (content.current) content.current.scrollTop = 0;
        if (!showContent) {
            const rows = list.current?.querySelector('ul');
            if (rows) rows.scrollTop = listScrollTop.current;
        }
        if (creating || restoreFocus.current) return;
        const last = lastListTarget.current;
        const target = !workflowId && last?.isConnected && last.getClientRects().length ? last : heading.current;
        target?.focus({preventScroll: true});
    }, [workflowId, creating]);

    useLayoutEffect(() => {
        if (running || !pinTrigger.current) return;
        const trigger = pinTrigger.current;
        pinTrigger.current = null;
        if (document.activeElement === document.body && trigger.isConnected) trigger.focus({preventScroll: true});
    }, [running]);

    useLayoutEffect(() => {
        if (confirm || !restoreFocus.current) return;
        restoreFocus.current = false;
        const index = adjacentIndex.current;
        adjacentIndex.current = null;
        const trigger = confirmTrigger.current;
        const rows = list.current?.querySelectorAll<HTMLAnchorElement>('[data-workflow-id]');
        const target = index === null ? trigger : rows?.[Math.min(index, rows.length - 1)]
            ?? list.current?.querySelector<HTMLButtonElement>('[data-workflow-create]');
        (target?.isConnected && target.getClientRects().length ? target : heading.current)?.focus();
    }, [confirm]);

    function rememberListTarget(target: HTMLElement | null) {
        lastListTarget.current = target;
        listScrollTop.current = list.current?.querySelector('ul')?.scrollTop ?? 0;
    }

    const navigateList: Navigate = event => {
        if (!event.defaultPrevented && event.button === 0 && !event.metaKey && !event.ctrlKey && !event.shiftKey && !event.altKey
            && event.currentTarget.hasAttribute('data-workflow-id')) {
            rememberListTarget(event.currentTarget);
        }
        navigate(event);
    };

    function closeConfirm() {
        restoreFocus.current = true;
        setConfirm(null);
    }

    async function update(item: WorkflowListItem, action: Write) {
        if (write.current) return;
        const controller = new AbortController();
        const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(15_000)]);
        const {workflowId: id} = item;
        const setMessage = action === 'restore' ? setTrashFeedback : setFeedback;
        const stillHere = () => !controller.signal.aborted
            && parseWorkflowRoute(window.location.pathname)?.projectId === projectId;

        if (action === 'pin') pinTrigger.current = focusedElement();
        write.current = controller;
        active.cancel();
        trash.cancel();
        setRunning({action, id});
        setMessage(emptyFeedback);
        try {
            if (action === 'trash') {
                await trashWorkflow(projectId, id, signal);
                if (!stillHere()) return;
                adjacentIndex.current = Math.max(0, active.items?.findIndex(row => row.workflowId === id) ?? 0);
                setRemoved(previous => new Set(previous).add(id));
                active.setItems(previous => previous?.filter(row => row.workflowId !== id) ?? null);
                // The browser may have selected another item while the request was in flight.
                if (parseWorkflowRoute(window.location.pathname)?.workflowId === id) open(basePath, true);
                setMessage({error: '', notice: `已将「${workflowTitle(item)}」移入回收站。`});
            } else {
                const updated = action === 'pin'
                    ? await setWorkflowPinned(projectId, id, !item.pinned, signal)
                    : await restoreWorkflow(projectId, id, signal);
                if (!stillHere()) return;
                active.setItems(previous => previous
                    ? [...previous.filter(row => row.workflowId !== id), updated].sort(activeOrder) : null);
                if (action === 'restore') {
                    if (parseWorkflowRoute(window.location.pathname)?.workflowId === id) {
                        setDetailRevision(value => value + 1);
                    }
                    trash.setItems(previous => previous?.filter(row => row.workflowId !== id) ?? null);
                    setRemoved(previous => {
                        const next = new Set(previous);
                        next.delete(id);
                        return next;
                    });
                }
                const result = action === 'restore' ? '已恢复' : updated.pinned ? '已置顶' : '已取消置顶';
                setMessage({error: '', notice: `${result}「${workflowTitle(updated)}」。`});
            }
        } catch (error) {
            if (!stillHere()) return;
            const operation = action === 'trash' ? '移入回收站' : action === 'restore' ? '恢复' : item.pinned ? '取消置顶' : '置顶';
            const message = error instanceof HttpError && error.status === 409 && action === 'trash'
                ? '此工作流仍有运行中或待执行的工作，处理完后才能移入回收站。'
                : `「${workflowTitle(item)}」${operation}未获确认。请核对列表中的当前状态。`;
            setMessage({error: message, notice: ''});
        } finally {
            if (stillHere()) {
                write.current = null;
                setRunning(null);
                if (action === 'trash') closeConfirm();
                active.refresh();
                if (action === 'restore') trash.refresh();
            }
        }
    }

    function openTrash() {
        setTrashFeedback(emptyFeedback);
        setTrashOpen(true);
        if (!write.current) trash.refresh();
    }

    function created(id: string) {
        if (!write.current) active.refresh();
        setFeedback({error: '', notice: '已创建工作流草稿。'});
        open(workflowPath(projectId, id), true);
    }

    return <>
        <div className={`workflow-page wf-workspace${showContent ? ' wf-workspace-open' : ''}`} inert={Boolean(confirm)}>
            <nav className="wf-workspace-bar" aria-label="工作流导航">
                <a className="wf-button wf-workspace-project" href="/" onClick={navigate}>返回项目与会话</a>
                {showContent && <a className="wf-button wf-workspace-back" href={basePath} onClick={navigate}>
                    <Icon name="panel" size={16}/>返回列表
                </a>}
            </nav>
            <WorkflowList projectId={projectId} selectedId={workflowId} items={active.items} failed={active.failed}
                          busy={Boolean(running)} creating={creating} navigate={navigateList} listRef={list}
                          listHeading={showContent ? <h2>工作流</h2> : <h1 tabIndex={-1} ref={heading}>工作流</h1>}
                          onCreate={() => {
                              if (!creating) rememberListTarget(list.current?.querySelector('[data-workflow-create]') ?? null);
                              open(creating ? basePath : `${basePath}?create=1`);
                          }}
                          onTrash={openTrash} onRetry={() => { if (!write.current) active.refresh(); }}
                          onPin={item => void update(item, 'pin')} onDelete={item => {
                confirmTrigger.current = focusedElement();
                setConfirm(item);
            }}/>
            <div className="wf-list-feedback">
                {feedback.error && <p role="alert">{feedback.error}</p>}
                {feedback.notice && <p role="status">{feedback.notice}</p>}
            </div>
            <main className="wf-workspace-content" ref={content}>
                {workflowId && <header className="workflow-view wf-detail-heading">
                    <h1 id="wf-workspace-title" tabIndex={-1} ref={heading}>{detailTitle}</h1>
                    {routeValid && !removedDetail && <WorkflowIdentifiers key={workflowId}
                        projectId={projectId} workflowId={workflowId}/>}
                </header>}
                {creating && <div className="workflow-view"><WorkflowCreate projectId={projectId} actorId={actorId}
                    navigate={navigate} onCreated={created}/></div>}
                {!routeValid && <p className="workflow-view" role="alert">工作流链接无效。</p>}
                {workflowId && routeValid && (removedDetail
                    ? <p className="workflow-view" role="alert">此工作流已移入回收站。</p>
                    : <Fragment key={detailRevision}>{renderDetail(workflowId)}</Fragment>)}
                {!showContent && !feedback.error && <p className="workflow-view wf-workspace-idle">选择工作流以查看详情。</p>}
            </main>
        </div>
        {confirm && <ConfirmDialog title="移入回收站" confirmLabel="移入回收站" busy={running?.action === 'trash'}
                                   body={[`「${workflowTitle(confirm)}」将移入回收站，历史和文件会保留，可以恢复。`]}
                                   onCancel={closeConfirm} onConfirm={() => void update(confirm, 'trash')}/>}
        {trashOpen && <WorkflowTrash items={trash.items} failed={trash.failed}
                                     restoringId={running?.action === 'restore' ? running.id : null}
                                     error={trashFeedback.error} notice={trashFeedback.notice}
                                     onClose={() => setTrashOpen(false)}
                                     onRetry={() => { if (!write.current) trash.refresh(); }}
                                     onRestore={item => void update(item, 'restore')}/>}
    </>;
}

function WorkflowIdentifiers({projectId, workflowId}: {projectId: string; workflowId: string}) {
    const [copyStatus, setCopyStatus] = useState('');
    async function copy(label: string, id: string) {
        try {
            await navigator.clipboard.writeText(id);
            setCopyStatus(`已复制${label}。`);
        } catch {
            setCopyStatus('无法复制，请选择标识文本后复制。');
        }
    }
    return <details>
        <summary>标识信息</summary>
        <dl className="wf-route-ids">
            {[{label: '工作流 ID', id: workflowId}, {label: '项目 ID', id: projectId}].map(({label, id}) =>
                <div key={label}><dt>{label}</dt><dd>{id} <button type="button" className="text-button"
                    aria-label={`复制${label}`} onClick={() => void copy(label, id)}>复制</button></dd></div>)}
        </dl>
        <p role="status">{copyStatus}</p>
    </details>;
}

function focusedElement() {
    return document.activeElement instanceof HTMLElement ? document.activeElement : null;
}
