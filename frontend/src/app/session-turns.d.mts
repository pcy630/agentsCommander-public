import type {Message, Run} from '../api/core';
import type {Step, Tail, TextSegment} from './projection.mjs';

/** The optional segment shape of a stored message; the only place the future contract shape is read. */
export interface StoredSegment {
    segmentId?: string | null;
    messageId?: string | null;
    phase?: string | null;
    text: string;
    firstRevision?: number | null;
    lastRevision?: number | null;
}

/** A stored message plus the optional segment list. Old records simply lack the field. */
export type TimelineMessage = Message & {segments?: StoredSegment[] | null};

/** One segment as the page renders it; `key` is stable within its message. */
export interface DisplaySegment {
    key: string;
    messageId: string | null;
    phase: string | null;
    text: string;
    firstRevision?: number | null;
    lastRevision?: number | null;
}

export interface ToolActivity {
    key: string;
    itemId: string | null;
    kind: string | null;
    label: string;
    phase: string | null;
    outcome: 'failed' | 'declined' | null;
    summary: string;
    firstAt: string;
    lastAt: string;
    firstRevision: number;
    lastRevision: number;
    frames: number;
}

export interface GroupedSteps {
    activities: ToolActivity[];
    events: Step[];
}

/** One run's folded work, either from the live tail or from a bounded history read. */
export interface TurnProcess {
    runId: string;
    steps: Step[];
    segments: TextSegment[];
    text: string;
    terminal: string | null;
    /** A bounded history read has another page. */
    hasMore?: boolean;
    /** The history read reached the end and the run is closed. */
    complete?: boolean;
}

export interface Turn {
    key: string;
    runId: string | null;
    run: Run | null;
    messages: TimelineMessage[];
    process: TurnProcess | null;
    draft: TextSegment[];
    live: boolean;
    /** True for the one block of a run that owns its process, draft and question cards. */
    primary: boolean;
    toolCount: number;
}

export declare function messageSegments(message: Pick<TimelineMessage, 'body'> & {
    segments?: StoredSegment[] | null
}): DisplaySegment[];
export declare function segmentPhaseLabel(phase: string | null | undefined): string | null;
export declare function isFinalPhase(phase: string | null | undefined): boolean;
export declare function toolPhase(raw: string | null | undefined): string | null;
export declare function toolOutcome(raw: string | null | undefined): 'failed' | 'declined' | null;
export declare function toolStatusLabel(phase: string | null | undefined,
                                        outcome: 'failed' | 'declined' | null | undefined,
                                        ended: boolean): string;
export declare function toolPhaseLabel(phase: string | null | undefined): string | null;
export declare function toolLabel(kind: string | null | undefined): string;
export declare function groupToolSteps(steps: Step[] | undefined | null, runId?: string): GroupedSteps;
export declare function conversationTurns(input: {
    messages?: TimelineMessage[];
    runs?: Run[];
    tail?: Tail | null;
    processes?: Record<string, TurnProcess & {run?: Run | null}>;
}): Turn[];
