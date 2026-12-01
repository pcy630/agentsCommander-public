import type {Message} from '../api/core';

/** One request's place in the page: the conversation it was made for, its generation and its order. */
export interface SnapshotTicket {
    conversationId: string;
    generation: number;
    seq: number;
}

export interface SnapshotGuard {
    enter(conversationId: string): number;
    generation(): number;
    /** 已发出的快照请求数：用来判断一次快照是否“开始于”某个事件之后。 */
    seq(): number;
    conversationId(): string;
    begin(): SnapshotTicket;
    accepts(ticket: SnapshotTicket | null | undefined): boolean;
    /** True only for the newest answer of the current page; false means "do not set state from it". */
    commit(ticket: SnapshotTicket | null | undefined): boolean;
}

export declare function createSnapshotGuard(): SnapshotGuard;

/** The project a create request was issued for. */
export interface CreateClaim {
    projectId: string;
}

export declare function createClaim(projectId: string | null | undefined): CreateClaim;
export declare function createSettles(claim: CreateClaim | null | undefined, projectId: string | null | undefined): boolean;

/** The single navigation a create produces, or null when the answer no longer belongs to this page. */
export declare function settleCreate<C extends {conversationId: string}>(input: {
    claim: CreateClaim | null | undefined;
    projectId: string | null | undefined;
    conversations: C[] | null | undefined;
    created: C | null | undefined;
}): {conversations: C[]; conversationId: string} | null;

/** Adds one older (newest-first) page, deduplicated by id and only when it continues the order. */
export declare function mergeHistoryPage(current: Message[] | null | undefined,
                                          page: Message[] | null | undefined): Message[];

export interface HistoryTicket {
    conversationId: string;
    generation: number;
}

export interface HistoryPager {
    enter(conversationId: string): number;
    generation(): number;
    conversationId(): string;
    begin(): HistoryTicket;
    accepts(ticket: HistoryTicket | null | undefined): boolean;
    commit(ticket: HistoryTicket | null | undefined, current: Message[] | null | undefined,
           page: {messages?: Message[] | null; nextBefore?: number | null} | null | undefined):
        {messages: Message[]; nextBefore: number | null} | null;
}

export declare function createHistoryPager(): HistoryPager;
