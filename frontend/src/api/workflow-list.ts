import {client, HttpError} from './client';
import type {components} from './generated/contracts';

export type WorkflowListItem = components['schemas']['ProjectWorkflowListItem'];

export type WorkflowListView = 'active' | 'trash';

const lifecycle = new Set<unknown>(['DRAFT', 'READY', 'ACTIVE', 'CANCELLING', 'ENDED']);
const listPath = (projectId: string) => `/api/projects/${encodeURIComponent(projectId)}/workflows`;
const itemPath = (projectId: string, workflowId: string) =>
    `${listPath(projectId)}/${encodeURIComponent(workflowId)}`;

function isItem(value: unknown): value is WorkflowListItem {
    if (!value || typeof value !== 'object') return false;
    const item = value as Partial<WorkflowListItem>;
    return typeof item.workflowId === 'string' && /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i.test(item.workflowId)
        && (typeof item.title === 'string' || item.title === null)
        && lifecycle.has(item.lifecycle) && typeof item.pinned === 'boolean'
        && typeof item.createdAt === 'string' && Number.isFinite(Date.parse(item.createdAt));
}

export async function listProjectWorkflows(projectId: string, view: WorkflowListView, signal: AbortSignal) {
    const path = listPath(projectId) + (view === 'trash' ? '?view=trash' : '');
    const data = await client<{items?: unknown} | null>(path, undefined, undefined, signal);
    const items = data?.items;
    if (!Array.isArray(items) || !items.every(isItem) || new Set(items.map(item => item.workflowId)).size !== items.length) {
        throw new HttpError(200, 'INVALID_RESPONSE');
    }
    return items;
}

export async function setWorkflowPinned(projectId: string, workflowId: string, pinned: boolean, signal: AbortSignal) {
    const item = await client<unknown>(`${itemPath(projectId, workflowId)}/pin`, {pinned}, undefined, signal, 'PUT');
    if (!isItem(item) || item.workflowId !== workflowId || item.pinned !== pinned) throw new HttpError(200, 'INVALID_RESPONSE');
    return item;
}

export async function trashWorkflow(projectId: string, workflowId: string, signal: AbortSignal) {
    const result = await client<unknown>(itemPath(projectId, workflowId), undefined, undefined, signal, 'DELETE');
    if (result !== null) throw new HttpError(200, 'INVALID_RESPONSE');
}

export async function restoreWorkflow(projectId: string, workflowId: string, signal: AbortSignal) {
    const item = await client<unknown>(`${itemPath(projectId, workflowId)}/restore`, undefined, undefined, signal, 'POST');
    if (!isItem(item) || item.workflowId !== workflowId) throw new HttpError(200, 'INVALID_RESPONSE');
    return item;
}
