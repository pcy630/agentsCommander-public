/** The shape of the verification input for the current login mode. */
export interface VerificationField {
    maxLength: number;
    inputMode: 'numeric' | 'text';
    autoComplete: string;
    label: string;
    ariaLabel: string;
}

/** The two fields the recovery checkbox owns. */
export interface RecoverySwitch {
    recovery: boolean;
    code: string;
}

/**
 * The verification input's attributes: 6 numeric digits for TOTP, 128 free characters for a recovery code.
 */
export declare function verificationField(recovery: boolean): VerificationField;

/** The state after the checkbox moves to `next`; the code is always cleared. */
export declare function toggleRecovery(state: RecoverySwitch, next: boolean): RecoverySwitch;

/** The submit button's text, which says what is happening while a login is in flight. */
export declare function submitLabel(busy: boolean): string;
