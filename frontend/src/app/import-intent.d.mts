/** sessionStorage-shaped storage; the module only reads and writes strings. */
export interface ImportIntentStorage {
    getItem(key: string): string | null;
    setItem(key: string, value: string): void;
    removeItem(key: string): void;
}

/** The import request as it was frozen; null means "the server's own default" for the optional fields. */
export interface ImportIntentBody {
    url: string;
    branch: string | null;
    name: string | null;
    providerId: string;
}

export declare const PENDING: 'PENDING';
export declare const STARTED: 'STARTED';
export declare const FAILED: 'FAILED';

export type ImportIntentStatus = 'PENDING' | 'STARTED' | 'FAILED';

/** One frozen request plus the operation it became, once the server said so. */
export interface ImportIntent {
    key: string;
    status: ImportIntentStatus;
    operationId: string | null;
    body: ImportIntentBody;
}

export declare function createImportIntent(
    body: {url: string; branch?: string | null; name?: string | null; providerId: string},
    key: string): ImportIntent;
export declare function saveImportIntent(storage: ImportIntentStorage | null | undefined,
                                         intent: ImportIntent | null | undefined): void;
export declare function loadImportIntent(storage: ImportIntentStorage | null | undefined): ImportIntent | null;
export declare function clearImportIntent(storage: ImportIntentStorage | null | undefined): void;
export declare function markStarted(intent: ImportIntent, operation: {operationId: string}): ImportIntent;
export declare function markFailed(intent: ImportIntent, operation: {operationId: string}): ImportIntent;
export declare function startRequest(intent: ImportIntent | null | undefined):
    {key: string; body: ImportIntentBody} | null;
export declare function retryRequest(intent: ImportIntent | null | undefined): {operationId: string} | null;

/** The fields of GET /api/import-operations/{id} the lifecycle needs to follow an operation. */
export interface ImportOperationLike {
    operationId: string;
    stage: string;
}

export interface ImportLifecycleOptions<Operation extends ImportOperationLike> {
    storage: ImportIntentStorage | null | undefined;
    read: (operationId: string) => Promise<Operation>;
    interval: number;
    schedule?: (tick: () => void, delay: number) => unknown;
    cancel?: (handle: unknown) => void;
    onOperation: (operation: Operation) => void;
    onError?: (cause: unknown) => void;
}

/**
 * One panel's claim on the session slot. Only the newest generation may write the intent or deliver a
 * poll answer; `close()` ends the claim and its timers, and a second `resume()` rebuilds the chain.
 */
export interface ImportLifecycle<Operation extends ImportOperationLike> {
    readonly token: number;
    owns(): boolean;
    follow(operationId: string): boolean;
    stop(): void;
    isFollowing(): boolean;
    remember(intent: ImportIntent | null): boolean;
    resume(): boolean;
    load(): ImportIntent | null;
    close(): void;
}

export declare function createImportLifecycle<Operation extends ImportOperationLike>(
    options: ImportLifecycleOptions<Operation>): ImportLifecycle<Operation>;
