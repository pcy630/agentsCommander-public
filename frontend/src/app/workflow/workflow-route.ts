import type {MouseEvent} from 'react';

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;

export type WorkflowRoute = {projectId: string; workflowId: string | null};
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
    const match = /^\/projects\/([^/]*)\/workflows(?:\/([^/]+))?\/?$/.exec(path);
    return match ? {projectId: match[1].toLowerCase(), workflowId: match[2]?.toLowerCase() ?? null} : null;
}

export function validWorkflowId(value: string): boolean {
    return UUID.test(value);
}

export function knownWorkflowId(input: string, projectId: string): string | null {
    const value = input.trim();
    if (validWorkflowId(value)) return value.toLowerCase();
    try {
        const url = new URL(value, window.location.origin);
        const route = parseWorkflowRoute(url.pathname);
        if (url.origin === window.location.origin && route?.projectId === projectId
            && route.workflowId && validWorkflowId(route.workflowId)) return route.workflowId;
    } catch {
        // Invalid links stay in the current project and can be edited.
    }
    return null;
}
