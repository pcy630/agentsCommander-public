import {useEffect, useLayoutEffect, useRef, type Ref} from 'react';
import type {WorkflowListItem} from '../../api/workflow-list';
import {Icon} from '../Icon';
import {Menu} from '../Menu';
import {workflowPath, type Navigate} from './workflow-route';

export const workflowTitle = (item: WorkflowListItem) => item.title?.trim() || '未命名工作流';

const creationDate = new Intl.DateTimeFormat('zh-CN', {dateStyle: 'short'});
const lifecycleLabels: Record<WorkflowListItem['lifecycle'], string> = {
    DRAFT: '草稿', READY: '已就绪', ACTIVE: '进行中', CANCELLING: '正在取消', ENDED: '已结束',
};

export function WorkflowList({projectId, selectedId, items, failed, busy, creating, navigate, listRef, listHeading,
                              onCreate, onTrash, onRetry, onPin, onDelete}: {
    projectId: string;
    selectedId: string | null;
    items: WorkflowListItem[] | null;
    failed: boolean;
    busy: boolean;
    creating: boolean;
    listRef: Ref<HTMLElement>;
    listHeading: React.ReactNode;
    navigate: Navigate;
    onCreate: () => void;
    onTrash: () => void;
    onRetry: () => void;
    onPin: (item: WorkflowListItem) => void;
    onDelete: (item: WorkflowListItem) => void;
}) {
    return <nav className="conversation-list wf-list" aria-label="项目工作流列表" ref={listRef}>
        <header>
            <a className="wf-list-project icon-button" href="/" onClick={navigate} aria-label="返回项目与会话">
                <Icon name="chevron" size={16}/>
            </a>
            {listHeading}
            <div className="conversation-list-actions">
                <button type="button" className="icon-button" aria-label="新建工作流" title="新建工作流"
                        data-workflow-create aria-expanded={creating} aria-controls={creating ? 'wf-create' : undefined}
                        onClick={onCreate}>
                    <Icon name="plus" size={16}/>
                </button>
                <button type="button" className="icon-button" aria-label="工作流回收站" title="工作流回收站"
                        aria-haspopup="dialog" disabled={busy} onClick={onTrash}>
                    <Icon name="trash" size={16}/>
                </button>
            </div>
        </header>
        <WorkflowListStatus items={items} failed={failed} onRetry={onRetry}/>
        {items?.length === 0 && <p className="conversation-empty">还没有工作流，点上方＋新建。</p>}
        {items && items.length > 0 && <ul>{items.map(item => {
            const title = workflowTitle(item);
            const selected = item.workflowId === selectedId;
            return <li className="conversation-entry" key={item.workflowId}>
                <div className="conversation-row">
                    <a className={`conversation-item${selected ? ' selected' : ''}`}
                       href={workflowPath(projectId, item.workflowId)} aria-current={selected ? 'page' : undefined}
                       aria-label={title} title={title} data-workflow-id={item.workflowId}
                       aria-describedby={item.pinned ? `wf-pinned-${item.workflowId}` : undefined}
                       onClick={navigate}>
                        <span className="conversation-item-main">
                            <span className="conversation-title">{title}</span>
                            <span className="conversation-meta">
                                {lifecycleLabels[item.lifecycle]}
                                {' · '}<time dateTime={item.createdAt}>{creationDate.format(new Date(item.createdAt))}</time>
                            </span>
                        </span>
                        {item.pinned && <span className="wf-list-pin" aria-hidden="true"><Icon name="pin" size={14}/></span>}
                    </a>
                    {item.pinned && <span className="visually-hidden" id={`wf-pinned-${item.workflowId}`}>已置顶</span>}
                    <Menu variant="row" icon="more" label={`${title} 的操作`} align="end" value=""
                          disabled={busy}
                          items={[{id: 'pin', label: item.pinned ? '取消置顶' : '置顶'}, {id: 'trash', label: '移入回收站'}]}
                          onChange={action => action === 'pin' ? onPin(item) : onDelete(item)}/>
                </div>
            </li>;
        })}</ul>}
    </nav>;
}

function WorkflowListStatus({items, failed, onRetry, trash = false}: {
    items: WorkflowListItem[] | null;
    failed: boolean;
    onRetry: () => void;
    trash?: boolean;
}) {
    const name = trash ? '回收站' : '工作流列表';
    if (failed) return <div className="conversation-list-error" role="alert">
        <span>{name}{items ? '暂未更新' : '加载失败'}</span>
        <button type="button" className="text-button" onClick={onRetry}>重试</button>
    </div>;
    if (!items) return <p className="conversation-status" role="status">正在加载{trash ? '回收站' : '工作流'}…</p>;
    return null;
}

export function WorkflowTrash({items, failed, restoringId, error, notice, onClose, onRetry, onRestore}: {
    items: WorkflowListItem[] | null;
    failed: boolean;
    restoringId: string | null;
    error: string;
    notice: string;
    onClose: () => void;
    onRetry: () => void;
    onRestore: (item: WorkflowListItem) => void;
}) {
    const dialog = useRef<HTMLDialogElement>(null);
    const close = useRef<HTMLButtonElement>(null);
    const restoreIndex = useRef<number | null>(null);
    useEffect(() => {
        const element = dialog.current;
        element?.showModal();
        return () => element?.close();
    }, []);
    useLayoutEffect(() => {
        if (restoringId || restoreIndex.current === null) return;
        const buttons = dialog.current?.querySelectorAll<HTMLButtonElement>('.trash-restore');
        const index = restoreIndex.current;
        restoreIndex.current = null;
        const target = buttons?.[Math.min(index, buttons.length - 1)] ?? close.current;
        if (document.activeElement === close.current) target?.focus({preventScroll: true});
    }, [restoringId, items]);

    return <dialog className="dialog trash-dialog wf-trash" ref={dialog} aria-labelledby="wf-trash-title"
                   onCancel={event => { event.preventDefault(); onClose(); }}>
        <div className="trash-head">
            <h2 id="wf-trash-title">工作流回收站</h2>
            <button ref={close} className="icon-button" type="button" aria-label="关闭回收站" onClick={onClose} autoFocus>
                <Icon name="close" size={16}/>
            </button>
        </div>
        {notice && <p className="trash-notice" role="status">{notice}</p>}
        {error && <p className="trash-error" role="alert">{error}</p>}
        <WorkflowListStatus items={items} failed={failed} onRetry={onRetry} trash/>
        {items?.length === 0 && <p className="trash-empty">回收站为空。</p>}
        {items && items.length > 0 && <ul className="trash-list">{items.map((item, index) =>
            <li className="trash-item" key={item.workflowId}>
                <span className="trash-item-body"><span className="trash-item-title">{workflowTitle(item)}</span></span>
                <button className="secondary-button trash-restore" type="button" disabled={restoringId !== null}
                        aria-label={`恢复「${workflowTitle(item)}」`}
                        onClick={() => { restoreIndex.current = index; close.current?.focus(); onRestore(item); }}>
                    <Icon name="restore" size={14}/>{item.workflowId === restoringId ? '正在恢复…' : '恢复'}
                </button>
            </li>)}</ul>}
    </dialog>;
}
