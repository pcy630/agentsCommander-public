import type {components} from '../../api/generated/contracts';

export type WorkflowSnapshotPage = components['schemas']['SnapshotPage'];
export type WorkflowEventPage = components['schemas']['EventPage'];
export type WorkflowSnapshotEntity = components['schemas']['SnapshotEntity'];
export type WorkflowEvent = components['schemas']['WorkflowEvent'];

export interface WorkflowProjectionState {
    scope: {hostId: string; projectId: string; workflowId: string};
    scopeKey: string;
    snapshotId: string | null;
    snapshotComplete: boolean;
    snapshotWatermark: string;
    snapshotLoading: boolean;
    snapshotStaging: {id: string; watermark: string; pages: WorkflowSnapshotPage[]} | null;
    entities: Record<string, WorkflowSnapshotEntity>;
    eventCursor: string;
    eventContinuation: string | null;
    eventPageComplete: boolean;
    seenEvents: Set<string>;
    uninterpreted: Array<{source: 'snapshot' | 'event'; entity?: unknown; event?: unknown}>;
    needsSnapshot: boolean;
    needsUpgrade: boolean;
    syncReason: string | null;
    refetching: boolean;
    activeCount: number | null;
    activeCountKnown: boolean;
    lastAppliedAt: string | null;
}

export interface AppliedEvents {
    state: WorkflowProjectionState;
    rejected: string | null;
    applied: string[];
    ignored: Array<{eventId: string | null; reason: string}>;
}

export function isProjectionSeq(value: unknown): value is string;
export function compareProjectionSeq(left: string, right: string): -1 | 0 | 1;
export function createWorkflowProjection(scope: {hostId: string; projectId: string; workflowId: string}):
    WorkflowProjectionState;
export function sameProjectionScope(state: WorkflowProjectionState,
    scope: {hostId: string; projectId: string; workflowId: string}): boolean;
export function applySnapshotPage(state: WorkflowProjectionState, page: WorkflowSnapshotPage,
    options?: {allowRefresh?: boolean}): {state: WorkflowProjectionState; rejected: string | null};
export function applyEventPage(state: WorkflowProjectionState, page: WorkflowEventPage): AppliedEvents;
export function markSnapshotNeeded(state: WorkflowProjectionState, reason?: string):
    WorkflowProjectionState;
export function beginSnapshotRefetch(state: WorkflowProjectionState, reason?: string):
    WorkflowProjectionState;
export function projectionEntities(state: WorkflowProjectionState): WorkflowSnapshotEntity[];
export function projectionEntity(state: WorkflowProjectionState, kind: string, key: string):
    WorkflowSnapshotEntity | null;
