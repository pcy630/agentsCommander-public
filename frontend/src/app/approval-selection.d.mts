export function approvalSelection(mode: string | null | undefined,
                                  supportedModes: string[] | null | undefined): {
    mode: string | null; modes: string[]; problem: string | null;
};

/**
 * Whether an already-frozen message may be re-sent under today's declaration: the stored
 * `body.execution.approvalMode` is validated, not the page's current picker.
 */
export declare function pendingApprovalRefusal(
    pendingMode: string | null | undefined,
    supportedModes: string[] | null | undefined,
): string | null;
