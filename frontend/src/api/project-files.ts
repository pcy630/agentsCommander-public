import {download, request} from './http-client.mjs';
import type {components} from './generated/contracts';

export type WorkspaceFileEntry = components['schemas']['WorkspaceFileEntry'];
export type WorkspaceFilesListing = components['schemas']['WorkspaceFilesListing'];
export function listWorkspaceFiles(conversationId: string, path: string, offset = 0, signal?: AbortSignal) {
    return request<WorkspaceFilesListing>(`/api/conversations/${encodeURIComponent(conversationId)}/files?path=${encodeURIComponent(path)}&offset=${offset}&limit=200`, undefined, undefined, signal);
}
export function downloadWorkspaceFiles(conversationId: string, paths: string[], signal?: AbortSignal) {
    const body: components['schemas']['WorkspaceDownloadRequest'] = {paths};
    return download(`/api/conversations/${encodeURIComponent(conversationId)}/files/download`, body, signal);
}
