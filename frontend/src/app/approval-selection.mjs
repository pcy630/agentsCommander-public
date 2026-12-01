/**
 * Which product approval mode a message will carry, and whether that choice is still legitimate.
 *
 * <p>A provider declares the modes it accepts (`supportedApprovalModes`). The console may only offer
 * what that declaration names: an empty or missing list means "nothing was declared", not "everything
 * is supported", so it is never padded with the three historical modes. Sending a mode nobody declared
 * would freeze a capability the deployment never claimed.
 *
 * <p>An existing choice is never rewritten silently. A restored message, a conversation drafted before
 * the provider changed, or a mode declared only by the previous deployment keeps its stored value and is
 * refused with a reason instead of being re-sent under a different policy.
 *
 * <p>`null` is "the CLI's own default", which is the absence of a choice rather than a mode. It is not
 * an extra verified capability and it is never turned into `full-access`; the one exception is a
 * declaration whose single entry is `full-access`, where selecting it is the only explicit choice
 * available (the container deployment this console already supported).
 */

/** Keep the declared entries only: non-empty strings, first occurrence wins, order preserved. */
function declaredModes(list) {
    if (!Array.isArray(list)) return [];
    const seen = new Set();
    const modes = [];
    for (const item of list) {
        if (typeof item !== 'string' || item.length === 0 || seen.has(item)) continue;
        seen.add(item);
        modes.push(item);
    }
    return modes;
}

/** The refused-choice sentence: a declared list names what to pick, an empty one says nothing was declared. */
function refusal(selected, modes) {
    if (modes.length === 0) {
        return `当前部署没有声明任何审批模式，因此不支持「${selected}」；这条旧选择不能原样提交，请先检查部署配置。`;
    }
    return '当前部署不支持这个审批模式；请明确选择支持的模式后重新发送。';
}

/**
 * @param mode the mode this message already carries, or null/'' for the native default
 * @param supportedModes exactly what the provider declared, in its own order
 * @returns `{mode, modes, problem}` — `modes` is what the picker may offer, `problem` blocks the send
 */
export function approvalSelection(mode, supportedModes) {
    const modes = declaredModes(supportedModes);
    const selected = mode || (modes.length === 1 && modes[0] === 'full-access' ? modes[0] : null);
    const unsupported = selected !== null && !modes.includes(selected);
    return {mode: selected, modes, problem: unsupported ? refusal(selected, modes) : null};
}

/**
 * Whether a message that was already frozen may still be sent again under today's declaration.
 *
 * <p>A retry re-sends the stored body, so the authority is the <em>frozen</em> approval mode, not whatever
 * this page happens to have in its picker: after a reload the picker is empty and says nothing about the
 * request that is waiting. The check runs for every declaration, not only the single-`full-access`
 * deployment — a narrowed or empty list is exactly the case where the old explicit value may be gone.
 *
 * <p>`null` is "the CLI's own default" (no mode was chosen), so it is not a mode to validate — except in
 * a deployment that declares only `full-access`, where sending an explicit mode is the existing rule, so a
 * frozen request without one is refused rather than upgraded.
 *
 * @param pendingMode `pending.body.execution.approvalMode` exactly as it was frozen
 * @param supportedModes the provider's declaration today
 * @returns a user-readable refusal, or null when the frozen request may be re-sent unchanged
 */
export function pendingApprovalRefusal(pendingMode, supportedModes) {
    const modes = declaredModes(supportedModes);
    const frozen = typeof pendingMode === 'string' && pendingMode.length > 0 ? pendingMode : null;
    if (frozen === null) {
        return modes.length === 1 && modes[0] === 'full-access'
            ? '原消息没有记录审批模式，而当前部署只支持完全访问；请放弃原消息并明确选择后重新发送。'
            : null;
    }
    if (modes.includes(frozen)) return null;
    const detail = modes.length === 0
        ? '当前部署没有声明任何审批模式'
        : '当前部署已声明的模式里没有它';
    return `原消息的审批模式不受当前部署支持（冻结值：「${frozen}」；${detail}）；`
        + '请放弃原消息并明确选择支持的模式后重新发送。';
}
