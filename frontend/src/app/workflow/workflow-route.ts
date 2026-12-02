import type {MouseEvent} from 'react';

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;

export type WorkflowRoute = {projectId: string; workflowId: string | null; creating: boolean};
export type Navigate = (event: MouseEvent<HTMLAnchorElement>) => void;
export type WorkflowAnswerTarget = {projectId: string; conversationId: string; runId: string; decisionId: string};

export function workflowAnswerPath(target: WorkflowAnswerTarget): string {
    return '/?' + new URLSearchParams(target).toString();
}

export function parseWorkflowAnswer(path: string): WorkflowAnswerTarget | null {
    if (!path.startsWith('/?')) return null;
    const url = new URL(path, 'http://localhost');
    if (url.pathname !== '/') return null;
    const {searchParams} = url;
    const keys = ['projectId', 'conversationId', 'runId', 'decisionId'] as const;
    const values = keys.map(key => searchParams.getAll(key));
    if (values.some(value => value.length !== 1 || !validWorkflowId(value[0]))) return null;
    return {projectId: values[0][0], conversationId: values[1][0], runId: values[2][0], decisionId: values[3][0]};
}

export function workflowPath(projectId: string, workflowId?: string): string {
    const project = `/projects/${projectId}/workflows`;
    return workflowId ? `${project}/${workflowId}` : project;
}

export function parseWorkflowRoute(path: string): WorkflowRoute | null {
    const [pathname, search] = path.split('?');
    const match = /^\/projects\/([^/]*)\/workflows(?:\/([^/]+))?\/?$/.exec(pathname);
    if (!match) return null;
    return {projectId: match[1].toLowerCase(), workflowId: match[2]?.toLowerCase() ?? null,
        creating: !match[2] && new URLSearchParams(search).get('create') === '1'};
}

export function validWorkflowId(value: string): boolean {
    return UUID.test(value);
}
