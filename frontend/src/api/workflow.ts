import type {components} from './generated/contracts';
import {HttpError, request} from './http-client.mjs';
import {
    isKnownWorkflowEntityKind,
    isWorkflowSchemaValid,
} from './workflow-runtime-validator.mjs';

/**
 * The workflow M1 read/write surface.
 *
 * <p>The generated contract is the only DTO source here. Every success body is checked again at runtime:
 * a readable 2xx is not acceptance by itself, and a command receipt must match the original scope, key,
 * type and canonical payload digest before it can be called persisted. Non-2xx and unreadable/mismatched
 * 2xx are always an unknown outcome, never a proof that the command was not committed.
 */
type S = components['schemas'];

export type WorkflowScope = {
    hostId: string;
    projectId: string;
    workflowId: string;
};

export type WorkflowReadiness = {
    hostId: S['Readiness']['hostId'];
    capabilities: Array<Pick<S['Capability'], 'name' | 'featureEnabled' | 'available' | 'qualification'>>;
};
export type WorkflowCommand = S['Command'];
export type WorkflowCommandReceipt = S['WorkflowCommandReceipt'];
export type WorkflowSnapshotPage = S['SnapshotPage'];
export type WorkflowEventPage = S['EventPage'];
export type WorkflowCommandType = WorkflowCommand['type'];

export type WorkflowCommandExpectation = {
    hostId: string;
    projectId: string;
    workflowId: string;
    commandId: string;
    commandType: WorkflowCommandType;
    payloadDigest: string;
};

export type WorkflowEventQuery = {
    afterSeq?: string;
    cursor?: string;
    limit?: number;
};

export type WorkflowSnapshotOptions = {
    cursor?: string;
    limit?: number;
    signal?: AbortSignal;
};

export type WorkflowReceiptOptions = {
    signal?: AbortSignal;
};

export type WorkflowReadOperation = 'receipt' | 'snapshot' | 'events';

const SEQ_MAX = 9223372036854775807n;
const SEQ_PATTERN = /^(0|[1-9][0-9]*)$/;
const UUID_PATTERN = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;

export async function readWorkflowReadiness(signal?: AbortSignal): Promise<WorkflowReadiness> {
    const payload = await request<unknown>('/api/workflow-capabilities', undefined, undefined, signal);
    if (!isRecord(payload) || payload.schemaVersion !== 1 || typeof payload.hostId !== 'string'
        || !UUID_PATTERN.test(payload.hostId) || !Array.isArray(payload.supportedProtocolVersions)
        || !payload.supportedProtocolVersions.includes(1) || !isReadinessCapabilityList(payload.capabilities)) {
        throw new HttpError(200, 'INVALID_RESPONSE');
    }
    return {hostId: payload.hostId, capabilities: payload.capabilities};
}

function isReadinessCapabilityList(value: unknown): value is WorkflowReadiness['capabilities'] {
    if (!Array.isArray(value)) return false;
    const names = new Set<string>();
    for (const cap of value) {
        if (!isRecord(cap) || typeof cap.name !== 'string' || names.has(cap.name)
            || typeof cap.featureEnabled !== 'boolean' || typeof cap.available !== 'boolean'
            || typeof cap.qualification !== 'string'
            || !['VERIFIED', 'UNVERIFIED', 'FAILED', 'NOT_APPLICABLE'].includes(cap.qualification)) return false;
        names.add(cap.name);
    }
    return true;
}

/** The contract's canonical Seq: decimal text, no sign/leading zero, at most Long.MAX_VALUE. */
export function isWorkflowSeq(value: unknown): value is string {
    if (typeof value !== 'string' || !SEQ_PATTERN.test(value) || value.length > 19) return false;
    try {
        return BigInt(value) <= SEQ_MAX;
    } catch {
        return false;
    }
}

function isRecord(value: unknown): value is Record<string, unknown> {
    return value !== null && typeof value === 'object' && !Array.isArray(value);
}

function isNonEmptyString(value: unknown): value is string {
    return typeof value === 'string' && value.length > 0;
}

function isNullableString(value: unknown): value is string | null {
    return value === null || typeof value === 'string';
}

/** Finds a property descriptor without invoking an inherited getter. */
function propertyDescriptor(value: object, key: string): PropertyDescriptor | undefined {
    let current: object | null = value;
    while (current) {
        const descriptor = Object.getOwnPropertyDescriptor(current, key);
        if (descriptor) return descriptor;
        current = Object.getPrototypeOf(current);
    }
    return undefined;
}

/** `toJSON` is not part of the JSON data model; inspect it without executing a getter. */
function rejectToJson(value: object, path: string): void {
    const descriptor = propertyDescriptor(value, 'toJSON');
    if (!descriptor) return;
    if (descriptor.get || descriptor.set) {
        throw new CanonicalJsonError('accessor properties are not JSON data', path);
    }
    if (typeof descriptor.value === 'function') {
        throw new CanonicalJsonError('toJSON objects are not part of the JSON data model', path);
    }
}

export class CanonicalJsonError extends Error {
    readonly code = 'INVALID_CANONICAL_JSON';
    readonly path: string;
    constructor(message: string, path = '$') {
        super(`${message} at ${path}`);
        this.name = 'CanonicalJsonError';
        this.path = path;
    }
}

function assertValidUnicode(text: string, path: string): void {
    for (let index = 0; index < text.length; index += 1) {
        const unit = text.charCodeAt(index);
        if (unit >= 0xD800 && unit <= 0xDBFF) {
            const next = text.charCodeAt(index + 1);
            if (!(next >= 0xDC00 && next <= 0xDFFF)) {
                throw new CanonicalJsonError('lone high surrogate', `${path}[${index}]`);
            }
            index += 1;
        } else if (unit >= 0xDC00 && unit <= 0xDFFF) {
            throw new CanonicalJsonError('lone low surrogate', `${path}[${index}]`);
        }
    }
}

function canonicalValue(value: unknown, path: string, ancestors: Set<object>): string {
    if (value === null) return 'null';
    switch (typeof value) {
        case 'boolean': return value ? 'true' : 'false';
        case 'string':
            assertValidUnicode(value, path);
            return JSON.stringify(value);
        case 'number':
            if (!Number.isFinite(value)) {
                throw new CanonicalJsonError('non-finite number is not JSON', path);
            }
            // JSON.stringify uses the ECMAScript number formatting RFC 8785 §3.2.2.3 requires and
            // serializes -0 as 0. The finite check above prevents NaN/Infinity from becoming null.
            return JSON.stringify(value);
        case 'object': {
            if (ancestors.has(value)) throw new CanonicalJsonError('circular reference', path);
            rejectToJson(value as object, path);
            if (Array.isArray(value)) {
                ancestors.add(value);
                const parts: string[] = [];
                for (let index = 0; index < value.length; index += 1) {
                    if (!Object.hasOwn(value, index)) {
                        throw new CanonicalJsonError('sparse array is not JSON data', `${path}[${index}]`);
                    }
                    const descriptor = Object.getOwnPropertyDescriptor(value, String(index));
                    if (descriptor && (descriptor.get || descriptor.set)) {
                        throw new CanonicalJsonError('accessor properties are not JSON data', `${path}[${index}]`);
                    }
                    parts.push(canonicalValue(value[index], `${path}[${index}]`, ancestors));
                }
                ancestors.delete(value);
                return `[${parts.join(',')}]`;
            }
            const prototype = Object.getPrototypeOf(value);
            if (prototype !== Object.prototype && prototype !== null) {
                throw new CanonicalJsonError('non-plain object is not JSON data', path);
            }
            if (Object.getOwnPropertySymbols(value).length > 0) {
                throw new CanonicalJsonError('symbol properties are not JSON data', path);
            }
            ancestors.add(value);
            const object = value as Record<string, unknown>;
            // RFC 8785 §3.2.2.2: UTF-16 code-unit order, no Unicode normalization.
            const keys = Object.keys(object).sort();
            const parts: string[] = [];
            for (const key of keys) {
                assertValidUnicode(key, `${path}.<key>`);
                const descriptor = Object.getOwnPropertyDescriptor(object, key);
                if (descriptor && (descriptor.get || descriptor.set)) {
                    throw new CanonicalJsonError('accessor properties are not JSON data', `${path}.${key}`);
                }
                const child = object[key];
                if (child === undefined) {
                    throw new CanonicalJsonError('undefined value is not JSON data', `${path}.${key}`);
                }
                parts.push(`${JSON.stringify(key)}:${canonicalValue(child, `${path}.${key}`, ancestors)}`);
            }
            ancestors.delete(value);
            return `{${parts.join(',')}}`;
        }
        default:
            throw new CanonicalJsonError(`${typeof value} is not JSON data`, path);
    }
}

/**
 * Captures a pure JSON tree once, rejecting accessors instead of reading a getter twice. The copied tree is
 * what the digest and the POST body must share; the caller's object is never read again after this returns.
 */
export function materializeWorkflowJson(value: unknown): unknown {
    return materializeValue(value, '$', new Set());
}

function materializeValue(value: unknown, path: string, ancestors: Set<object>): unknown {
    if (value === null) return null;
    if (typeof value !== 'object') {
        if (typeof value === 'number' && !Number.isFinite(value)) {
            throw new CanonicalJsonError('non-finite number is not JSON', path);
        }
        if (typeof value === 'string') assertValidUnicode(value, path);
        if (typeof value === 'number' || typeof value === 'string' || typeof value === 'boolean') return value;
        throw new CanonicalJsonError(`${typeof value} is not JSON data`, path);
    }
    if (ancestors.has(value)) throw new CanonicalJsonError('circular reference', path);
    rejectToJson(value as object, path);
    if (Array.isArray(value)) {
        ancestors.add(value);
        const copy: unknown[] = [];
        for (let index = 0; index < value.length; index += 1) {
            if (!Object.hasOwn(value, index)) {
                throw new CanonicalJsonError('sparse array is not JSON data', `${path}[${index}]`);
            }
            const descriptor = Object.getOwnPropertyDescriptor(value, String(index));
            if (descriptor && (descriptor.get || descriptor.set)) {
                throw new CanonicalJsonError('accessor properties are not JSON data', `${path}[${index}]`);
            }
            copy.push(materializeValue(value[index], `${path}[${index}]`, ancestors));
        }
        ancestors.delete(value);
        return copy;
    }
    const prototype = Object.getPrototypeOf(value);
    if (prototype !== Object.prototype && prototype !== null) {
        throw new CanonicalJsonError('non-plain object is not JSON data', path);
    }
    if (Object.getOwnPropertySymbols(value).length > 0) {
        throw new CanonicalJsonError('symbol properties are not JSON data', path);
    }
    ancestors.add(value);
    const object = value as Record<string, unknown>;
    const copy: Record<string, unknown> = {};
    for (const key of Object.keys(object).sort()) {
        assertValidUnicode(key, `${path}.<key>`);
        const descriptor = Object.getOwnPropertyDescriptor(object, key);
        if (descriptor && (descriptor.get || descriptor.set)) {
            throw new CanonicalJsonError('accessor properties are not JSON data', `${path}.${key}`);
        }
        const child = object[key];
        if (child === undefined) {
            throw new CanonicalJsonError('undefined value is not JSON data', `${path}.${key}`);
        }
        copy[key] = materializeValue(child, `${path}.${key}`, ancestors);
    }
    ancestors.delete(value);
    return copy;
}

/**
 * RFC 8785 JSON Canonicalization Scheme (JCS) for the command body.
 *
 * <p>Object keys are sorted by UTF-16 code units (recursively), arrays keep order, strings keep their
 * Unicode scalar sequence (no normalization), numbers use ECMAScript JSON formatting with -0 -> 0, and the
 * invalid JSON data model values (lone surrogates in keys/values, NaN/Infinity, undefined, functions,
 * symbols, BigInt, holes, non-plain objects, toJSON, cycles) are rejected. Rejecting rather than running a
 * JSON roundtrip first is deliberate: a roundtrip would turn NaN/Infinity into null and make the digest
 * differ from the actual POST body.
 */
export function canonicalWorkflowJson(value: unknown): string {
    return canonicalValue(value, '$', new Set());
}

/**
 * A dependency-free synchronous SHA-256 over UTF-8 text. The async Web Crypto path is preferred for
 * submission; this exists only so loading a frozen record can prove that its stored bodyDigest still
 * describes its stored body without turning a synchronous store read into an async controller method.
 */
const SHA256_K = new Uint32Array([
    0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
    0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
    0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
    0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
    0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
    0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
    0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
    0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2,
]);

function rotateRight(value: number, amount: number): number {
    return (value >>> amount) | (value << (32 - amount));
}

export function sha256Hex(input: string | Uint8Array): string {
    const bytes = typeof input === 'string' ? new TextEncoder().encode(input) : input;
    const padded = new Uint8Array(Math.ceil((bytes.length + 9) / 64) * 64);
    padded.set(bytes);
    padded[bytes.length] = 0x80;
    const view = new DataView(padded.buffer);
    const bitLength = bytes.length * 8;
    view.setUint32(padded.length - 8, Math.floor(bitLength / 0x100000000));
    view.setUint32(padded.length - 4, bitLength >>> 0);
    let h0 = 0x6a09e667; let h1 = 0xbb67ae85; let h2 = 0x3c6ef372; let h3 = 0xa54ff53a;
    let h4 = 0x510e527f; let h5 = 0x9b05688c; let h6 = 0x1f83d9ab; let h7 = 0x5be0cd19;
    const w = new Uint32Array(64);
    for (let offset = 0; offset < padded.length; offset += 64) {
        for (let index = 0; index < 16; index += 1) w[index] = view.getUint32(offset + index * 4);
        for (let index = 16; index < 64; index += 1) {
            const s0 = rotateRight(w[index - 15], 7) ^ rotateRight(w[index - 15], 18) ^ (w[index - 15] >>> 3);
            const s1 = rotateRight(w[index - 2], 17) ^ rotateRight(w[index - 2], 19) ^ (w[index - 2] >>> 10);
            w[index] = (w[index - 16] + s0 + w[index - 7] + s1) >>> 0;
        }
        let a = h0; let b = h1; let c = h2; let d = h3;
        let e = h4; let f = h5; let g = h6; let h = h7;
        for (let index = 0; index < 64; index += 1) {
            const s1 = rotateRight(e, 6) ^ rotateRight(e, 11) ^ rotateRight(e, 25);
            const ch = (e & f) ^ (~e & g);
            const temp1 = (h + s1 + ch + SHA256_K[index] + w[index]) >>> 0;
            const s0 = rotateRight(a, 2) ^ rotateRight(a, 13) ^ rotateRight(a, 22);
            const maj = (a & b) ^ (a & c) ^ (b & c);
            const temp2 = (s0 + maj) >>> 0;
            h = g; g = f; f = e; e = (d + temp1) >>> 0;
            d = c; c = b; b = a; a = (temp1 + temp2) >>> 0;
        }
        h0 = (h0 + a) >>> 0; h1 = (h1 + b) >>> 0; h2 = (h2 + c) >>> 0; h3 = (h3 + d) >>> 0;
        h4 = (h4 + e) >>> 0; h5 = (h5 + f) >>> 0; h6 = (h6 + g) >>> 0; h7 = (h7 + h) >>> 0;
    }
    return [h0, h1, h2, h3, h4, h5, h6, h7]
        .map(value => value.toString(16).padStart(8, '0')).join('');
}

/** Synchronous counterpart of {@link workflowCommandDigest} for validating a persisted frozen body. */
export function workflowCommandDigestSync(command: WorkflowCommand): string {
    return `sha256:${sha256Hex(canonicalWorkflowJson(command))}`;
}

/**
 * Computes the receipt's payloadDigest over RFC 8785 canonical command JSON.
 *
 * <p>The frozen .4 contract uses RFC 8785 + SHA-256. {@link canonicalWorkflowJson} reproduces the
 * published create example. The Java/server canonicalizer has not been exercised over real HTTP; that is an
 * interoperability gate, not permission for either side to choose a different algorithm.
 */
export async function workflowCommandDigest(command: WorkflowCommand): Promise<string> {
    const subtle = globalThis.crypto?.subtle;
    if (!subtle) throw new Error('SHA-256 is unavailable (CANONICAL_DIGEST_UNAVAILABLE)');
    const bytes = new TextEncoder().encode(canonicalWorkflowJson(command));
    const digest = await subtle.digest('SHA-256', bytes);
    const hex = [...new Uint8Array(digest)].map(byte => byte.toString(16).padStart(2, '0')).join('');
    return `sha256:${hex}`;
}

export class WorkflowCommandUnknownError extends Error {
    readonly code = 'WORKFLOW_OUTCOME_UNKNOWN';
    readonly unknown = true;
    readonly status: number | null;
    readonly reasonCode: string | null;
    readonly details: Record<string, unknown> | null;
    readonly invalidResponse: boolean;

    constructor(message: string, options: {
        status?: number | null;
        reasonCode?: string | null;
        details?: Record<string, unknown> | null;
        invalidResponse?: boolean;
        cause?: unknown;
    } = {}) {
        super(message, options.cause === undefined ? undefined : {cause: options.cause});
        this.name = 'WorkflowCommandUnknownError';
        this.status = options.status ?? null;
        this.reasonCode = options.reasonCode ?? null;
        this.details = options.details ?? null;
        this.invalidResponse = options.invalidResponse === true;
    }
}

export class WorkflowReadError extends Error {
    readonly unknown = true;
    readonly status: number | null;
    readonly reasonCode: string | null;
    readonly details: Record<string, unknown> | null;
    readonly invalidResponse: boolean;
    readonly operation: WorkflowReadOperation | null;
    readonly trustedWorkflowError: boolean;

    constructor(message: string, options: {
        status?: number | null;
        reasonCode?: string | null;
        details?: Record<string, unknown> | null;
        invalidResponse?: boolean;
        operation?: WorkflowReadOperation | null;
        trustedWorkflowError?: boolean;
        cause?: unknown;
    } = {}) {
        super(message, options.cause === undefined ? undefined : {cause: options.cause});
        this.name = 'WorkflowReadError';
        this.status = options.status ?? null;
        this.reasonCode = options.reasonCode ?? null;
        this.details = options.details ?? null;
        this.invalidResponse = options.invalidResponse === true;
        this.operation = options.operation ?? null;
        this.trustedWorkflowError = options.trustedWorkflowError === true;
    }

    get expired(): boolean {
        return this.trustedWorkflowError && this.operation === 'events'
            && this.status === 410 && this.reasonCode === 'CURSOR_EXPIRED';
    }
}

/** A local query that never reaches the network because it would violate the contract's XOR rule. */
export class WorkflowQueryError extends Error {
    readonly code = 'INVALID_WORKFLOW_QUERY';
    constructor(message: string) {
        super(message);
        this.name = 'WorkflowQueryError';
    }
}

function reasonCodeOf(details: Record<string, unknown> | null): string | null {
    return details && typeof details.reasonCode === 'string' ? details.reasonCode : null;
}

/** The error action is trusted only when the body is the complete frozen WorkflowError. */
export function isTrustedWorkflowError(value: unknown): boolean {
    return isWorkflowSchemaValid('WorkflowError', value);
}

function assertScope(scope: WorkflowScope): void {
    if (!scope || !UUID_PATTERN.test(scope.hostId ?? '') || !UUID_PATTERN.test(scope.projectId ?? '')
        || !UUID_PATTERN.test(scope.workflowId ?? '')) {
        throw new TypeError('workflow scope requires UUID hostId, projectId and workflowId');
    }
}

function assertCommand(command: WorkflowCommand): void {
    if (!isRecord(command) || !UUID_PATTERN.test(command.commandId ?? '')
        || !isNonEmptyString(command.type)) {
        throw new TypeError('workflow command requires a UUID commandId and type');
    }
}

function assertLimit(limit: unknown): void {
    if (limit !== undefined && (!Number.isInteger(limit) || (limit as number) < 1 || (limit as number) > 100)) {
        throw new WorkflowQueryError('workflow page limit must be an integer from 1 to 100');
    }
}

function assertCursor(cursor: unknown, label = 'cursor'): asserts cursor is string | undefined {
    if (cursor === undefined) return;
    if (typeof cursor !== 'string' || cursor.length < 1 || cursor.length > 4096) {
        throw new WorkflowQueryError(`${label} must be a non-empty string of at most 4096 characters`);
    }
}

/**
 * The receipt identity check. Scope, commandId, commandType and the canonical payload digest all have to
 * match; a structurally valid receipt for a different command is not this command's acceptance.
 */
export function receiptMatches(receipt: WorkflowCommandReceipt, scope: WorkflowScope,
                               expected: WorkflowCommandExpectation): boolean {
    return isWorkflowSchemaValid('WorkflowCommandReceipt', receipt)
        && isRecord(receipt)
        && receipt.hostId === expected.hostId
        && receipt.projectId === scope.projectId
        && receipt.workflowId === scope.workflowId
        && receipt.commandId === expected.commandId
        && receipt.commandType === expected.commandType
        && receipt.payloadDigest === expected.payloadDigest;
}

function sameWorkflowObject(value: unknown, scope: WorkflowScope): boolean {
    return isRecord(value) && value.projectId === scope.projectId
        && value.workflowId === scope.workflowId && value.hostId === scope.hostId;
}

function isSnapshotPage(value: unknown, scope: WorkflowScope): value is WorkflowSnapshotPage {
    if (!isRecord(value) || !Array.isArray(value.items) || value.items.length > 100) return false;
    if (value.hostId !== scope.hostId || value.workflowId !== scope.workflowId) return false;
    // Validate the frozen envelope (coverage enum/unique/min, cursor/complete, dates) without requiring
    // every item to be a known entity; unknown kinds remain raw upgrade data for the projection.
    if (!isWorkflowSchemaValid('SnapshotPage', {...value, items: []})) return false;
    return value.items.every(item => {
        if (!isRecord(item) || !isNonEmptyString(item.kind) || !isRecord(item.value)) return false;
        if (!isKnownWorkflowEntityKind(item.kind)) return true;
        if (item.kind === 'WORKFLOW' && !sameWorkflowObject(item.value, scope)) return false;
        return isWorkflowSchemaValid('SnapshotEntity', item);
    });
}

function isEventPage(value: unknown, scope: WorkflowScope): value is WorkflowEventPage {
    if (!isRecord(value) || !Array.isArray(value.events) || value.events.length > 100) return false;
    if (value.hostId !== scope.hostId || value.workflowId !== scope.workflowId) return false;
    if (!isWorkflowSchemaValid('EventPage', {...value, events: []})) return false;
    return value.events.every(event => {
        if (!isRecord(event) || !isNonEmptyString(event.eventId)
            || event.workflowId !== scope.workflowId || event.hostId !== scope.hostId
            || !isWorkflowSeq(event.workflowSeq)) return false;
        if (event.schemaVersion === 1 && event.type === 'ENTITY_UPSERTED') {
            // A known version/type must satisfy the whole frozen event schema; the entity's known branch
            // is therefore validated as well. Only an unknown version/type is retained raw below.
            return isWorkflowSchemaValid('WorkflowEvent', event)
                && (!isRecord(event.entity) || event.entity.kind !== 'WORKFLOW'
                    || sameWorkflowObject(event.entity.value, scope));
        }
        // Truly unknown version/type is preserved raw for the projection's upgrade path. A known
        // version/type, including its entity, was fully validated above.
        return typeof event.schemaVersion === 'number' && Number.isInteger(event.schemaVersion)
            && isNonEmptyString(event.type) && typeof event.occurredAt === 'string';
    });
}

function readError(error: unknown, message: string, operation: WorkflowReadOperation): WorkflowReadError {
    if (error instanceof HttpError) {
        const details = error.details;
        const trusted = isTrustedWorkflowError(details);
        return new WorkflowReadError(message, {
            status: error.status,
            reasonCode: trusted ? reasonCodeOf(details) : null,
            details,
            invalidResponse: error.code === 'INVALID_RESPONSE',
            operation,
            trustedWorkflowError: trusted,
            cause: error,
        });
    }
    return new WorkflowReadError(message, {operation, cause: error});
}

function commandError(error: unknown, message: string): WorkflowCommandUnknownError {
    if (error instanceof HttpError) {
        return new WorkflowCommandUnknownError(message, {
            status: error.status,
            reasonCode: reasonCodeOf(error.details),
            details: error.details,
            invalidResponse: error.code === 'INVALID_RESPONSE',
            cause: error,
        });
    }
    return new WorkflowCommandUnknownError(message, {cause: error});
}

const enc = encodeURIComponent;
const commandPath = (scope: WorkflowScope): string =>
    `/api/projects/${enc(scope.projectId)}/workflows/${enc(scope.workflowId)}/commands`;
const receiptPath = (scope: WorkflowScope, commandId: string): string =>
    `${commandPath(scope)}/${enc(commandId)}`;
const snapshotPath = (scope: WorkflowScope): string =>
    `/api/projects/${enc(scope.projectId)}/workflows/${enc(scope.workflowId)}/snapshot`;
const eventsPath = (scope: WorkflowScope): string =>
    `/api/projects/${enc(scope.projectId)}/workflows/${enc(scope.workflowId)}/events`;

/**
 * POSTs one frozen command. A return value is only a validated, matching PERSISTED receipt; every other
 * answer (including 400/409, 502/504, a corrupt 202 and a mismatched receipt) throws an unknown outcome.
 */
export async function submitWorkflowCommand(scope: WorkflowScope, command: WorkflowCommand,
                                            options: WorkflowReceiptOptions & {expectedDigest?: string} = {}):
    Promise<WorkflowCommandReceipt> {
    assertScope(scope);
    assertCommand(command);
    const body = materializeWorkflowJson(command) as WorkflowCommand;
    const actualDigest = await workflowCommandDigest(body);
    if (options.expectedDigest !== undefined && options.expectedDigest !== actualDigest) {
        throw new CanonicalJsonError('expected payloadDigest does not describe the materialized body');
    }
    const expectedDigest = options.expectedDigest ?? actualDigest;
    const expected: WorkflowCommandExpectation = {
        hostId: scope.hostId,
        projectId: scope.projectId,
        workflowId: scope.workflowId,
        commandId: body.commandId,
        commandType: body.type,
        payloadDigest: expectedDigest,
    };
    let payload: unknown;
    try {
        payload = await request<unknown>(commandPath(scope), body, undefined, options.signal);
    } catch (error) {
        throw commandError(error, 'workflow command outcome is unknown');
    }
    if (!isRecord(payload) || !receiptMatches(payload as WorkflowCommandReceipt, scope, expected)) {
        throw new WorkflowCommandUnknownError('2xx workflow command body is not a matching receipt', {
            status: 202,
            invalidResponse: true,
        });
    }
    return payload as WorkflowCommandReceipt;
}

/**
 * Reads the original key's receipt. A 404 (or any other non-2xx) is not proof of non-commit; the caller
 * keeps the frozen command and decides whether an explicit same-key replay is warranted.
 */
export async function readWorkflowCommandReceipt(scope: WorkflowScope, commandId: string,
                                                 expected: {commandType: WorkflowCommandType; payloadDigest: string},
                                                 options: WorkflowReceiptOptions = {}):
    Promise<WorkflowCommandReceipt> {
    assertScope(scope);
    if (!isNonEmptyString(commandId)) throw new TypeError('commandId is required');
    const expectation: WorkflowCommandExpectation = {hostId: scope.hostId,
        projectId: scope.projectId, workflowId: scope.workflowId, commandId,
        commandType: expected.commandType, payloadDigest: expected.payloadDigest};
    let payload: unknown;
    try {
        payload = await request<unknown>(receiptPath(scope, commandId), undefined, undefined, options.signal);
    } catch (error) {
        throw readError(error, 'workflow receipt read failed', 'receipt');
    }
    if (!isRecord(payload) || !receiptMatches(payload as WorkflowCommandReceipt, scope, expectation)) {
        throw new WorkflowReadError('2xx workflow receipt is not a matching receipt', {
            status: 200,
            invalidResponse: true,
        });
    }
    return payload as WorkflowCommandReceipt;
}

/** Reads one stable snapshot page. Incomplete pages keep their nextCursor; complete pages must not. */
export async function readWorkflowSnapshotPage(scope: WorkflowScope,
                                               options: WorkflowSnapshotOptions = {}):
    Promise<WorkflowSnapshotPage> {
    assertScope(scope);
    assertCursor(options.cursor);
    assertLimit(options.limit);
    const query = new URLSearchParams();
    if (options.cursor !== undefined) query.set('cursor', options.cursor);
    if (options.limit !== undefined) query.set('limit', String(options.limit));
    const suffix = query.toString();
    let payload: unknown;
    try {
        payload = await request<unknown>(`${snapshotPath(scope)}${suffix ? `?${suffix}` : ''}`,
            undefined, undefined, options.signal);
    } catch (error) {
        throw readError(error, 'workflow snapshot read failed', 'snapshot');
    }
    if (!isSnapshotPage(payload, scope)) {
        throw new WorkflowReadError('2xx workflow snapshot is not a valid page', {
            status: 200,
            invalidResponse: true,
        });
    }
    return payload;
}

/**
 * Reads one event page with the contract's XOR query. Both/neither is refused locally, before fetch; this
 * is the client-side half of DEF-EVENTS-XOR. The server remains responsible for the byte/page limit.
 */
export async function readWorkflowEventsPage(scope: WorkflowScope, query: WorkflowEventQuery,
                                             options: {signal?: AbortSignal} = {}):
    Promise<WorkflowEventPage> {
    assertScope(scope);
    assertLimit(query.limit);
    const hasAfter = query.afterSeq !== undefined;
    const hasCursor = query.cursor !== undefined;
    if (hasAfter === hasCursor) {
        throw new WorkflowQueryError('workflow events require exactly one of afterSeq or cursor');
    }
    if (hasAfter && !isWorkflowSeq(query.afterSeq)) {
        throw new WorkflowQueryError('workflow events afterSeq must be a canonical Seq');
    }
    if (hasCursor) assertCursor(query.cursor);
    const params = new URLSearchParams();
    if (hasAfter) params.set('afterSeq', query.afterSeq as string);
    else params.set('cursor', query.cursor as string);
    if (query.limit !== undefined) params.set('limit', String(query.limit));
    let payload: unknown;
    try {
        payload = await request<unknown>(`${eventsPath(scope)}?${params.toString()}`,
            undefined, undefined, options.signal);
    } catch (error) {
        throw readError(error, 'workflow events read failed', 'events');
    }
    if (!isEventPage(payload, scope)) {
        throw new WorkflowReadError('2xx workflow events page is invalid', {
            status: 200,
            invalidResponse: true,
        });
    }
    return payload;
}
