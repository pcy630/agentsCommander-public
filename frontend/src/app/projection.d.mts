import type {Decision, Message, Run} from '../api/core';

/** One native text segment the stream carried; identity is the protocol's own message id. */
export interface TextSegment {
    messageId: string | null;
    stream: string;
    /** The native phase when the frame carried one; null means unknown, never commentary. */
    phase: string | null;
    text: string;
    /** First/last event revision of this segment, metadata included; null when not known. */
    firstRevision: number | null;
    lastRevision: number | null;
}

/** One folded frame in the process log. */
export interface Step {
    eventId: string;
    type: string;
    at: string;
    /** The stored revision; process entries keep their real order by this value. */
    revision: number;
    label: string;
    detail: string;
    /** The native tool item id, when the frame carried one. */
    itemId: string | null;
    /** The native tool kind, when the frame carried one. */
    kind: string | null;
    /** The raw lifecycle word the backend projected; null means no structured phase arrived. */
    phase: string | null;
    /** The native outcome when the frame carried one (`failed` / `declined`); never derived. */
    outcome: string | null;
}

/** One text delta exactly as it arrived: coverage is decided on this revision, not on text. */
export interface TextPart {
    revision: number;
    messageId: string | null;
    stream: string;
    phase: string | null;
    text: string;
}

/** A run's tail as the page keeps it: the last applied revision plus the folded frames. */
export interface Tail {
    runId: string;
    cursor: number;
    seen: Set<string>;
    text: string;
    /** Native-message boundaries of `text`; reasoning is never included. */
    segments: TextSegment[];
    /** Every visible delta with its own event revision, used for identity/revision coverage. */
    parts: TextPart[];
    steps: Step[];
    terminal: string | null;
    gaps: number;
    /** Phases received before the matching native message's text; applied when the segment appears. */
    pendingPhases: Record<string, string>;
}

export interface Frame {
    eventId: string;
    runId: string;
    revision: number;
    type: string;
    occurredAt: string;
    payload?: Record<string, unknown>;
}

export declare const PROCESS_TYPES: Readonly<{
    STARTED: string;
    TOOL: string;
    DECISION: string;
    COMPLETED: string;
    FAILED: string;
    INTERRUPTED: string;
    PROGRESS: string;
    TEXT: string;
}>;

export declare function createTail(runId: string, revision?: number): Tail;
export declare function reduceTail(tail: Tail, frame: Frame): Tail;
/** Applies a message phase to its native identity without appending text; returns a new segment list. */
export declare function setSegmentPhase(segments: TextSegment[], messageId: string,
                                        phase: string | null | undefined,
                                        revision?: number | null): TextSegment[];
export declare function stepLabel(type: string, payload: Record<string, unknown>): string;
export declare function activeRun(runs: Run[] | undefined | null): Run | null;
/** The run a stop action may name: the newest row that is running, waiting or stopping. `QUEUED` is never one. */
export declare function stopTarget(runs: Run[] | undefined | null): Run | null;

/**
 * Why an open question may not be answered now, or null when it may: the authority is the run row, plus a
 * stop this page requested but has not seen confirmed. `stopPending` is the set of such runs (a single id is
 * accepted too).
 */
export declare function answerBlock(decision: Decision | null | undefined,
                                    runs: Run[] | undefined | null,
                                    stopPending?: string | readonly string[] | Set<string> | null): string | null;
/** The run the process log follows: live, else the most recent ending, else the newest queued row. */
export declare function tailTarget(runs: Run[] | undefined | null): Run | null;
/** The live answer text, empty once the stored agent row for this same run exists. */
export declare function draftText(tail: Tail | null | undefined, messages: Message[] | undefined | null): string;
/** The live draft at native-message granularity, minus the part the stored row already carries. */
export declare function draftSegments(tail: Tail | null | undefined,
                                      messages: Message[] | undefined | null): TextSegment[];
export declare function phaseLabel(run: Run | null | undefined): string;
export declare function endLabel(endReason: string | null | undefined, outputComplete: boolean): string;
export declare function decisionOptions(decision: Decision | null | undefined): {value: unknown; label: string; index: number}[];
