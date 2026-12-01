import type {Message} from '../api/core';

/** The optional segment shape of a stored message; the only place the future contract shape is read. */
export interface StoredSegment {
    messageId?: string | null;
    phase?: string | null;
    text: string;
}

/** One segment as the page renders it; `key` is stable within its message. */
export interface DisplaySegment {
    key: string;
    messageId: string | null;
    phase: string | null;
    text: string;
    firstRevision: number | null;
    lastRevision: number | null;
}

export declare function messageSegments(message: Pick<Message, 'body'> & {
    segments?: StoredSegment[] | null
}): DisplaySegment[];
/** Non-empty, valid text fields, and join === body: only then is the saved segmentation usable. */
export declare function usableSegments(message: Pick<Message, 'body'> & {
    segments?: StoredSegment[] | null
}): boolean;
