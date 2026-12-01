import {useEffect, useRef, type KeyboardEvent} from 'react';
import type {Conversation} from '../api/core';
import {Icon} from './Icon';
import {ListSyncStatus} from './ListSyncStatus';
import {conversationTitle} from './conversation-lifecycle.mjs';
import type {ListPhase} from './conversation-lifecycle.mjs';
import {handleModalKey} from './modal-focus.mjs';

/** 一次恢复的行内状态：只有目标行显示“正在恢复…”，失败和结果未知也留在目标行上。 */
export type RestoreState = {
    conversationId: string;
    phase: 'busy' | 'failed' | 'unknown';
    message: string;
};

/**
 * 回收站：这个项目里被移走的会话，可以原样恢复。
 *
 * <p>移入回收站不是删除：消息、运行记录、审核记录和附件都还在，恢复之后历史重新可读。所以这里只有
 * “恢复”一个动作，没有永久删除、也没有定时清空 —— 用户确认的口径是“先收起来”，不是“销毁”。
 *
 * <p>三种状态分开说：还在读、读失败（给重试）、真的是空的。已有条目时刷新失败不会清空面板，只在顶部
 * 说一句“暂未更新”。
 *
 * <p>恢复的反馈就在这个面板里，不在它背后的页面上：成功、失败、以及“结果未知”都写在目标行或面板顶部，
 * 用户不需要关掉面板才知道发生了什么。恢复进行中只有目标行说“正在恢复…”，其余行禁用但不改文案，
 * 这样用户能分辨正在处理的是哪一条。
 *
 * <p>它是一个真模态：Escape 关掉这一层并把按键消费掉（不能顺手把手机抽屉也关掉），Tab 在层内环绕，
 * 关闭后焦点回到打开它的入口（由页面负责，因为它知道入口是谁）。恢复成功、条目被移除后，焦点落到
 * 同位置的下一条恢复按钮；没有下一条就落到关闭按钮，键盘用户不会掉到 body。
 */
export function ConversationTrash({conversations, busy, phase, stale, lastSync, restore, notice, onRestore, onRecheck,
                                     onRetry, onClose}: {
    conversations: Conversation[];
    /** 一次恢复正在等待服务端回答：其余按钮先别点，免得排上两个请求。 */
    busy: boolean;
    phase: ListPhase;
    /** 已有条目但最近一次刷新失败。 */
    stale: boolean;
    lastSync?: string;
    /** 目标行的恢复状态；null 表示没有正在进行的恢复。 */
    restore: RestoreState | null;
    /** 面板顶部的一句话结果（恢复成功 / 结果待确认）。 */
    notice: string;
    onRestore: (conversation: Conversation) => void;
    /** 结果待确认时主动再核对一次（不重发恢复）。 */
    onRecheck: (conversationId: string) => void;
    onRetry: () => void;
    onClose: () => void;
}) {
    const dialog = useRef<HTMLElement | null>(null);
    const restores = useRef(new Map<string, HTMLButtonElement>());
    const closeButton = useRef<HTMLButtonElement | null>(null);
    /** 刚恢复的那一条在列表里的位置：条目消失后焦点落到同位置的下一条。 */
    const focusIndex = useRef<number | null>(null);
    const previousCount = useRef(conversations.length);
    /** 最新一次渲染的关闭回调：document 监听活得比某一次渲染长。 */
    const newestClose = useRef(onClose);
    newestClose.current = onClose;

    // Escape 可能落在 body（用户点了面板空白处），React 的 onKeyDown 收不到；capture 阶段先处理，
    // 并消费掉这次按键，移动抽屉的兜底监听就不会跟着把抽屉关掉。
    useEffect(() => {
        const keys = (event: globalThis.KeyboardEvent) => {
            if (event.key !== 'Escape' || event.defaultPrevented) return;
            event.preventDefault();
            event.stopPropagation();
            newestClose.current();
        };
        document.addEventListener('keydown', keys, true);
        return () => document.removeEventListener('keydown', keys, true);
    }, []);

    // 一次成功的恢复会让条目从列表里消失。焦点跟着往下走，而不是留在已经被卸载的按钮上。
    useEffect(() => {
        const target = focusIndex.current;
        if (target === null) return;
        if (conversations.length >= previousCount.current) return;
        focusIndex.current = null;
        previousCount.current = conversations.length;
        const buttons = [...restores.current.entries()]
            .sort(([left], [right]) => Number(left) - Number(right))
            .map(([, element]) => element)
            .filter(element => element.isConnected);
        const next = buttons[Math.min(target, buttons.length - 1)];
        (next ?? closeButton.current)?.focus({preventScroll: true});
    }, [conversations]);

    useEffect(() => {
        previousCount.current = conversations.length;
    }, [conversations.length]);

    /** Tab 只在这个面板里循环；最后一 Tab 回到第一项，第一项 Shift+Tab 回到最后一项。 */
    function keydown(event: KeyboardEvent<HTMLDivElement>) {
        if (event.key !== 'Tab') return;
        if (handleModalKey(event, {root: dialog.current, onClose: () => {}})) event.stopPropagation();
    }

    return <div className="dialog-overlay" role="dialog" aria-modal="true" aria-label="回收站"
                onKeyDown={keydown}>
        <section className="dialog trash-dialog" ref={dialog}>
            <div className="trash-head">
                <h2>回收站</h2>
                {/* 列表很长时，关掉面板不必先滚到底；底部还有一个主要的“关闭”。 */}
                <button className="icon-button" aria-label="关闭回收站" onClick={onClose}>
                    <Icon name="close" size={16}/>
                </button>
            </div>
            <p className="dialog-body">
                当前项目的会话；恢复后可继续查看历史消息和附件。回收站里的会话不能继续对话，也不会自动续跑。
            </p>
            {notice && <p className="trash-notice" role="status">{notice}</p>}
            <ListSyncStatus lastSync={lastSync} staleLabel={stale ? '回收站暂未更新' : null} onRetry={onRetry}/>
            {phase === 'loading' && conversations.length === 0
                ? <p className="trash-status" role="status" aria-busy="true">正在加载回收站…</p>
                : phase === 'error' && conversations.length === 0
                    ? <div className="trash-error" role="alert">
                        <span>回收站加载失败</span>
                        <button className="text-button" onClick={onRetry}>重试</button>
                    </div>
                    : conversations.length === 0
                        ? <p className="trash-empty">回收站是空的。移入的会话会显示在这里。</p>
                        : <ul className="trash-list">{conversations.map((item, index) => {
                            const title = conversationTitle(item);
                            const row = restore?.conversationId === item.conversationId ? restore : null;
                            return <li key={item.conversationId} className="trash-item">
                                <span className="trash-item-body">
                                    <span className="trash-item-title">{title}</span>
                                    <span className="trash-item-meta">
                                        {item.providerId}
                                        {item.deletedAt && <> · 移入时间：{stamp(item.deletedAt)}</>}
                                    </span>
                                    {row && row.phase !== 'busy' && <span className={`trash-item-state ${row.phase}`}
                                                                         role="status">{row.message}</span>}
                                </span>
                                {/* 结果待确认时不提供“恢复”（那可能是第二次恢复），只给“重新核对”。 */}
                                {row?.phase === 'unknown'
                                    ? <button className="secondary-button trash-restore" disabled={busy}
                                              aria-label={`重新核对「${title}」的恢复结果`}
                                              onClick={() => onRecheck(item.conversationId)}>
                                        <Icon name="refresh" size={14}/>重新核对
                                    </button>
                                    : <button className="secondary-button trash-restore" disabled={busy}
                                              ref={element => {
                                                  if (element) restores.current.set(String(index), element);
                                                  else restores.current.delete(String(index));
                                              }}
                                              aria-label={`恢复「${title}」`}
                                              onClick={() => {
                                                  focusIndex.current = index;
                                                  onRestore(item);
                                              }}>
                                        <Icon name="restore" size={14}/>
                                        {row?.phase === 'busy' ? '正在恢复…' : '恢复'}
                                    </button>}
                            </li>;
                        })}</ul>}
            <div className="dialog-actions">
                <button className="secondary-button" ref={closeButton} autoFocus onClick={onClose}>关闭</button>
            </div>
        </section>
    </div>;
}

/** 移入时间的本地可读写法；读不懂的时间不显示，也不猜。 */
function stamp(iso: string): string {
    const at = new Date(iso);
    if (Number.isNaN(at.getTime())) return '';
    return at.toLocaleString('zh-CN', {
        year: 'numeric', month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit', hour12: false,
    });
}
