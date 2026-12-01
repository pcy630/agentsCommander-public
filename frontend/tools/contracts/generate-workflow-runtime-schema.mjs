import {createHash} from 'node:crypto';
import {readFile, writeFile, mkdir, readdir} from 'node:fs/promises';
import {fileURLToPath} from 'node:url';
import {createRequire} from 'node:module';
import {dirname, join} from 'node:path';
import Ajv2020 from 'ajv/dist/2020.js';
import standaloneCode from 'ajv/dist/standalone/index.js';
import addFormats from 'ajv-formats';

/**
 * Emits the frozen workflow schema snapshot and a deterministic Ajv-compiled validator.
 *
 * <p>The OpenAPI document is the DTO source. The standalone event schema is also consumed semantically:
 * its WorkflowEvent shape and every $ref it uses must equal the OpenAPI graph. A divergence is an error,
 * not a digest-only update. The generated JS contains no Ajv runtime import and no eval/new Function, so
 * Vite can bundle it and a CSP without unsafe-eval can execute it.
 */
const openapiUrl = new URL('../../../contracts/openapi.yaml', import.meta.url);
const eventUrl = new URL('../../../contracts/events/workflow-v1.schema.json', import.meta.url);
const schemaOutput = new URL('../../src/api/workflow-runtime-schema.mjs', import.meta.url);
const schemaDeclaration = new URL('../../src/api/workflow-runtime-schema.d.mts', import.meta.url);
const validatorOutput = new URL('../../src/api/workflow-runtime-validators.mjs', import.meta.url);
const validatorDeclaration = new URL('../../src/api/workflow-runtime-validators.d.mts', import.meta.url);
const runtimeDir = new URL('../../src/api/runtime/', import.meta.url);
const formatsHelperOutput = new URL('ajv-formats-formats.mjs', runtimeDir);
const ucs2lengthHelperOutput = new URL('ucs2length.mjs', runtimeDir);
const vendorNoticesOutput = new URL('THIRD_PARTY_NOTICES.json', runtimeDir);
const expectedVendorVersions = new Map([['ajv', '8.20.0'], ['ajv-formats', '3.0.1']]);
const checkOnly = process.argv.includes('--check');
const roots = ['WorkflowCommandReceipt', 'SnapshotPage', 'EventPage', 'WorkflowEvent', 'SnapshotEntity',
    'WorkflowError', 'Command', 'NativeDecision', 'CatalogEntry',
    'ArtifactManifest', 'CandidateDiff', 'WorkflowQaAssignment'];

const sha256 = text => createHash('sha256').update(text).digest('hex');
const requireFromHere = createRequire(import.meta.url);
const formatsHelper = await readFile(requireFromHere.resolve('ajv-formats/dist/formats.js'), 'utf8');
const ucs2lengthHelper = await readFile(requireFromHere.resolve('ajv/dist/runtime/ucs2length.js'), 'utf8');

// Keep the pinned helper bodies inside ESM so Node, Vite dev and the production build
// resolve the same exports without a CommonJS loader or the upstream source map files.
function vendorModule(upstream, source, exported = 'exports') {
    const body = source.replace(/\r?\n\/\/# sourceMappingURL=[^\r\n]+\r?\n?$/, '');
    return `// Generated from ${upstream}. See THIRD_PARTY_NOTICES.json.
const exports = {};
${body}
export default ${exported};
`;
}
const formatsModule = vendorModule('ajv-formats/dist/formats.js', formatsHelper);
const ucs2lengthModule = vendorModule('ajv/dist/runtime/ucs2length.js', ucs2lengthHelper, 'exports.default');

/** Read the upstream LICENSE once for the vendored helper notice; never invent a copyright header. */
async function vendorPackageNotice(name) {
    const packageJsonPath = requireFromHere.resolve(`${name}/package.json`);
    const directory = dirname(packageJsonPath);
    const manifest = JSON.parse(await readFile(packageJsonPath, 'utf8'));
    const expected = expectedVendorVersions.get(name);
    if (!manifest.name || manifest.name !== name || manifest.version !== expected) {
        throw new Error(`VENDOR_VERSION_MISMATCH: expected ${name}@${expected}, got ${manifest.name}@${manifest.version}`);
    }
    const files = await readdir(directory);
    const licenseFile = files.filter(file => /^(?:licen[cs]e|copying)(?:\.(?:txt|md))?$/i.test(file)).sort()[0];
    if (!licenseFile) throw new Error(`VENDOR_LICENSE_MISSING: ${name}@${manifest.version}`);
    const licenseText = await readFile(join(directory, licenseFile), 'utf8');
    if (!licenseText.trim()) throw new Error(`VENDOR_LICENSE_EMPTY: ${name}@${manifest.version}`);
    return {name, version: manifest.version, licenseFile, licenseText};
}
const vendorNotices = {schemaVersion: 1, packages: []};
for (const name of [...expectedVendorVersions.keys()]) vendorNotices.packages.push(await vendorPackageNotice(name));
const vendorNoticesContent = `${JSON.stringify(vendorNotices, null, 2)}\n`;

function rewriteRefs(value) {
    if (Array.isArray(value)) return value.map(rewriteRefs);
    if (value === null || typeof value !== 'object') return value;
    return Object.fromEntries(Object.entries(value).map(([key, child]) => [
        key,
        key === '$ref' && typeof child === 'string'
            ? child.replaceAll('#/components/schemas/', '#/$defs/')
            : rewriteRefs(child),
    ]));
}

function stable(value) {
    return JSON.stringify(value);
}

// One read of each input. Nothing below mutates either parsed document.
const openapiText = await readFile(openapiUrl, 'utf8');
const eventText = await readFile(eventUrl, 'utf8');
const openapi = JSON.parse(openapiText);
const eventSchema = JSON.parse(eventText);
const defs = rewriteRefs(openapi.components.schemas);

if (!defs.WorkflowEvent || !eventSchema.$defs) {
    throw new Error('both OpenAPI WorkflowEvent and the standalone event schema must be present');
}
const standaloneEvent = {...eventSchema};
delete standaloneEvent.$defs;
delete standaloneEvent.$schema;
delete standaloneEvent.$id;
const eventBranch = rewriteRefs(standaloneEvent);
collectEventRefs(eventBranch, new Set(), '#/WorkflowEvent');
if (stable(eventBranch) !== stable(defs.WorkflowEvent)) {
    throw new Error('EVENT_SCHEMA_ROOT_DIVERGES: standalone event root differs from OpenAPI WorkflowEvent');
}

/**
 * Resolve every local $ref reachable from the standalone event root against the standalone document itself.
 * An OpenAPI fallback would make a deleted event dependency look valid while changing only the input digest.
 * Each reachable target is compared strictly to the corresponding OpenAPI node, then traversed for recursion.
 */
function collectEventRefs(node, visited, path) {
    if (Array.isArray(node)) {
        node.forEach((child, index) => collectEventRefs(child, visited, `${path}[${index}]`));
        return;
    }
    if (!node || typeof node !== 'object') return;
    if (Object.hasOwn(node, '$ref')) {
        const ref = node.$ref;
        if (typeof ref !== 'string' || !ref.startsWith('#/$defs/') || ref.endsWith('/')) {
            throw new Error(`EVENT_SCHEMA_REF_UNRESOLVED: ${path} -> ${String(ref)}`);
        }
        const encoded = ref.slice('#/$defs/'.length);
        if (encoded.includes('/')) {
            throw new Error(`EVENT_SCHEMA_REF_UNRESOLVED: ${path} -> ${ref}`);
        }
        const name = encoded.replaceAll('~1', '/').replaceAll('~0', '~');
        if (!Object.hasOwn(eventSchema.$defs, name)) {
            throw new Error(`EVENT_SCHEMA_DEF_MISSING: ${path} -> ${ref}`);
        }
        if (!Object.hasOwn(defs, name)) {
            throw new Error(`EVENT_SCHEMA_OPENAPI_DEF_MISSING: ${path} -> ${ref}`);
        }
        const own = rewriteRefs(eventSchema.$defs[name]);
        const expected = rewriteRefs(defs[name]);
        if (stable(own) !== stable(expected)) {
            throw new Error(`EVENT_SCHEMA_DEF_DIVERGES: ${name}`);
        }
        if (!visited.has(name)) {
            visited.add(name);
            collectEventRefs(eventSchema.$defs[name], visited, `#/$defs/${name}`);
        }
    }
    for (const [key, child] of Object.entries(node)) {
        if (key !== '$defs') collectEventRefs(child, visited, `${path}.${key}`);
    }
}
for (const [name, value] of Object.entries(rewriteRefs(eventSchema.$defs))) {
    if (!defs[name] || stable(value) !== stable(defs[name])) {
        throw new Error(`EVENT_SCHEMA_DEF_DIVERGES: ${name}`);
    }
}
// Consume the standalone event branch explicitly; the equality gate above makes this a semantic source.
defs.WorkflowEvent = eventBranch;
for (const root of roots) {
    if (!defs[root]) throw new Error(`missing generated validator root ${root}`);
}

const snapshot = {$defs: defs};
const body = stable(snapshot);
const digest = sha256(body);
const inputDigest = sha256(JSON.stringify([sha256(openapiText), sha256(eventText)]));
const schemaContent = `// Generated from candidate.4 OpenAPI + workflow event schema. Do not edit.
// Schema SHA-256: ${digest}
// OpenAPI SHA-256: ${sha256(openapiText)}
// Workflow event SHA-256: ${sha256(eventText)}
// Input pair SHA-256: ${inputDigest}
export const WORKFLOW_SCHEMA_SHA256 = ${JSON.stringify(digest)};
export const WORKFLOW_SCHEMA_INPUT_SHA256 = ${JSON.stringify(inputDigest)};
export const WORKFLOW_SCHEMA = ${body};
`;
const schemaDecl = `export const WORKFLOW_SCHEMA_SHA256: string;
export const WORKFLOW_SCHEMA_INPUT_SHA256: string;
export const WORKFLOW_SCHEMA: Record<string, unknown>;
`;

const ajv = new Ajv2020({
    strict: true,
    allErrors: true,
    validateFormats: true,
    code: {source: true, esm: true, lines: true},
});
addFormats(ajv);
const dispatchSchema = {
    $id: 'urn:workflow:runtime-roots',
    $defs: defs,
    oneOf: roots.map(name => ({
        type: 'object',
        required: ['name', 'value'],
        properties: {name: {const: name}, value: {$ref: `#/$defs/${name}`}},
    })),
};
const validate = ajv.compile(dispatchSchema);
const compiled = standaloneCode(ajv, validate);
const requires = [...new Set([...compiled.matchAll(/require\(["']([^"']+)["']\)/g)]
    .map(match => match[1]))];
const allowedRequires = new Set(['ajv-formats/dist/formats', 'ajv/dist/runtime/ucs2length']);
for (const dependency of requires) {
    if (!allowedRequires.has(dependency)) {
        throw new Error(`UNEXPECTED_RUNTIME_REQUIRE: ${dependency}`);
    }
}
const compiledEsm = compiled
    .replace('require("ajv-formats/dist/formats").fullFormats', 'ajvFormats.fullFormats')
    .replace('require("ajv/dist/runtime/ucs2length").default', 'ucs2length');
if (/require\(/.test(compiledEsm)) throw new Error('COMPILED_VALIDATOR_STILL_REQUIRES_CJS');
const validatorContent = `// Generated from candidate.4 OpenAPI + workflow event schema. Do not edit.
// Ajv 8.20.0 + ajv-formats 3.0.1, standalone ESM; no dynamic code evaluation.
import ajvFormats from './runtime/ajv-formats-formats.mjs';
import ucs2length from './runtime/ucs2length.mjs';
${compiledEsm}
export const WORKFLOW_VALIDATOR_ROOTS = ${JSON.stringify(roots)};
`;
const validatorDecl = `export const WORKFLOW_VALIDATOR_ROOTS: string[];
declare const validate: ((input: {name: string; value: unknown}) => boolean) & {
    errors?: Array<{instancePath: string; schemaPath: string; keyword: string; message?: string}> | null;
};
export default validate;
`;

const outputs = [
    [schemaOutput, schemaContent, 'src/api/workflow-runtime-schema.mjs'],
    [schemaDeclaration, schemaDecl, 'src/api/workflow-runtime-schema.d.mts'],
    [validatorOutput, validatorContent, 'src/api/workflow-runtime-validators.mjs'],
    [validatorDeclaration, validatorDecl, 'src/api/workflow-runtime-validators.d.mts'],
    [formatsHelperOutput, formatsModule, 'src/api/runtime/ajv-formats-formats.mjs'],
    [ucs2lengthHelperOutput, ucs2lengthModule, 'src/api/runtime/ucs2length.mjs'],
    [vendorNoticesOutput, vendorNoticesContent, 'src/api/runtime/THIRD_PARTY_NOTICES.json'],
];
if (checkOnly) {
    const drift = [];
    for (const [path, expected, label] of outputs) {
        let actual = null;
        try { actual = await readFile(path, 'utf8'); } catch { /* missing is drift */ }
        if (actual !== expected) drift.push(label);
    }
    if (drift.length > 0) {
        console.error(`CHECK_FAILED: ${drift.join(', ')}`);
        process.exitCode = 1;
    } else {
        console.log(JSON.stringify({check: 'PASS', digest, inputDigest, roots: roots.length,
            validatorBytes: validatorContent.length}, null, 2));
    }
} else {
    await mkdir(runtimeDir, {recursive: true});
    for (const [path, content] of outputs) await writeFile(path, content, 'utf8');
    console.log(JSON.stringify({digest, inputDigest, roots: roots.length, defs: Object.keys(defs).length,
        validatorBytes: validatorContent.length, openapi: sha256(openapiText), event: sha256(eventText)},
    null, 2));
}
