import type {ReactNode} from 'react';
import type {Conversation, Provider} from '../api/core';
import {Icon} from './Icon';
import {ListSyncStatus} from './ListSyncStatus';
import {Menu} from './Menu';
import {conversationTitle, relativeWhen, REVIEW_DOT_TEXT, reviewDot} from './conversation-lifecycle.mjs';
import type {ListPhase} from './conversation-lifecycle.mjs';

/**
 * The conversations of one project, in the server's own order: last used first.
 *
 * <p>A run is not a navigation level: what the user opens is a conversation, and the run inside it is
 * shown as its current phase. That is why this list never renders a task tree — the design removed that
 * third level on purpose.
 *
 * <p>The order is the server's answer to "what did the user actually do": opening a conversation, having
 * its first message accepted and having a review accepted all move a row to the top. Nothing here sorts,
 * and nothing here decides when a row moves — a click reports the open, and the page re-reads the list.
 *
 * <p>Three states are kept apart on purpose: a first read in flight, a first read that failed (with a
 * retry) and a project that really has no conversations. Only the last one is an empty state, and a
 * failed refresh never empties a list that already has rows — it keeps them and says they are not current.
 *
 * <p>The header carries the provider the next conversation will use. A project with a valid default
 * preselects it; a legacy project whose default is null shows an empty choice and cannot create a
 * conversation until the user picks one, because the server no longer guesses a vendor.
 *
 * <p>Two things sit beside the title: a red dot when a question in this conversation is still answerable
 * (the server's `awaitingReview`, with a readable text for screen readers) and, per row, the trash action.
 * The dot is deliberately not the selected style — "you are here" and "it is waiting for you" are
 * different facts.
 */
export function ConversationList({conversations, selectedId, busy, providers, providerId, trashBusy,
                                    phase, stale, lastSync, trashCount, onProviderChange, onSelect, onCreate,
                                    onPeekTitle, onTrash, onOpenTrash, onRetry, workflowEntry}: {
    conversations: Conversation[];
    selectedId: string;
    busy: boolean;
    providers: Provider[];
    providerId: string;
    /** 一次移入/恢复还在等待服务端回答：回收站入口和行内操作先别点。 */
    trashBusy?: boolean;
    phase: ListPhase;
    /** 已有内容但最近一次刷新失败：保留列表，只轻量提示。 */
    stale: boolean;
    lastSync?: string;
    /** 回收站条数；`null` 表示还没读到，不把“未加载”显示成 0。 */
    trashCount: number | null;
    onProviderChange: (providerId: string) => void;
    /** 用户显式点开一条会话；这是唯一会记“用户操作时间”的入口。 */
    onSelect: (conversationId: string) => void;
    onCreate: () => void;
    /** 完整标题是另一个只读弹层：手机上列表只显示一行，截断的标题没有 hover 可看。 */
    onPeekTitle?: (title: string) => void;
    /** 移入回收站（可恢复，不是删除）；确认弹窗由页面负责。 */
    onTrash: (conversation: Conversation) => void;
    onOpenTrash: () => void;
    onRetry: () => void;
    workflowEntry?: ReactNode;
}) {
    const count = trashCount === null ? '' : trashCount > 0 ? `，${trashCount} 条` : '';
    return <nav className="conversation-list" aria-label="会话">
        <header>
            <h2>会话</h2>
            <div className="conversation-list-actions">
                <Menu label="Provider" value={providerId} ariaLabel="新会话的 Provider"
                      placeholder={providers.length === 0 ? '无可用 Provider' : '选择 Provider…'}
                      disabled={providers.length === 0 || busy}
                      items={providers.map(provider => ({
                          id: provider.providerId,
                          label: provider.displayName,
                          hint: provider.providerId,
                      }))}
                      onChange={onProviderChange}/>
                <button className="icon-button" aria-label="新会话" onClick={onCreate}
                        disabled={busy || !providerId}>
                    <Icon name="plus" size={16}/>
                </button>
                {/* 入口和“新会话”并列：回收站是这个项目会话区的一部分，不是一个隐藏页面。
                    条数只在读到过时显示 —— 未加载或读取失败不是 0 条。 */}
                <button className="icon-button conversation-trash-entry"
                        aria-label={`回收站${count}`} disabled={trashBusy} onClick={onOpenTrash}>
                    <Icon name="trash" size={16}/>
                    {trashCount !== null && trashCount > 0
                        && <span className="conversation-trash-count" aria-hidden="true">{trashCount}</span>}
                </button>
            </div>
        </header>
        {workflowEntry && <div className="conversation-workflow-entry">{workflowEntry}</div>}
        {providers.length === 0 && <p className="conversation-empty" role="status">
            服务器没有注册任何 Provider，暂时不能新建会话。
        </p>}
        <ListSyncStatus lastSync={lastSync} staleLabel={stale && phase === 'ready' ? '列表暂未更新' : null}
                        onRetry={onRetry}/>
        {phase === 'loading'
            ? <p className="conversation-status" role="status" aria-busy="true">正在加载会话…</p>
            : phase === 'error'
                ? <div className="conversation-list-error" role="alert">
                    <span>会话列表加载失败</span>
                    <button className="text-button" onClick={onRetry}>重试</button>
                </div>
                : conversations.length === 0
                    ? <p className="conversation-empty">还没有会话。新建一个，然后写下第一句话。</p>
                    : <ul>{conversations.map(conversation => {
                        const title = conversationTitle(conversation);
                        const review = reviewDot(conversation);
                        return <li key={conversation.conversationId} className="conversation-entry">
                            <div className="conversation-row">
                                <button className={`conversation-item${conversation.conversationId === selectedId ? ' selected' : ''}`}
                                        title={conversation.title}
                                        onClick={() => onSelect(conversation.conversationId)}>
                                    <span className="conversation-item-main">
                                        <span className="conversation-title">{title}</span>
                                        <span className="conversation-meta">
                                            {conversation.providerId}
                                            {conversation.lastUsedAt && <> · {relativeWhen(conversation.lastUsedAt)}</>}
                                        </span>
                                    </span>
                                    {/* 红点是服务端“还有可回答的提问”的事实；读屏靠下面这句，不靠颜色。 */}
                                    {review && <span className="conversation-review-dot" aria-hidden="true"/>}
                                    {review && <span className="visually-hidden">{REVIEW_DOT_TEXT}</span>}
                                </button>
                                {/* 行内操作只操作这一行：它是主按钮的兄弟，点它不会冒泡成“打开”。 */}
                                <Menu variant="row" icon="more" label={`${title} 的操作`} align="end" value=""
                                      disabled={trashBusy}
                                      items={[{id: 'trash', label: '移入回收站'}]}
                                      onChange={action => {
                                          if (action === 'trash') onTrash(conversation);
                                      }}/>
                            </div>
                            {/* 兄弟按钮而不是嵌套按钮：点“完整标题”只打开只读弹层，不会顺手选中会话。
                                多个同名按钮要带上标题，读屏才知道是哪一条。 */}
                            {onPeekTitle && <button className="conversation-peek text-button"
                                                          aria-label={`查看「${title}」的完整标题`}
                                                          onClick={() => onPeekTitle?.(title)}>完整标题</button>}
                        </li>;
                    })}</ul>}
    </nav>;
}
