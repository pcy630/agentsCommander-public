import {useState} from 'react';
import {DiffViewer} from './DiffViewer';
import {Icon} from './Icon';
import {WorkspaceDownloadDialog} from './WorkspaceDownloadDialog';

/**
 * The project's uncommitted work, read straight from the working directory.
 *
 * <p>One status read per conversation, one patch per selected file: the panel creates no job and stores
 * no artifact. `revision` is bumped by the parent when a run closes, which is the only moment this needs
 * to re-read; the manual refresh is for a run that is still writing. A refresh keeps the panel mounted so
 * the selected file is preserved; changing the conversation or the tab starts a new list.
 */
export function ChangesPanel({conversationId, canonicalDirectory, revision, directoryKind = 'project', baseRevision, onClose}: {
    conversationId: string;
    canonicalDirectory: string;
    revision: number;
    directoryKind?: 'project' | 'managed' | 'unknown';
    baseRevision?: string;
    onClose: () => void;
}) {
    const [tab, setTab] = useState<'worktree' | 'index'>('worktree');
    const [reload, setReload] = useState(0);
    const [downloading, setDownloading] = useState(false);
    return <aside className="changes-panel" aria-label="变更">
        <div className="changes-heading"><strong>{directoryKind === 'project' ? '项目变更' : '任务会话变更'}</strong>
            <code title={directoryKind === 'unknown' ? undefined : canonicalDirectory}>{directoryKind === 'unknown' ? '实际会话目录待核对。请从对应工作流打开任务工作区。'
                : canonicalDirectory || '正在读取项目目录…'}</code>
            {directoryKind === 'managed' && baseRevision && <code>基准提交 {baseRevision}</code>}
            <button className="secondary-button" onClick={() => setDownloading(true)}><Icon name="download" size={15}/>
                {directoryKind === 'project' ? '下载项目文件' : '下载会话文件'}</button>
        </div>
        <header>
            <div className="segmented">
                <button className={tab === 'worktree' ? 'selected' : ''} onClick={() => setTab('worktree')}>工作区</button>
                <button className={tab === 'index' ? 'selected' : ''} onClick={() => setTab('index')}>暂存区</button>
            </div>
            <button className="icon-button" aria-label="重新读取变更" title="重新读取变更" onClick={() => setReload(value => value + 1)}>
                <Icon name="refresh" size={15}/>
            </button>
            <button className="icon-button changes-close" aria-label="收起变更" onClick={onClose}>
                <Icon name="close" size={15}/>
            </button>
        </header>
        <p className="changes-explanation">{tab === 'worktree' ? '工作区：尚未暂存的修改，以及未跟踪文件；对比暂存区。' : '暂存区：已暂存、准备提交的修改；对比 HEAD（最近一次提交）。'}
            {directoryKind === 'project' ? ' 下载读取项目目录中的当前原文件。' : ' 下载和变更读取当前会话的工作区。'}</p>
        <DiffViewer key={`${conversationId}:${tab}`}
                    conversationId={conversationId}
                    mode={tab === 'index' ? 'DIFF_INDEX' : 'DIFF_WORKTREE'}
                    refreshToken={`${revision}:${reload}`}/>
        {downloading && <WorkspaceDownloadDialog key={conversationId} conversationId={conversationId}
                                                directoryKind={directoryKind} canonicalDirectory={canonicalDirectory}
                                                baseRevision={baseRevision}
                                                onClose={() => setDownloading(false)}/>}
    </aside>;
}
