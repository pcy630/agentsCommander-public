import type {WorkflowEventPage, WorkflowSnapshotPage, WorkflowProjectionState} from './workflow-projection.mjs';

export interface WorkflowTailerOptions {
    open?: (scope: {hostId: string; projectId: string; workflowId: string},
        query: {afterSeq?: string; cursor?: string; limit?: number},
        options: {signal: AbortSignal}) => Promise<WorkflowEventPage>;
    loadSnapshot?: (scope: {hostId: string; projectId: string; workflowId: string},
        options: {cursor?: string; signal: AbortSignal}) => Promise<WorkflowSnapshotPage>;
    publish?: (state: WorkflowProjectionState | null) => void;
    onSync?: () => void;
    onError?: (error: unknown) => void;
    retryMs?: number;
    timer?: (work: () => void, ms: number) => unknown;
    clear?: (handle: unknown) => void;
    maxPages?: number;
}

export interface WorkflowTailer {
    follow(scope: {hostId: string; projectId: string; workflowId: string},
        retained?: WorkflowProjectionState | null): WorkflowProjectionState;
    stop(): void;
    close(): void;
    current(): WorkflowProjectionState | null;
}

export function createWorkflowTailer(options?: WorkflowTailerOptions): WorkflowTailer;
