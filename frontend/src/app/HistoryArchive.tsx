import {useEffect, useRef, useState} from 'react';
import {conversationHistory, type Message} from '../api/core';
import {createHistoryPager} from './navigation-generation.mjs';
import {Icon} from './Icon';

const PAGE = 50;

/**
 * The conversation's own record, read backwards, one page at a time.
 *
 * <p>It reads `message` rows only, so it does not depend on the run's events still existing. The banner
 * says what this is: a read-only archive of what was said, not a replay of how it was produced.
 *
 * <p>Pages are merged by `createHistoryPager`, not concatenated here: the server answers newest-first and
 * walks towards older ordinals, so an older page belongs after the archive on screen. A page read for
 * another conversation (the user switched while it was in flight) is dropped instead of being appended to
 * a stranger's record.
 */
export function HistoryArchive({conversationId, onClose}: {conversationId: string; onClose: () => void}) {
    const [messages, setMessages] = useState<Message[]>([]);
    const [nextBefore, setNextBefore] = useState<number | null>(null);
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState('');
    const [pager] = useState(createHistoryPager);
    /** What is already on screen when the answer arrives, read at answer time rather than at click time. */
    const messagesRef = useRef<Message[]>([]);
    messagesRef.current = messages;

    async function load(before: number | null): Promise<void> {
        const ticket = pager.begin();
        const replace = before === null;
        setBusy(true);
        setError('');
        try {
            const page = await conversationHistory(ticket.conversationId, before, PAGE);
            const merged = pager.commit(ticket, replace ? [] : messagesRef.current, page);
            if (!merged) return;
            setMessages(merged.messages);
            setNextBefore(merged.nextBefore);
        } catch (cause) {
            if (pager.accepts(ticket)) setError(cause instanceof Error ? cause.message : '读取历史失败');
        } finally {
            if (pager.accepts(ticket)) setBusy(false);
        }
    }

    useEffect(() => {
        pager.enter(conversationId);
        setMessages([]);
        setNextBefore(null);
        setError('');
        setBusy(false);
        if (conversationId) void load(null);
    }, [conversationId, pager]);

    return <section className="history-panel" role="dialog" aria-label="历史档案">
        <header>
            <div>
                <h2>历史档案</h2>
                <p className="history-note">只读 · 迁移时快照 · 按消息条分页</p>
            </div>
            <button className="icon-button" aria-label="关闭历史档案" onClick={onClose}><Icon name="close" size={15}/></button>
        </header>
        {messages.length === 0 && !busy && !error && <p className="advanced-note">这个会话还没有可归档的消息。</p>}
        <ol className="history-list">
            {messages.map(message => <li key={message.messageId} data-role={message.role}>
                <span className="history-role">{message.role === 'user' ? '你' : message.role === 'agent' ? 'Agent' : '系统'}</span>
                <span className="history-ordinal">#{message.ordinal}</span>
                <pre className="history-body">{message.body}</pre>
            </li>)}
        </ol>
        {error && <p className="form-error" role="alert">{error}</p>}
        <footer>
            {nextBefore === null
                ? <span className="advanced-note">已经到最早一条。</span>
                : <button className="secondary-button" disabled={busy} onClick={() => void load(nextBefore)}>
                    {busy ? '读取中…' : '加载更早'}
                </button>}
        </footer>
    </section>;
}
