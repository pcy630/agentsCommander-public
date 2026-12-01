import {request} from './http-client.mjs';

/**
 * The conversation's real working directory, read directly.
 *
 * There is no job, no artifact and no polling on this path: the server runs `git status` and `git diff`
 * in the project directory and answers with a bounded snapshot. `truncated` is part of the answer
 * precisely so a panel can never present an incomplete listing as a clean one.
 */
export type GitChangeKind =
    'ADDED' | 'MODIFIED' | 'DELETED' | 'RENAMED' | 'COPIED' | 'TYPE_CHANGED' | 'UNMERGED' | 'UNTRACKED';

export interface GitChange {
    path: string;
    originalPath: string | null;
    /** The index column of porcelain v2: '.' means "not staged", '?' means "not tracked". */
    staged: string;
    /** The worktree column of porcelain v2. */
    unstaged: string;
    kind: GitChangeKind;
}

export interface GitStatus {
    head: string | null;
    revision: number;
    observedAt: string;
    truncated: boolean;
    changes: GitChange[];
}

export interface GitDiff {
    path: string;
    staged: boolean;
    text: string;
    binary: boolean;
    truncated: boolean;
}

export function loadGitStatus(conversationId: string, signal?: AbortSignal): Promise<GitStatus> {
    return request<GitStatus>(`/api/conversations/${encodeURIComponent(conversationId)}/git/status`, undefined, undefined, signal);
}

/** `staged` selects the index patch; the worktree patch is the default. */
export function loadGitDiff(conversationId: string, path: string, staged: boolean, signal?: AbortSignal): Promise<GitDiff> {
    const query = `path=${encodeURIComponent(path)}&staged=${staged ? 'true' : 'false'}`;
    return request<GitDiff>(`/api/conversations/${encodeURIComponent(conversationId)}/git/diff?${query}`, undefined, undefined, signal);
}

/** Staged changes first, then worktree, then untracked, then conflicts: the order the panel shows them. */
export function groupChanges(changes: GitChange[]): { staged: GitChange[]; unstaged: GitChange[]; untracked: GitChange[]; conflicts: GitChange[] } {
    return {
        staged: changes.filter(change => change.kind !== 'UNTRACKED' && change.kind !== 'UNMERGED' && change.staged !== '.' && change.staged !== '?'),
        unstaged: changes.filter(change => change.kind !== 'UNTRACKED' && change.kind !== 'UNMERGED' && change.unstaged !== '.'),
        untracked: changes.filter(change => change.kind === 'UNTRACKED'),
        conflicts: changes.filter(change => change.kind === 'UNMERGED'),
    };
}

/** One glyph per kind, so a 2,000-entry listing stays scannable without colour alone. */
export function kindLabel(kind: GitChangeKind): string {
    return ({ADDED: 'A', MODIFIED: 'M', DELETED: 'D', RENAMED: 'R', COPIED: 'C',
        TYPE_CHANGED: 'T', UNMERGED: 'U', UNTRACKED: '?'} as Record<GitChangeKind, string>)[kind];
}
