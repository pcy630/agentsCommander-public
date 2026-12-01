/**
 * Pure presentation helpers for the login card.
 *
 * <p>They live here, not in the component, so the one rule that cannot be left to the browser is testable
 * without a DOM: a six-digit TOTP is not a recovery code, so switching modes always clears the field.
 */

/**
 * @typedef {object} VerificationField
 * @property {number} maxLength
 * @property {'numeric'|'text'} inputMode
 * @property {string} autoComplete
 * @property {string} label
 * @property {string} ariaLabel
 */

const TOTP = {
    maxLength: 6,
    inputMode: 'numeric',
    label: 'TOTP 验证码',
};

const RECOVERY = {
    maxLength: 128,
    inputMode: 'text',
    label: '恢复码',
};

/**
 * The verification input's shape for the current mode: a 6-digit numeric field, or a 128-character
 * recovery string. Both are one-time credentials, so the autocomplete hint is the same.
 *
 * @param {boolean} recovery
 * @returns {VerificationField}
 */
export function verificationField(recovery) {
    const field = recovery ? RECOVERY : TOTP;
    return {
        maxLength: field.maxLength,
        inputMode: field.inputMode,
        autoComplete: 'one-time-code',
        label: field.label,
        ariaLabel: field.label,
    };
}

/**
 * @typedef {object} RecoverySwitch
 * @property {boolean} recovery
 * @property {string} code
 */

/**
 * The state after the recovery checkbox moves to `next`. The code is always dropped: what the user typed
 * as a TOTP can never be a valid recovery code (and vice versa), so carrying it over only guarantees a
 * failed submit with a field that looks filled in.
 *
 * @param {RecoverySwitch} state the current field state; read for symmetry with other reducers
 * @param {boolean} next
 * @returns {RecoverySwitch}
 */
export function toggleRecovery(state, next) {
    return {
        recovery: Boolean(next),
        code: '',
    };
}

/**
 * @param {boolean} busy
 * @returns {string}
 */
export function submitLabel(busy) {
    return busy ? '正在登录…' : '登录';
}
