/**
 * Test-only support for the FE-00 workflow contract fixtures.
 *
 * <p>This is the focused production version of the earlier prototype: strict AJV compilation with a
 * schema-identity cache, the HTTP answer classification that keeps transport parsing separate from business
 * acceptance, canonical decimal helpers and request/business counters. The prototype's scope guard and
 * frame-ordering helpers are deliberately not carried over: FE-00 does not use them, and they would be
 * dead demo code here.
 */

export class FixtureSchemaError extends Error {
    constructor(label, issues) {
        const first = issues[0];
        super(`${label} does not match its schema`
            + (first ? `: ${first.instancePath || '/'} ${first.message ?? first.keyword}` : ''));
        this.name = 'FixtureSchemaError';
        this.code = 'FIXTURE_SCHEMA_INVALID';
        this.label = label;
        this.issues = issues;
    }
}

/**
 * Compiles/runs JSON Schemas with strict AJV 2020. The cache is keyed by the label and the schema's
 * canonical shape, so reusing a diagnostic label for a changed schema cannot return a stale validator.
 */
export function createSchemaValidator({Ajv2020, addFormats}) {
    if (typeof Ajv2020 !== 'function') throw new TypeError('createSchemaValidator needs the Ajv2020 constructor');
    const ajv = new Ajv2020({strict: true, allErrors: true});
    if (typeof addFormats === 'function') addFormats(ajv);
    const compiled = new Map();

    function compile(schema, label = 'schema') {
        const key = `${label}\u0000${stableShape(schema)}`;
        if (compiled.has(key)) return compiled.get(key);
        const validate = ajv.compile(schema);
        compiled.set(key, validate);
        return validate;
    }

    function validate(schema, value, label = 'fixture') {
        const fn = compile(schema, label);
        const ok = fn(value);
        return {ok, issues: ok ? [] : issuesOf(fn.errors)};
    }

    function assertValid(schema, value, label = 'fixture') {
        const result = validate(schema, value, label);
        if (!result.ok) throw new FixtureSchemaError(label, result.issues);
        return value;
    }

    return {compile, validate, assertValid};
}

function issuesOf(errors) {
    return (errors ?? []).map(error => ({
        instancePath: error.instancePath ?? '',
        schemaPath: error.schemaPath ?? '',
        keyword: error.keyword ?? '',
        message: error.message,
    }));
}

function stableShape(value, seen = new Set()) {
    if (value === null || typeof value !== 'object') return JSON.stringify(value) ?? String(value);
    if (seen.has(value)) return '"[circular]"';
    seen.add(value);
    const shape = Array.isArray(value)
        ? `[${value.map(item => stableShape(item, seen)).join(',')}]`
        : `{${Object.keys(value).sort().map(key => `${JSON.stringify(key)}:${stableShape(value[key], seen)}`)
            .join(',')}}`;
    seen.delete(value);
    return shape;
}

/**
 * Reads one HTTP answer without deciding business acceptance from the status code.
 *
 * <p>A 2xx JSON body is not a successful operation merely because it parses. The caller must pass the
 * current operation's runtime validator (`validateSuccess`) and choose the success kind. A command receipt
 * additionally needs the complete original identity (`expectedReceipt`): hostId, projectId, workflowId,
 * commandId, commandType and payloadDigest. Missing identity, a missing/invalid field, or any mismatch stays
 * `unknown`; the returned receipt can never validate itself. Non-receipt success bodies must opt into
 * `successKind:'generic'` explicitly, so a receipt caller cannot accidentally omit the identity gate. A
 * generic 204/205 with `requiresBody:false` remains usable without a body; `requiresBody:true` is unknown.
 */
export async function readHttpAnswer(response, {
    noBodyStatuses = [204, 205],
    parse = JSON.parse,
    requiresBody = false,
    validateSuccess = null,
    successKind = null,
    expectedReceipt = null,
} = {}) {
    const status = Number(response.status);
    const ok = Boolean(response.ok);
    const text = await response.text();
    const empty = !text.trim();
    let kind;
    let value = null;
    if (empty) {
        kind = noBodyStatuses.includes(status) ? 'empty' : 'invalid';
    } else {
        try {
            value = parse(text);
            kind = 'json';
        } catch {
            kind = 'invalid';
        }
    }

    const bodyMissing = ok && kind === 'empty' && requiresBody;
    let successValidated = false;
    let successProblem = null;
    let identityField = null;
    if (ok && kind === 'json') {
        if (typeof validateSuccess !== 'function') {
            successProblem = 'unvalidated';
        } else {
            try {
                const result = validateSuccess(value);
                const valid = result === true || (result && typeof result === 'object' && result.ok === true);
                if (!valid) {
                    successProblem = 'schema';
                } else if (successKind === 'generic' && !expectedReceipt) {
                    successValidated = true;
                } else if (!expectedReceipt) {
                    // A receipt success must never be inferred from the response's own fields.
                    successProblem = 'identity-unverified';
                } else {
                    const identity = expectedIdentity(expectedReceipt);
                    if (!identity.ok) {
                        successProblem = 'identity-unverified';
                        identityField = identity.field;
                    } else {
                        const mismatch = ['hostId', 'projectId', 'workflowId', 'commandId',
                            'commandType', 'payloadDigest']
                            .find(field => value?.[field] !== identity.value[field]);
                        if (mismatch) {
                            successProblem = 'identity-mismatch';
                            identityField = mismatch;
                        } else {
                            successValidated = true;
                        }
                    }
                }
            } catch {
                successProblem = 'validator-error';
            }
        }
    }

    const usable = successValidated || (ok && kind === 'empty' && !requiresBody);
    const unknown = !usable;
    return {
        status,
        ok,
        kind,
        value,
        bodyReadable: ok && kind === 'json',
        bodyMissing,
        successValidated,
        successProblem,
        identityField,
        rejection: ok ? 'none' : 'unverified',
        unknown,
        committedUnknown: unknown,
    };
}

const UUID_PATTERN = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
const DIGEST_PATTERN = /^sha256:[0-9a-f]{64}$/;
const IDENTITY_FIELDS = ['hostId', 'projectId', 'workflowId', 'commandId', 'commandType', 'payloadDigest'];

/** Validates the caller's frozen identity; it is never filled in from the response. */
function expectedIdentity(value) {
    if (!value || typeof value !== 'object' || Array.isArray(value)) {
        return {ok: false, field: 'expectedReceipt'};
    }
    for (const field of IDENTITY_FIELDS) {
        const actual = value[field];
        if (typeof actual !== 'string' || actual.length === 0) return {ok: false, field};
        if ((field === 'hostId' || field === 'projectId' || field === 'workflowId'
            || field === 'commandId') && !UUID_PATTERN.test(actual)) return {ok: false, field};
        if (field === 'payloadDigest' && !DIGEST_PATTERN.test(actual)) return {ok: false, field};
    }
    return {ok: true, value};
}

/** The only value a caller may act on; corrupt/unvalidated 2xx, empty receipt and every non-2xx throw. */
export function requireSuccessValue(answer) {
    if (!answer || typeof answer !== 'object') throw new TypeError('an answer classification is required');
    if (answer.unknown) {
        const detail = answer.bodyMissing ? 'no body'
            : answer.successProblem ? `success ${answer.successProblem}`
                : answer.ok ? 'unreadable body' : `HTTP ${answer.status}`;
        const error = new Error(answer.ok
            ? `2xx answer is not a validated success (${detail}); the request may have committed but this `
                + 'answer cannot be used as a success receipt (INVALID_RESPONSE)'
            : `HTTP ${answer.status} does not prove rejection; the request may have committed (UNCONFIRMED)`);
        error.status = answer.status;
        error.code = answer.ok ? 'INVALID_RESPONSE' : 'UNCONFIRMED';
        error.successProblem = answer.successProblem ?? null;
        throw error;
    }
    if (answer.kind === 'json') return answer.value;
    if (answer.kind === 'empty') return null;
    throw new TypeError('unclassifiable answer');
}

const CANONICAL_DECIMAL = /^(0|[1-9][0-9]*)$/;

export function isCanonicalDecimal(value) {
    return typeof value === 'string' && CANONICAL_DECIMAL.test(value);
}

export function decimalValue(value, label = 'decimal') {
    if (typeof value === 'number') {
        const why = Number.isSafeInteger(value) ? 'a JSON number cannot prove the wire spelling'
            : 'a JSON number above 2^53 has already lost precision';
        throw new TypeError(`${label} must be a canonical decimal string: ${why}`);
    }
    if (!isCanonicalDecimal(value)) {
        throw new TypeError(`${label} must be a canonical decimal string: ${JSON.stringify(value)}`);
    }
    return BigInt(value);
}

export function compareDecimal(left, right) {
    const a = decimalValue(left, 'left sequence');
    const b = decimalValue(right, 'right sequence');
    return a === b ? 0 : a < b ? -1 : 1;
}

/**
 * `activeCount` is the complete authoritative workflow total. Before the workflow record is loaded the local
 * answer is `null` (unknown), never 0; a loaded workflow with 0 active tasks legitimately returns 0.
 */
export function activeCountOf(workflowRecord) {
    if (workflowRecord === null || workflowRecord === undefined) return null;
    const value = workflowRecord.activeCount;
    if (!Number.isSafeInteger(value) || value < 0) {
        throw new TypeError('activeCount must be a non-negative safe integer');
    }
    return value;
}

export class FixtureCountError extends Error {
    constructor(key, expected, actual) {
        super(`count mismatch for ${key}: expected ${JSON.stringify(expected)}, actual ${JSON.stringify(actual)}`);
        this.name = 'FixtureCountError';
        this.code = 'FIXTURE_COUNT_MISMATCH';
        this.key = key;
        this.expected = expected;
        this.actual = actual;
    }
}

/**
 * Transport requests and committed business facts are separate counters. A lost response replayed under the
 * same commandId must show `requests: 2, business: 1`; a corrupt/proxy response must not add a business fact.
 */
export function createCountLedger() {
    const requests = new Map();
    const business = new Map();
    const bump = (map, key) => map.set(key, (map.get(key) ?? 0) + 1);
    return {
        noteRequest(key) {
            bump(requests, key);
        },
        noteBusiness(key) {
            bump(business, key);
        },
        read(key) {
            return {requests: requests.get(key) ?? 0, business: business.get(key) ?? 0};
        },
        assertCounts(key, expected) {
            const actual = this.read(key);
            if (actual.requests !== expected.requests || actual.business !== expected.business) {
                throw new FixtureCountError(key, expected, actual);
            }
            return actual;
        },
    };
}
