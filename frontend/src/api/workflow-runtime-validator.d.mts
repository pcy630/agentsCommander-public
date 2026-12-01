export interface WorkflowSchemaError {
    path: string;
    message: string;
    keyword: string;
}

export function validateWorkflowSchema(name: string, value: unknown):
    {ok: boolean; errors: WorkflowSchemaError[]};
export function isWorkflowSchemaValid(name: string, value: unknown): boolean;
export function workflowEntityKinds(): Set<string>;
export function isKnownWorkflowEntityKind(kind: unknown): boolean;
