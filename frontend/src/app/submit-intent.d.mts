/** sessionStorage-shaped storage; the module only reads and writes strings. */
export interface IntentStorage {
    getItem(key: string): string | null;
    setItem(key: string, value: string): void;
    removeItem(key: string): void;
}

/** The execution choices a submit carries; null/absent means "the CLI's own default". */
export interface SubmitExecution {
    requestedModelId?: string | null;
    approvalMode?: string | null;
    thoughtLevel?: string | null;
    /** The conversation.executionRevision this draft edited against (new-rule conversations only). */
    selectionRevision?: number | null;
}

/** One ready attachment, frozen in the order the person chose; only `attachmentId` is sent to the server. */
export interface SubmitAttachment {
    attachmentId: string;
    fileName: string;
    sizeBytes: number;
    mime: string;
    kind: 'image' | 'file' | 'archive';
}

export interface SubmitBody {
    text: string;
    execution: SubmitExecution;
    /** Absent on intents written before attachments existed; empty when the message carries none. */
    attachments?: SubmitAttachment[];
}

export declare const PENDING: 'PENDING';
export declare const ACCEPTED: 'ACCEPTED';

/** One frozen request plus the state it has reached locally. */
export interface SubmitIntent {
    conversationId: string;
    key: string;
    status: 'PENDING' | 'ACCEPTED';
    body: SubmitBody;
    receipt?: unknown;
}

export declare function createIntent(conversationId: string, body: SubmitBody, key: string): SubmitIntent;
export declare function savePending(storage: IntentStorage | null | undefined, intent: SubmitIntent): void;
export declare function loadPending(storage: IntentStorage | null | undefined,
                                     conversationId: string): SubmitIntent | null;
export declare function clearPending(storage: IntentStorage | null | undefined, conversationId: string): void;
export declare function clearPendingIfOwner(storage: IntentStorage | null | undefined,
                                             intent: SubmitIntent): boolean;
export declare function markAccepted(intent: SubmitIntent, receipt?: unknown): SubmitIntent;
