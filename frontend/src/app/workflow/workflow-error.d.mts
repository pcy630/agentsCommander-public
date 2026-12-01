export interface WorkflowErrorLike {
    code?: string;
    reasonCode?: string | null;
    message?: string;
    retryable?: boolean;
}

export interface WorkflowErrorEvidence {
    /** Set only when the command layer actually retained the original record. */
    hasRetainedRecord?: boolean;
}

export function isKnownReason(reasonCode: string): boolean;
export function workflowErrorText(error: WorkflowErrorLike | null | undefined,
    evidence?: WorkflowErrorEvidence): string;
