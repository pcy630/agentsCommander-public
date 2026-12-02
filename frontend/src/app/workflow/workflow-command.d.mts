import type {
    WorkflowCommand,
    WorkflowCommandReceipt,
    WorkflowCommandType,
    WorkflowScope,
} from '../../api/workflow';

export type CommandStatus = 'PENDING' | 'SUBMITTING' | 'UNKNOWN' | 'RECEIPT';

export interface FrozenWorkflowCommand {
    version: 1;
    scope: WorkflowScope;
    commandId: string;
    commandType: WorkflowCommandType;
    body: WorkflowCommand;
    bodyCanonical?: string;
    bodyDigest: string;
    status: CommandStatus;
    receipt: WorkflowCommandReceipt | null;
    lastAttemptAt: string | null;
    lastError: {code: string; status: number | null; reasonCode: string | null; message: string} | null;
    frozenAt: string;
    storageDegraded?: boolean;
}

export const PENDING: 'PENDING';
export const SUBMITTING: 'SUBMITTING';
export const UNKNOWN: 'UNKNOWN';
export const RECEIPT: 'RECEIPT';
export const COMMAND_STORAGE_PREFIX: string;

export class CommandStorageError extends Error {
    readonly code: 'COMMAND_STORAGE_FAILED';
}
export class CommandConflictError extends Error {
    readonly code: 'COMMAND_KEY_CONFLICT';
}
export class CommandNotFoundError extends Error {
    readonly code: 'COMMAND_NOT_FOUND';
}

export function workflowActorStorage(actorId: string): Storage;
export function commandStorageKey(scope: WorkflowScope): string;
export function freezeWorkflowCommand(scope: WorkflowScope, command: WorkflowCommand,
    options?: {now?: () => string; digest?: (command: WorkflowCommand) => Promise<string>}):
    Promise<FrozenWorkflowCommand>;
export function saveFrozenCommand(storage: Storage, record: FrozenWorkflowCommand): FrozenWorkflowCommand;
export function loadFrozenCommand(storage: Storage, scope: WorkflowScope, commandId: string):
    FrozenWorkflowCommand | null;
export function loadPendingCommands(storage: Storage, scope: WorkflowScope): FrozenWorkflowCommand[];
export function removeCommandIfOwner(storage: Storage, scope: WorkflowScope, commandId: string,
    bodyDigest: string): boolean;

export interface WorkflowCommandController {
    freezeAndSend(scope: WorkflowScope, command: WorkflowCommand,
        options?: {signal?: AbortSignal}): Promise<FrozenWorkflowCommand>;
    reconcile(scope: WorkflowScope, commandId: string,
        options?: {signal?: AbortSignal}): Promise<FrozenWorkflowCommand>;
    replay(scope: WorkflowScope, commandId: string,
        options?: {signal?: AbortSignal}): Promise<FrozenWorkflowCommand>;
    loadPending(scope: WorkflowScope): FrozenWorkflowCommand[];
    load(scope: WorkflowScope, commandId: string): FrozenWorkflowCommand | null;
}

export function createWorkflowCommandController(options?: {
    storage: Storage;
    submit?: (scope: WorkflowScope, command: WorkflowCommand,
        options?: {signal?: AbortSignal; expectedDigest?: string}) => Promise<WorkflowCommandReceipt>;
    readReceipt?: (scope: WorkflowScope, commandId: string,
        expected: {commandType: WorkflowCommandType; payloadDigest: string},
        options?: {signal?: AbortSignal}) => Promise<WorkflowCommandReceipt>;
    digest?: (command: WorkflowCommand) => Promise<string>;
    now?: () => string;
}): WorkflowCommandController;
