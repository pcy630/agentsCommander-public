import {useCallback, useEffect, useRef, useState} from 'react';
import {downloadWorkspaceFiles, listWorkspaceFiles, type WorkspaceFileEntry, type WorkspaceFilesListing} from '../api/project-files';
import {Icon} from './Icon';

/** A file selection belongs to one mounted conversation; closing aborts reads and downloads. */
export function WorkspaceDownloadDialog({conversationId, canonicalDirectory, directoryKind, baseRevision, onClose}: {
    conversationId: string; canonicalDirectory: string; directoryKind: 'project' | 'managed' | 'unknown';
    baseRevision?: string; onClose: () => void;
}) {
    const dialog = useRef<HTMLDialogElement>(null);
    const listRequest = useRef<AbortController | null>(null);
    const downloadRequest = useRef<AbortController | null>(null);
    const generation = useRef(0);
    const alive = useRef(true);
    const [path, setPath] = useState('');
    const [listing, setListing] = useState<WorkspaceFilesListing | null>(null);
    const [selected, setSelected] = useState<Map<string, WorkspaceFileEntry>>(new Map());
    const [loading, setLoading] = useState(false);
    const [busy, setBusy] = useState(false);
    const [listError, setListError] = useState('');
    const [downloadError, setDownloadError] = useState('');
    const [notice, setNotice] = useState('');
    const total = [...selected.values()].reduce((sum, file) => sum + (file.sizeBytes ?? 0), 0);
    const limits = listing?.limits;
    const overLimit = !!limits && (selected.size > limits.maxFiles || total > limits.maxTotalBytes);

    const load = useCallback(async (directory: string, offset = 0) => {
        listRequest.current?.abort();
        const controller = new AbortController(); listRequest.current = controller;
        const ticket = ++generation.current;
        setLoading(true); setListError('');
        if (!offset) {setPath(directory); setListing(null);}
        try {
            const result = await listWorkspaceFiles(conversationId, directory, offset, controller.signal);
            if (!alive.current || ticket !== generation.current || controller.signal.aborted) return;
            setListing(previous => offset && previous ? {...result, entries: [...previous.entries, ...result.entries]} : result);
        } catch (cause) {
            if (alive.current && ticket === generation.current && !controller.signal.aborted) setListError(message(cause));
        } finally {if (alive.current && ticket === generation.current) setLoading(false);}
    }, [conversationId]);

    useEffect(() => {
        alive.current = true;
        const trigger = document.activeElement as HTMLElement | null;
        dialog.current?.showModal();
        void load('');
        return () => {
            alive.current = false; generation.current++;
            listRequest.current?.abort(); downloadRequest.current?.abort();
            if (trigger?.isConnected) trigger.focus();
        };
    }, [load]);

    async function save() {
        if (!selected.size || busy || overLimit) return;
        const controller = new AbortController(); downloadRequest.current = controller;
        setBusy(true); setDownloadError(''); setNotice('');
        try {
            const result = await downloadWorkspaceFiles(conversationId, [...selected.keys()], controller.signal);
            if (!alive.current || controller.signal.aborted) return;
            const url = URL.createObjectURL(result.blob);
            const anchor = document.createElement('a'); anchor.href = url; anchor.download = result.fileName;
            document.body.append(anchor); anchor.click(); anchor.remove();
            // Leave the browser one turn to acquire the blob before releasing its URL.
            setTimeout(() => URL.revokeObjectURL(url), 1000);
            setNotice('已开始下载。');
        } catch (cause) {
            if (alive.current && !controller.signal.aborted) setDownloadError(message(cause));
        } finally {if (alive.current && !controller.signal.aborted) setBusy(false);}
    }

    const segments = path ? path.split('/') : [];
    const title = directoryKind === 'project' ? '下载项目文件' : '下载会话文件';
    return <dialog ref={dialog} className="workspace-download" aria-label={title} aria-modal="true"
                   onKeyDown={event => {
                       if (event.key !== 'Tab') return;
                       const items = [...event.currentTarget.querySelectorAll<HTMLElement>('button:not([disabled]), input:not([disabled]), [tabindex]:not([tabindex="-1"])')]
                           .filter(item => item.tabIndex >= 0 && item.getClientRects().length > 0);
                       const first = items[0]; const last = items.at(-1);
                       if (event.shiftKey && document.activeElement === first) {event.preventDefault(); last?.focus();}
                       else if (!event.shiftKey && document.activeElement === last) {event.preventDefault(); first?.focus();}
                   }}
                   onCancel={event => {event.preventDefault(); onClose();}}>
        <div className="workspace-download-heading"><h2>{title}</h2>
            <button className="icon-button" aria-label="关闭下载" onClick={onClose} autoFocus><Icon name="close"/></button></div>
        <code className="workspace-directory">{directoryKind === 'unknown' ? '实际会话目录待核对' : canonicalDirectory}</code>
        {directoryKind === 'managed' && baseRevision && <p className="changes-explanation">基准提交 <code>{baseRevision}</code></p>}
        <p className="changes-explanation">{directoryKind === 'project' ? '浏览整个项目目录（包含隐藏文件及 Git 忽略的文件）。'
            : '浏览当前会话工作区中的文件。'}单个文件按原样下载，多个文件打包为 ZIP；目录仅用于导航。</p>
        <nav className="workspace-breadcrumb" aria-label="文件目录">
            <button disabled={busy} onClick={() => void load('')}>{directoryKind === 'project' ? '项目根目录' : '会话工作区根目录'}</button>
            {segments.map((segment, index) => <button key={index} disabled={busy}
                onClick={() => void load(segments.slice(0, index + 1).join('/'))}>/ {display(segment)}</button>)}
        </nav>
        <div className="workspace-file-list" aria-busy={loading}>
            {loading && <p role="status">正在读取目录…</p>}
            {listError && <div className="download-error" role="alert">{listError}
                <button onClick={() => void load(path, listing?.nextOffset ?? 0)}>重新读取目录</button></div>}
            {listing?.entries.map(entry => {
                const checked = selected.has(entry.path);
                const blocked = !checked && !!limits && (selected.size >= limits.maxFiles || total + (entry.sizeBytes ?? 0) > limits.maxTotalBytes);
                return <div className="workspace-file-row" key={entry.path}>
                    {entry.kind === 'DIRECTORY' ? <button className="workspace-folder" disabled={busy}
                        aria-label={`打开目录 ${entry.name}`} onClick={() => void load(entry.path)}><Icon name="folder" size={16}/>{display(entry.name)}</button>
                        : <label><input type="checkbox" aria-label={`选择 ${entry.name}`} checked={checked}
                            disabled={busy || !entry.downloadable || entry.kind !== 'FILE' || blocked}
                            onChange={() => setSelected(previous => {
                                const next = new Map(previous); if (next.has(entry.path)) next.delete(entry.path); else next.set(entry.path, entry); return next;
                            })}/><span className="workspace-file-name">{display(entry.name)}</span>
                            <small>{entry.kind === 'UNAVAILABLE' || !entry.downloadable ? '不可下载' : bytes(entry.sizeBytes ?? 0)}</small></label>}
                </div>;
            })}
            {listing && !listing.entries.length && <p>此目录为空。</p>}
            {listing?.nextOffset != null && <button className="secondary-button" disabled={loading || busy}
                onClick={() => void load(path, listing.nextOffset!)}>加载更多</button>}
        </div>
        <div className="workspace-download-footer">
            <p role="status">已选择 {selected.size} 个文件 · {bytes(total)}{notice && ` · ${notice}`}</p>
            {limits && <p className="changes-explanation">最多 {limits.maxFiles} 个文件，合计 {bytes(limits.maxTotalBytes)}。符号链接及特殊文件不可下载。</p>}
            {overLimit && <p role="alert" className="download-error">选择超过下载上限，请移除部分文件。</p>}
            {downloadError && <p role="alert" className="download-error">{downloadError}</p>}
            <div className="workspace-download-actions">
                <button className="text-button" disabled={busy || !selected.size} onClick={() => {setSelected(new Map()); setDownloadError('');}}>清空选择</button>
                <button className="secondary-button" onClick={onClose}>{busy ? '取消下载' : '关闭'}</button>
                <button className="primary-button" aria-label="下载所选文件" disabled={busy || !limits || !selected.size || overLimit} onClick={() => void save()}>{busy ? '正在准备下载…' : '下载所选文件'}</button>
            </div>
        </div>
    </dialog>;
}

function bytes(value: number) {return value < 1024 ? `${value} B` : value < 1048576 ? `${(value / 1024).toFixed(1)} KiB` : `${(value / 1048576).toFixed(1)} MiB`;}
function display(path: string) {return path.replace(/[\u0000-\u001f\u007f]/g, character => `\\x${character.charCodeAt(0).toString(16).padStart(2, '0')}`);}
function message(cause: unknown) {
    const known: Record<string, string> = {
        INVALID_PATH: '路径无效，请返回项目根目录。', INVALID_SELECTION: '请选择有效的普通文件。',
        FILES_NOT_FOUND: '文件已不存在，请重新读取目录。', FILES_CHANGED: '文件已变化，请重新读取目录或重试下载。',
        DOWNLOAD_LIMIT_EXCEEDED: '选择的文件数量或总大小超过下载上限，请减少选择。',
        FILES_UNAVAILABLE: '项目文件暂时不可用，请重试。', INVALID_RESPONSE: '下载响应无效，请重试。',
    };
    const error = cause as {code?: string; status?: number};
    return error.status === 401 ? '登录已过期，请重新登录。' : known[error.code ?? ''] ?? '无法读取项目文件，请重试。';
}
