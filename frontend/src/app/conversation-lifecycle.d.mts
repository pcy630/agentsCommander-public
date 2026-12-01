import type {Conversation} from '../api/core';

/** 项目当前列表（用户操作时间倒序）或它的回收站（删除时间倒序）。 */
export type ListKind = 'active' | 'trash';

/** 一个列表的状态：首次读取中、读到过、首次读取失败。空态只在 `ready` 且没有条目时出现。 */
export type ListPhase = 'loading' | 'ready' | 'error';

export declare const LIST_ACTIVE: 'active';
export declare const LIST_TRASH: 'trash';
export declare const LIST_POLL_MS: number;
export declare const REVIEW_DOT_TEXT: string;

/** 一次列表读取的票号：它说明这次请求为哪个项目、哪一代发出，以及它是第几条。 */
export interface ListTicket {
    kind: ListKind;
    projectId: string;
    generation: number;
    seq: number;
}

export interface ListGuard {
    enter(projectId: string): number;
    invalidate(): number;
    projectId(): string;
    /** 当前代次：异步操作开始前记下，回执回来时对不上就不写。 */
    generation(): number;
    begin(kind: ListKind): ListTicket;
    accepts(ticket: ListTicket | null | undefined): boolean;
    /** 这条票号是否仍可写（成功与失败用同一个许可）。 */
    current(ticket: ListTicket | null | undefined): boolean;
    commit(ticket: ListTicket | null | undefined): boolean;
}

/** 一次恢复的回执能不能写页面：项目未变且仍是同一次恢复。 */
export interface RestoreGuard {
    begin(projectId: string): number;
    accepts(currentProject: string | null | undefined, token: number): boolean;
    invalidate(): void;
    token(): number;
    projectId(): string;
}

export declare function createRestoreGuard(): RestoreGuard;

export declare function createListGuard(): ListGuard;

/** 移入回收站之后的列表与选中：当前会话被移走时选剩余首条，空列表清空选中。 */
export declare function trashOutcome(args: {
    conversations: Conversation[] | null | undefined;
    selectedId: string | null | undefined;
    conversationId: string;
}): {conversations: Conversation[]; selectedId: string; removed: boolean};
export declare function withoutConversation(conversations: Conversation[] | null | undefined,
                                            conversationId: string): Conversation[];

export declare function reviewDot(conversation: Conversation | null | undefined): boolean;

export declare function conversationTitle(conversation: Conversation | null | undefined): string;

export declare function relativeWhen(iso: string | null | undefined, now?: number): string;

export declare const TRASH_UNKNOWN_TEXT: string;
export declare const TRASH_REJECTED_TEXT: string;
export declare const RESTORE_DONE_TEXT: string;
export declare const RESTORE_UNKNOWN_TEXT: string;
/** 重读后确认会话仍在回收站：这次恢复没有完成，可以重试。 */
export declare const RESTORE_NOT_DONE_TEXT: string;

/** 恢复失败时的说法；`null` 表示不是 404 这种已知原因。 */
export declare function restoreFailure(cause: unknown): string | null;

/** 移入回收站失败时的说法；`null` 表示不是 409/404 这两种已知原因。 */
export declare function trashFailure(cause: unknown): string | null;

/** 请求没有状态码（网络、超时、中止）：结果未知，必须重新读服务端状态。 */
export declare function outcomeUnknown(cause: unknown): boolean;

export declare function trashUnknown(cause: unknown): boolean;
