/**
 * The independent workflow projection. It is deliberately not the native RunFrame projection: sequence
 * ordering is canonical decimal text, the snapshot has its own coverage/paging watermark, and the
 * workflow's activeCount is unknown (null) until the Workflow entity is applied.
 */
const SEQ_MAX = 9223372036854775807n;
const SEQ_PATTERN = /^(0|[1-9][0-9]*)$/;

export function isProjectionSeq(value) {
    if (typeof value !== 'string' || !SEQ_PATTERN.test(value) || value.length > 19) return false;
    try {
        return BigInt(value) <= SEQ_MAX;
    } catch {
        return false;
    }
}

export function compareProjectionSeq(left, right) {
    if (!isProjectionSeq(left) || !isProjectionSeq(right)) throw new TypeError('canonical Seq required');
    const a = BigInt(left);
    const b = BigInt(right);
    return a === b ? 0 : a < b ? -1 : 1;
}

function nextSeq(value) {
    return (BigInt(value) + 1n).toString();
}

function scopeKey(scope) {
    return `${scope.hostId}\u0000${scope.projectId}\u0000${scope.workflowId}`;
}

function sameScope(state, value) {
    return value?.workflowId === state.scope.workflowId && value?.hostId === state.scope.hostId;
}

function emptyState(scope) {
    return {
        scope: Object.freeze({hostId: scope.hostId, projectId: scope.projectId, workflowId: scope.workflowId}),
        scopeKey: scopeKey(scope),
        snapshotId: null,
        snapshotComplete: false,
        snapshotWatermark: '0',
        snapshotLoading: false,
        snapshotStaging: null,
        entities: {},
        eventCursor: '0',
        eventContinuation: null,
        eventPageComplete: false,
        seenEvents: new Set(),
        uninterpreted: [],
        needsSnapshot: false,
        needsUpgrade: false,
        syncReason: null,
        refetching: false,
        activeCount: null,
        activeCountKnown: false,
        lastAppliedAt: null,
    };
}

export function createWorkflowProjection(scope) {
    if (!scope || typeof scope.hostId !== 'string' || !scope.hostId
        || typeof scope.projectId !== 'string' || !scope.projectId
        || typeof scope.workflowId !== 'string' || !scope.workflowId) {
        throw new TypeError('workflow projection requires hostId, projectId and workflowId');
    }
    return emptyState(scope);
}

export function sameProjectionScope(state, scope) {
    return Boolean(state && scope && state.scope.hostId === scope.hostId
        && state.scope.projectId === scope.projectId
        && state.scope.workflowId === scope.workflowId);
}

function entityKey(entity) {
    const value = entity?.value;
    if (!value || typeof value !== 'object') return null;
    switch (entity.kind) {
        case 'WORKFLOW': return typeof value.workflowId === 'string' ? `WORKFLOW:${value.workflowId}` : null;
        case 'TASK': return typeof value.taskId === 'string' ? `TASK:${value.taskId}` : null;
        case 'ATTEMPT': return typeof value.attemptId === 'string' ? `ATTEMPT:${value.attemptId}` : null;
        case 'TURN': return typeof value.turnId === 'string' ? `TURN:${value.turnId}` : null;
        case 'BINDING': return typeof value.bindingId === 'string' ? `BINDING:${value.bindingId}` : null;
        case 'PROFILE': return typeof value.profileSnapshotId === 'string'
            ? `PROFILE:${value.profileSnapshotId}` : null;
        case 'WORKSPACE': return typeof value.workspaceId === 'string' ? `WORKSPACE:${value.workspaceId}` : null;
        case 'DELIVERY': return typeof value.queueItemId === 'string'
            ? `DELIVERY:${value.queueItemId}` : null;
        case 'QUESTION': return typeof value.questionId === 'string' ? `QUESTION:${value.questionId}` : null;
        case 'NATIVE_DECISION': return typeof value.decisionId === 'string'
            ? `NATIVE_DECISION:${value.decisionId}` : null;
        case 'CANDIDATE': return typeof value.resultId === 'string' && typeof value.candidateRevision === 'string'
            ? `CANDIDATE:${value.resultId}:${value.candidateRevision}` : null;
        case 'REVIEW': return typeof value.reviewTaskId === 'string' && typeof value.candidateRevision === 'string'
            ? `REVIEW:${value.reviewTaskId}:${value.candidateRevision}` : null;
        case 'BUDGET': return typeof value.goalLineageId === 'string'
            ? `BUDGET:${value.goalLineageId}` : null;
        default: return null;
    }
}

function chain(state, changes) {
    return {...state, ...changes};
}

function validPageEnvelope(page) {
    if (!page || typeof page !== 'object'
        || page.schemaVersion !== 1
        || typeof page.workflowId !== 'string'
        || typeof page.snapshotId !== 'string'
        || !isProjectionSeq(page.appliedWorkflowSeq)
        || !Array.isArray(page.items)
        || typeof page.complete !== 'boolean'
        || (page.complete ? page.nextCursor !== null : typeof page.nextCursor !== 'string'
            || page.nextCursor.length === 0)) return false;
    return page.items.every(item => item && typeof item === 'object'
        && typeof item.kind === 'string' && item.value && typeof item.value === 'object');
}

function appendUninterpreted(state, entry) {
    return [...state.uninterpreted, entry];
}

/**
 * Applies one snapshot page. A snapshot is staged until its complete page arrives, so a refresh never
 * turns a previously loaded workflow into a partial page. A lower watermark is refused, not merged.
 */
export function applySnapshotPage(state, page, {allowRefresh = false} = {}) {
    if (!sameScope(state, page)) return {state, rejected: 'stale-scope'};
    if (!validPageEnvelope(page)) return {state, rejected: 'invalid-page'};
    if (state.snapshotStaging && state.snapshotStaging.id !== page.snapshotId) {
        return {state, rejected: 'snapshot-in-progress'};
    }
    // A new full snapshot may refresh the same watermark; it may never move the applied projection back.
    if (compareProjectionSeq(page.appliedWorkflowSeq, state.snapshotWatermark) < 0
        || compareProjectionSeq(page.appliedWorkflowSeq, state.eventCursor) < 0) {
        return {state, rejected: 'watermark-backwards'};
    }
    if (!allowRefresh && state.snapshotStaging
        && compareProjectionSeq(page.appliedWorkflowSeq, state.snapshotStaging.watermark) !== 0) {
        return {state, rejected: 'inconsistent-snapshot'};
    }

    const staging = state.snapshotStaging?.id === page.snapshotId
        ? state.snapshotStaging
        : {id: page.snapshotId, watermark: page.appliedWorkflowSeq, pages: []};
    const pages = [...staging.pages, page];
    if (!page.complete) {
        return {state: chain(state, {
            snapshotLoading: true,
            snapshotStaging: {...staging, pages},
            needsSnapshot: false,
            syncReason: null,
        }), rejected: null};
    }

    // Commit only the complete snapshot. Unknown entity kinds stay raw and force an upgrade decision.
    let entities = {};
    let uninterpreted = state.uninterpreted;
    let snapshotUpgrade = false;
    let workflowCount = null;
    let workflowCountKnown = false;
    for (const staged of pages) {
        for (const entity of staged.items) {
            const key = entityKey(entity);
            if (!key) {
                uninterpreted = [...uninterpreted, {source: 'snapshot', entity}];
                snapshotUpgrade = true;
                continue;
            }
            entities = {...entities, [key]: entity};
            if (entity.kind === 'WORKFLOW' && Number.isSafeInteger(entity.value.activeCount)
                && entity.value.activeCount >= 0) {
                workflowCount = entity.value.activeCount;
                workflowCountKnown = true;
            }
        }
    }
    return {state: chain(state, {
        snapshotId: page.snapshotId,
        snapshotComplete: true,
        snapshotWatermark: page.appliedWorkflowSeq,
        snapshotLoading: false,
        snapshotStaging: null,
        entities,
        eventCursor: page.appliedWorkflowSeq,
        eventContinuation: null,
        eventPageComplete: false,
        seenEvents: new Set(),
        needsSnapshot: false,
        refetching: false,
        syncReason: null,
        uninterpreted,
        needsUpgrade: state.needsUpgrade || snapshotUpgrade,
        activeCount: workflowCountKnown ? workflowCount : null,
        activeCountKnown: workflowCountKnown,
    }), rejected: null};
}

function validEventEnvelope(event) {
    return Boolean(event) && typeof event === 'object'
        && typeof event.eventId === 'string' && event.eventId.length > 0
        && isProjectionSeq(event.workflowSeq)
        && typeof event.workflowId === 'string'
        && (event.schemaVersion === 1)
        && event.type === 'ENTITY_UPSERTED'
        && event.entity && typeof event.entity === 'object';
}

/**
 * Applies one event page. Duplicate/old events are ignored; a gap or unknown event version stops the
 * watermark and asks for a new snapshot. No missing fact is guessed or compacted into a later event.
 */
export function applyEventPage(state, page) {
    if (!sameScope(state, page)) return {state, rejected: 'stale-scope', applied: [], ignored: []};
    if (!page || page.schemaVersion !== 1 || page.workflowId !== state.scope.workflowId
        || !isProjectionSeq(page.afterSeq) || !Array.isArray(page.events)
        || typeof page.complete !== 'boolean'
        || (page.complete ? page.nextCursor !== null : typeof page.nextCursor !== 'string'
            || page.nextCursor.length === 0)) {
        return {state, rejected: 'invalid-page', applied: [], ignored: []};
    }
    if (!state.snapshotComplete) {
        return {state: chain(state, {needsSnapshot: true, syncReason: 'snapshot-not-loaded'}),
            rejected: null, applied: [], ignored: page.events.map(event => ({
                eventId: event?.eventId ?? null, reason: 'snapshot-not-loaded',
            }))};
    }
    let eventCursor = state.eventCursor;
    const seenEvents = new Set(state.seenEvents);
    let entities = state.entities;
    let uninterpreted = state.uninterpreted;
    let activeCount = state.activeCount;
    let activeCountKnown = state.activeCountKnown;
    let needsSnapshot = false;
    let needsUpgrade = false;
    const applied = [];
    const ignored = [];
    let stopped = false;
    for (const event of page.events) {
        if (stopped) {
            ignored.push({eventId: event?.eventId ?? null, reason: 'after-stop'});
            continue;
        }
        if (!event || typeof event.eventId !== 'string' || !isProjectionSeq(event.workflowSeq)) {
            ignored.push({eventId: event?.eventId ?? null, reason: 'invalid-event'});
            needsSnapshot = true;
            stopped = true;
            continue;
        }
        if (seenEvents.has(event.eventId)) {
            ignored.push({eventId: event.eventId, reason: 'duplicate'});
            continue;
        }
        if (compareProjectionSeq(event.workflowSeq, eventCursor) <= 0) {
            ignored.push({eventId: event.eventId, reason: 'stale'});
            continue;
        }
        if (sameScope(state, event) === false) {
            ignored.push({eventId: event.eventId, reason: 'stale-scope'});
            continue;
        }
        if (!validEventEnvelope(event)) {
            uninterpreted = [...uninterpreted, {source: 'event', event}];
            needsUpgrade = true;
            needsSnapshot = true;
            stopped = true;
            continue;
        }
        const expected = nextSeq(eventCursor);
        if (compareProjectionSeq(event.workflowSeq, expected) > 0) {
            needsSnapshot = true;
            stopped = true;
            continue;
        }
        const key = entityKey(event.entity);
        if (!key) {
            uninterpreted = [...uninterpreted, {source: 'event', event}];
            needsUpgrade = true;
            needsSnapshot = true;
            stopped = true;
            continue;
        }
        entities = {...entities, [key]: event.entity};
        if (event.entity.kind === 'WORKFLOW' && Number.isSafeInteger(event.entity.value.activeCount)
            && event.entity.value.activeCount >= 0) {
            activeCount = event.entity.value.activeCount;
            activeCountKnown = true;
        }
        eventCursor = event.workflowSeq;
        seenEvents.add(event.eventId);
        applied.push(event.eventId);
    }
    const next = chain(state, {
        eventCursor,
        seenEvents,
        entities,
        uninterpreted,
        activeCount,
        activeCountKnown,
        eventContinuation: page.complete ? null : page.nextCursor,
        eventPageComplete: page.complete,
        needsSnapshot: needsSnapshot || state.needsSnapshot,
        needsUpgrade: needsUpgrade || state.needsUpgrade,
        syncReason: needsSnapshot ? 'event-gap-or-unknown' : state.syncReason,
        lastAppliedAt: applied.length > 0 ? page.events[page.events.length - 1]?.occurredAt ?? null
            : state.lastAppliedAt,
    });
    return {state: next, rejected: null, applied, ignored};
}

/** Marks the last known facts stale without erasing them; the next complete snapshot replaces them. */
export function markSnapshotNeeded(state, reason = 'unknown') {
    return chain(state, {
        needsSnapshot: true,
        snapshotComplete: false,
        snapshotLoading: true,
        refetching: true,
        syncReason: reason,
    });
}

/** Explicit reset for a cursor-expiry recovery; it does not pretend the old facts are still current. */
export function beginSnapshotRefetch(state, reason = 'CURSOR_EXPIRED') {
    return chain(markSnapshotNeeded(state, reason), {
        snapshotStaging: null,
    });
}

export function projectionEntities(state) {
    return Object.values(state.entities ?? {});
}

export function projectionEntity(state, kind, key) {
    return state.entities?.[`${kind}:${key}`] ?? null;
}
