import type {IntentStorage, SubmitIntent} from './submit-intent.mjs';

/** The visible page's ownership and the settled facts of the intents it has seen. */
export interface DeliveryGuard {
    enter(conversationId: string): number;
    claim(intent: SubmitIntent | null | undefined): void;
    generation(): number;
    conversationId(): string;
    /** Same generation, conversation and key: may write ordinary failure and spinner state. */
    owns(intent: SubmitIntent, startedAt: number): boolean;
    /** Same conversation and key: an admission may settle the visible line across a restore. */
    settles(intent: SubmitIntent): boolean;
    admit(intent: SubmitIntent, receipt: unknown): void;
    isAdmitted(intent: SubmitIntent): boolean;
    admittedReceipt(intent: SubmitIntent): unknown;
}

/** Where one attempt may report; each call is applied only while the guard still owns the page. */
export interface DeliveryVisible {
    busy(active: boolean): void;
    pending(intent: SubmitIntent | null): void;
    error(cause: unknown): void;
    accepted(intent: SubmitIntent, receipt: unknown): void;
}

/** A 2xx answer that is not a complete admitted run of this conversation. */
export declare class ReceiptError extends Error {
    code: 'INVALID_RESPONSE';
}

/** The durable slot could not be read or written; the request must not start. */
export declare class StorageError extends Error {
    code: 'INTENT_STORAGE_FAILED';
}

/** The run was admitted but the local slot could not be cleared; acceptance still stands. */
export declare class CleanupError extends Error {
    code: 'INTENT_CLEANUP_FAILED';
}

/** The page's session storage, or null when the browser refuses to expose it. */
export declare function browserStorage(): Storage | null;

export declare function createDeliveryGuard(): DeliveryGuard;

export declare function enterConversation(args: {
    guard: DeliveryGuard;
    storage: IntentStorage | null | undefined;
    conversationId: string;
    visible: {
        pending(intent: SubmitIntent | null): void;
        busy?(active: boolean): void;
    };
}): SubmitIntent | null;

/** Clears the retry slot and releases the page when it succeeds; returns the reason when it does not. */
export declare function abandonIntent(args: {
    guard: DeliveryGuard;
    storage: IntentStorage | null | undefined;
    intent: SubmitIntent | null | undefined;
    visible: {
        pending(intent: SubmitIntent | null): void;
        busy?(active: boolean): void;
    };
}): Error | null;

export declare function requireAdmitted(receipt: unknown, conversationId: string): unknown;

export declare function deliverIntent(args: {
    intent: SubmitIntent;
    storage: IntentStorage | null | undefined;
    guard: DeliveryGuard;
    submit: (intent: SubmitIntent) => Promise<unknown>;
    visible: DeliveryVisible;
}): Promise<boolean>;

export declare const PENDING: 'PENDING';
