/**
 * 本地“已请求停止”的事实：**按 run** 记录，每次请求有自己的身份。
 *
 * <p>停止不是一个页面级开关。同一页面上可以有两个 run（不同项目/会话）同时停在半路，它们的回执
 * 互不相干：A 的拒绝不能删掉 B 尚未确认的记录，同 run 的第二次请求也不能用一份后到的拒绝去否定
 * 前一次仍未知的尝试。因此这里存一张 `runId → {attempt}` 的表，而不是一个 `runId`：
 *
 * <ul>
 *   <li>`recordStop` 为一次请求登记身份；同 run 已有记录时应直接合并（调用方不重复发请求）。</li>
 *   <li>`refuseStop` 只在**同一身份**仍然存在时撤回它——晚到的旧拒绝不能覆盖新尝试。</li>
 *   <li>`releaseEnded` 只回收权威快照里已经 `ENDED` 的那些 run；别的 run 的未知事实原样保留。</li>
 * </ul>
 *
 * <p>这张表只用于“不要把停止后的审批重新打开”，不是第二套运行状态机；run 的最终状态始终由服务端
 * 快照和 run gate 决定。
 */

/** 一次停止尝试的本地身份。 */

/**
 * 登记一次停止请求（同步，先于网络）。
 *
 * @returns 新的表：`{...records, [runId]: {attempt}}`
 */
export function recordStop(records, runId, attempt) {
    return {...(records ?? {}), [runId]: {attempt}};
}

/**
 * 撤回一次**已被证明未受理**的请求（只有 401/403 这类在 controller 之前就拒绝的结果）。
 *
 * <p>只有当表里仍是这次尝试时才删；旧回执不能删掉同一 run 上更晚的尝试，也不会碰别的 run。
 */
export function refuseStop(records, runId, attempt) {
    const current = (records ?? {})[runId];
    if (!current || current.attempt !== attempt) return records ?? {};
    const next = {...records};
    delete next[runId];
    return next;
}

/**
 * 权威快照说这些 run 已经结束时，回收**它们**的本地记录。
 *
 * <p>返回同一个对象表示什么也没变（调用方据此跳过 state 写入）。`STOPPING`/`WAITING` 都不算结束：
 * 停止还没确认，审批依然不能重开。
 */
export function releaseEnded(records, runs) {
    const source = records ?? {};
    const ended = new Set((Array.isArray(runs) ? runs : [])
        .filter(run => run && run.state === 'ENDED')
        .map(run => run.runId));
    const keys = Object.keys(source).filter(runId => ended.has(runId));
    if (keys.length === 0) return source;
    const next = {...source};
    for (const runId of keys) delete next[runId];
    return next;
}

/** 仍然受本地停止事实约束的 run（交给审批锁判断）。 */
export function lockedRuns(records) {
    return Object.keys(records ?? {});
}

/**
 * 这次失败是否**能证明请求没有被受理**。
 *
 * <p>正常停止在契约里一律 202（`stopped` / `already-ended` / `unconfirmed`），路由本身没有 409 分支；
 * 401/403 是认证/授权层在 controller 之前就拒绝的。除此之外——丢响应、5xx、408、无法归类的 4xx——
 * 都不能说明“这一轮没有在停”，保守做法是保留记录，等权威快照说它 `ENDED`。
 */
export function unacceptedStop(cause) {
    const status = cause && typeof cause === 'object' ? cause.status : undefined;
    return status === 401 || status === 403;
}
