/** The frozen execution of one message, reduced to exactly the fields that may be sent. */
export interface ExecutionRequestInput {
    requestedModelId?: string | null;
    approvalMode?: string | null;
    /** A provider may name its default effort with the empty string: that is a value, not an absence. */
    thoughtLevel?: string | null;
    selectionRevision?: number | null;
}

export interface ExecutionRequestFields {
    requestedModelId?: string;
    approvalMode?: string;
    thoughtLevel?: string;
    selectionRevision?: number;
}

/**
 * `thoughtLevel: ''` stays `''`; `null`/`undefined` are the absence of the key; a model id and an approval
 * mode are never empty, so `''` there means "nothing chosen" and is dropped.
 */
export declare function executionRequestFields(
    execution: ExecutionRequestInput | null | undefined,
): ExecutionRequestFields;
