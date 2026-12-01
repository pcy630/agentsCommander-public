import {WORKFLOW_SCHEMA} from './workflow-runtime-schema.mjs';
import validateRoot, {WORKFLOW_VALIDATOR_ROOTS} from './workflow-runtime-validators.mjs';

/**
 * Runtime adapter over the generated, Ajv-2020 standalone validator.
 *
 * <p>The schema and validator are generated together from the frozen candidate.4 inputs. Ajv owns the
 * 2020-12 semantics (including date-time/UUID formats and recursive refs); this module only maps a root
 * name and Ajv errors to the small API the workflow pages use. Unknown roots return invalid instead of
 * pretending the generic interpreter supports every schema.
 */
const ROOTS = new Set(WORKFLOW_VALIDATOR_ROOTS);
const defs = WORKFLOW_SCHEMA.$defs;

function error(path, message, keyword) {
    return {path, message, keyword};
}

function errorPath(instancePath) {
    if (!instancePath) return '$';
    if (instancePath === '/value') return '$';
    if (instancePath.startsWith('/value/')) return `$${instancePath.slice('/value'.length)}`;
    return `$${instancePath}`;
}

export function validateWorkflowSchema(name, value) {
    if (typeof name !== 'string' || !ROOTS.has(name) || !defs[name]) {
        return {ok: false, errors: [error('$', `unsupported schema root ${String(name)}`, 'schema')]};
    }
    const ok = validateRoot({name, value});
    if (ok) return {ok: true, errors: []};
    const errors = (validateRoot.errors ?? []).map(item => ({
        path: errorPath(item.instancePath),
        message: item.message ?? item.keyword,
        keyword: item.keyword,
    }));
    return {ok: false, errors};
}

export function isWorkflowSchemaValid(name, value) {
    return validateWorkflowSchema(name, value).ok;
}

/** Known SnapshotEntity kinds, derived from the frozen oneOf branches. */
export function workflowEntityKinds() {
    return new Set((defs.SnapshotEntity?.oneOf ?? [])
        .map(branch => branch?.properties?.kind?.const)
        .filter(kind => typeof kind === 'string'));
}

export function isKnownWorkflowEntityKind(kind) {
    return workflowEntityKinds().has(kind);
}
