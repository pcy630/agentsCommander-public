import type {Frame, Tail} from './projection.mjs';

export interface OpenRequest {
    runId: string;
    after: number;
    signal: AbortSignal;
    onFrame: (frame: Frame) => void;
}

export interface TailerOptions {
    /** Reads the stream from `after` and calls `onFrame` for every stored frame above that revision. */
    open: (request: OpenRequest) => Promise<void>;
    publish?: (tail: Tail | null) => void;
    retryMs?: number;
    timer?: (work: () => void, ms: number) => unknown;
    clear?: (handle: unknown) => void;
    /** True for a run that is already closed: stop reading as soon as its terminal frame is folded. */
    stopOnTerminal?: boolean;
}

export interface Tailer {
    /**
     * Starts reading `runId`. Only a tail this page already folded for the same run may be retained; a
     * fresh tail always starts at revision 0, never at the snapshot's cursor.
     */
    follow(runId: string, retained?: Tail | null): Tail;
    stop(): void;
    close(): void;
    current(): Tail | null;
}

export declare function createTailer(options: TailerOptions): Tailer;
