/**
 * 会话列表的生命周期：按用户操作时间排序、回收站，以及待审核红点（设计 2026-10-29）。
 *
 * <p>这里只有规则，没有 DOM、没有请求：列表顺序和红点都是服务端的事实，本模块决定的是“哪一条答案
 * 还可以写进页面”“移走当前会话之后该选谁”“点开之后这一条为什么排到了最前”。组件和 `App` 只负责
 * 把结果交给状态，所以这些顺序可以直接被 `node:test` 验证。
 */

/** 项目当前列表：用户操作时间倒序，服务端给什么顺序就显示什么顺序。 */
export const LIST_ACTIVE = 'active';
/** 同一项目的回收站：按删除时间倒序，同样由服务端排序。 */
export const LIST_TRASH = 'trash';

const KINDS = [LIST_ACTIVE, LIST_TRASH];

/**
 * 当前项目列表的刷新周期。
 *
 * <p>红点、标题和顺序都会在没有本标签页参与的情况下变化（另一个标签页回答了一个提问，后台受理了
 * 一条消息），所以列表自己有一个 4000ms 的节奏，不依赖选中会话的轮询。
 */
export const LIST_POLL_MS = 4000;

/** 红点旁边的读屏文本：红点本身只是视觉提示。 */
export const REVIEW_DOT_TEXT = '有待回答的提问，等待回应';

/**
 * 两个列表各自的“这条答案还能不能写”。
 *
 * <p>列表读取会跨越切换项目和用户操作：请求在飞的时候，用户可能换了项目、把当前会话移进了回收站、
 * 或者又点开了一次会话。答案因此带着项目、代次和序号回来，只有仍然是当前项目、当前代次、并且比已写入
 * 的答案更新的那一条才会被写。`invalidate()` 是给“刚刚发生了一个改变列表的操作”用的：在飞的读取全
 * 部作废，迟到的答案不会把已经移走的条目又放回列表。
 */
export function createListGuard() {
    let projectId = '';
    let generation = 0;
    let issued = {[LIST_ACTIVE]: 0, [LIST_TRASH]: 0};
    let committed = {[LIST_ACTIVE]: 0, [LIST_TRASH]: 0};
    const reset = () => {
        issued = {[LIST_ACTIVE]: 0, [LIST_TRASH]: 0};
        committed = {[LIST_ACTIVE]: 0, [LIST_TRASH]: 0};
    };
    const accepts = ticket => Boolean(ticket)
        && KINDS.includes(ticket.kind)
        && ticket.projectId === projectId
        && ticket.generation === generation;
    /** 这条票号是否仍可写：属于当前项目代次，且比已写入的答案更新。 */
    const current = ticket => accepts(ticket) && ticket.seq > committed[ticket.kind];
    return {
        /** 页面现在显示这个项目的列表：上一个项目的一切读取都属于上一代。 */
        enter(next) {
            projectId = next ?? '';
            generation += 1;
            reset();
            return generation;
        },
        /** 刚刚移入、恢复或置顶过：在飞的读取一律作废，新的读取从下一代开始。 */
        invalidate() {
            generation += 1;
            reset();
            return generation;
        },
        projectId() {
            return projectId;
        },
        /** 当前代次：异步操作开始前记下它，回执回来时对不上就不写。 */
        generation() {
            return generation;
        },
        /** 一次读取的票号；它同时说明这次请求必须为哪个项目发出。 */
        begin(kind) {
            const named = KINDS.includes(kind) ? kind : LIST_ACTIVE;
            issued[named] += 1;
            return {kind: named, projectId, generation, seq: issued[named]};
        },
        accepts,
        /** 这条票号是否仍可以写页面（成功和失败用同一个许可）。 */
        current,
        /** 写入许可：只有比已写入答案更新的、仍然属于当前项目的那一条才算数。 */
        commit(ticket) {
            if (!current(ticket)) return false;
            committed[ticket.kind] = ticket.seq;
            return true;
        },
    };
}

/**
 * 一个会话移入回收站之后，列表和选中应该变成什么。
 *
 * <p>规则来自用户确认的口径：移走的如果是当前会话，就选剩下的排序首条；空列表清空选中；移走的是别的
 * 会话时，正在读的那一条不变 —— 删除不是导航。列表本身的顺序保持不变，因为那是服务端的顺序。
 */
export function trashOutcome({conversations, selectedId, conversationId}) {
    const list = Array.isArray(conversations) ? conversations : [];
    const remaining = list.filter(item => item?.conversationId !== conversationId);
    const removed = remaining.length !== list.length;
    const selected = selectedId ?? '';
    const next = conversationId && conversationId === selected
        ? (remaining[0]?.conversationId ?? '')
        : selected;
    return {conversations: remaining, selectedId: next, removed};
}


/** 从回收站里去掉一条已经恢复的会话；其余顺序不变。 */
export function withoutConversation(conversations, conversationId) {
    const list = Array.isArray(conversations) ? conversations : [];
    return list.filter(item => item?.conversationId !== conversationId);
}

/**
 * 红点亮不亮，只看服务端那一句 `awaitingReview`。
 *
 * <p>服务端的定义是“仍在运行中的一轮里，还有 deliveryState=QUEUED 且答案为空的可回答提问”。SENDING
 * 表示答案已被接受，不需要继续回答，所以红点已经清了；DELIVERED/EXPIRED/UNSUPPORTED 也不会亮。页面
 * 不根据时间线自己重算，否则列表和详情会给出两个答案。
 */
export function reviewDot(conversation) {
    return Boolean(conversation?.awaitingReview) && !conversation?.deletedAt;
}

/** 列表里显示的名字：还没起名的新会话和真正没标题的记录分开说。 */
export function conversationTitle(conversation) {
    if (!conversation) return '';
    if (conversation.titleSource === 'PLACEHOLDER') return '新会话';
    return conversation.title || '未命名会话';
}

/**
 * “刚刚 / 3 分钟 / 昨天 14:05” —— 只用于阅读，从不用于排序。
 *
 * <p>`now` 可以传入，好让用例用固定的时间点验证每一种说法。
 */
export function relativeWhen(iso, now = Date.now()) {
    const at = new Date(iso ?? '');
    if (Number.isNaN(at.getTime())) return '';
    const minutes = Math.floor((now - at.getTime()) / 60_000);
    if (minutes < 1) return '刚刚';
    if (minutes < 60) return `${minutes} 分钟前`;
    if (minutes < 60 * 24) return `${Math.floor(minutes / 60)} 小时前`;
    return at.toLocaleDateString('zh-CN', {month: 'numeric', day: 'numeric'});
}

/** 打开失败时的说法：会话已经打开了，失败的是“排到最前”这件事，不能假装成功。 */
/** 移入的结果没拿到：既不宣布成功，也不宣布失败。 */
export const TRASH_UNKNOWN_TEXT = '未能确认是否已移入回收站，正在重新读取列表；请刷新后重试。';

/** 服务端明确拒绝了这次移入，但原因不属于 409/404 那两种。 */
export const TRASH_REJECTED_TEXT = '暂时无法移入回收站，请稍后重试。';

/** 恢复成功后的提示：它不自动打开，也不刷新使用时间。 */
export const RESTORE_DONE_TEXT = '已恢复，会话已回到列表。';

/** 恢复的结果没拿到：既不宣布成功，也不宣布失败，并指向“重新核对”。 */
export const RESTORE_UNKNOWN_TEXT = '未能确认是否已恢复，请点“重新核对”或刷新后再试。';

/** 重读后确认会话仍在回收站：这次恢复没有完成，可以重试。 */
export const RESTORE_NOT_DONE_TEXT = '这次恢复没有完成，会话仍在回收站，可以重试。';

/** 恢复失败时的说法；`null` 表示交给页面自己的通用文案。 */
export function restoreFailure(cause) {
    const code = cause?.code ?? '';
    if (cause?.status === 404 || code === 'NOT_FOUND') {
        return '这个会话已经不在回收站里，列表会重新读取。';
    }
    return null;
}

/**
 * 一次恢复的回执还能不能写页面。
 *
 * <p>恢复是异步的：请求在飞的时候用户可能换了项目、关了面板、又发了一次恢复。回执回来时必须先问“我还是
 * 同一个项目的同一次恢复吗”，否则一个迟到的答案会把旧项目的条目、错误或忙态写进新项目 —— 只在部分
 * setState 之后才比较项目 id 是不够的。
 */
export function createRestoreGuard() {
    let token = 0;
    let projectId = '';
    return {
        /** 开始一次恢复：项目在这一刻固定，之前发出的回执全部作废。 */
        begin(project) {
            projectId = project ?? '';
            token += 1;
            return token;
        },
        /** 这个回执还能不能写：项目未变，并且仍是同一次恢复。 */
        accepts(currentProject, candidate) {
            return candidate === token && (currentProject ?? '') === projectId;
        },
        /** 切项目、关面板：在飞的回执一律作废，不再写任何状态。 */
        invalidate() {
            token += 1;
        },
        token() {
            return token;
        },
        projectId() {
            return projectId;
        },
    };
}

/**
 * 移入回收站失败时的说法；`null` 表示交给页面自己的通用错误文案。
 *
 * <p>409 是这里唯一需要解释的状态：会话里还有未结束的运行（排队、运行或停止中），删除不会替用户停掉
 * 它，所以先说清下一步该做什么。
 */
export function trashFailure(cause) {
    const code = cause?.code ?? '';
    if (cause?.status === 409 || code === 'STATE_CONFLICT') {
        return '这个会话还有未结束的任务（排队、运行或停止中）：请先停止或等待任务结束，再移入回收站。';
    }
    if (cause?.status === 404 || code === 'NOT_FOUND') {
        return '这个会话已经不存在了，列表会重新读取。';
    }
    return null;
}

/**
 * 请求的结果是不是“不知道”。
 *
 * <p>网络中断、超时和被中止的请求没有状态码：请求可能已经写入，也可能根本没到服务端，所以不能当成
 * 失败，也不能当成成功 —— 只能重新读服务端的状态。移入、恢复和审核接受都用这一个判定。
 *
 * <p>服务端给了状态码（或一个明确的错误码）就是已知结果：那是拒绝，不是“未知”。只有中止（用户自己
 * 取消的请求）仍然算未知 —— 中止不能证明服务端没写。
 */
export function outcomeUnknown(cause) {
    const status = cause?.status;
    if (typeof status === 'number' && status > 0) return false;
    const code = cause?.code;
    if (typeof code === 'string' && code.length > 0 && code !== 'NETWORK_ERROR' && code !== 'ABORTED') {
        return false;
    }
    return true;
}

/** 移入回收站的“结果未知”判定（与 {@link outcomeUnknown} 同一个口径）。 */
export function trashUnknown(cause) {
    return outcomeUnknown(cause);
}
