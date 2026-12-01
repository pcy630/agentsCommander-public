import {useCallback, useEffect, useRef, useState} from 'react';
import {groupChanges, kindLabel, loadGitDiff, loadGitStatus, type GitChange, type GitStatus} from '../api/project-git';
import {Icon} from './Icon';

/**
 * The changes panel: a file list from the real working directory and one patch at a time.
 *
 * <p>Nothing here creates a job or an artifact. The server reads `git status --porcelain=v2 -z` and
 * the per-file patch in the project directory, caps both, and reports what it could not fit: a truncated
 * snapshot is labelled as truncated and never rendered as a clean tree. Selecting a file is the only
 * action that fetches a patch, so a 2,000-file tree costs one status read rather than 2,000 patches.
 *
 * <p>Paths are sent exactly as git reported them (a literal, untrimmed name) and only escaped for
 * display. An untracked file has no index side, so it is never requested from the staged view; if it
 * disappears between the snapshot and the read, the status is re-read instead of showing a stale entry.
 *
 * <p>The path is keyed by conversation, because a conversation is what owns a project directory now.
 */
export function DiffViewer({conversationId, mode, refreshToken}: {
    conversationId: string;
    mode: 'DIFF_WORKTREE' | 'DIFF_INDEX';
    refreshToken?: string;
}) {
    const staged = mode === 'DIFF_INDEX';
    const label = staged ? '暂存区' : '工作区';
    const [status, setStatus] = useState<GitStatus | null>(null);
    const [selected, setSelected] = useState<string | null>(null);
    const [patch, setPatch] = useState('');
    const [patchNote, setPatchNote] = useState('');
    const [loading, setLoading] = useState(false);
    const [patchLoading, setPatchLoading] = useState(false);
    const [error, setError] = useState('');
    const generation = useRef(0);
    const request = useRef<AbortController | null>(null);
    // A patch has its own sequence so a late answer for file A cannot overwrite the newly selected file B.
    const patchGeneration = useRef(0);
    const patchRequest = useRef<AbortController | null>(null);
    // Kept in a ref so a refresh can restore the same path without making `start` depend on state.
    const selectedRef = useRef<string | null>(null);

    const select = useCallback(async (current: number, change: GitChange) => {
        patchRequest.current?.abort();
        const controller = new AbortController();
        patchRequest.current = controller;
        const patchSequence = ++patchGeneration.current;
        setSelected(change.path);
        selectedRef.current = change.path;
        setPatchLoading(true); setPatch(''); setPatchNote('');
        try {
            // An untracked file has no staged side; ask the work-tree reader even from the index view.
            const useStaged = staged && change.kind !== 'UNTRACKED';
            const result = await loadGitDiff(conversationId, change.path, useStaged, controller.signal);
            if (current !== generation.current || patchSequence !== patchGeneration.current) return;
            setPatch(result.text);
            if (result.binary) {
                setPatchNote('该文件是二进制，无法以文本展示。');
            } else if (result.truncated) {
                setPatchNote('该文件的改动超过 512 KiB，仅展示前部分内容。');
            } else if (!result.text && change.kind === 'UNTRACKED') {
                // Nothing to show for an untracked file means it is gone: refresh the snapshot instead
                // of keeping an entry whose patch can never arrive.
                const refreshed = await loadGitStatus(conversationId, controller.signal);
                if (current !== generation.current || patchSequence !== patchGeneration.current) return;
                setStatus(refreshed);
                if (!refreshed.changes.some(item => item.path === change.path)) {
                    setSelected(null);
                    selectedRef.current = null;
                    setPatchNote('该文件已不在工作区中。');
                }
            }
        } catch (cause) {
            if (current !== generation.current || patchSequence !== patchGeneration.current
                || controller.signal.aborted) return;
            setPatchNote(message(cause));
        } finally {
            if (patchSequence === patchGeneration.current) setPatchLoading(false);
        }
    }, [conversationId, staged]);

    const start = useCallback(async () => {
        request.current?.abort();
        const controller = new AbortController();
        request.current = controller;
        patchRequest.current?.abort();
        patchGeneration.current++;
        const current = ++generation.current;
        // The cancelled patch's finally no longer owns the loading flag, so clear it with the other state.
        setLoading(true); setError(''); setPatch(''); setPatchNote(''); setPatchLoading(false);
        try {
            const next = await loadGitStatus(conversationId, controller.signal);
            if (current !== generation.current) return;
            setStatus(next);
            const visible = visibleChanges(next, staged);
            const kept = selectedRef.current
                ? visible.find(change => change.path === selectedRef.current)
                : undefined;
            const target = kept ?? visible[0];
            if (target) {
                await select(current, target);
            } else {
                setSelected(null);
                selectedRef.current = null;
            }
        } catch (cause) {
            if (current !== generation.current || controller.signal.aborted) return;
            setError(message(cause));
        } finally {
            if (current === generation.current) setLoading(false);
        }
    }, [conversationId, staged, select]);

    useEffect(() => {
        void start();
        return () => {
            request.current?.abort();
            patchRequest.current?.abort();
        };
    }, [start, refreshToken]);

    if (loading) return <div className="download-empty"><Icon name="file" size={28}/><p>正在读取{label}…</p></div>;

    const visible = status ? visibleChanges(status, staged) : [];
    return <section className="diff-viewer">
        {error && <div className="download-error" role="alert"><Icon name="warning" size={17}/><span>{error}</span>
            <button className="text-button" onClick={() => void start()}>重新读取</button></div>}
        {!error && status?.truncated && <p className="file-preview-note"><Icon name="warning" size={14}/>
            改动条目超过上限，列表已被截断；未列出的文件仍可能处于变更中。</p>}
        {!error && !status?.head && <p className="file-preview-note"><Icon name="warning" size={14}/>
            该仓库还没有任何提交（HEAD 未创建）。暂存区与空目录树比较；工作区仍与暂存区比较，未跟踪文件单独列出。</p>}
        {!error && visible.length === 0 && <div className="download-empty"><Icon name="file" size={28}/>
            <p>{label}没有改动。</p>
            {staged && <p>在项目目录执行 <code>git add &lt;文件路径&gt;</code>，将准备提交的文件修改加入暂存区。</p>}</div>}
        {!error && visible.length > 0 && <ul className="git-change-list">
            {visible.map(change => <li key={`${change.path}:${change.kind}`}>
                <button className={`git-change${selected === change.path ? ' selected' : ''}`}
                        onClick={() => { void select(generation.current, change); }}>
                    <span className={`git-change-kind kind-${change.kind.toLowerCase()}`}>{kindLabel(change.kind)}</span>
                    <span className="git-change-path" title={change.path}>{displayPath(change.path)}</span>
                    {change.originalPath && <span className="git-change-origin" title={change.originalPath}>
                        ← {displayPath(change.originalPath)}</span>}
                </button>
            </li>)}
        </ul>}
        {!error && patchLoading && <p className="file-browser-status">正在读取改动…</p>}
        {!error && patchNote && <p className="file-preview-note"><Icon name="warning" size={14}/>{patchNote}</p>}
        {!error && patch && <pre className="code-view diff-code">{patch.split('\n').map((line, index) =>
            <span key={index} className={lineClassName(line)}>{line === '' ? ' ' : line}</span>)}</pre>}
    </section>;
}

function visibleChanges(status: GitStatus, staged: boolean): GitChange[] {
    const groups = groupChanges(status.changes);
    return staged ? groups.staged : [...groups.unstaged, ...groups.conflicts, ...groups.untracked];
}

/** Escapes control characters for display only; the request always carries the literal path. */
function displayPath(path: string): string {
    return path.replace(/[\u0000-\u001f\u007f]/g, character => {
        if (character === '\n') return '\\n';
        if (character === '\r') return '\\r';
        if (character === '\t') return '\\t';
        return `\\x${character.charCodeAt(0).toString(16).padStart(2, '0')}`;
    });
}

function lineClassName(line: string): string {
    if (line.startsWith('+++') || line.startsWith('---')) return 'diff-meta';
    if (line.startsWith('+')) return 'diff-add';
    if (line.startsWith('-')) return 'diff-del';
    if (line.startsWith('@@')) return 'diff-hunk';
    if (line.startsWith('diff --git') || line.startsWith('index ')) return 'diff-meta';
    return '';
}

/** Maps the server's error codes to what the user can do about them; never shows a raw command. */
function message(cause: unknown): string {
    const code = (cause as {code?: string})?.code ?? '';
    const known: Record<string, string> = {
        NOT_A_REPOSITORY: '该项目目录不是 Git 仓库，无法显示改动。',
        INVALID_PATH: '该文件路径不被接受。',
        TIMEOUT: '读取超时，请重试。',
        UNAVAILABLE: 'Git 暂时不可用，请重试。',
        GIT_UNAVAILABLE: 'Git 暂时不可用，请重试。',
    };
    return known[code] ?? (cause instanceof Error ? cause.message : '无法读取改动，请重试。');
}
