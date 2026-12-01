export const WORKFLOW_VALIDATOR_ROOTS: string[];
declare const validate: ((input: {name: string; value: unknown}) => boolean) & {
    errors?: Array<{instancePath: string; schemaPath: string; keyword: string; message?: string}> | null;
};
export default validate;
