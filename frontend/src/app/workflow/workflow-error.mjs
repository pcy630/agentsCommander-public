/**
 * First-layer wording for a workflow error.
 *
 * <p>candidate.3 ACCEPTANCE-SEMANTICS: no submit endpoint/status/reasonCode combination proves the command
 * was not committed. This formatter therefore only states the cause and asks the reader to check the
 * original record; it has no "not accepted" branch. Retained-record wording is only used when the command
 * layer explicitly confirms it with `hasRetainedRecord`.
 *
 * <p>Unrecognized reasonCodes keep the server's own token as text; they never become success or a blind
 * retry instruction.
 */

// Null-prototype map: `KNOWN['toString']` cannot inherit Object.prototype members.
const KNOWN = Object.freeze(Object.assign(Object.create(null), {
    INVALID_REQUEST: '请求格式、参数或不支持的版本无效。',
    UNAUTHENTICATED: '当前请求无法认证。',
    FORBIDDEN: '当前身份没有执行该操作的权限。',
    NOT_FOUND: '当前作用域没有可见的对象或记录。',
    COMMAND_KEY_CONFLICT: '同一提交标识对应了不同内容。',
    VERSION_CONFLICT: '对象版本已变化。',
    STALE_BINDING: '当前执行绑定已变化。',
    STALE_CONTRACT: '任务契约已变化。',
    STATE_CONFLICT: '当前实体状态与操作条件不符。',
    DELIVERY_UNKNOWN: '投递结果尚未核实。',
    STOP_UNCONFIRMED: '停止尚未确认，资源可能仍被占用。',
    CAPABILITY_UNVERIFIED: '当前组合尚未完成能力核验。',
    QUEUE_FULL: '当前队列容量不足。',
    CURSOR_EXPIRED: '读取水位已过期，需要重新获取快照。',
    CANDIDATE_EXPIRED: '固定候选已过期，不能继续读取该 revision。',
    PAGE_ENTITY_TOO_LARGE: '单个实体无法装入完整的一页。',
    STORAGE_UNAVAILABLE: '持久化或读取暂时不可用。',
}));

export function isKnownReason(reasonCode) {
    return typeof reasonCode === 'string' && Object.hasOwn(KNOWN, reasonCode);
}

/**
 * @param {object|null|undefined} error
 * @param {{hasRetainedRecord?: boolean}} [evidence]
 * @returns {string} always a plain string
 */
export function workflowErrorText(error, {hasRetainedRecord = false} = {}) {
    if (!error || typeof error !== 'object') {
        return `当前版本无法判断这次操作的结果。${recordGuidance(hasRetainedRecord)}`;
    }
    const reason = typeof error.reasonCode === 'string' && error.reasonCode.length > 0
        ? error.reasonCode : '';
    const fact = isKnownReason(reason)
        ? KNOWN[reason]
        : `当前版本无法识别该原因：${reason || (typeof error.code === 'string' && error.code
            ? error.code : '原因未识别')}。`;
    return `${fact}${recordGuidance(hasRetainedRecord)}`;
}

function recordGuidance(hasRetainedRecord) {
    return hasRetainedRecord ? '已保留原记录，请核对。' : '请按原记录核对。';
}
